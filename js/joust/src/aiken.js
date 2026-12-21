// ADR-0026 D11 (r24): the npm build's Aiken step. `joust build` with "onchain": "aiken" runs the Node-only toolchain
// engine (@julclang/joust-aiken: phase one, then attach), and between the two phases the pinned compiler, here: the
// project's files written into a fresh owner-only directory, `aiken build -D -t <level>` run offline, and the files and
// the blueprint read back. The engine checks all of it with the JVM build's own checks (ProjectChecks: the stdlib, the
// support library, the project's sources before and after, the compiler and Plutus versions; AikenVersion: the pin), so
// this module is plumbing: it decides nothing the engine does not check again, and runs only what the build trusts (the
// compiler binary, ADR-0026 §2).
//
// The compiler: the real binary of the project's @aiken-lang/aiken dev dependency at the pinned version (its install
// script puts it at node_modules/@aiken-lang/aiken/node_modules/.bin_real/aiken), never the package's launcher, which
// downloads the binary on first use; else `aiken` on PATH, when it is a binary (aikup's), not a launcher script. Missing:
// JSC1401 with the install hint.

import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import {
  accessSync, chmodSync, closeSync, constants, existsSync, lstatSync, mkdirSync, mkdtempSync, openSync, readFileSync, readSync,
  readdirSync, rmSync, statSync, writeFileSync,
} from 'node:fs';
import { basename, delimiter, dirname, isAbsolute, join, normalize, resolve, sep } from 'node:path';

/** The npm package of the pinned compiler, and its version (the compiler reports v1.1.23). */
export const AIKEN_NPM = '@aiken-lang/aiken';
export const AIKEN_VERSION = '1.1.23';
/** The optional npm package holding the Node-only Aiken engine (ADR-0026 D11 r24). */
export const ENGINE_PACKAGE = '@julclang/joust-aiken';

/** Where a compiler run keeps its projects, under the project root (a dot-directory: never contract sources). */
export const PROJECTS_DIR = '.joust/aiken';

const CLOSED_PROXY = 'http://127.0.0.1:9';
const PROXY_VARIABLES = ['HTTP_PROXY', 'HTTPS_PROXY', 'ALL_PROXY', 'http_proxy', 'https_proxy', 'all_proxy'];
const VERSION_TIMEOUT_MS = 60_000;
const BUILD_TIMEOUT_MS = 600_000;

/** A refusal of the build's Aiken set-up or step, with its catalogue code (JSC1401 compiler, JSC1404 build). */
export class AikenError extends Error {
  constructor(message, code = 'JSC1401') {
    super(message);
    this.code = code;
  }
}

/** How to install what an npm project with "onchain": "aiken" needs. */
export function installHint(version) {
  return `add the compiler and the Aiken engine as dev dependencies: npm i -D ${AIKEN_NPM}@${AIKEN_VERSION}`
    + ` ${ENGINE_PACKAGE}@${version ?? '<this joust\'s version>'} (npm create joust -- --onchain aiken does), or install Aiken`
    + ` v${AIKEN_VERSION} with aikup (aikup install v${AIKEN_VERSION})`;
}

/** Whether {@code file}'s first bytes are "#!" (a script: an npm launcher, not the compiler). */
function isScript(file) {
  const fd = openSync(file, 'r');
  try {
    const head = Buffer.alloc(2);
    return readSync(fd, head, 0, 2, 0) === 2 && head.toString('latin1') === '#!';
  } finally {
    closeSync(fd);
  }
}

/**
 * The package.json of the package {@code name} as Node resolves it from {@code root}: node_modules/<name> in root and each
 * directory above it. Read from the directories, not through require.resolve, which a package's "exports" may refuse.
 * Null when there is none.
 */
export function packageJsonOf(root, name) {
  for (let d = resolve(root); ; d = dirname(d)) {
    if (basename(d) !== 'node_modules') {
      const p = join(d, 'node_modules', ...name.split('/'), 'package.json');
      if (existsSync(p) && statSync(p).isFile()) return p;
    }
    if (dirname(d) === d) return null;
  }
}

function executable(file) {
  try {
    if (!statSync(file).isFile()) return false;
    accessSync(file, constants.X_OK);
    return true;
  } catch {
    return false;
  }
}

