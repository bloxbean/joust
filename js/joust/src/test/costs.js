import { readFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { scriptDigest } from './record-transitions.js';
import { escape } from '../transition-html.js';
import { writeRegular } from '../write-regular.js';

const format = 'joust-scenario-costs-v1';
const columns = {
  fee: 'Fee (lovelace)', cpu: 'CPU steps', memory: 'Memory units', txBytes: 'Signed bytes',
  scriptBytes: 'Validator bytes', referenceBytes: 'Reference bytes', referenceFee: 'Reference fee (lovelace)',
  budgetCpu: 'CPU budget', budgetMemory: 'Memory budget',
};
const fields = Object.keys(columns);
const key = row => JSON.stringify([row.exercise, row.step, row.contract, row.call]);

function baseline(path) {
  const file = JSON.parse(readFileSync(path, 'utf8'));
  if (file?.format !== format || !Array.isArray(file.rows)) throw new Error('Expected a JOUST scenario cost report');
  const rows = new Map();
  for (const row of file.rows) {
    if (typeof row?.exercise !== 'string' || !Number.isSafeInteger(row.step) || typeof row.contract !== 'string' ||
        typeof row.call !== 'string' || !fields.every(f => Number.isSafeInteger(row.cost?.[f]) && row.cost[f] >= 0)) {
      throw new Error('Invalid cost baseline row');
    }
    if (rows.has(key(row))) throw new Error('Duplicate cost baseline row');
    rows.set(key(row), row.cost);
  }
  return rows;
}

// Match the same symbolic inputs (including all previous calls and the clock) across builds.
// Ignore formatting, build metadata and assertions. Never persist the arguments or identities.
function exercise(file, scenario) {
  const { identities, clock, steps } = scenario;
  const input = { file: basename(file), identities, clock, steps: steps.map(({ as, call, advanceMs }) => ({ as, call, advanceMs })) };
  return scriptDigest(JSON.stringify(input, (_, v) => v && typeof v === 'object' && !Array.isArray(v)
    ? Object.fromEntries(Object.keys(v).sort().map(k => [k, v[k]])) : v));
}

function html(rows, comparing) {
  const lines = rows.map(r => {
    const cells = fields.map(f => {
      const d = r.delta?.[f];
      return '<td>' + r.cost[f].toLocaleString('en-US') + (d === undefined ? '' :
        '<small>' + (d > 0 ? '+' : '') + d.toLocaleString('en-US') + '</small>') + '</td>';
    });
    return '<tr><th scope="row">' + escape(r.contract + ' · ' + r.call) + '<small>' + escape(r.file) +
      ' · step ' + r.step + (comparing && !r.delta ? ' · no match' : '') + '</small></th>' + cells.join('') + '</tr>';
  });
  return `<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
<title>JOUST · Scenario costs</title><style>
body{font:16px/1.5 system-ui;color:#102d42;background:#f3f6fa;margin:4vw}h1{margin:0}
div{overflow:auto;background:white;border-radius:12px}table{width:100%;border-collapse:collapse;font-variant-numeric:tabular-nums}
th,td{padding:12px;text-align:right;border-bottom:1px solid #dae4ea}th:first-child{text-align:left;min-width:13rem;overflow-wrap:anywhere}
thead{background:#0d4c58;color:white}small{display:block;color:#386078;font-weight:400}
</style><h1>Scenario costs</h1><p>Confirmed calls on the offline ledger. CPU and memory sum all evaluated scripts.
Fees include the reference fee. Publication transactions are excluded.</p>
${comparing ? '<p>Numbers below each value show the change from the baseline. Positive values indicate an increase.</p>' : ''}
<div><table><thead><tr><th>Transition</th>${Object.values(columns).map(c => '<th>' + c + '</th>').join('')}</tr></thead>
<tbody>${lines.join('\n')}</tbody></table></div></html>\n`;
}

export function costReport(out, compare) {
  const previous = compare ? baseline(compare) : null;
  const rows = [];
  const digests = new WeakMap();
  const seen = new Set();
  return {
    observe(file, scenario, index, script, cost) {
      if (!cost || !fields.every(f => Number.isSafeInteger(cost[f]) && cost[f] >= 0)) throw new Error('Incomplete execution costs');
      if (!digests.has(scenario)) digests.set(scenario, exercise(file, scenario));
      const { call } = scenario.steps[index];
      const row = { file: basename(file), exercise: digests.get(scenario), step: index + 1,
        contract: call.contract, call: call.kind + ':' + call.method, scriptDigest: script, cost };
      const id = key(row);
      if (seen.has(id)) throw new Error('Duplicate cost exercise. Give identical fixtures distinct file names.');
      seen.add(id);
      const base = previous?.get(id);
      row.delta = base ? Object.fromEntries(fields.map(f => [f, cost[f] - base[f]])) : null;
      rows.push(row);
    },
    finish() {
      for (const r of rows) {
        const delta = r.delta ? ' (fee change ' + r.delta.fee + ')' : previous ? ' (no baseline match)' : '';
        console.log(r.file + ' #' + r.step + ' ' + r.contract + ' ' + r.call + ' · ' + r.cost.fee + ' lovelace' +
          delta + ' · ' + r.cost.cpu + ' CPU steps · ' + r.cost.memory + ' memory units');
      }
      for (const [ext, text] of [['json', JSON.stringify({ format, rows }, null, 2) + '\n'], ['html', html(rows, !!previous)]]) {
        const file = join(out, 'joust.costs.' + ext);
        const error = writeRegular(file, text);
        if (error) throw new Error(file + ' ' + error);
        console.log('Wrote ' + file);
      }
    },
  };
}
