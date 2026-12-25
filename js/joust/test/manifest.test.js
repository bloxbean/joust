// #254 C174: the JavaScript program-manifest check (src/manifest.js) mirrors the runtime's (ProgramManifest.problems and
// CanonicalJson): every recorded contract passes it, and each mismatch is reported in the words the runtime engine uses
// when it refuses the same contracts (the engine is the Java check, compiled to Wasm).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { canonicalJson, manifestProblems } from '../src/manifest.js';

const FIXTURES = new URL('../../../fixtures/m3/', import.meta.url).pathname;
const ENGINE = new URL('../../joust-runtime/engine/joust-runtime.js', import.meta.url).pathname;
const contractsDir = join(FIXTURES, 'contracts');
const all = existsSync(contractsDir)
  ? readdirSync(contractsDir).filter((f) => f.endsWith('.json')).map((f) => JSON.parse(readFileSync(join(contractsDir, f), 'utf8')))
  : [];
const problems = (c) => manifestProblems(c.manifest, typeof c.description === 'string' ? c.description : JSON.stringify(c.description),
  c.script, c.transitions ?? {});

test('every recorded contract (fixtures/m3) passes the check', { skip: all.length ? false : 'no fixtures/m3' }, () => {
  assert.ok(all.length >= 10, `${all.length} contracts`);
  for (const c of all) assert.deepEqual(problems(c), [], JSON.parse(c.description).preamble.title);
});

test('the canonical form is CanonicalJson\'s: sorted by UTF-16 code units, JCS escapes, integers only', () => {
  assert.equal(canonicalJson('{ "b": [1, -0, true, null], "a": "x\\u0001\\n\\"\\u2028é", "\\ud83d\\ude00": 1, "\\uff61": 2 }'),
    '{"a":"x\\u0001\\n\\"\u2028é","b":[1,0,true,null],"\ud83d\ude00":1,"\uff61":2}');
  for (const [text, why] of [['{"a":1,"a":2}', /duplicate JSON key/], ['[1.0]', /not an integer: 1\.0/], ['[1e2]', /not an integer: 1e2/],
    ['[9007199254740992]', /beyond 2\^53 - 1: 9007199254740992/], ['["\\ud800"]', /unpaired surrogate/], ['{"\\udc00":1}', /unpaired surrogate/],
    ['', /no JSON value/], ['[1] [2]', /not JSON/]]) {
    assert.throws(() => canonicalJson(text), why, text);
  }
});

// The recorded vault prepare (as joust-runtime's manifest.test.js): the engine refuses mutated contracts with the
// runtime's problems, which must be exactly the JavaScript check's.
function recorded(group) {
  const dir = join(FIXTURES, group);
  if (!existsSync(dir)) return null;
  return JSON.parse(readFileSync(join(dir, readdirSync(dir).sort()[0]), 'utf8'));
}
const x = recorded('vault');
const skip = !x ? 'no fixtures/m3/vault' : !existsSync(ENGINE) ? 'no runtime engine' : false;
// #254 V710: CI runs this file with JOUST_MANIFEST_REQUIRED=true, where a missing fixture or engine fails instead of
// skipping, so the comparison with the runtime engine can never drop out unseen.
test('JOUST_MANIFEST_REQUIRED: the fixtures and the runtime engine are present', { skip: process.env.JOUST_MANIFEST_REQUIRED === 'true' ? false : 'not required' }, () => {
  assert.equal(!all.length ? 'no fixtures/m3' : skip, false);
});

test('each mismatch is reported as the runtime engine reports it', { skip, timeout: 300_000 }, async () => {
  const { loadEngine } = await import('@julclang/joust-runtime');
  const { engineContracts } = await import('../../joust-runtime/src/service.js');
  const engine = await loadEngine();
  const built = x.contracts.map((sha) => JSON.parse(readFileSync(join(FIXTURES, 'contracts', sha + '.json'), 'utf8')));
  const prepare = (contracts) => engine.joust.prepare({ call: JSON.stringify(x.call), snapshot: JSON.stringify(x.snapshot),
    contracts: engineContracts(contracts), zeroSlot: BigInt(x.clock.zeroSlot), zeroTimeMs: BigInt(x.clock.zeroTimeMs),
    slotLengthMs: BigInt(x.clock.slotLengthMs), ttlMs: BigInt(x.ttlMs), networkId: x.networkId, mapNodes: x.mapNodes ?? {},
    mapProofs: x.mapProofs ?? {} });
  const genuine = await prepare(built);
  assert.ok(genuine.ok, genuine.error);
  const first = Object.keys(built[0].transitions)[0];
  const mutations = {
    'another description': (c) => {
      const d = JSON.parse(c.description);
      d.preamble.description += ' (changed)';
      return { ...c, description: JSON.stringify(d) };
    },
    'another script in the manifest': (c) => ({ ...c, manifest: { ...c.manifest, script: 'ab'.repeat(32) } }),
    'a changed program': (c) => ({ ...c, transitions: { ...c.transitions, [first]: c.transitions[first] + '00' } }),
    'a program missing': (c) => {
      const { [first]: _, ...rest } = c.transitions;
      return { ...c, transitions: rest };
    },
    'another profile': (c) => ({ ...c, manifest: { ...c.manifest, compiler: { ...c.manifest.compiler, profile: 'fast' } } }),
    'a member too many': (c) => ({ ...c, manifest: { ...c.manifest, extra: 1 } }),
    'another layout': (c) => ({ ...c, manifest: { ...c.manifest, programs: { ...c.manifest.programs,
      [first]: { ...c.manifest.programs[first], args: ['nothing'] } } } }),
    'a substitution removed': (c) => ({ ...c, manifest: { ...c.manifest, substituted: [] } }),
    'another contract': (c) => ({ ...c, manifest: { ...c.manifest, contract: 'app.Other' } }),
  };
  for (const [what, mutate] of Object.entries(mutations)) {
    const contracts = [mutate(built[0]), ...built.slice(1)];
    const ours = problems(contracts[0]);
    assert.ok(ours.length, `${what}: the JavaScript check refuses it`);
    const theirs = await prepare(contracts);
    assert.equal(theirs.ok, false, what);
    assert.ok(theirs.error.includes(`the transition programs do not match their manifest (ADR-0020 D8): ${ours.join('; ')}. `),
      `${what}:\n  engine: ${theirs.error}\n  ours:   ${ours.join('; ')}`);
  }
});
