// npm dispatch, snapshot and version checks without a Wasm engine, JDK, or solver.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { verify, runtimeDigest } from '../src/verify.js';

const config = { contracts: 'my contracts', out: 'my build' };
function temp(t) {
  const dir = mkdtempSync(join(tmpdir(), 'joust verify '));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function runtime(t) {
  const proof = temp(t);
  mkdirSync(join(proof, 'lib'));
  for (const name of ['proof', 'dsl', 'api']) writeFileSync(join(proof, 'lib', `julc-state-${name}-1.2.3.jar`), '');
  const snapshot = { engine: '1.2.3', files: { 'app/Test.jsc': 'source', 'app/Other.java': 'other' },
    artifacts: new Map([['generated/app/Test.java', 'generated'], ['Test.plutus', 'script'], ['Test.json', '{}']]) };
  return { proof, snapshot, probe: () => ({ status: 0, stderr: 'openjdk version "25.0.1"' }), compile: () => ({ ok: true, snapshot }) };
}

test('both verification commands require a checked build, and help does not load a project', (t) => {
  const root = temp(t);
  const bin = fileURLToPath(new URL('../bin/joust.js', import.meta.url));
  const cli = (...args) => spawnSync(process.execPath, [bin, ...args], { cwd: root, encoding: 'utf8' });
  assert.match(cli('verify', '--help').stdout, /^joust verify .*--property/);
  writeFileSync(join(root, 'joust.config.json'), '{}');
  mkdirSync(join(root, 'node_modules/@julclang'), { recursive: true });
  symlinkSync(fileURLToPath(new URL('..', import.meta.url)), join(root, 'node_modules/@julclang/joust'), 'junction');
  for (const args of [['verify'], ['build', '--verify']]) {
    const r = cli(...args);
    assert.equal(r.status, 1, r.stderr);
    assert.match(r.stderr, /no .java or .jsc contracts/);
    assert.match(cli(...args, '--accept-abi').stderr, /unsupported option/);
  }
  assert.match(cli('build', '--verify=false').stderr, /unsupported option/);
});

test('a legacy npm delegate that ignores unknown build options cannot report verification success', t => {
  const root = temp(t);
  const dir = join(root, 'node_modules/@julclang/joust');
  mkdirSync(join(dir, 'bin'), { recursive: true });
  writeFileSync(join(root, 'joust.config.json'), '{}');
  writeFileSync(join(dir, 'package.json'), JSON.stringify({ name: '@julclang/joust', version: '0.1.0', bin: { joust: 'bin/joust.js' } }));
  writeFileSync(join(dir, 'bin/joust.js'), 'console.log(process.argv.slice(2).join(" ")); process.exit(process.argv[2] === "build" ? 0 : 2);');
  const cli = (...args) => spawnSync(process.execPath, [fileURLToPath(new URL('../bin/joust.js', import.meta.url)), ...args],
    { cwd: root, encoding: 'utf8' });
  assert.equal(cli('build').status, 0);
  const result = cli('build', '--verify', '--assurance', 'high', '--expected', 'reviewed.json');
  assert.equal(result.status, 2, result.stderr);
  assert.equal(result.stdout.trim(), 'verify --assurance high --expected reviewed.json');
  for (const option of ['--assurance', '--expected', '--backend=z3', '--property']) {
    const r = cli('build', option, 'high');
    assert.equal(r.status, 2);
    assert.equal(r.stdout, '');
  }
});

test('invalid options cannot bypass the ABI or lock gate, override the artifact path, or silently narrow a proof', async () => {
  for (const args of [['--accept-abi=foo'], ['--accept-lock'], ['--artifacts', 'old'], ['--backend', 'bogus'],
    ['--assurance', 'low'], ['--property'], ['--property', '--traces'], ['--prop', 'id'], ['--out', 'a', '--out', 'b']]) {
    await assert.rejects(verify(config, ['verify', ...args], { compile: assert.fail }), /unsupported|expected|missing|duplicate/);
  }
  const result = await verify(config, ['build', '--verify', '--traces', '--src', 'src', '--out', 'out'], {
    compile: (options) => {
      assert.deepEqual(options, { src: 'src', out: 'out', traces: true, forVerification: true });
      return { ok: false };
    },
    spawn: assert.fail,
  });
  assert.equal(result, 1);
});

test('the matching JVM runner gets the checked build, exact selection and isolated files, even on failure', async (t) => {
  const tools = runtime(t);
  let staged;
  const flags = ['--property', 'app.Test/invariant/x', '--property', 'app.Test/action/foo/y', '--backend', 'z3'];
  const status = await verify(config, ['verify', ...flags, '--expected', 'required.json'], {
    ...tools,
    spawn: (cmd, argv, { env }) => {
      assert.equal(cmd, 'java');
      assert.equal(env.JOUST_JSC_RUN_VECTORS, join(tools.proof, 'jsc-interpreter/bin/run-vectors.js'));
      staged = argv[4];
      const outputs = argv[6];
      assert.deepEqual(argv, ['-cp', join(tools.proof, 'lib/*'), 'org.julclang.state.dsl.v2.ProofMain',
        '--src', staged, '--artifacts', outputs, '--out', resolve(config.out, 'verification'),
        ...flags, '--expected', resolve('required.json')]);
      assert.equal(readFileSync(join(staged, 'app/Test.jsc'), 'utf8'), 'source');
      assert.equal(readFileSync(join(staged, 'app/Other.java'), 'utf8'), 'other');
      for (const [key, text] of tools.snapshot.artifacts) assert.equal(readFileSync(join(outputs, key), 'utf8'), text);
      return { status: 7 };
    },
  });
  assert.equal(status, 7);
  assert.ok(!existsSync(staged));
});

test('old or missing Java is diagnosed before the JVM worker starts', async t => {
  for (const reply of [{ status: 0, stderr: 'java version "15.0.1"' }, { status: null }]) {
    await assert.rejects(verify(config, ['verify'], { ...runtime(t), probe: () => reply, spawn: assert.fail }), /JDK 25/);
  }
});

test('same-version runner edits change the pairing digest', t => {
  const { proof } = runtime(t);
  const before = runtimeDigest(proof);
  writeFileSync(join(proof, 'lib/julc-state-proof-1.2.3.jar'), 'different commit');
  assert.notEqual(runtimeDigest(proof), before);
});

test('high assurance is forwarded and a missing JVM fails closed', async (t) => {
  await assert.rejects(verify(config, ['build', '--verify', '--assurance', 'high'], {
    ...runtime(t),
    spawn: (_, argv) => {
      assert.deepEqual(argv.slice(-2), ['--assurance', 'high']);
      return { error: new Error('ENOENT') };
    },
  }), /JDK 25/);
});

test('rejects paths outside the snapshot and stale or ambiguous runner versions', async (t) => {
  const tools = { ...runtime(t), spawn: assert.fail };
  tools.snapshot.files['../unrelated.jsc'] = '';
  await assert.rejects(verify(config, ['verify'], tools), /invalid build path/);
  tools.snapshot.engine = '0.0.1';
  await assert.rejects(verify(config, ['verify'], tools), /mismatched/);
  tools.snapshot.engine = '1.2.3';
  writeFileSync(join(tools.proof, 'lib/julc-state-proof-1.2.2.jar'), '');
  await assert.rejects(verify(config, ['verify'], tools), /mismatched/);
});
