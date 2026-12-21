// ADR-0026 D6 (r13; issue #248): every consumer that pairs a description with a script it read separately refuses an Aiken
// description whose x-joust.onchain.scriptHash is missing, malformed or not the hash of the unapplied script beside it.
// The npm dev server and the Vite plugin publish the build's contract bundle (contracts.json) and its flat artifacts
// (<Contract>.json, <Contract>.plutus) to pages: they check them here first, and serve only a build that passed, as one
// snapshot, so a stale or crossed output file never reaches a page.

import { checkScriptPairing, onchainOf, plutusScriptHash } from '@julclang/state-client';
import { unwrapScript } from '../playground/check.js';

const title = (d, fallback) => d?.preamble?.title ?? fallback;

/** The hash of the unapplied script {@code script} (contracts.json's double-wrapped CBOR hex). */
export function unappliedHash(script) {
  if (typeof script !== 'string' || !/^(?:[0-9a-f]{2})+$/i.test(script)) throw new Error('not a script (CBOR hex)');
  return plutusScriptHash(unwrapScript(script.toLowerCase()), 3);
}

/** Checks one (description, script) pair: an Aiken description must name its script's hash. Throws when they are not one build. */
export function checkPair(description, script, where) {
  // JuLC descriptions name no script: nothing to pair. A malformed x-joust.onchain is refused (onchainOf).
  if (!onchainOf(description)) return;
  try {
    checkScriptPairing(description, unappliedHash(script));
  } catch (e) {
    throw new Error(`${where}: ${e.message}`);
  }
}

/**
 * #254 C146: the backend identities of one bundle entry agree: the description's x-joust.onchain, the entry's build record
 * (built.onchain) and the script. An Aiken description needs an Aiken build record naming the same hash (the script's,
 * checked by checkPair); a JuLC description (no x-joust.onchain) has no on-chain build record. Throws.
 */
function checkBackend(description, entry, where) {
  const named = onchainOf(description);
  const built = entry?.built;
  const record = built && typeof built === 'object' && Object.prototype.hasOwnProperty.call(built, 'onchain') ? built.onchain : undefined;
  if (!named) {
    if (record !== undefined && record !== null) {
      throw new Error(`${where}: the description names no on-chain backend (JuLC), but the entry's build record names`
        + ` ${JSON.stringify(record?.backend ?? record)}: a crossed bundle`);
    }
    return;
  }
  if (!record || typeof record !== 'object' || record.backend !== named.backend || record.scriptHash !== named.scriptHash) {
    throw new Error(`${where}: the description was built by the ${named.backend} backend (script ${named.scriptHash}), but the entry's`
      + ` build record ${record ? `names ${record.backend} with script ${record.scriptHash}` : 'is missing'}: a crossed bundle`);
  }
}

/**
 * Checks a contract bundle (contracts.json's entries: { description (JSON text), script, built }): each entry's pair and
 * its backend identities (checkBackend). Returns the entries by title. Throws on the first entry that is not one build.
 */
export function checkBundle(entries, where = 'contracts.json') {
  if (!Array.isArray(entries)) throw new Error(`${where} is not a list of contracts`);
  const byTitle = new Map();
  entries.forEach((e, i) => {
    let description;
    try {
      description = typeof e?.description === 'string' ? JSON.parse(e.description) : null;
    } catch {
      description = null;
    }
    if (!description || typeof description !== 'object') throw new Error(`${where}: entry ${i} has no description`);
    const t = title(description, `entry ${i}`);
    if (byTitle.has(t)) throw new Error(`${where}: two entries for ${t}`);
    checkPair(description, e.script, `${where}: ${t}`);
    checkBackend(description, e, `${where}: ${t}`);
    byTitle.set(t, { description, script: e.script });
  });
  return byTitle;
}

/** The flat artifacts' base name of a contract (build.js writes <Contract>.json and <Contract>.plutus): its simple name. */
function flatName(description, t) {
  const c = description?.['x-joust']?.contract;
  const name = typeof c === 'string' && c ? c : String(t).split('.').pop();
  if (!/^[A-Za-z_$][A-Za-z0-9_$]*$/.test(name)) throw new Error(`contracts.json: ${t} has no usable contract name (${JSON.stringify(name)})`);
  return name;
}

/**
 * Checks a build's top-level outputs ({@code files}: name -> Buffer), as the dev server snapshots them (#254 C144): the
 * bundle (checkBundle), then every flat artifact derived from it: each contract's <Name>.json must be its description
 * (the same JSON) and <Name>.plutus its script, both present; each plain validator of validators.json its <name>.plutus.
 * Any other .json or .plutus (an orphan: a stale or crossed output) is refused, as are the contract bundle's and the
 * validator list's own files when malformed. Throws.
 */
export function checkOutputs(files) {
  const bundle = files.get('contracts.json');
  if (!bundle) throw new Error('the build wrote no contracts.json');
  let parsed;
  try {
    parsed = JSON.parse(bundle.toString('utf8'));
  } catch (e) {
    throw new Error(`contracts.json is not JSON: ${e.message}`);
  }
  const byTitle = checkBundle(parsed);
  const claimed = new Set(['contracts.json', 'validators.json', 'joust.lock.json']);
  const claim = (name, what) => {
    if (claimed.has(name)) throw new Error(`${name} is claimed twice (${what}): two outputs at one name`);
    claimed.add(name);
  };
  const text = (name, what) => {
    const bytes = files.get(name);
    if (!bytes) throw new Error(`the build wrote no ${name} (${what})`);
    return bytes.toString('utf8');
  };
  for (const [t, entry] of byTitle) {
    const name = flatName(entry.description, t);
    claim(`${name}.json`, t);
    claim(`${name}.plutus`, t);
    let d;
    try {
      d = JSON.parse(text(`${name}.json`, `${t}'s description`));
    } catch (e) {
      throw new Error(`${name}.json is not the description contracts.json holds for ${t}: ${e.message}`);
    }
    if (JSON.stringify(entry.description) !== JSON.stringify(d)) {
      throw new Error(`${name}.json is not the description contracts.json holds for ${t}: a stale or crossed output`);
    }
    if (text(`${name}.plutus`, `${t}'s script`).trim() !== entry.script) {
      throw new Error(`${name}.plutus is not the script contracts.json holds for ${t}: a stale or crossed output`);
    }
  }
  // Plain validators (validators.json): each its own <name>.plutus.
  const listed = files.get('validators.json');
  let validators = [];
  if (listed) {
    try {
      validators = JSON.parse(listed.toString('utf8'));
    } catch (e) {
      throw new Error(`validators.json is not JSON: ${e.message}`);
    }
    if (!Array.isArray(validators)) throw new Error('validators.json is not a list of validators');
  }
  for (const v of validators) {
    if (!v || typeof v.name !== 'string' || !/^[A-Za-z_$][A-Za-z0-9_$]*$/.test(v.name)) {
      throw new Error(`validators.json: a validator with no usable name (${JSON.stringify(v?.name)})`);
    }
    claim(`${v.name}.plutus`, `the validator ${v.name}`);
    if (text(`${v.name}.plutus`, `the validator ${v.name}`).trim() !== v.script) {
      throw new Error(`${v.name}.plutus is not the script validators.json holds for ${v.name}: a stale or crossed output`);
    }
  }
  for (const name of files.keys()) {
    if (claimed.has(name) || /^deployments\.[^/]+\.json$/.test(name)) continue;
    if (name.endsWith('.json') || name.endsWith('.plutus')) {
      throw new Error(`${name} is not an output of this build (neither contracts.json nor validators.json names it): a stale or crossed output`);
    }
  }
}
