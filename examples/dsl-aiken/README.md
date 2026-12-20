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

## Results (2026-12-20, review round 4 on #230: default builds keep the require keys (D7), create's shape in one local (D8), interval bounds as JuLC's switch (D10), recorded inputs whatever the filter (D11); round 5: the `@OnchainBinding` mark, the continuing datum read as JuLC reads it (V20); with m2b's generator at 33c59542 (#238 r8: one datumOk; r10))

- **Verdict equality: 4,806 evaluations, 0 mismatches.** Branches 713, Counter2 98, Escrow 112, Guards 408, Oracle 122,
  Pledges 178, Probe 327, Vault 125, Vectors 2,723. Every contract has accepted and refused transactions. Transactions a
  test built out of ledger order were evaluated again in ledger order, with the same verdict. Refusals are compared by
  their list of traces in both builds (#230 review round 4, D7: the default build keeps the transition `require` keys,
  as JuLC's does, and names no check):
  - Default build (deployed): of 3,919 refusals, 225 traced a `require` or `pay` key on both validators, all equal, each
    tied to its one `.jsc` site in the called method, and 196 refusals were checked against the key the JVM refused
    with; the other 3,694 are untraced on both (a failed check, which the default builds do not name, or a failing
    `expect` or builtin).
  - `-Pjoust.traces` (both validators also name the failing check): the same 4,806 evaluations, 0 mismatches; 2,776
    refusals compared by trace class, all equal, and every traced name other than a key is a check of the called arm
    (read from the traced validator); the other 1,143 are untraced on both legs. The mutants give the same result on the
    traced validators.
- **Four-way leg (`aikenLegTest`): 967 contexts, 0 mismatches.** Branches 48, Counter2 22, Escrow 264, Oracle 75,
  Pledges 86, Vault 180, Vectors 292; 25 four-way tests (JscV2FourWayTest 7, JscV2M1cFourWayTest 6,
  JscV2M2cFourWayTest 9, JscV2M1eR2BuildTest 3), none aborted or skipped.
- **Mutants: 306 (163 validator checks, 91 support-library checks, 52 transition requires).** 251 were killed and 55
  survived, all justified as equivalent in `AikenMutationTest.EQUIVALENT`. No run broke, none failed to compile. 17
  adapter checks sit in functions no M1 contract calls (`bytes.take`, `drop`, `as_hash`, the comparisons, `crypto`,
  `list.nth`, `drop`, the ranges, `math.div`, `mod`) and are listed, not run. The equivalent ones:
  - The generated `#pay` requires (19 mutants). `payout.paid` refuses every payout that is not positive.
  - Destroy arms of the M1 contracts, `allocated:in+received` (7 mutants). Each of them pays exactly `ctx.balance`, and
    `context.verify` binds the balance to the input's lovelace and `received` to 0 on a destroy. The check is killed on
    `Probe.split`, which can leave funds unallocated.
  - (Since m2b's #238 r8 an output's datum and its size are JuLC's one local `datumOk`, one forced check and one mutant:
    the four `datumFits` equivalents of the inits without arguments are gone, killed with the datum check; `datum_fits`
    at its exact limit is still killed on `Probe.store`, a 128-byte state accepted, 129 refused.)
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
| Counter2 | 4,319 | 3,511 | -18.7 % |
| Pledges | 6,562 | 5,624 | -14.3 % |
| Vectors | 6,188 | 5,220 | -15.6 % |
| Vault | 4,936 | 4,186 | -15.2 % |
| Escrow | 4,612 | 3,864 | -16.2 % |
| Oracle | 4,398 | 3,552 | -19.2 % |
| Guards | 3,323 | 2,883 | -13.2 % |
| Branches | 4,993 | 4,514 | -9.6 % |
| **total** | 39,331 | 33,354 | -15.2 % |

Since #230's evaluation-order fix every check of an arm is a binding forced at JuLC's position (so that a traced refusal
names the check JuLC names). That costs size: before it, the Aiken scripts were 32.3 % smaller in total (26,611 bytes).
Since round 4 the default build keeps the `require` keys (below: 4.6 % of the size).

