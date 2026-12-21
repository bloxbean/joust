// Issue #248 (ADR-0026 D6): the npm dev server and the Vite plugin check each Aiken description against the unapplied
// script beside it (src/pairing.js). The dev server's use is dev-stage.test.js; this is the check itself and the Vite
// plugin's refusal of a crossed bundle at `vite build`.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { plutusScriptHash } from '@julclang/state-client';
import { checkBundle, checkOutputs, checkPair, unappliedHash } from '../src/pairing.js';

const scriptOf = (inner) => (0x40 + inner.length / 2).toString(16) + inner;
const A = scriptOf('01020304'), B = scriptOf('05060708');
const hashOf = (s) => plutusScriptHash(s.slice(2), 3);
const aiken = (hash, title = 'app.Counter') => ({ preamble: { title }, 'x-joust': { onchain: { backend: 'aiken', scriptHash: hash } } });
const julc = (title = 'app.Counter') => ({ preamble: { title }, 'x-joust': {} });
const entry = (d, script) => ({ description: JSON.stringify(d), script });

test('an Aiken description pairs only with the script it names; a JuLC description names none', () => {
  assert.equal(unappliedHash(A), hashOf(A));
  checkPair(aiken(hashOf(A)), A, 'x');
  checkPair(julc(), A, 'x');
  assert.throws(() => checkPair(aiken(hashOf(B)), A, 'x'), /^Error: x: /);
  for (const bad of [undefined, '', 'ab', hashOf(A).toUpperCase(), 7]) assert.throws(() => checkPair(aiken(bad), A, 'x'), String(bad));
  assert.throws(() => checkPair(aiken(hashOf(A)), 'zz', 'x'), /not a script/);
  assert.throws(() => checkPair({ 'x-joust': { onchain: { backend: 'plutarch', scriptHash: hashOf(A) } } }, A, 'x'));
});

test('checkBundle checks every entry; checkOutputs also the flat artifacts against the bundle', () => {
  assert.deepEqual([...checkBundle([entry(aiken(hashOf(A)), A), entry(julc('app.Other'), B)]).keys()], ['app.Counter', 'app.Other']);
  assert.throws(() => checkBundle([entry(julc('app.Other'), B), entry(aiken(hashOf(B)), A)]), /contracts\.json: app\.Counter: /);
  assert.throws(() => checkBundle({}), /not a list/);
  assert.throws(() => checkBundle([{ script: A }]), /entry 0 has no description/);

  const files = (over = {}) => new Map(Object.entries({
    'contracts.json': JSON.stringify([entry(aiken(hashOf(A)), A)]),
    'Counter.json': JSON.stringify(aiken(hashOf(A))),
    'Counter.plutus': A + '\n',
    'validators.json': '[]',
    'Gov.plutus': B + '\n',
    'deployments.devkit.json': '{}',
    ...over,
  }).map(([k, v]) => [k, Buffer.from(v)]));
  checkOutputs(files());
  assert.throws(() => checkOutputs(new Map()), /no contracts\.json/);
  assert.throws(() => checkOutputs(files({ 'Counter.plutus': B })), /Counter\.plutus is not the script contracts\.json holds/);
  assert.throws(() => checkOutputs(files({ 'Counter.json': JSON.stringify(aiken(hashOf(B))) })), /Counter\.json is not the description/);
  assert.throws(() => checkOutputs(files({ 'Stale.json': JSON.stringify(aiken(hashOf(A), 'app.Stale')) })), /Stale\.json is not the description/);
});

test('vite build refuses a bundle whose Aiken description names another script', async (t) => {
  const { joust } = await import('../src/vite.js');
  const root = mkdtempSync(join(tmpdir(), 'joust-vite-pair-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  writeFileSync(join(root, 'joust.config.json'), JSON.stringify({ network: 'devkit', networks: { devkit: { chain: 'http://x.invalid', networkId: 0 } } }));
  mkdirSync(join(root, 'build', 'joust'), { recursive: true });
  writeFileSync(join(root, 'build', 'joust', 'deployments.devkit.json'), JSON.stringify({ contracts: {} }));
  const plugin = joust({ root }).find((p) => p.name === 'joust');
  plugin.config({}, { command: 'build', mode: 'production' });
  plugin.configResolved({ base: '/' });
  const ctx = { error: (m) => { throw new Error(m); }, emitFile: () => {} };
  const load = () => plugin.load.call(ctx, '\0joust:network');

  writeFileSync(join(root, 'build', 'joust', 'contracts.json'), JSON.stringify([entry(aiken(hashOf(B)), A)]));
  await assert.rejects(load(), /build\/joust\/contracts\.json: app\.Counter: .*rebuild with joust build/);
});
