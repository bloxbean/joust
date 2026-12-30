// #254 C174: a contract's program manifest (ADR-0020 D8), checked before a page gets the build. The rules, the order and
// the messages are the runtime's (julc-state-runtime ProgramManifest.problems and CanonicalJson), which the engine applies
// again before it runs any program; checking them here means a stale or crossed manifest is refused when the build is
// published, not when a page first prepares a call. One check is the runtime's alone, by necessity: the manifest's JuLC
// version against the JuLC of the engine that evaluates the programs (a page's or a service's, which a build cannot
// know). It is a check of the engine, not of the build's consistency, and the engine still makes it before any program
// runs.

import { blake2b256Hex } from '@julclang/state-client';
import { scan } from './host/frames.js';

export const VERSION = 2;
export const TARGET = 'plutus-v3-pv11-uplc-1.1.0';
export const PROFILE = 'pv11-compact-preview2';
export const HASH = 'blake2b-256';
export const INPUTS = ['target', 'shared', 'args', 'ctx'];
export const MERKLE_MAPS = 'org.julclang.state.api.MerkleMaps';
export const REQUIRE = 'org.julclang.state.api.Require';
export const SUBSTITUTABLE = [MERKLE_MAPS, REQUIRE];
const MEMBERS = ['compiler', 'contract', 'description', 'hash', 'inputs', 'julc', 'libraries', 'manifest', 'programs', 'script',
  'substituted'];
const COMPILER = ['costProfile', 'disabledRules', 'profile', 'sourceMaps', 'target'];
const HEX64 = /^[0-9a-f]{64}$/;
const LIBRARY = /^[A-Za-z_$][A-Za-z0-9_$]*(\.[A-Za-z_$][A-Za-z0-9_$]*)*$/;
const MAX = 9007199254740991;

/** A JSON text that has no canonical form (CanonicalJson.NotCanonicalizable). */
export class NotCanonicalizable extends Error {}

/**
 * The canonical form of a JSON text (CanonicalJson.text): RFC 8785 restricted to what a description holds. Members
 * sorted by their names' UTF-16 code units, no whitespace, strings escaped as JCS escapes them, integers in decimal.
 * Refused: duplicate member names, numbers that are not integers or lie beyond ±(2^53 - 1), text that is not well-formed
 * UTF-16, and anything that is not one JSON value.
 */
export function canonicalJson(text) {
  if (typeof text !== 'string') throw new NotCanonicalizable('no JSON text');
  if (!text.trim()) throw new NotCanonicalizable('no JSON value');
  try {
    scan(text);
  } catch (e) {
    throw new NotCanonicalizable(`not JSON: ${e.message}`);
  }
  let value;
  try {
    value = JSON.parse(text, (key, v, context) => {
      if (!key.isWellFormed()) throw new NotCanonicalizable('not well-formed Unicode (an unpaired surrogate)');
      if (typeof v === 'string' && !v.isWellFormed()) throw new NotCanonicalizable('not well-formed Unicode (an unpaired surrogate)');
      if (typeof v === 'number') {
        if (!/^-?\d+$/.test(context.source)) throw new NotCanonicalizable(`a number that is not an integer: ${context.source}`);
        if (Math.abs(Number(context.source)) > MAX || !Number.isSafeInteger(v)) {
          throw new NotCanonicalizable(`an integer beyond 2^53 - 1: ${context.source.replace(/^-0+(?=\d)/, '-').replace(/^0+(?=\d)/, '')}`);
        }
      }
      return v;
    });
  } catch (e) {
    if (e instanceof NotCanonicalizable) throw e;
    throw new NotCanonicalizable(`not JSON: ${e.message}`);
  }
  return write(value);
}

function write(v) {
  if (v === null) return 'null';
  if (Array.isArray(v)) return `[${v.map(write).join(',')}]`;
  if (typeof v === 'object') {
    // The default sort compares UTF-16 code units, as String.compareTo (JCS) does.
    return `{${Object.keys(v).sort().map((k) => `${JSON.stringify(k)}:${write(v[k])}`).join(',')}}`;
  }
  // JSON.stringify escapes strings exactly as JCS does (\" \\ \b \f \n \r \t, other controls as \u00xx in lowercase);
  // integers are written in decimal (-0 as 0), booleans as words.
  return JSON.stringify(v);
}

/** Blake2b-256 of a text's UTF-8 bytes, lowercase hex. */
const hashText = (text) => blake2b256Hex(Buffer.from(text, 'utf8').toString('hex'));

