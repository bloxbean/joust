import { test } from 'node:test';
import assert from 'node:assert/strict';
import { contractCoverage, countEvent, summary, label } from '../src/coverage.js';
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
