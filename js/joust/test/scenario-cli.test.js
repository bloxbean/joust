import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { cpSync, mkdirSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { concrete, importScenario, stateMismatch } from '../playground/scenario.js';
import { install, repo } from './host/client.js';

test('optional state assertions can select nested fields and refer to fresh identities', () => {
  const expected = concrete({ owner: { $identity: 'Alice', as: 'keyHash' }, balances: [{ ada: '0' }] },
    [{ label: 'Alice', keyHash: 'alice' }], []);
  const state = { owner: 'alice', other: true, balances: [{ ada: '0', tokens: [] }] };
  assert.equal(stateMismatch(expected, state), null);
  assert.equal(stateMismatch(expected, { ...state, balances: [] }), 'state.balances');
  assert.equal(stateMismatch(expected, { ...state, balances: [{ ada: 0 }] }), 'state.balances.0.ada');
  assert.equal(stateMismatch(expected, { ...state, owner: null }), 'state.owner');
  assert.equal(stateMismatch({ closed: null }, state), 'state.closed');
  const fixture = { scenario: 1, identities: ['Alice'], steps: [{ advanceMs: 1 }] };
  assert.throws(() => importScenario(JSON.stringify({ ...fixture, steps: [{ advanceMs: 1, call: {}, expect: 'confirmed' }] })), /advance time/);
  assert.throws(() => importScenario(JSON.stringify({ ...fixture, identities: ['Alice', 'Alice'] })), /Duplicate/);
  assert.throws(() => importScenario(JSON.stringify({ ...fixture, steps: [{ advanceMs: 1, expectState: {} }] })), /expectState/);
});

function project(t, language) {
  const dir = install();
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const pkg = join(dir, 'node_modules/@julclang/joust');
  for (const part of ['src', 'playground', 'engine']) cpSync(join(repo, 'js/joust', part), join(pkg, part), { recursive: true });
  symlinkSync(join(repo, 'js/state-client'), join(dir, 'node_modules/@julclang/state-client'));
  for (const dep of ['@scure', '@aiken-lang', 'level']) {
    symlinkSync(join(repo, 'js/node_modules', dep), join(dir, 'node_modules', dep));
  }
  const template = join(repo, 'js/create-joust/template');
  cpSync(join(language === 'java' ? template : join(repo, 'js/create-joust/variants/jsc'), 'contracts'), join(dir, 'contracts'), { recursive: true });
  cpSync(join(template, 'scenarios'), join(dir, 'scenarios'), { recursive: true });
  writeFileSync(join(dir, 'joust.config.json'), '{}');
  const run = (...args) => spawnSync(process.execPath, [join(pkg, 'bin/joust.js'), 'scenario', ...args],
    { cwd: dir, encoding: 'utf8', timeout: 180_000 });
  return { dir, run, fixture: JSON.parse(readFileSync(join(dir, 'scenarios/counter.json'))) };
}

test('abi diff --upgrade compiles the candidate without publishing it', t => {
  const { dir } = project(t, 'jsc');
  mkdirSync(join(dir, 'build/joust'), { recursive: true });
  writeFileSync(join(dir, 'build/joust/deployments.preview.json'), JSON.stringify({
    superseded: [{ title: 'app.Counter', scriptDigest: 'sha256:' + '00'.repeat(32) }],
  }));
  const result = spawnSync(process.execPath, [join(dir, 'node_modules/@julclang/joust/bin/joust.js'),
    'abi', 'diff', 'Counter', '--upgrade', '--out', 'review.json'], { cwd: dir, encoding: 'utf8', timeout: 180_000 });
  assert.equal(result.status, 0, result.stdout + result.stderr);
  const { upgrade } = JSON.parse(readFileSync(join(dir, 'review.json')));
  assert.equal(upgrade.deployments[0].script, 'different');
  assert.equal(upgrade.manifest.status, 'unchanged');
  assert.match(upgrade.digest, /^sha256:[a-f0-9]{64}$/);
  assert.throws(() => readFileSync(join(dir, 'build/joust/contracts.json')), { code: 'ENOENT' });
});

test('replay a single Counter fixture with state assertions', t => {
  const { dir, run } = project(t, 'jsc');
  const result = run('replay', 'scenarios/counter.json', '--profile', '--min-coverage', '100');
  assert.equal(result.status, 0, result.stdout + result.stderr);
  assert.match(result.stdout, /PASS scenarios\/counter.json/);
  const report = JSON.parse(readFileSync(join(dir, 'build/joust/joust.coverage.json')));
  assert.equal(report.covered, 4);
  assert.equal(report.total, 4);
  const { rows } = JSON.parse(readFileSync(join(dir, 'build/joust/joust.costs.json')));
  assert.equal(rows.length, 4);
  for (const { cost } of rows) {
    assert.ok(cost.cpu > 0 && cost.cpu <= cost.budgetCpu);
    assert.ok(cost.memory > 0 && cost.memory <= cost.budgetMemory);
    assert.ok(cost.txBytes > 0 && cost.scriptBytes > 0 && cost.referenceBytes >= cost.scriptBytes);
    assert.ok(cost.referenceFee > 0 && cost.fee > cost.referenceFee);
  }
});

test('a suite uses independent ledgers, checks refusals and reports each mismatch', t => {
  const { dir, run, fixture } = project(t, 'java');
  const second = structuredClone(fixture);
  second.steps.splice(1, 0, { advanceMs: 3000 });
  second.steps[2].expectState.count = '6';
  second.steps[3].as = 'Bob';
  writeFileSync(join(dir, 'scenarios/broken.json'), JSON.stringify(second));
  writeFileSync(join(dir, 'scenarios/bad.json'), '{');
  writeFileSync(join(dir, 'scenarios/empty.json'), JSON.stringify({ scenario: 1, identities: [], steps: [] }));
  mkdirSync(join(dir, 'scenarios/z'));
  fixture.steps[1].expectState.count = '999';
  writeFileSync(join(dir, 'scenarios/z/counter.json'), JSON.stringify(fixture));
  const r = run('test', '--profile', '--coverage');
  assert.match(r.stderr, /Duplicate cost exercise/);
  assert.match(r.stderr, /z[\\/]counter.json.*step 2.*state.count/);
  assert.equal(r.status, 1, r.stdout + r.stderr);
  assert.match(r.stderr, /bad.json.*not JSON/);
  assert.match(r.stderr, /empty.json.*at least one call/);
  assert.match(r.stdout, /PASS scenarios\/counter.json/);
  assert.match(r.stderr, /broken.json.*step 3.*count/);
  assert.match(r.stderr, /broken.json.*step 4.*expected confirmed.*host/);
  assert.match(r.stdout, /action:reset  2 confirmed, 1 rejected/);
  mkdirSync(join(dir, 'empty'));
  assert.equal(run('test', 'empty').status, 1);
  assert.equal(run('replay').status, 2);
  assert.equal(run('test', '--min-coverage', '101').status, 2);
});
