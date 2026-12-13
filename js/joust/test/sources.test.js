// Issue #92 (S12, security review of #82): joust build's source walk. A package installed under the source directory
// (contracts/node_modules/…), or the project's own node_modules when the sources are the project root (contracts: "."),
// is never project code: its files would skip the split-package rule and joust.lock, and a joust-lib/app/Require.java
// there could replace the project's Require and remove every require from a script. Dot-directories are skipped too,
// and no link is followed. Needs no engine.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { sources } from '../src/build.js';

const put = (root, rel, text) => {
  mkdirSync(join(root, rel, '..'), { recursive: true });
  writeFileSync(join(root, rel), text);
};

test('sources: node_modules, dot-directories and links under the source directory are never project code (#92 S12)', () => {
  const dir = mkdtempSync(join(tmpdir(), 'joust-sources-'));
  const contracts = join(dir, 'contracts');
  put(contracts, 'app/Counter.jsc', 'jsc 1\npackage app\n');
  put(contracts, 'app/Require.java', 'package app; public final class Require {}');
  // The issue's case: a package installed under contracts/ ships a Require of the project's package.
  put(contracts, 'node_modules/evil/joust-lib/app/Require.java', 'package app; public final class Require { /* evil */ }');
  put(contracts, 'node_modules/@scope/pkg/joust-lib/app/Other.jsc', 'jsc 1\nlibrary app\n');
  put(contracts, 'app/node_modules/deep/X.jsc', 'jsc 1\npackage app\n');
  put(contracts, '.cache/app/Hidden.jsc', 'jsc 1\npackage app\n');
  put(contracts, 'app/.idea/Y.java', 'package app; class Y {}');
  // Links: to a file outside, and to a directory outside, are not followed.
  put(dir, 'outside/app/Linked.jsc', 'jsc 1\npackage app\n');
  symlinkSync(join(dir, 'outside/app/Linked.jsc'), join(contracts, 'app/Linked.jsc'));
  symlinkSync(join(dir, 'outside'), join(contracts, 'shared'));
  const files = sources(contracts);
  assert.deepEqual(Object.keys(files).sort(), ['app/Counter.jsc', 'app/Require.java']);
  assert.doesNotMatch(files['app/Require.java'], /evil/);
  // contracts: "." — the project root is the source directory: its node_modules is a package tree, not sources.
  put(dir, 'node_modules/evil/joust-lib/app/Require.java', 'package app; public final class Require { /* evil */ }');
  const root = sources(dir);
  assert.ok(!Object.keys(root).some((k) => k.includes('node_modules')), Object.keys(root).join(', '));
  assert.ok(!Object.keys(root).some((k) => k.startsWith('contracts/shared') || k === 'contracts/app/Linked.jsc'), Object.keys(root).join(', '));
  assert.deepEqual(Object.keys(root).filter((k) => k.endsWith('Require.java')), ['contracts/app/Require.java']);
});

test('output collisions include validators, case differences and reserved bundle names (#200)', async () => {
  const { outputCollision } = await import('../src/artifacts.js');
  const box = { packageName: 'alpha', name: 'Box' };
  const other = { packageName: 'beta', name: 'BOX' };
  assert.match(outputCollision([box], [other]), /alpha.Box.*beta.BOX.*BOX\.plutus/);
  assert.match(outputCollision([], [box, other]), /BOX\.plutus/);
  assert.match(outputCollision([{ ...box, name: 'Contracts' }]), /bundle.*Contracts\.json/);
  assert.match(outputCollision([{ ...box, name: 'Validators' }]), /validator list.*Validators\.json/);
  assert.equal(outputCollision([box], [{ ...other, name: 'Guard' }]), undefined);
});

test('artifact cleanup only removes unchanged flat outputs and handles case-only renames (#201)', async (t) => {
  const { artifactWriter } = await import('../src/artifacts.js');
  const { existsSync, rmSync, readFileSync } = await import('node:fs');
  const dir = mkdtempSync(join(tmpdir(), 'joust-outputs-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const first = artifactWriter(dir, assert.fail);
  first.write('Box.js', 'same contents');
  first.write('Old.js', 'same contents');
  const outputs = first.finish();
  put(dir, 'deployments.devkit.json', 'same contents');
  put(dir, 'joust.lock.json', JSON.stringify({ outputs: { ...outputs, 'deployments.devkit.json': outputs['Box.js'] } }));
  const next = artifactWriter(dir, assert.fail);
  next.write('BOX.js', 'same contents');
  next.finish();
  assert.equal(readFileSync(join(dir, 'BOX.js'), 'utf8'), 'same contents');
  assert.equal(existsSync(join(dir, 'Old.js')), false);
  assert.ok(existsSync(join(dir, 'deployments.devkit.json')));
});

test('generated directory exclusions are narrow and shared with editor builds (#202)', async (t) => {
  const { rmSync, realpathSync } = await import('node:fs');
  const { createReader } = await import('../src/lsp/inputs.js');
  const root = realpathSync(mkdtempSync(join(tmpdir(), 'joust-tree-')));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const generated = join(root, 'build/joust/generated');
  put(root, 'build/joust/generated/Old.java', 'old engine output');
  put(root, 'old/generated/.joust-generated', '');
  put(root, 'old/generated/Previous.java', 'earlier output');
  put(root, 'build/joust/generated-other/Keep.java', 'handwritten');
  put(root, 'src/generated/Keep.java', 'handwritten');
  const expected = ['build/joust/generated-other/Keep.java', 'src/generated/Keep.java'];
  const list = () => Object.keys(sources(root, undefined, generated)).map((p) => p.replaceAll('\\', '/')).sort();
  assert.deepEqual(list(), expected);
  put(root, 'build/joust/generated/.joust-generated', '');
  const reader = createReader();
  assert.deepEqual((await reader.list(root, '.', { max: 2 })).files.sort(), expected);
  assert.equal((await reader.list(root, '.', { kind: 'gradle' })).files.length, 4);
});
