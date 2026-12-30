// The toolchain engine (ADR-0015 D1, D2): JOUST's processor and JuLC's compiler in Wasm (GraalVM Web Image). It
// compiles .java and .jsc contracts exactly as the Gradle build does (I1), with no JVM.
import { fileURLToPath } from 'node:url';
import { fork, spawnSync } from 'node:child_process';
import { outputKey } from './snapshot.js';
import { heapProblem } from './toolchain-heap.js';

let loading;

/**
 * The toolchain engine, loaded once per thread: `engine.joust.build({ files, options })` runs on the CALLER's thread.
 * JuLC's compiler passes recurse on the compiled term (bloxbean/julc#327), so a large contract needs a deep stack:
 * Node's main thread has about 1 MB, on which a cold engine fails at about 300 else-if branches. Build on a thread with
 * at least 8 MB of stack (ENGINE_STACK_MB): call buildInWorker, which does, or run this in a Worker whose
 * `resourceLimits.stackSizeMb` is at least 8 (issue #74, design F8).
 */
export function loadToolchain({ dir } = {}) {
  if (!loading) {
    const where = dir ?? fileURLToPath(new URL('../engine/', import.meta.url));
    // The engine loader is imported when an engine is loaded, so the command line's checks before a build need no
    // package (CI runs cli.test.js with Node built-ins only).
    loading = import('@julclang/joust-runtime/load').then(({ loadImage }) => loadImage(where.replace(/\/?$/, '/') + 'joust-toolchain.js'));
  }
  return loading;
}

let loadingAiken;
let aikenDir;

/**
 * The Node-only Aiken engine (ADR-0026 D11 r24: @julclang/joust-aiken's joust-toolchain-aiken), loaded once per thread
 * from {@code dir}; a build worker loads it only for an "onchain": "aiken" build. Another directory in the same thread is
 * refused (one engine per worker).
 */
export function loadAikenToolchain({ dir }) {
  // buildInWorker replaces a worker bound to another engine directory (#254 C148), so this is only a guard.
  if (loadingAiken && aikenDir !== dir) throw new Error(`the Aiken engine was loaded from ${aikenDir}, not ${dir}: one engine per worker`);
  if (!loadingAiken) {
    aikenDir = dir;
    loadingAiken = import('@julclang/joust-runtime/load').then(({ loadImage }) => loadImage(dir.replace(/\/?$/, '/') + 'joust-toolchain-aiken.js'));
  }
  return loadingAiken;
}

/**
 * The default stack of the engine's build worker, in MB, and its floor (ADR-0018 J18, r12; review r1 F2, S4). Node's
 * main thread has about 1 MB, on which a cold engine stopped at about 250 else-if branches in a contract (JuLC's passes
 * recurse on the compiled term); ADR-0021 r3 measured 2,000 nesting levels at 4 MB and at least 4,000 at 8 MB.
 * JOUST_ENGINE_STACK_MB overrides it (engineLimits), never below 8.
 */
export const ENGINE_STACK_MB = 8;
/** The default heap limit of the build worker, in MB (JOUST_ENGINE_MEMORY_MB). */
export const ENGINE_MEMORY_MB = 4096;
/** The default time limit of one build, in seconds (JOUST_ENGINE_TIMEOUT_S). */
export const ENGINE_TIMEOUT_S = 600;

/**
 * Each limit: its variable, its key in `limits`, its default and its range (#74; #80 review S4, F3). The stack floor is
 * J18's 8 MB; the heap floor is one the engine builds a small contract in (it fails at 64 MB).
 */
export const ENGINE_LIMITS = [
  { env: 'JOUST_ENGINE_STACK_MB', key: 'stackMb', fallback: ENGINE_STACK_MB, min: 8, max: 1024 },
  { env: 'JOUST_ENGINE_MEMORY_MB', key: 'memoryMb', fallback: ENGINE_MEMORY_MB, min: 256, max: 65536 },
  { env: 'JOUST_ENGINE_TIMEOUT_S', key: 'timeoutS', fallback: ENGINE_TIMEOUT_S, min: 1, max: 86400 },
];

