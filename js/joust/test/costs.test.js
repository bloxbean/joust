import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { costReport } from '../src/test/costs.js';

test('cost deltas require the same exercise, not the same script or file location', t => {
  const out = mkdtempSync(join(tmpdir(), 'joust-cost-'));
  t.after(() => rmSync(out, { recursive: true, force: true }));
  const file = join(out, 'joust.costs.json');
  const call = { contract: 'app.<script>', kind: 'action', method: 'add', args: { by: 'private value' } };
  const scenario = { identities: ['Alice'], steps: [{ as: 'Alice', call }] };
  const cost = { fee: 300000, txBytes: 200, referenceBytes: 20, referenceFee: 300, cpu: 80, memory: 5,
    budgetCpu: 100, budgetMemory: 8, scriptBytes: 20 };
  const run = (base, cpu) => {
    const profile = costReport(out, base);
    profile.observe('/tmp/fixture.json', scenario, 0, 'build', { ...cost, cpu });
    profile.finish();
    return JSON.parse(readFileSync(file, 'utf8'));
  };
  run(null, 80);
  const result = run(file, 70);
  assert.equal(result.rows[0].delta.cpu, -10);
  assert.doesNotMatch(readFileSync(join(out, 'joust.costs.html'), 'utf8'), /<script>|private value|Alice|\/tmp/);
  assert.doesNotMatch(JSON.stringify(result), /private value|Alice|\/tmp/);
  call.args.by = 'changed';
  assert.equal(run(file, 60).rows[0].delta, null);
  writeFileSync(file, JSON.stringify({ ...result, rows: [result.rows[0], result.rows[0]] }));
  assert.throws(() => costReport(out, file), /Duplicate/);
});
