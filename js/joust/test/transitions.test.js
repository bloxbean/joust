// These tests run in the build job with Node built-ins alone.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { lifecycle } from '../src/transitions.js';

const description = { 'x-joust': {
  package: 'app', contract: 'Vault',
  creations: [{ kind: 'init', name: 'open' }, { kind: 'ownedInit', name: 'issue' }],
  actions: [
    { kind: 'action', name: 'add', args: [{ name: 'by', type: 'Int' }], policies: { signedBy: ['owner'] } },
    { kind: 'ownedDestroy', name: 'burn' }, { kind: 'keyedRetire', name: 'retire' },
    { kind: 'newKind', name: 'other' },
  ],
  views: [{ name: 'size' }], purposes: [{ name: 'vote', purpose: 'vote' }],
} };

test('only root operations change the instance lifecycle', () => {
  const graph = lifecycle(description);
  assert.equal(graph.name, 'app.Vault');
  assert.deepEqual(graph.groups.map(g => [g.id, g.calls.map(c => c.name)]), [
    ['create', ['open']], ['update', ['add']], ['object', ['issue', 'burn', 'retire']],
    ['view', ['size']], ['other', ['other', 'vote']],
  ]);
  const call = graph.groups[1].calls[0];
  assert.equal(call.signature, 'add(by: Int)');
  assert.match(call.notes, /owner/);
  assert.equal(call.key, 'action:add');
  assert.equal(graph.groups[3].calls[0].key, 'view:size');
});

test('a contract with only a destroy has no invented creation or update', () => {
  const graph = lifecycle({ 'x-joust': { contract: 'One', actions: [{ kind: 'destroy', name: 'close' }] } });
  assert.deepEqual(graph.groups.map(g => g.id), ['close']);
  assert.equal(graph.name, 'One');
  assert.throws(() => lifecycle({}), /description/);
});
