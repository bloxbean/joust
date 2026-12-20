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

## Results (2026-12-20, emitter #229 r5, processor #230 r4 with the evaluation-order fix, review r3 of #234)

- **Verdict equality: 4,750 evaluations, 0 mismatches.** Branches 706, Counter2 96, Escrow 108, Guards 408, Oracle 120,
  Pledges 172, Probe 314, Vault 122, Vectors 2,704. Every contract has accepted and refused transactions. Transactions a
  test built out of ledger order (264) were evaluated again in ledger order, with the same verdict. With
  `-Pjoust.traces` (both validators traced, Aiken at `-t compact`): the same 4,750 evaluations, 0 mismatches. Of 3,889
  refusals, 2,746 were compared by trace class, all equal, 196 of them against the key the JVM refused with, and 225
  `require` or `pay` keys were tied to their one `.jsc` site in the called method (no key repeats within a method), and
  every other traced name is a check of the called arm (read from the traced validator); the other 1,143 are untraced on both legs (a failing `expect` or builtin, which no check names). The mutants give the
  same result on the traced validators.
- **Four-way leg (`aikenLegTest`): 967 contexts, 0 mismatches.** Branches 48, Counter2 22, Escrow 264, Oracle 75,
  Pledges 86, Vault 180, Vectors 292; 25 four-way tests (JscV2FourWayTest 7, JscV2M1cFourWayTest 6,
  JscV2M2cFourWayTest 9, JscV2M1eR2BuildTest 3), none aborted or skipped.
- **Mutants: 296 (181 validator checks, 63 support-library checks, 52 transition requires).** 256 were killed and 40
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
  - `bytes.byte_at`'s three guards (3 mutants). `builtin.index_bytearray` refuses the same indices; the guards only name
    the refusal, which the traced runs compare.
- **DevKit.** Counter2 (deploy, two increments, reset, close) and Oracle (deploy, post, close) ran through
  `AikenDevnetTest`. Vault and Escrow ran through their examples' own DevKit flows. The node evaluated the Aiken scripts.

### Script sizes (bytes, flat-encoded)

| Contract | JuLC | Aiken | Change |
|---|---:|---:|---:|
| Counter2 | 4,319 | 2,872 | -33.5 % |
| Pledges | 6,562 | 4,508 | -31.3 % |
| Vectors | 6,188 | 4,421 | -28.6 % |
| Vault | 4,936 | 3,387 | -31.4 % |
| Escrow | 4,612 | 2,987 | -35.2 % |
| Oracle | 4,398 | 2,875 | -34.6 % |
| Guards | 3,323 | 2,423 | -27.1 % |
| Branches | 4,993 | 3,783 | -24.2 % |
| **total** | 39,331 | 27,256 | -30.7 % |

Since #230's evaluation-order fix a check is forced at JuLC's position (so that a traced refusal names the check JuLC
names). Since #238 (m2b, f0e2dac8) only the checks that can fail are forced as bindings; the others stay in the arm's
conjunction, which brought the total back near the 26,611 bytes it was before #230. Since da83b855 ledger values are
read by key (`instance.ledger_lovelace`, `ledger_quantity`, `ledger_tokens`).

### Budgets

Each row is the first accepted evaluation of each call, measured on the same script context on both validators. The
test-only Probe is left out here (it is in the measurements report).