/**
 * The pinned compiler of the project at {@code root}: { binary, from }. The project's own @aiken-lang/aiken (resolved
 * from the project, as Node resolves its imports) must be the pinned version, and its binary must have been installed
 * (its install script); a project without it uses `aiken` on PATH, which must be a binary. Throws AikenError (JSC1401).
 */
export function locateAiken(root, { env = process.env, platform = process.platform, version } = {}) {
  const exe = platform === 'win32' ? 'aiken.exe' : 'aiken';
  const pkgPath = packageJsonOf(root, AIKEN_NPM);
  if (pkgPath) {
    const pkg = JSON.parse(readFileSync(pkgPath, 'utf8'));
    if (pkg.version !== AIKEN_VERSION) {
      throw new AikenError(`the project's ${AIKEN_NPM} is ${pkg.version}, but JOUST runs only Aiken v${AIKEN_VERSION} (ADR-0026 D5:`
        + ` every version gives other script hashes): ${installHint(version)}`);
    }
    const binary = join(dirname(pkgPath), 'node_modules', '.bin_real', exe);
    if (!executable(binary) || isScript(binary)) {
      throw new AikenError(`the project's ${AIKEN_NPM}@${AIKEN_VERSION} has no compiler binary at ${binary}: its install script did`
        + ` not run (an install with --ignore-scripts?). Run npm rebuild ${AIKEN_NPM}; JOUST never runs the package's launcher,`
        + ' which downloads the compiler on first use');
    }
    return { binary, from: `${AIKEN_NPM}@${pkg.version}` };
  }
  for (const d of String(env.PATH ?? '').split(delimiter)) {
    if (!d) continue;
    // #254 C143: absolute (a relative PATH entry against this process's directory), so the file inspected, hashed and run
    // is one file, whatever directory a subprocess starts in.
    const candidate = resolve(d, exe);
    if (!executable(candidate)) continue;
    if (isScript(candidate)) {
      throw new AikenError(`${candidate} is a script (an npm launcher such as ${AIKEN_NPM}'s, which downloads the compiler on first`
        + ` use), not the compiler: ${installHint(version)}`);
    }
    return { binary: candidate, from: 'PATH' };
  }
  throw new AikenError(`no Aiken compiler: ${installHint(version)}`);
}

/**
 * The Node-only Aiken engine of the project at {@code root}: { dir, version } of its @julclang/joust-aiken, which must be
 * this joust's version {@code version} (an engine of another JOUST version generates other validators). Throws
 * AikenError (JSC1401).
 */
export function locateEngine(root, version) {
  const pkgPath = packageJsonOf(root, ENGINE_PACKAGE);
  if (!pkgPath) {
    throw new AikenError(`"onchain": "aiken" needs ${ENGINE_PACKAGE}, the Aiken engine, which the project does not have: ${installHint(version)}`);
  }
  const pkg = JSON.parse(readFileSync(pkgPath, 'utf8'));
  if (pkg.version !== version) {
    throw new AikenError(`the project's ${ENGINE_PACKAGE} is ${pkg.version}, but this joust is ${version}: install ${ENGINE_PACKAGE}@${version}`);
  }
  const dir = join(dirname(pkgPath), 'engine');
  for (const f of ['joust-toolchain-aiken.js', 'joust-toolchain-aiken.js.wasm']) {
    if (!existsSync(join(dir, f))) throw new AikenError(`${ENGINE_PACKAGE}@${pkg.version} has no ${f} in ${dir}: reinstall it`);
  }
  return { dir, version: pkg.version };
}

/** The compiler's environment: this process's, offline (every proxy variable at a closed port), without colours. */
function offlineEnv(env = process.env) {
  const out = { ...env };
  delete out.NO_PROXY;
  delete out.no_proxy;
  for (const v of PROXY_VARIABLES) out[v] = CLOSED_PROXY;
  out.NO_COLOR = '1';
  return out;
}

/** A path the engine gave, refused unless it is relative and stays inside the project. */
function inside(dir, rel) {
  if (typeof rel !== 'string' || !rel || isAbsolute(rel) || rel.split(/[\\/]/).includes('..')) {
    throw new AikenError(`the Aiken engine gave a project path outside the project: ${JSON.stringify(rel)}`, 'JSC1404');
  }
  const p = normalize(join(dir, rel));
  if (!p.startsWith(dir + sep)) throw new AikenError(`the Aiken engine gave a project path outside the project: ${rel}`, 'JSC1404');
  return p;
}

