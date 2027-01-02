// A loopback-only, prepare-only server for an existing npm build (#292).
import { createServer } from 'node:http';
import { resolve } from 'node:path';
import { Worker } from 'node:worker_threads';
import { parseArgs, isDeepStrictEqual } from 'node:util';
import { checkOutputs } from './pairing.js';
import { snapshotOutputs, outputName } from './snapshot.js';

const ROUTE = '/joust/service/prepare';
const LIMIT = 1024 * 1024;
const HOST = '127.0.0.1';

export function prepareOptions(args) {
  const { values } = parseArgs({ args, options: {
    port: { type: 'string' }, network: { type: 'string' }, origin: { type: 'string', multiple: true },
  } });
  if (values.port !== undefined && (!/^\d{1,5}$/.test(values.port) || Number(values.port) > 65535)) {
    throw Error('expected --port 0..65535');
  }
  return { port: values.port === undefined ? 5180 : Number(values.port), networkName: values.network, origins: values.origin };
}

function snapshot(root, config, name) {
  if (typeof name !== 'string' || !/^[\w-]+$/.test(name) || !Object.hasOwn(config.networks, name)) throw Error('Unknown network in joust.config.json');
  const net = config.networks[name];
  if (![0, 1].includes(net.networkId)) throw Error('Expected networkId 0 (testnet) or 1 (mainnet)');
  if (!['blockfrost', 'ogmios'].includes(net.provider ?? 'blockfrost')) throw Error('Unknown chain provider');
  if (net.projectIdEnv && !process.env[net.projectIdEnv]) throw Error('Set the configured projectIdEnv variable');
  let files;
  try { files = snapshotOutputs(resolve(root, config.out)); }
  catch { throw Error('Cannot read the configured build output. Run joust build and deploy separately.'); }
  const read = file => JSON.parse(files.get(outputName(files, file)));
  const file = `deployments.${name}.json`;
  if (!outputName(files, file)) throw Error(`Missing ${file}. Run joust deploy separately.`);
  // Parser diagnostics can quote the deployment JSON, including a provider URL.
  try { checkOutputs(files, { network: name }); }
  catch { throw Error(`Invalid build or ${file}. Check the lock, generated files, script hashes and deployment network.`); }
  const record = read(file);
  const contracts = read('contracts.json');
  if (!Object.keys(record.contracts ?? {}).length) throw Error('No active deployments');
  if (record.networkId !== net.networkId) throw Error('Deployment network ID mismatch');
  const clock = record.clock;
  if (![clock?.zeroSlot, clock?.zeroTimeMs, clock?.slotLengthMs].every(Number.isSafeInteger) || clock.slotLengthMs <= 0) {
    throw Error('Missing or invalid deployment slot clock');
  }
  for (const c of contracts) {
    const desc = JSON.parse(c.description);
    const title = desc.preamble.title;
    const x = desc['x-joust'];
    const d = record.contracts[title];
    if (!d || d.contract !== title || d.networkId !== net.networkId
      || (x.params != null) !== (d.params != null)
      || (d.slotConfig || x.keyed?.some(k => typeof k === 'object')) && !isDeepStrictEqual(d.slotConfig, clock)) {
      throw Error(`Missing or incompatible deployment of ${title}`);
    }
    // Match the verifier scripts pinned by joustRuntime.ensureDeployment.
    if ([...(x.actions ?? []), ...(x.purposes ?? [])].some(a => a.returns?.sends || a.returns?.deposits || a.policies?.receives)
      && !d.outputVerifier) throw Error(`Missing output verifier for ${title}`);
    if (Object.values(desc.definitions ?? {}).some(def => def.anyOf?.some(alt =>
      alt.fields?.some(f => f.$ref?.endsWith('/org.julclang.state.api.MerkleMap')))) && !d.mapVerifier) {
      throw Error(`Missing map verifier for ${title}`);
    }
    const params = config.params?.[title] ?? config.params?.[title.split('.').at(-1)];
    if (params !== undefined && !isDeepStrictEqual(params, d.params)) throw Error(`Deployment parameters differ for ${title}`);
  }
  return { config: { networks: { [name]: net }, dev: { ttlMs: config.dev?.ttlMs } }, name, contracts, record };
}

