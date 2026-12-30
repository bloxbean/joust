// The toolchain engine's worker (ADR-0018 J18, r12; review r1 F2, S4): `joust build` runs the engine on a thread whose
// stack it sets (toolchain.js: ENGINE_STACK_MB), not on Node's main thread (about 1 MB), so a cold engine compiles what
// the JVM compiles. JuLC's own compiler passes recurse on the compiled term (bloxbean/julc#327):
// on 1 MB a cold engine stopped at about 250 else-if branches in a contract.
//
// On start it reports its effective heap limit, which toolchain.js checks against the configured one (#80 review C2:
// an inherited --max-old-space-size overrides resourceLimits). Builds run one at a time, in the order they arrive, and
// each says when it starts, so its time limit counts its own run, not its wait in the queue (#80 review F3).
import { parentPort } from 'node:worker_threads';
import { getHeapStatistics } from 'node:v8';
import { loadToolchain, loadAikenToolchain } from './toolchain.js';
import { AikenError, compileProject, fromBase64, pruneProjects, toBase64 } from './aiken.js';

const plain = (r) => JSON.parse(JSON.stringify(r, (k, v) => (typeof v === 'bigint' ? Number(v) : v)));

parentPort.postMessage({ ready: true, heapLimitMb: getHeapStatistics().heap_size_limit / 1048576 });

let queue = Promise.resolve();
parentPort.on('message', (m) => {
  queue = queue.then(() => run(m));
});

async function run({ id, files, options, dir, javaLibraries, packages, aiken }) {
  parentPort.postMessage({ id, started: true });
  try {
    if (aiken) {
      parentPort.postMessage({ id, result: plain(await aikenBuild({ files, options, javaLibraries, packages, aiken })) });
      return;
    }
    const engine = await loadToolchain({ dir });
    // ADR-0018 D9, D14 (M4): the npm packages' libraries (.jsc, by <package>/<path>) and Java library sources.
    parentPort.postMessage({ id, result: plain(engine.joust.build({ files, options, javaLibraries: javaLibraries ?? {}, packages: packages ?? {} })) });
  } catch (e) {
    parentPort.postMessage({ id, error: String(e?.message ?? e) });
  }
}

/**
 * ADR-0026 D11 (r24): an "onchain": "aiken" build, in this one message, so that phase one's handle never leaves the worker:
 * the Node-only Aiken engine's phase one, the pinned compiler on its project (aiken.js), and its attach, which checks what
 * the compiler run reports and attaches the scripts. {@code aiken}: { engineDir, binary, parent } (from the build). A
 * compile that fails is a diagnostic with its code (JSC1401, JSC1404) and nothing attached.
 */
/**
 * A diagnostic without the code its message repeats (#254 V707): the engine's refusals read "JSC1404: …" (AikenException),
 * sometimes nested ("JSC1404: error[JSC1404]: …"), and the build prints the code itself (error[JSC1404]: …).
 */
function bare(d) {
  if (!d?.code || typeof d.message !== 'string') return d;
  let m = d.message;
  for (let before = null; before !== m;) {
    before = m;
    for (const p of [`${d.code}: `, `error[${d.code}]: `]) if (m.startsWith(p)) m = m.slice(p.length);
  }
  return { ...d, message: m };
}

async function aikenBuild({ files, options, javaLibraries, packages, aiken }) {
  const engine = await loadAikenToolchain({ dir: aiken.engineDir });
  const one = engine.joust.aikenPhaseOne({ files, options, javaLibraries: javaLibraries ?? {}, packages: packages ?? {} });
  if (!one.handle) return { ...one.result, diagnostics: one.result.diagnostics.map(bare), aiken: null };
  let run;
  try {
    // #254 C154: the compiler runs in the engine host's process group, which the build supervisor (toolchain.js) stops
    // whole when the build expires.
    run = await compileProject({ projectFiles: fromBase64(one.projectFiles), binary: aiken.binary, traceLevel: one.traceLevel,
      parent: aiken.parent });
  } catch (e) {
    engine.joust.aikenDiscard({ handle: one.handle });
    const code = e instanceof AikenError ? e.code : 'JSC1404';
    return { ...one.result, ok: false, contracts: [], aiken: null,
      diagnostics: [...one.result.diagnostics.map(bare), { severity: 'error', message: String(e?.message ?? e), file: null, line: -1,
        col: -1, source: 'aiken', code }] };
  }
  // The report as JSON text (#254 C162: the engine reads and spends the handle before it decodes anything else).
  const two = engine.joust.aikenAttach(JSON.stringify({ handle: one.handle, where: run.dir, before: toBase64(run.before), after: toBase64(run.after),
    blueprint: Buffer.from(run.blueprint).toString('base64'), versionExit: run.versionExit, versionOutput: run.versionOutput,
    binary: run.binary, compilerSha256: run.compilerSha256 }));
  if (two.result.ok) pruneProjects(aiken.parent, run.dir);
  two.result.diagnostics = two.result.diagnostics.map(bare);
  return { ...two.result, aiken: two.result.ok ? { project: run.dir, resources: two.resources } : { project: run.dir } };
}
