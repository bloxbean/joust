// ADR-0026 D6 (r13; #230 D49): a description built by Aiken names the hash of its unapplied script
// (x-joust.onchain.scriptHash). A page pairs it only with that script, and, for a contract without @Params, only with a
// deployment whose policy is that hash: refused before anything is verified or signed (verifyPrepared, verifyKeyed,
// JoustContract). A JuLC description (no entry) is unchanged.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { onchainOf, checkScriptPairing, deploymentProblems, verifyPrepared, verifyKeyed, verifyComposed, JoustContract } from '../src/index.js';
import { fixtureInputs, recorded, deploymentOf, walletOf, chainOf as sendsChainOf } from './sends-world.js';
import { verifyIntent, verifyCancel, verifyBatch } from '../src/intents.js';
import { verifyPurpose } from '../src/purposes.js';
import { publicationExpectation } from '../src/publication.js';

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

// #230 D64: the intent and purpose verifiers check the description against the deployment at their entry. With the
// description naming the deployment's policy the verdict is the recorded call's, unchanged; with another build's hash or
// none, the one problem is the pairing. A parameterized contract (staking) keeps the applied-policy distinction: its
// policy is the applied script's, so another hash is not compared, and a missing one is still refused.
test('verifyIntent, verifyCancel, verifyBatch and verifyPurpose check the description against the deployment (#230 D64)', async () => {
  const withOnchain = (d, scriptHash) => {
    const c = structuredClone(d);
    c['x-joust'].onchain = scriptHash === undefined ? { backend: 'aiken' } : { backend: 'aiken', scriptHash };
    return c;
  };
  const cases = [];
  for (const [file, verify, callOf] of [
    ['pool/005-buy.json', verifyIntent, (r) => ({ ...r.x.call, meta: r.description['x-joust'].intents.calls.find((m) => m.name === r.x.call.method) })],
    ['pool/017-cancelIntent.json', verifyCancel, (r) => r.x.call],
    ['pool/018-batch.json', verifyBatch, (r) => ({ instance: r.x.call.instance })],
  ]) {
    const r = recorded(file);
    const deployment = deploymentOf(r.x, r.description);
    cases.push({ file, params: false, deployment, description: r.description,
      run: (description) => verify({ description, deployment, txHex: r.cbor, call: callOf(r), wallet: walletOf(r.x), chain: sendsChainOf(r.x) }) });
  }
  {
    const r = recorded('staking/017-collect.json');
    const deployment = { policy: 'ef'.repeat(28), networkId: r.x.networkId, referenceScripts: r.x.call.referenceScripts ?? [] };
    cases.push({ file: 'staking/017-collect.json', params: true, deployment, description: r.description,
      run: (description) => verifyPurpose({ op: 'collect', amount: 0n, args: {}, cosignerKeys: [], description, deployment,
        wallet: walletOf(r.x), txHex: r.cbor, chain: sendsChainOf(r.x) }) });
  }
  for (const k of cases) {
    assert.equal(k.description['x-joust'].params !== undefined, k.params, k.file);
    const genuine = (await k.run(k.description)).problems;
    if (k.file !== 'staking/017-collect.json') assert.deepEqual(genuine, [], `${k.file}: the recorded call`);
    assert.deepEqual((await k.run(withOnchain(k.description, k.deployment.policy))).problems, genuine, `${k.file}: matching`);
    const other = (await k.run(withOnchain(k.description, H))).problems;
    if (k.params) assert.deepEqual(other, genuine, `${k.file}: a parameterized contract's policy is the applied script's`);
    else {
      assert.equal(other.length, 1, `${k.file}: ${other}`);
      assert.match(other[0], /not one build/);
    }
    const missing = (await k.run(withOnchain(k.description, undefined))).problems;
    assert.equal(missing.length, 1, `${k.file}: ${missing}`);
    assert.match(missing[0], /gives no script hash/);
  }
});

// #230 V210: deploymentProblems never throws. A description without x-joust, or no description, has no Aiken entry and
// nothing to pair; publicationExpectation keeps tolerating anchors without a description (its other checks decide), and
// still refuses an Aiken anchor without a hash.
test('deploymentProblems and publicationExpectation tolerate a description without x-joust (#230 V210)', () => {
  for (const d of [undefined, null, {}, { preamble: { title: 't.C' } }, { 'x-joust': null }]) {
    assert.deepEqual(deploymentProblems(d, { policy: H }), [], JSON.stringify(d));
    assert.deepEqual(deploymentProblems(d, undefined), [], JSON.stringify(d));
  }
  const prerequisite = `referenceScript:${H}`;
  for (const anchors of [{ policy: H, address: 'addr_test1', language: 'PlutusScriptV3' },
    { description: {}, policy: H, address: 'addr_test1', language: 'PlutusScriptV3' },
    { description: { preamble: { title: 't.C' } }, policy: H, address: 'addr_test1', language: 'PlutusScriptV3' }]) {
    const e = publicationExpectation({ prerequisite, anchors, networkId: 0 });
    assert.ok(!e.problems.some((p) => p.startsWith('notVerifiable/onchain')), JSON.stringify(e.problems));
    assert.equal(e.expected.scriptHash, H);
  }
  const aiken = publicationExpectation({ prerequisite, networkId: 0,
    anchors: { description: { preamble: { title: 't.C' }, 'x-joust': { onchain: { backend: 'aiken' } } }, policy: H, address: 'addr_test1', language: 'PlutusScriptV3' } });
  assert.ok(aiken.problems.some((p) => /^notVerifiable\/onchain: .*gives no script hash/.test(p)), JSON.stringify(aiken.problems));
  const genuine = publicationExpectation({ prerequisite, networkId: 0,
    anchors: { description: { preamble: { title: 't.C' }, 'x-joust': { onchain: { backend: 'aiken', scriptHash: H } } }, policy: H, address: 'addr_test1', language: 'PlutusScriptV3' } });
  assert.ok(!genuine.problems.some((p) => p.startsWith('notVerifiable/onchain')), JSON.stringify(genuine.problems));
});
