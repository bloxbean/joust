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
| `AikenParityTest` | I6 (descriptions, clients, generated Java and message maps equal, except the backend field and the marker), I1 (wire shapes), I5 (one script, the blueprint's), I4 (two fresh offline builds give the same hashes as the build records), and the verdict summary. |
| `AikenHashFixtureTest` | I4's pin: every contract's script hash, of the default and of the traced build (both `-t compact` since #230 review round 4, D7; the traced one also calls `debug.check`), equals `fixtures/aiken/m1.json`; the run's own level is also checked against its build records. |
| `AikenMutationTest` | I7: each validator check (switched off where it is computed), each check inside the support library (every conjunct and `&&` operand, each refusal guard of every function a contract calls, including the `.jsc` adapters in `bytes`, `math`, `list`, `crypto` and `time`, and rewrites that move each boundary by one) and each transition require is switched off in turn. A mutant is killed only by a run in which the two validators disagree on its contract's ledger-ordered context; a run that fails otherwise, evaluates nothing, or meets a context that evaluates otherwise out of ledger order without such a disagreement, fails the test. A killed mutant's out-of-order contexts that it evaluates otherwise as built are listed (the mutant's own difference, on contexts no ledger admits); the unmutated validators may have none. Every mutant must be killed or justified as equivalent. |
| `AikenDevnetTest`, `VaultDevnetAikenTest`, `EscrowDevnetAikenTest` | The Aiken scripts on Yaci DevKit, through the generated clients. The policy ids are the Aiken scripts' hashes. |

`AikenLegs` makes every evaluation run on both validators. The testkit's harness evaluates the Aiken script, and an
observer (`StateHarness.observer`) evaluates `examples/dsl`'s JuLC script on the same transaction. Both contexts are in
ledger order (`ScriptContexts.ledgerOrdered`: a test that built a value out of order is evaluated again in order), and
the JuLC one is retargeted only where the ledger puts the script's own hash (`ScriptContexts.retarget`: policy ids,
script credentials, purposes), never in a redeemer or a datum. Retargeting refuses what it cannot do faithfully: a map
holding both hashes, and the script's hash in a certificate, a vote, a proposal or their purposes (M1's contracts have
none; ADR-0026 M3 brings them). The two verdicts must be equal, and so must the two lists of traces, as they are, on
every evaluation, an acceptance included (#230 review round 5, D13). That holds in both builds, since both are
`-t compact` (round 4, D7): the default build keeps the `require` keys, as JuLC does, and the traced one also names the
failing check. A refusal names the key the JVM refused with where the test states it (a builtin failure on the JVM, such
as a zero divisor, must be untraced on both). A `require` or `pay` key is tied to
its `.jsc` site through the message map: it must be a site of the method the redeemer calls.

ADR-0026 D10 (r6) adds these:
- **Rule 3.** A group is confirmed member by member. For each member, a build that keeps that member and removes the
  others must refuse on a vector that the whole group accepts.
- **Rule 8, the raw-context differential (`RawContexts`).** Every list and map a helper reads is edited in each arm's
  first accepted context: malformed elements before and after the match, out-of-range constructor tags, value keys
  reordered and repeated, and quantities replaced, negated or zeroed. If Aiken accepts an edited context, JuLC must
  accept it too. Outside D12's refuse-more classes, the verdicts must be equal. The mutation run also uses these edits
  as vectors.
- **Rule 9, the static reader allow-list (`AikenReaderAllowListTest`).**

Two harness facilities exist only for these runs (test code; neither is reachable from a deployment):
- `StateHarness.unpaidNegativePayouts`.
- `EvaluationScripts.forEvaluationOnly(spec, params)` (julc-state-testkit). It applies a traced (debug) Aiken build's
  params with no size bound, so the harness can evaluate a script over the 15,000-byte reference-script bound: the traced
  compact Coins script is 15,610 bytes after m2b r8. The runtime has no such way: `StateContractHandle.scriptFor` refuses
  every applied script over the bound (`ReferenceScriptBoundTest`). Only the Aiken legs use the helper, and only in
  traced runs; a default build, and every JuLC leg, is applied through the runtime and held to the bound. Every default
  script is under it, the largest Coins at 13,967 bytes.

Outside this module, `:julc-state-toolchain:aikenLegTest` runs the M1 contracts' four- and five-way tests with the Aiken
validator evaluated on every context the JuLC validator evaluates, and the plugin's `AikenConsumerTest` builds
Counter2.jsc through `joust { onchain = 'aiken' }` and checks its hash against `fixtures/aiken/m1.json`. CI runs all of
it in the `aiken` job (`.github/ci/check-aiken-parity.py` checks that it ran and prints the leg count), and the DevKit
tests in a DevKit shard.

## Results (2026-12-20, emitter #229 r5, processor #230 r4 with the evaluation-order fix, review r3 of #234; #238 r6 merged at #242 r2)

- **Verdict equality: 4,796 evaluations, 0 mismatches.** Branches 713, Counter2 98, Escrow 112, Guards 408, Oracle 122,
  Pledges 178, Probe 317, Vault 125, Vectors 2,723. Every contract has accepted and refused transactions. Transactions a
  test built out of ledger order (267) were evaluated again in ledger order, with the same verdict. With
  `-Pjoust.traces` (both validators traced, Aiken at `-t compact`): the same 4,796 evaluations, 0 mismatches. Of 3,917
  refusals, 2,774 were compared by trace class, all equal, 196 of them against the key the JVM refused with, and 225
  `require` or `pay` keys were tied to their one `.jsc` site in the called method (no key repeats within a method), and
  every other traced name is a check of the called arm (read from the traced validator); the other 1,143 are untraced on both legs (a failing `expect` or builtin, which no check names). The mutants give the
  same result on the traced validators.
- **Four-way leg (`aikenLegTest`): 978 contexts, 0 mismatches.** Branches 48, Counter2 22, Escrow 270, Oracle 77,
  Pledges 86, Vault 183, Vectors 292; 25 four-way tests (JscV2FourWayTest 7, JscV2M1cFourWayTest 6,
  JscV2M2cFourWayTest 9, JscV2M1eR2BuildTest 3), none aborted or skipped.
- **Mutants: 300 (181 validator checks, 67 support-library checks, 52 transition requires).** 260 were killed and 40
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
  - Four weakening rewrites of ledger invariants: `instance.id_of` with a quantity `>= 1`, `instance.burns_one` with a
    quantity `< 0`, `instance.unique_output_with` with `[output, ..]` and `instance.is_instance_token` with a length of 30 or
    more. They would differ only on a transaction the ledger does not admit: a second instance token, a mint the policy
    did not approve, or an instance name that is not 32 bytes (the policy mints no other).
  - `bytes.byte_at`'s three guards (3 mutants). `builtin.index_bytearray` refuses the same indices; the guards only name
    the refusal, which the traced runs compare.
- **DevKit.** Counter2 (deploy, two increments, reset, close) and Oracle (deploy, post, close) ran through
  `AikenDevnetTest`. Vault and Escrow ran through their examples' own DevKit flows. The node evaluated the Aiken scripts.

### Script sizes (bytes, flat-encoded)

| Contract | JuLC | Aiken | Change |
|---|---:|---:|---:|
| Counter2 | 4,319 | 3,067 | -29.0 % |
| Pledges | 6,562 | 4,732 | -27.9 % |
| Vectors | 6,188 | 4,615 | -25.4 % |
| Vault | 4,936 | 3,580 | -27.5 % |
| Escrow | 4,612 | 3,182 | -31.0 % |
| Oracle | 4,398 | 3,067 | -30.3 % |
| Guards | 3,323 | 2,432 | -26.8 % |
| Branches | 4,993 | 3,977 | -20.3 % |
| **total** | 39,331 | 28,652 | -27.2 % |

Since #230's evaluation-order fix a check is forced at JuLC's position (so that a traced refusal names the check JuLC
names). Since #238 (m2b, f0e2dac8) only the checks that can fail are forced as bindings; the others stay in the arm's
conjunction, which brought the total back near the 26,611 bytes it was before #230. Since da83b855 ledger values are
read by key (`instance.ledger_lovelace`, `ledger_quantity`, `ledger_tokens`). Since #238 r5 and r6 (merged into #242
at r2) the support library reads transaction lists as JuLC reads them: every input, output and payout is visited with
no early exit (folds, not `list.any`/`list.all`), and credentials, datums and token maps are decoded only where JuLC's
twins decode them, and always there. That took the total from 27,256 to 28,652 bytes.

