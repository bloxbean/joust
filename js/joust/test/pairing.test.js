// Issue #248 (ADR-0026 D6): the npm dev server and the Vite plugin check each Aiken description against the unapplied
// script beside it (src/pairing.js). The dev server's use is dev-stage.test.js; this is the check itself and the Vite
// plugin's refusal of a crossed bundle at `vite build`.
import { test } from 'node:test';
import { outputKey } from '../src/snapshot.js';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { blake2b256Hex, plutusScriptHash } from '@julclang/state-client';
import { generate } from '@julclang/state-client/codegen';
import { checkBundle, checkOutputs, checkPair, deploymentProblems, unappliedHash } from '../src/pairing.js';
import { descriptionHash, layouts } from '../src/manifest.js';
import { sha256 } from '../src/abi.js';
import { scriptDigest } from '../src/deploy.js';

const scriptOf = (inner) => (0x40 + inner.length / 2).toString(16) + inner;
const A = scriptOf('01020304'), B = scriptOf('05060708');
const hashOf = (s) => plutusScriptHash(s.slice(2), 3);
// A real description (the market example's), retitled: the client generator needs its shape.
const MARKET = JSON.parse(readFileSync(new URL('../../state-client/test/fixtures/market.description.json', import.meta.url), 'utf8'));
const described = (title, onchain) => {
  const d = structuredClone(MARKET);
  d.preamble.title = title;
  d['x-joust'].contract = title.split('.').pop();
  d['x-joust'].package = title.slice(0, title.lastIndexOf('.'));
  if (onchain) d['x-joust'].onchain = onchain;
  return d;
};
const aiken = (hash, title = 'app.Counter') => described(title, { backend: 'aiken', scriptHash: hash });
const julc = (title = 'app.Counter') => described(title);
const aikenOf = (d) => d?.['x-joust']?.onchain;
// A bundle entry as build.js writes it: an Aiken contract's build record names its backend and script hash.
const entry = (d, script, built = aikenOf(d) ? { onchain: { backend: 'aiken', scriptHash: aikenOf(d).scriptHash } } : { joust: '0' }) =>
  ({ description: JSON.stringify(d), script, built });
// A program manifest as the toolchain writes it (ADR-0020 D8) for a description (its JSON text), a script and programs.
const manifestOf = (description, script, programs = {}) => {
  const want = layouts(JSON.parse(description));
  return { manifest: 2, contract: JSON.parse(description).preamble.title, julc: '0.1.0-test',
    compiler: { target: 'plutus-v3-pv11-uplc-1.1.0', profile: 'pv11-compact-preview2', costProfile: null, sourceMaps: false, disabledRules: [] },
    hash: 'blake2b-256', script: blake2b256Hex(script), description: descriptionHash(description), inputs: ['target', 'shared', 'args', 'ctx'],
    libraries: {}, substituted: [],
    programs: Object.fromEntries(Object.entries(programs).map(([k, hex]) => [k, { hash: blake2b256Hex(hex), args: want.get(k) }])) };
};
// The market description's transitions, each with a program.
const PROGRAMS = { open: 'a1', offer: 'a2', setPaused: 'a3', enlist: 'a4', relist: 'a5', buy: 'a6', cancel: 'a7' };
/** A JuLC entry with its programs and their manifest, as build.js writes it. */
const withPrograms = (e, programs = PROGRAMS) => ({ ...e, transitions: programs, manifest: manifestOf(e.description, e.script, programs) });

/**
 * A build's top-level outputs as build.js writes them for {@code entries} (and plain {@code validators}): each contract's
 * description, script and client, the bundle, the validator list and the lock; then {@code over} replaces files and
 * {@code drop} removes them.
 */
function outputs(entries, { validators = [], over = {}, drop = [], lock = (l) => l } = {}) {
  const files = {};
  const recorded = {};
  const flat = (name, text) => {
    files[name] = text;
    recorded[name] = sha256(text);
  };
  for (const e of entries) {
    const d = JSON.parse(e.description);
    const name = d['x-joust'].contract;
    flat(name + '.json', JSON.stringify(d, null, 2) + '\n');
    flat(name + '.plutus', e.script + '\n');
    const { js, dts } = generate(d);
    flat(name + '.js', js);
    flat(name + '.d.ts', dts);
  }
  for (const v of validators) flat(v.name + '.plutus', v.script + '\n');
  files['contracts.json'] = JSON.stringify(entries);
  files['validators.json'] = JSON.stringify(validators);
  files['joust.lock.json'] = JSON.stringify(lock({ outputs: recorded, contracts: Object.fromEntries(entries.map((e) => {
    const d = JSON.parse(e.description);
    return [d.preamble.title, { scriptHash: d['x-joust'].params ? '' : hashOf(e.script), ...(e.built?.onchain ? { onchain: e.built.onchain } : {}) }];
  })), ...(validators.length ? { validators: Object.fromEntries(validators.map((v) => [`${v.package}.${v.name}`,
    { purpose: v.purpose, scriptHash: v.scriptHash }])) } : {}) }));
  Object.assign(files, over);
  const m = new Map(Object.entries(files).map(([k, v]) => [k, Buffer.from(v)]));
  for (const d of drop) m.delete(d);
  return m;
}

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

  const files = (over = {}) => outputs([entry(aiken(hashOf(A)), A)], { validators: [{ name: 'Gov', script: B }],
    over: { 'deployments.devkit.json': '{}', ...over } });
  checkOutputs(files());
  assert.throws(() => checkOutputs(new Map()), /no contracts\.json/);
  assert.throws(() => checkOutputs(files({ 'Counter.plutus': B })), /Counter\.plutus is not the script contracts\.json holds/);
  assert.throws(() => checkOutputs(files({ 'Counter.json': JSON.stringify(aiken(hashOf(B))) })), /Counter\.json is not the description/);
  assert.throws(() => checkOutputs(files({ 'Stale.json': JSON.stringify(aiken(hashOf(A), 'app.Stale')) })), /Stale\.json is not an output of this build/);
});

