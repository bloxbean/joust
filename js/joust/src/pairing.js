// ADR-0026 D6 (r13; issue #248): every consumer that pairs a description with a script it read separately refuses an Aiken
// description whose x-joust.onchain.scriptHash is missing, malformed or not the hash of the unapplied script beside it.
// The npm dev server and the Vite plugin publish the build's contract bundle (contracts.json) and its flat artifacts
// (<Contract>.json, <Contract>.plutus) to pages: they check them here first, and serve only a build that passed, as one
// snapshot, so a stale or crossed output file never reaches a page.

import { blake2b256Hex, checkScriptPairing, onchainOf, plutusScriptHash } from '@julclang/state-client';
import { generate } from '@julclang/state-client/codegen';
import { unwrapScript } from '../playground/check.js';
import { FLAT_NAME, portableName } from './artifacts.js';
import { sha256 } from './abi.js';
import { scriptDigest } from './deploy.js';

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
 * #254 C159: a program manifest (ADR-0020 D8), when the entry has one, names this contract and this script (blake2b-256 of
 * the unapplied script's CBOR bytes): a script swapped in beside another build's manifest is refused here, before a page
 * gets it, whichever backend built either. Throws.
 */
function checkManifest(manifest, t, script, where) {
  if (manifest === undefined || manifest === null) return;
  if (typeof manifest !== 'object' || Array.isArray(manifest)) throw new Error(`${where}: its program manifest is not an object`);
  if (manifest.contract !== t) throw new Error(`${where}: its program manifest is ${JSON.stringify(manifest.contract)}'s: a crossed bundle`);
  if (typeof script !== 'string' || !/^(?:[0-9a-f]{2})+$/i.test(script)) throw new Error(`${where}: not a script (CBOR hex)`);
  if (manifest.script !== blake2b256Hex(script.toLowerCase())) {
    throw new Error(`${where}: its program manifest was made for another script (${manifest.script}): a crossed bundle`);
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
    checkManifest(e.manifest, t, e.script, `${where}: ${t}`);
    byTitle.set(t, { description, script: e.script, built: e.built });
  });
  return byTitle;
}

export { snapshotOutputs } from './snapshot.js';

/** The flat artifacts' base name of a contract (build.js writes <Name>.js, .d.ts, .json, .plutus): its simple name. */
function flatName(description, t) {
  const c = description?.['x-joust']?.contract;
  const name = typeof c === 'string' && c ? c : String(t).split('.').pop();
  if (!FLAT_NAME.test(name)) throw new Error(`contracts.json: ${t} has no usable contract name (${JSON.stringify(name)})`);
  return name;
}

const FLAT = /\.(?:js|d\.ts|json|plutus)$/;

/**
 * Checks a build's top-level outputs ({@code files}: name -> Buffer), as the dev server and the Vite plugin snapshot them
 * (#254 C144, C158, C159, C160): the bundle (checkBundle), then every flat artifact derived from it: each contract's
 * <Name>.json must be its description (the same JSON), <Name>.plutus its script, and <Name>.js and <Name>.d.ts the client
 * the build generates from that description (regenerated here and compared byte for byte); each plain validator of
 * validators.json its <name>.plutus. Any other flat file (an orphan: a stale or crossed output) is refused. The build's
 * lock (joust.lock.json) must name the same contracts, script hashes and build records, and each flat output's bytes.
 * With {@code network}, the active deployment record (deployments.<network>.json), if any, must be of this build
 * (deploymentProblems). Names compare as the artifact writer compares them (portableName). Throws.
 */
