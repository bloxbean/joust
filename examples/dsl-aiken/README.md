# examples/dsl-aiken: the M1 and M2 contracts on the Aiken backend (ADR-0026 D10)

This module builds 24 `.jsc` contracts of `examples/dsl` with the optional Aiken on-chain backend: the eight of M1
(Counter2, Pledges, Vectors, Vault, Escrow, Oracle, Guards and Branches) and the sixteen of M2 (`m2` in build.gradle).
It then runs the existing scenarios against both validators. The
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

Two more test-only contracts sit beside it, for the M2 mutation run (ADR-0026 D10, #245): `Settle` and `Booth`. Neither is
deployed, shipped as an example or listed in the size table. They run on the toolchain's four-way leg
(`AikenProbeFourWayTest`) and in the mutation run's leg contracts:
- `Settle`'s arms let each check of the Aiken value library (`covers`' and `acceptable`'s recursive walks,
  `non_negative_tokens`, `value.same`, `sendable`) and each effect check (`#accept`, `#funds`, `#send`) be the only
  refusal of some call, so the groups that pair an effect check with the settle are confirmed member by member on it.
- `Booth` is Stall without its price floor: its fee can round to 0, so a sale with no fee deposit, counting the whole
  price, confirms the fee-zero pair, and `tip` deposits any amount (`deposit_tokens`' positive-quantity check).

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
none; ADR-0026 M3 brings them). The two verdicts must be equal, and so must the two lists of traces, as they are, on
every evaluation, an acceptance included (#230 review round 5, D13). That holds in both builds, since both are
`-t compact` (round 4, D7): the default build keeps the `require` keys, as JuLC does, and the traced one also names the
failing check. A refusal names the key the JVM refused with where the test states it (a builtin failure on the JVM, such
as a zero divisor, must be untraced on both). A `require` or `pay` key is tied to
its `.jsc` site through the message map: it must be a site of the method the redeemer calls.

ADR-0026 D10 (r6) adds these:
- **Rule 3.** A group is confirmed member by member. For each member, a build that keeps that member and removes the
  others must refuse on a vector that the whole group accepts. A kind whose kills are all trace or boundary kills is
  killed only when every one of its mutants, the surviving ones included, is such a confirmed member, or by rule 4's
  pair (a check with a transition mutant that breaks its contract-code mask); an ordinary group confirms its own members
  and nothing else (#234 final pass D42, D53).
- **Rule 8, the raw-context differential (`RawContexts`).** Every list and map a helper reads is edited in each arm's
  first accepted context: malformed elements before and after the match, out-of-range constructor tags, value keys
  reordered and repeated, quantities replaced, negated or zeroed, an extra last policy holding an empty token map or a later
  quantity that is zero, negative or out of range, and the M3 review's families (`RawContexts.extra`): a first input whose
  resolved output is missing or malformed, an empty outputs list or a malformed head, the script info and each redeemer's
  purpose with an extra field or an unknown constructor, and every output and input copied with an unknown datum or
  credential constructor. If Aiken accepts an edited context, JuLC must
  accept it too. Outside D12's refuse-more classes, the verdicts must be equal. The mutation run also uses these edits
  as vectors.
- **Rule 9, the static reader allow-list (`AikenReaderAllowListTest`).** The scan tokenises each module and reads every
  declaration but the tests (skipped whole), resolves imports and aliases, and fails closed on a form it cannot read.

Four facilities exist only for these runs (test code, or main code reachable from tests alone; none is reachable from a
deployment):
- `StateHarness.unpaidNegativePayouts` and its sends' twin `StateHarness.unsentNegativeSends` (#234 V208), both off by
  default and on only in mutation runs: a would-be transaction that pays or sends a negative amount leaves that output
  out, so the validators decide it (`payout.paid`, the settle's `method_value`) instead of the ledger rule on negative
  quantities (`HarnessNegativePayoutTest`, `HarnessNegativeSendTest`).
- The reference interpreter's skip hook (#245 V502). It lets the checks a predicate names pass, so FourWay can compute what
  a refused call would produce without its check: the would-be transaction the validators must refuse by that check, and
  that a mutant without it accepts. It is private to `Interpreter` (julc-state-dsl), reached only through the
  package-private `Interpreter.skipping` and julc-state-toolchain's test-only `InterpreterSkip`; `JscV2NegativePayTest`
  checks that no main source calls it. FourWay uses it only with the Aiken leg on (aikenLegTest and the mutation runs).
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

## Results (2026-12-21, m2d at #245 after review r1; every Aiken build `-t compact`, D7)

- **Verdict equality: 5,054 evaluations, 0 mismatches** (default build; the traced build gives the same 5,054, 0
  mismatches). Transactions a test built out of ledger order (268) were evaluated again in ledger order, with the same
  verdict, and 196 refusals were checked against the key the JVM refused with.
- **I8 (traces in both builds, D13): 4,130 refusals; in the traced build 2,829 compared by trace class, all equal, and
  the 243 traced require refusals each tied to their one `.jsc` site** (no key repeats within a method); 1,301 are
  untraced on both legs (a failing `expect` or builtin, which no check names). The default build compares the 243 keyed
  refusals (the require keys are kept in every build).
- **Rule 8 (raw contexts): 11,101 edited contexts over 54 arms of 9 contracts, 0 accepted by the Aiken validator
  alone** (the 17 more since r1: the lists inside each redeemer's value, #245 C87). 36 are refused by it alone, all in D12 class 2 (the own state's datum under another constructor, which
  Aiken's typed decode refuses and JuLC's field reads pass). The M2 contracts' edits run on the toolchain's four-way legs.
- **Four-way leg (`aikenLegTest`, both builds): 24,904 contexts over 25 contracts (the two test-only probes included), 0
  mismatches** (none failed, aborted or skipped). Its rule 8: 31,650 edited contexts over 141 arms, 0 accepted by the
  Aiken validator alone, 89 refused by it alone, all in a D12 refuse-more class. Raw I8 (#245 C86): 14,253 edits refused
  by both naming the same check (default build; traced: 14,221, and 32 D12 class 2 crossed cases). I8 against the JVM
  (#245 C85): 501 calls refused by a require on the JVM name it on the JuLC validator, 263 on the Aiken validator too;
  8 are refused by both before any require (r22: Coins, Dex and Treasury by the ledger's rule on negative quantities,
  Ledger, Token and Shelf by the JuLC validator untraced, `MerkleMaps.missing`), compared Aiken against JuLC trace list
  for trace list. Both legs take each
  contract's arms from its description (D44: every arm edited, every required list under every arm kind).
- **Mutants (traced, M1 and M2 scope, 27 contracts with the probes, after review r1): 1,165 mutants (1,056 single:
  556 validator checks, 283 support-library checks, 217 transition requires; 109 groups), 947 killed, 109 survived, all
  109 listed as equivalent in `D10Lists`; 0 D10 problems, 0 that did not compile, 0 broken runs.** 842 are killed by a
  verdict, 90 by a trace class alone, 15 by a support-library unit test alone; 109 group mutants, all killed by a verdict
  with every member confirmed. Since r1 (#245 C80, C81) the inventory holds every literal failure site of a transitions
  module, every conjunct of `j__settle` (53 settle mutants over 10 contracts) and every reachable support check, multi-line
  ones and tuple-returning helpers included; the test-only probes' `Settle.site` and `Booth.tip2`, FourWay's deposit
  attacks and `AikenLeg.OWN_AS` (a counterfactual own hash, for `made_all`'s `not_self`) decide the new ones. Every `#pay`, `#funds` and `#send` instance is a confirmed member of a group killed by a verdict
  (#234 V208), except three checks whose entries state, each with its argument, that no group can exist (D63: Wards
  `spread`'s literal pay, Tipper `refund`'s literal bonus, Coins `probe`'s `accept(funds.received)`; Dex
  `swapAdaForToken`'s send is now the confirmed group `send-Dex-swapAda`, #245 C82/V500). Rule 3 covers every mutant of a kind whose kills are all trace or boundary kills, the surviving ones
  included (#234 final pass D53): `#pay`, `#funds` and `#send` can have no verdict kill, as `payout.paid` and the settle
  check what each of them checks after every instance, by construction, so they are DEAD exemptions whose groups are
  confirmed member by member (`pay-Probe` and `settle-*` on the test-only probes, where no contract code masks them, and
  the `pay-*`, `funds-*` and `send-*` pairs on Pledges, Vectors, Branches, Coins, Dex and Wards). The groups that pair an
  effect check with the settle are confirmed on the probe Settle (`settle-take1`, `same-take1`, `settle-give`,
  `sendable-give`), the fee-zero pair on the probe Booth (`booth-fee-zero`, `deposit-q-tip`); the value library's
  recursive walks are killed by a verdict there (and Stash's later-policy params for `ledger_policies`). `mintable`'s
  length conjunct is the confirmed group `mintable-Coins-forge` (r21: every LEDGER or BUILTIN exemption records its
  mask, and a check-masked condition is a group, #245 C84); `effects.by_action`'s non-empty name is DEAD
  (`lifecycle_token_of` returns only a reserved name). The rule-4 recheck of the LEDGER exemptions (`context.forced`,
  `is_finite`'s guard, `credential_tag`'s guard, the `effects.is_tag` guards) evaluated each mutant on rule 8's edits:
  none accepts what the original refuses. The raw baseline cache gave what a cold evaluation gives on all 11,012
  edits rechecked (D43).
- **Rule 9 (reader allow-list): 68 sites over every module of the kept project** (the 17 support modules and the 27
  contracts' validators and transitions; 5 more since r1, from #245 C89's tuple scan), each on the allow-list with its reason; the scan reads every declaration but
  the tests (D54), and fails closed on a binding it cannot follow (D66, V211: a constructor, record or list pattern, a
  nested tuple, an `expect`, or a `when` subject holding an empty list).
- **DevKit.** Counter2 (deploy, two increments, reset, close) and Oracle (deploy, post, close) ran through
  `AikenDevnetTest`. Vault and Escrow ran through their examples' own DevKit flows. The node evaluated the Aiken scripts.
  `AikenDevnetM2Test` (#245 V501) ran with DevKit up: Coins, Council, Crowdfund, Treasury, Stall with its Pot, and Kiosk
  with its Oracle, 6 of 6 in the default build (the gate: DevKit is about deployable builds). In the traced build 6 of
  6, Coins as an expected refusal: the traced Coins script, params applied, is 15,626 bytes, which the runtime refuses as
  a reference script (the 15,000-byte bound, unconditional since f93dfae4); the test pins the runtime's message.

### Script sizes (bytes, flat-encoded, default build)

Measured with JuLC 0.1.0-pre21-rc1. JuLC 0.1.0-pre24 shrank every JuLC script: the 24 contracts now total 133,818
bytes with JuLC against 163,245 with Aiken, and JuLC is smaller on all 24
([the impact report](../../docs/research/julc-0.1.0-pre24-impact.md)). The table below is kept for the Aiken column
and the history; re-measure before quoting a JuLC figure.

| Contract | JuLC bytes | Aiken bytes | Change |
|---|---:|---:|---:|
| Counter2 | 4,319 | 3,511 | -18.7 % |
| Pledges | 6,562 | 5,624 | -14.3 % |
| Vectors | 6,188 | 5,220 | -15.6 % |
| Vault | 4,936 | 4,186 | -15.2 % |
| Escrow | 4,612 | 3,864 | -16.2 % |
| Oracle | 4,398 | 3,552 | -19.2 % |
| Guards | 3,323 | 2,883 | -13.2 % |
| Branches | 4,993 | 4,514 | -9.6 % |
| Crowdfund | 6,287 | 5,790 | -7.9 % |
| StdBytes | 6,205 | 5,375 | -13.4 % |
| Coins | 12,438 | 14,002 | +12.6 % |
| Wards | 11,630 | 12,400 | +6.6 % |
| Dex | 10,995 | 12,159 | +10.6 % |
| Pot | 7,504 | 6,906 | -8.0 % |
| Council | 8,187 | 7,395 | -9.7 % |
| Ratio | 2,620 | 2,052 | -21.7 % |
| Stash | 3,051 | 4,074 | +33.5 % |
| StashReader | 3,280 | 3,955 | +20.6 % |
| Tips | 9,457 | 10,472 | +10.7 % |
| Tipper | 10,383 | 13,197 | +27.1 % |
| Stall | 7,820 | 7,523 | -3.8 % |
| Kiosk | 4,930 | 4,494 | -8.8 % |
| Inbox | 12,345 | 12,673 | +2.7 % |
| Treasury | 7,782 | 6,997 | -10.1 % |
| **total** | 164,245 | 162,818 | -0.9 % |

Coins, Wards, Dex, Tips, Tipper, Stash, StashReader and Inbox are larger on Aiken: their value and send checks read
every token map whole, as JuLC's twins do, and decode each entry where JuLC decodes it. Every script is under the
runtime's 15,000-byte reference-script bound (Coins, the largest, 14,002 bytes); a traced build is for evaluation only
(`EvaluationScripts`). The require keys (D7) cost 3.8 % over `-t silent` in total (the measurements report has the
per-contract table).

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

Of the 41 calls, 25 cost more CPU on Aiken and 8 more memory (`Walk(40)`, `distribute`, and the six destroys and
refunds that pay: `close`, `refund`, `release`). Every call carries its require keys (D7: about 48,000 CPU and 300
memory units against `-t silent`). The rest of the growth since the previous table comes from the processor changes
merged since (#238 r7 to r10: every check computed where JuLC computes it, the send freshness loop strict): the calls
that pay grew most, as `payout.paid` reads every output for every payout and decodes each output's credential and
datum, as JuLC's `paysKey` and `taggedWith` do. The JuLC figures did not move. Correctness comes first here: a cheaper
read that skipped an output JuLC refuses would let Aiken accept a transaction JuLC refuses. Since the previous table, the
M1 processor changes merged through #242 (#238 r8, among them the continuing output's reference-script check and one
`datum && datumFits` conjunct) cost each continuing action about 1.03 million CPU and 4,300 memory units, and each
destroy about 0.54 million and 2,300; each init costs about 0.47 million CPU and 2,000 memory units less.

- **Branches `walk`** (`Walk(40)`: +31.8 % CPU, +18.6 % memory). `steps` is a recursive nine-branch `if` chain, and the
  emitter's evaluation-order forcing binds and forces each level of the chain (a forced binding that is its block's
  value is emitted as the value since #229 r4), plus the strict reads.
- **Pledges `distribute`** (+31.7 % CPU, +18.2 % memory). It loops over the shares and pays each one, so `payout.paid`
  reads every output once per share. The cause beyond that has not been investigated yet.

The test writes the tables again on every run to `build/aiken-parity/measurements.md`.
