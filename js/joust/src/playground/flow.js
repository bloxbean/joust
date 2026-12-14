// A playground call driven in Node exactly as the page drives it (ADR-0024 D7): prerequisites and publications checked
// by check.js, the call prepared by the session's dev host, checked (verifyHostResult over the pinned anchors, the
// shared verifiers included), signed by every required identity, submitted. Used by scenario replay and the M4 tests.

import { parseTx, publicationExpectation, verifyPublication } from '@julclang/state-client';
import { assemble } from '@julclang/state-client/ledger';
import { engineVerifiers } from './server.js';
import { anchorsOf, checkPublication, pageCheck, snapToUtxo } from '../../playground/check.js';

const MAX_FEE = 5_000_000n;
const bySession = new WeakMap();

/** The anchors the page derives for a contract of a session's pinned build (its server's `contract` route). */
export async function anchorsFor(s, contract) {
  if (!bySession.has(s)) bySession.set(s, new Map());
  const cache = bySession.get(s);
  if (cache.has(contract)) return cache.get(contract);
  const entry = s.entries.find((e) => JSON.parse(e.description).preamble?.title === contract);
  if (!entry) throw new Error('Unknown contract ' + contract);
  const verifiers = s.verifiers ?? await engineVerifiers(null, s.engineFiles);
  const anchors = anchorsOf({ description: JSON.parse(entry.description), script: entry.script, verifiers });
  cache.set(contract, anchors);
  return anchors;
}

export async function snapshotsOf(s, cbor) {
  const tx = parseTx(cbor);
  return s.outputs([...new Set([...tx.inputs, ...tx.referenceInputs, ...tx.collateral].map((i) => (typeof i === 'string' ? i : i.ref)))]);
}

/** Every signer's witnesses on the body (the caller first), assembled. */
async function signedBy(wallets, prepared) {
  let cbor = prepared.cbor;
  for (const w of wallets) cbor = assemble(cbor, await w.signTx(prepared.cbor, true)).cbor;
  return cbor;
}

/** Publishes a contract's prerequisites as {@code payer}, each checked as the page checks it. */
export async function publishAll(s, contract, payer) {
  const anchors = await anchorsFor(s, contract);
  const params = await s.protocolParams();
  for (let round = 0; round < 6; round++) {
    const missing = await s.prerequisites(contract);
    if (!missing.length) return;
    const p = missing[0];
    const r = await s.publish(contract, p.id, payer.address);
    if (!r?.prepared) continue;
    const { expected } = publicationExpectation({ prerequisite: p, anchors, networkId: 0 });
    const hash = p.id.split(':')[1];
    const scriptsAt = async addr => (await s.utxos(addr)).map(u => u.reference_script_hash).filter(Boolean);
    const registration = scriptHash => s.registered(scriptHash);
    const node = { scriptsAt: {}, registrations: {} };
    if (expected?.target) node.scriptsAt[expected.target] = await scriptsAt(expected.target);
    if (/^[0-9a-f]{56}$/.test(hash)) node.registrations[hash] = await registration(hash);
    const snapshots = await snapshotsOf(s, r.prepared.cbor);
    const checked = checkPublication({ result: r, contract, prerequisite: p.id, address: payer.address, anchors,
      snapshots, node, params, maxFee: MAX_FEE });
    if (checked.problems.length) throw new Error('Publication refused: ' + checked.sites.join(', '));
    const utxo = async ref => snapshots[ref] ? snapToUtxo(snapshots[ref]) : null;
    const verified = await verifyPublication({ prepared: r.prepared, prerequisite: p, anchors, contract, payer: payer.address,
      networkId: 0, now: r.now, ttlSlots: r.ttlSlots, chain: { params, utxo, scriptsAt, registration }, limits: { maxFee: MAX_FEE } });
    if (verified.problems.length) throw new Error('Publication refused: ' + verified.problems.join(', '));
    const receipt = await s.submit(r.prepared.reservation, await signedBy([payer], r.prepared));
    if (receipt.settlement) throw new Error('Publication settlement failed');
  }
  throw new Error('The prerequisites did not settle');
}

/**
 * Prepares, checks and submits {@code call} as {@code caller} (with {@code cosigners}' wallets for a quorum call).
 * Returns { res, report } or throws the check's sites.
 */
export async function run(s, call, { caller, cosigners = [], pageLimits } = {}) {
  const anchors = await anchorsFor(s, call.contract);
  const params = await s.protocolParams();
  const request = { ...call, address: caller.address };
  if (cosigners.length) request.cosigners = cosigners.map((w) => w.keyHash).sort();
  const r = await s.prepare(request);
  const x = anchors.description['x-joust'];
  const meta = [...x.actions, ...x.creations].find((m) => m.kind === request.kind && m.name === request.method);
  const checked = await pageCheck({ result: r, request: pageLimits ? { ...request, pageLimits } : request, meta, anchors,
    snapshots: await snapshotsOf(s, r.prepared.cbor), params, maxFee: MAX_FEE, clock: s.status().clock,
    signer: { address: caller.address, keyHash: caller.keyHash }, walletUtxos: await s.utxos(caller.address) });
  if (checked.problems.length) {
    await s.discard(r.prepared.reservation).catch(() => {});
    throw Object.assign(new Error('refused: ' + checked.problems.join('; ')), { stage: 'verification', code: 'refused', problems: checked.problems });
  }
  const res = await s.submit(r.prepared.reservation, await signedBy([caller, ...cosigners], r.prepared));
  return { res, report: checked.report, prepared: r.prepared };
}
