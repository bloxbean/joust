// ADR-0026 D6 (r13; #230 D49): a description built by Aiken carries x-joust.onchain = { backend: "aiken", scriptHash },
// the hash of the unapplied script. A page that pairs a description with a script (the playground's snapshot and its
// anchors) or with a deployment (JoustContract, verifyPrepared) checks them here before anything is verified or signed.

const HASH = /^[0-9a-f]{56}$/;

/**
 * The description's x-joust.onchain, checked for shape: null for a JuLC description (no entry); otherwise
 * { backend: 'aiken', scriptHash }. An entry that names no backend, an unknown backend, and a missing or malformed
 * hash are refused (thrown), never read as JuLC.
 */
export function onchainOf(description) {
  const x = description?.['x-joust'];
  if (!x || !Object.prototype.hasOwnProperty.call(x, 'onchain')) return null;
  const o = x.onchain;
  const title = description?.preamble?.title ?? x.contract ?? 'the contract';
  if (o === null || typeof o !== 'object' || Array.isArray(o) || typeof o.backend !== 'string') {
    throw new Error(`${title}: the description's x-joust.onchain names no backend`);
  }
  if (o.backend !== 'aiken') throw new Error(`${title}: the description names an unknown on-chain backend ${o.backend}`);
  if (o.scriptHash === undefined || o.scriptHash === null) {
    throw new Error(`${title} was built by the Aiken backend, but its description gives no script hash (x-joust.onchain.scriptHash):`
      + ' no script can be paired with it (ADR-0026 D6)');
  }
  if (typeof o.scriptHash !== 'string' || !HASH.test(o.scriptHash)) {
    throw new Error(`${title}: the description's x-joust.onchain.scriptHash is not a script hash (56 lowercase hex digits)`);
  }
  return { backend: o.backend, scriptHash: o.scriptHash };
}

/**
 * Checks a description against the hash of the unapplied script it is paired with ({@code unappliedHash}, hex): an Aiken
 * description's scriptHash must be that hash. Throws when they are not one build.
 */
export function checkScriptPairing(description, unappliedHash) {
  const o = onchainOf(description);
  if (!o) return;
  if (o.scriptHash !== unappliedHash) {
    const title = description?.preamble?.title ?? 'the contract';
    throw new Error(`${title}: the script has the hash ${unappliedHash}, but the description's build gave ${o.scriptHash}`
      + ' (x-joust.onchain.scriptHash): they are not one build (ADR-0026 D6)');
  }
}

/**
 * The problems of a deployment against its description: for an Aiken description, its shape (onchainOf); and, for a
 * contract without @Params (whose policy is its unapplied script's hash), a deployment policy other than the
 * description's scriptHash. A parameterized contract's policy is the applied script's, which the description does not
 * give. Empty when they agree, and for a description without an Aiken entry (or with no x-joust, or none): never throws.
 */
export function deploymentProblems(description, deployment) {
  let o;
  try {
    o = onchainOf(description);
  } catch (e) {
    return [e.message];
  }
  // No Aiken entry (a JuLC description, or none at all: no x-joust, no description) has nothing to pair (#230 V210).
  if (!o) return [];
  const params = description['x-joust'].params;
  if (params !== undefined && params !== null) return [];
  if (deployment?.policy !== o.scriptHash) {
    const title = description?.preamble?.title ?? 'the contract';
    return [`${title}: the deployment's policy ${deployment?.policy} is not the script hash its description's build gave`
      + ` (${o.scriptHash}, x-joust.onchain.scriptHash): the description and the deployment are not one build (ADR-0026 D6)`];
  }
  return [];
}