export function checkOutputs(files, { network } = {}) {
  const byName = new Map([...files.keys()].map((n) => [portableName(n), n]));
  const get = (name) => files.get(name) ?? files.get(byName.get(portableName(name)));
  const bundle = get('contracts.json');
  if (!bundle) throw new Error('the build wrote no contracts.json');
  let parsed;
  try {
    parsed = JSON.parse(bundle.toString('utf8'));
  } catch (e) {
    throw new Error(`contracts.json is not JSON: ${e.message}`);
  }
  const byTitle = checkBundle(parsed);
  const claimed = new Map(['contracts.json', 'validators.json', 'joust.lock.json'].map((n) => [portableName(n), n]));
  const claim = (name, what) => {
    if (claimed.has(portableName(name))) throw new Error(`${name} is claimed twice (${what}): two outputs at one name`);
    claimed.set(portableName(name), name);
  };
  const text = (name, what) => {
    const bytes = get(name);
    if (!bytes) throw new Error(`the build wrote no ${name} (${what})`);
    return bytes.toString('utf8');
  };
  const json = (name, what) => {
    try {
      return JSON.parse(text(name, what));
    } catch (e) {
      throw new Error(`${name} is not JSON: ${e.message}`);
    }
  };
  for (const [t, entry] of byTitle) {
    const name = flatName(entry.description, t);
    for (const suffix of ['.json', '.plutus', '.js', '.d.ts']) claim(name + suffix, t);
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
    // #254 C158: the client pins its own copy of the description; it must be the one the build generates from this one.
    let client;
    try {
      client = generate(entry.description);
    } catch (e) {
      throw new Error(`${t}: no client can be generated from its description (${e.message})`);
    }
    if (text(`${name}.js`, `${t}'s client`) !== client.js || text(`${name}.d.ts`, `${t}'s client types`) !== client.dts) {
      throw new Error(`${name}.js or ${name}.d.ts is not the client of the description contracts.json holds for ${t}: a stale or`
        + ' crossed output');
    }
  }
  // Plain validators (validators.json): each its own <name>.plutus.
  let validators = [];
  if (get('validators.json')) {
    validators = json('validators.json', 'the validator list');
    if (!Array.isArray(validators)) throw new Error('validators.json is not a list of validators');
  }
  for (const v of validators) {
    if (!v || typeof v.name !== 'string' || !FLAT_NAME.test(v.name)) {
      throw new Error(`validators.json: a validator with no usable name (${JSON.stringify(v?.name)})`);
    }
    claim(`${v.name}.plutus`, `the validator ${v.name}`);
    if (text(`${v.name}.plutus`, `the validator ${v.name}`).trim() !== v.script) {
      throw new Error(`${v.name}.plutus is not the script validators.json holds for ${v.name}: a stale or crossed output`);
    }
  }
  for (const name of files.keys()) {
    if (claimed.has(portableName(name)) || /^deployments\.[^/]+\.json$/i.test(name)) continue;
    if (FLAT.test(name)) {
      throw new Error(`${name} is not an output of this build (neither contracts.json nor validators.json names it): a stale or crossed output`);
    }
  }
  checkLock(json('joust.lock.json', 'the build\'s lock'), byTitle, claimed, get);
  if (network !== undefined) {
    const record = [...files.keys()].find((n) => n.toLowerCase() === `deployments.${network}.json`.toLowerCase());
    if (record) {
      const problems = deploymentProblems(json(record, 'the active deployment record'), byTitle);
      if (problems.length) {
        throw new Error(`${record} is not a deployment of this build: ${problems.join('; ')}. Redeploy (joust deploy --network`
          + ` ${network}); the earlier records stay under "superseded"`);
      }
    }
  }
}

/**
 * #254 C159: the build's lock (joust.lock.json, written last by the same build) agrees with its outputs: the same contracts,
 * each with the script hash of its script (when it names one: a parameterised contract has none) and the same on-chain
 * build record (none for JuLC), and each flat output's sha256. Throws.
 */
function checkLock(lock, byTitle, claimed, get) {
  const isObject = (x) => typeof x === 'object' && x !== null && !Array.isArray(x);
  if (!isObject(lock) || !isObject(lock.contracts) || !isObject(lock.outputs)) {
    throw new Error('joust.lock.json names no contracts or outputs: rebuild with joust build');
  }
  const named = Object.keys(lock.contracts).sort();
  const built = [...byTitle.keys()].sort();
  if (JSON.stringify(named) !== JSON.stringify(built)) {
    throw new Error(`joust.lock.json names the contracts ${named.join(', ') || '(none)'}, contracts.json ${built.join(', ') || '(none)'}:`
      + ' not one build');
  }
  for (const [t, entry] of byTitle) {
    const l = lock.contracts[t];
    if (!isObject(l)) throw new Error(`joust.lock.json: ${t}'s record is not an object`);
    if (l.scriptHash && l.scriptHash !== unappliedHash(entry.script)) {
      throw new Error(`joust.lock.json names ${t}'s script ${l.scriptHash}, contracts.json holds another: not one build`);
    }
    const record = isObject(entry.built) ? entry.built.onchain : undefined;
    if (JSON.stringify(l.onchain ?? null) !== JSON.stringify(record ?? null)) {
      throw new Error(`joust.lock.json and contracts.json name different on-chain builds of ${t}: not one build`);
    }
  }
  for (const name of claimed.values()) {
    if (!FLAT.test(name) || /^(contracts|validators)\.json$|^joust\.lock\.json$/.test(name)) continue;
    const bytes = get(name);
    if (bytes && lock.outputs[name] !== sha256(bytes)) {
      throw new Error(`${name} is not the file joust.lock.json records for this build: a stale or crossed output`);
    }
  }
}

/**
 * #254 C160: why a deployment record (deployments.<network>.json, parsed) is not of the checked bundle {@code byTitle}: each
 * active record must be of a contract the bundle holds, deployed from its script (by the digest of the script before
 * parameters, or, in a record without one, by the policy of a contract without @Params). Superseded records are history
 * and are not checked. Returns the problems (none: an empty list).
 */
export function deploymentProblems(recorded, byTitle) {
  const problems = [];
  const records = recorded && typeof recorded === 'object' ? recorded.contracts ?? {} : null;
  if (!records || typeof records !== 'object' || Array.isArray(records)) return ['it has no "contracts" object'];
  for (const [t, d] of Object.entries(records)) {
    const entry = byTitle.get(t);
    if (!entry) {
      problems.push(`${t} is not a contract of this build`);
      continue;
    }
    if (d?.scriptDigest) {
      if (d.scriptDigest !== scriptDigest(entry.script)) problems.push(`${t} was deployed from another script`);
    } else if (d?.policy && !entry.description?.['x-joust']?.params) {
      if (d.policy !== unappliedHash(entry.script)) problems.push(`${t} was deployed at another script (${d.policy})`);
    } else {
      problems.push(`${t}'s record names neither a script digest nor a policy to check`);
    }
  }
  return problems;
}
