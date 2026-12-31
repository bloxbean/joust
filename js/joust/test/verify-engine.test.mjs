// CI runs this suite explicitly with this commit's staged engine, proof runtime and pinned Z3.
// No skipping a missing tool. Ordinary npm tests can run without Java or a solver.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

function project(t) {
  const root = mkdtempSync(join(tmpdir(), 'joust verify engine '));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const cli = (...args) => spawnSync(process.execPath, [fileURLToPath(new URL('../bin/joust.js', import.meta.url)), ...args],
    { cwd: root, encoding: 'utf8', timeout: 240_000 });
  mkdirSync(join(root, 'node_modules/@julclang'), { recursive: true });
  symlinkSync(fileURLToPath(new URL('..', import.meta.url)), join(root, 'node_modules/@julclang/joust'), 'junction');
  symlinkSync(fileURLToPath(new URL('../../joust-proof/', import.meta.url)),
    join(root, 'node_modules/@julclang/joust-proof'), 'junction');
  writeFileSync(join(root, 'joust.config.json'), '{}');
  return { root, cli };
}

test('verify the create-joust counter, reject a false proof, and keep the ABI gate', { timeout: 1_200_000 }, (t) => {
  const { root, cli } = project(t);
  const template = fileURLToPath(new URL('../../create-joust/variants/jsc/contracts/app/', import.meta.url));
  const app = join(root, 'contracts/app');
  mkdirSync(app, { recursive: true });
  const src = readFileSync(join(template, 'Counter.jsc'), 'utf8');
  const contract = (condition) => writeFileSync(join(app, 'Counter.jsc'),
    src.replace('init() {', `verify invariant nonNegative = state.count ${condition}\n  init() {`));
  contract('>= 0');
  const out = join(root, 'build/joust/verification');
  const blocked = cli('verify');
  assert.equal(blocked.status, 1, blocked.stderr);
  assert.match(blocked.stderr, /JSC0003/);
  assert.ok(!existsSync(out));
  copyFileSync(join(template, 'Counter.abi.json'), join(app, 'Counter.abi.json'));
  const artifacts = () => ['Counter.json', 'Counter.plutus'].map((name) => readFileSync(join(root, 'build/joust', name), 'utf8'));
  writeFileSync(join(app, 'Counter.jsc'), src);
  const plain = cli('build');
  assert.equal(plain.status, 0, plain.stderr);
  const original = artifacts();
  contract('>= 0');
  const checked = cli('verify');
  assert.equal(checked.status, 0, checked.stderr + checked.stdout);
  assert.deepEqual(artifacts(), original, 'proof-only edits must preserve the description and script');
  const [dir] = readdirSync(out);
  const report = JSON.parse(readFileSync(join(out, dir, 'report.json'), 'utf8'));
  assert.equal(report.passed, true);
  assert.match(checked.stdout, /source\/preservation/);
  assert.match(checked.stdout, /Source-model preview/);
  assert.match(checked.stdout, /Excluded: .*DESTROY close/);
  assert.match(checked.stdout, /3\/3 direct routes modeled/);
  assert.equal(report.selection, 'declared');
  assert.deepEqual(Object.keys(report.sources).sort(), ['app/Counter.abi.json', 'app/Counter.jsc']);
  assert.deepEqual(report.results.map((r) => r.route).sort(), ['increment', 'init', 'reset']);
  assert.ok(report.results.every((r) => r.status === 'MODEL-VALID'));
  const lock = JSON.parse(readFileSync(join(root, 'build/joust/joust.lock.json'), 'utf8'));
  assert.equal(report.candidates['app.Counter'].scriptHash, lock.contracts['app.Counter'].scriptHash);
  const high = cli('verify', '--assurance', 'high');
  assert.equal(high.status, 1, high.stderr);
  assert.match(high.stdout, /artifact\/creation/);
  const highDir = readdirSync(out).find((name) => name !== dir);
  const exact = JSON.parse(readFileSync(join(out, highDir, 'report.json'), 'utf8'));
  assert.equal(exact.passed, false);
  const checks = exact.results.filter((r) => r.subject === 'artifact');
  assert.deepEqual(checks.map((r) => r.purpose).sort(), ['mint', 'spend', 'spend']);
  assert.ok(checks.every((r) => r.status === 'UNSUPPORTED' && r.dispatch));
  contract('> 0');
  const failed = cli('build', '--verify', '--property', 'app.Counter/invariant/nonNegative');
  assert.equal(failed.status, 1, failed.stderr);
  assert.match(failed.stdout, /partial selection/);
  assert.match(failed.stdout, /REFUTED app.Counter\/invariant\/nonNegative/);
  const second = readdirSync(out).find((name) => name !== dir && name !== highDir);
  const negative = JSON.parse(readFileSync(join(out, second, 'report.json'), 'utf8'));
  assert.equal(negative.passed, false);
  const witnesses = negative.results.filter((r) => r.status === 'REFUTED');
  assert.deepEqual(witnesses.map((r) => r.route).sort(), ['init', 'reset']);
  assert.ok(witnesses.every((r) => r.replay.javascript === 'matched'));

  // The same properties have the same source queries under ADR-0026, with distinct build evidence.
  assert.equal(report.candidates['app.Counter'].backend, 'julc');
  contract('>= 0');
  symlinkSync(fileURLToPath(new URL('../../joust-aiken/', import.meta.url)),
    join(root, 'node_modules/@julclang/joust-aiken'), 'junction');
  writeFileSync(join(root, 'joust.config.json'), JSON.stringify({ onchain: 'aiken' }));
  function aiken(...args) {
    const before = new Set(readdirSync(out));
    const result = cli('verify', ...args);
    assert.equal(result.status, args.length ? 1 : 0, result.stderr + result.stdout);
    const [run] = readdirSync(out).filter((name) => !before.has(name));
    return JSON.parse(readFileSync(join(out, run, 'report.json'), 'utf8'));
  }
  const checkedAiken = aiken();
  const candidate = checkedAiken.candidates['app.Counter'];
  assert.equal(candidate.backend, 'aiken');
  assert.match(candidate.compiler, /1\.1\.23/);
  assert.notEqual(candidate.scriptHash, report.candidates['app.Counter'].scriptHash);
  assert.deepEqual(checkedAiken.results.map(r => r.querySha256), report.results.map(r => r.querySha256));
  const artifact = aiken('--assurance', 'high').results.filter(r => r.subject === 'artifact');
  assert.equal(artifact.length, 3);
  assert.ok(artifact.every(r => r.backend === 'aiken' && r.status === 'UNSUPPORTED' && r.dispatch));
});