### Budgets

Each row is a recorded input, measured on the same script context on both validators: the call's first accepted
evaluation in its contract's first scenario class (by test method name, then in the method's own order, so no test order
changes it; a filtered run first runs every scenario method that did not run, #230 review round 4, D11), or a named
input where a call's paths cost very differently (`Walk(0)` and `Walk(40)`: `steps` recurses once
per step). The input column names the test and the first 6 bytes of the SHA-256 of the context's CBOR. The test-only
Probe is left out here (it is in the measurements report).

| Contract | Call | JuLC CPU | Aiken CPU | CPU | JuLC mem | Aiken mem | Mem | Input |
|---|---|---:|---:|---:|---:|---:|---:|---|
| Branches | CreateInstance | 82,772,680 | 81,798,415 | -1.2 % | 247,995 | 209,427 | -15.6 % | M1VectorsAikenTest#branches_elseIfChains · adb9533765b7 |
| Branches | Grade | 70,888,996 | 70,036,248 | -1.2 % | 200,568 | 166,670 | -16.9 % | M1VectorsAikenTest#branches_elseIfChains · d3284b5ed904 |
| Branches | Power | 73,774,852 | 72,248,838 | -2.1 % | 212,653 | 175,445 | -17.5 % | M1VectorsAikenTest#branches_elseIfChains · 3be3dec5dccf |
| Branches | Settle | 109,313,237 | 113,266,546 | +3.6 % | 328,521 | 297,242 | -9.5 % | M1VectorsAikenTest#branches_elseIfChains · 969d8190bf2b |
| Branches | Walk(0) | 71,028,372 | 71,237,778 | +0.3 % | 201,069 | 171,439 | -14.7 % | M1VectorsAikenTest#branches_elseIfChains · 7c1d2661aeea |
| Branches | Walk(40) | 126,365,596 | 166,557,506 | +31.8 % | 430,229 | 510,095 | +18.6 % | M1VectorsAikenTest#branches_elseIfChains · db515e3559e1 |
| Counter2 | BurnInstance | 17,409,960 | 12,340,726 | -29.1 % | 61,488 | 37,828 | -38.5 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 7da0e75251bb |
| Counter2 | Close | 89,890,835 | 104,213,832 | +15.9 % | 289,365 | 294,398 | +1.7 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · fa2138799ca5 |
| Counter2 | CreateInstance | 82,788,680 | 82,118,415 | -0.8 % | 248,095 | 211,427 | -14.8 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 796c6c434914 |
| Counter2 | Increment | 70,433,724 | 70,628,878 | +0.3 % | 195,229 | 168,829 | -13.5 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 002b1d0ca263 |
| Counter2 | Reset | 71,102,726 | 73,269,938 | +3.0 % | 197,149 | 177,653 | -9.9 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · f0f3540b55c1 |
| Escrow | BurnInstance | 17,553,960 | 12,244,726 | -30.2 % | 62,388 | 37,228 | -40.3 % | EscrowAikenTest#refund_bySeller_beforeDeadline · 29fba7f89963 |
| Escrow | CreateInstance | 99,561,161 | 93,568,837 | -6.0 % | 291,934 | 231,277 | -20.8 % | EscrowAikenTest#open · eb661641d478 |
| Escrow | Refund | 88,388,154 | 102,428,110 | +15.9 % | 284,622 | 288,997 | +1.5 % | EscrowAikenTest#refund_bySeller_beforeDeadline · cfd2bb22aa7c |
| Escrow | Release | 88,175,821 | 102,155,728 | +15.9 % | 283,621 | 288,095 | +1.6 % | EscrowAikenTest#release_byBuyer_paysTheSeller · 76bd17b1454a |
| Guards | Check | 69,044,463 | 70,585,480 | +2.2 % | 189,335 | 168,404 | -11.1 % | GuardsAikenTest#untakenArmsAndShortCircuits_doNotRun_onTheJvmOrOnChain · 79a5066f4a59 |
| Guards | CreateInstance | 82,772,680 | 81,270,415 | -1.8 % | 247,995 | 206,127 | -16.9 % | M1VectorsAikenTest#guards_untakenArmsAndShortCircuits · ff57a6c2a6de |
| Guards | Set | 68,468,081 | 69,828,250 | +2.0 % | 186,533 | 165,831 | -11.1 % | GuardsAikenTest#untakenArmsAndShortCircuits_doNotRun_onTheJvmOrOnChain · 64055b9b9fdc |
| Oracle | BurnInstance | 17,457,960 | 12,340,726 | -29.3 % | 61,788 | 37,828 | -38.8 % | M1VectorsAikenTest#oracle_initPostClose · 6225aac55f7e |
| Oracle | Close | 89,435,176 | 103,611,299 | +15.9 % | 287,800 | 292,126 | +1.5 % | M1VectorsAikenTest#oracle_initPostClose · 9e856a4e169e |
| Oracle | CreateInstance | 88,088,236 | 85,432,252 | -3.0 % | 262,248 | 217,888 | -16.9 % | M1VectorsAikenTest#oracle_initPostClose · 81ef7762bcc5 |
| Oracle | Post | 98,088,826 | 103,050,860 | +5.1 % | 286,174 | 260,021 | -9.1 % | M1VectorsAikenTest#oracle_initPostClose · 7f3391c1c34a |
| Pledges | BurnInstance | 18,321,960 | 12,596,726 | -31.2 % | 67,188 | 39,428 | -41.3 % | Dsl2AikenTest#pledges_distribute_paysSharesInSourceOrder_andTheRemainder · d98a3ee3e455 |
| Pledges | CreateInstance | 131,639,460 | 121,554,866 | -7.7 % | 386,770 | 301,178 | -22.1 % | Dsl2AikenTest#pledges_init_checksInputs_andHashes · 618a9474e73a |
| Pledges | Distribute | 165,536,307 | 217,975,708 | +31.7 % | 540,343 | 638,722 | +18.2 % | Dsl2AikenTest#pledges_distribute_paysSharesInSourceOrder_andTheRemainder · b037fc98637e |
| Pledges | Pledge | 116,388,417 | 129,399,280 | +11.2 % | 298,695 | 296,981 | -0.6 % | Dsl2AikenTest#pledges_pledge_beforeTheDeadline_storesAnOption · e037643a8d49 |
| Pledges | Reassign | 108,261,650 | 116,241,496 | +7.4 % | 284,404 | 257,407 | -9.5 % | Dsl2AikenTest#pledges_reassign_comparesRecordsByValue_onBothSides · 333486678091 |
| Pledges | SetBacker | 97,830,717 | 106,898,033 | +9.3 % | 237,992 | 233,804 | -1.8 % | Dsl2AikenTest#pledges_setBacker_takesAnOptionInTheRedeemer · ff7ed0a1a73a |
| Vault | BurnInstance | 17,505,960 | 12,404,726 | -29.1 % | 62,088 | 38,228 | -38.4 % | VaultAikenTest#close_afterUnlock · cc4560714d3d |
| Vault | Close | 93,416,214 | 110,052,401 | +17.8 % | 300,612 | 313,257 | +4.2 % | VaultAikenTest#close_afterUnlock · 2d38e3814455 |
| Vault | CreateInstance | 88,848,087 | 86,192,103 | -3.0 % | 264,540 | 220,180 | -16.8 % | VaultAikenTest#open_withFirstDeposit · 23205f41cb7a |
| Vault | Deposit | 94,761,620 | 100,804,173 | +6.4 % | 273,941 | 253,602 | -7.4 % | VaultAikenTest#deposit_byAnyone · fb4aa9062dd3 |
| Vault | Withdraw | 134,060,533 | 147,959,857 | +10.4 % | 403,679 | 394,550 | -2.3 % | VaultAikenTest#withdraw_afterUnlock · 9e65f7dfc5c5 |
| Vectors | BurnInstance | 17,409,960 | 12,308,726 | -29.3 % | 61,488 | 37,628 | -38.8 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 1ff20256d308 |
| Vectors | Close | 88,753,222 | 106,566,090 | +20.1 % | 289,199 | 305,373 | +5.6 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 1e683503e1ab |
| Vectors | CreateInstance | 90,758,969 | 89,625,135 | -1.2 % | 252,799 | 213,775 | -15.4 % | M1VectorsAikenTest#vectors_bytesAtTheirDomainEdges · 6900ae2deca6 |
| Vectors | Cut | 88,951,859 | 90,586,023 | +1.8 % | 236,613 | 212,407 | -10.2 % | M1VectorsAikenTest#vectors_bytesAtTheirDomainEdges · cb5c3bb0f857 |
| Vectors | Divide | 85,282,766 | 89,070,181 | +4.4 % | 221,550 | 206,304 | -6.9 % | M1VectorsAikenTest#vectors_integerSigns · 8482432f1203 |
| Vectors | Flag | 88,084,736 | 91,537,671 | +3.9 % | 230,287 | 211,018 | -8.4 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 1b4cd86ae51f |
| Vectors | Give | 84,143,887 | 88,803,276 | +5.5 % | 227,082 | 211,871 | -6.7 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 9c34e50dcf8d |
| Vectors | Pick | 87,076,233 | 89,676,260 | +3.0 % | 228,317 | 207,241 | -9.2 % | M1VectorsAikenTest#vectors_anArgumentEqualToTheOwnPolicy_isNotRewritten · 6cece262f4ab |

