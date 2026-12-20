# examples/dsl-aiken: the M1 contracts on the Aiken backend (ADR-0026 D10)

This module builds eight `.jsc` contracts of `examples/dsl` with the optional Aiken on-chain backend: Counter2, Pledges,
Vectors, Vault, Escrow, Oracle, Guards and Branches. It then runs the existing scenarios against both validators. The
`.jsc` files and their ABI manifests are synced from `examples/dsl` at build time (`syncJsc`), never copied into this
module. The two modules never share a class path, because their validators would share script resource names.

StdMath is an M1 contract too, but it moves to a later milestone (ADR-0026 §8): it calls `std/math`'s `expMod`, which
the Aiken backend refuses because Aiken v1.1.23 has no builtin for it (julc-state-aiken's README). I5's half "with
`@Params`" is covered by the processor's tests (#230): every M1 contract here is unparameterised.

`src/probe/jsc` holds a test-only contract, `Probe`, never deployed. Each of its calls decides one check that no M1
example decides alone (a call that is not payable but received lovelace, a balance other than the instance's, a
window wider than the maximum, a state over the datum limit, an action that spends the deposit, two payouts to one key,
funds left unallocated, the `before` modifier, bounds of another shape). It is built with the Aiken backend in `main`
and with JuLC in the `probe` source set, which is its JuLC leg.

```bash
./gradlew :examples:dsl-aiken:test -Pjoust.aiken.required=true   # fail, rather than skip, without the pinned compiler
./gradlew :examples:dsl-aiken:test -PaikenMutants=false           # leave the mutation run out
./gradlew :examples:dsl-aiken:test -Pjoust.traces -Pjoust.aiken.required=true   # both validators traced: refusal traces (I8)
./gradlew :julc-state-toolchain:aikenLegTest -Pjoust.aiken.required=true        # the four-way vectors on the Aiken validators
./gradlew :examples:dsl-aiken:test -PdevnetOnly                   # the DevKit tests (Yaci DevKit up)
# after a deliberate generator, support-library, stdlib or pin change: one silent run rewrites both levels of the fixture
./gradlew :examples:dsl-aiken:test --tests '*AikenHashFixtureTest*' -Pjoust.aiken.required=true -Djoust.aiken.writeFixtures=true
```

The compiler is Aiken v1.1.23. The build looks for it, in order, in `-Pjoust.aiken=<path>`, `JOUST_AIKEN`, `aiken` on
`PATH`, and aikup's `~/.aiken/bin/aiken`. Without it the module's tasks are disabled with a `[aiken] ... SKIPPED`
notice, so the default build stays green. `gradle/joust-aiken.gradle` wires the backend for this build's own modules;
it is the same wiring as the plugin's `joust { onchain = 'aiken' }`. It does not apply the plugin, because the plugin is
a module of this build (applying it would need an included build or a published plugin). Instead the two share the
version grammar (`aiken v1.1.23` or `+<commit>`), a bounded `--version` probe (`ValueSource`), the binary as a
compileJava input, and the emptying of the work directory without following links. The plugin's `JoustAikenScriptTest`
runs the script under TestKit with the configuration cache.

## What runs

| Test | What it checks |
|---|---|
| `Dsl2AikenTest`, `GuardsAikenTest`, `VaultAikenTest`, `EscrowAikenTest`, `*DescriptionAikenTest` | The scenario tests of `examples/dsl`, `examples/vault` and `examples/escrow`, copied at build time (`copyScenarios`). `StateHarness.of` becomes `AikenLegs.of`. |
| `M1VectorsAikenTest` | The toolchain's four-way vectors (Vectors, Branches) and Oracle's and Guards' calls, as transactions, each under the attack suite. |
| `M1RefusalsAikenTest` | Transactions that a validator missing one check would accept: a token of the wrong kind, an oversized initial datum, a burn redeemer that mints, every require. |
| `ProbeAikenTest` | The `Probe` calls above: each refused transaction is one the method itself accepts, so only the validator's check refuses it. |
| `AikenParityTest` | I6 (descriptions, clients, generated Java and message maps equal, except the backend field and the marker), I1 (wire shapes), I5 (one script, the blueprint's), I4 (two fresh offline builds give the same hashes as the build records), and the verdict summary. |
| `AikenHashFixtureTest` | I4's pin: every contract's script hash, at `silent` and at `compact`, equals `fixtures/aiken/m1.json`; the run's own level is also checked against its build records. |
| `AikenMutationTest` | I7: each validator check (switched off where it is computed), each check inside the support library (every conjunct and `&&` operand, each refusal guard of every function a contract calls, including the `.jsc` adapters in `bytes`, `math`, `list`, `crypto` and `time`, and rewrites that move each boundary by one) and each transition require is switched off in turn. A mutant is killed only by a run in which the two validators disagree on its contract's ledger-ordered context; a run that fails otherwise, evaluates nothing, or meets a context that evaluates otherwise out of ledger order without such a disagreement, fails the test. A killed mutant's out-of-order contexts that it evaluates otherwise as built are listed (the mutant's own difference, on contexts no ledger admits); the unmutated validators may have none. Every mutant must be killed or justified as equivalent. |
| `AikenDevnetTest`, `VaultDevnetAikenTest`, `EscrowDevnetAikenTest` | The Aiken scripts on Yaci DevKit, through the generated clients. The policy ids are the Aiken scripts' hashes. |

`AikenLegs` makes every evaluation run on both validators. The testkit's harness evaluates the Aiken script, and an
observer (`StateHarness.observer`) evaluates `examples/dsl`'s JuLC script on the same transaction. Both contexts are in
ledger order (`ScriptContexts.ledgerOrdered`: a test that built a value out of order is evaluated again in order), and
the JuLC one is retargeted only where the ledger puts the script's own hash (`ScriptContexts.retarget`: policy ids,
script credentials, purposes), never in a redeemer or a datum. Retargeting refuses what it cannot do faithfully: a map
holding both hashes, and the script's hash in a certificate, a vote, a proposal or their purposes (M1's contracts have
none; ADR-0026 M3 brings them). The two verdicts must be equal. When both sides are traced, every refusal must be
traced on both, with the same check or `require` key, and with the key the JVM refused with where the test states it
(a builtin failure on the JVM, such as a zero divisor, must be untraced on both). A `require` or `pay` key is tied to
its `.jsc` site through the message map: it must be a site of the method the redeemer calls.

Outside this module, `:julc-state-toolchain:aikenLegTest` runs the M1 contracts' four- and five-way tests with the Aiken
validator evaluated on every context the JuLC validator evaluates, and the plugin's `AikenConsumerTest` builds
Counter2.jsc through `joust { onchain = 'aiken' }` and checks its hash against `fixtures/aiken/m1.json`. CI runs all of
it in the `aiken` job (`.github/ci/check-aiken-parity.py` checks that it ran and prints the leg count), and the DevKit
tests in a DevKit shard.

## Results (2026-12-20, emitter #229 r5, processor #230 r4 with the evaluation-order fix and the ledger-data reads of #227 (5b603799), review r3 of #234)

- **Verdict equality: 4,760 evaluations, 0 mismatches.** Branches 706, Counter2 96, Escrow 108, Guards 408, Oracle 120,
  Pledges 172, Probe 324, Vault 122, Vectors 2,704. Every contract has accepted and refused transactions. Transactions a
  test built out of ledger order (264) were evaluated again in ledger order, with the same verdict. With
  `-Pjoust.traces` (both validators traced, Aiken at `-t compact`): the same 4,760 evaluations, 0 mismatches. Of 3,891
  refusals, 2,748 were compared by trace class, all equal, 196 of them against the key the JVM refused with, and 225
  `require` or `pay` keys were tied to their one `.jsc` site in the called method (no key repeats within a method), and
  every other traced name is a check of the called arm (read from the traced validator); the other 1,143 are untraced on both legs (a failing `expect` or builtin, which no check names). The mutants give the
  same result on the traced validators.
- **Four-way leg (`aikenLegTest`): 967 contexts, 0 mismatches.** Branches 48, Counter2 22, Escrow 264, Oracle 75,
  Pledges 86, Vault 180, Vectors 292; 25 four-way tests (JscV2FourWayTest 7, JscV2M1cFourWayTest 6,
  JscV2M2cFourWayTest 9, JscV2M1eR2BuildTest 3), none aborted or skipped.
- **Mutants: 316 (181 validator checks, 83 support-library checks, 52 transition requires).** 265 were killed and 51
  survived, all justified as equivalent in `AikenMutationTest.EQUIVALENT`. No run broke, none failed to compile. 17
  adapter checks sit in functions no M1 contract calls (`bytes.take`, `drop`, `as_hash`, the comparisons, `crypto`,
  `list.nth`, `drop`, the ranges, `math.div`, `mod`) and are listed, not run. The equivalent ones:
  - The generated `#pay` requires (19 mutants). `payout.paid` refuses every payout that is not positive.
  - Destroy arms of the M1 contracts, `allocated:in+received` (7 mutants). Each of them pays exactly `ctx.balance`, and
    `context.verify` binds the balance to the input's lovelace and `received` to 0 on a destroy. The check is killed on
    `Probe.split`, which can leave funds unallocated.
  - `mint:CreateInstance datumFits` for the four inits without arguments (4 mutants). Their initial datum is under 50
    bytes. The inits with unbounded arguments (and `Probe.init`) are killed, and so is `datum_fits` at its exact limit
    (`Probe.store`: a 128-byte state accepted, 129 refused).
  - `payout.paid`'s `p.lovelace > 0` and `bytearray.length(p.to) == 28` (2 mutants). The transitions never return a
    payout that is not positive (`pay` skips 0, `#pay` refuses a negative amount). A key is checked to be 28 bytes
    where it enters (`Key` in the redeemer and the datum), and no output on a ledger pays a key hash of another length.
  - `instance.mints_exactly_one` for any quantity (1 mutant): the arm's `unique_output_with` and `exact_value` put
    exactly 1 of the fresh id (blake2b of the spent seed) in one output, and the ledger's balance allows no other mint.
  - Four weakening rewrites of ledger invariants: `instance.id_of` with `quantity >= 1`, `instance.only_burns` with
    `q < 0`, `instance.unique_output_with` with `[output, ..]` and `instance.is_instance_token` with a length of 30 or
    more. They would differ only on a transaction the ledger does not admit: a second instance token, a mint the policy
    did not approve, or an instance name that is not 32 bytes (the policy mints no other).
  - Six refusal guards that only a constructor no ledger builds reaches (6 mutants): those of
    `instance.credential_is` (two: the guard and its condition), `credential_hash_of` and `credential_tag` for a
    credential other than key or script, and `payout.datum_tagged`'s for a datum other than none, hash or inline and
    for a datum hash that is not bytes. JuLC's switch fails on each, and both validators are compared on those
    hand-built contexts in `AikenLedgerValueParityTest` (#230: before and after the paying output, on the own input,
    11 credential and 8 stake shapes on the state address). `tagged_with`'s inline arm is killed on a ledger-legal
    transaction, the payee's change without a datum beside its payout, and each conjunct of `is_state_address` on a
    carrier at a key address with the policy's bytes or at another script's (`ProbeAikenTest`).
  - The credential helpers no M1 validator calls (4 mutants): `is_key_credential`, `is_script_credential`,
    `is_script_address` and `has_no_stake_credential`, shared with M2 and M3. M1 reads credentials through
    `credential_is` and `credential_hash`, and a stake credential through `is_none_data`.
  - `instance.datum_option_ok` taking None as Some (1 mutant). On a ledger the spend datum argument is Some(the inline
    datum) for every UTxO holding a thread token, and a UTxO without one is refused by `id_of` anyway. The argument's
    shapes (Codex's seven rows, Some of data that is not a state) are compared on hand-built contexts in
    `AikenLedgerValueParityTest` and `AikenRedeemerBoundaryTest` (#230).
  - `bytes.byte_at`'s three guards (3 mutants). `builtin.index_bytearray` refuses the same indices; the guards only name
    the refusal, which the traced runs compare.
- **DevKit.** Counter2 (deploy, two increments, reset, close) and Oracle (deploy, post, close) ran through
  `AikenDevnetTest`. Vault and Escrow ran through their examples' own DevKit flows. The node evaluated the Aiken scripts.

### Script sizes (bytes, flat-encoded)

| Contract | JuLC | Aiken | Change |
|---|---:|---:|---:|
| Counter2 | 4,319 | 3,627 | -16.0 % |
| Pledges | 6,562 | 5,372 | -18.1 % |
| Vectors | 6,188 | 5,201 | -16.0 % |
| Vault | 4,936 | 4,291 | -13.1 % |
| Escrow | 4,612 | 3,781 | -18.0 % |
| Oracle | 4,398 | 3,639 | -17.3 % |
| Guards | 3,323 | 2,922 | -12.1 % |
| Branches | 4,993 | 4,452 | -10.8 % |
| **total** | 39,331 | 33,285 | -15.4 % |

Since #230's evaluation-order fix every check of an arm is a binding forced at JuLC's position (so that a traced refusal
names the check JuLC names). That costs size: before it, the Aiken scripts were 32.3 % smaller in total (26,611 bytes).

### Budgets

Each row is a recorded input, measured on the same script context on both validators: the call's first accepted
evaluation in its contract's first scenario class (by test method name, then in the method's own order, so no test order
changes it), or a named input where a call's paths cost very differently (`Walk(0)` and `Walk(40)`: `steps` recurses once
per step). The input column names the test and the first 6 bytes of the SHA-256 of the context's CBOR. The test-only
Probe is left out here (it is in the measurements report).

