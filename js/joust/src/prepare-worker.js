// One warm Node worker. Only this side sees the provider. No wallet, build, deployment writes or submission.
import { parentPort, workerData } from 'node:worker_threads';
import { isDeepStrictEqual } from 'node:util';
import { addressParts, blockfrostProvider, ogmiosProvider } from '@julclang/state-client';
import { joustRuntime } from '@julclang/joust-runtime';
import { network } from './config.js';
import { pageTtlMs } from './engine-files.js';
import { prepareErrorBody } from './http-prepare.js';
import { scan } from './host/frames.js';

const { config, name, contracts, record } = workerData;
const deployments = record.contracts;
const walletAddress = record.networkId === 1 ? /^addr1[a-z0-9]{1,120}$/ : /^addr_test1[a-z0-9]{1,120}$/;
const kinds = new Set(['init', 'action', 'destroy', 'migrate', 'ownedInit', 'ownedAction', 'ownedDestroy',
  'keyedInit', 'keyedAction', 'keyedRemove', 'keyedRetire', 'intent', 'cancelIntent', 'batch',
  'delegate', 'collect', 'registerStake']);

// A request may name only deployed contracts. The runtime also accepts internal operations (publication,
// deployment lookup, governors). Never dispatch those or let the caller supply deployment data.
function parse(bytes) {
  const text = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  scan(text);
  const request = JSON.parse(text);
  const { address, calls, walletUtxos } = request;
  if (typeof address !== 'string' || !walletAddress.test(address)
    || addressParts(address).networkId !== record.networkId
    || (walletUtxos !== undefined && (!Array.isArray(walletUtxos) || walletUtxos.some(u =>
      u?.address !== address || !/^[0-9a-f]{64}$/i.test(u.txHash) || !Number.isSafeInteger(u.index)
      || u.index < 0 || !Array.isArray(u.value))))) {
    throw Error('invalid wallet');
  }
  if (calls !== undefined && (!Array.isArray(calls) || !calls.length || calls.length > 32
    || request.contract !== undefined || request.kind !== undefined)) throw Error('invalid composition');
  for (const c of calls ?? [request]) {
    if (typeof c?.contract !== 'string' || !Object.hasOwn(deployments, c.contract) || !kinds.has(c.kind)
      || (c !== request && c.calls !== undefined)) throw Error('invalid call');
    // These identifiers also form part of provider lookups in the runtime's prefetch.
    for (const id of [c.instance, c.object]) {
      if (id != null && (typeof id !== 'string' || !/^[0-9a-f]*$/i.test(id))) throw Error('invalid identifier');
    }
  }
  for (const c of [request, ...(calls ?? [])]) {
    if ('params' in c || 'referenceScripts' in c || 'script' in c || 'mnemonic' in c || 'privateKey' in c) {
      throw Error('unexpected deployment data');
    }
  }
  return request;
}

class ProviderError extends Error {}

// Provider errors can contain the entire upstream response or a credential-bearing URL.
function reads(provider) {
  const safe = {};
  for (const key of ['tip', 'protocolParams', 'utxos', 'assetUtxos', 'output', 'scriptCbor', 'assetHistory', 'redeemers']) {
    if (!provider[key]) continue;
    safe[key] = async (...args) => {
      try { return await provider[key](...args); }
      catch { throw new ProviderError(); }
    };
  }
  return safe;
}

async function start() {
  const net = await network(config, name);
  if (record.networkId !== net.networkId || !isDeepStrictEqual(record.clock, net.clock)) {
    throw Error('wrong network or slot clock');
  }
  const provider = reads(net.provider === 'ogmios' ? ogmiosProvider(net.ogmios ?? 'http://localhost:1337')
    : blockfrostProvider(net.chain, { projectId: net.projectId,
      fetchImpl: (url, init) => fetch(url, { ...init, redirect: 'error' }) }));
  // loadEngine caches its promise per worker. Keep the chain snapshots, map staging and diagnostics local
  // to one request, including after refusals. Never share a caller's unsubmitted map updates.
  const service = () => joustRuntime({ provider, contracts, deployments, clock: net.clock,
    networkId: net.networkId, ttlMs: pageTtlMs(config, net) }).service;
  await provider.tip();
  const initial = service();
  const checked = new Map();
  async function check(title, d) {
    // This is the read-only runtime lookup. It also loads and checks the WASM engine before listen().
    if (!checked.has(title)) checked.set(title, await initial.deployment(title, undefined, d.params));
    const expected = checked.get(title);
    for (const key of ['contract', 'networkId', 'policy', 'address', 'hash', 'rewardAddress', 'referenceScripts']) {
      if (!isDeepStrictEqual(expected[key], d[key])) throw Error('wrong deployment');
    }
    if (!expected.referenceScripts.length) throw Error('missing reference script');
  }
  for (const [title, d] of Object.entries(deployments)) {
    await check(title, d);
    for (const key of ['mapVerifier', 'outputVerifier']) if (d[key]) await check('joust:' + key, d[key]);
  }
  parentPort.on('message', async bytes => {
    let request;
    try { request = parse(bytes); }
    catch { return parentPort.postMessage([400, { error: 'Invalid prepare request or undeployed contract' }]); }
    try {
      const prepared = await service().prepare(request);
      parentPort.postMessage([200, prepared]);
    } catch (error) {
      parentPort.postMessage(error instanceof ProviderError
        ? [502, { error: 'Chain provider unavailable' }]
        : [422, prepareErrorBody(error)]);
    }
  });
  parentPort.postMessage('ready');
}

start().catch(() => parentPort.postMessage('failed'));
