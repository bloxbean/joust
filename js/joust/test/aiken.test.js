// ADR-0026 D11 (r24) and Q5: the npm build's Aiken set-up and step (src/aiken.js), the playground's refusal, and the
// base engine's refusal. The end-to-end build of an "onchain": "aiken" project with the Node-only engine is
// aiken-build.test.js (it needs @julclang/joust-aiken's engine and the pinned compiler).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { AIKEN_NPM, AIKEN_VERSION, AikenError, ENGINE_PACKAGE, clean, compileProject, locateAiken, locateEngine, readProject } from '../src/aiken.js';
import { onchainOf, playgroundRefusal } from '../src/config.js';

const VERSION = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8')).version;
const tmp = (t) => {
  const d = realpathSync(mkdtempSync(join(tmpdir(), 'joust-aiken-')));
  t.after(() => rmSync(d, { recursive: true, force: true }));
  return d;
};
const project = (t) => {
  const root = tmp(t);
  writeFileSync(join(root, 'package.json'), '{"name":"p","private":true}');
  return root;
};
const pkg = (root, name, version, files = {}) => {
  const dir = join(root, 'node_modules', ...name.split('/'));
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, 'package.json'), JSON.stringify({ name, version }));
  for (const [f, text] of Object.entries(files)) {
    mkdirSync(join(dir, f, '..'), { recursive: true });
    writeFileSync(join(dir, f), text);
  }
  return dir;
};
const binary = (file, text = '\x7fELF fake') => {
  mkdirSync(join(file, '..'), { recursive: true });
  writeFileSync(file, text);
  chmodSync(file, 0o755);
  return file;
};
const refused = (fn, re, code = 'JSC1401') => assert.throws(fn, (e) => e instanceof AikenError && e.code === code && re.test(e.message));

test('the compiler: the project\'s @aiken-lang/aiken real binary at the pinned version, never its launcher', (t) => {
  const root = project(t);
  const noPath = { env: { PATH: '' } };
  // Not installed, nothing on PATH: the install hint names both packages.
  refused(() => locateAiken(root, noPath), /no Aiken compiler: .*@aiken-lang\/aiken@1\.1\.23 .*@julclang\/joust-aiken/);
  // Another version of the package: refused, whatever is on PATH.
  const dir = pkg(root, AIKEN_NPM, '1.1.24', { 'run-aiken.js': '#!/usr/bin/env node\n' });
  const elsewhere = binary(join(tmp(t), 'bin', 'aiken'));
  refused(() => locateAiken(root, { env: { PATH: join(elsewhere, '..') } }), /is 1\.1\.24, but JOUST runs only Aiken v1\.1\.23/);
  // The pinned version without its binary (installed with --ignore-scripts): refused, the launcher never run.
  writeFileSync(join(dir, 'package.json'), JSON.stringify({ name: AIKEN_NPM, version: AIKEN_VERSION }));
  refused(() => locateAiken(root, noPath), /has no compiler binary at .*\.bin_real.*npm rebuild @aiken-lang\/aiken/);
  // A script where the binary should be: refused.
  binary(join(dir, 'node_modules', '.bin_real', 'aiken'), '#!/bin/sh\necho aiken v1.1.23\n');
  refused(() => locateAiken(root, noPath), /has no compiler binary/);
  // The real binary.
  const real = binary(join(dir, 'node_modules', '.bin_real', 'aiken'));
  assert.deepEqual(locateAiken(root, noPath), { binary: real, from: `${AIKEN_NPM}@${AIKEN_VERSION}` });
});

test('the compiler on PATH: a binary, not an npm launcher script', (t) => {
  const root = project(t);
  const bin = join(tmp(t), 'bin');
  binary(join(bin, 'aiken'), '#!/usr/bin/env node\nrequire("./binary").run("aiken")\n');
  refused(() => locateAiken(root, { env: { PATH: bin } }), /is a script .*not the compiler/);
  const real = binary(join(bin, 'aiken'));
  assert.deepEqual(locateAiken(root, { env: { PATH: `/nonexistent:${bin}` } }), { binary: real, from: 'PATH' });
});