/**
 * The project's files the engine's checks read, by path relative to {@code dir}: aiken.toml and aiken.lock, everything
 * under lib/ and validators/, and the vendored stdlib (build/packages/aiken-lang-stdlib/). A symbolic link or anything
 * but a regular file or directory there is refused, as the JVM build refuses it (AikenResources.readDir).
 */
export function readProject(dir) {
  const out = {};
  const file = (rel) => {
    const p = join(dir, rel);
    const st = lstatSync(p, { throwIfNoEntry: false });
    if (!st) return;
    if (!st.isFile()) throw new AikenError(`not a regular file in the Aiken project: ${p}`, 'JSC1404');
    out[rel] = readFileSync(p);
  };
  const walk = (rel) => {
    const p = join(dir, rel);
    const st = lstatSync(p, { throwIfNoEntry: false });
    if (!st) return;
    if (st.isSymbolicLink()) throw new AikenError(`a symbolic link in the Aiken project: ${p}`, 'JSC1404');
    if (st.isDirectory()) {
      for (const n of readdirSync(p).sort()) walk(rel + '/' + n);
    } else if (st.isFile()) {
      out[rel] = readFileSync(p);
    } else {
      throw new AikenError(`not a regular file in the Aiken project: ${p}`, 'JSC1404');
    }
  };
  file('aiken.toml');
  file('aiken.lock');
  walk('lib');
  walk('validators');
  walk('build/packages/aiken-lang-stdlib');
  return out;
}

/** Makes lib/ and validators/ under {@code dir} read-only (or writable again), as the JVM build does where POSIX allows. */
function setReadOnly(dir, readOnly) {
  if (process.platform === 'win32') return;
  for (const sub of ['lib', 'validators']) {
    const root = join(dir, sub);
    if (!existsSync(root)) continue;
    const all = [];
    const walk = (p) => {
      all.push(p);
      if (lstatSync(p).isDirectory()) for (const n of readdirSync(p)) walk(join(p, n));
    };
    walk(root);
    // Writable again from the top down, read-only from the bottom up, so that every directory can be entered.
    for (const p of readOnly ? all.reverse() : all) {
      const d = lstatSync(p).isDirectory();
      chmodSync(p, readOnly ? (d ? 0o500 : 0o400) : (d ? 0o700 : 0o600));
    }
  }
}

/** Drops what a pseudo-terminal adds: carriage returns, control characters and colour escapes (AikenCompiler.clean). */
export function clean(s) {
  // Colour escapes, and OSC sequences such as OSC 8 hyperlinks (ESC ] … BEL or ESC \\), keeping a link's text (#254 V707).
  const noAnsi = s.replace(/\u001B\][^\u0007\u001B]*(?:\u0007|\u001B\\)/g, '').replace(/\u001B\[[0-9;?]*[A-Za-z]/g, '');
  let out = '';
  for (const c of noAnsi) {
    if (c === '\b') {
      if (out && !out.endsWith('\n')) out = out.slice(0, -1);
    } else if (c === '\n' || c === '\t' || c >= ' ') {
      out += c;
    }
  }
  return out;
}

/**
 * Runs {@code binary args} in {@code cwd} with {@code env}, its output collected (at most 64 MiB): { status, signal, stdout,
 * stderr, error }. #254 C147: the process is the build supervisor's to stop. On POSIX it leads a process group of its own
 * (detached), so the whole group can be killed; {@code onProcess(pid, true)} reports it when it starts and
 * {@code onProcess(pid, false)} when it is gone, so the supervisor (toolchain.js) kills it, with anything it started,
 * when the build expires. It is also killed after {@code timeoutMs}.
 */
