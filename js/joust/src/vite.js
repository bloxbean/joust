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
// - The page may import the build's clients (build/joust/*.js) and JSON outputs from the project root, outside the page
//   directory. A JSON output has a default export only (#254 C188: `import d from '…/Counter.json'; const { preamble } =
//   d;`, never `import { preamble } from …`). #254
//   C156, C158: such an import (any module in the output directory) is served from one checked snapshot of the output
//   directory (pairing.js checkOutputs: clients regenerated from their descriptions and compared), the dev server's
//   activated one under joust dev, never from the directory as it is now; and Vite serves no file of the output
//   directory itself (server.fs.deny), nor from a publicDir that overlaps it (refused). #254 C166, C167, C171: a build
//   takes one snapshot, however many modules load it at once; Vite on its own takes one checked snapshot (the selected
//   network's deployment included) until the directory changes; and in the dev server each generation (an activation
//   under joust dev, a new snapshot otherwise) drops the modules made from the last one and reloads the page. The page's
//   modules of the snapshot (clients and JSON outputs, made at load from one snapshot with its generation: C177, C185)
//   and its network module carry their generation and refuse to run beside another's (virtual:joust/generation).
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
import { inside } from './lsp/paths.js';
import { outputKey } from './snapshot.js';
import { engineFiles, pageTtlMs } from './engine-files.js';
import { nodePolyfills } from 'vite-plugin-node-polyfills';
import inject from '@rollup/plugin-inject';

const require = createRequire(import.meta.url);
const shim = (name) => require.resolve(`vite-plugin-node-polyfills/shims/${name}`).replace(/index\.cjs$/, 'index.js');

const VIRTUAL = 'virtual:joust/network';
const RESOLVED = '\0joust:network';
const OUTPUT = '\0joust:out/';
// #254 C185: a JSON output's module id ends in this, not ".json": the plugin makes the module itself, with its stamp, at
// load (Vite's JSON plugin, which would convert it again, takes only ids ending in .json).
const JSON_MODULE = '.module.js';
/** The module id of the output {@code rel}. */
const outputId = (rel) => OUTPUT + rel + (/\.json$/i.test(rel) ? JSON_MODULE : '');
const GENERATION = 'virtual:joust/generation';
const GENERATION_ID = '\0joust:generation';
const DEV_SNAPSHOTS = Symbol.for('@julclang/joust.dev-snapshots');

// #254 C167: one generation per page. Every client and the network module call this with theirs when they run; a page
// whose modules came from two generations (an activation while it loaded) stops with a reload message.
const GENERATION_MODULE = `let seen;
export function generation(n) {
  if (seen === undefined) seen = n;
  else if (seen !== n) throw new Error('the build changed while the page loaded (generation ' + seen + ', then ' + n + '): reload the page');
}
`;
const stamp = (n) => `\nimport { generation as __joustGeneration } from '${GENERATION}';\n__joustGeneration(${n});\n`;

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
  const { checkOutputs, snapshotOutputs, outputName } = await import('./pairing.js');
  const files = snapshotOutputs(out);
  try {
    checkOutputs(files, { network });
  } catch (e) {
    ctx.error(`${config.out}: ${e.message}${/Redeploy/.test(e.message) ? '' : ': rebuild with joust build'}`);
  }
  return { config, network, out, files, name: (f) => outputName(files, f) };
}

/**
 * The network module's value, from a checked snapshot (see above): its deployment, contracts and validators, and the
 * engine at {@code engineUrl}.
 */
function networkValue(ctx, snapshot, engineUrl) {
  const { config, network, files } = snapshot;
  const n = config.networks[network];
  const read = (f) => JSON.parse(files.get(snapshot.name(f)).toString('utf8'));
  if (snapshot.name(`deployments.${network}.json`) === undefined) {
    ctx.error(`no ${config.out}/deployments.${network}.json: deploy first (joust deploy --network ${network})`);
  }
  const d = read(`deployments.${network}.json`);
  const engine = engineFiles();
  return {
    network, networkId: n.networkId ?? d.networkId, chain: n.pageChain ?? '/chain', clock: d.clock ?? n.clock,
    ttlMs: pageTtlMs(config, n), explorer: n.explorer ?? null, deployments: d.contracts ?? {}, contracts: read('contracts.json'),
    validators: snapshot.name('validators.json') !== undefined ? read('validators.json') : [],
    engine: { url: engineUrl(engine), integrity: { script: engine.script.integrity, wasm: engine.wasm.integrity } },
  };
}