test('the Aiken engine: the project\'s @julclang/joust-aiken at this joust\'s version', (t) => {
  const root = project(t);
  refused(() => locateEngine(root, VERSION), /needs @julclang\/joust-aiken, the Aiken engine, which the project does not have/);
  const dir = pkg(root, ENGINE_PACKAGE, '0.0.1');
  refused(() => locateEngine(root, VERSION), new RegExp(`is 0\\.0\\.1, but this joust is ${VERSION.replace(/\./g, '\\.')}`));
  writeFileSync(join(dir, 'package.json'), JSON.stringify({ name: ENGINE_PACKAGE, version: VERSION }));
  refused(() => locateEngine(root, VERSION), /has no joust-toolchain-aiken\.js/);
  for (const f of ['joust-toolchain-aiken.js', 'joust-toolchain-aiken.js.wasm']) {
    mkdirSync(join(dir, 'engine'), { recursive: true });
    writeFileSync(join(dir, 'engine', f), '');
  }
  assert.deepEqual(locateEngine(root, VERSION), { dir: join(dir, 'engine'), version: VERSION });
});

test('joust build with "onchain": "aiken" refuses, before anything runs, a project without the engine or the compiler', async (t) => {
  const { build } = await import('../src/build.js');
  const root = project(t);
  mkdirSync(join(root, 'contracts', 'app'), { recursive: true });
  writeFileSync(join(root, 'contracts', 'app', 'Counter.jsc'),
    readFileSync(new URL('../../create-joust/variants/jsc/contracts/app/Counter.jsc', import.meta.url), 'utf8'));
  writeFileSync(join(root, 'joust.config.json'), JSON.stringify({ onchain: 'aiken' }));
  const errors = [];
  t.mock.method(console, 'error', (m) => errors.push(m));
  const r = await build({ root, log: () => {} });
  assert.equal(r.ok, false);
  assert.equal(r.diagnostics[0].code, 'JSC1401');
  assert.match(errors.join('\n'), /error\[JSC1401\]: .*@julclang\/joust-aiken/);
  assert.ok(!existsSync(join(root, 'build')), 'nothing written');
  // An unknown backend: refused, never read as the default.
  writeFileSync(join(root, 'joust.config.json'), JSON.stringify({ onchain: 'plutarch' }));
  const other = await build({ root, log: () => {} });
  assert.equal(other.ok, false);
  assert.match(other.diagnostics[0].message, /"onchain" is "plutarch"/);
});

test('onchainOf: julc by default, aiken, nothing else', () => {
  assert.equal(onchainOf({}), 'julc');
  assert.equal(onchainOf({ onchain: 'julc' }), 'julc');
  assert.equal(onchainOf({ onchain: 'aiken' }), 'aiken');
  for (const bad of ['Aiken', '', 1, null]) {
    if (bad === null) continue;
    assert.throws(() => onchainOf({ onchain: bad }), /the on-chain backends are "julc" \(the default\) and "aiken"/, String(bad));
  }
});

// Q5: no Aiken build in the playground, a page or a worker; joust dev mounts no playground for such a project.
test('the playground refuses an "onchain": "aiken" project, before anything is attached or built', async () => {
  assert.equal(playgroundRefusal({}), null);
  assert.equal(playgroundRefusal({ onchain: 'julc' }), null);
  assert.match(playgroundRefusal({ onchain: 'aiken' }), /ADR-0026 Q5/);
  const { playground } = await import('../src/playground/index.js');
  // devkit mode would attach to a chain first: the refusal comes before it (no network needed here).
  for (const mode of ['offline', 'devkit']) {
    await assert.rejects(playground({ config: { onchain: 'aiken', out: 'build/joust', networks: {} }, root: tmpdir(), mode, open: false,
      log: () => {} }), /joust playground: this project builds its validators with Aiken .*ADR-0026 Q5/);
  }
});

