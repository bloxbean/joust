import { mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { lifecycle } from '../transitions.js';
import { contractCoverage, countEvent, summary, label, format, readCoverage } from '../coverage.js';
import { coverageHtml } from '../coverage-html.js';
import { writeRegular } from '../write-regular.js';
import { scriptDigest } from './record-transitions.js';

export function coverageOptions(args) {
  const merge = [];
  let enabled = false;
  let minimum;
  for (let i = 0; i < args.length; i++) {
    const arg = args[i];
    if (arg === '--traces') continue;
    if (arg === '--coverage') enabled = true;
    else if (arg === '--min-coverage' || arg.startsWith('--min-coverage=')) {
      const value = arg === '--min-coverage' ? args[++i] : arg.slice('--min-coverage='.length);
      if (minimum !== undefined || !/^\d{1,3}(?:\.\d{1,2})?$/.test(value) || Number(value) > 100)
        throw new Error('--min-coverage expects one percentage from 0 to 100 with at most two decimal places');
      minimum = Number(value);
      enabled = true;
    } else if (arg === '--merge-coverage') {
      const file = args[++i];
      if (!file || file.startsWith('-')) throw new Error('--merge-coverage needs a JSON report path');
      const path = resolve(file);
      if (merge.includes(path)) throw new Error('duplicate coverage report ' + file);
      merge.push(path);
      enabled = true;
    } else throw new Error('unknown test option ' + arg + ' (pass Node options after --)');
  }
  return { enabled, merge, minimum };
}

// Compare integer basis points. A rounded display of 66.67% for 2/3 cannot pass a 66.67% floor.
export function meetsMinimum({ covered, total }, minimum) {
  return minimum === 0 || (total > 0 && covered * 10000 >= total * Math.round(minimum * 100));
}

function writeReports(out, contracts) {
  const report = { format, ...summary(contracts), contracts };
  for (const [ext, text] of [['json', JSON.stringify(report, null, 2) + '\n'], ['html', coverageHtml(contracts)]]) {
    const file = join(out, 'joust.coverage.' + ext);
    const problem = writeRegular(file, text);
    if (problem) throw new Error(file + ' ' + problem);
    console.log('Wrote ' + file);
  }
}

// Scenario sessions run in this process. Node test workers feed the same collector via journals.
export function coverageRun(entries, out, { merge, minimum }) {
  let contracts = entries.map(c => contractCoverage(lifecycle(JSON.parse(c.description)), scriptDigest(c.script)))
    .sort((a, b) => a.name.localeCompare(b.name, 'en'));
  for (const file of merge) {
    const report = JSON.parse(readFileSync(file, 'utf8'));
    if (report?.format !== format || !Array.isArray(report.contracts) || report.contracts.length !== contracts.length)
      throw new Error('Invalid coverage or different build in ' + file);
    contracts = contracts.map(c => readCoverage(report, c));
  }
  const byName = new Map(contracts.map(c => [c.name, c]));
  function observe(event) {
    const contract = byName.get(event.contract);
    if (contract) countEvent(contract, event);
  }
  function finish(status) {
    console.log('\nTransition coverage · ' + label(summary(contracts)));
    for (const c of contracts) {
      console.log(c.name + ' · ' + label(summary([c])));
      for (const call of c.calls) console.log('  ' + (call.confirmed ? 'covered' : 'missing') + '  ' + call.key
        + '  ' + call.confirmed + ' confirmed, ' + call.rejected + ' rejected');
    }
    writeReports(out, contracts);
    const totals = summary(contracts);
    if (minimum !== undefined && !meetsMinimum(totals, minimum)) {
      console.error('Transition coverage ' + label(totals) + ' is below the required ' + minimum + '%');
      return status || 1;
    }
    return status;
  }
  return { observe, finish };
}

// One private directory per invocation. Node can run test files in separate processes, and
// test output may be redirected to an arbitrary reporter. Keep events off stdout.
export function withCoverage(build, run, out, options) {
  const coverage = coverageRun(build.map(c => ({ description: c.descriptionJson, script: c.scriptCborHex })), out, options);
  const dir = mkdtempSync(join(tmpdir(), 'joust-coverage-'));
  try {
    const status = run({ JOUST_COVERAGE_DIR: dir });
    for (const file of readdirSync(dir)) {
      for (const line of readFileSync(join(dir, file), 'utf8').split('\n')) {
        if (!line) continue;
        coverage.observe(JSON.parse(line));
      }
    }
    return coverage.finish(status);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}
