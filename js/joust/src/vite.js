// @julclang/joust/vite: the Vite plugin for a JOUST page (ADR-0015 M4).
//
//   import { joust } from '@julclang/joust/vite';
//   export default { plugins: [joust()] };
//
// - The runtime packages read ledger formats through cardano-js-sdk, whose crypto dependencies (pbkdf2, safe-buffer,
//   readable-stream) expect Node's buffer, events, util, stream and process: those modules are aliased to their
//   browser versions (node-stdlib-browser), and the Buffer and process globals are injected where dependencies use
//   them. crypto is not needed (the SDK uses WebCrypto and libsodium in browsers).
// - Every polyfill is resolved from this package, by absolute path: it works however the project's node_modules are
//   laid out (npm hoisting or not, pnpm).
// - The MerkleMap mirrors (Aiken's MPF) also use Node's assert, so that is aliased too.
// - The packages use top-level await: es2022 for the dev server's dependency bundling and for builds.
// - The runtime engine runs in a module worker (@julclang/joust-runtime/worker): workers are built as ES modules, with
//   the same aliases and globals (a build bundles workers separately, with their own plugins).
// - The page may import the build's clients (build/joust/*.js) from the project root, outside the page directory. #254
//   C156, C158: such an import (any module in the output directory) is served from one checked snapshot of the output
//   directory (pairing.js checkOutputs: clients regenerated from their descriptions and compared), the dev server's
//   activated one under joust dev, never from the directory as it is now; and Vite serves no file of the output
//   directory itself (server.fs.deny).
// - `virtual:joust/network` is what the page runs on: { network, networkId, chain, clock, ttlMs, deployments,
//   contracts, validators, engine: { url, integrity } }.
//   (explorer: the network's block-explorer transaction page, "{tx}" for the hash, or null.)
//   - Under joust dev it reads /joust/network.json and the contracts when the page loads (a save redeploys).
//   - In a build it is inlined, for the network `joust({ network })`, JOUST_NETWORK, Vite's mode when it names a
//     network (vite build --mode preview) or joust.config.json names, from
//     build/joust (run joust deploy first), and the engine's two files are copied into the build at
//     joust/engine-<id>/. A built page is static files: it needs only a chain API, at `chain` (the network's
//     "pageChain" in joust.config.json; "/chain" by default, as joust serve and joust dev proxy it).
//   - The engine's sha384 hashes are pinned in the page's own code (SRI): the worker fetches the script and the Wasm
//     with them, so a browser refuses an engine whose bytes differ, wherever it is served from.
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { realpathSync, existsSync } from 'node:fs';
import { dirname, isAbsolute, join, relative, resolve, sep } from 'node:path';
import { loadConfig } from './config.js';
import { engineFiles, pageTtlMs } from './engine-files.js';
import { nodePolyfills } from 'vite-plugin-node-polyfills';
import inject from '@rollup/plugin-inject';

const require = createRequire(import.meta.url);
const shim = (name) => require.resolve(`vite-plugin-node-polyfills/shims/${name}`).replace(/index\.cjs$/, 'index.js');

const VIRTUAL = 'virtual:joust/network';
const RESOLVED = '\0joust:network';
const OUTPUT = '\0joust:out/';

/** The network a build is for (see above). */
function buildNetwork(config, name, mode) {
  return name ?? process.env.JOUST_NETWORK ?? (config.networks[mode] ? mode : config.network);
}

/**
 * The checked snapshot of the output directory a build reads (#254 C156, C158, C160): its top-level files, each output
 * checked against the bundle and the network's deployment record against the bundle (pairing.js checkOutputs). Taken
 * once per build; the network module and every import of an output come from it.
 */
async function checkedBuild(ctx, root, name, mode) {
  const config = loadConfig(root);
  const network = buildNetwork(config, name, mode);
  if (!config.networks[network]) ctx.error(`no network ${network} in joust.config.json`);
  const out = resolve(root, config.out);
  if (!existsSync(join(out, 'contracts.json'))) ctx.error(`no ${config.out}/contracts.json: run joust build first`);
  // Issue #248 (ADR-0026 D6): checked first, each description against its script; loaded here only (a page that never
  // imports the network module or an output needs no client package).
  const { checkOutputs, snapshotOutputs } = await import('./pairing.js');
  const files = snapshotOutputs(out);
  try {
    checkOutputs(files, { network });
  } catch (e) {
    ctx.error(`${config.out}: ${e.message}${/Redeploy/.test(e.message) ? '' : ': rebuild with joust build'}`);
  }
  return { config, network, out, files };
}