// A promise race alone cannot interrupt synchronous WASM. Terminate on deadline or crash and lazily
// reinitialize from the same checked snapshot. The HTTP layer admits only one exchange at a time.
function workerService(data, timeoutMs) {
  let worker, closed = false;
  const stop = async () => {
    const old = worker;
    worker = undefined;
    if (old) await old.terminate();
  };
  function exchange(bytes, deadline) {
    return new Promise((resolve, reject) => {
      const current = worker;
      const finish = value => {
        clearTimeout(timer);
        current.off('message', finish);
        current.off('exit', failed);
        if (value === 'failed') reject(Error('Check the network, provider, runtime and deployed reference scripts'));
        else resolve(value);
      };
      const failed = () => finish('failed');
      const timer = setTimeout(() => finish([504, { error: 'Preparation timed out' }]), deadline);
      current.once('message', finish);
      current.once('exit', failed);
      if (bytes) current.postMessage(bytes);
    });
  }
  async function start() {
    if (closed) throw Error('Closed');
    const id = data.config.networks[data.name].projectIdEnv;
    worker = new Worker(new URL('./prepare-worker.js', import.meta.url), {
      workerData: data, env: id ? { [id]: process.env[id] } : {}, stdout: true, stderr: true,
    });
    worker.stdout.resume();
    worker.stderr.resume();
    const current = worker;
    current.on('error', () => {}); // exit rejects the exchange without printing worker or provider data
    current.once('exit', () => { if (worker === current) worker = undefined; });
    if (await exchange(null, 60_000) !== 'ready') throw Error('Prepare worker startup timed out');
  }
  return {
    start,
    async prepare(bytes) {
      try {
        if (!worker) await start();
        const response = await exchange(bytes, timeoutMs);
        if (response[0] === 504) await stop();
        return response;
      } catch {
        await stop();
        return [503, { error: 'Prepare worker unavailable' }];
      }
    },
    async close() {
      closed = true;
      await stop();
    },
  };
}

function readRequest(req) {
  return new Promise(resolve => {
    let size = 0;
    const chunks = [];
    req.on('data', chunk => {
      size += chunk.length;
      if (size <= LIMIT) chunks.push(chunk);
      else resolve(null);
    });
    req.on('end', () => resolve(size <= LIMIT ? Buffer.concat(chunks) : null));
    req.on('error', () => resolve(null));
    req.on('close', () => resolve(null));
  });
}

export async function prepareServer({ config, root = process.cwd(), networkName = config.network,
  port = 5180, origins = [], timeoutMs = 30_000, log = console.log }) {
  for (const origin of origins) {
    if (!/^https?:\/\//.test(origin) || new URL(origin).origin !== origin) throw Error('Expected an exact HTTP(S) origin');
  }
  const service = workerService(snapshot(root, config, networkName), timeoutMs);
  let busy = false;
  const server = createServer({ requestTimeout: 10_000, headersTimeout: 5000, connectionsCheckingInterval: 1000 },
    async (req, res) => {
      const reply = (status, body) => {
        if (res.destroyed) return;
        res.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store', Connection: 'close' });
        res.end(typeof body === 'string' ? JSON.stringify({ error: body }) : JSON.stringify(body));
      };
      const host = `${HOST}:${req.socket.localPort}`;
      if (req.headers.host !== host) return reply(403, 'Invalid host');
      if (req.url !== ROUTE) return reply(404, 'Not found');
      const origin = req.headers.origin;
      if (origin !== undefined) {
        if (origin !== 'http://' + host && !origins.includes(origin)) return reply(403, 'Origin not allowed');
        res.setHeader('Access-Control-Allow-Origin', origin);
        res.setHeader('Vary', 'Origin');
      }
      if (req.method === 'OPTIONS') {
        res.setHeader('Access-Control-Allow-Methods', 'POST');
        res.setHeader('Access-Control-Allow-Headers', 'Content-Type');
        return reply(204);
      }
      if (req.method !== 'POST') return reply(405, 'POST required');
      if (req.headers['content-type']?.split(';')[0].trim().toLowerCase() !== 'application/json') return reply(415, 'Expected JSON');
      if (Number(req.headers['content-length']) > LIMIT) return reply(413, 'Request too large');
      if (busy) return reply(503, 'Prepare server busy');
      busy = true;
      try {
        const bytes = await readRequest(req);
        if (res.destroyed) return;
        if (!bytes) return reply(413, 'Request too large');
        reply(...await service.prepare(bytes));
      } finally {
        busy = false;
      }
    });
  server.maxConnections = 32;
  try {
    await service.start();
    await new Promise((ok, fail) => server.once('error', fail).listen(port, HOST, ok));
  } catch (e) {
    await service.close();
    throw e;
  }
  const url = `http://${HOST}:${server.address().port}`;
  if (config.networks[networkName].networkId === 1) {
    log('Warning: Mainnet use is not recommended. See the browser verifier limitations at https://github.com/bloxbean/joust/issues/162');
  }
  log(`joust prepare-server on ${url}${ROUTE} (${networkName})`);
  return { url, async close() {
    const done = new Promise(ok => server.close(ok));
    server.closeAllConnections();
    await service.close();
    await done;
  } };
}
