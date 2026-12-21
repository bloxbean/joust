import { test } from 'node:test';
import { request as httpRequest } from 'node:http';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, realpathSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { dev } from '../src/dev.js';
import { stageDevelopment } from '../src/dev-stage.js';
import { artifactWriter } from '../src/artifacts.js';
import { generate } from '@julclang/state-client/codegen';
import { unappliedHash } from '../src/pairing.js';
import { outputKey } from '../src/snapshot.js';

// Scripts as contracts.json holds them (the CBOR byte string of a program's CBOR).
const scriptOf = (inner) => (0x40 + inner.length / 2).toString(16) + inner;
const AA = scriptOf('01020304'), BB = scriptOf('05060708');

// A real description (the market example's) under another title: the snapshot regenerates each client from it (#254 C158).
const MARKET = JSON.parse(readFileSync(new URL('../../state-client/test/fixtures/market.description.json', import.meta.url), 'utf8'));
function described(title, onchain) {
  const d = structuredClone(MARKET);
  d.preamble.title = title;
  d['x-joust'].contract = title.split('.').pop();
  d['x-joust'].package = title.slice(0, title.lastIndexOf('.'));
  if (onchain) d['x-joust'].onchain = onchain;
  return JSON.stringify(d);
}

/**
 * Writes a build into {@code dir} as build.js does: each contract's flat artifacts (its description, script and client,
 * or {@code flat}'s replacements), the bundle, the validator list and the lock (its outputs and contracts).
 */
function writeBuild(dir, contracts, validators = [], flat = {}) {
  const files = artifactWriter(dir, assert.fail);
  for (const c of contracts) {
    const d = JSON.parse(c.description);
    const name = d['x-joust'].contract;
    const { js, dts } = generate(d);
    files.write(name + '.plutus', flat.script ?? c.script);
    files.write(name + '.json', flat.description ?? c.description);
    files.write(name + '.js', js);
    files.write(name + '.d.ts', dts);
  }
  for (const v of validators) files.write(v.name + '.plutus', v.script);
  writeFileSync(join(dir, 'contracts.json'), JSON.stringify(contracts));
  writeFileSync(join(dir, 'validators.json'), JSON.stringify(validators));
  writeFileSync(join(dir, 'joust.lock.json'), JSON.stringify({ outputs: files.finish(), contracts: Object.fromEntries(contracts.map((c) =>
    [JSON.parse(c.description).preamble.title, { scriptHash: JSON.parse(c.description)['x-joust'].params ? '' : unappliedHash(c.script),
      ...(c.built?.onchain ? { onchain: c.built.onchain } : {}) }])),
    ...(validators.length ? { validators: Object.fromEntries(validators.map((v) => [`${v.package}.${v.name}`,
      { purpose: v.purpose, scriptHash: v.scriptHash }])) } : {}) }));
}