/** The inlined network module of a build (see above), from its checked snapshot. */
async function builtNetwork(ctx, snapshot, base) {
  const { config, network, files } = snapshot;
  const n = config.networks[network];
  const read = (f) => JSON.parse(files.get(f).toString('utf8'));
  if (!files.has(`deployments.${network}.json`)) {
    ctx.error(`no ${config.out}/deployments.${network}.json: deploy first (joust deploy --network ${network})`);
  }
  const d = read(`deployments.${network}.json`);
  const contracts = read('contracts.json');
  const engine = engineFiles();
  const dir = `joust/engine-${engine.id}`;
  for (const f of [engine.script, engine.wasm]) ctx.emitFile({ type: 'asset', fileName: `${dir}/${f.name}`, source: f.bytes });
  const value = {
    network, networkId: n.networkId ?? d.networkId, chain: n.pageChain ?? '/chain', clock: d.clock ?? n.clock,
    ttlMs: pageTtlMs(config, n), explorer: n.explorer ?? null, deployments: d.contracts ?? {}, contracts,
    validators: files.has('validators.json') ? read('validators.json') : [],
    engine: { url: `${base}${dir}/${engine.script.name}`, integrity: { script: engine.script.integrity, wasm: engine.wasm.integrity } },
  };
  return `export default ${JSON.stringify(value)};\n`;
}

// Under joust dev: what the dev server says now (it redeploys on save).
const DEV_NETWORK = `const response = await fetch('/joust/network.json?bundle', { cache: 'no-store' });
if (!response.ok) throw new Error(await response.text());
const net = await response.json();
// Older dev servers return a URL even when asked for the bundle.
if (typeof net.contracts === 'string') net.contracts = await (await fetch(net.contracts, { cache: 'no-store' })).json();
export default net;
`;

/**
 * @param o.root     the project (joust.config.json, build/joust); default the working directory
 * @param o.network  the network a build is for (default JOUST_NETWORK, else joust.config.json's)
 */
