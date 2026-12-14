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
  for (let i = 0; i < args.length; i++) {
    const arg = args[i];
    if (arg === '--traces') continue;
    if (arg === '--coverage') enabled = true;
    else if (arg === '--merge-coverage') {
      const file = args[++i];
      if (!file || file.startsWith('-')) throw new Error('--merge-coverage needs a JSON report path');
      const path = resolve(file);
      if (merge.includes(path)) throw new Error('duplicate coverage report ' + file);
      merge.push(path);
      enabled = true;
    } else throw new Error('unknown test option ' + arg + ' (pass Node options after --)');
  }
  return { enabled, merge };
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

// One private directory per invocation. Node can run test files in separate processes, and
// test output may be redirected to an arbitrary reporter. Keep events off stdout.
export function withCoverage(build, run, out, { merge }) {
  let contracts = build.map(c => contractCoverage(lifecycle(JSON.parse(c.descriptionJson)), scriptDigest(c.scriptCborHex)))
    .sort((a, b) => a.name.localeCompare(b.name, 'en'));
  for (const file of merge) {
    const report = JSON.parse(readFileSync(file, 'utf8'));
    if (report?.format !== format || !Array.isArray(report.contracts) || report.contracts.length !== contracts.length)
      throw new Error('Invalid coverage or different build in ' + file);
    contracts = contracts.map(c => readCoverage(report, c));
  }
  const byName = new Map(contracts.map(c => [c.name, c]));
  const dir = mkdtempSync(join(tmpdir(), 'joust-coverage-'));
  try {
    const status = run({ JOUST_COVERAGE_DIR: dir });
    for (const file of readdirSync(dir)) {
      for (const line of readFileSync(join(dir, file), 'utf8').split('\n')) {
        if (!line) continue;
        const event = JSON.parse(line);
        const contract = byName.get(event.contract);
        if (contract) countEvent(contract, event);
      }
    }
    console.log('\nTransition coverage · ' + label(summary(contracts)));
    for (const c of contracts) {
      console.log(c.name + ' · ' + label(summary([c])));
      for (const call of c.calls) console.log('  ' + (call.confirmed ? 'covered' : 'missing') + '  ' + call.key
        + '  ' + call.confirmed + ' confirmed, ' + call.rejected + ' rejected');
    }
    writeReports(out, contracts);
    return status;
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}