test('Java Counter uses the same JVM proof runner and the Wasm build preserves its script', { timeout: 900_000 }, (t) => {
  const { root, cli } = project(t);
  const pkg = 'org/julclang/state/examples/counter';
  const src = readFileSync(new URL(`../../../examples/counter/src/main/java/${pkg}/Counter.java`, import.meta.url), 'utf8');
  const dir = join(root, 'contracts', pkg);
  mkdirSync(dir, { recursive: true });
  const file = join(dir, 'Counter.java');
  const marker = src.indexOf('    @ProofInvariant');
  assert.ok(marker > 0, 'the example must contain proof declarations');
  writeFileSync(file, src.slice(0, marker) + '}\n');
  const plain = cli('build');
  assert.equal(plain.status, 0, plain.stderr);
  const script = () => readFileSync(join(root, 'build/joust/Counter.plutus'), 'utf8');
  const original = script();
  writeFileSync(file, src);
  const checked = cli('verify');
  assert.equal(checked.status, 0, checked.stderr + checked.stdout);
  assert.equal(script(), original, 'proof methods changed the validator');
  const out = join(root, 'build/joust/verification');
  const [run] = readdirSync(out);
  const report = JSON.parse(readFileSync(join(out, run, 'report.json'), 'utf8'));
  assert.equal(report.passed, true);
  assert.equal(report.results.length, 6);
  assert.ok(report.results.every((row) => row.frontend === 'javac' && row.status === 'MODEL-VALID'));
  writeFileSync(file, src.replace('compareTo(BigInteger.ZERO) > 0', 'compareTo(BigInteger.ZERO) >= 0'));
  const mutation = cli('verify', '--property', 'org.julclang.state.examples.counter.Counter/action/increment/grows');
  assert.equal(mutation.status, 1, mutation.stderr);
  assert.match(mutation.stdout, /REFUTED .*Counter\/action\/increment\/grows/);

  // A same-named class can compile in place of the API. Its body supplies no precondition.
  writeFileSync(file, src);
  const api = join(root, 'contracts/org/julclang/state/api');
  mkdirSync(api, { recursive: true });
  writeFileSync(join(api, 'Require.java'), `package org.julclang.state.api;
public class Require { public static void that(boolean ok, String message) {} }
`);
  const shadowed = cli('verify', '--property', 'org.julclang.state.examples.counter.Counter/action/increment/grows');
  assert.equal(shadowed.status, 1, shadowed.stderr);
  assert.match(shadowed.stderr, /cannot redefine the Joust API/);
  assert.doesNotMatch(shadowed.stdout, /MODEL-VALID/);
});

test('verify a typed oracle snapshot on a contract with owned objects', { timeout: 480_000 }, (t) => {
  const { root, cli } = project(t);
  const pkg = 'org/julclang/state/examples/dsl';
  const examples = new URL(`../../../examples/dsl/src/main/jsc/${pkg}/`, import.meta.url);
  const dir = join(root, 'contracts', pkg);
  mkdirSync(dir, { recursive: true });
  for (const name of ['Oracle.jsc', 'Oracle.abi.json', 'Desk.abi.json']) {
    copyFileSync(new URL(name, examples), join(dir, name));
  }
  const desk = readFileSync(new URL('Desk.jsc', examples), 'utf8');
  writeFileSync(join(dir, 'Desk.jsc'), desk.slice(0, desk.lastIndexOf('}')) +
    '  verify action quote { ensures copied = next.price == reads.feed.price }\n}\n');
  const result = cli('verify');
  assert.equal(result.status, 0, result.stderr + result.stdout);
  const out = join(root, 'build/joust/verification');
  const [run] = readdirSync(out);
  const report = JSON.parse(readFileSync(join(out, run, 'report.json'), 'utf8'));
  assert.equal(report.results.length, 1);
  const coverage = report.routeCoverage['org.julclang.state.examples.dsl.Desk'];
  assert.equal(coverage.quote, 'modeled');
  for (const route of ['credit', 'shelve']) assert.match(coverage[route], /^unsupported: /);
  assert.match(result.stdout, /credit unsupported/);
  assert.match(result.stdout, /shelve unsupported/);
  const [row] = report.results;
  assert.equal(row.status, 'MODEL-VALID');
  assert.equal(row.successReplay.javascript, 'matched');
  assert.equal(row.successReplay.vector.tx.reads.feed.rec, 'Oracle.State');
});