/**
 * The build worker's limits (#74, security S7 on #71; #80 review S4): JOUST_ENGINE_STACK_MB (8-1024),
 * JOUST_ENGINE_MEMORY_MB (256-65536) and JOUST_ENGINE_TIMEOUT_S (1-86400) from `env`, each a whole number (unset or
 * empty: the default), then `overrides` ({ stackMb, memoryMb, timeoutS }, a caller's), checked against the same ranges.
 * Anything else (abc, 0, -5, 1.5, out of range) is refused with its name, never ignored. An invalid environment
 * variable is refused even when `overrides` replaces it.
 */
export function engineLimits(env = process.env, overrides = {}) {
  const check = (name, v, { fallback, min, max }) => {
    if (v === undefined || v === '') return fallback;
    const s = String(v).trim();
    const n = /^[0-9]+$/.test(s) ? Number(s) : NaN;
    if (!Number.isSafeInteger(n) || n < min || n > max) {
      throw new Error(`${name}=${JSON.stringify(v)} is not a whole number from ${min} to ${max} (unset it for the default, ${fallback})`);
    }
    return n;
  };
  const out = {};
  for (const l of ENGINE_LIMITS) out[l.key] = check(l.env, env[l.env], l);
  for (const l of ENGINE_LIMITS) {
    if (overrides?.[l.key] !== undefined) out[l.key] = check(`limits.${l.key}`, overrides[l.key], l);
  }
  return out;
}

/** The engine host's script, and the Node that runs it; replaced by tests only (setEngineHostForTests). */
let HOST = new URL('./toolchain-host.js', import.meta.url);
let HOST_EXEC = undefined;

/**
 * For tests: the engine host script (a module URL) the next workers start, or null for JOUST's own; and `execPath`, the
 * Node executable that runs it (a missing one makes the fork itself fail), or none for this process's.
 */
export function setEngineHostForTests(url, { execPath } = {}) {
  HOST = url ?? new URL('./toolchain-host.js', import.meta.url);
  HOST_EXEC = execPath;
  // The next build starts the new host: the current one is retired (stopped once its builds settle).
  if (current && !current.dead) {
    current.retiring = true;
    if (!current.pending.size) {
      current.dead = true;
      current.worker.terminate();
    }
  }
  current = null;
}

/**
 * NODE_OPTIONS split into arguments exactly as Node splits it (#80 review C14, S12; Node 22's
 * src/node_options.cc ParseNodeOptionsEnvVar): only an ASCII space outside double quotes separates arguments; a double
 * quote anywhere toggles quoting and is dropped; inside quotes a backslash takes the next character literally. An
 * unterminated quote or a trailing backslash is invalid, as Node says at startup.
 */
export function parseNodeOptions(value) {
  const s = String(value ?? '');
  const args = [];
  let quoted = false;
  let fresh = true;
  for (let i = 0; i < s.length; i++) {
    let c = s[i];
    if (c === '\\' && quoted) {
      if (i + 1 === s.length) throw new Error('invalid value for NODE_OPTIONS (invalid escape)');
      c = s[++i];
    } else if (c === ' ' && !quoted) {
      fresh = true;
      continue;
    } else if (c === '"') {
      quoted = !quoted;
      continue;
    }
    if (fresh) {
      args.push(c);
      fresh = false;
    } else args[args.length - 1] += c;
  }
  if (quoted) throw new Error('invalid value for NODE_OPTIONS (unterminated string)');
  return args;
}

/** An argument, quoted so that parseNodeOptions gives it back unchanged (spaces, tabs, quotes and backslashes kept). */
const quoteArg = (a) => `"${a.replace(/[\\"]/g, '\\$&')}"`;

/** Whether a parsed argument is an old-generation heap flag (V8 reads '-' and '_' alike, and one or two leading dashes). */
function isHeapFlag(arg) {
  const name = arg.split('=')[0].replace(/_/g, '-').replace(/^-{1,2}/, '--');
  return name === '--max-old-space-size' || name === '--max-heap-size';
}

/**
 * NODE_OPTIONS without its heap flags (#80 review F10, C14): parsed as Node parses it, the heap flags (by their decoded
 * names, whatever the quoting) removed with a separate value if one follows, and the rest written back quoted, so
 * every kept argument reaches the host exactly as the parent read it. Preloads (--require, --import: Yarn PnP, loaders)
 * still apply; the three-point measurement in the host still decides.
 */
