// ADR-0026 D11 (r24): `joust build` of an "onchain": "aiken" project, end to end: create-joust --onchain aiken, the Aiken
// engine (@julclang/joust-aiken, from js/joust-aiken/engine: ./gradlew :julc-state-toolchain:toolchainAikenWasm) and the
// pinned compiler (AIKEN_BIN, JOUST_AIKEN, else aikup's ~/.aiken/bin/aiken), installed in the project as npm would: the
// package at 1.1.23 with its binary at node_modules/.bin_real/aiken. Skipped without the engine or the compiler; under
// JOUST_AIKEN_REQUIRED=true a missing one fails instead.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, realpathSync, rmSync, symlinkSync, writeFileSync, chmodSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { plutusScriptHash } from '@julclang/state-client';
import { unwrapScript } from '../playground/check.js';

const AIKEN_PKG = fileURLToPath(new URL('../../joust-aiken/', import.meta.url));
const SCAFFOLD = new URL('../../create-joust/src/scaffold.js', import.meta.url);
const engine = existsSync(join(AIKEN_PKG, 'engine', 'joust-toolchain-aiken.js'));
const binary = [process.env.AIKEN_BIN, process.env.JOUST_AIKEN, join(homedir(), '.aiken', 'bin', 'aiken')].find((b) => b && existsSync(b));
const pinned = (() => {
  try {
    return /^aiken v1\.1\.23(\+[0-9A-Za-z]+)?$/.test(execFileSync(binary, ['--version'], { encoding: 'utf8' }).trim());
  } catch {
    return false;
  }
})();
const missing = !engine ? 'no Aiken engine in js/joust-aiken/engine' : !pinned ? 'no Aiken v1.1.23 (AIKEN_BIN)' : null;
if (missing && process.env.JOUST_AIKEN_REQUIRED === 'true') throw new Error(`JOUST_AIKEN_REQUIRED: ${missing}`);

/** A project as `npm create joust -- --onchain aiken` and `npm install` make it (this repository's packages linked). */
async function project(t) {
  const { scaffold } = await import(SCAFFOLD);
  const dir = join(realpathSync(mkdtempSync(join(tmpdir(), 'joust-aiken-build-'))), 'app');
  t.after(() => rmSync(join(dir, '..'), { recursive: true, force: true }));
  scaffold({ dir, template: 'node', lang: 'jsc', onchain: 'aiken' });
  const pkg = JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8'));
  mkdirSync(join(dir, 'node_modules', '@julclang'), { recursive: true });
  symlinkSync(AIKEN_PKG, join(dir, 'node_modules', '@julclang', 'joust-aiken'));
  assert.equal(JSON.parse(readFileSync(join(AIKEN_PKG, 'package.json'), 'utf8')).version, pkg.devDependencies['@julclang/joust-aiken']);
  const aiken = join(dir, 'node_modules', '@aiken-lang', 'aiken');
  mkdirSync(join(aiken, 'node_modules', '.bin_real'), { recursive: true });
  writeFileSync(join(aiken, 'package.json'), JSON.stringify({ name: '@aiken-lang/aiken', version: pkg.devDependencies['@aiken-lang/aiken'] }));
  symlinkSync(binary, join(aiken, 'node_modules', '.bin_real', 'aiken'));
  return dir;
}

