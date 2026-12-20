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
# after a deliberate generator, support-library, stdlib or pin change: one default run rewrites both builds' hashes in the fixture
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
| `AikenParityTest` | I6 (descriptions, clients, generated Java and message maps equal, except the backend field and the `@OnchainBinding` mark), I1 (wire shapes), I5 (one script, the blueprint's), I4 (two fresh offline builds give the same hashes as the build records), and the verdict summary. |
| `AikenHashFixtureTest` | I4's pin: every contract's script hash, in the default and in the traced build (both `-t compact`; the traced validators also name their checks), equals `fixtures/aiken/m1.json`; the run's own level is also checked against its build records. |
| `AikenMutationTest` | I7: each validator check (switched off where it is computed; create's `stateAddress && noRefScript` is JuLC's one local, one mutant), each check inside the support library (every conjunct and `&&` operand, each refusal guard of every function a contract calls, including the `.jsc` adapters in `bytes`, `math`, `list`, `crypto` and `time`, and rewrites that move each boundary by one) and each transition require is switched off in turn. A mutant is killed only by a run in which the two validators disagree on its contract's ledger-ordered context; a run that fails otherwise, evaluates nothing, or meets a context that evaluates otherwise out of ledger order without such a disagreement, fails the test. A killed mutant's out-of-order contexts that it evaluates otherwise as built are listed (the mutant's own difference, on contexts no ledger admits); the unmutated validators may have none. Every mutant must be killed or justified as equivalent. |
| `AikenDevnetTest`, `VaultDevnetAikenTest`, `EscrowDevnetAikenTest` | The Aiken scripts on Yaci DevKit, through the generated clients. The policy ids are the Aiken scripts' hashes. |

`AikenLegs` makes every evaluation run on both validators. The testkit's harness evaluates the Aiken script, and an
observer (`StateHarness.observer`) evaluates `examples/dsl`'s JuLC script on the same transaction. Both contexts are in
ledger order (`ScriptContexts.ledgerOrdered`: a test that built a value out of order is evaluated again in order), and
the JuLC one is retargeted only where the ledger puts the script's own hash (`ScriptContexts.retarget`: policy ids,
script credentials, purposes), never in a redeemer or a datum. Retargeting refuses what it cannot do faithfully: a map
holding both hashes, and the script's hash in a certificate, a vote, a proposal or their purposes (M1's contracts have
none; ADR-0026 M3 brings them). The two verdicts must be equal, and so must the lists of traces a refusal leaves, in
both builds: the default one traces a transition's `require` key (as JuLC's default build does), the traced one also
names the failing check. A refusal's key must be the one the JVM refused with where the test states it (a builtin
failure on the JVM, such as a zero divisor, must be untraced on both). A `require` or `pay` key is tied to
its `.jsc` site through the message map: it must be a site of the method the redeemer calls.

Outside this module, `:julc-state-toolchain:aikenLegTest` runs the M1 contracts' four- and five-way tests with the Aiken
validator evaluated on every context the JuLC validator evaluates, and the plugin's `AikenConsumerTest` builds
Counter2.jsc through `joust { onchain = 'aiken' }` and checks its hash against `fixtures/aiken/m1.json`. CI runs all of
it in the `aiken` job (`.github/ci/check-aiken-parity.py` checks that it ran and prints the leg count), and the DevKit
tests in a DevKit shard.

## Results (2026-12-20, review round 4 on #230: default builds keep the require keys (D7), create's shape in one local (D8), interval bounds as JuLC's switch (D10), recorded inputs whatever the filter (D11); round 5: the `@OnchainBinding` mark, the continuing datum read as JuLC reads it (V20))

