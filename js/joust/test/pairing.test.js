// Issue #248 (ADR-0026 D6): the npm dev server and the Vite plugin check each Aiken description against the unapplied
// script beside it (src/pairing.js). The dev server's use is dev-stage.test.js; this is the check itself and the Vite
// plugin's refusal of a crossed bundle at `vite build`.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { blake2b256Hex, plutusScriptHash } from '@julclang/state-client';
import { generate } from '@julclang/state-client/codegen';
import { checkBundle, checkOutputs, checkPair, deploymentProblems, unappliedHash } from '../src/pairing.js';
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
  })) }));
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
  const manifest = (title, script) => ({ manifest: 2, contract: title, script: blake2b256Hex(script) });
  const julcEntry = { ...entry(julc(), A), manifest: manifest('app.Counter', A) };
  checkBundle([julcEntry]);
  checkOutputs(outputs([julcEntry]));
  // The inverse crossing: the JuLC description, manifest and build record kept, the Aiken build's script swapped in.
  assert.throws(() => checkBundle([{ ...julcEntry, script: B }]), /program manifest was made for another script: a crossed bundle|program manifest was made for another script/);
  assert.throws(() => checkBundle([{ ...julcEntry, manifest: manifest('app.Other', A) }]), /program manifest is "app\.Other"'s/);
  assert.throws(() => checkBundle([{ ...julcEntry, manifest: [] }]), /not an object/);
  // Without a manifest (joust.transitions=false), the lock still names the script: the swapped script is refused there.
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
  checkOutputs(outputs([entry(aiken(hashOf(A)), A), julcEntry].map((e, i) => (i ? { ...e, description: JSON.stringify(julc('app.J')),
    manifest: manifest('app.J', A) } : e))));
});

test('#254 C160: the active deployment record must be of the checked bundle; superseded records are history', () => {
  const e = entry(aiken(hashOf(A)), A);
  const record = (contracts, extra = {}) => ({ 'deployments.devkit.json': JSON.stringify({ contracts, ...extra }) });
  const ok = record({ 'app.Counter': { policy: hashOf(A), scriptDigest: scriptDigest(A) } },
    { superseded: [{ title: 'app.Counter', policy: hashOf(B), scriptDigest: scriptDigest(B) }] });
  checkOutputs(outputs([e], { over: ok }), { network: 'devkit' });
  // An earlier build's deployment beside the current bundle: refused, with the redeploy instruction.
  const earlier = record({ 'app.Counter': { policy: hashOf(B), scriptDigest: scriptDigest(B) } });
  assert.throws(() => checkOutputs(outputs([e], { over: earlier }), { network: 'devkit' }),
    /deployments\.devkit\.json is not a deployment of this build: app\.Counter was deployed from another script\. Redeploy \(joust deploy --network devkit\)/);
  // Without the network (before a deploy), it is not checked; another network's record never is.
  checkOutputs(outputs([e], { over: earlier }));
  checkOutputs(outputs([e], { over: { 'deployments.preview.json': JSON.stringify({ contracts: { 'app.Counter': { scriptDigest: 'x' } } }) } }),
    { network: 'devkit' });
  // The record found whatever its case (a file system that ignores case reads it for this network).
  assert.throws(() => checkOutputs(outputs([e], { over: { 'deployments.DevKit.json': JSON.stringify({ contracts: { 'app.Counter': {
    scriptDigest: scriptDigest(B) } } }) } }), { network: 'devkit' }), /is not a deployment of this build/);
  // A record by policy (an earlier JOUST, no digest); a contract no longer built; nothing to check.
  const byTitle = checkBundle([e]);
  assert.deepEqual(deploymentProblems({ contracts: { 'app.Counter': { policy: hashOf(A) } } }, byTitle), []);
  assert.match(deploymentProblems({ contracts: { 'app.Counter': { policy: hashOf(B) } } }, byTitle)[0], /at another script/);
  assert.match(deploymentProblems({ contracts: { 'app.Gone': { scriptDigest: scriptDigest(A) } } }, byTitle)[0], /not a contract of this build/);
  assert.match(deploymentProblems({ contracts: { 'app.Counter': {} } }, byTitle)[0], /neither a script digest nor a policy/);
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
  const files = outputs([e], { over: { 'deployments.devkit.json': JSON.stringify({ contracts: { 'app.Counter': { policy: hashOf(A),
    scriptDigest: scriptDigest(A) } } }) } });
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
  writeFileSync(join(root, 'build', 'joust', 'deployments.devkit.json'), JSON.stringify({ contracts: { 'app.Counter': {
    scriptDigest: scriptDigest(B) } } }));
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
  snapshots.set(out, () => files);
  t.after(() => snapshots.delete(out));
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
