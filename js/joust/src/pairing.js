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
import { manifestProblems } from './manifest.js';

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
 * #254 C159, C174: the entry's program manifest (ADR-0020 D8) is the one of its programs, its script and its description,
 * by the runtime's rules (manifest.js manifestProblems: the engine checks them again before it runs a program). A
 * manifest is required whenever the entry has transition programs. Throws with every mismatch.
 */
function checkManifest(e, where) {
  const problems = manifestProblems(e.manifest, e.description, e.script, e.transitions ?? {});
  if (problems.length) {
    throw new Error(`${where}: the transition programs do not match their manifest (ADR-0020 D8): ${problems.join('; ')}: a stale or`
      + ' crossed bundle');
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
    checkManifest(e, `${where}: ${t}`);
    byTitle.set(t, { description, script: e.script, built: e.built });
  });
  return byTitle;
}

export { snapshotOutputs, outputName } from './snapshot.js';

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
  // #254 C172: no two files that are one name (as the writer and a file system that ignores case or normalisation see
  // them): the second would be checked under the first's name and could be served under its own.
  const byName = new Map();
  for (const n of files.keys()) {
    const k = portableName(n);
    if (byName.has(k)) {
      throw new Error(`${byName.get(k)} and ${n} are one output name (as a file system that ignores case or Unicode`
        + ' normalisation sees them): a stale or crossed output');
    }
    byName.set(k, n);
  }
  const get = (name) => files.get(byName.get(portableName(name)));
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
  checkLock(json('joust.lock.json', 'the build\'s lock'), byTitle, validators, claimed, get);
  if (network !== undefined) {
    const record = byName.get(portableName(`deployments.${network}.json`));
    if (record) {
      const problems = deploymentProblems(json(record, 'the active deployment record'), byTitle, network);
      if (problems.length) {
        throw new Error(`${record} is not a deployment of this build: ${problems.join('; ')}. Redeploy (joust deploy --network`
          + ` ${network}); the earlier records stay under "superseded"`);
      }
    }
  }
}

/**
 * #254 C159, C175: the build's lock (joust.lock.json, written last by the same build) agrees with its outputs: the same
 * contracts, each with the script hash of its script (a contract without @Params) or none (a parameterised one) and the
 * same on-chain build record (none for JuLC); the same plain validators (validators.json), each with its purpose and
 * script hash; and exactly the flat outputs claimed above, each with its bytes' sha256. Throws.
 */
function checkLock(lock, byTitle, validators, claimed, get) {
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
    if (entry.description?.['x-joust']?.params !== undefined) {
      if (l.scriptHash !== '' && l.scriptHash !== undefined && l.scriptHash !== null) {
        throw new Error(`joust.lock.json names a script hash for ${t}, which takes @Params (its hash is its deployment's): not one build`);
      }
    } else if (l.scriptHash !== unappliedHash(entry.script)) {
      throw new Error(`joust.lock.json names ${t}'s script ${JSON.stringify(l.scriptHash ?? null)}, contracts.json holds another: not`
        + ' one build');
    }
    const record = isObject(entry.built) ? entry.built.onchain : undefined;
    if (JSON.stringify(l.onchain ?? null) !== JSON.stringify(record ?? null)) {
      throw new Error(`joust.lock.json and contracts.json name different on-chain builds of ${t}: not one build`);
    }
  }
  // The plain validators, as build.js records them.
  const want = Object.fromEntries(validators.map((v) => [`${v.package}.${v.name}`, { purpose: v.purpose, scriptHash: v.scriptHash }]));
  // As JSON (the lock is JSON text): each name with its members, in order.
  const sortedJson = (o) => {
    const j = JSON.parse(JSON.stringify(o));
    return JSON.stringify(Object.keys(j).sort().map((k) => [k, Object.entries(j[k] ?? {}).sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))]));
  };
  if (lock.validators !== undefined && !isObject(lock.validators)) throw new Error('joust.lock.json: its validators are not an object');
  if (sortedJson(lock.validators ?? {}) !== sortedJson(want)) {
    throw new Error('joust.lock.json and validators.json name different validators: not one build');
  }
  // Exactly the claimed flat outputs, each with its bytes.
  const flat = [...claimed.values()].filter((name) => FLAT.test(name) && !/^(contracts|validators)\.json$|^joust\.lock\.json$/.test(name));
  const recorded = new Map(Object.keys(lock.outputs).map((n) => [portableName(n), n]));
  const expected = new Set(flat.map(portableName));
  for (const [k, n] of recorded) {
    if (!expected.has(k)) throw new Error(`joust.lock.json records the output ${n}, which this build does not write: not one build`);
  }
  for (const name of flat) {
    const at = recorded.get(portableName(name));
    const bytes = get(name);
    if (at === undefined || !bytes || lock.outputs[at] !== sha256(bytes)) {
      throw new Error(`${name} is not the file joust.lock.json records for this build: a stale or crossed output`);
    }
  }
}

/**
 * #254 C160, C173: why a deployment record (deployments.<network>.json, parsed) is not of the checked bundle
 * {@code byTitle}: it must be the selected network's (its "network"), and each active record must be of a contract the
 * bundle holds, deployed from its script: by the digest of the script before parameters, whenever the record names one
 * (required for a contract with @Params), and, for a contract without @Params, by its policy (its unapplied script's
 * hash, as JoustContract checks it), each checked on its own. Superseded records are history and are not checked.
 * Returns the problems (none: an empty list).
 */
export function deploymentProblems(recorded, byTitle, network) {
  const problems = [];
  const records = recorded && typeof recorded === 'object' ? recorded.contracts ?? {} : null;
  if (!records || typeof records !== 'object' || Array.isArray(records)) return ['it has no "contracts" object'];
  if (network !== undefined && recorded.network !== network) {
    problems.push(`it records a deployment on ${JSON.stringify(recorded.network ?? null)}, not ${network}`);
  }
  for (const [t, d] of Object.entries(records)) {
    const entry = byTitle.get(t);
    if (!entry) {
      problems.push(`${t} is not a contract of this build`);
      continue;
    }
    const params = entry.description?.['x-joust']?.params !== undefined;
    if (d?.scriptDigest !== undefined && d?.scriptDigest !== null) {
      if (d.scriptDigest !== scriptDigest(entry.script)) problems.push(`${t} was deployed from another script`);
    } else if (params) {
      problems.push(`${t}'s record names no script digest to check`);
    }
    if (!params) {
      if (typeof d?.policy !== 'string') problems.push(`${t}'s record names no policy to check`);
      else if (d.policy !== unappliedHash(entry.script)) problems.push(`${t} was deployed at another script (${d.policy})`);
    }
  }
  return problems;
}