export function joust({ root = process.cwd(), network } = {}) {
  let command = 'serve';
  let mode = 'production';
  let base = '/';
  let viteRoot = root;
  let snapshot = null;   // a build's checked snapshot (checkedBuild), taken once
  const outDir = () => resolve(root, loadConfig(root).out);
  const snapshotOf = async (ctx) => {
    if (command === 'build') return (snapshot ??= await checkedBuild(ctx, root, network, mode));
    // Under joust dev: its activated snapshot; else (Vite on its own) a checked one, taken now.
    const out = outDir();
    const live = globalThis[Symbol.for('@julclang/joust.dev-snapshots')]?.get(out);
    if (live) {
      const files = live();
      if (!files) ctx.error('no deployment yet (see the dev server log)');
      return { out, files };
    }
    const { checkOutputs, snapshotOutputs } = await import('./pairing.js');
    const files = snapshotOutputs(out);
    try {
      checkOutputs(files);
    } catch (e) {
      ctx.error(`${e.message}: rebuild with joust build`);
    }
    return { out, files };
  };
  const buffer = fileURLToPath(new URL('./shims/buffer.js', import.meta.url));   // one Buffer class (see the shim)
  const proc = shim('process');
  // Module aliases only (absolute paths); the globals are injected below, from absolute paths too.
  const polyfills = () => nodePolyfills({ include: ['buffer', 'events', 'util', 'stream', 'process', 'assert'],
    globals: { Buffer: false, global: false, process: false } });
  const globals = () => inject({ Buffer: [buffer, 'Buffer'], process: [proc, 'process'] });
  return [
    polyfills(),
    {
      name: 'joust',
      // Before Vite's own resolver, which would make an output's import a plain file path.
      enforce: 'pre',
      resolveId(id, importer) {
        if (id === VIRTUAL) return RESOLVED;
        if (id.startsWith(OUTPUT)) return id;   // already the snapshot's (a dev server's /@id/ request)
        // An output's own imports (a client's '@julclang/state-client') resolve as from the output directory, where the
        // module is written: Vite resolves a virtual module's bare imports from its root, which may be the page's.
        if (importer?.startsWith(OUTPUT) && !id.startsWith('.') && !id.startsWith('/') && !id.startsWith('\0')) {
          return this.resolve(id, join(outDir(), '*'), { skipSelf: true });
        }
        // #254 C156, C158: a module in the output directory (a client, by a relative, root-relative or /@fs/ path) is the
        // snapshot's: a virtual module, so neither Vite's file serving nor the directory as it is now is involved.
        const clean = id.split('?')[0];
        const candidates = [];
        if (clean.startsWith('/@fs/')) candidates.push(clean.slice('/@fs'.length));
        else if (clean.startsWith('/')) candidates.push(resolve(viteRoot, '.' + clean), clean);
        else if (clean.startsWith('.') && importer && !importer.startsWith('\0')) candidates.push(resolve(dirname(importer.split('?')[0]), clean));
        else if (isAbsolute(clean)) candidates.push(clean);
        const out = outDir();
        // By its path or its real path (Vite names modules by real paths: /var is /private/var on macOS).
        for (const dir of new Set([out, existsSync(out) ? realpathSync(out) : out])) {
          for (const c of candidates) {
            const rel = relative(dir, c);
            if (rel && !rel.startsWith('..') && !isAbsolute(rel)) return OUTPUT + rel.split(sep).join('/');
          }
        }
        return null;
      },
      async load(id) {
        if (id.startsWith(OUTPUT)) {
          const rel = id.slice(OUTPUT.length);
          const { files } = await snapshotOf(this);
          // Only the snapshot's top-level files: never a path below the directory or a file it does not hold.
          if (rel.includes('/') || !files.has(rel)) this.error(`${rel} is not an output of the checked build (joust build writes it)`);
          return files.get(rel).toString('utf8');
        }
        if (id !== RESOLVED) return null;
        return command === 'build' ? builtNetwork(this, await snapshotOf(this), base) : DEV_NETWORK;
      },
      buildStart() {
        snapshot = null;
      },
      configResolved(c) {
        base = c.base ?? '/';
        viteRoot = c.root ?? root;
      },
      config: (c, env) => (command = env.command, mode = env.mode, {
        define: { global: 'globalThis' },
        esbuild: { target: 'es2022' },
        // Scan workers too (a worker's own dependencies, such as the mirrors', found only when it runs would make Vite
        // bundle again and reload the page): the HTML entries, as by default, and *.worker.js beside them.
        // The polyfills too, so that a source module importing one (node:buffer in the mirrors) is ready up front.
        optimizeDeps: { entries: c.optimizeDeps?.entries ?? ['**/*.html', '**/*.worker.{js,mjs,ts}'],
          include: ['node:buffer'], esbuildOptions: { target: 'es2022', define: { global: 'globalThis' }, inject: [buffer, proc],
          // Vite's dependency scan would mark these absolute paths external, which esbuild refuses for injected files.
          plugins: [{ name: 'joust-shims', setup(b) {
            for (const p of [buffer, proc]) b.onResolve({ filter: new RegExp(`^${p.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}$`) }, () => ({ path: p, external: false }));
          } }] } },
        build: { target: 'es2022', rollupOptions: { plugins: [globals()] } },
        // In a worker's bundle, inject after the CommonJS conversion ('post'): an import added to a CommonJS module
        // first (serialize-error uses Buffer) makes it look like an ES module, and its exports are lost.
        worker: { format: 'es', plugins: () => [polyfills(), { ...globals(), enforce: 'post' }] },
        // #254 C156: the project (its packages), but never a file of the output directory: a page reads the build through
        // its imports (above) and /joust/, from the checked snapshot. (Vite's own defaults first: a deny list replaces them.)
        server: { fs: { allow: [...new Set([root, c.root ?? root].flatMap((p) => [p, realpathSync(p)]))],
          deny: [...new Set([...(c.server?.fs?.deny ?? ['.env', '.env.*', '*.{crt,pem}', '**/.git/**']),
            ...[outDir(), existsSync(outDir()) ? realpathSync(outDir()) : outDir()].map((p) => `${globEscape(p)}/**`)])] } },
      }),
    },
  ];
}

/** A path as a literal picomatch pattern. */
function globEscape(p) {
  return p.split(sep).join('/').replace(/[\\*?[\](){}!+@|]/g, '\\$&');
}

export default joust;
