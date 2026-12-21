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
const aiken = (hash, title = 'app.Counter') => ({ preamble: { title },
  'x-joust': { contract: title.split('.').pop(), onchain: { backend: 'aiken', scriptHash: hash } } });
const julc = (title = 'app.Counter') => ({ preamble: { title }, 'x-joust': { contract: title.split('.').pop() } });
const aikenOf = (d) => d?.['x-joust']?.onchain;
// A bundle entry as build.js writes it: an Aiken contract's build record names its backend and script hash.
const entry = (d, script, built = aikenOf(d) ? { onchain: { backend: 'aiken', scriptHash: aikenOf(d).scriptHash } } : { joust: '0' }) =>
  ({ description: JSON.stringify(d), script, built });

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
    'validators.json': JSON.stringify([{ name: 'Gov', script: B }]),
    'Gov.plutus': B + '\n',
    'deployments.devkit.json': '{}',
    ...over,
  }).map(([k, v]) => [k, Buffer.from(v)]));
  checkOutputs(files());
  assert.throws(() => checkOutputs(new Map()), /no contracts\.json/);
  assert.throws(() => checkOutputs(files({ 'Counter.plutus': B })), /Counter\.plutus is not the script contracts\.json holds/);
  assert.throws(() => checkOutputs(files({ 'Counter.json': JSON.stringify(aiken(hashOf(B))) })), /Counter\.json is not the description/);
  assert.throws(() => checkOutputs(files({ 'Stale.json': JSON.stringify(aiken(hashOf(A), 'app.Stale')) })), /Stale\.json is not an output of this build/);
});

test('#254 C144: every contract has both flat artifacts, each its bundle entry\'s; validators theirs; no orphans', () => {
  const files = (over = {}, drop = []) => {
    const m = new Map(Object.entries({
      'contracts.json': JSON.stringify([entry(aiken(hashOf(A)), A), entry(julc('app.Plain'), B)]),
      'Counter.json': JSON.stringify(aiken(hashOf(A))),
      'Counter.plutus': A + '\n',
      'Plain.json': JSON.stringify(julc('app.Plain')),
      'Plain.plutus': B + '\n',
      'Counter.js': '// client',
      'validators.json': JSON.stringify([{ name: 'Gov', script: B }]),
      'Gov.plutus': B + '\n',
      'joust.lock.json': '{}',
      'deployments.devkit.json': '{}',
      'deployments.preview.json': '{}',
      ...over,
    }).map(([k, v]) => [k, Buffer.from(v)]));
    for (const d of drop) m.delete(d);
    return m;
  };
  checkOutputs(files());
  // A crossed Counter.plutus beside a missing, malformed or empty Counter.json: each refused.
  assert.throws(() => checkOutputs(files({ 'Counter.plutus': B }, ['Counter.json'])), /no Counter\.json/);
  assert.throws(() => checkOutputs(files({ 'Counter.plutus': B, 'Counter.json': '{' })), /Counter\.json is not the description/);
  assert.throws(() => checkOutputs(files({ 'Counter.plutus': B, 'Counter.json': '' })), /Counter\.json is not the description/);
  // A missing script, for an Aiken or a JuLC contract.
  assert.throws(() => checkOutputs(files({}, ['Counter.plutus'])), /no Counter\.plutus/);
  assert.throws(() => checkOutputs(files({}, ['Plain.plutus'])), /no Plain\.plutus/);
  assert.throws(() => checkOutputs(files({ 'Plain.plutus': A })), /Plain\.plutus is not the script/);
  // A valid description under another basename (its own files missing): refused.
  assert.throws(() => checkOutputs(files({ 'Other.json': JSON.stringify(aiken(hashOf(A))) }, ['Counter.json'])), /no Counter\.json/);
  assert.throws(() => checkOutputs(files({ 'Other.json': JSON.stringify(aiken(hashOf(A))) })), /Other\.json is not an output/);
  // Orphans and plain validators.
  assert.throws(() => checkOutputs(files({ 'Stale.plutus': A })), /Stale\.plutus is not an output of this build/);
  assert.throws(() => checkOutputs(files({ 'Gov.plutus': A })), /Gov\.plutus is not the script validators\.json holds/);
  assert.throws(() => checkOutputs(files({}, ['Gov.plutus'])), /no Gov\.plutus/);
  assert.throws(() => checkOutputs(files({ 'validators.json': '[]' })), /Gov\.plutus is not an output/);
  assert.throws(() => checkOutputs(files({ 'validators.json': JSON.stringify([{ name: 'Counter', script: A }]) })), /claimed twice/);
  assert.throws(() => checkOutputs(files({ 'validators.json': '{' })), /validators\.json is not JSON/);
  assert.throws(() => checkOutputs(files({ 'contracts.json': JSON.stringify([entry(aiken(hashOf(A)), A), entry(aiken(hashOf(A)), A)]) })),
    /two entries for app\.Counter/);
});

test('#254 C146: the description, the build record and the script agree on the backend', () => {
  // A JuLC description with the Aiken entry's script and build record: crossed.
  assert.throws(() => checkBundle([entry(julc(), A, { onchain: { backend: 'aiken', scriptHash: hashOf(A) } })]), /names no on-chain backend .*crossed/);
  // An Aiken description without its build record, or with another's.
  assert.throws(() => checkBundle([entry(aiken(hashOf(A)), A, { joust: '0' })]), /build record is missing: a crossed bundle/);
  assert.throws(() => checkBundle([entry(aiken(hashOf(A)), A, { onchain: { backend: 'aiken', scriptHash: hashOf(B) } })]), /crossed bundle/);
  assert.throws(() => checkBundle([entry(aiken(hashOf(A)), A, { onchain: { backend: 'plutarch', scriptHash: hashOf(A) } })]), /crossed bundle/);
  // Genuine JuLC entries (with or without a build) and a mixed project pass.
  checkBundle([entry(julc('app.J'), B), entry(julc('app.K'), B, undefined), entry(aiken(hashOf(A)), A)]);
  checkBundle([{ description: JSON.stringify(julc('app.L')), script: B }]);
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
