import { mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { lifecycle } from '../transitions.js';
import { contractCoverage, countEvent, summary, label } from '../coverage.js';
import { scriptDigest } from './record-transitions.js';

// One private directory per invocation. Node can run test files in separate processes, and
// test output may be redirected to an arbitrary reporter. Keep events off stdout.
export function withCoverage(build, run) {
  const contracts = build.map(c => contractCoverage(lifecycle(JSON.parse(c.descriptionJson)), scriptDigest(c.scriptCborHex)))
    .sort((a, b) => a.name.localeCompare(b.name, 'en'));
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
    return status;
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}