/** The hash of a description: of its canonical JSON (ProgramManifest.descriptionHash). */
export function descriptionHash(description) {
  return hashText(canonicalJson(description));
}

const isObject = (x) => typeof x === 'object' && x !== null && !Array.isArray(x);
const isString = (x) => typeof x === 'string';
const sorted = (xs) => [...xs].sort();
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
const show = (x) => (x === undefined ? '' : JSON.stringify(x));
/** A Java TreeSet's toString: [a, b]. */
const set = (xs) => `[${sorted(new Set(xs)).join(', ')}]`;
/** Jackson's asText() of a node: a string's text, a number's or boolean's, else "". */
const text = (x) => (isString(x) ? x : typeof x === 'number' || typeof x === 'boolean' ? String(x) : '');

/**
 * Every mismatch between {@code manifest} (the parsed manifest, null or undefined when the entry has none) and what the
 * bundle gives with it (ProgramManifest.problems): {@code description} (its JSON text), {@code script} (the unapplied
 * script's CBOR hex) and {@code programs} (transition -> program CBOR hex). Empty: the programs may run. A contract with
 * neither programs nor a manifest passes.
 */
export function manifestProblems(manifest, description, script, programs = {}) {
  const out = [];
  const given = Object.keys(isObject(programs) ? programs : {});
  if (manifest === undefined || manifest === null) {
    if (!given.length) return out;   // nothing to run (joust.transitions=false)
    out.push('no program manifest');
    return out;
  }
  let d;
  try {
    d = JSON.parse(description);
  } catch {
    out.push('the description is not JSON');
    return out;
  }
  const m = manifest;
  if (!isObject(m) || !Number.isInteger(m.manifest) || m.manifest !== VERSION) {
    out.push(`manifest version ${isObject(m) ? show(m.manifest) : 'none'} (this engine reads version ${VERSION})`);
    return out;
  }
  if (!form(m, out)) return out;
  const t = text(d?.preamble?.title);
  if (m.contract !== t) out.push(`the manifest is ${m.contract}'s, not ${t}'s`);
  // (The JuLC version: the evaluating engine's own check; see above.)
  const o = m.compiler;
  if (o.target !== TARGET) out.push(`compiler target ${o.target}, not ${TARGET}`);
  if (o.profile !== PROFILE) out.push(`optimisation profile ${o.profile}, not ${PROFILE}`);
  if (o.costProfile !== null) out.push(`an optimisation cost profile (${show(o.costProfile)}); the engine's programs have none`);
  if (o.sourceMaps) out.push('source-mapped programs (diagnostic artifacts are never evaluated)');
  if (o.disabledRules.length) out.push(`optimisation rules disabled: ${show(o.disabledRules)}`);
  if (!same(m.inputs, INPUTS)) out.push(`program inputs ${show(m.inputs)}, not [${INPUTS.join(', ')}]`);
  if (!isString(script) || !/^(?:[0-9a-f]{2})*$/i.test(script) || m.script !== blake2b256Hex(script.toLowerCase())) {
    out.push('the programs were compiled for another validator script');
  }
  try {
    if (m.description !== descriptionHash(description)) out.push('the programs were compiled with another description');
  } catch (e) {
    if (!(e instanceof NotCanonicalizable)) throw e;
    out.push(`the description has no canonical form: ${e.message}`);
  }

  // Substitutions: allowlisted, among the libraries, and complete (a program that uses Require has the tagged one).
  const libraries = new Set(Object.keys(m.libraries));
  const substituted = new Set(m.substituted);
  for (const s of sorted(substituted)) {
    if (!SUBSTITUTABLE.includes(s)) out.push(`a substituted library that may not be: ${s}`);
    else if (!libraries.has(s)) out.push(`substituted ${s} is not among the libraries`);
  }
  for (const s of SUBSTITUTABLE) {
    if (libraries.has(s) && !substituted.has(s)) out.push(`${s} compiled from its on-chain source, not the programs' variant`);
  }

  // Programs: exactly the given ones, each by hash, each with the description's argument layout.
  const recorded = Object.keys(m.programs);
  if (set(recorded) !== set(given)) out.push(`programs ${set(given)} given, ${set(recorded)} in the manifest`);
  let layout;
  try {
    layout = layouts(d);
  } catch (e) {
    out.push(e.message);
    return out;
  }
  for (const name of sorted(given)) {
    const p = m.programs[name];
    if (!Object.prototype.hasOwnProperty.call(m.programs, name)) continue;
    const program = programs[name];
    if (!isString(program) || !/^(?:[0-9a-f]{2})*$/i.test(program) || p.hash !== blake2b256Hex(program.toLowerCase())) {
      out.push(`program ${name} is not the manifest's`);
    }
    const want = layout.get(name);
    if (want === undefined) out.push(`program ${name}: the description declares no such transition`);
    else if (!same(p.args, want)) out.push(`program ${name} takes ${show(p.args)}, the description says ${show(want)}`);
  }
  return out;
}

