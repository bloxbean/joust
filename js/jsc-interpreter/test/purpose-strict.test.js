// M3c (ADR-0010 D1, D2; ADR-0011 D4; K2, K39, K48): both IR readers refuse a program with script purposes or migration
// outside the checker's shapes, each mutant with the fragment the Java reader's message shares (JscV2M3cIrStrictTest
// reads the same list, test/mutants/purpose-mutants.json); the unmutated programs load.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { load } from '../src/interpreter.js';
import { Rec, Refused } from '../src/values.js';

const read = (n) => readFileSync(new URL(`./mutants/${n}`, import.meta.url), 'utf8');

test('the reader refuses every purpose and migration mutant (shared with the Java reader)', () => {
  const list = JSON.parse(read('purpose-mutants.json'));
  assert.ok(list.length >= 30, `${list.length} mutants`);
  for (const { file, message } of list) {
    assert.throws(() => load(read(file)), (e) => e.message.includes(message), `${file}: refused, mentioning '${message}'`);
  }
  // Review C8 (r3): the imported-library mutants' control (the library fn's result true) loads.
  assert.doesNotThrow(() => load(read('purpose-library-control.json')), 'the library control');
  for (const f of ['StakedVault', 'CounterV1', 'CounterV2']) {
    assert.doesNotThrow(() => load(readFileSync(new URL(`./fixtures/${f}.ir.json`, import.meta.url), 'utf8')), f);
  }
});

// Review r1 on #239 (W2, C1): StakedVault's collect sending Value.lovelace(amount) + Value.asset(#"", #01, 1) (hand-built
// IR, shared with JscV2WithoutLovelaceTest: the checker allows only Value.lovelace(n) there). Its lovelace totals the
// amount, but (empty, #01) is not lovelace (§1.3), so the withdrawal is refused, as the validator's value equality refuses
// it. The unmutated program allocates the amount.
test('a withdraw send holding an empty-policy token is refused (purpose:withdraw)', () => {
  const gov = new Uint8Array(28); gov[0] = 7;
  const params = new Rec('Config', [[gov], 1n, new Uint8Array(28), gov, 10n]);
  const tx = { caller: gov, received: 0n, balance: 0n, validFrom: 1500n, validTo: 2000n };
  const control = load(readFileSync(new URL('./fixtures/StakedVault.ir.json', import.meta.url), 'utf8')).withParams(params);
  const sent = control.call('collect', null, [10n], tx).sends;
  assert.equal(sent.length, 1);
  assert.deepEqual(sent[0].value.entries, [['', '', 10n]]);
  const mutant = load(read('withdraw-send-empty-policy-token.json')).withParams(params);
  assert.deepEqual(mutant.transition('collect', null, [10n], tx).sends[0].value.entries, [['', '', 10n], ['', '01', 1n]]);
  assert.throws(() => mutant.call('collect', null, [10n], tx), (e) => e instanceof Refused && e.refusal === 'purpose:withdraw');
});