test('#254 C144: every contract has both flat artifacts, each its bundle entry\'s; validators theirs; no orphans', () => {
  const files = (over = {}, drop = []) => outputs([entry(aiken(hashOf(A)), A), entry(julc('app.Plain'), B)],
    { validators: [{ name: 'Gov', script: B }], over: { 'deployments.devkit.json': '{}', 'deployments.preview.json': '{}', ...over }, drop });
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
  await assert.rejects(load(), /build\/joust: contracts\.json: app\.Counter: .*rebuild with joust build/);
});

test('#254 C158: a generated client must be the one its checked description gives; dev and Vite serve the snapshot\'s', () => {
  const both = [entry(aiken(hashOf(A)), A), entry(julc('app.Plain'), B)];
  checkOutputs(outputs(both));
  // An older client (another build's description pinned in it) beside otherwise consistent outputs: refused.
  const older = generate(aiken(hashOf(B)));
  const stale = { 'Counter.js': older.js };
  assert.throws(() => checkOutputs(outputs(both, { over: stale, lock: (l) => ({ ...l, outputs: { ...l.outputs, 'Counter.js': sha256(older.js) } }) })),
    /Counter\.js or Counter\.d\.ts is not the client of the description contracts\.json holds for app\.Counter/);
  assert.throws(() => checkOutputs(outputs(both, { over: { 'Plain.d.ts': '// edited' } })), /Plain\.js or Plain\.d\.ts is not the client/);
  assert.throws(() => checkOutputs(outputs(both, { drop: ['Counter.js'] })), /no Counter\.js/);
  // A client nothing names: an orphan.
  assert.throws(() => checkOutputs(outputs(both, { over: { 'Gone.js': older.js } })), /Gone\.js is not an output of this build/);
});

