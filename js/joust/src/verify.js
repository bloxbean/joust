// ADR-0025 D7. The Wasm build owns the ABI and lock checks. The JVM proof runner gets a
// private copy of that successful build, never a directory containing stale outputs.
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, dirname, join, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { build } from './build.js';
import { VERSION_RE } from './project.js';

const PROOF = fileURLToPath(new URL('../proof/', import.meta.url));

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
  })) throw new Error(`missing or mismatched proof runtime for JOUST ${engine}. Reinstall @julclang/joust.`);
  return join(lib, '*');
}

export async function verify(config, args, { compile = build, spawn = spawnSync, proof = PROOF } = {}) {
  const { input, forward } = options(config, args);
  const result = await compile(input);
  if (!result.ok) return 1;
  const { engine, files, artifacts } = result.snapshot;
  const classpath = runner(proof, engine);
  const dir = mkdtempSync(join(tmpdir(), 'joust-verify-'));
  try {
    const sources = join(dir, 'contracts');
    const outputs = join(dir, 'artifacts');
    stage(sources, Object.entries(files));
    stage(outputs, artifacts);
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