| Contract | Call | JuLC CPU | Aiken CPU | CPU | JuLC mem | Aiken mem | Mem | Input |
|---|---|---:|---:|---:|---:|---:|---:|---|
| Branches | CreateInstance | 82,772,680 | 80,871,221 | -2.3 % | 247,995 | 205,433 | -17.2 % | M1VectorsAikenTest#branches_elseIfChains · 2756b22cb78d |
| Branches | Grade | 70,888,996 | 69,150,476 | -2.5 % | 200,568 | 162,704 | -18.9 % | M1VectorsAikenTest#branches_elseIfChains · dd27b0badb04 |
| Branches | Power | 73,774,852 | 71,363,066 | -3.3 % | 212,653 | 171,479 | -19.4 % | M1VectorsAikenTest#branches_elseIfChains · a40af659ade4 |
| Branches | Settle | 109,313,237 | 112,825,524 | +3.2 % | 328,521 | 294,940 | -10.2 % | M1VectorsAikenTest#branches_elseIfChains · 45626391e326 |
| Branches | Walk(0) | 71,028,372 | 70,352,006 | -1.0 % | 201,069 | 167,473 | -16.7 % | M1VectorsAikenTest#branches_elseIfChains · a848b3fd5902 |
| Branches | Walk(40) | 126,365,596 | 165,671,734 | +31.1 % | 430,229 | 506,129 | +17.6 % | M1VectorsAikenTest#branches_elseIfChains · 3d6441f5bdd5 |
| Counter2 | BurnInstance | 17,409,960 | 12,827,199 | -26.3 % | 61,488 | 39,362 | -36.0 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 2c9cc80c70c1 |
| Counter2 | Close | 89,890,835 | 101,153,594 | +12.5 % | 289,365 | 281,739 | -2.6 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 8393f21d4993 |
| Counter2 | CreateInstance | 82,788,680 | 81,207,221 | -1.9 % | 248,095 | 207,533 | -16.3 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 3aa1d022d350 |
| Counter2 | Increment | 70,433,724 | 69,615,106 | -1.2 % | 195,229 | 164,063 | -16.0 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · d1886633968b |
| Counter2 | Reset | 71,102,726 | 72,478,541 | +1.9 % | 197,149 | 173,719 | -11.9 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · d3f1a7c8c5ca |
| Escrow | BurnInstance | 17,553,960 | 12,667,199 | -27.8 % | 62,388 | 38,362 | -38.5 % | EscrowAikenTest#refund_bySeller_beforeDeadline · 8faa6477dd32 |
| Escrow | CreateInstance | 99,561,161 | 92,434,993 | -7.2 % | 291,934 | 226,255 | -22.5 % | EscrowAikenTest#open · aaac9a735bc8 |
| Escrow | Refund | 88,388,154 | 99,145,497 | +12.2 % | 284,622 | 275,506 | -3.2 % | EscrowAikenTest#refund_bySeller_beforeDeadline · 41ebc529b52e |
| Escrow | Release | 88,175,821 | 98,873,115 | +12.1 % | 283,621 | 274,604 | -3.2 % | EscrowAikenTest#release_byBuyer_paysTheSeller · 138bc19ad44c |
| Guards | Check | 69,044,463 | 69,699,708 | +0.9 % | 189,335 | 164,438 | -13.1 % | GuardsAikenTest#untakenArmsAndShortCircuits_doNotRun_onTheJvmOrOnChain · e475e846a951 |
| Guards | CreateInstance | 82,772,680 | 80,311,221 | -3.0 % | 247,995 | 201,933 | -18.6 % | M1VectorsAikenTest#guards_untakenArmsAndShortCircuits · a72376db3108 |
| Guards | Set | 68,468,081 | 68,942,478 | +0.7 % | 186,533 | 161,865 | -13.2 % | GuardsAikenTest#untakenArmsAndShortCircuits_doNotRun_onTheJvmOrOnChain · 3624119e3405 |
| Oracle | BurnInstance | 17,457,960 | 12,827,199 | -26.5 % | 61,788 | 39,362 | -36.3 % | M1VectorsAikenTest#oracle_initPostClose · 9b76c652568b |
| Oracle | Close | 89,435,176 | 100,551,061 | +12.4 % | 287,800 | 279,467 | -2.9 % | M1VectorsAikenTest#oracle_initPostClose · 63f86013aabc |
| Oracle | CreateInstance | 88,088,236 | 84,521,058 | -4.0 % | 262,248 | 213,994 | -18.4 % | M1VectorsAikenTest#oracle_initPostClose · 942e7a6bcea7 |
| Oracle | Post | 98,088,826 | 99,055,448 | +1.0 % | 286,174 | 243,665 | -14.9 % | M1VectorsAikenTest#oracle_initPostClose · e73f23ceacab |
| Pledges | BurnInstance | 18,321,960 | 13,083,199 | -28.6 % | 67,188 | 40,962 | -39.0 % | Dsl2AikenTest#pledges_distribute_paysSharesInSourceOrder_andTheRemainder · 00d6867e308f |
| Pledges | CreateInstance | 131,639,460 | 119,358,638 | -9.3 % | 386,770 | 293,500 | -24.1 % | Dsl2AikenTest#pledges_init_checksInputs_andHashes · 60f9b30796a2 |
| Pledges | Distribute | 165,536,307 | 214,915,470 | +29.8 % | 540,343 | 626,063 | +15.9 % | Dsl2AikenTest#pledges_distribute_paysSharesInSourceOrder_andTheRemainder · 480b10cde281 |
| Pledges | Pledge | 116,388,417 | 125,181,493 | +7.6 % | 298,695 | 279,793 | -6.3 % | Dsl2AikenTest#pledges_pledge_beforeTheDeadline_storesAnOption · fdf5c2ad4958 |
| Pledges | Reassign | 108,261,650 | 114,712,257 | +6.0 % | 284,404 | 251,117 | -11.7 % | Dsl2AikenTest#pledges_reassign_comparesRecordsByValue_onBothSides · 3cbc7fe7bf05 |
| Pledges | SetBacker | 97,830,717 | 105,419,963 | +7.8 % | 237,992 | 227,678 | -4.3 % | Dsl2AikenTest#pledges_setBacker_takesAnOptionInTheRedeemer · 356cf53f7f28 |
| Vault | BurnInstance | 17,505,960 | 12,891,199 | -26.4 % | 62,088 | 39,762 | -36.0 % | VaultAikenTest#close_afterUnlock · 3fd241648a99 |
| Vault | Close | 93,416,214 | 106,195,816 | +13.7 % | 300,612 | 297,637 | -1.0 % | VaultAikenTest#close_afterUnlock · 0275abbbabfc |
| Vault | CreateInstance | 88,848,087 | 85,280,909 | -4.0 % | 264,540 | 216,286 | -18.2 % | VaultAikenTest#open_withFirstDeposit · d9794580c910 |
| Vault | Deposit | 94,761,620 | 96,586,386 | +1.9 % | 273,941 | 236,414 | -13.7 % | VaultAikenTest#deposit_byAnyone · e80bc88b938f |
| Vault | Withdraw | 134,060,533 | 143,390,473 | +7.0 % | 403,679 | 376,065 | -6.8 % | VaultAikenTest#withdraw_afterUnlock · 09bffeb0d504 |
| Vectors | BurnInstance | 17,409,960 | 12,795,199 | -26.5 % | 61,488 | 39,162 | -36.3 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 03447c4701d9 |
| Vectors | Close | 88,753,222 | 103,283,477 | +16.4 % | 289,199 | 291,882 | +0.9 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · af8dac2127b8 |
| Vectors | CreateInstance | 90,758,969 | 88,713,941 | -2.3 % | 252,799 | 209,881 | -17.0 % | M1VectorsAikenTest#vectors_bytesAtTheirDomainEdges · 80f9ab02d7fb |
| Vectors | Cut | 88,951,859 | 89,572,251 | +0.7 % | 236,613 | 207,641 | -12.2 % | M1VectorsAikenTest#vectors_bytesAtTheirDomainEdges · 83c7d9178332 |
| Vectors | Divide | 85,282,766 | 88,056,409 | +3.3 % | 221,550 | 201,538 | -9.0 % | M1VectorsAikenTest#vectors_integerSigns · 0d1b25286931 |
| Vectors | Flag | 88,084,736 | 90,523,899 | +2.8 % | 230,287 | 206,252 | -10.4 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 8b752d936e72 |
| Vectors | Give | 84,143,887 | 88,011,879 | +4.6 % | 227,082 | 207,937 | -8.4 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · c56ac8679580 |
| Vectors | Pick | 87,076,233 | 88,662,488 | +1.8 % | 228,317 | 202,475 | -11.3 % | M1VectorsAikenTest#vectors_anArgumentEqualToTheOwnPolicy_isNotRewritten · 9fff4ab47756 |