test('readProject reads what the engine checks and refuses a symbolic link', async (t) => {
  const { symlinkSync } = await import('node:fs');
  const dir = tmp(t);
  const put = (p, text) => {
    mkdirSync(join(dir, p, '..'), { recursive: true });
    writeFileSync(join(dir, p), text);
  };
  put('aiken.toml', 't');
  put('lib/joust/x.ak', 'x');
  put('validators/v.ak', 'v');
  put('build/packages/aiken-lang-stdlib/lib/s.ak', 's');
  put('build/packages/packages.toml', 'p');
  put('plutus.json', '{}');
  assert.deepEqual(Object.keys(readProject(dir)).sort(),
    ['aiken.toml', 'build/packages/aiken-lang-stdlib/lib/s.ak', 'lib/joust/x.ak', 'validators/v.ak']);
  symlinkSync(join(dir, 'aiken.toml'), join(dir, 'lib', 'link.ak'));
  refused(() => readProject(dir), /a symbolic link in the Aiken project/, 'JSC1404');
});

const rejected = (p, re, code = 'JSC1401') => assert.rejects(p, (e) => e instanceof AikenError && e.code === code && re.test(e.message));

test('compileProject refuses a path outside the project, and a failed compile keeps the project and says so', async (t) => {
  const parent = tmp(t);
  const fake = binary(join(tmp(t), 'aiken'), '#!/bin/sh\nif [ "$1" = "--version" ]; then echo "aiken v1.1.23"; exit 0; fi\n'
    + 'echo "$HTTPS_PROXY $NO_COLOR" >&2; exit 3\n');
  await rejected(compileProject({ projectFiles: { '../escape.ak': Buffer.from('x') }, binary: fake, traceLevel: 'compact', parent }),
    /outside the project/, 'JSC1404');
  await rejected(compileProject({ projectFiles: { 'aiken.toml': Buffer.from('x') }, binary: fake, traceLevel: 'loud', parent }),
    /no trace level loud/, 'JSC1404');
  let error;
  try {
    await compileProject({ projectFiles: { 'aiken.toml': Buffer.from('x'), 'lib/a/b.ak': Buffer.from('y') }, binary: fake, traceLevel: 'compact', parent });
  } catch (e) {
    error = e;
  }
  assert.ok(error instanceof AikenError && error.code === 'JSC1404', String(error));
  assert.match(error.message, /`aiken build -D -t compact` failed \(exit 3\) in .*project-.*is kept/);
  // Offline: every proxy at a closed port, no colours (the fake prints what it was given).
  assert.match(error.message, /http:\/\/127\.0\.0\.1:9 1/);
  const kept = error.message.match(/in (\S+project-\S+)\./)[1];
  assert.equal(readFileSync(join(kept, 'lib/a/b.ak'), 'utf8'), 'y', 'the project is kept, writable again');
  writeFileSync(join(kept, 'lib/a/b.ak'), 'z');
});

test('#254 C142: a compiler that is not the pin is refused (JSC1401) before it is given the project', async (t) => {
  const parent = join(tmp(t), 'projects');
  const files = { 'aiken.toml': Buffer.from('x'), 'lib/a/b.ak': Buffer.from('y') };
  // Its build would fail (JSC1404): the version decides first.
  const other = binary(join(tmp(t), 'aiken'), '#!/bin/sh\nif [ "$1" = "--version" ]; then echo "aiken v1.1.24"; exit 0; fi\nexit 3\n');
  await rejected(compileProject({ projectFiles: files, binary: other, traceLevel: 'compact', parent }), /reports "aiken v1\.1\.24", but JOUST runs only Aiken v1\.1\.23/);
  const failing = binary(join(tmp(t), 'aiken'), '#!/bin/sh\nif [ "$1" = "--version" ]; then echo "broken"; exit 2; fi\nexit 3\n');
  await rejected(compileProject({ projectFiles: files, binary: failing, traceLevel: 'compact', parent }), /--version exited with 2/);
  const pre = binary(join(tmp(t), 'aiken'), '#!/bin/sh\nif [ "$1" = "--version" ]; then echo "aiken v1.1.23-alpha"; exit 0; fi\nexit 3\n');
  await rejected(compileProject({ projectFiles: files, binary: pre, traceLevel: 'compact', parent }), /but JOUST runs only Aiken/);
  assert.equal(existsSync(parent), false, 'no project was written');
});