test('#254 C159: a manifest and the lock name the script; a JuLC entry with another build\'s script is refused', () => {
  const julcEntry = withPrograms(entry(julc(), A));
  checkBundle([julcEntry]);
  checkOutputs(outputs([julcEntry]));
  // The inverse crossing: the JuLC description, manifest and build record kept, the Aiken build's script swapped in.
  assert.throws(() => checkBundle([{ ...julcEntry, script: B }]), /the programs were compiled for another validator script: a stale or crossed bundle/);
  assert.throws(() => checkBundle([{ ...julcEntry, manifest: { ...julcEntry.manifest, contract: 'app.Other' } }]),
    /the manifest is app\.Other's, not app\.Counter's/);
  assert.throws(() => checkBundle([{ ...julcEntry, manifest: [] }]), /manifest version none/);
  // Without programs or a manifest (joust.transitions=false), the lock still names the script: the swapped script is refused there.
  const bare = entry(julc(), A);
  checkOutputs(outputs([bare]));
  const swapped = outputs([{ ...bare, script: B }], { lock: (l) => ({ ...l, contracts: { 'app.Counter': { scriptHash: hashOf(A) } } }) });
  assert.throws(() => checkOutputs(swapped), /joust\.lock\.json names app\.Counter's script .* not one build/);
  // The lock: the same contracts and build records, each flat output's bytes.
  assert.throws(() => checkOutputs(outputs([bare], { lock: (l) => ({ ...l, contracts: {} }) })), /names the contracts \(none\)/);
  assert.throws(() => checkOutputs(outputs([bare], { lock: (l) => ({ ...l, contracts: { 'app.Counter': { scriptHash: hashOf(A),
    onchain: { backend: 'aiken', scriptHash: hashOf(A) } } } }) })), /different on-chain builds of app\.Counter/);
  assert.throws(() => checkOutputs(outputs([bare], { lock: (l) => ({ ...l, outputs: { ...l.outputs, 'Counter.plutus': sha256('x') } }) })),
    /Counter\.plutus is not the file joust\.lock\.json records/);
  assert.throws(() => checkOutputs(outputs([bare], { drop: ['joust.lock.json'] })), /no joust\.lock\.json/);
  assert.throws(() => checkOutputs(outputs([bare], { lock: () => ({ outputs: {} }) })), /names no contracts or outputs/);
  // Genuine JuLC, Aiken and mixed projects pass.
  checkOutputs(outputs([entry(aiken(hashOf(A)), A), withPrograms(entry(julc('app.J'), B))]));
});

test('#254 C174: the manifest binds the description and every program, by the runtime\'s rules; programs need one', () => {
  const e = withPrograms(entry(julc(), A));
  checkOutputs(outputs([e]));
  // The description changed (and its flat files, clients and lock with it), the original manifest kept: refused.
  const changed = julc();
  changed.preamble.description = 'changed';
  const edited = { ...e, description: JSON.stringify(changed) };
  assert.throws(() => checkOutputs(outputs([edited])), /the programs were compiled with another description/);
  // The same description as other text (reordered, reindented): the canonical form is hashed, so it is the same.
  const reordered = JSON.stringify(Object.fromEntries(Object.entries(julc()).reverse()), null, 1);
  checkBundle([{ ...e, description: reordered }]);
  // A program changed, removed, added; another layout; programs without a manifest.
  assert.throws(() => checkBundle([{ ...e, transitions: { ...PROGRAMS, buy: 'b6' } }]), /program buy is not the manifest's/);
  const { cancel, ...fewer } = PROGRAMS;
  assert.throws(() => checkBundle([{ ...e, transitions: fewer }]), /programs \[buy, enlist, offer, open, relist, setPaused\] given, \[buy, cancel, enlist, offer, open, relist, setPaused\] in the manifest/);
  assert.throws(() => checkBundle([{ ...e, transitions: { ...PROGRAMS, extra: 'b0' } }]), /in the manifest/);
  const layout = structuredClone(e.manifest);
  layout.programs.buy.args = ['$funds', 'more'];
  assert.throws(() => checkBundle([{ ...e, manifest: layout }]), /program buy takes \["\$funds","more"\], the description says \["\$funds"\]/);
  assert.throws(() => checkBundle([{ ...e, manifest: null }]), /no program manifest/);
  // Its form and its compiler, as the engine reads them.
  assert.throws(() => checkBundle([{ ...e, manifest: { ...e.manifest, extra: 1 } }]), /manifest members \[.*extra.*\]/);
  assert.throws(() => checkBundle([{ ...e, manifest: { ...e.manifest, manifest: 1 } }]), /manifest version 1 \(this engine reads version 2\)/);
  assert.throws(() => checkBundle([{ ...e, manifest: { ...e.manifest, compiler: { ...e.manifest.compiler, profile: 'fast' } } }]),
    /optimisation profile fast, not pv11-compact-preview2/);
  assert.throws(() => checkBundle([{ ...e, manifest: { ...e.manifest, libraries: { 'org.julclang.state.api.Require': 'ab'.repeat(32) } } }]),
    /org\.julclang\.state\.api\.Require compiled from its on-chain source/);
  // A description with no canonical form (a fraction, a duplicate member).
  const frac = e.description.replace('"version":', '"fraction":1.5,"version":');
  assert.throws(() => checkBundle([{ ...e, description: frac }]), /the description has no canonical form: a number that is not an integer: 1\.5/);
  const dup = e.description.replace('{', '{"openapi":"x","openapi":"y",');
  assert.throws(() => checkBundle([{ ...e, description: dup }]), /no canonical form: not JSON: duplicate JSON key/);
});

test('#254 C175: the lock names exactly the build: script hashes by @Params, the validators, every output both ways', () => {
  const e = entry(julc(), A);
  const gov = { name: 'Gov', package: 'app', purpose: 'withdraw', script: B, scriptHash: hashOf(B) };
  const lockOf = (l) => ({ ...l, validators: { 'app.Gov': { purpose: 'withdraw', scriptHash: hashOf(B) } } });
  checkOutputs(outputs([e], { validators: [gov] }));
  checkOutputs(outputs([e], { validators: [gov], lock: lockOf }));
  // A contract without @Params must name its script hash.
  assert.throws(() => checkOutputs(outputs([e], { lock: (l) => ({ ...l, contracts: { 'app.Counter': {} } }) })), /names app\.Counter's script null/);
  assert.throws(() => checkOutputs(outputs([e], { lock: (l) => ({ ...l, contracts: { 'app.Counter': { scriptHash: '' } } }) })), /names app\.Counter's script ""/);
  // A contract with @Params names none.
  const p = julc();
  p['x-joust'].params = { type: 'object' };
  const pe = entry(p, A);
  checkOutputs(outputs([pe]));
  assert.throws(() => checkOutputs(outputs([pe], { lock: (l) => ({ ...l, contracts: { 'app.Counter': { scriptHash: hashOf(A) } } }) })),
    /names a script hash for app\.Counter, which takes @Params/);
  // The validators: missing, another, one too many.
  assert.throws(() => checkOutputs(outputs([e], { validators: [gov], lock: ({ validators, ...l }) => l })),
    /joust\.lock\.json and validators\.json name different validators/);
  assert.throws(() => checkOutputs(outputs([e], { validators: [gov], lock: (l) => ({ ...lockOf(l),
    validators: { 'app.Gov': { purpose: 'spend', scriptHash: hashOf(B) } } }) })), /different validators/);
  assert.throws(() => checkOutputs(outputs([e], { lock: lockOf })), /different validators/);
  // An output the lock records that this build does not write (a removed validator's leftover digest).
  assert.throws(() => checkOutputs(outputs([e], { lock: (l) => ({ ...l, outputs: { ...l.outputs, 'Gov.plutus': sha256(B + '\n') } }) })),
    /joust\.lock\.json records the output Gov\.plutus, which this build does not write/);
  // An output it does not record.
  assert.throws(() => checkOutputs(outputs([e], { lock: (l) => {
    const { ['Counter.d.ts']: _, ...rest } = l.outputs;
    return { ...l, outputs: rest };
  } })), /Counter\.d\.ts is not the file joust\.lock\.json records/);
});

test('#254 C172: two files that are one output name are refused, whichever is stale', () => {
  const e = entry(julc(), A);
  const older = generate(julc('app.Older'));
  assert.throws(() => checkOutputs(outputs([e], { over: { 'counter.js': older.js } })), /Counter\.js and counter\.js are one output name/);
  const record = (digest) => JSON.stringify({ network: 'devkit', contracts: { 'app.Counter': { policy: hashOf(A), scriptDigest: digest } } });
  assert.throws(() => checkOutputs(outputs([e], { over: { 'deployments.DevKit.json': record(scriptDigest(A)),
    'deployments.devkit.json': record(scriptDigest(B)) } }), { network: 'devkit' }), /deployments\.DevKit\.json and deployments\.devkit\.json are one output name/);
  // One decomposed spelling alone is still that output (C163).
  const nfd = outputs([entry(julc('app.Café'), A)]);
  nfd.set('Cafe\u0301.js', nfd.get('Café.js'));
  assert.throws(() => checkOutputs(nfd), /Café\.js and Café\.js are one output name|are one output name/);
  nfd.delete('Café.js');
  checkOutputs(nfd);
});

test('#254 C160, C173: the active deployment record must be of the checked bundle and network; superseded records are history', () => {
  const e = entry(aiken(hashOf(A)), A);
  const record = (contracts, extra = {}) => ({ 'deployments.devkit.json': JSON.stringify({ network: 'devkit', contracts, ...extra }) });
  const ok = record({ 'app.Counter': { policy: hashOf(A), scriptDigest: scriptDigest(A) } },
    { superseded: [{ title: 'app.Counter', policy: hashOf(B), scriptDigest: scriptDigest(B) }] });
  checkOutputs(outputs([e], { over: ok }), { network: 'devkit' });
  // An earlier build's deployment beside the current bundle: refused, with the redeploy instruction.
  const earlier = record({ 'app.Counter': { policy: hashOf(B), scriptDigest: scriptDigest(B) } });
  assert.throws(() => checkOutputs(outputs([e], { over: earlier }), { network: 'devkit' }),
    /deployments\.devkit\.json is not a deployment of this build: app\.Counter was deployed from another script; app\.Counter was deployed at another script .*\. Redeploy \(joust deploy --network devkit\)/);
  // C173: a current digest does not excuse another script's policy (JoustContract refuses that record too).
  const crossed = record({ 'app.Counter': { policy: hashOf(B), scriptDigest: scriptDigest(A) } });
  assert.throws(() => checkOutputs(outputs([e], { over: crossed }), { network: 'devkit' }), /app\.Counter was deployed at another script/);
  // C173: a record of another network under this network's name.
  const elsewhere = { 'deployments.devkit.json': JSON.stringify({ network: 'preview', contracts: { 'app.Counter': { policy: hashOf(A),
    scriptDigest: scriptDigest(A) } } }) };
  assert.throws(() => checkOutputs(outputs([e], { over: elsewhere }), { network: 'devkit' }), /it records a deployment on "preview", not devkit/);
  // Without the network (before a deploy), it is not checked; another network's record never is.
  checkOutputs(outputs([e], { over: earlier }));
  checkOutputs(outputs([e], { over: { 'deployments.preview.json': JSON.stringify({ contracts: { 'app.Counter': { scriptDigest: 'x' } } }) } }),
    { network: 'devkit' });
  // The record found whatever its case (a file system that ignores case reads it for this network).
  assert.throws(() => checkOutputs(outputs([e], { over: { 'deployments.DevKit.json': JSON.stringify({ network: 'devkit', contracts: { 'app.Counter': {
    policy: hashOf(A), scriptDigest: scriptDigest(B) } } }) } }), { network: 'devkit' }), /is not a deployment of this build/);
  // Each identity on its own: by policy alone (an earlier JOUST, no digest); a contract no longer built; nothing to check;
  // a parameterised contract by its digest only.
  const byTitle = checkBundle([e]);
  assert.deepEqual(deploymentProblems({ network: 'devkit', contracts: { 'app.Counter': { policy: hashOf(A) } } }, byTitle, 'devkit'), []);
  assert.match(deploymentProblems({ contracts: { 'app.Counter': { policy: hashOf(B) } } }, byTitle)[0], /at another script/);
  assert.match(deploymentProblems({ contracts: { 'app.Gone': { scriptDigest: scriptDigest(A) } } }, byTitle)[0], /not a contract of this build/);
  assert.match(deploymentProblems({ contracts: { 'app.Counter': { scriptDigest: scriptDigest(A) } } }, byTitle)[0], /names no policy to check/);
  const p = julc('app.P');
  p['x-joust'].params = { type: 'object' };
  const pTitle = checkBundle([entry(p, A)]);
  assert.deepEqual(deploymentProblems({ contracts: { 'app.P': { policy: hashOf(B), scriptDigest: scriptDigest(A) } } }, pTitle), [],
    'an applied script\'s policy is not the unapplied hash');
  assert.match(deploymentProblems({ contracts: { 'app.P': { policy: hashOf(B) } } }, pTitle)[0], /names no script digest to check/);
});

test('#254 C163: a contract or validator named outside ASCII is checked by the writer\'s rule', () => {
  const cafe = entry(julc('app.Café'), A);
  checkOutputs(outputs([cafe], { validators: [{ name: 'Gövernor', script: B }] }));
  // The same names compare as the writer compares them (NFC, case): a decomposed spelling is the same output.
  const decomposed = outputs([cafe]);
  const nfd = 'Cafe\u0301.js';
  decomposed.set(nfd, decomposed.get('Café.js'));
  decomposed.delete('Café.js');
  checkOutputs(decomposed);
  // Still confined: no separators or dots in a name.
  assert.throws(() => checkOutputs(outputs([entry(julc('app.a/b'), A)])), /has no usable contract name/);
  assert.throws(() => checkOutputs(outputs([cafe], { validators: [{ name: '../x', script: B }] })), /no usable name/);
});

// #254 C156, C158: the Vite plugin serves the build's outputs a page imports from the checked snapshot (the dev server's
// activated one under joust dev, one taken per build in `vite build`), and Vite serves no file of the output directory.
function viteProject(t, files) {
  const root = mkdtempSync(join(tmpdir(), 'joust-vite-out-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  writeFileSync(join(root, 'joust.config.json'), JSON.stringify({ out: 'build/joust', network: 'devkit',
    networks: { devkit: { chain: 'http://x.invalid', networkId: 0 } } }));
  mkdirSync(join(root, 'build', 'joust'), { recursive: true });
  mkdirSync(join(root, 'page'));
  writeFileSync(join(root, 'page', 'index.html'), '<script type="module" src="./main.js"></script>');
  writeFileSync(join(root, 'page', 'main.js'), "import { description } from '../build/joust/Counter.js';\nconsole.log(description);\n");
  for (const [name, bytes] of files) writeFileSync(join(root, 'build', 'joust', name), bytes);
  // The project's packages (the client imports @julclang/state-client): this workspace's.
  symlinkSync(fileURLToPath(new URL('../../node_modules', import.meta.url)), join(root, 'node_modules'), 'dir');
  return root;
}

test('#254 C156, C158: vite build takes the outputs a page imports from one checked snapshot', async (t) => {
  const { joust } = await import('../src/vite.js');
  const e = entry(aiken(hashOf(A)), A);
  const files = outputs([e], { over: { 'deployments.devkit.json': JSON.stringify({ network: 'devkit', contracts: { 'app.Counter': {
    policy: hashOf(A), scriptDigest: scriptDigest(A) } } }) } });
  const root = viteProject(t, files);
  const plugin = joust({ root }).find((p) => p.name === 'joust');
  assert.equal(plugin.enforce, 'pre', 'before Vite\'s resolver');
  const config = plugin.config({ root: join(root, 'page') }, { command: 'build', mode: 'production' });
  assert.ok(config.server.fs.deny.some((g) => g.endsWith('/build/joust/**')), JSON.stringify(config.server.fs.deny));
  assert.ok(config.server.fs.deny.includes('.env'), 'Vite\'s defaults kept');
  plugin.configResolved({ base: '/', root: join(root, 'page') });
  plugin.buildStart();
  const ctx = { error: (m) => { throw new Error(m); }, emitFile: () => {} };
  const id = plugin.resolveId('../build/joust/Counter.js', join(root, 'page', 'main.js'));
  assert.equal(id, '\0joust:out/Counter.js');
  plugin.configResolved({ base: '/', root });
  assert.equal(plugin.resolveId('/build/joust/Counter.js', undefined), id, 'root-relative, with the page at the project root');
  plugin.configResolved({ base: '/', root: join(root, 'page') });
  assert.equal(plugin.resolveId(`/@fs${join(root, 'build', 'joust', 'Counter.js')}`, undefined), id, '/@fs/');
  assert.equal(plugin.resolveId('./other.js', join(root, 'page', 'main.js')), null, 'the page\'s own modules are Vite\'s');
  assert.equal(await plugin.load.call(ctx, id), files.get('Counter.js').toString('utf8'));
  // Changed on disk after the snapshot: the build keeps the checked bytes.
  writeFileSync(join(root, 'build', 'joust', 'Counter.js'), '// changed');
  assert.equal(await plugin.load.call(ctx, id), files.get('Counter.js').toString('utf8'));
  await assert.rejects(plugin.load.call(ctx, '\0joust:out/generated/x.js'), /not an output of the checked build/);
  // A new build with a stale client: refused before anything is emitted.
  plugin.buildStart();
  await assert.rejects(plugin.load.call(ctx, id), /Counter\.js or Counter\.d\.ts is not the client .*rebuild with joust build/);
  // A current bundle with an earlier deployment: refused, with the redeploy instruction (C160).
  writeFileSync(join(root, 'build', 'joust', 'Counter.js'), files.get('Counter.js'));
  writeFileSync(join(root, 'build', 'joust', 'deployments.devkit.json'), JSON.stringify({ network: 'devkit', contracts: { 'app.Counter': {
    policy: hashOf(A), scriptDigest: scriptDigest(B) } } }));
  plugin.buildStart();
  await assert.rejects(plugin.load.call(ctx, '\0joust:network'), /is not a deployment of this build: .*Redeploy \(joust deploy --network devkit\)/);
});

test('#254 C156: under joust dev, Vite serves outputs from the activated snapshot and no file of the output directory', async (t) => {
  const { createServer } = await import('vite');
  const { joust } = await import('../src/vite.js');
  const files = outputs([entry(aiken(hashOf(A)), A)]);
  const root = viteProject(t, files);
  // The dev server's registry (dev.js): this output directory's activated snapshot.
  const snapshots = (globalThis[Symbol.for('@julclang/joust.dev-snapshots')] ??= new Map());
  const out = join(root, 'build', 'joust');
  const key = realpathSync.native(out);
  snapshots.set(key, { current: () => ({ files, generation: 1 }), listeners: new Set() });
  t.after(() => snapshots.delete(key));
  // Changed after activation.
  writeFileSync(join(out, 'Counter.js'), 'export const description = "changed";\n');
  writeFileSync(join(out, 'Counter.plutus'), B);
  const vite = await createServer({ root: join(root, 'page'), configFile: false, logLevel: 'silent', appType: 'spa',
    optimizeDeps: { noDiscovery: true, include: [] }, server: { middlewareMode: true, hmr: false, ws: false, watch: null },
    plugins: joust({ root }) });
  t.after(() => vite.close());
  const { createServer: http } = await import('node:http');
  const server = http((req, res) => vite.middlewares(req, res, () => { res.statusCode = 404; res.end('next'); }));
  await new Promise((ok) => server.listen(0, '127.0.0.1', ok));
  t.after(() => {
    server.closeAllConnections();
    server.close();
  });
  const base = `http://127.0.0.1:${server.address().port}`;
  const get = async (url) => {
    const r = await fetch(base + url);
    return { status: r.status, text: await r.text() };
  };
  const main = await get('/main.js');
  const imported = /from\s+["']([^"']*Counter\.js)["']/.exec(main.text)?.[1];
  assert.ok(imported?.includes('joust:out'), main.text);
  const client = await get(imported);
  assert.equal(client.status, 200);
  assert.ok(client.text.includes(JSON.stringify(JSON.parse(files.get('Counter.json').toString('utf8')))), 'the activated client');
  assert.ok(!client.text.includes('changed'));
  // A file of the output directory itself: refused (server.fs.deny), by its path or its real path.
  for (const dir of [out, realpathSync(out)]) {
    const r = await get('/@fs' + join(dir, 'Counter.plutus'));
    assert.notEqual(r.status, 200, `${dir}: ${r.text.slice(0, 80)}`);
    // A module of it by that path is the snapshot's, never the changed file.
    const m = await get('/@fs' + join(dir, 'Counter.js') + '?raw');
    assert.ok(m.status !== 200 || !m.text.includes('changed'), m.text.slice(0, 120));
  }
});

test('#254 C166: concurrent loads of one build share one checked snapshot', async (t) => {
  const fs = (await import('node:fs')).default;
  const { syncBuiltinESMExports } = await import('node:module');
  const { joust } = await import('../src/vite.js');
  const e = entry(aiken(hashOf(A)), A);
  const files = outputs([e], { over: { 'deployments.devkit.json': JSON.stringify({ network: 'devkit', contracts: { 'app.Counter': {
    policy: hashOf(A), scriptDigest: scriptDigest(A) } } }) } });
  const root = viteProject(t, files);
  const out = join(root, 'build', 'joust');
  const plugin = joust({ root }).find((p) => p.name === 'joust');
  plugin.config({ root: join(root, 'page') }, { command: 'build', mode: 'production' });
  plugin.configResolved({ base: '/', root: join(root, 'page') });
  plugin.buildStart();
  const ctx = { error: (m) => { throw new Error(m); }, emitFile: () => {} };
  // Every read of the output directory, counted.
  let reads = 0;
  const readdir = fs.readdirSync;
  fs.readdirSync = function (p, ...rest) {
    if (String(p) === out) reads++;
    return readdir.call(this, p, ...rest);
  };
  syncBuiltinESMExports();
  try {
    const [client, description, network] = await Promise.all([plugin.load.call(ctx, '\0joust:out/Counter.js'),
      plugin.load.call(ctx, plugin.resolveId.call(ctx, '\0joust:out/Counter.json')), plugin.load.call(ctx, '\0joust:network')]);
    assert.equal(client, files.get('Counter.js').toString('utf8'));
    // A JSON output is the plugin's module (#254 C185), of the snapshot's bytes.
    assert.equal(description, `export default JSON.parse(${JSON.stringify(files.get('Counter.json').toString('utf8'))});\n`);
    assert.ok(network.includes(scriptDigest(A)));
  } finally {
    fs.readdirSync = readdir;
    syncBuiltinESMExports();
  }
  assert.equal(reads, 1, 'one snapshot for the whole build');
});

test('#254 C167: the generation module refuses modules of two generations in one page', async () => {
  const { joust } = await import('../src/vite.js');
  const plugin = joust({ root: tmpdir() }).find((p) => p.name === 'joust');
  assert.equal(plugin.resolveId('virtual:joust/generation'), '\0joust:generation');
  const code = await plugin.load.call({}, '\0joust:generation');
  const { generation } = await import('data:text/javascript,' + encodeURIComponent(code));
  generation(3);
  generation(3);
  assert.throws(() => generation(4), /the build changed while the page loaded \(generation 3, then 4\): reload the page/);
});

test('#254 C168: a publicDir that overlaps the output directory is refused', async (t) => {
  const { joust } = await import('../src/vite.js');
  const root = viteProject(t, outputs([entry(julc(), A)]));
  const plugin = joust({ root }).find((p) => p.name === 'joust');
  plugin.config({ root: join(root, 'page') }, { command: 'serve', mode: 'development' });
  for (const pub of [join(root, 'build', 'joust'), join(root, 'build'), join(root, 'build', 'joust', 'generated')]) {
    assert.throws(() => plugin.configResolved({ base: '/', root: join(root, 'page'), publicDir: pub }), /publicDir .* overlaps JOUST's output directory/, pub);
  }
  plugin.configResolved({ base: '/', root: join(root, 'page'), publicDir: join(root, 'page', 'public') });
  plugin.configResolved({ base: '/', root: join(root, 'page'), publicDir: '' });
});

/** A Vite dev server (middleware mode) for {@code root}'s page behind node:http, with a fetch for it. */
async function viteServer(t, root, { watch = null, plugins = [] } = {}) {
  const { createServer } = await import('vite');
  const { joust } = await import('../src/vite.js');
  const vite = await createServer({ root: join(root, 'page'), configFile: false, logLevel: 'silent', appType: 'spa',
    optimizeDeps: { noDiscovery: true, include: [] }, server: { middlewareMode: true, hmr: false, ws: false, watch },
    plugins: [...joust({ root }), ...plugins] });
  t.after(() => vite.close());
  const { createServer: http } = await import('node:http');
  const server = http((req, res) => vite.middlewares(req, res, (err) => {
    res.statusCode = err ? 500 : 404;
    res.end(err ? String(err.message ?? err) : 'next');
  }));
  await new Promise((ok) => server.listen(0, '127.0.0.1', ok));
  t.after(() => {
    server.closeAllConnections();
    server.close();
  });
  const base = `http://127.0.0.1:${server.address().port}`;
  const get = async (url) => {
    const r = await fetch(base + url);
    return { status: r.status, text: await r.text() };
  };
  return { vite, get };
}

const CLIENT = '/@id/__x00__joust:out/Counter.js';
const NETWORK = '/@id/__x00__joust:network';

test('#254 C167: under joust dev, an activation drops the modules of the last generation; each carries its generation', async (t) => {
  const genA = outputs([entry(aiken(hashOf(A)), A)]);
  const genB = outputs([entry(aiken(hashOf(B)), B)]);
  const root = viteProject(t, genA);
  const snapshots = (globalThis[Symbol.for('@julclang/joust.dev-snapshots')] ??= new Map());
  // The dev server registers its output directory by its real path; the plugin's root here is not one (on macOS,
  // /var is /private/var), as a project's vite.config.js may name it.
  const out = realpathSync.native(join(root, 'build', 'joust'));
  let current = { files: genA, generation: 1 };
  const listeners = new Set();
  snapshots.set(out, { current: () => current, listeners });
  t.after(() => snapshots.delete(out));
  const { get } = await viteServer(t, root);
  assert.equal(listeners.size, 1, 'the plugin listens for activations');
  const first = await get(CLIENT);
  assert.equal(first.status, 200);
  assert.ok(first.text.includes(hashOf(A)) && !first.text.includes(hashOf(B)));
  assert.match(first.text, /__joustGeneration\(1\)/);
  assert.match(first.text, /from\s+["']\/@id\/__x00__joust:generation["']/, 'the generation module by a URL a browser loads');
  assert.match((await get(NETWORK)).text, /generation=1/);
  // The dev server activates generation 2 and tells the plugin.
  current = { files: genB, generation: 2 };
  for (const l of listeners) l();
  const second = await get(CLIENT);
  assert.ok(second.text.includes(hashOf(B)) && !second.text.includes(hashOf(A)), 'the new generation\'s client');
  assert.match(second.text, /__joustGeneration\(2\)/);
  const network = (await get(NETWORK)).text;
  assert.match(network, /__joustGeneration\(2\)/);
  assert.match(network, /generation=2/);
});

test('#254 C171: Vite on its own checks the selected network\'s deployment and keeps one snapshot until the directory changes', async (t) => {
  const record = (s) => JSON.stringify({ network: 'devkit', contracts: { 'app.Counter': { policy: hashOf(s), scriptDigest: scriptDigest(s) } } });
  const genA = outputs([entry(aiken(hashOf(A)), A)], { over: { 'deployments.devkit.json': record(B) } });
  const root = viteProject(t, genA);
  const out = join(root, 'build', 'joust');
  const { vite, get } = await viteServer(t, root, { watch: {} });
  // Generation A's client beside a deployment of B: refused, with the redeploy instruction.
  assert.notEqual((await get(CLIENT)).status, 200);
  await assert.rejects(vite.transformRequest('\0joust:out/Counter.js'), /is not a deployment of this build: .*Redeploy/);
  // Redeployed: the refusal was not kept; the snapshot is checked again.
  writeFileSync(join(out, 'deployments.devkit.json'), record(A));
  const ok = await get(CLIENT);
  assert.equal(ok.status, 200, ok.text.slice(0, 200));
  assert.ok(ok.text.includes(hashOf(A)));
  assert.match(ok.text, /__joustGeneration\((\d+)\)/);
  const g = Number(/__joustGeneration\((\d+)\)/.exec(ok.text)[1]);
  // C178: the network module is built from the same checked snapshot, with the same generation, and names the engine
  // this server serves.
  const network = (await get(NETWORK)).text;
  assert.match(network, new RegExp(`__joustGeneration\\(${g}\\)`));
  assert.ok(network.includes(scriptDigest(A)) && network.includes(hashOf(A)) && !network.includes(scriptDigest(B)), network.slice(0, 300));
  assert.ok(!network.includes('fetch('), 'nothing fetched from elsewhere');
  const engineUrl = /"url":"([^"]+)"/.exec(network)[1];
  const engine = await get(engineUrl);
  assert.equal(engine.status, 200, engineUrl);
  // A rebuild (generation B, deployed): the directory changed, so a new generation is checked and served.
  const genB = outputs([entry(aiken(hashOf(B)), B)], { over: { 'deployments.devkit.json': record(B) } });
  for (const [name, bytes] of genB) writeFileSync(join(out, name), bytes);
  let next = ok;
  for (let i = 0; i < 50 && !next.text.includes(hashOf(B)); i++) {
    await new Promise((r) => setTimeout(r, 200));
    next = await get(CLIENT);
  }
  assert.ok(next.text.includes(hashOf(B)), next.text.slice(0, 200));
  const later = Number(/__joustGeneration\((\d+)\)/.exec(next.text)[1]);
  assert.ok(later > g, 'a later generation');
  const network2 = (await get(NETWORK)).text;
  assert.match(network2, new RegExp(`__joustGeneration\\(${later}\\)`));
  assert.ok(network2.includes(scriptDigest(B)) && !network2.includes(scriptDigest(A)), 'the new snapshot\'s deployment');
});

/** Evaluates transformed modules in one realm, each importing the one generation module (as a page's modules do). */
async function evaluate(generationCode, modules) {
  const nonce = `// ${Math.random()}\n`;
  const generation = 'data:text/javascript,' + encodeURIComponent(nonce + generationCode);
  const results = [];
  for (const code of modules) {
    const rewritten = code.replace(/from\s+["']\/@id\/__x00__joust:generation["']/g, `from ${JSON.stringify(generation)}`)
      .replace(/\/\/# sourceMappingURL=.*$/m, '');
    try {
      results.push(await import('data:text/javascript,' + encodeURIComponent(nonce + rewritten)));
    } catch (e) {
      results.push(e);
    }
  }
  return results;
}

test('#254 C177: every module of the snapshot carries its generation (JSON too); modules from both sides of an activation refuse to run together', async (t) => {
  const record = (s) => JSON.stringify({ network: 'devkit', contracts: { 'app.Counter': { policy: hashOf(s), scriptDigest: scriptDigest(s) } } });
  const genA = outputs([entry(aiken(hashOf(A)), A)], { over: { 'deployments.devkit.json': record(A) } });
  const genB = outputs([entry(aiken(hashOf(B)), B)], { over: { 'deployments.devkit.json': record(B) } });
  const root = viteProject(t, genA);
  const snapshots = (globalThis[Symbol.for('@julclang/joust.dev-snapshots')] ??= new Map());
  const out = realpathSync.native(join(root, 'build', 'joust'));
  let current = { files: genA, generation: 1 };
  const listeners = new Set();
  snapshots.set(out, { current: () => current, listeners });
  t.after(() => snapshots.delete(out));
  const { get } = await viteServer(t, root);
  const generationCode = (await get('/@id/__x00__joust:generation')).text;
  const description = (await get('/@id/__x00__joust:out/Counter.json?import')).text;
  const deployment = (await get('/@id/__x00__joust:out/deployments.devkit.json?import')).text;
  assert.match(description, /__joustGeneration\(1\)/, 'a JSON module carries its generation');
  assert.match(deployment, /__joustGeneration\(1\)/);
  // Of one generation: they run together.
  const [d, r] = await evaluate(generationCode, [description, deployment]);
  for (const m of [d, r]) if (m instanceof Error) throw m;
  assert.equal(r.default.contracts['app.Counter'].policy, hashOf(A));
  // An activation; a module of the new generation beside one of the last: refused.
  current = { files: genB, generation: 2 };
  for (const l of listeners) l();
  const bundle = (await get('/@id/__x00__joust:out/contracts.json?import')).text;
  assert.match(bundle, /__joustGeneration\(2\)/);
  const [old, fresh] = await evaluate(generationCode, [description, bundle]);
  if (old instanceof Error) throw old;
  assert.match(String(fresh), /the build changed while the page loaded \(generation 1, then 2\): reload the page/);
  // Only clients and JSON become modules.
  assert.notEqual((await get('/@id/__x00__joust:out/Counter.plutus?import')).status, 200);
});

test('#254 C185: a load binds its content and generation together; a transform held across an activation keeps both', async (t) => {
  const record = (s) => JSON.stringify({ network: 'devkit', contracts: { 'app.Counter': { policy: hashOf(s), scriptDigest: scriptDigest(s) } } });
  const genA = outputs([entry(aiken(hashOf(A)), A)], { over: { 'deployments.devkit.json': record(A) } });
  const genB = outputs([entry(aiken(hashOf(B)), B)], { over: { 'deployments.devkit.json': record(B) } });
  const root = viteProject(t, genA);
  const snapshots = (globalThis[Symbol.for('@julclang/joust.dev-snapshots')] ??= new Map());
  const out = realpathSync.native(join(root, 'build', 'joust'));
  let current = { files: genA, generation: 1 };
  const listeners = new Set();
  snapshots.set(out, { current: () => current, listeners });
  t.after(() => snapshots.delete(out));
  // Holds the first transform of each module until a second transform of it has started (or 5 s).
  const held = new Map();
  const hold = {
    name: 'hold',
    transform(code, id) {
      if (!id.startsWith('\0joust:out/')) return null;
      const h = held.get(id);
      if (!h) {
        let release;
        const gate = new Promise((ok) => { release = ok; });
        const timer = setTimeout(() => release(), 5000);
        held.set(id, { release: () => { clearTimeout(timer); release(); } });
        return gate.then(() => null);
      }
      h.release();
      return null;
    },
  };
  const { get } = await viteServer(t, root, { plugins: [hold] });
  const generationOf = (text) => Number(/__joustGeneration\((\d+)\)/.exec(text)?.[1]);
  for (const url of ['/@id/__x00__joust:out/Counter.json?import', '/@id/__x00__joust:out/Counter.js']) {
    const first = get(url);
    while (held.size === 0) await new Promise((ok) => setTimeout(ok, 10));
    // An activation while the first response is held; then the same module again.
    current = { files: current.generation === 1 ? genB : genA, generation: current.generation + 1 };
    for (const l of listeners) l();
    const second = await get(url);
    const r1 = await first;
    assert.equal(r1.status, 200, r1.text.slice(0, 200));
    assert.equal(second.status, 200, second.text.slice(0, 200));
    const [oldScript, newScript] = current.generation === 2 ? [A, B] : [B, A];
    assert.equal(generationOf(r1.text), current.generation - 1, `${url}: the held response keeps its own generation`);
    assert.ok(r1.text.includes(hashOf(oldScript)) && !r1.text.includes(hashOf(newScript)), `${url}: and its own content`);
    assert.equal(generationOf(second.text), current.generation, url);
    assert.ok(second.text.includes(hashOf(newScript)) && !second.text.includes(hashOf(oldScript)), url);
    held.clear();
  }
});

test('#254 C187: after a first build that failed, Vite serves no file of the output directory by either spelling, and a publicDir by its real path is refused', async (t) => {
  const root = viteProject(t, []);
  rmSync(join(root, 'build', 'joust'), { recursive: true });   // the first build failed: no output directory
  const realRoot = realpathSync.native(root);
  const { joust } = await import('../src/vite.js');
  const plugin = joust({ root }).find((p) => p.name === 'joust');
  plugin.config({ root: join(root, 'page') }, { command: 'serve', mode: 'development' });
  for (const pub of [join(realRoot, 'build'), join(realRoot, 'build', 'joust')]) {
    assert.throws(() => plugin.configResolved({ base: '/', root: join(root, 'page'), publicDir: pub }), /publicDir .* overlaps JOUST's output directory/, pub);
  }
  const snapshots = (globalThis[Symbol.for('@julclang/joust.dev-snapshots')] ??= new Map());
  const key = outputKey(join(root, 'build', 'joust'));
  let current = null;
  const listeners = new Set();
  snapshots.set(key, { current: () => current, listeners });
  t.after(() => snapshots.delete(key));
  const { get } = await viteServer(t, root);
  // The next build succeeds: the directory appears and the snapshot activates.
  const files = outputs([entry(julc(), A)]);
  mkdirSync(join(root, 'build', 'joust'));
  for (const [name, bytes] of files) writeFileSync(join(root, 'build', 'joust', name), bytes);
  current = { files, generation: 1 };
  for (const l of listeners) l();
  assert.equal((await get(CLIENT)).status, 200, 'the activated snapshot is served');
  for (const dir of [root, realRoot]) {
    for (const f of ['Counter.plutus', 'contracts.json']) {
      const r = await get(`/@fs${join(dir, 'build', 'joust', f)}`);
      assert.notEqual(r.status, 200, `${dir}: ${f} is not served from the directory`);
    }
  }
});
