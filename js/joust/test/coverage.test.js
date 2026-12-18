import { test } from 'node:test';
import assert from 'node:assert/strict';
import { coverageHtml } from '../src/coverage-html.js';
import { format, readCoverage, contractCoverage, countEvent, summary, label } from '../src/coverage.js';
import { coverageOptions, meetsMinimum } from '../src/test/run-coverage.js';
import { lifecycle } from '../src/transitions.js';

function fixture(pkg) {
  return contractCoverage(lifecycle({ 'x-joust': { package: pkg, contract: 'Book',
    creations: [{ name: 'open', kind: 'init' }],
    actions: [{ name: 'sell', kind: 'action' }, { name: 'add', kind: 'keyedInit' },
      { name: 'unknown', kind: 'future' }],
    views: [{ name: 'read' }], purposes: [{ name: 'vote', purpose: 'vote' }] } }), 'abc');
}

test('count unique confirmed methods across ledgers and keep untouched contracts in the denominator', () => {
  const a = fixture('a'), b = fixture('b');
  const event = { contract: a.name, scriptDigest: 'abc', key: 'action:sell', outcome: 'confirmed' };
  for (const e of [event, event, { ...event, key: 'keyedInit:add', outcome: 'rejected' },
    { ...event, key: 'view:read' }, { ...event, key: 'init:open', scriptDigest: 'old' }]) {
    for (const group of [a, b]) countEvent(group, e);
  }
  assert.deepEqual(a.calls.map(c => [c.key, c.confirmed, c.rejected]), [
    ['init:open', 0, 0], ['action:sell', 2, 0], ['keyedInit:add', 0, 1],
  ]);
  assert.equal(label(summary([a, b])), '1/6 (16.67%)');
  assert.equal(label(summary([])), '0/0 (n/a)');
});

test('combine matching reports once per input, recompute totals and reject incompatible data', () => {
  const a = fixture('a');
  a.calls[0].confirmed = 2;
  const file = { format, covered: 42, contracts: [a] };
  const merged = readCoverage(file, a);
  assert.equal(merged.calls[0].confirmed, 4);
  assert.equal(summary([merged]).covered, 1);
  assert.equal(a.calls[0].confirmed, 2);
  for (const bad of [{}, { ...file, format: 'future' }, { ...file, contracts: [a, a] },
    { ...file, contracts: [{ ...a, scriptDigest: 'old' }] }, { ...file, contracts: [fixture('b')] }]) {
    assert.throws(() => readCoverage(bad, a), /different build/);
  }
  for (const invalid of [-1, 1.5, '1', Number.MAX_SAFE_INTEGER]) {
    a.calls[0].confirmed = invalid;
    assert.throws(() => readCoverage(file, a));
  }
});

test('coverage HTML escapes project text, includes missed methods and has no scripts', () => {
  const a = fixture('<script>');
  a.calls[0].signature = '<img src="x">';
  const page = coverageHtml([a]);
  assert.match(page, /&lt;script&gt;/);
  assert.match(page, /&lt;img/);
  assert.match(page, /Missing/);
  assert.doesNotMatch(page, /<script|<img|https?:/);
});

test('minimum coverage is inclusive and compares the exact fraction before display rounding', () => {
  assert.equal(coverageOptions([]).enabled, false);
  assert.equal(coverageOptions(['--min-coverage', '0']).enabled, true);
  for (const value of [undefined, '--coverage', 'NaN', '', '1e1', '-1', '80%', '0.001', '100.01']) {
    assert.throws(() => coverageOptions(['--min-coverage', value]), /--min-coverage/);
  }
  assert.throws(() => coverageOptions(['--min-coverage', '70', '--min-coverage', '80']));
  assert.equal(meetsMinimum({ covered: 2, total: 3 }, 66.67), false);
  assert.equal(meetsMinimum({ covered: 2, total: 3 }, 66.66), true);
  assert.equal(meetsMinimum({ covered: 3, total: 4 }, 75), true);
  assert.equal(meetsMinimum({ covered: 0, total: 0 }, 1), false);
  assert.equal(meetsMinimum({ covered: 0, total: 0 }, 0), true);
});