### Budgets

Each row is a recorded input, measured on the same script context on both validators: the call's first accepted
evaluation in its contract's first scenario class (by test method name, then in the method's own order, so no test order
changes it; a filtered run first runs every scenario method that did not run, #230 review round 4, D11), or a named
input where a call's paths cost very differently (`Walk(0)` and `Walk(40)`: `steps` recurses once
per step). The input column names the test and the first 6 bytes of the SHA-256 of the context's CBOR. The test-only
Probe is left out here (it is in the measurements report).

| Contract | Call | JuLC CPU | Aiken CPU | CPU | JuLC mem | Aiken mem | Mem |
|---|---|---:|---:|---:|---:|---:|---:|
| Branches | CreateInstance | 82,772,680 | 72,912,472 | -11.9 % | 247,995 | 168,999 | -31.9 % |
| Branches | Grade | 72,392,897 | 67,107,099 | -7.3 % | 207,078 | 154,026 | -25.6 % |
| Branches | Power | 96,724,032 | 72,372,125 | -25.2 % | 298,503 | 171,821 | -42.4 % |
| Branches | Settle | 145,079,978 | 161,012,511 | +11.0 % | 445,471 | 423,984 | -4.8 % |
| Branches | Walk | 126,365,596 | 161,524,162 | +27.8 % | 430,229 | 490,035 | +13.9 % |
| Counter2 | BurnInstance | 17,409,960 | 12,020,726 | -31.0 % | 61,488 | 35,828 | -41.7 % |
| Counter2 | Close | 89,890,835 | 96,208,850 | +7.0 % | 289,365 | 260,849 | -9.9 % |
| Counter2 | CreateInstance | 82,788,680 | 73,248,472 | -11.5 % | 248,095 | 171,099 | -31.0 % |
| Counter2 | Increment | 70,433,724 | 65,467,534 | -7.1 % | 195,229 | 147,969 | -24.2 % |
| Counter2 | Reset | 71,102,726 | 67,636,496 | -4.9 % | 197,149 | 154,791 | -21.5 % |
| Escrow | BurnInstance | 17,553,960 | 11,956,726 | -31.9 % | 62,388 | 35,428 | -43.2 % |
| Escrow | CreateInstance | 99,561,161 | 84,492,244 | -15.1 % | 291,934 | 189,921 | -34.9 % |
| Escrow | Refund | 90,998,833 | 98,075,826 | +7.8 % | 291,496 | 265,853 | -8.8 % |
| Escrow | Release | 88,175,821 | 94,654,844 | +7.3 % | 283,621 | 256,748 | -9.5 % |
| Guards | Check | 69,044,463 | 65,584,136 | -5.0 % | 189,335 | 148,544 | -21.5 % |
| Guards | CreateInstance | 82,772,680 | 72,544,472 | -12.4 % | 247,995 | 166,699 | -32.8 % |
| Guards | Set | 68,468,081 | 64,826,906 | -5.3 % | 186,533 | 145,971 | -21.7 % |
| Oracle | BurnInstance | 17,457,960 | 12,020,726 | -31.1 % | 61,788 | 35,828 | -42.0 % |
| Oracle | Close | 89,435,176 | 95,606,317 | +6.9 % | 287,800 | 258,577 | -10.2 % |
| Oracle | CreateInstance | 88,088,236 | 76,562,309 | -13.1 % | 262,248 | 177,560 | -32.3 % |
| Oracle | Post | 98,088,826 | 93,534,930 | -4.6 % | 286,174 | 222,003 | -22.4 % |
| Pledges | BurnInstance | 18,321,960 | 12,276,726 | -33.0 % | 67,188 | 37,428 | -44.3 % |
| Pledges | CreateInstance | 131,639,460 | 111,399,889 | -15.4 % | 386,770 | 257,066 | -33.5 % |
| Pledges | Distribute | 165,536,307 | 220,200,188 | +33.0 % | 540,343 | 624,387 | +15.6 % |
| Pledges | Pledge | 116,388,417 | 120,355,448 | +3.4 % | 298,695 | 260,965 | -12.6 % |
| Pledges | Reassign | 108,261,650 | 109,902,212 | +1.5 % | 284,404 | 232,389 | -18.3 % |
| Pledges | SetBacker | 97,830,717 | 100,593,918 | +2.8 % | 237,992 | 208,850 | -12.2 % |
| Vault | BurnInstance | 17,505,960 | 12,084,726 | -31.0 % | 62,088 | 36,228 | -41.7 % |
| Vault | Close | 93,416,214 | 100,556,599 | +7.6 % | 300,612 | 273,913 | -8.9 % |
| Vault | CreateInstance | 88,848,087 | 77,322,160 | -13.0 % | 264,540 | 179,852 | -32.0 % |
| Vault | Deposit | 94,761,620 | 91,744,341 | -3.2 % | 273,941 | 217,486 | -20.6 % |
| Vault | Withdraw | 134,060,533 | 139,506,341 | +4.1 % | 403,679 | 355,060 | -12.0 % |
| Vectors | BurnInstance | 17,409,960 | 11,988,726 | -31.1 % | 61,488 | 35,628 | -42.1 % |
| Vectors | Close | 88,753,222 | 99,049,206 | +11.6 % | 289,199 | 273,926 | -5.3 % |
| Vectors | CreateInstance | 90,758,969 | 80,755,192 | -11.0 % | 252,799 | 173,447 | -31.4 % |
| Vectors | Cut | 88,951,859 | 85,440,679 | -3.9 % | 236,613 | 191,647 | -19.0 % |
| Vectors | Divide | 85,282,766 | 83,924,837 | -1.6 % | 221,550 | 185,544 | -16.3 % |
| Vectors | Flag | 93,804,318 | 92,495,018 | -1.4 % | 247,246 | 202,046 | -18.3 % |
| Vectors | Give | 110,456,732 | 117,752,665 | +6.6 % | 308,796 | 285,793 | -7.4 % |
| Vectors | Pick | 87,076,008 | 84,530,916 | -2.9 % | 228,317 | 186,481 | -18.3 % |