- **Verdict equality: 4,760 evaluations, 0 mismatches.** Branches 706, Counter2 96, Escrow 108, Guards 408, Oracle 120,
  Pledges 172, Probe 324, Vault 122, Vectors 2,704. Every contract has accepted and refused transactions. Transactions a
  test built out of ledger order were evaluated again in ledger order, with the same verdict. Refusals are compared by
  their list of traces in both builds (#230 review round 4, D7: the default build keeps the transition `require` keys,
  as JuLC's does, and names no check):
  - Default build (deployed): of 3,891 refusals, 225 traced a `require` or `pay` key on both validators, all equal, each
    tied to its one `.jsc` site in the called method, and 196 refusals were checked against the key the JVM refused
    with; the other 3,666 are untraced on both (a failed check, which the default builds do not name, or a failing
    `expect` or builtin).
  - `-Pjoust.traces` (both validators also name the failing check): the same 4,760 evaluations, 0 mismatches; 2,748
    refusals compared by trace class, all equal, and every traced name other than a key is a check of the called arm
    (read from the traced validator); the other 1,143 are untraced on both legs. The mutants give the same result on the
    traced validators.
- **Four-way leg (`aikenLegTest`): 967 contexts, 0 mismatches.** Branches 48, Counter2 22, Escrow 264, Oracle 75,
  Pledges 86, Vault 180, Vectors 292; 25 four-way tests (JscV2FourWayTest 7, JscV2M1cFourWayTest 6,
  JscV2M2cFourWayTest 9, JscV2M1eR2BuildTest 3), none aborted or skipped.
- **Mutants: 315 (172 validator checks, 91 support-library checks, 52 transition requires).** 256 were killed and 59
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
  - The bound-type dispatch (7 mutants): `is_finite(c)` in each of the four bound predicates, and `is_finite`'s own
    test and guards. Taking an unbounded bound as Finite fails reading a time that is not there where JuLC answers False
    (a refusal either way: an unbounded validity bound never passes), and answering an unknown constructor False where
    JuLC's switch fails differs only on a bound no ledger writes. Compared on hand-built contexts in
    `AikenBuildModesParityTest` (#230 review round 4, D10).
  - `context.forced` (1 mutant): forcing the two bound reads before the `and` matters only when a read fails, on a
    bound no ledger writes (`AikenBuildModesParityTest`).
  - `bytes.byte_at`'s three guards (3 mutants). `builtin.index_bytearray` refuses the same indices; the guards only name
    the refusal, which the traced runs compare.
- **DevKit.** Counter2 (deploy, two increments, reset, close) and Oracle (deploy, post, close) ran through
  `AikenDevnetTest`. Vault and Escrow ran through their examples' own DevKit flows. The node evaluated the Aiken scripts.

### Script sizes (bytes, flat-encoded)

| Contract | JuLC | Aiken | Change |
|---|---:|---:|---:|
| Counter2 | 4,319 | 3,802 | -12.0 % |
| Pledges | 6,562 | 5,933 | -9.6 % |
| Vectors | 6,188 | 5,546 | -10.4 % |
| Vault | 4,936 | 4,566 | -7.5 % |
| Escrow | 4,612 | 4,148 | -10.1 % |
| Oracle | 4,398 | 3,841 | -12.7 % |
| Guards | 3,323 | 3,065 | -7.8 % |
| Branches | 4,993 | 4,768 | -4.5 % |
| **total** | 39,331 | 35,669 | -9.3 % |

Since #230's evaluation-order fix every check of an arm is a binding forced at JuLC's position (so that a traced refusal
names the check JuLC names). That costs size: before it, the Aiken scripts were 32.3 % smaller in total (26,611 bytes).
Since round 4 the default build keeps the `require` keys (below: 4.3 % of the size).

### Budgets

Each row is a recorded input, measured on the same script context on both validators: the call's first accepted
evaluation in its contract's first scenario class (by test method name, then in the method's own order, so no test order
changes it; a filtered run first runs every scenario method that did not run, #230 review round 4, D11), or a named
input where a call's paths cost very differently (`Walk(0)` and `Walk(40)`: `steps` recurses once
per step). The input column names the test and the first 6 bytes of the SHA-256 of the context's CBOR. The test-only
Probe is left out here (it is in the measurements report).

