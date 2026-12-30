import { lstatSync, readFileSync, unlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { sha256 } from './abi.js';

// The npm build publishes flat client and script paths. Preflight them as a set before accepting
// any manifest or writing any output. Keep builds portable across case-sensitive and insensitive filesystems.
export const portableName = (name) => name.normalize('NFC').toLowerCase();

/**
 * The base names a build gives its flat outputs (<Name>.js, .d.ts, .json, .plutus): a contract's or validator's simple
 * name: letters, digits and marks of any script, currency symbols ('$') and connector punctuation ('_'), as in Java
 * identifiers. One rule for the writer and every checker (pairing.js; #254 C163).
 */
export const FLAT_NAME = /^[\p{L}\p{N}\p{M}\p{Sc}\p{Pc}]+$/u;

export function outputCollision(contracts, validators = []) {
  const names = new Map([['contracts.json', 'the contract bundle'], ['validators.json', 'the validator list']]);
  function claim(item, suffixes) {
    const owner = item.packageName + '.' + item.name;
    for (const suffix of suffixes) {
      const path = item.name + suffix;
      const key = portableName(path);
      const previous = names.get(key);
      if (previous) return `${previous} and ${owner} both write ${path}. Choose distinct names for generated files.`;
      names.set(key, owner);
    }
  }
  for (const contract of contracts) {
    const error = claim(contract, ['.js', '.d.ts', '.json', '.plutus']);
    if (error) return error;
  }
  for (const validator of validators) {
    const error = claim(validator, ['.plutus']);
    if (error) return error;
  }
}

// ADR-0015 I7: remember the exact bytes of the flat outputs this build owns. Older locks have
// no inventory, so keep their files. Never infer ownership from a file extension alone.
export function artifactWriter(dir, log) {
  const outputs = {};
  function write(name, text) {
    const flat = /^(.+?)\.(?:js|d\.ts|json|plutus)$/u.exec(name);
    if (!flat || !FLAT_NAME.test(flat[1])) throw new Error(`${name} is not a flat output name (letters, digits, marks, currency symbols and connector punctuation)`);
    writeFileSync(join(dir, name), text);
    outputs[name] = sha256(text);
  }

  return { write, finish: () => pruneOutputs(dir, outputs, log) };
}

export function pruneOutputs(dir, outputs, log, remove = unlinkSync) {
  const lock = join(dir, 'joust.lock.json');
  let previous;
  try {
    if (!lstatSync(lock).isFile()) return outputs;
    previous = JSON.parse(readFileSync(lock, 'utf8'))?.outputs;
  } catch (e) {
    if (e.code !== 'ENOENT') log(`warning: cannot read ${lock}, keeping previous outputs (${e.message})`);
    return outputs;
  }
  if (!previous || typeof previous !== 'object' || Array.isArray(previous)) return outputs;
  // A case-only rename can still refer to the file just written on macOS or Windows.
  const current = new Map(Object.keys(outputs).map((name) => [portableName(name), name]));
  for (const [name, digest] of Object.entries(previous)) {
    if (Object.hasOwn(outputs, name)) continue;
    const flat = /^(.+?)\.(?:js|d\.ts|json|plutus)$/u.exec(name);
    if (!flat || !FLAT_NAME.test(flat[1])
      || /^(contracts|validators)\.json$/i.test(name) || !/^[a-f0-9]{64}$/.test(digest)) continue;
    const file = join(dir, name);
    const st = lstatSync(file, { throwIfNoEntry: false });
    if (!st) continue;
    const renamed = current.get(portableName(name));
    if (renamed) {
      const replacement = lstatSync(join(dir, renamed));
      if (st.dev === replacement.dev && st.ino === replacement.ino) continue;
    }
    if (!st.isFile() || sha256(readFileSync(file)) !== digest) {
      log(`warning: keeping modified output ${file}`);
      continue;
    }
    remove(file);
  }
  return outputs;
}