Every call costs less memory on Aiken except two (`walk`, `distribute`); 14 of the 40 calls cost more CPU. Against the
previous measurement (#242 r1) a spend costs about 10.6 million CPU units more on Aiken, a create about 5.5 million and
a burn 0.2 million, from the strict list reads above (#238 r5, r6): the inputs, the outputs and the token maps are read whole, as JuLC reads them, where Aiken's
`list.any` stopped at the first match. The calls that pay (`close`, `refund`, `release`, `withdraw`, `settle`, `give`,
`distribute`) grew most (17 to 41 million): `payout.paid` reads every output for every payout and decodes each output's credential and
datum, as JuLC's `paysKey` and `taggedWith` do. The JuLC figures did not move. Correctness comes first here: a cheaper
read that skipped an output JuLC refuses would let Aiken accept a transaction JuLC refuses.

- **Branches `walk`** (+27.8 % CPU, +13.9 % memory; +173 % CPU before #229 r4). `steps` is a recursive nine-branch `if`
  chain. The emitter's evaluation-order forcing (#229 r1) binds and forces each level of the chain. Since #229 r4 a
  forced binding that is its block's value is emitted as the value (budget parity), which removed most of the cost;
  what is left is the forcing of the other levels, plus the strict reads.
- **Pledges `distribute`** (+33.0 % CPU, +15.6 % memory). It loops over the shares and pays each one, so `payout.paid`
  reads every output once per share. The cause beyond that has not been investigated yet.

The test writes the tables again on every run to `build/aiken-parity/measurements.md`.