function runProcess(binary, args, { cwd, env, timeoutMs, onProcess = () => {} }) {
  return new Promise((resolvePromise) => {
    const posix = process.platform !== 'win32';
    let child;
    try {
      child = spawn(binary, args, { cwd, env, detached: posix, stdio: ['ignore', 'pipe', 'pipe'] });
    } catch (e) {
      resolvePromise({ status: null, signal: null, stdout: '', stderr: '', error: e });
      return;
    }
    const out = [];
    const err = [];
    let size = 0;
    let error = null;
    const kill = () => {
      try {
        if (posix && child.pid) process.kill(-child.pid, 'SIGKILL');
        else child.kill('SIGKILL');
      } catch {
        // Already gone.
      }
    };
    const take = (into) => (chunk) => {
      size += chunk.length;
      if (size > 64 * 1024 * 1024) {
        error ??= new Error('more than 64 MiB of output');
        kill();
      } else into.push(chunk);
    };
    child.stdout.on('data', take(out));
    child.stderr.on('data', take(err));
    if (child.pid) onProcess(child.pid, true);
    const timer = setTimeout(() => {
      error ??= new Error(`timed out after ${timeoutMs / 1000} s`);
      kill();
    }, timeoutMs);
    child.once('error', (e) => { error ??= e; });
    child.once('close', (status, signal) => {
      clearTimeout(timer);
      // The group's other processes (a launcher's children) go with it.
      if (posix && child.pid) {
        try {
          process.kill(-child.pid, 'SIGKILL');
        } catch {
          // None left.
        }
      }
      if (child.pid) onProcess(child.pid, false);
      resolvePromise({ status, signal, stdout: Buffer.concat(out).toString('utf8'), stderr: Buffer.concat(err).toString('utf8'), error });
    });
  });
}

/** The compiler's diagnostics: it prints them only to a terminal, so the failed command again under `script`, where there is one. */
async function underTerminal(dir, command, env, onProcess) {
  const script = '/usr/bin/script';
  if (!existsSync(script)) return null;
  let r;
  if (process.platform === 'darwin') {
    r = await runProcess(script, ['-q', '/dev/null', ...command], { cwd: dir, env, timeoutMs: BUILD_TIMEOUT_MS, onProcess });
  } else if (process.platform === 'linux') {
    const quoted = command.map((c) => `'${c.replace(/'/g, "'\\''")}'`).join(' ');
    r = await runProcess(script, ['-qec', quoted, '/dev/null'], { cwd: dir, env, timeoutMs: BUILD_TIMEOUT_MS, onProcess });
  } else {
    return null;
  }
  return r.error ? null : clean((r.stdout ?? '') + (r.stderr ?? ''));
}

/** {@code binary --version}: { exit, output }; a failure to run is exit -1 with the reason as output. */
export async function compilerVersion(binary, env = process.env, onProcess) {
  const r = await runProcess(binary, ['--version'], { cwd: dirname(binary), env: offlineEnv(env), timeoutMs: VERSION_TIMEOUT_MS, onProcess });
  if (r.error) return { exit: -1, output: `cannot run ${binary}: ${r.error.message}` };
  return { exit: r.status ?? -1, output: (r.stdout ?? '') + (r.stderr ?? '') };
}

/**
 * #254 C142: the pin, checked before the compiler is given the project (AikenVersion.check's rule: exit 0 and the whole
 * output `aiken v1.1.23` with at most a +commit tag). The engine checks the same report again at attach. Throws
 * AikenError (JSC1401).
 */
export function checkVersion(binary, { exit, output }) {
  const out = String(output ?? '').trim();
  if (exit !== 0) throw new AikenError(`${binary} --version exited with ${exit} ("${out}"). ${installHint()}`);
  const m = /^aiken (v\d+\.\d+\.\d+)(\+[0-9A-Za-z]+)?$/.exec(out);
  if (!m || m[1] !== `v${AIKEN_VERSION}`) {
    throw new AikenError(`${binary} reports "${out}", but JOUST runs only Aiken v${AIKEN_VERSION} (ADR-0026 D5: every version`
      + ` gives other script hashes). ${installHint()}`);
  }
}

/**
 * Runs the pinned compiler on the Aiken project {@code projectFiles} ({ path: Buffer }, from phase one) in a fresh,
 * owner-only directory under {@code parent} (kept, for inspection): checks the compiler's version (JSC1401), writes the
 * files, reads them back, makes lib/ and validators/ read-only, runs `aiken build -D -t <traceLevel>` offline, and reads
 * the blueprint once and the files again. Returns what the engine's attach checks: { dir, before, after, blueprint,
 * versionExit, versionOutput, binary, compilerSha256 }. A failed build throws AikenError (JSC1404) naming the kept
 * directory and the compiler's diagnostics. {@code onProcess} (runProcess) hears of every subprocess it starts.
 */