/** The manifest's form (ProgramManifest.form): exactly its members, each of its type, every hash 64 lowercase hex digits. */
function form(m, out) {
  const before = out.length;
  const names = Object.keys(m);
  if (set(names) !== set(MEMBERS)) out.push(`manifest members ${set(names)}, not ${set(MEMBERS)}`);
  for (const k of ['contract', 'julc', 'hash', 'script', 'description']) {
    if (!isString(m[k])) out.push(`manifest member ${k} is not a string`);
  }
  if (text(m.hash) !== HASH) out.push(`hash ${text(m.hash)}, not ${HASH}`);
  for (const k of ['script', 'description']) {
    if (!HEX64.test(text(m[k]))) out.push(`manifest member ${k} is not a ${HASH} hash`);
  }
  const o = m.compiler;
  const cn = isObject(o) ? Object.keys(o) : [];
  if (!isObject(o) || set(cn) !== set(COMPILER)) out.push(`compiler members ${set(cn)}, not ${set(COMPILER)}`);
  if (!Array.isArray(o?.disabledRules)) out.push('compiler.disabledRules is not an array');
  else if (o.disabledRules.some((x) => !isString(x))) out.push('compiler.disabledRules holds a non-string');
  for (const k of ['target', 'profile']) {
    if (!isString(o?.[k])) out.push(`compiler.${k} is not a string`);
  }
  if (typeof o?.sourceMaps !== 'boolean') out.push('compiler.sourceMaps is not a boolean');
  if (o?.costProfile !== null && !isString(o?.costProfile)) out.push('compiler.costProfile is neither null nor a string');
  if (!Array.isArray(m.inputs)) out.push('inputs is not an array');
  if (!Number.isInteger(m.manifest)) out.push('manifest member manifest is not an integer');
  if (!isObject(m.libraries)) out.push('libraries is not an object');
  else {
    for (const [k, v] of Object.entries(m.libraries)) {
      if (!LIBRARY.test(k)) out.push(`library name ${k}`);
      if (!isString(v) || !HEX64.test(v)) out.push(`library ${k}'s hash is not a ${HASH} hash`);
    }
  }
  if (!Array.isArray(m.substituted)) out.push('substituted is not an array');
  else if (m.substituted.some((x) => !isString(x))) out.push('substituted holds a non-string');
  if (!isObject(m.programs)) out.push('programs is not an object');
  else {
    for (const [k, p] of Object.entries(m.programs)) {
      const pn = isObject(p) ? Object.keys(p) : [];
      if (!isObject(p) || set(pn) !== '[args, hash]') out.push(`program ${k} has members ${set(pn)}, not [args, hash]`);
      if (!HEX64.test(text(p?.hash))) out.push(`program ${k}'s hash is not a ${HASH} hash`);
      if (!Array.isArray(p?.args)) out.push(`program ${k}'s args is not an array`);
      else if (p.args.some((a) => !isString(a))) out.push(`program ${k}'s args hold a non-string`);
    }
  }
  return out.length === before;
}

/**
 * Each transition's transitionArgs, from the description's recipes (ProgramManifest.layouts). A transition several
 * recipes name must have one layout.
 */
export function layouts(description) {
  const out = new Map();
  const x = description?.['x-joust'] ?? {};
  const list = (v) => (Array.isArray(v) ? v : isObject(v) ? Object.values(v) : []);
  const metas = [...list(x.creations), ...list(x.actions), ...list(x.intents?.calls), ...list(x.purposes)];
  for (const meta of metas) {
    const r = meta?.recipe;
    if (!isObject(r) || !('transition' in r) || !('transitionArgs' in r)) continue;
    const name = text(r.transition);
    const before = out.get(name);
    out.set(name, r.transitionArgs);
    if (before !== undefined && !same(before, r.transitionArgs)) {
      throw new Error(`transition ${name} has two argument layouts in the description`);
    }
  }
  return out;
}
