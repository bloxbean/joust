import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { dev } from '../src/dev.js';
import { stageDevelopment } from '../src/dev-stage.js';
import { artifactWriter } from '../src/artifacts.js';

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
  let script = 'aa', failure = 'build';
  const logs = [];
  const server = await dev({ root, config, log: line => logs.push(line), port: 0 }, {
    getEngineFiles: () => ({ script: {}, wasm: {} }),
    wallet: {},
    compile: ({ out, sourceOut }) => {
      if (failure === 'build') throw new Error('bad source');
      assert.equal(sourceOut, config.out);
      const dir = join(root, out);
      const description = JSON.stringify({ preamble: { title: 'app.Counter' }, 'x-joust': {} });
      const files = artifactWriter(dir, assert.fail);
      files.write('Counter.plutus', script);
      writeFileSync(join(dir, 'contracts.json'), JSON.stringify([{ description, script }]));
      writeFileSync(join(dir, 'validators.json'), JSON.stringify([{ name: 'Guardian', script }]));
      writeFileSync(join(dir, 'joust.lock.json'), JSON.stringify({ outputs: files.finish() }));
      return { ok: true };
    },
    runtime: ({ deployments, contracts, validators, clock }) => {
      const policy = contracts[0].script;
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
    assert.equal(legacy.deployments['app.Counter'].policy, expected);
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
  await verify('aa', 1000);
  const recovery = logs.find(line => line.includes('kept as ')).split('kept as ')[1];
  assert.equal(readFileSync(recovery, 'utf8'), 'unreadable');
  assert.ok(logs.includes('wrote ' + record));
  script = 'bb';
  net.clock = { ...net.clock, zeroTimeMs: 2000 };
  failure = 'runtime';
  logs.length = 0;
  await server.rebuild();
  assert.ok(logs.includes('deploy failed: service unavailable'));
  assert.ok(!logs.some(line => line.startsWith('wrote ')));
  await verify('aa', 1000);
  failure = null;
  await server.rebuild();
  const saved = await verify('bb', 2000);
  assert.deepEqual(saved.superseded.map(d => d.policy), ['aa']);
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