Memory falls on every call but three (`Walk(40)`, `distribute`, and Vectors `close` by 0.9 %). CPU rises on the
destroys (+12.1 to +16.4 %) and on several actions by a few per cent. Since #227's and #230's review rounds the support
library reads ledger data as JuLC does: by key, strictly over every element; each output's credential and datum through
their constructor, with the hash decoded (JuLC's switch); optionals by their tag; and the spend datum argument's shape is
checked first, as JuLC's entrypoint boundary checks it. Nothing exits early. Correctness comes first; the cost is measured
here. The calls that cost more of both:

- **Branches `walk`**: `Walk(0)` costs less on Aiken (-1.0 % CPU, -16.7 % memory); `Walk(40)` costs more (+31.1 % CPU,
  +17.6 % memory). `steps` is a recursive nine-branch `if` chain, and the emitter's evaluation-order forcing (#229 r1)
  binds and forces each level of it. Since #229 r4 a forced binding that is its block's value is emitted as the value
  (budget parity), which removed most of the cost; what is left is the forcing of the other levels, once per step.
- **Pledges `distribute`** (+29.8 % CPU, +15.9 % memory). It loops over the shares, and `payout.paid` reads every
  output for each payout, as JuLC's `payoutsTagged` does (the same O(payouts x (payouts + outputs)) loops). No cheaper
  form with the same reads in the same order has been found yet.

The test writes the tables again on every run to `build/aiken-parity/measurements.md`.
