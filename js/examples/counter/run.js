import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { offline } from '@julclang/joust/test';
import { exercise } from './build/client.js';

for (const lang of ['java', 'jsc']) {
  const { Counter } = await import(`./build/${lang}/Counter.js`);
  const contracts = JSON.parse(readFileSync(`build/${lang}/contracts.json`, 'utf8'));
  const net = await offline({ contracts });
  const owner = await net.wallet(100);
  const visitor = await net.wallet(100);
  await exercise(Counter, await net.options('app.Counter', owner), owner, visitor);
  assert.ok(net.ledger.attacks().length > 0);
  assert.deepEqual(net.ledger.acceptedAttacks(), []);
  console.log(`${lang} passed (0 → 7 → 0 → closed)`);
}
