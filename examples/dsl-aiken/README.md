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
- **Mutants: 311 (181 validator checks, 78 support-library checks, 52 transition requires).** 262 were killed and 49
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
    credential other than key or script, and `payout.tagged_with`'s for a datum other than none, hash or inline and
    for a datum hash that is not bytes. JuLC's switch fails on each, and both validators are compared on those
    hand-built contexts in `AikenLedgerValueParityTest` (#230: before and after the paying output, on the own input,
    11 credential and 8 stake shapes on the state address). `tagged_with`'s inline arm is killed on a ledger-legal
    transaction, the payee's change without a datum beside its payout, and each conjunct of `is_state_address` on a
    carrier at a key address with the policy's bytes or at another script's (`ProbeAikenTest`).
  - The credential helpers no M1 validator calls (3 mutants): `is_key_credential`, `is_script_credential` and
    `is_script_address`, shared with M2 and M3. M1 reads credentials through `credential_is` and `credential_hash`.
  - `bytes.byte_at`'s three guards (3 mutants). `builtin.index_bytearray` refuses the same indices; the guards only name
    the refusal, which the traced runs compare.
- **DevKit.** Counter2 (deploy, two increments, reset, close) and Oracle (deploy, post, close) ran through
  `AikenDevnetTest`. Vault and Escrow ran through their examples' own DevKit flows. The node evaluated the Aiken scripts.

### Script sizes (bytes, flat-encoded)

| Contract | JuLC | Aiken | Change |
|---|---:|---:|---:|
| Counter2 | 4,319 | 3,531 | -18.2 % |
| Pledges | 6,562 | 5,274 | -19.6 % |
| Vectors | 6,188 | 5,103 | -17.5 % |
| Vault | 4,936 | 4,194 | -15.0 % |
| Escrow | 4,612 | 3,676 | -20.3 % |
| Oracle | 4,398 | 3,544 | -19.4 % |
| Guards | 3,323 | 2,827 | -14.9 % |
| Branches | 4,993 | 4,356 | -12.8 % |
| **total** | 39,331 | 32,505 | -17.4 % |

Since #230's evaluation-order fix every check of an arm is a binding forced at JuLC's position (so that a traced refusal
names the check JuLC names). That costs size: before it, the Aiken scripts were 32.3 % smaller in total (26,611 bytes).

### Budgets

Each row is the first accepted evaluation of each call, measured on the same script context on both validators. The
test-only Probe is left out here (it is in the measurements report).

