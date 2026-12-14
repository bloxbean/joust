import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

function project(t) {
  const dir = mkdtempSync(join(tmpdir(), 'joust-test-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const pkg = fileURLToPath(new URL('..', import.meta.url));
  mkdirSync(join(dir, 'node_modules/@julclang'), { recursive: true });
  for (const name of ['joust', 'state-client', 'joust-runtime']) symlinkSync(join(pkg, '..', name), join(dir, 'node_modules/@julclang', name));
  const template = join(pkg, '../create-joust/template');
  cpSync(join(template, 'contracts'), join(dir, 'contracts'), { recursive: true });
  writeFileSync(join(dir, 'joust.config.json'), '{}');
  writeFileSync(join(dir, 'package.json'), '{"type":"module"}');
  mkdirSync(join(dir, 'test'));
  const source = readFileSync(join(template, 'test/counter.test.js'), 'utf8');
  writeFileSync(join(dir, 'test/a.test.js'), source);
  const run = (...args) => spawnSync(process.execPath, [join(pkg, 'bin/joust.js'), 'test', ...args], { cwd: dir, encoding: 'utf8', env: { ...process.env, NODE_TEST_CONTEXT: undefined } });
  return { run, dir, source };
}

test('joust test aggregates isolated files and starts each invocation clean', t => {
  const { dir, run, source } = project(t);
  writeFileSync(join(dir, 'test/b.test.js'), source);
  const r = run('--coverage');
  assert.equal(r.status, 0, r.stdout + r.stderr);
  assert.match(r.stdout, /app.Counter · 3\/4 \(75%\)/);
  assert.match(r.stdout, /action:increment  4 confirmed, 2 rejected/);
  assert.match(r.stdout, /missing  action:reset/);
  const report = join(dir, 'build/joust/joust.coverage.json');
  const result = JSON.parse(readFileSync(report, 'utf8'));
  assert.equal(result.covered, 3);
  assert.equal(result.total, 4);
  assert.doesNotMatch(JSON.stringify(result), /wallet|args|mnemonic|txHash|Alice/i);
  const page = readFileSync(join(dir, 'build/joust/joust.coverage.html'), 'utf8');
  assert.match(page, /Transition coverage · 3\/4/);
  assert.match(page, /4 confirmed · 2 rejected/);
  const merged = run('--merge-coverage', report, '--', '--test-name-pattern=unmatched');
  assert.equal(merged.status, 0, merged.stderr);
  assert.deepEqual(JSON.parse(readFileSync(report, 'utf8')), result);
  const empty = run('--coverage', '--', '--test-name-pattern=unmatched');
  assert.equal(empty.status, 0, empty.stderr);
  assert.match(empty.stdout, /Transition coverage · 0\/4/);
});