| Contract | Call | JuLC CPU | Aiken CPU | CPU | JuLC mem | Aiken mem | Mem |
|---|---|---:|---:|---:|---:|---:|---:|
| Branches | CreateInstance | 82,772,680 | 67,397,151 | -18.6 % | 247,995 | 162,967 | -34.3 % |
| Branches | Grade | 72,392,897 | 56,478,803 | -22.0 % | 207,078 | 146,132 | -29.4 % |
| Branches | Power | 96,724,032 | 61,743,829 | -36.2 % | 298,503 | 163,927 | -45.1 % |
| Branches | Settle | 145,079,978 | 127,255,696 | -12.3 % | 445,471 | 344,514 | -22.7 % |
| Branches | Walk | 126,365,596 | 150,895,866 | +19.4 % | 430,229 | 482,141 | +12.1 % |
| Counter2 | BurnInstance | 17,409,960 | 11,859,129 | -31.9 % | 61,488 | 38,788 | -36.9 % |
| Counter2 | Close | 89,890,835 | 78,468,904 | -12.7 % | 289,365 | 229,962 | -20.5 % |
| Counter2 | CreateInstance | 82,788,680 | 67,733,151 | -18.2 % | 248,095 | 165,067 | -33.5 % |
| Counter2 | Increment | 70,433,724 | 54,839,238 | -22.1 % | 195,229 | 140,075 | -28.3 % |
| Counter2 | Reset | 71,102,726 | 56,489,543 | -20.6 % | 197,149 | 144,933 | -26.5 % |
| Escrow | BurnInstance | 17,553,960 | 11,731,129 | -33.2 % | 62,388 | 37,988 | -39.1 % |
| Escrow | CreateInstance | 99,561,161 | 78,944,923 | -20.7 % | 291,934 | 183,689 | -37.1 % |
| Escrow | Refund | 90,998,833 | 80,822,537 | -11.2 % | 291,496 | 236,730 | -18.8 % |
| Escrow | Release | 88,175,821 | 77,401,555 | -12.2 % | 283,621 | 227,625 | -19.7 % |
| Guards | Check | 69,044,463 | 54,987,840 | -20.4 % | 189,335 | 140,850 | -25.6 % |
| Guards | CreateInstance | 82,772,680 | 67,285,151 | -18.7 % | 247,995 | 162,267 | -34.6 % |
| Guards | Set | 68,468,081 | 54,230,610 | -20.8 % | 186,533 | 138,277 | -25.9 % |
| Oracle | BurnInstance | 17,457,960 | 11,795,129 | -32.4 % | 61,788 | 38,388 | -37.9 % |
| Oracle | Close | 89,435,176 | 77,834,371 | -13.0 % | 287,800 | 227,490 | -21.0 % |
| Oracle | CreateInstance | 88,088,236 | 71,014,988 | -19.4 % | 262,248 | 171,328 | -34.7 % |
| Oracle | Post | 98,088,826 | 81,869,320 | -16.5 % | 286,174 | 210,181 | -26.6 % |
| Pledges | BurnInstance | 18,321,960 | 12,147,129 | -33.7 % | 67,188 | 40,588 | -39.6 % |
| Pledges | CreateInstance | 131,639,460 | 105,868,568 | -19.6 % | 386,770 | 250,934 | -35.1 % |
| Pledges | Distribute | 165,536,307 | 178,766,252 | +8.0 % | 540,343 | 511,756 | -5.3 % |
| Pledges | Pledge | 116,388,417 | 109,240,495 | -6.1 % | 298,695 | 251,307 | -15.9 % |
| Pledges | Reassign | 108,261,650 | 98,787,259 | -8.8 % | 284,404 | 222,731 | -21.7 % |
| Pledges | SetBacker | 97,830,717 | 89,478,965 | -8.5 % | 237,992 | 199,192 | -16.3 % |
| Vault | BurnInstance | 17,505,960 | 11,923,129 | -31.9 % | 62,088 | 39,188 | -36.9 % |
| Vault | Close | 93,416,214 | 82,816,653 | -11.3 % | 300,612 | 243,026 | -19.2 % |
| Vault | CreateInstance | 88,848,087 | 71,806,839 | -19.2 % | 264,540 | 173,820 | -34.3 % |
| Vault | Deposit | 94,761,620 | 80,597,388 | -14.9 % | 273,941 | 207,628 | -24.2 % |
| Vault | Withdraw | 134,060,533 | 118,137,427 | -11.9 % | 403,679 | 315,745 | -21.8 % |
| Vectors | BurnInstance | 17,409,960 | 11,827,129 | -32.1 % | 61,488 | 38,588 | -37.2 % |
| Vectors | Close | 88,753,222 | 81,827,917 | -7.8 % | 289,199 | 245,003 | -15.3 % |
| Vectors | CreateInstance | 90,758,969 | 75,239,871 | -17.1 % | 252,799 | 167,415 | -33.8 % |
| Vectors | Cut | 88,951,859 | 74,812,383 | -15.9 % | 236,613 | 183,753 | -22.3 % |
| Vectors | Divide | 85,282,766 | 73,296,541 | -14.1 % | 221,550 | 177,650 | -19.8 % |
| Vectors | Flag | 93,804,318 | 81,866,722 | -12.7 % | 247,246 | 194,152 | -21.5 % |
| Vectors | Give | 110,456,732 | 97,421,065 | -11.8 % | 308,796 | 250,406 | -18.9 % |
| Vectors | Pick | 87,076,008 | 73,902,620 | -15.1 % | 228,317 | 178,587 | -21.8 % |

Two calls cost more on Aiken.

- **Branches `walk`** (+19.4 % CPU, +12.1 % memory; +173 % CPU before #229 r4). `steps` is a recursive nine-branch `if` chain.
  The emitter's evaluation-order forcing (#229 r1) binds and forces each level of the chain. Since #229 r4 a forced
  binding that is its block's value is emitted as the value (budget parity), which removed most of the cost; what is
  left is the forcing of the other levels.
- **Pledges `distribute`** (+8.0 % CPU; memory -5.3 %). It loops over the shares. The cause has not been investigated yet.

The test writes the tables again on every run to `build/aiken-parity/measurements.md`.