| Contract | Call | JuLC CPU | Aiken CPU | CPU | JuLC mem | Aiken mem | Mem |
|---|---|---:|---:|---:|---:|---:|---:|
| Branches | CreateInstance | 82,772,680 | 80,370,404 | -2.9 % | 247,995 | 200,549 | -19.1 % |
| Branches | Grade | 72,392,897 | 68,288,529 | -5.7 % | 207,078 | 157,952 | -23.7 % |
| Branches | Power | 96,724,032 | 73,553,555 | -24.0 % | 298,503 | 175,747 | -41.1 % |
| Branches | Settle | 145,079,978 | 155,762,361 | +7.4 % | 445,471 | 418,314 | -6.1 % |
| Branches | Walk | 126,365,596 | 162,705,592 | +28.8 % | 430,229 | 493,961 | +14.8 % |
| Counter2 | BurnInstance | 17,409,960 | 12,715,199 | -27.0 % | 61,488 | 38,662 | -37.1 % |
| Counter2 | Close | 89,890,835 | 98,164,332 | +9.2 % | 289,365 | 272,327 | -5.9 % |
| Counter2 | CreateInstance | 82,788,680 | 80,706,404 | -2.5 % | 248,095 | 202,649 | -18.3 % |
| Counter2 | Increment | 70,433,724 | 66,648,964 | -5.4 % | 195,229 | 151,895 | -22.2 % |
| Counter2 | Reset | 71,102,726 | 69,512,399 | -2.2 % | 197,149 | 161,551 | -18.1 % |
| Escrow | BurnInstance | 17,553,960 | 12,619,199 | -28.1 % | 62,388 | 38,062 | -39.0 % |
| Escrow | CreateInstance | 99,561,161 | 91,998,176 | -7.6 % | 291,934 | 221,771 | -24.0 % |
| Escrow | Refund | 90,998,833 | 99,368,835 | +9.2 % | 291,496 | 274,697 | -5.8 % |
| Escrow | Release | 88,175,821 | 95,947,853 | +8.8 % | 283,621 | 265,592 | -6.4 % |
| Guards | Check | 69,044,463 | 66,733,566 | -3.3 % | 189,335 | 152,270 | -19.6 % |
| Guards | CreateInstance | 82,772,680 | 79,810,404 | -3.6 % | 247,995 | 197,049 | -20.5 % |
| Guards | Set | 68,468,081 | 65,976,336 | -3.6 % | 186,533 | 149,697 | -19.7 % |
| Oracle | BurnInstance | 17,457,960 | 12,715,199 | -27.2 % | 61,788 | 38,662 | -37.4 % |
| Oracle | Close | 89,435,176 | 97,561,799 | +9.1 % | 287,800 | 270,055 | -6.2 % |
| Oracle | CreateInstance | 88,088,236 | 84,020,241 | -4.6 % | 262,248 | 209,110 | -20.3 % |
| Oracle | Post | 98,088,826 | 96,089,306 | -2.0 % | 286,174 | 231,497 | -19.1 % |
| Pledges | BurnInstance | 18,321,960 | 12,971,199 | -29.2 % | 67,188 | 40,262 | -40.1 % |
| Pledges | CreateInstance | 131,639,460 | 118,857,821 | -9.7 % | 386,770 | 288,616 | -25.4 % |
| Pledges | Distribute | 165,536,307 | 211,942,208 | +28.0 % | 540,343 | 616,751 | +14.1 % |
| Pledges | Pledge | 116,388,417 | 122,231,351 | +5.0 % | 298,695 | 267,725 | -10.4 % |
| Pledges | Reassign | 108,261,650 | 111,762,115 | +3.2 % | 284,404 | 239,049 | -15.9 % |
| Pledges | SetBacker | 97,830,717 | 102,469,821 | +4.7 % | 237,992 | 215,610 | -9.4 % |
| Vault | BurnInstance | 17,505,960 | 12,779,199 | -27.0 % | 62,088 | 39,062 | -37.1 % |
| Vault | Close | 93,416,214 | 103,206,554 | +10.5 % | 300,612 | 288,225 | -4.1 % |
| Vault | CreateInstance | 88,848,087 | 84,780,092 | -4.6 % | 264,540 | 211,402 | -20.1 % |
| Vault | Deposit | 94,761,620 | 93,620,244 | -1.2 % | 273,941 | 224,246 | -18.1 % |
| Vault | Withdraw | 134,060,533 | 140,424,331 | +4.7 % | 403,679 | 363,897 | -9.9 % |
| Vectors | BurnInstance | 17,409,960 | 12,683,199 | -27.1 % | 61,488 | 38,462 | -37.4 % |
| Vectors | Close | 88,753,222 | 100,310,215 | +13.0 % | 289,199 | 282,570 | -2.3 % |
| Vectors | CreateInstance | 90,758,969 | 88,213,124 | -2.8 % | 252,799 | 204,997 | -18.9 % |
| Vectors | Cut | 88,951,859 | 86,622,109 | -2.6 % | 236,613 | 195,573 | -17.3 % |
| Vectors | Divide | 85,282,766 | 85,106,267 | -0.2 % | 221,550 | 189,470 | -14.5 % |
| Vectors | Flag | 93,804,318 | 93,676,448 | -0.1 % | 247,246 | 205,972 | -16.7 % |
| Vectors | Give | 110,456,732 | 116,603,236 | +5.6 % | 308,796 | 286,228 | -7.3 % |
| Vectors | Pick | 87,076,008 | 85,712,346 | -1.6 % | 228,317 | 190,407 | -16.6 % |

Memory falls on every call but two; CPU rises on the destroys (+8.8 to +13.0 %) and a few actions. The destroys pay out,
and since #227's review rounds the support library reads ledger data as JuLC does: by key, strictly over every element,
and each output's credential and datum through their constructor with the hash decoded (JuLC's switch), never by an early
exit. Correctness comes first; the cost is measured here. The two calls that cost more of both:

- **Branches `walk`** (+28.8 % CPU, +14.8 % memory). `steps` is a recursive nine-branch `if` chain. The emitter's
  evaluation-order forcing (#229 r1) binds and forces each level of the chain. Since #229 r4 a forced binding that is
  its block's value is emitted as the value (budget parity), which removed most of the cost; what is left is the
  forcing of the other levels.
- **Pledges `distribute`** (+28.0 % CPU, +14.1 % memory). It loops over the shares, and `payout.paid` reads every
  output for each payout (as JuLC's `payoutsTagged` does). The rest of the cause has not been investigated yet.

The test writes the tables again on every run to `build/aiken-parity/measurements.md`.