Memory falls on every call but the destroys, `Walk(40)` and `distribute`. CPU rises on the destroys (+15.9 to +20.1 %)
and on the calls with a `Ctx` by a few per cent. Since the review rounds on #227 and #230 the support library reads
ledger data as JuLC does: by key, strictly over every element; each output's credential and datum through their
constructor, with the hash decoded (JuLC's switch); optionals by their tag; validity bounds through JuLC's switch on
their three constructors, both read whatever the signatories give (round 4, D10: about 3.6M CPU per `Ctx` check); and
the spend datum argument's shape is checked first, as JuLC's entrypoint boundary checks it. Nothing exits early.
Correctness comes first; the cost is measured here. The calls that cost more of both:

- **Branches `walk`**: `Walk(0)` costs about the same CPU on Aiken and less memory (+0.3 % CPU, -14.7 % memory); `Walk(40)` costs more (+31.8 % CPU,
  +18.6 % memory). `steps` is a recursive nine-branch `if` chain, and the emitter's evaluation-order forcing (#229 r1)
  binds and forces each level of it. Since #229 r4 a forced binding that is its block's value is emitted as the value
  (budget parity), which removed most of the cost; what is left is the forcing of the other levels, once per step.
- **Pledges `distribute`** (+31.7 % CPU, +18.2 % memory). It loops over the shares, and `payout.paid` reads every
  output for each payout, as JuLC's `payoutsTagged` does (the same O(payouts x (payouts + outputs)) loops). No cheaper
  form with the same reads in the same order has been found yet.
- **The destroys** (+15.9 to +20.1 % CPU, +1.5 to +5.6 % memory): each runs `payout.paid` over the outputs and the
  `Ctx` check.

### The cost of the require keys

The default build keeps the transition `require` keys (round 4, D7: JuLC keeps them in every build, so a refusal names
the same key on both backends). Against the same project built `-t silent` (every message dropped, as the default build
was before), the scripts are 4.6 % larger in total, and every evaluation costs a constant 48,000 CPU and 300 memory
units more (0.0 to 0.4 %; the full table is in the measurements report):

| Contract | Silent bytes | Default bytes | Change |
|---|---:|---:|---:|
| Counter2 | 3,455 | 3,511 | +1.6 % |
| Pledges | 5,183 | 5,624 | +8.5 % |
| Vectors | 4,994 | 5,220 | +4.5 % |
| Vault | 4,017 | 4,186 | +4.2 % |
| Escrow | 3,593 | 3,864 | +7.5 % |
| Oracle | 3,469 | 3,552 | +2.4 % |
| Guards | 2,861 | 2,883 | +0.8 % |
| Branches | 4,319 | 4,514 | +4.5 % |
| **total** | 31,891 | 33,354 | +4.6 % |

The test writes the tables again on every run to `build/aiken-parity/measurements.md`.
