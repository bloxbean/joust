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
 * Checks a contract bundle (contracts.json's entries: { description (JSON text), script }): each entry's pair. Returns
 * the entries' descriptions by title. Throws on the first entry that is not one build.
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
    if (!description) throw new Error(`${where}: entry ${i} has no description`);
    const t = title(description, `entry ${i}`);
    checkPair(description, e.script, `${where}: ${t}`);
    byTitle.set(t, { description, script: e.script });
  });
  return byTitle;
}

/**
 * Checks a build's top-level outputs ({@code files}: name -> Buffer), as the dev server snapshots them: contracts.json's
 * entries, and each flat contract artifact against them. A <Name>.json description with x-joust must be one of the
 * bundle's descriptions (the same JSON), and its <Name>.plutus that entry's script; so a crossed or stale pair is refused
 * even when the bundle is sound. Throws.
 */
export function checkOutputs(files) {
  const bundle = files.get('contracts.json');
  if (!bundle) throw new Error('the build wrote no contracts.json');
  const byTitle = checkBundle(JSON.parse(bundle.toString('utf8')));
  for (const [name, bytes] of files) {
    if (!name.endsWith('.json') || name === 'contracts.json' || name === 'validators.json' || name === 'joust.lock.json'
      || /^deployments\..+\.json$/.test(name)) continue;
    let d;
    try {
      d = JSON.parse(bytes.toString('utf8'));
    } catch {
      continue;
    }
    if (!d || typeof d !== 'object' || !d['x-joust']) continue;
    const entry = byTitle.get(title(d, name));
    if (!entry || JSON.stringify(entry.description) !== JSON.stringify(d)) {
      throw new Error(`${name} is not the description contracts.json holds for ${title(d, name)}: a stale or crossed output`);
    }
    const plutus = files.get(name.replace(/\.json$/, '.plutus'));
    if (plutus && plutus.toString('utf8').trim() !== entry.script) {
      throw new Error(`${name.replace(/\.json$/, '.plutus')} is not the script contracts.json holds for ${title(d, name)}: a stale or crossed output`);
    }
    checkPair(d, entry.script, name);
  }
}