/** The inlined network module of a build (see above), from its checked snapshot; the engine copied into the build. */
async function builtNetwork(ctx, snapshot, base) {
  const engine = engineFiles();
  const dir = `joust/engine-${engine.id}`;
  for (const f of [engine.script, engine.wasm]) ctx.emitFile({ type: 'asset', fileName: `${dir}/${f.name}`, source: f.bytes });
  return `export default ${JSON.stringify(networkValue(ctx, snapshot, (e) => `${base}${dir}/${e.script.name}`))};\n`;
}

/** The engine's path under Vite on its own (configureServer serves it there, ahead of Vite's base handling). */
const STANDALONE_ENGINE = '/@joust/engine/';

// Under joust dev: what the dev server says now (it redeploys on save), of the generation this module was made for
// (#254 C167: the server refuses another, and the page refuses to run it beside clients of another).
const devNetwork = (generation) => `${generation === undefined ? '' : stamp(generation)}
const response = await fetch('/joust/network.json?bundle${generation === undefined ? '' : `&generation=${generation}`}', { cache: 'no-store' });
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
  // #254 C166: a build's checked snapshot, as one promise: every module that loads it at once shares it.
  let snapshot = null;
  // #254 C171: Vite on its own (no joust dev): one checked snapshot, the selected network's deployment included, until
  // the output directory changes (configureServer), each a generation of its own.
  let standalone = null;
  let standaloneGeneration = 0;
  const outDir = () => resolve(root, loadConfig(root).out);
  // Keyed by the real path (snapshot.js outputKey): this config may name the project by another path than joust dev.
  const registry = () => globalThis[DEV_SNAPSHOTS]?.get(outputKey(outDir()));
  const snapshotOf = async (ctx) => {
    if (command === 'build') return (snapshot ??= checkedBuild(ctx, root, network, mode));
    // Under joust dev: its activated snapshot and generation.
    const dev = registry();
    if (dev) {
      const live = dev.current();
      if (!live) ctx.error('no deployment yet (see the dev server log)');
      const { outputName } = await import('./pairing.js');
      return { out: outDir(), files: live.files, generation: live.generation, dev: true, name: (f) => outputName(live.files, f) };
    }
    if (!standalone) {
      const generation = ++standaloneGeneration;
      standalone = checkedBuild(ctx, root, network, mode).then((s) => ({ ...s, generation }));
      // A refused snapshot is not kept: the next load checks again (after a rebuild).
      standalone.catch(() => { standalone = null; });
    }
    return standalone;
  };
  const loaded = new Set();   // the ids of the modules made from a snapshot (dropped with it)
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
        if (id === GENERATION || id === GENERATION_ID) return GENERATION_ID;
        // Already the snapshot's (a dev server's /@id/ request).
        if (id.startsWith(OUTPUT)) return id.endsWith(JSON_MODULE) ? id : outputId(id.slice(OUTPUT.length));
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
        for (const dir of new Set([out, outputKey(out)])) {
          for (const c of candidates) {
            const rel = relative(dir, c);
            if (rel && !rel.startsWith('..') && !isAbsolute(rel)) return outputId(rel.split(sep).join('/'));
          }
        }
        return null;
      },
      async load(id) {
        if (id === GENERATION_ID) return GENERATION_MODULE;
        if (id.startsWith(OUTPUT)) {
          const json = id.endsWith(JSON_MODULE);
          const rel = json ? id.slice(OUTPUT.length, -JSON_MODULE.length) : id.slice(OUTPUT.length);
          // #254 C185: one snapshot per load: the module's content and its generation stamp come from it together.
          const s = await snapshotOf(this);
          // Only the snapshot's top-level files: never a path below the directory or a file it does not hold. A name is
          // the one the check resolved (pairing.js outputName).
          const name = rel.includes('/') ? undefined : s.name(rel);
          if (name === undefined) this.error(`${rel} is not an output of the checked build (joust build writes it)`);
          // #254 C177: a page imports an output as a module: a client (.js) or JSON (.json); nothing else becomes one.
          if (json !== /\.json$/i.test(name) || !/\.(?:js|json)$/i.test(name)) {
            this.error(`${rel} cannot be imported by a page: import its client (<Name>.js) or a JSON output`);
          }
          loaded.add(id);
          const text = s.files.get(name).toString('utf8');
          let code = text;
          if (json) {
            // Its default export only (what JSON.parse gives in the page).
            try {
              JSON.parse(text);
            } catch (e) {
              this.error(`${rel} is not JSON: ${e.message}`);
            }
            code = `export default JSON.parse(${JSON.stringify(text)});\n`;
          }
          // Under the dev server, the module carries the generation it was read from.
          return command === 'serve' ? code + stamp(s.generation) : code;
        }
        if (id !== RESOLVED) return null;
        if (command === 'build') return builtNetwork(this, await snapshotOf(this), base);
        loaded.add(id);
        const s = await snapshotOf(this);
        // Under joust dev: fetched, of this generation (the server refuses another). #254 C178: Vite on its own: from the
        // same checked snapshot as the clients, with its generation.
        if (s.dev) return devNetwork(s.generation);
        const value = networkValue(this, s, (e) => `${STANDALONE_ENGINE}${e.script.name}`);
        return `${stamp(s.generation)}export default ${JSON.stringify(value)};\n`;
      },
      buildStart() {
        snapshot = null;
      },
      configureServer(server) {
        // #254 C167: a new generation drops every module made from the last one and reloads the page.
        const refresh = () => {
          standalone = null;
          for (const id of loaded) {
            const m = server.moduleGraph.getModuleById(id);
            if (m) server.moduleGraph.invalidateModule(m);
          }
          loaded.clear();
          server.ws.send({ type: 'full-reload', path: '*' });
        };
        const dev = registry();
        if (dev) {
          dev.listeners.add(refresh);
          server.httpServer?.once('close', () => dev.listeners.delete(refresh));
          const close = server.close.bind(server);
          server.close = async () => {
            dev.listeners.delete(refresh);
            return close();
          };
          return;
        }
        // On its own: the engine the network module names, from @julclang/joust-runtime (as joust dev serves it).
        server.middlewares.use((req, res, next) => {
          const path = (req.url ?? '').split('?')[0];
          if (!path.startsWith(STANDALONE_ENGINE)) return next();
          const engine = engineFiles();
          const f = [engine.script, engine.wasm].find((x) => path === STANDALONE_ENGINE + x.name);
          if (!f) return next();
          res.setHeader('content-type', f.name.endsWith('.wasm') ? 'application/wasm' : 'text/javascript');
          res.setHeader('cache-control', 'no-cache');
          res.end(f.bytes);
        });
        // On its own: the output directory changed (a rebuild, a deploy).
        const out = outDir();
        let timer = null;
        server.watcher.add(out);
        server.watcher.on('all', (_, file) => {
          if (!inside(file, out)) return;
          clearTimeout(timer);
          timer = setTimeout(refresh, 200);
        });
      },
      configResolved(c) {
        base = c.base ?? '/';
        viteRoot = c.root ?? root;
        // #254 C168: Vite copies and serves its public directory as it is, past every check: never the output directory.
        // #254 C187: by real paths too (snapshot.js outputKey), also while the output directory does not exist yet.
        if (c.publicDir) {
          const out = outDir();
          const pub = resolve(viteRoot, c.publicDir);
          if (inside(pub, out) || inside(out, pub) || inside(outputKey(pub), outputKey(out)) || inside(outputKey(out), outputKey(pub))) {
            throw new Error(`Vite's publicDir (${pub}) overlaps JOUST's output directory (${out}): a page reads the build only`
              + ' through its imports (the checked snapshot). Choose another publicDir');
          }
        }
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
            // #254 C187: its path and its real path, also while it does not exist yet (a first build that failed).
            ...[outDir(), outputKey(outDir())].map((p) => `${globEscape(p)}/**`)])] } },
      }),
    },
  ];
}

/** A path as a literal picomatch pattern. */
function globEscape(p) {
  return p.split(sep).join('/').replace(/[\\*?[\](){}!+@|]/g, '\\$&');
}

export default joust;
