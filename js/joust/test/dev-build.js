// The builds dev-stage.test.js and dev-vite.test.js stage: contracts.json's scripts, a real description under another
// title, and a build directory written as build.js writes it.
import assert from 'node:assert/strict';
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { artifactWriter } from '../src/artifacts.js';
import { generate } from '@julclang/state-client/codegen';
import { unappliedHash } from '../src/pairing.js';

// Scripts as contracts.json holds them (the CBOR byte string of a program's CBOR).
export const scriptOf = (inner) => (0x40 + inner.length / 2).toString(16) + inner;
export const AA = scriptOf('01020304'), BB = scriptOf('05060708');

// A real description (the market example's) under another title: the snapshot regenerates each client from it (#254 C158).
const MARKET = JSON.parse(readFileSync(new URL('../../state-client/test/fixtures/market.description.json', import.meta.url), 'utf8'));
export function described(title, onchain) {
  const d = structuredClone(MARKET);
  d.preamble.title = title;
  d['x-joust'].contract = title.split('.').pop();
  d['x-joust'].package = title.slice(0, title.lastIndexOf('.'));
  if (onchain) d['x-joust'].onchain = onchain;
  return JSON.stringify(d);
}

/**
 * Writes a build into {@code dir} as build.js does: each contract's flat artifacts (its description, script and client,
 * or {@code flat}'s replacements), the bundle, the validator list and the lock (its outputs and contracts).
 */
export function writeBuild(dir, contracts, validators = [], flat = {}) {
  const files = artifactWriter(dir, assert.fail);
  for (const c of contracts) {
    const d = JSON.parse(c.description);
    const name = d['x-joust'].contract;
    const { js, dts } = generate(d);
    files.write(name + '.plutus', flat.script ?? c.script);
    files.write(name + '.json', flat.description ?? c.description);
    files.write(name + '.js', js);
    files.write(name + '.d.ts', dts);
  }
  for (const v of validators) files.write(v.name + '.plutus', v.script);
  writeFileSync(join(dir, 'contracts.json'), JSON.stringify(contracts));
  writeFileSync(join(dir, 'validators.json'), JSON.stringify(validators));
  writeFileSync(join(dir, 'joust.lock.json'), JSON.stringify({ outputs: files.finish(), contracts: Object.fromEntries(contracts.map((c) =>
    [JSON.parse(c.description).preamble.title, { scriptHash: JSON.parse(c.description)['x-joust'].params ? '' : unappliedHash(c.script),
      ...(c.built?.onchain ? { onchain: c.built.onchain } : {}) }])),
    ...(validators.length ? { validators: Object.fromEntries(validators.map((v) => [`${v.package}.${v.name}`,
      { purpose: v.purpose, scriptHash: v.scriptHash }])) } : {}) }));
}