test('#254 C143: the compiler on a relative PATH entry is named absolutely, and compileProject runs only an absolute path', async (t) => {
  const root = project(t);
  const cwd = process.cwd();
  const base = tmp(t);
  const real = binary(join(base, 'tools', 'aiken'));
  process.chdir(base);
  try {
    assert.deepEqual(locateAiken(root, { env: { PATH: './tools' } }), { binary: real, from: 'PATH' });
    assert.deepEqual(locateAiken(root, { env: { PATH: 'tools' } }), { binary: real, from: 'PATH' });
  } finally {
    process.chdir(cwd);
  }
  await rejected(compileProject({ projectFiles: {}, binary: 'tools/aiken', traceLevel: 'compact', parent: tmp(t) }), /not an absolute path/);
});

test('#254 C151: the blueprint is the one this run writes: none in the input, and a run that writes none is refused', async (t) => {
  const parent = tmp(t);
  const quiet = binary(join(tmp(t), 'aiken'), '#!/bin/sh\nif [ "$1" = "--version" ]; then echo "aiken v1.1.23"; fi\nexit 0\n');
  await rejected(compileProject({ projectFiles: { 'aiken.toml': Buffer.from('x'), 'plutus.json': Buffer.from('{}') }, binary: quiet,
    traceLevel: 'compact', parent }), /a plutus\.json: only the compiler writes one/, 'JSC1404');
  await rejected(compileProject({ projectFiles: { 'aiken.toml': Buffer.from('x'), './plutus.json': Buffer.from('{}') }, binary: quiet,
    traceLevel: 'compact', parent }), /only the compiler writes one/, 'JSC1404');
  await rejected(compileProject({ projectFiles: { 'aiken.toml': Buffer.from('x') }, binary: quiet, traceLevel: 'compact', parent }),
    /succeeded in .* but wrote no plutus\.json/, 'JSC1404');
});

test('#254 C155: a failed build runs the compiler once, in this process group, and prints what it printed, plainly',
  { skip: process.platform === 'win32' ? 'POSIX process groups' : false }, async (t) => {
    const parent = tmp(t);
    const log = join(tmp(t), 'runs.log');
    // Each run records its argv and whether it leads a process group of its own (ps: pgid == pid).
    const fake = binary(join(tmp(t), 'aiken'), `#!/bin/sh\nif [ "$1" = "--version" ]; then echo "aiken v1.1.23"; exit 0; fi\n`
      + `echo "$* $(ps -o pgid= -p $$ | tr -d ' ') $$" >> '${log}'\nprintf '\\033[31mError\\033[0m bad thing\\n' >&2\nexit 3\n`);
    const e = await compileProject({ projectFiles: { 'aiken.toml': Buffer.from('x') }, binary: fake, traceLevel: 'compact', parent })
      .then(() => null, (x) => x);
    assert.ok(e instanceof AikenError && e.code === 'JSC1404' && /failed \(exit 3\)/.test(e.message), String(e?.message));
    const runs = readFileSync(log, 'utf8').trim().split('\n');
    assert.equal(runs.length, 1, 'no second run (under a pseudo-terminal or otherwise)');
    const [, pgid, pid] = /^build -D -t compact (\d+) (\d+)$/.exec(runs[0]) ?? [];
    assert.ok(pid, runs[0]);
    assert.notEqual(pgid, pid, 'the compiler leads no process group of its own');
    assert.equal(Number(pgid), Number(execFileSync('ps', ['-o', 'pgid=', '-p', String(process.pid)], { encoding: 'utf8' }).trim()),
      'it is in this process\'s group');
    assert.match(e.message, /\nError bad thing\n/, 'what it printed, without colour escapes');
    assert.match(e.message, /full diagnostics only to a terminal: run `cd /);
  });

test('#254 V707: "onchain": null is refused, not read as julc; OSC 8 links are stripped from the compiler\'s diagnostics', () => {
  assert.equal(onchainOf({}), 'julc');
  assert.equal(onchainOf(undefined), 'julc');
  assert.throws(() => onchainOf({ onchain: null }), /"onchain" is null/);
  const link = '\u001B]8;;https://aiken-lang.org/language-tour\u001B\\docs\u001B]8;;\u001B\\ and \u001B]8;;https://x\u0007x\u001B]8;;\u0007';
  assert.equal(clean(`help: see ${link}\u001B[31m!\u001B[0m`), 'help: see docs and x!');
});
