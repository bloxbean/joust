import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { explore } from '../src/explore.js';

const policy = 'ab'.repeat(28), prior = 'cc'.repeat(28), id = '01'.repeat(32);
const tx = '42'.repeat(32), last = '43'.repeat(32);

function fixture(t) {
  const out = mkdtempSync(join(tmpdir(), 'joust-explore-'));
  t.after(() => rmSync(out, { recursive: true, force: true }));
  const net = { chain: 'https://api.invalid', explorer: 'https://view.invalid/{tx}', projectId: 'private' };
  const data = { network: 'preview', contracts: { 'app.Counter': { policy, referenceScripts: [tx + '#0'] } },
    superseded: [{ title: 'app.Counter', policy: prior, reason: '<script>', params: ['private'] }] };
  writeFileSync(join(out, 'deployments.preview.json'), JSON.stringify(data));
  return { name: 'Counter', config: { out, networks: { preview: net } } };
}

test('offline report shows script history and escapes record fields', async t => {
  const opts = fixture(t);
  const page = await explore({ ...opts, fetchImpl: () => assert.fail() });
  assert.match(page, /superseded/);
  assert.ok(page.includes(prior) && page.includes(policy) && page.includes('https://view.invalid/' + tx));
  assert.match(page, /&lt;script&gt;/);
  assert.doesNotMatch(page, /private|<script|api\.invalid/);
  opts.config.networks.preview.explorer = 'javascript:alert({tx})';
  assert.doesNotMatch(await explore(opts), /href=/);
  await assert.rejects(explore({ ...opts, instance: id }), /--network/);
  await assert.rejects(explore({ ...opts, network: 'preview', instance: id }), /recorded policy/);
});

test('explicit history follows a superseded policy through the read-only provider', async t => {
  const opts = { ...fixture(t), network: 'preview', instance: prior + id };
  const requests = [];
  const page = await explore({ ...opts, fetchImpl: async (url, init) => {
    requests.push(url);
    assert.equal(init.method ?? 'GET', 'GET');
    assert.equal(init.headers.project_id, 'private');
    return Response.json([{ tx_hash: tx }, { tx_hash: last }]);
  } });
  assert.deepEqual(requests, ['https://api.invalid/assets/' + opts.instance + '/transactions?order=asc&count=100&page=1']);
  assert.ok(page.indexOf(tx) < page.indexOf(last) && page.includes('https://view.invalid/' + last));
  assert.doesNotMatch(page, /private/);
  await assert.rejects(explore({ ...opts, instance: 'ef'.repeat(60) }), /recorded policy/);
  await assert.rejects(explore({ ...opts, fetchImpl: async () => Response.json([{ tx_hash: '<invalid>' }]) }), /Invalid transaction/);
});
