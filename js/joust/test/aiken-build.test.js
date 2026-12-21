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
    assert.match(errors.join('\n'), /has no compiler binary/);
    assert.equal(out('Counter.plutus').trim(), script, 'the last build stays');
  });
