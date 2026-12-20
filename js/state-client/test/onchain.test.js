// ADR-0026 D6 (r13; #230 D49): a description built by Aiken names the hash of its unapplied script
// (x-joust.onchain.scriptHash). A page pairs it only with that script, and, for a contract without @Params, only with a
// deployment whose policy is that hash: refused before anything is verified or signed (verifyPrepared, verifyKeyed,
// JoustContract). A JuLC description (no entry) is unchanged.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { onchainOf, checkScriptPairing, deploymentProblems, verifyPrepared, verifyKeyed, verifyComposed, JoustContract } from '../src/index.js';
import { fixtureInputs } from './sends-world.js';

const H = 'ab'.repeat(28);
const titled = (x) => ({ preamble: { title: 't.C' }, 'x-joust': x });

test('onchainOf: JuLC is no entry; an Aiken entry has a backend and a well-formed hash, else it is refused', () => {
  assert.equal(onchainOf(titled({})), null);
  assert.deepEqual(onchainOf(titled({ onchain: { backend: 'aiken', scriptHash: H } })), { backend: 'aiken', scriptHash: H });
  for (const [onchain, refused] of [
    [null, /names no backend/], [{}, /names no backend/], [[], /names no backend/], [{ scriptHash: H }, /names no backend/],
    [{ backend: 'plutarch', scriptHash: H }, /unknown on-chain backend plutarch/],
    [{ backend: 'aiken' }, /gives no script hash/], [{ backend: 'aiken', scriptHash: null }, /gives no script hash/],
    [{ backend: 'aiken', scriptHash: H.toUpperCase() }, /is not a script hash/], [{ backend: 'aiken', scriptHash: H.slice(2) }, /is not a script hash/],
    [{ backend: 'aiken', scriptHash: 7 }, /is not a script hash/], [{ backend: 'aiken', scriptHash: `${H}\n` }, /is not a script hash/],
  ]) {
    assert.throws(() => onchainOf(titled({ onchain })), refused, JSON.stringify(onchain));
  }
});

test('checkScriptPairing: an Aiken description goes only with the script whose hash it names', () => {
  checkScriptPairing(titled({}), H);
  checkScriptPairing(titled({ onchain: { backend: 'aiken', scriptHash: H } }), H);
  assert.throws(() => checkScriptPairing(titled({ onchain: { backend: 'aiken', scriptHash: H } }), 'cd'.repeat(28)), /they are not one build/);
  assert.throws(() => checkScriptPairing(titled({ onchain: { backend: 'aiken' } }), H), /gives no script hash/);
});

test('deploymentProblems: a non-parameterized Aiken contract\'s policy is its scriptHash; a parameterized one\'s is the applied script\'s', () => {
  assert.deepEqual(deploymentProblems(titled({}), { policy: 'cd'.repeat(28) }), []);
  assert.deepEqual(deploymentProblems(titled({ onchain: { backend: 'aiken', scriptHash: H } }), { policy: H }), []);
  assert.match(deploymentProblems(titled({ onchain: { backend: 'aiken', scriptHash: H } }), { policy: 'cd'.repeat(28) })[0], /not one build/);
  assert.match(deploymentProblems(titled({ onchain: { backend: 'aiken', scriptHash: H } }), undefined)[0], /not one build/);
  assert.deepEqual(deploymentProblems(titled({ onchain: { backend: 'aiken', scriptHash: H }, params: {} }), { policy: 'cd'.repeat(28) }), []);
  assert.match(deploymentProblems(titled({ onchain: { backend: 'aiken' } }), { policy: H })[0], /gives no script hash/);
});

test('verifyPrepared, verifyKeyed and JoustContract refuse a description and a deployment of different builds first', async () => {
  const i = fixtureInputs('vault/003-deposit.json').single;
  assert.equal(i.description['x-joust'].params, undefined);
  assert.deepEqual((await verifyPrepared(i)).problems, [], 'the recorded JuLC call');
  const aiken = (scriptHash) => {
    const d = structuredClone(i.description);
    d['x-joust'].onchain = scriptHash === undefined ? { backend: 'aiken' } : { backend: 'aiken', scriptHash };
    return d;
  };
  // The description names the deployment's policy: the pairing passes (the rest of the call is the recorded one's).
  assert.deepEqual((await verifyPrepared({ ...i, description: aiken(i.deployment.policy) })).problems, []);
  for (const [d, refused] of [[aiken(H), /not one build/], [aiken(undefined), /gives no script hash/], [aiken('XY'), /is not a script hash/]]) {
    const r = await verifyPrepared({ ...i, description: d });
    assert.equal(r.problems.length, 1, JSON.stringify(r.problems));
    assert.match(r.problems[0], refused);
    assert.throws(() => new JoustContract({ description: d, deployment: i.deployment }), refused);
  }
  new JoustContract({ description: aiken(i.deployment.policy), deployment: i.deployment });
  // A keyed contract's verifier, reached directly, checks first too (no transaction is read).
  const registry = JSON.parse(readFileSync(new URL('./fixtures/registry.description.json', import.meta.url), 'utf8'));
  registry['x-joust'].onchain = { backend: 'aiken', scriptHash: H };
  const k = await verifyKeyed({ description: registry, deployment: { policy: 'cd'.repeat(28) }, txHex: '', call: {}, wallet: {}, chain: {} });
  assert.equal(k.problems.length, 1);
  assert.match(k.problems[0], /not one build/);
});

test('verifyComposed refuses a step whose description and deployment are of different builds, naming the step (#230 D58)', async () => {
  const i = fixtureInputs('vault/003-deposit.json').single;
  const aiken = (scriptHash) => {
    const d = structuredClone(i.description);
    d['x-joust'].onchain = scriptHash === undefined ? { backend: 'aiken' } : { backend: 'aiken', scriptHash };
    return d;
  };
  assert.deepEqual((await verifyComposed({ ...i, steps: [i] })).problems, [], 'the recorded JuLC call, as a one-call composition');
  assert.deepEqual((await verifyComposed({ ...i, steps: [{ ...i, description: aiken(i.deployment.policy) }] })).problems, []);
  for (const [d, refused] of [[aiken(H), /not one build/], [aiken(undefined), /gives no script hash/]]) {
    const one = await verifyComposed({ ...i, steps: [{ ...i, description: d }] });
    assert.equal(one.problems.length, 1, JSON.stringify(one.problems));
    assert.match(one.problems[0], /^step 1 \(deposit\): /);
    assert.match(one.problems[0], refused);
    // A mismatch after a valid first step: the second step is named, the first is not.
    const mixed = await verifyComposed({ ...i, steps: [i, { ...i, description: d }] });
    assert.equal(mixed.problems.length, 1, JSON.stringify(mixed.problems));
    assert.match(mixed.problems[0], /^step 2 \(deposit\): /);
    assert.match(mixed.problems[0], refused);
  }
});