export function stripHeapFlags(nodeOptions) {
  const args = parseNodeOptions(nodeOptions);
  const kept = [];
  for (let i = 0; i < args.length; i++) {
    if (isHeapFlag(args[i])) {
      if (!args[i].includes('=') && i + 1 < args.length && /^[0-9]+$/.test(args[i + 1])) i++;
      continue;
    }
    kept.push(args[i]);
  }
  return kept.map(quoteArg).join(' ');
}

/**
 * The engine host's environment: this process's, with NODE_OPTIONS replaced by its value without heap flags. On
 * Windows, whose environment is read ignoring case, every key that is NODE_OPTIONS ignoring case is removed and one
 * NODE_OPTIONS put back (the exact key's value, else the first variant's; #80 review C12); elsewhere only the exact
 * key is NODE_OPTIONS, and a node_options is an ordinary variable, kept as it is (#80 review S13).
 */
export function hostEnv(env = process.env, platform = process.platform) {
  const out = {};
  let options;
  const isOptions = (k) => (platform === 'win32' ? k.toUpperCase() === 'NODE_OPTIONS' : k === 'NODE_OPTIONS');
  for (const [k, v] of Object.entries(env)) {
    if (isOptions(k)) {
      if (k === 'NODE_OPTIONS' || options === undefined) options = v;
    } else out[k] = v;
  }
  const kept = stripHeapFlags(options);
  if (kept) out.NODE_OPTIONS = kept;
  return out;
}

let current = null;
let seq = 0;
/** #254 C180: per Aiken project parent, the settling of the last build queued there. */
const aikenQueues = new Map();
/** Every worker started and not yet exited. */
const live = new Set();

/** How many build workers are running (none left behind: #80 review S4). */
export function liveWorkers() {
  return live.size;
}

/**
 * A worker with these limits, in an engine host process of its own (#80 review C7, C8, C12, F10): forked without the
 * command line's Node flags and with NODE_OPTIONS stripped of its heap flags (hostEnv), so no inherited
 * --max-old-space-size reaches it, while preloads still do, and the worker's
 * resourceLimits are what V8 applies. The host measures them before any build (toolchain-heap.js); the startup timer
 * runs until that measurement has settled (#80 review C10). Its builds; what ends them.
 */
