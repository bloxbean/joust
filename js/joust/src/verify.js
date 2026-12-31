// ADR-0025 D7. The Wasm build owns the ABI and lock checks. The JVM proof runner gets a
// private copy of that successful build, never a directory containing stale outputs.
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync, mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, dirname, join, resolve, sep } from 'node:path';
import { packageJsonOf } from './aiken.js';
import { build } from './build.js';
import { VERSION_RE } from './project.js';

const PKG = '@julclang/joust-proof';

export function runtimeDigest(proof) {
  const files = [];
  for (const entry of readdirSync(proof, { recursive: true, withFileTypes: true })) {
    if (entry.isDirectory()) continue;
    if (!entry.isFile()) throw new Error('unexpected file type in ' + PKG);
    files.push(join(entry.parentPath, entry.name).slice(proof.length + 1).split(sep).join('/'));
  }
  const hash = createHash('sha256');
  for (const name of files.sort()) {
    hash.update(name).update('\0').update(createHash('sha256').update(readFileSync(join(proof, name))).digest());
  }
  return hash.digest('hex');
}

function installedProof() {
  const version = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8')).version;
  const pkg = packageJsonOf(process.cwd(), PKG);
  const hint = 'Run npm i -D --save-exact ' + PKG + '@' + version + ' in this project.';
  if (!pkg || JSON.parse(readFileSync(pkg, 'utf8')).version !== version) throw new Error('Verification needs ' + PKG + '. ' + hint);
  const proof = join(dirname(pkg), 'proof');
  try {
    if (runtimeDigest(proof) === JSON.parse(readFileSync(new URL('../engine/package.json', import.meta.url), 'utf8')).joustProof) return proof;
  } catch { /* Missing or incomplete installation. */ }
  throw new Error('The verification runtime does not match this build of JOUST. ' + hint);
}

function checkJava(probe) {
  const r = probe('java', ['-version'], { encoding: 'utf8', timeout: 10000 });
  const version = /version "(\d+)/.exec((r.stderr ?? '') + (r.stdout ?? ''));
  if (r.status !== 0 || !version || Number(version[1]) < 25)
    throw new Error('joust verify needs JDK 25 or newer on PATH. Check java -version.');
}

function options(config, [cmd, ...args]) {
  const input = { src: config.contracts, out: config.out, forVerification: true };
  const forward = [];
  const seen = new Set();
  for (let i = 0; i < args.length; i++) {
    const flag = args[i];
    if (seen.has(flag) && flag !== '--property') throw new Error(`duplicate flag ${flag}`);
    seen.add(flag);
    if (flag === '--verify' && cmd === 'build') continue;
    if (flag === '--traces') {
      input.traces = true;
      continue;
    }
    if (!['--src', '--out', '--property', '--backend', '--assurance', '--expected'].includes(flag)) {
      throw new Error(`unsupported option for verification: ${flag}`);
    }
    const value = args[++i];
    if (!value?.trim() || value.startsWith('-')) throw new Error(`missing value for ${flag}`);
    if (flag === '--backend' && value !== 'z3') throw new Error('expected --backend z3');
    if (flag === '--assurance' && value !== 'high') throw new Error('expected --assurance high');
    if (flag === '--src') input.src = value;
    else if (flag === '--out') input.out = value;
    else forward.push(flag, flag === '--expected' ? resolve(value) : value);
  }
  return { input, forward };
}

function stage(root, entries) {
  for (const [name, text] of entries) {
    const target = resolve(root, name);
    if (!target.startsWith(root + sep)) throw new Error(`invalid build path ${name}`);
    mkdirSync(dirname(target), { recursive: true });
    writeFileSync(target, text, { flag: 'wx' });
  }
}

// No global fallback. A stale second copy on Java's wildcard classpath would make the
// selected version depend on filesystem enumeration order.
function runner(proof, engine) {
  const lib = join(proof, 'lib');
  let jars;
  try {
    jars = readdirSync(lib, { withFileTypes: true }).filter((entry) => entry.name.endsWith('.jar'));
  } catch (e) {
    if (e.code !== 'ENOENT') throw e;
    jars = [];
  }
  if (lib.includes(delimiter) || !VERSION_RE.test(engine) || !['julc-state-proof', 'julc-state-dsl', 'julc-state-api'].every((module) => {
    const matches = jars.filter((j) => j.name.startsWith(module + '-'));
    return matches.length === 1 && matches[0].isFile() && matches[0].name === `${module}-${engine}.jar`;
  })) throw new Error(`missing or mismatched proof runtime for JOUST ${engine}. Reinstall @julclang/joust-proof.`);
  return join(lib, '*');
}

export async function verify(config, args, { compile = build, spawn = spawnSync, probe = spawnSync, proof } = {}) {
  let parsed;
  try {
    parsed = options(config, args);
  } catch (e) {
    e.code = 'JOUST_USAGE';
    throw e;
  }
  const { input, forward } = parsed;
  const result = await compile(input);
  if (!result.ok) return 1;
  const { engine, files, artifacts } = result.snapshot;
  proof ??= installedProof();
  const classpath = runner(proof, engine);
  const dir = mkdtempSync(join(tmpdir(), 'joust-verify-'));
  try {
    const sources = join(dir, 'contracts');
    const outputs = join(dir, 'artifacts');
    stage(sources, Object.entries(files));
    stage(outputs, artifacts);
    checkJava(probe);
    const run = spawn('java', ['-cp', classpath, 'org.julclang.state.dsl.v2.ProofMain',
      '--src', sources, '--artifacts', outputs, '--out', resolve(input.out, 'verification'), ...forward], {
      stdio: 'inherit',
      env: { ...process.env, JOUST_JSC_RUN_VECTORS: join(proof, 'jsc-interpreter/bin/run-vectors.js') },
    });
    if (run.error) throw new Error(`joust verify needs JDK 25 and Z3 on PATH (${run.error.message})`);
    return run.status ?? 1;
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}
