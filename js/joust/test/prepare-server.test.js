// The same real Registry insert as joust-runtime/test/keyed-window, now through the Node HTTP service.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { addressParts, baseAddress, enterpriseAddress, httpService, parseTx } from '@julclang/state-client';
import { generate } from '@julclang/state-client/codegen';
import { sha256 } from '../src/abi.js';
import { prepareOptions, prepareServer } from '../src/prepare-server.js';

const fixture = name => JSON.parse(readFileSync(new URL('../../../fixtures/m3/' + name + '.json', import.meta.url)));
const { call, contracts, snapshot, clock } = fixture('registry/019-claim');
const { referenceScripts, ...request } = call;
const [{ address, reference_script_hash: policy }] = snapshot.outputs;
const contract = call.contract;
const deployment = { contract, networkId: 0, address, policy, referenceScripts, slotConfig: clock };
const record = { network: 'lab', networkId: 0, clock, contracts: { [contract]: deployment } };
const origin = 'http://localhost:5173';

async function project(t, chain = snapshot) {
  const root = mkdtempSync(join(tmpdir(), 'joust-prepare-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const write = (name, data) => writeFileSync(join(root, name), JSON.stringify(data));
  const entries = contracts.map(id => fixture('contracts/' + id));
  const { description, script } = entries[0];
  const { js, dts } = generate(JSON.parse(description));
  const outputs = {};
  for (const [name, bytes] of Object.entries({ 'Registry.js': js, 'Registry.d.ts': dts,
    'Registry.json': description, 'Registry.plutus': script })) {
    writeFileSync(join(root, name), bytes);
    outputs[name] = sha256(bytes);
  }
  write('contracts.json', entries);
  write('validators.json', []);
  write('joust.lock.json', { contracts: { [contract]: { scriptHash: policy } }, outputs });
  const setRecord = value => write('deployments.lab.json', value);
  setRecord(record);

  const state = { slot: chain.tip.slot };
  const upstream = createServer((req, res) => {
    if (state.hang) return;
    if (state.fail) { res.writeHead(500); return res.end('private-provider-details'); }
    const [, path, key, , unit] = req.url.split('?')[0].split('/');
    const body = {
      blocks: { ...chain.tip, slot: state.slot },
      epochs: key === 'latest' ? chain.tip : chain.protocolParams,
      addresses: unit ? chain.assetUtxos[key + '|' + unit] : chain.utxos[key],
      txs: { outputs: chain.outputs.filter(x => x.tx_hash === key) },
      scripts: chain.scripts[key],
    }[path];
    if (!body) res.writeHead(404);
    res.end(JSON.stringify(body));
  });
  await new Promise(ok => upstream.listen(0, '127.0.0.1', ok));
  t.after(() => { upstream.close(); upstream.closeAllConnections(); });
  const net = { networkId: 0, clock, chain: 'http://127.0.0.1:' + upstream.address().port };
  const config = { network: 'lab', out: '.', networks: { lab: net } };
  const logs = [];
  return { state, net, root, setRecord, logs, start: async (options = {}) => {
    const server = await prepareServer({ root, config, port: 0, origins: [origin], log: m => logs.push(m), ...options });
    t.after(() => server.close());
    return server;
  } };
}

test('strict CLI flags and checked deployment before listening', async t => {
  assert.throws(() => prepareOptions(['--port', '-1']));
  assert.throws(() => prepareOptions(['--host', '0.0.0.0']));
  const { start, net, root, setRecord, logs } = await project(t);
  net.networkId = 2;
  await assert.rejects(start(), /Expected networkId/);
  net.networkId = 0;
  await assert.rejects(start({ origins: ['*'] }), /exact HTTP/);
  await assert.rejects(start({ networkName: 'other' }), /Unknown network/);
  setRecord({ ...record, networkId: 1 });
  await assert.rejects(start(), /network ID/);
  setRecord({ ...record, contracts: {} });
  await assert.rejects(start(), /No active/);
  setRecord({ ...record, contracts: { [contract]: { ...deployment, address: call.address } } });
  await assert.rejects(start(), /reference scripts/);
  setRecord({ ...record, network: 'other' });
  await assert.rejects(start(), /Invalid build/);
  setRecord(record);
  writeFileSync(join(root, 'Registry.js'), 'stale');
  await assert.rejects(start(), /Invalid build/);
  assert.deepEqual(logs, []);
});

test('mainnet warns and prepares unsigned CBOR while refusing a testnet wallet', async t => {
  // Replay the recorded UTxOs through our local provider with network 1 addresses. No live mainnet access.
  const { payment, stake } = addressParts(request.address);
  const payer = baseAddress(payment, stake, 1);
  const script = enterpriseAddress(addressParts(address).payment, 1);
  const chain = JSON.parse(JSON.stringify(snapshot).replaceAll(address, script).replaceAll(request.address, payer));
  const { start, net, setRecord, logs } = await project(t, chain);
  net.networkId = 1;
  setRecord({ ...record, networkId: 1, contracts: { [contract]: { ...deployment, networkId: 1, address: script } } });
  const server = await start();
  assert.match(logs.join('\n'), /mainnet use is not recommended/i);
  const service = httpService(server.url + '/joust/service');
  await assert.rejects(service.prepare(request), /Invalid prepare request/);
  const prepared = await service.prepare({ ...request, address: payer,
    walletUtxos: request.walletUtxos.map(u => ({ ...u, address: payer })) });
  const tx = parseTx(prepared.cbor);
  assert.ok(tx.outputs.some(o => o.address === script));
  assert.ok(tx.outputs.every(o => addressParts(o.address).networkId === 1));
});

test('bounded prepare-only endpoint, provider failures and structured keyed cooldown', { timeout: 90_000 }, async t => {
  const { start, state, logs } = await project(t);
  const server = await start({ timeoutMs: 3000 });
  const base = server.url + '/joust/service';
  const service = httpService(base);
  const post = (body, headers = {}) => fetch(base + '/prepare', { method: 'POST',
    headers: { 'Content-Type': 'application/json', ...headers }, body });
  for (const path of ['/chain/blocks/latest', '/dev/topup', '/joust/network.json', '/joust/service/submit', '/']) {
    assert.equal((await fetch(server.url + path, { method: 'POST' })).status, 404);
  }
  const cors = await fetch(base + '/prepare', { method: 'OPTIONS', headers: { origin } });
  assert.equal(cors.headers.get('access-control-allow-origin'), origin);
  assert.equal((await post('{}', { origin: 'null' })).status, 403);
  assert.equal((await post('{}', { 'Content-Type': 'text/plain' })).status, 415);
  assert.equal((await post('{')).status, 400);
  assert.equal((await post('{"kind":"publish","kind":"action"}')).status, 400);
  const chunked = async function* () {
    for (let i = 0; i < 17; i++) yield Buffer.alloc(64 * 1024);
  };
  const large = await fetch(base + '/prepare', { method: 'POST', headers: { 'content-type': 'application/json' },
    body: chunked(), duplex: 'half' });
  assert.equal(large.status, 413);
  assert.equal((await post('x'.repeat(1024 * 1024 + 1))).status, 413);
  for (const fields of [{ kind: 'publish' }, { kind: 'deployment' }, { contract: 'joust:governor' },
    { params: {} }, { referenceScripts }, { contract: 'unknown' }]) {
    assert.equal((await post(JSON.stringify({ ...request, ...fields }))).status, 400);
  }
  assert.equal((await post(JSON.stringify({ address: request.address, calls: [request, { ...request, kind: 'publish' }] }))).status, 400);
  state.fail = true;
  const unavailable = await post(JSON.stringify(request));
  assert.equal(unavailable.status, 502);
  assert.doesNotMatch(await unavailable.text(), /private-provider/);
  state.fail = false;
  state.slot -= 120;
  await assert.rejects(service.prepare(request), e => Number.isSafeInteger(e.retryAtSlot) && e.retryAtSlot > state.slot);
  state.slot = snapshot.tip.slot;
  state.hang = true;
  const statuses = await Promise.all([1, 2].map(async () => (await post(JSON.stringify(request))).status));
  assert.deepEqual(statuses.sort(), [503, 504]);
  state.hang = false;
  const p = await service.prepare(request);
  assert.ok(p.cbor && p.plan && p.txHash);
  assert.deepEqual(await service.prepare(request), p);
  assert.equal(logs.length, 1);
  assert.ok(!logs[0].includes(request.address));
});