function spawn(limits) {
  const pending = new Map();
  // #254 C154, C155: on POSIX the host leads a process group of its own (detached), and every process the build starts (the
  // compiler's version check, the compiler, anything those start) inherits it. Stopping the host stops the whole group,
  // so nothing depends on a process being reported first, and nothing outlives an expired build.
  const child = fork(HOST, [JSON.stringify(limits)], { execArgv: [], env: hostEnv(), serialization: 'advanced', stdio: ['ignore', 'inherit', 'inherit', 'ipc'],
    detached: process.platform !== 'win32', ...(HOST_EXEC ? { execPath: HOST_EXEC } : {}) });
  const worker = {
    postMessage: (m) => child.send(m),
    ref: () => { child.ref(); child.channel?.ref(); },
    unref: () => { child.unref(); child.channel?.unref(); },
    terminate: () => stopHost(child),
  };
  const w = { worker, pending, key: `${limits.stackMb}/${limits.memoryMb}`, dead: false, retiring: false };
  live.add(child);
  // A fork the OS refused emits error and close, never exit (#80 review C13): either way it is no longer live.
  child.once('exit', () => live.delete(child));
  child.once('close', () => live.delete(child));
  child.once('error', () => { if (child.pid === undefined) live.delete(child); });
  const failAll = (e) => {
    if (w.dead) return;
    w.dead = true;
    if (current === w) current = null;
    clearTimeout(startup);
    ready.reject(e);
    for (const p of pending.values()) {
      clearTimeout(p.timer);
      p.reject(e);
    }
    pending.clear();
    worker.terminate();
  };
  w.failAll = failAll;
  // The host reports the measured heap first: a build never runs under another limit than the configured one.
  let ready;
  w.ready = new Promise((resolve, reject) => { ready = { resolve, reject }; });
  w.ready.catch(() => {});
  const startup = setTimeout(() => failAll(new Error(`the toolchain engine's worker did not start within ${limits.timeoutS} s`)),
    limits.timeoutS * 1000);
  startup.unref();
  worker.unref();
  let workerError = null;
  child.on('message', (m) => {
    if (m.ready) {
      clearTimeout(startup);
      const why = heapProblem(m.heapLimitMb, m.upMb, m.downMb, limits.memoryMb);
      if (why) failAll(new Error(why));
      else ready.resolve();
      return;
    }
    if (m.hostError) {
      failAll(new Error(m.hostError));
      return;
    }
    if (m.workerError) {
      // Its heap limit reached (ERR_WORKER_OUT_OF_MEMORY) or any other failure: every pending build fails, never the process.
      workerError = new Error(`the toolchain engine's worker failed: ${m.workerError.message}`
        + (m.workerError.code === 'ERR_WORKER_OUT_OF_MEMORY' ? ` (JOUST_ENGINE_MEMORY_MB=${limits.memoryMb})` : ''));
      failAll(workerError);
      return;
    }
    if (m.workerExit !== undefined) {
      failAll(new Error(`the toolchain engine's worker exited (code ${m.workerExit})`));
      return;
    }
    const p = pending.get(m.id);
    if (!p) return;
    if (m.started) {
      // The time limit counts this build's run, from when the worker takes it, not its wait behind another (F3).
      p.timer = setTimeout(() => failAll(new Error(`the toolchain engine did not finish within ${p.timeoutS} s`
        + ' (JOUST_ENGINE_TIMEOUT_S): its worker was stopped')), p.timeoutS * 1000);
      p.timer.unref();
      return;
    }
    settle(w, m.id);
    if (m.error) p.reject(new Error(m.error));
    else p.resolve(m.result);
  });
  child.on('error', (e) => failAll(new Error(`the toolchain engine's host failed: ${e?.message ?? e}`)));
  child.on('exit', (code, signal) => failAll(workerError
    ?? new Error(`the toolchain engine's host exited (${signal ?? `code ${code}`}) before it answered`)));
  return w;
}

/**
 * #254 C154, C155: stops an engine host with every process its builds started. On POSIX the host leads their process
 * group, which is killed whole, also after the host itself has exited (a group's id is not reused while any member
 * lives); on Windows the process tree is killed (taskkill /T).
 */
function stopHost(child) {
  if (child.pid === undefined) return;
  if (process.platform === 'win32') {
    // A host that has exited took its tree's links with it: what it started cannot be found from here (a limitation,
    // docs/reference/aiken-backend.md).
    if (child.exitCode !== null || child.signalCode !== null) return;
    const problem = killTree(child.pid);
    // #254 C165: never silently: the host's processes may survive.
    if (problem) console.error(`warning: the toolchain engine's host ${child.pid} and the processes it started could not be stopped (${problem}): stop them by hand`);
    try {
      child.kill('SIGKILL');
    } catch {
      // Already gone.
    }
    return;
  }
  try {
    process.kill(-child.pid, 'SIGKILL');
  } catch {
    // The group is gone.
  }
}

/**
 * #254 C165: kills a Windows process tree (taskkill /T /F), with what went wrong, or null: taskkill that cannot be run,
 * or exits other than 0, is a problem ({@code run} is spawnSync; a test passes its own).
 */
export function killTree(pid, run = spawnSync) {
  let r;
  try {
    r = run('taskkill', ['/pid', String(pid), '/T', '/F'], { stdio: ['ignore', 'ignore', 'pipe'], windowsHide: true, encoding: 'utf8' });
  } catch (e) {
    return `taskkill could not run: ${e.message}`;
  }
  if (r.error) return `taskkill could not run: ${r.error.message}`;
  if (r.status !== 0) return `taskkill ${r.signal ? `ended by ${r.signal}` : `exited ${r.status}`}${r.stderr ? `: ${String(r.stderr).trim()}` : ''}`;
  return null;
}

// A host leads its own process group, so the terminal's Ctrl-C does not reach it: whatever ends this process stops them,
// its exit and the signals that end it by default (each raised again when nothing else here handles it).
process.once('exit', () => {
  for (const child of live) stopHost(child);
});
// Watched from the start (a signal handle needs a descriptor, which a build may find exhausted).
if (process.platform !== 'win32') {
  for (const sig of ['SIGINT', 'SIGTERM', 'SIGHUP']) {
    const onSignal = () => {
      for (const child of live) stopHost(child);
      if (process.listenerCount(sig) === 1) {
        process.removeListener(sig, onSignal);
        process.kill(process.pid, sig);
      }
    };
    process.on(sig, onSignal);
  }
}