test('joust build with "onchain": "aiken": the Aiken engine and the pinned compiler, each description naming its script',
  { skip: missing ?? false, timeout: 600_000 }, async (t) => {
    const { build } = await import('../src/build.js');
    const dir = await project(t);
    const logs = [];
    const r = await build({ root: dir, log: (l) => logs.push(l) });
    assert.ok(r.ok, JSON.stringify(r.diagnostics) + '\n' + logs.join('\n'));
    assert.ok(logs.some((l) => l.startsWith('onchain: aiken (@aiken-lang/aiken@1.1.23, ')), logs.join('\n'));
    const out = (f) => readFileSync(join(dir, 'build', 'joust', f), 'utf8');
    const description = JSON.parse(out('Counter.json'));
    const script = out('Counter.plutus').trim();
    const hash = plutusScriptHash(unwrapScript(script), 3);
    assert.deepEqual(description['x-joust'].onchain, { backend: 'aiken', scriptHash: hash });
    const [entry] = JSON.parse(out('contracts.json'));
    assert.equal(entry.script, script);
    assert.equal(entry.built.onchain.backend, 'aiken');
    assert.equal(entry.built.onchain.scriptHash, hash);
    assert.match(entry.built.onchain.compiler.version, /^v1\.1\.23/);
    assert.equal(entry.built.onchain.traceLevel, 'compact');
    // #254 C140: the transition programs are built (the runtime runs them), the JuLC build's of the same contract.
    assert.ok(Object.keys(entry.transitions).includes('init'), JSON.stringify(Object.keys(entry.transitions)));
    const { buildInWorker } = await import('../src/toolchain.js');
    const jsc = readdirSync(join(dir, 'contracts'), { recursive: true }).filter((f) => f.endsWith('.jsc'));
    const julc = await buildInWorker({ files: Object.fromEntries(jsc.map((f) => [f, readFileSync(join(dir, 'contracts', f), 'utf8')])) });
    assert.ok(julc.ok, JSON.stringify(julc.diagnostics));
    assert.deepEqual(entry.transitions, julc.contracts.find((c) => c.name === 'Counter').transitions);
    assert.ok(!logs.some((l) => /not compiled/.test(l)), logs.join('\n'));
    const lock = JSON.parse(out('joust.lock.json'));
    assert.equal(lock.contracts['app.Counter'].onchain.scriptHash, hash);
    assert.equal(lock.contracts['app.Counter'].scriptHash, hash);
    // The generated Java carries the mark; the kept project is the one compiled.
    const generated = readdirSync(join(dir, 'build', 'joust', 'generated'), { recursive: true }).filter((f) => f.endsWith('Counter.java'));
    assert.ok(generated.length, 'generated Java');
    assert.match(readFileSync(join(dir, 'build', 'joust', 'generated', generated[0]), 'utf8'), /@org\.julclang\.state\.api\.OnchainBinding\(backend = "aiken", sha256 = "[0-9a-f]{64}"\)/);
    const projects = () => readdirSync(join(dir, '.joust', 'aiken')).filter((n) => n.startsWith('project-'));
    assert.equal(projects().length, 1);
    assert.ok(existsSync(join(dir, '.joust', 'aiken', projects()[0], 'plutus.json')));
    assert.ok(logs.some((l) => l.startsWith('the Aiken project: .joust/aiken/project-')), logs.join('\n'));

    // #254 C158, C159: the build's outputs pass the snapshot check (clients regenerated, the lock and its script hashes),
    // and so do a JuLC build's of the same template.
    const { checkOutputs, snapshotOutputs } = await import('../src/pairing.js');
    checkOutputs(snapshotOutputs(join(dir, 'build', 'joust')));
    const { scaffold } = await import(SCAFFOLD);
    const plain = join(dir, '..', 'plain');
    scaffold({ dir: plain, template: 'node', lang: 'jsc' });
    const pr = await build({ root: plain, log: () => {} });
    assert.ok(pr.ok, JSON.stringify(pr.diagnostics));
    const plainOut = snapshotOutputs(join(plain, 'build', 'joust'));
    assert.ok(JSON.parse(plainOut.get('joust.lock.json')).contracts['app.Counter'].scriptHash, 'a JuLC lock names its script hash');
    checkOutputs(plainOut);

    // Again: the same script (a reproducible build), and one kept project.
    const again = await build({ root: dir, log: () => {} });
    assert.ok(again.ok);
    assert.equal(out('Counter.plutus').trim(), script);
    assert.equal(projects().length, 1);

    // A compiler that is not the pin: JSC1401, and the last build's outputs stay.
    const fake = join(dir, 'fake-aiken');
    writeFileSync(fake, Buffer.concat([Buffer.from([0x7f, 0x45, 0x4c, 0x46]), Buffer.from('\n')]));
    const shim = join(dir, 'node_modules', '@aiken-lang', 'aiken', 'node_modules', '.bin_real', 'aiken');
    rmSync(shim);
    writeFileSync(shim, '#!/bin/sh\necho "aiken v1.1.24"\n');
    chmodSync(shim, 0o755);
    const errors = [];
    t.mock.method(console, 'error', (m) => errors.push(m));
    const refused = await build({ root: dir, log: () => {} });
    assert.equal(refused.ok, false);
    assert.equal(refused.diagnostics[0].code, 'JSC1401');
    assert.doesNotMatch(refused.diagnostics[0].message, /^(error\[|JSC14)/, '#254 V707: the code is printed once, by the build');
    assert.match(errors.join('\n'), /has no compiler binary/);
    assert.equal(out('Counter.plutus').trim(), script, 'the last build stays');
  });

test('#254 C147: a build that expires while the compiler runs stops the compiler', { skip: missing ?? (process.platform === 'win32'), timeout: 600_000 },
  async (t) => {
    const { buildInWorker } = await import('../src/toolchain.js');
    const dir = await project(t);
    const pidFile = join(dir, 'compiler.pid');
    const slow = join(dir, 'slow-aiken');
    writeFileSync(slow, `#!/bin/sh\nif [ "$1" = "--version" ]; then echo "aiken v1.1.23"; exit 0; fi\necho $$ > '${pidFile}'\nexec sleep 600\n`);
    chmodSync(slow, 0o755);
    const jsc = readdirSync(join(dir, 'contracts'), { recursive: true }).filter((f) => f.endsWith('.jsc'));
    const files = Object.fromEntries(jsc.map((f) => [f, readFileSync(join(dir, 'contracts', f), 'utf8')]));
    // Phase one finishes well within the limit; the compiler never does.
    await assert.rejects(buildInWorker({ files, options: { 'joust.onchain': 'aiken' }, limits: { timeoutS: 240 },
      aiken: { engineDir: join(AIKEN_PKG, 'engine'), binary: slow, parent: join(dir, '.joust', 'aiken') } }), /did not finish within 240 s/);
    assert.ok(existsSync(pidFile), 'the compiler had started');
    const pid = Number(readFileSync(pidFile, 'utf8').trim());
    const alive = () => {
      try {
        process.kill(pid, 0);
        return true;
      } catch {
        return false;
      }
    };
    for (let i = 0; i < 50 && alive(); i++) await new Promise((r) => setTimeout(r, 100));
    const left = alive();
    if (left) process.kill(pid, 'SIGKILL');
    // The expired build's project stays behind, read-only (the next successful build prunes it): prune it for cleanup.
    const { pruneProjects } = await import('../src/aiken.js');
    pruneProjects(join(dir, '.joust', 'aiken'), null);
    assert.equal(left, false, `the compiler ${pid} was stopped with the build`);
  });