| Contract | Call | JuLC CPU | Aiken CPU | CPU | JuLC mem | Aiken mem | Mem | Input |
|---|---|---:|---:|---:|---:|---:|---:|---|
| Branches | CreateInstance | 82,772,680 | 83,795,138 | +1.2 % | 247,995 | 217,053 | -12.5 % | M1VectorsAikenTest#branches_elseIfChains · 20a4d7190a69 |
| Branches | Grade | 70,888,996 | 69,688,900 | -1.7 % | 200,568 | 165,037 | -17.7 % | M1VectorsAikenTest#branches_elseIfChains · 78135e28cb6b |
| Branches | Power | 73,774,852 | 71,901,490 | -2.5 % | 212,653 | 173,812 | -18.3 % | M1VectorsAikenTest#branches_elseIfChains · 09cba70552de |
| Branches | Settle | 109,313,237 | 113,363,948 | +3.7 % | 328,521 | 297,273 | -9.5 % | M1VectorsAikenTest#branches_elseIfChains · e691d52cae83 |
| Branches | Walk(0) | 71,028,372 | 70,890,430 | -0.2 % | 201,069 | 169,806 | -15.5 % | M1VectorsAikenTest#branches_elseIfChains · 20d410db4014 |
| Branches | Walk(40) | 126,365,596 | 166,210,158 | +31.5 % | 430,229 | 508,462 | +18.2 % | M1VectorsAikenTest#branches_elseIfChains · ed7dde5386b8 |
| Counter2 | BurnInstance | 17,409,960 | 13,003,199 | -25.3 % | 61,488 | 40,462 | -34.2 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · e55d9e62ae35 |
| Counter2 | Close | 89,890,835 | 104,755,984 | +16.5 % | 289,365 | 296,093 | +2.3 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 2897d7430cd1 |
| Counter2 | CreateInstance | 82,788,680 | 84,115,138 | +1.6 % | 248,095 | 219,053 | -11.7 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 7b5baf687101 |
| Counter2 | Increment | 70,433,724 | 70,281,530 | -0.2 % | 195,229 | 167,196 | -14.4 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 66cd76fa55c0 |
| Counter2 | Reset | 71,102,726 | 73,144,965 | +2.9 % | 197,149 | 176,852 | -10.3 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · b441e1200aee |
| Escrow | BurnInstance | 17,553,960 | 12,907,199 | -26.5 % | 62,388 | 39,862 | -36.1 % | EscrowAikenTest#refund_bySeller_beforeDeadline · 704b5c9392a1 |
| Escrow | CreateInstance | 99,561,161 | 95,374,910 | -4.2 % | 291,934 | 237,975 | -18.5 % | EscrowAikenTest#open · bb5369aa3576 |
| Escrow | Refund | 88,388,154 | 102,747,887 | +16.2 % | 284,622 | 289,860 | +1.8 % | EscrowAikenTest#refund_bySeller_beforeDeadline · dcc106d1e58e |
| Escrow | Release | 88,175,821 | 102,475,505 | +16.2 % | 283,621 | 288,958 | +1.9 % | EscrowAikenTest#release_byBuyer_paysTheSeller · 5b58699bd4b2 |
| Guards | Check | 69,044,463 | 70,238,132 | +1.7 % | 189,335 | 166,771 | -11.9 % | GuardsAikenTest#untakenArmsAndShortCircuits_doNotRun_onTheJvmOrOnChain · 2b9fdb7f2936 |
| Guards | CreateInstance | 82,772,680 | 83,267,138 | +0.6 % | 247,995 | 213,753 | -13.8 % | M1VectorsAikenTest#guards_untakenArmsAndShortCircuits · a65692f810dc |
| Guards | Set | 68,468,081 | 69,480,902 | +1.5 % | 186,533 | 164,198 | -12.0 % | GuardsAikenTest#untakenArmsAndShortCircuits_doNotRun_onTheJvmOrOnChain · e55790fa254a |
| Oracle | BurnInstance | 17,457,960 | 13,003,199 | -25.5 % | 61,788 | 40,462 | -34.5 % | M1VectorsAikenTest#oracle_initPostClose · 884c0e4aa856 |
| Oracle | Close | 89,435,176 | 104,153,451 | +16.5 % | 287,800 | 293,821 | +2.1 % | M1VectorsAikenTest#oracle_initPostClose · e02a7119e8a0 |
| Oracle | CreateInstance | 88,088,236 | 87,428,975 | -0.7 % | 262,248 | 225,514 | -14.0 % | M1VectorsAikenTest#oracle_initPostClose · 7d07541b8e15 |
| Oracle | Post | 98,088,826 | 103,148,262 | +5.2 % | 286,174 | 260,052 | -9.1 % | M1VectorsAikenTest#oracle_initPostClose · 85471c2095e3 |
| Pledges | BurnInstance | 18,321,960 | 13,259,199 | -27.6 % | 67,188 | 42,062 | -37.4 % | Dsl2AikenTest#pledges_distribute_paysSharesInSourceOrder_andTheRemainder · f70940ae98e7 |
| Pledges | CreateInstance | 131,639,460 | 122,266,555 | -7.1 % | 386,770 | 305,020 | -21.1 % | Dsl2AikenTest#pledges_init_checksInputs_andHashes · 46b183b1b479 |
| Pledges | Distribute | 165,536,307 | 218,517,860 | +32.0 % | 540,343 | 640,417 | +18.5 % | Dsl2AikenTest#pledges_distribute_paysSharesInSourceOrder_andTheRemainder · c8efc3d8c1b0 |
| Pledges | Pledge | 116,388,417 | 129,274,307 | +11.1 % | 298,695 | 296,180 | -0.8 % | Dsl2AikenTest#pledges_pledge_beforeTheDeadline_storesAnOption · bc893ed63d13 |
| Pledges | Reassign | 108,261,650 | 115,378,681 | +6.6 % | 284,404 | 254,250 | -10.6 % | Dsl2AikenTest#pledges_reassign_comparesRecordsByValue_onBothSides · e442ea0ff321 |
| Pledges | SetBacker | 97,830,717 | 106,086,387 | +8.4 % | 237,992 | 230,811 | -3.0 % | Dsl2AikenTest#pledges_setBacker_takesAnOptionInTheRedeemer · c3aaea7ce55a |
| Vault | BurnInstance | 17,505,960 | 13,067,199 | -25.4 % | 62,088 | 40,862 | -34.2 % | VaultAikenTest#close_afterUnlock · 022a47faf09b |
| Vault | Close | 93,416,214 | 110,816,928 | +18.6 % | 300,612 | 315,784 | +5.0 % | VaultAikenTest#close_afterUnlock · 42590fec1f7b |
| Vault | CreateInstance | 88,848,087 | 88,188,826 | -0.7 % | 264,540 | 227,806 | -13.9 % | VaultAikenTest#open_withFirstDeposit · 636c428fe5d1 |
| Vault | Deposit | 94,761,620 | 100,679,200 | +6.2 % | 273,941 | 252,801 | -7.7 % | VaultAikenTest#deposit_byAnyone · a44d89134eff |
| Vault | Withdraw | 134,060,533 | 148,502,009 | +10.8 % | 403,679 | 396,245 | -1.8 % | VaultAikenTest#withdraw_afterUnlock · cd8a9f307b7f |
| Vectors | BurnInstance | 17,409,960 | 12,971,199 | -25.5 % | 61,488 | 40,262 | -34.5 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 2897f7f0ac91 |
| Vectors | Close | 88,753,222 | 106,885,867 | +20.4 % | 289,199 | 306,236 | +5.9 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 6a49e6344cd0 |
| Vectors | CreateInstance | 90,758,969 | 91,621,858 | +1.0 % | 252,799 | 221,401 | -12.4 % | M1VectorsAikenTest#vectors_bytesAtTheirDomainEdges · 190a8c5d7b37 |
| Vectors | Cut | 88,951,859 | 90,238,675 | +1.4 % | 236,613 | 210,774 | -10.9 % | M1VectorsAikenTest#vectors_bytesAtTheirDomainEdges · 014a731f2d80 |
| Vectors | Divide | 85,282,766 | 88,722,833 | +4.0 % | 221,550 | 204,671 | -7.6 % | M1VectorsAikenTest#vectors_integerSigns · 01b53ffad672 |
| Vectors | Flag | 88,084,736 | 91,190,323 | +3.5 % | 230,287 | 209,385 | -9.1 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 1431bd07d81f |
| Vectors | Give | 84,143,887 | 88,678,303 | +5.4 % | 227,082 | 211,070 | -7.1 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · fe35f856e9ab |
| Vectors | Pick | 87,076,233 | 89,328,912 | +2.6 % | 228,317 | 205,608 | -9.9 % | M1VectorsAikenTest#vectors_anArgumentEqualToTheOwnPolicy_isNotRewritten · 5b9f64b0c7cf |

