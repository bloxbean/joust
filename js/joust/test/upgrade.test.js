import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { scriptDigest } from '../src/deploy.js';
import { upgradeReport } from '../src/upgrade.js';

const title = 'app.Counter';
const manifest = { abi: 2, datum: { fields: ['count'] }, redeemers: { spend: [] } };
const diff = { contract: title, committed: { text: JSON.stringify(manifest) },
  now: { text: JSON.stringify({ ...manifest, datum: { fields: ['owner', 'count'] } }) } };
const policy = 'ab'.repeat(28);
const build = { ok: true, contracts: [{ packageName: 'app', name: 'Counter', scriptCborHex: 'CAFE', scriptHash: policy }] };

test('ABI sections and script identity are separate, including parameterized and legacy deployments', t => {
  const out = mkdtempSync(join(tmpdir(), 'joust-upgrade-'));
  t.after(() => rmSync(out, { recursive: true, force: true }));
  const record = { chain: 'private', contracts: { [title]: { policy, scriptDigest: scriptDigest('cafe'), params: ['private'] },
    'other.Counter': { policy } }, superseded: [
    { title, policy, scriptDigest: scriptDigest('aa') }, { title, policy, params: [] }, { title, policy }] };
  writeFileSync(join(out, 'deployments.preview.json'), JSON.stringify(record));
  writeFileSync(join(out, 'deployments.preview.unreadable-1.json'), JSON.stringify(record));
  writeFileSync(join(out, 'deployments.bad.json'), 'private');
  const r = upgradeReport(diff, build, out);
  assert.deepEqual(r.manifest, { status: 'changed', changed: ['datum'] });
  assert.deepEqual(r.deployments.map(d => d.script), ['same', 'different', 'unknown', 'same']);
  assert.equal(r.warnings.length, 1);
  assert.doesNotMatch(JSON.stringify(r), /private/);
  const failed = upgradeReport({ ...diff, committed: { text: null } }, { ok: false }, out);
  assert.equal(failed.manifest.status, 'no baseline');
  assert.ok(failed.deployments.every(d => d.script === 'unknown'));
  assert.equal(upgradeReport({ ...diff, committed: { text: '?' } }, build, out).manifest.status, 'unknown');
});

test('only absent script digests and absent parameters allow a policy comparison', t => {
  const out = mkdtempSync(join(tmpdir(), 'joust-legacy-'));
  t.after(() => rmSync(out, { recursive: true, force: true }));
  const superseded = [{ scriptDigest: [1] }, { scriptDigest: '' }, { params: null }, { policy: 'cd'.repeat(28) }]
    .map(fields => ({ title, policy, ...fields }));
  writeFileSync(join(out, 'deployments.preview.json'), JSON.stringify({ superseded: [...superseded, {}] }));
  writeFileSync(join(out, 'deployments.old.json'), JSON.stringify({ network: 'preview', superseded }));
  mkdirSync(join(out, 'deployments.dir.json'));
  const r = upgradeReport(diff, build, out);
  assert.deepEqual(r.deployments.map(d => d.script), ['unknown', 'unknown', 'unknown', 'different']);
  assert.equal(r.warnings.length, 5);
});
