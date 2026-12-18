// These tests run in the build job with Node built-ins alone.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { selectGraph, transitionHtml } from '../src/transition-html.js';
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

test('export resolves exact names, rejects ambiguous names and includes only declared metadata', () => {
  const second = { 'x-joust': { ...description['x-joust'], package: 'other' } };
  assert.throws(() => selectGraph([description, second], 'Vault'), /app.Vault.*other.Vault/);
  assert.throws(() => selectGraph([description], 'Missing'), /Missing/);
  assert.equal(selectGraph([description, second], 'app.Vault').name, 'app.Vault');
  const page = transitionHtml(selectGraph([{ ...description, script: 'SENTINEL', 'x-joust': {
    ...description['x-joust'], views: [{ name: '<b>name & "more"</b>' }],
  } }], 'Vault'));
  assert.match(page, /&lt;b&gt;name &amp;/);
  assert.doesNotMatch(page, /<script|<b>name|SENTINEL|https?:\/\//);
  assert.match(page, /href="#transition-update"/);
  assert.match(page, /id="transition-update"/);
  assert.match(page, /add\(by: Int\)/);
});

test('offline reference shows state and expandable declarations without raw recipes', () => {
  const graph = lifecycle({
    definitions: { 'app.State': { anyOf: [{ title: 'State', fields: [{ title: '<owner>', dataType: 'bytes' }] }] } },
    'x-joust': { contract: 'Vault', state: { $ref: '#/definitions/app.State' }, actions: [{
      kind: 'action', name: 'add', args: [{ name: 'by', type: 'Int', schema: { dataType: 'integer' } }],
      redeemer: { purpose: 'spend', constructor: 'Increase', index: 0 }, returns: { state: true },
      policies: { validBefore: ['deadline'] }, recipe: { transition: 'PRIVATE' },
    }] },
  });
  const html = transitionHtml(graph);
  assert.match(html, /href="#state"/);
  assert.match(html, /&lt;owner&gt;.*bytes/);
  assert.match(html, /<details><summary>.*add\(by: Int\)/);
  assert.match(html, /by · integer/);
  assert.match(html, /spend · Increase \(index 0\)/);
  assert.match(html, /Valid before.*deadline/);
  assert.doesNotMatch(html, /PRIVATE|<script|<owner>/);
});

test('inline schemas, signing policies and batch-only intents appear in the reference', () => {
  const x = { contract: 'Pool', keyed: [{ simple: 'Ballot', signedKey: true, key: 'voter' }],
    creations: [{ name: 'cast', kind: 'keyedInit', keyed: 'Ballot' }],
    actions: [{ name: 'freeze', kind: 'action', policies: { authorizedBy: ['params.guardian'],
      quorum: { keys: 'params.members', threshold: 'params.minimum' } } }],
    views: [{ name: 'open', returns: { anyOf: [{ title: 'False' }, { title: 'True' }] } },
      { name: 'who', returns: { anyOf: [{ title: 'Some', fields: [{ dataType: 'bytes' }] }, { title: 'None' }] } }],
    intents: { calls: [{ name: 'buy', only: true, call: { constructor: 'Buy', index: 1 } }] } };
  const graph = lifecycle({ 'x-joust': x });
  const html = transitionHtml(graph);
  for (const text of ['Signed key voter', 'params.guardian', 'params.members', 'params.minimum', 'Bool',
    'Optional&lt;bytes&gt;', 'Batch-only intents', 'Buy (index 1)']) assert.ok(html.includes(text), text);
  assert.deepEqual(graph.groups.find(g => g.id === 'intent').calls.map(c => c.name), ['buy']);
});