Memory falls on every call but the destroys, `Walk(40)` and `distribute`. CPU rises on the destroys (+16.2 to +20.4 %)
and on the calls with a `Ctx` by a few per cent. Since the review rounds on #227 and #230 the support library reads
ledger data as JuLC does: by key, strictly over every element; each output's credential and datum through their
constructor, with the hash decoded (JuLC's switch); optionals by their tag; validity bounds through JuLC's switch on
their three constructors, both read whatever the signatories give (round 4, D10: about 3.6M CPU per `Ctx` check); and
the spend datum argument's shape is checked first, as JuLC's entrypoint boundary checks it. Nothing exits early.
Correctness comes first; the cost is measured here. The calls that cost more of both:

- **Branches `walk`**: `Walk(0)` costs less on Aiken (-0.2 % CPU, -15.5 % memory); `Walk(40)` costs more (+31.5 % CPU,
  +18.2 % memory). `steps` is a recursive nine-branch `if` chain, and the emitter's evaluation-order forcing (#229 r1)
  binds and forces each level of it. Since #229 r4 a forced binding that is its block's value is emitted as the value
  (budget parity), which removed most of the cost; what is left is the forcing of the other levels, once per step.
- **Pledges `distribute`** (+32.0 % CPU, +18.5 % memory). It loops over the shares, and `payout.paid` reads every
  output for each payout, as JuLC's `payoutsTagged` does (the same O(payouts x (payouts + outputs)) loops). No cheaper
  form with the same reads in the same order has been found yet.
- **The destroys** (+16.2 to +20.4 % CPU, +1.8 to +5.9 % memory): each runs `payout.paid` over the outputs and the
  `Ctx` check.

### The cost of the require keys

The default build keeps the transition `require` keys (round 4, D7: JuLC keeps them in every build, so a refusal names
the same key on both backends). Against the same project built `-t silent` (every message dropped, as the default build
was before), the scripts are 4.3 % larger in total, and every evaluation costs a constant 48,000 CPU and 300 memory
units more (0.0 to 0.4 %; the full table is in the measurements report):

| Contract | Silent bytes | Default bytes | Change |
|---|---:|---:|---:|
| Counter2 | 3,746 | 3,802 | +1.5 % |
| Pledges | 5,493 | 5,933 | +8.0 % |
| Vectors | 5,321 | 5,546 | +4.2 % |
| Vault | 4,398 | 4,566 | +3.8 % |
| Escrow | 3,877 | 4,148 | +7.0 % |
| Oracle | 3,760 | 3,841 | +2.2 % |
| Guards | 3,043 | 3,065 | +0.7 % |
| Branches | 4,574 | 4,768 | +4.2 % |
| **total** | 34,212 | 35,669 | +4.3 % |

The test writes the tables again on every run to `build/aiken-parity/measurements.md`.
