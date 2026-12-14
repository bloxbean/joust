import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

for (const source of ['template', 'variants/jsc']) {
  test('visualize a fresh Counter without changing build outputs: ' + source, t => {
    const dir = mkdtempSync(join(tmpdir(), 'joust-visualize-'));
    t.after(() => rmSync(dir, { recursive: true, force: true }));
    const pkg = fileURLToPath(new URL('..', import.meta.url));
    mkdirSync(join(dir, 'node_modules/@julclang'), { recursive: true });
    symlinkSync(pkg, join(dir, 'node_modules/@julclang/joust'));
    cpSync(join(pkg, '../create-joust', source, 'contracts'), join(dir, 'contracts'), { recursive: true });
    writeFileSync(join(dir, 'joust.config.json'), '{}');
    const run = (...args) => spawnSync(process.execPath, [join(pkg, 'bin/joust.js'), 'visualize', ...args], { cwd: dir, encoding: 'utf8' });
    const r = run('Counter', '--output', 'map.html');
    assert.equal(r.status, 0, r.stderr);
    const html = readFileSync(join(dir, 'map.html'), 'utf8');
    assert.match(html, /app.Counter/);
    assert.match(html, /increment\(by/);
    assert.match(html, /Signed by owner/);
    assert.ok(!existsSync(join(dir, 'build')));
    assert.equal(run('Counter', '--output').status, 2);
    assert.equal(run('Counter', '--output', 'map.json').status, 2);
    assert.equal(run('Missing', '--output', 'map.html').status, 1);
    assert.equal(readFileSync(join(dir, 'map.html'), 'utf8'), html);
  });
}
