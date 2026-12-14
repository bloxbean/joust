import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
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
    activate: next => { live = next; },
  });
  await rebuild();
  writeFileSync(join(out, 'keep.txt'), 'mine');
  mkdirSync(join(out, 'Z.plutus'));
  value = 'two';
  for (fail of ['build', 'deploy', 'runtime', 'publish']) {
    if (fail === 'build') assert.equal(await rebuild(), false);
    else await assert.rejects(rebuild());
    for (const file of [record, 'Client.js', 'contracts.json', 'Old.js']) assert.equal(read(file), 'one');
    assert.equal(live.service(), 'one');
    assert.equal(live.deployed, 'one');
    assert.deepEqual(readdirSync(join(root, 'build')), ['joust']);
  }
  fail = null;
  await rebuild();
  assert.equal(live.service(), 'two');
  assert.equal(live.deployed, 'two');
  for (const file of [record, 'Client.js', 'contracts.json']) assert.equal(read(file), 'two');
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