test('failed deploy, runtime creation or publication leaves the last good generation serving', async t => {
  const root = mkdtempSync(join(tmpdir(), 'joust-stage-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const out = join(root, 'build/joust');
  const record = 'deployments.preview.json';
  const read = file => readFileSync(join(out, file), 'utf8');
  let live, value = 'one', fail;
  const rebuild = () => stageDevelopment({
    root, out, network: 'preview', log: () => {},
    build: async dir => {
      const files = artifactWriter(dir, () => {});
      files.write('Client.js', value);
      files.write('Client.plutus', value);
      mkdirSync(join(dir, 'generated'));
      writeFileSync(join(dir, 'generated/Client.java'), value);
      if (value === 'one') files.write('Old.js', value);
      writeFileSync(join(dir, 'contracts.json'), value);
      writeFileSync(join(dir, 'joust.lock.json'), JSON.stringify({ outputs: files.finish() }));
      if (fail === 'publish') writeFileSync(join(dir, 'Z.plutus'), value);
      return { ok: fail !== 'build' };
    },
    prepare: async dir => {
      if (live) {
        assert.equal(read('Client.js'), 'one');
        assert.equal(readFileSync(join(dir, record), 'utf8'), 'one');
        assert.equal(live.service(), 'one');
      }
      if (fail === 'deploy') throw new Error('deploy failed');
      writeFileSync(join(dir, record), value);
      if (fail === 'runtime') throw new Error('runtime failed');
      const bundle = readFileSync(join(dir, 'contracts.json'), 'utf8');
      return { service: () => bundle, deployed: value };
    },
    activate: next => {
      if (fail === 'activate') throw new Error('activation failed');
      live = next;
    },
  });
  await rebuild();
  writeFileSync(join(out, 'keep.txt'), 'mine');
  mkdirSync(join(out, 'Z.plutus'));
  value = 'two';
  const outputs = [record, 'Client.js', 'Client.plutus', 'generated/Client.java', 'contracts.json'];
  const lock = read('joust.lock.json');
  const errors = { deploy: /deploy failed/, runtime: /runtime failed/, publish: /unexpected output type/, activate: /activation failed/ };
  for (fail of ['build', ...Object.keys(errors)]) {
    if (fail === 'build') assert.equal(await rebuild(), false);
    else await assert.rejects(rebuild(), errors[fail]);
    for (const file of [...outputs, 'Old.js']) assert.equal(read(file), 'one');
    assert.equal(read('joust.lock.json'), lock);
    assert.equal(live.service(), 'one');
    assert.equal(live.deployed, 'one');
    assert.deepEqual(readdirSync(join(root, 'build')), ['joust']);
  }
  fail = null;
  await rebuild();
  assert.equal(live.service(), 'two');
  assert.equal(live.deployed, 'two');
  for (const file of outputs) assert.equal(read(file), 'two');
  assert.ok(!readdirSync(out).includes('Old.js'));
  assert.equal(read('keep.txt'), 'mine');
});

test('an external deployment update wins over an in-flight candidate', async t => {
  const out = mkdtempSync(join(tmpdir(), 'joust-external-'));
  t.after(() => rmSync(out, { recursive: true, force: true }));
  const file = join(out, 'deployments.preview.json');
  await assert.rejects(stageDevelopment({
    out, network: 'preview', log: () => {},
    build: async () => ({ ok: true }),
    prepare: async () => writeFileSync(file, 'concurrent'),
    activate: () => assert.fail('must not activate'),
  }), /changed during redeploy/);
  assert.equal(readFileSync(file, 'utf8'), 'concurrent');
});

test('dev refuses to start without a source directory to watch', async t => {
  const root = mkdtempSync(join(tmpdir(), 'joust-source-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  await assert.rejects(dev({ root, config: { contracts: 'absent' } }), /no contracts directory.*absent/);
});

test('dev serves the same scripts, deployment and clock to Vite and prepare across a failed redeploy', async t => {
  const root = mkdtempSync(join(tmpdir(), 'joust-http-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const net = { chain: 'http://chain.invalid', networkId: 0, clock: { zeroSlot: 0, zeroTimeMs: 1000, slotLengthMs: 1000 } };
  const config = { contracts: 'contracts', out: 'custom', network: 'devkit', networks: { devkit: net } };
  mkdirSync(join(root, config.contracts));
  mkdirSync(join(root, config.out));
  const record = join(root, config.out, 'deployments.devkit.json');
  writeFileSync(record, 'unreadable');
  const request = globalThis.fetch;
  t.mock.method(globalThis, 'fetch', async url => {
    assert.equal(url, net.chain + '/blocks/latest');
    return new Response('{}');
  });
  let script = AA, failure = 'build';
  const logs = [];
  const server = await dev({ root, config, log: line => logs.push(line), port: 0 }, {
    getEngineFiles: () => ({ script: {}, wasm: {} }),
    wallet: {},
    compile: ({ out, sourceOut }) => {
      if (failure === 'build') throw new Error('bad source');
      assert.equal(sourceOut, config.out);
      // Every flat artifact the bundle and the validator list name (#254 C144, C158: the snapshot requires them).
      writeBuild(join(root, out), [{ description: described('app.Counter'), script }], [{ name: 'Guardian', script }]);
      return { ok: true };
    },
    runtime: ({ deployments, contracts, validators, clock }) => {
      const policy = unappliedHash(contracts[0].script);
      if (!deployments) return { ensureDeployment: () => ({ policy, address: policy, referenceScripts: [policy] }) };
      if (failure === 'runtime') throw new Error('service unavailable');
      return { service: { prepare: () => ({ deployments, contracts, validators, clock }) } };
    },
  });
  t.after(() => server.close());
  const get = (path, options) => request(server.url + '/joust/' + path, options);
  const verify = async (expected, zeroTimeMs) => {
    const legacy = await (await get('network.json')).json();
    const bundle = await (await get('network.json?bundle')).json();
    const prepared = await (await get('service/prepare', { method: 'POST', body: '{}' })).json();
    const saved = JSON.parse(readFileSync(record));
    assert.equal(legacy.contracts, '/joust/contracts.json');
    assert.equal(legacy.clock.zeroTimeMs, zeroTimeMs);
    assert.deepEqual(legacy.clock, saved.clock);
    assert.deepEqual(legacy.deployments, saved.contracts);
    assert.equal(legacy.deployments['app.Counter'].policy, unappliedHash(expected));
    assert.equal(bundle.contracts[0].script, expected);
    assert.equal(bundle.validators[0].script, expected);
    assert.equal(await (await get('Counter.plutus')).text(), expected);
    assert.deepEqual(prepared, { clock: legacy.clock, deployments: legacy.deployments,
      contracts: bundle.contracts, validators: bundle.validators });
    assert.deepEqual(bundle.clock, prepared.clock);
    assert.deepEqual(bundle.deployments, prepared.deployments);
    return saved;
  };
  assert.ok(logs.includes('build failed: bad source'));
  assert.equal((await get('network.json?bundle')).status, 503);
  failure = null;
  await server.rebuild();
  await verify(AA, 1000);
  const recovery = logs.find(line => line.includes('kept as ')).split('kept as ')[1];
  assert.equal(readFileSync(recovery, 'utf8'), 'unreadable');
  assert.ok(logs.includes('wrote ' + record));
  script = BB;
  net.clock = { ...net.clock, zeroTimeMs: 2000 };
  failure = 'runtime';
  logs.length = 0;
  await server.rebuild();
  assert.ok(logs.includes('deploy failed: service unavailable'));
  assert.ok(!logs.some(line => line.startsWith('wrote ')));
  await verify(AA, 1000);
  failure = null;
  await server.rebuild();
  const saved = await verify(BB, 2000);
  assert.deepEqual(saved.superseded.map(d => d.policy), [unappliedHash(AA)]);
  // #254 C167: a page's network module asks for its clients' generation (the second activation here); another is refused.
  assert.equal((await get('network.json?bundle&generation=2')).status, 200);
  const stale = await get('network.json?bundle&generation=1');
  assert.equal(stale.status, 409);
  assert.match(await stale.text(), /the build changed while the page loaded \(generation 1, now 2\): reload the page/);
});

test('#254 C168: joust dev refuses a project Vite config without the JOUST plugin; with it, Vite serves the page', async t => {
  const root = mkdtempSync(join(tmpdir(), 'joust-vitecfg-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const net = { chain: 'http://chain.invalid', networkId: 0, clock: { zeroSlot: 0, zeroTimeMs: 1000, slotLengthMs: 1000 } };
  const config = { contracts: 'contracts', out: 'build/joust', network: 'devkit', networks: { devkit: net } };
  writeFileSync(join(root, 'joust.config.json'), JSON.stringify(config));
  mkdirSync(join(root, config.contracts));
  mkdirSync(join(root, config.out), { recursive: true });
  mkdirSync(join(root, 'page'));
  writeFileSync(join(root, 'page', 'index.html'), '<p>page</p>');
  const JS = new URL('../../', import.meta.url).pathname;
  mkdirSync(join(root, 'node_modules', '@julclang'), { recursive: true });
  symlinkSync(join(JS, 'node_modules', 'vite'), join(root, 'node_modules', 'vite'), 'dir');
  symlinkSync(join(JS, 'joust'), join(root, 'node_modules', '@julclang', 'joust'), 'dir');
  t.mock.method(globalThis, 'fetch', async () => new Response('{}'));
  const fakes = {
    getEngineFiles: () => ({ script: {}, wasm: {} }),
    wallet: {},
    compile: ({ out }) => {
      writeBuild(join(root, out), [{ description: described('app.Counter'), script: AA }]);
      return { ok: true };
    },
    runtime: ({ deployments, contracts }) => {
      const policy = unappliedHash(contracts[0].script);
      if (!deployments) return { ensureDeployment: () => ({ policy, address: policy, referenceScripts: [policy] }) };
      return { service: { prepare: () => ({}) } };
    },
  };
  writeFileSync(join(root, 'vite.config.js'), 'export default {};\n');
  await assert.rejects(dev({ root, config, log: () => {}, port: 0 }, fakes),
    /vite\.config\.js does not use the JOUST Vite plugin: add joust\(\) from '@julclang\/joust\/vite' to its plugins/);
  assert.equal([...(globalThis[Symbol.for('@julclang/joust.dev-snapshots')]?.keys() ?? [])].some((k) => k.endsWith(join('joust-vitecfg-' + root.split('joust-vitecfg-')[1], config.out))), false,
    'nothing left registered');
  writeFileSync(join(root, 'vite.config.js'), "import { joust } from '@julclang/joust/vite';\n"
    + `export default { plugins: [joust({ root: ${JSON.stringify(root)} })] };\n`);
  const logs = [];
  const server = await dev({ root, config, log: (l) => logs.push(l), port: 0 }, fakes);
  t.after(() => server.close());
  assert.ok(logs.includes('serving the page with Vite'), logs.join('\n'));
});

test('a save during the initial compile queues another build', async t => {
  const root = mkdtempSync(join(tmpdir(), 'joust-first-save-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const net = { chain: 'http://chain.invalid', networkId: 0, clock: {} };
  const config = { contracts: 'contracts', out: 'custom', network: 'test', networks: { test: net } };
  mkdirSync(join(root, config.contracts));
  t.mock.method(globalThis, 'fetch', async () => new Response('{}'));
  const saved = Promise.withResolvers();
  let builds = 0, timeout;
  const server = await dev({ root, config, port: 0, log: line => {
    if (line.includes('changed: rebuilding')) saved.resolve();
  } }, {
    getEngineFiles: () => ({ script: {}, wasm: {} }),
    compile: async () => {
      if (++builds === 1) {
        writeFileSync(join(root, 'contracts', 'Counter.java'), 'edit');
        timeout = setTimeout(saved.resolve, 5000);
        await saved.promise;
        clearTimeout(timeout);
      }
      return { ok: false };
    },
  });
  t.after(() => server.close());
  assert.equal(builds, 2);
});

// Issue #248 (ADR-0026 D6): joust dev checks each Aiken description against the unapplied script beside it before it
// deploys or serves a build, and serves the contract bundle and artifacts from that checked snapshot only: a build whose
// description names another script, or whose flat artifacts cross contracts.json, is refused (the last good build keeps
// serving), and a file changed in the output directory afterwards is never served.
test('dev serves only a build whose Aiken descriptions pair with their scripts, from the checked snapshot', async t => {
  const { plutusScriptHash } = await import('@julclang/state-client');
  const root = mkdtempSync(join(tmpdir(), 'joust-pair-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const net = { chain: 'http://chain.invalid', networkId: 0, clock: { zeroSlot: 0, zeroTimeMs: 1000, slotLengthMs: 1000 } };
  const config = { contracts: 'contracts', out: 'custom', network: 'devkit', networks: { devkit: net } };
  mkdirSync(join(root, config.contracts));
  mkdirSync(join(root, config.out));
  const request = globalThis.fetch;
  t.mock.method(globalThis, 'fetch', async () => new Response('{}'));
  // A script and the hash of its unapplied program (contracts.json holds the CBOR byte string of the program's CBOR).
  const scriptOf = (inner) => (0x40 + inner.length / 2).toString(16) + inner;
  const good = scriptOf('01020304'), other = scriptOf('05060708');
  const hashOf = (script) => plutusScriptHash(script.slice(2), 3);
  const describe = (hash) => described('app.Counter', { backend: 'aiken', scriptHash: hash });
  let build = { description: describe(hashOf(good)), script: good, flat: null };
  // The entry's build record (#254 C146): the backend and hash its description names.
  const built = (b) => ({ onchain: JSON.parse(b.description)['x-joust'].onchain });
  const logs = [];
  const server = await dev({ root, config, log: line => logs.push(line), port: 0 }, {
    getEngineFiles: () => ({ script: {}, wasm: {} }),
    wallet: {},
    compile: ({ out }) => {
      writeBuild(join(root, out), [{ description: build.description, script: build.script, built: built(build) }], [], build.flat ?? {});
      return { ok: true };
    },
    runtime: ({ deployments, contracts }) => {
      const policy = hashOf(contracts[0].script);
      if (!deployments) return { ensureDeployment: () => ({ policy, address: policy, referenceScripts: [policy] }) };
      return { service: { prepare: () => ({}) } };
    },
  });
  t.after(() => server.close());
  const get = (path) => request(server.url + '/joust/' + path);
  const served = async () => ({ plutus: await (await get('Counter.plutus')).text(), bundle: await (await get('contracts.json')).json() });
  let s = await served();
  assert.equal(s.plutus, good, logs.join('\n'));
  assert.equal(s.bundle[0].script, good);

  // The description names another script's hash: refused before the deploy; the good build keeps serving.
  build = { description: describe(hashOf(other)), script: good, flat: null };
  logs.length = 0;
  await server.rebuild();
  assert.ok(logs.some(l => /deploy failed: .*not one build/.test(l)), logs.join('\n'));
  assert.ok(!logs.some(l => l.startsWith('wrote ')), logs.join('\n'));
  s = await served();
  assert.equal(s.plutus, good);
  assert.equal(JSON.parse(s.bundle[0].description)['x-joust'].onchain.scriptHash, hashOf(good));

  // A malformed or missing hash: refused too.
  for (const hash of [undefined, 'ab', hashOf(good).toUpperCase()]) {
    build = { description: describe(hash), script: good, flat: null };
    logs.length = 0;
    await server.rebuild();
    assert.ok(logs.some(l => l.startsWith('deploy failed: ')), `${hash}: ${logs.join('\n')}`);
  }

  // A sound bundle whose flat artifacts are crossed (another build's Counter.plutus beside it): refused.
  build = { description: describe(hashOf(other)), script: other, flat: { script: good, description: describe(hashOf(other)) } };
  logs.length = 0;
  await server.rebuild();
  assert.ok(logs.some(l => /deploy failed: Counter\.plutus is not the script contracts\.json holds/.test(l)), logs.join('\n'));
  s = await served();
  assert.equal(s.plutus, good, 'the last good build');

  // A consistent new build is served; a file changed in the output directory afterwards is not.
  build = { description: describe(hashOf(other)), script: other, flat: null };
  logs.length = 0;
  await server.rebuild();
  s = await served();
  assert.equal(s.plutus, other, logs.join('\n'));
  writeFileSync(join(root, config.out, 'Counter.plutus'), good);
  writeFileSync(join(root, config.out, 'contracts.json'), JSON.stringify([{ description: describe(hashOf(good)), script: good,
    built: { onchain: { backend: 'aiken', scriptHash: hashOf(good) } } }]));
  writeFileSync(join(root, config.out, 'Stale.plutus'), good);
  s = await served();
  assert.equal(s.plutus, other, 'served from the checked snapshot, not the directory');
  assert.equal(s.bundle[0].script, other);
  assert.equal((await get('Stale.plutus')).status, 404, 'a file the snapshot does not hold');
  assert.equal((await get('deployments.devkit.json')).status, 200);
  // #254 C145: no other spelling of a top-level file reaches the directory; generated/ files and other networks'
  // deployment records do, by their canonical paths only.
  mkdirSync(join(root, config.out, 'generated', 'app'), { recursive: true });
  writeFileSync(join(root, config.out, 'generated', 'app', 'Counter.java'), 'class Counter {}');
  writeFileSync(join(root, config.out, 'deployments.preview.json'), '{}');
  const raw = (path) => new Promise((resolve, reject) => {
    // fetch normalises some paths itself: send the request line as written.
    const u = new URL(server.url);
    const req = httpRequest({ host: u.hostname, port: u.port, path, method: 'GET' }, (res) => {
      res.resume();
      res.on('end', () => resolve(res.statusCode));
    });
    req.on('error', reject);
    req.end();
  });
  for (const alias of ['/joust//Counter.plutus', '/joust//Stale.plutus', '/joust/.//Stale.plutus', '/joust/%2e/Stale.plutus',
    '/joust/generated//app/Counter.java', '/joust/generated/%2e%2e/Stale.plutus',
    '/joust/generated/', '/joust/x/../Stale.plutus', '/joust/generated/app/..%2fStale.plutus', '/joust/deployments.devkit/x.json']) {
    assert.equal(await raw(alias), 404, alias);
  }
  assert.equal(await raw('/joust/generated/app/Counter.java'), 200);
  // (The URL parser itself resolves '.' and '..' segments: /joust/generated/./app/Counter.java is the canonical path.)
  assert.equal(await raw('/joust/deployments.preview.json'), 200);

  // #254 C157: no link on the way (a linked file or directory under generated/, even to a file the snapshot holds), and
  // the active network's record by no other case.
  symlinkSync(join(root, config.out, 'Counter.plutus'), join(root, config.out, 'generated', 'app', 'Link.plutus'));
  symlinkSync(join(root, config.out), join(root, config.out, 'generated', 'out'), 'dir');
  symlinkSync(join(root, config.out, 'generated', 'app'), join(root, config.out, 'generated', 'alias'), 'dir');
  for (const alias of ['/joust/generated/app/Link.plutus', '/joust/generated/out/Counter.plutus', '/joust/generated/out/Stale.plutus',
    '/joust/generated/alias/Counter.java']) {
    assert.equal(await raw(alias), 404, alias);
  }
  // #254 C157, C172: the active network's record by another case is the snapshot's (the one name checkOutputs resolved),
  // never the file on disk.
  const record = await (await get('deployments.devkit.json')).text();
  writeFileSync(join(root, config.out, 'deployments.devkit.json'), '{"changed": true}');
  for (const alias of ['deployments.devkit.json', 'deployments.DevKit.json', 'deployments.DEVKIT.json']) {
    const r = await get(alias);
    assert.equal(r.status, 200, alias);
    assert.equal(await r.text(), record, alias);
  }

  // #254 C156: the page route (the project root here: no page/ directory) never reads the output directory, by any
  // spelling or link; the activated snapshot at /joust/ is the only way to it.
  writeFileSync(join(root, 'index.html'), '<p>page</p>');
  symlinkSync(join(root, config.out), join(root, 'linked'), 'dir');
  assert.equal(await raw('/'), 200);
  for (const alias of ['/custom/Counter.plutus', '/custom/contracts.json', '/custom/Stale.plutus', '/custom/generated/app/Counter.java',
    '/linked/Counter.plutus', '/x/../custom/Counter.plutus', ...(['darwin', 'win32'].includes(process.platform) ? ['/CUSTOM/Counter.plutus'] : [])]) {
    assert.equal(await raw(alias), 404, alias);
  }
});

test('#254 C179: after a first build that failed, the activated snapshot is found by the output directory\'s real path', async t => {
  // The project by a path that is not its real one (on macOS the temporary directory is /var, really /private/var).
  const root = mkdtempSync(join(tmpdir(), 'joust-key-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const net = { chain: 'http://chain.invalid', networkId: 0, clock: { zeroSlot: 0, zeroTimeMs: 1000, slotLengthMs: 1000 } };
  const config = { contracts: 'contracts', out: 'build/joust', network: 'devkit', networks: { devkit: net } };
  mkdirSync(join(root, config.contracts));
  t.mock.method(globalThis, 'fetch', async () => new Response('{}'));
  let fail = true;
  const server = await dev({ root, config, log: () => {}, port: 0 }, {
    getEngineFiles: () => ({ script: {}, wasm: {} }),
    wallet: {},
    compile: ({ out }) => {
      if (fail) throw new Error('bad source');
      writeBuild(join(root, out), [{ description: described('app.Counter'), script: AA }]);
      return { ok: true };
    },
    runtime: ({ deployments, contracts }) => {
      const policy = unappliedHash(contracts[0].script);
      if (!deployments) return { ensureDeployment: () => ({ policy, address: policy, referenceScripts: [policy] }) };
      return { service: { prepare: () => ({}) } };
    },
  });
  t.after(() => server.close());
  const registry = globalThis[Symbol.for('@julclang/joust.dev-snapshots')];
  const real = () => outputKey(join(realpathSync.native(root), config.out));
  assert.equal(existsSync(join(root, config.out, 'contracts.json')), false, 'the first build failed');
  assert.equal(registry.get(real())?.current(), null, 'registered, nothing activated yet');
  fail = false;
  await server.rebuild();
  assert.ok(existsSync(join(root, config.out, 'contracts.json')));
  // The plugin (a project config naming the project by its real path) finds the same entry, now activated.
  assert.equal(registry.get(real())?.current()?.generation, 1);
  assert.equal(outputKey(join(root, config.out)), real(), 'one key for both spellings');
});