export async function compileProject({ projectFiles, binary, traceLevel, parent, env = process.env, onProcess }) {
  if (!['silent', 'compact', 'verbose'].includes(traceLevel)) throw new AikenError(`no trace level ${traceLevel}`, 'JSC1404');
  // #254 C143: one file, named absolutely, is inspected, hashed and run.
  if (typeof binary !== 'string' || !isAbsolute(binary)) throw new AikenError(`the compiler is not an absolute path: ${binary}`);
  // #254 C151: the blueprint is only ever the one this run's compiler writes.
  for (const rel of Object.keys(projectFiles)) {
    if (normalize(rel) === 'plutus.json') throw new AikenError('the Aiken engine gave a project with a plutus.json: only the compiler writes one', 'JSC1404');
  }
  const version = await compilerVersion(binary, env, onProcess);
  checkVersion(binary, version);
  const compilerSha256 = createHash('sha256').update(readFileSync(binary)).digest('hex');
  mkdirSync(parent, { recursive: true, mode: 0o700 });
  const dir = mkdtempSync(join(parent, 'project-'));
  chmodSync(dir, 0o700);
  for (const [rel, bytes] of Object.entries(projectFiles)) {
    const p = inside(dir, rel);
    mkdirSync(dirname(p), { recursive: true });
    writeFileSync(p, bytes, { flag: 'wx' });
  }
  const before = readProject(dir);
  const offline = offlineEnv(env);
  const args = ['build', '-D', '-t', traceLevel];
  const blueprintPath = join(dir, 'plutus.json');
  rmSync(blueprintPath, { force: true });
  setReadOnly(dir, true);
  try {
    const r = await runProcess(binary, args, { cwd: dir, env: offline, timeoutMs: BUILD_TIMEOUT_MS, onProcess });
    if (r.error || r.status !== 0) {
      const shown = `aiken ${args.join(' ')}`;
      let msg = `\`${shown}\` failed (${r.error ? r.error.message : r.signal ? `signal ${r.signal}` : `exit ${r.status}`}) in ${dir}. A compile`
        + ' error or warning in generated Aiken is a JOUST bug: please report it with the project directory, which is kept.';
      const diagnostics = r.error ? null : await underTerminal(dir, [binary, ...args], offline, onProcess);
      if (diagnostics?.trim()) msg += '\n' + diagnostics.trim();
      else {
        if (r.stderr?.trim()) msg += '\n' + r.stderr.trim();
        msg += `\nThe compiler prints its diagnostics only to a terminal: run \`cd ${dir} && ${binary} ${args.join(' ')}\` in one to see them.`;
      }
      throw new AikenError(msg, 'JSC1404');
    }
    const st = lstatSync(blueprintPath, { throwIfNoEntry: false });
    if (!st?.isFile()) throw new AikenError(`aiken build succeeded in ${dir} but wrote no plutus.json`, 'JSC1404');
    const blueprint = readFileSync(blueprintPath);
    const after = readProject(dir);
    return { dir, before, after, blueprint, versionExit: version.exit, versionOutput: version.output, binary, compilerSha256 };
  } finally {
    setReadOnly(dir, false);
  }
}

/** Removes the projects under {@code parent} other than {@code keep} (after a successful build: the last one stays). */
export function pruneProjects(parent, keep) {
  if (!existsSync(parent)) return;
  for (const n of readdirSync(parent)) {
    const p = join(parent, n);
    if (p === keep || !n.startsWith('project-')) continue;
    try {
      setReadOnly(p, false);
      rmSync(p, { recursive: true, force: true });
    } catch {
      // A project left behind is not a failed build.
    }
  }
}

/** { path: Buffer } as { path: base64 }, and back. */
export const toBase64 = (files) => Object.fromEntries(Object.entries(files).map(([p, b]) => [p, Buffer.from(b).toString('base64')]));
export const fromBase64 = (files) => Object.fromEntries(Object.entries(files ?? {}).map(([p, s]) => [p, Buffer.from(s, 'base64')]));