/** A build of `w` is over: forget it; an idle worker no longer holds the process, and a replaced one is stopped. */
function settle(w, id) {
  const p = w.pending.get(id);
  if (p) clearTimeout(p.timer);
  w.pending.delete(id);
  if (w.pending.size) return;
  if (w.retiring) {
    w.dead = true;
    w.worker.terminate();
  } else w.worker.unref();
}

/**
 * {@code engine.joust.build({ files, options })}, run in a worker with the engine's limits (engineLimits(), with
 * `limits` overriding the environment's, in the same ranges): a stack of stackMb (8 MB by default), so a cold engine
 * builds what the JVM builds; a heap of memoryMb, checked in the worker before any build runs; and timeoutS for each
 * build from when the worker starts it, after which the worker is stopped and its builds rejected. One worker per
 * process: a build with other stack or heap limits replaces it, and the replaced one is stopped once its builds settle.
 * A failure of the engine (its stack or heap exhausted, the time limit) is a rejected promise, never a crash. Invalid
 * limits throw before any build. With {@code aiken} ({ engineDir, binary, parent }: ADR-0026 D11 r24) the worker runs the
 * Node-only Aiken engine's two phases and the pinned compiler between them, in one message.
 */
export function buildInWorker({ files, options = {}, dir, limits, javaLibraries = {}, packages = {}, aiken } = {}) {
  const l = engineLimits(process.env, limits);
  const key = `${l.stackMb}/${l.memoryMb}`;
  if (aiken) {
    // #254 C148, C164: an Aiken build runs in a host of its own, stopped with its whole process group when the build
    // settles (succeeded, failed or expired), so nothing the compiler started outlives the build; JuLC builds keep the
    // shared host.
    // #254 C180: and one at a time per project parent: a build that succeeds prunes the other working projects beside
    // its own (aiken.js pruneProjects), so a build of the same project must not still need one. The time limit counts
    // from when the build's host takes it, not its wait here.
    // #254 C186: keyed by the parent's real path (that of its nearest existing ancestor while it does not exist yet), so
    // equivalent spellings (/tmp and /private/tmp on macOS) share the queue.
    const key = outputKey(String(aiken.parent ?? ''));
    const before = aikenQueues.get(key) ?? Promise.resolve();
    const mine = before.then(() => {
      const own = spawn(l);
      own.retiring = true;
      own.aikenDir = aiken.engineDir;
      return run(own, l, { files, options, dir, javaLibraries, packages, aiken });
    });
    const settled = mine.then(() => {}, () => {});
    aikenQueues.set(key, settled);
    settled.then(() => {
      if (aikenQueues.get(key) === settled) aikenQueues.delete(key);
    });
    return mine;
  }
  if (!current || current.dead || current.key !== key) {
    if (current && !current.dead) {
      // Replaced while it may still run a build (#80 review S4): stopped once that build settles, never left behind.
      current.retiring = true;
      if (!current.pending.size) {
        current.dead = true;
        current.worker.terminate();
      }
    }
    current = spawn(l);
  }
  return run(current, l, { files, options, dir, javaLibraries, packages });
}

/** Runs one build on worker {@code w}. */
function run(w, l, message) {
  const id = ++seq;
  return new Promise((resolve, reject) => {
    w.pending.set(id, { resolve, reject, timer: null, timeoutS: l.timeoutS });
    w.worker.ref();
    w.ready.then(() => {
      if (!w.pending.has(id)) return;
      try {
        w.worker.postMessage({ id, ...message });
      } catch (e) {
        // Not sent (files that cannot be cloned, say): the build fails, and a worker left with nothing to do is stopped
        // rather than kept alive by its reference until a timer (#80 review S4).
        settle(w, id);
        if (!w.pending.size && !w.dead) {
          w.dead = true;
          if (current === w) current = null;
          w.worker.terminate();
        }
        reject(e);
      }
    }, () => {});
  });
}
