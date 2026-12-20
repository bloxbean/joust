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
  others must refuse on a vector that the whole group accepts.
- **Rule 8, the raw-context differential (`RawContexts`).** Every list and map a helper reads is edited in each arm's
  first accepted context: malformed elements before and after the match, out-of-range constructor tags, value keys
  reordered and repeated, quantities replaced, negated or zeroed, an extra last policy holding an empty token map or a later
  quantity that is zero, negative or out of range, and the M3 review's families (`RawContexts.extra`): a first input whose
  resolved output is missing or malformed, an empty outputs list or a malformed head, the script info and each redeemer's
  purpose with an extra field or an unknown constructor, and every output and input copied with an unknown datum or
  credential constructor. If Aiken accepts an edited context, JuLC must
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

## Results (2026-12-21, m2d at #245 with #242 r3 merged; every Aiken build `-t compact`, D7)

- **Verdict equality: 5,030 evaluations, 0 mismatches** (default build; the traced build gives the same 5,030, 0
  mismatches). Transactions a test built out of ledger order (271) were evaluated again in ledger order, with the same
  verdict, and 196 refusals were checked against the key the JVM refused with.
- **I8 (traces in both builds, D13): 4,115 refusals, 232 compared by trace class, all equal and all 232 tied to their
  one `.jsc` site** (no key repeats within a method); the other 3,883 are untraced on both legs (a failing `expect` or
  builtin, which no check names).
- **Rule 8 (raw contexts): 10,542 edited contexts over 54 arms of 9 contracts, 0 accepted by the Aiken validator
  alone.** 36 are refused by it alone, all in D12 class 2 (the own state's datum under another constructor, which
  Aiken's typed decode refuses and JuLC's field reads pass). The M2 contracts' edits run on the toolchain's four-way legs.
- **Four-way leg (`aikenLegTest`): 24,382 contexts over 25 contracts (the two test-only probes included), 0
  mismatches**, from 53 four-way tests (none failed, aborted or skipped). Its rule 8: 28,782 edited contexts over 138
  arms, 0 accepted by the Aiken validator alone, 77 refused by it alone, all in D12 class 2.
- **Mutants (tr25: traced, M1 and M2 scope, 27 contracts with the probes): 923 mutants, 779 killed, 144 survived, all
  144 listed as equivalent in `D10Lists`; 0 D10 problems.** 731 are killed by a verdict, 42 by a trace class alone, 6 by
  a support-library unit test alone; 19 group mutants, all killed by a verdict with every member confirmed. The groups
  that pair an effect check with the settle are confirmed on the probe Settle (`settle-take1`, `same-take1`,
  `settle-give`, `sendable-give`), the fee-zero pair on the probe Booth (`booth-fee-zero`, `deposit-q-tip`); the value
  library's recursive walks are killed by a verdict there (and Stash's later-policy params for `ledger_policies`).
  `mintable`'s length conjunct is a BUILTIN exemption: `mint_add` refuses a name over 32 bytes at once on every `#mint`
  path (`value.ak#mint_add_refuses_a_name_over_32_bytes`). The rule-4 recheck of the LEDGER exemptions
  (`context.forced`, `is_finite`'s guard, `credential_tag`'s guard, the `effects.is_tag` guards) evaluated each mutant
  on rule 8's edits: none accepts what the original refuses.
- **DevKit.** Counter2 (deploy, two increments, reset, close) and Oracle (deploy, post, close) ran through
  `AikenDevnetTest`. Vault and Escrow ran through their examples' own DevKit flows. The node evaluated the Aiken scripts.

### Script sizes (bytes, flat-encoded, default build)

| Contract | JuLC bytes | Aiken bytes | Change |
|---|---:|---:|---:|
| Counter2 | 4,319 | 3,487 | -19.3 % |
| Pledges | 6,562 | 5,600 | -14.7 % |
| Vectors | 6,188 | 5,195 | -16.0 % |
| Vault | 4,936 | 4,161 | -15.7 % |
| Escrow | 4,612 | 3,865 | -16.2 % |
| Oracle | 4,398 | 3,528 | -19.8 % |
| Guards | 3,323 | 2,858 | -14.0 % |
| Branches | 4,993 | 4,490 | -10.1 % |
| Crowdfund | 6,287 | 5,766 | -8.3 % |
| StdBytes | 6,205 | 5,351 | -13.8 % |
| Coins | 12,438 | 13,964 | +12.3 % |
| Wards | 11,630 | 12,362 | +6.3 % |
| Dex | 10,995 | 12,119 | +10.2 % |
| Pot | 7,504 | 6,870 | -8.4 % |
| Council | 8,187 | 7,239 | -11.6 % |
| Ratio | 2,620 | 2,028 | -22.6 % |
| Stash | 3,051 | 4,050 | +32.7 % |
| StashReader | 3,280 | 3,932 | +19.9 % |
| Tips | 9,457 | 10,434 | +10.3 % |
| Tipper | 10,383 | 13,141 | +26.6 % |
| Stall | 7,820 | 7,470 | -4.5 % |
| Kiosk | 4,930 | 4,469 | -9.4 % |
| Inbox | 12,345 | 12,636 | +2.4 % |
| Treasury | 7,782 | 6,817 | -12.4 % |
| **total** | 164,245 | 161,832 | -1.5 % |

Coins, Wards, Dex, Tips, Tipper, Stash, StashReader and Inbox are larger on Aiken: their value and send checks read
every token map whole, as JuLC's twins do, and decode each entry where JuLC decodes it. Every script is under the
runtime's 15,000-byte reference-script bound (Coins, the largest, 13,964 bytes); a traced build is for evaluation only
(`EvaluationScripts`). The require keys (D7) cost 3.9 % over `-t silent` in total (the measurements report has the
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
| Branches | CreateInstance | 82,772,680 | 82,270,513 | -0.6 % | 247,995 | 211,429 | -14.7 % | M1VectorsAikenTest#branches_elseIfChains · fb7d1ab80a2d |
| Branches | Grade | 70,888,996 | 69,008,101 | -2.7 % | 200,568 | 162,372 | -19.0 % | M1VectorsAikenTest#branches_elseIfChains · 6ed826bb32a9 |
| Branches | Power | 73,774,852 | 71,220,691 | -3.5 % | 212,653 | 171,147 | -19.5 % | M1VectorsAikenTest#branches_elseIfChains · 08383bdc5822 |
| Branches | Settle | 109,313,237 | 112,238,399 | +2.7 % | 328,521 | 292,944 | -10.8 % | M1VectorsAikenTest#branches_elseIfChains · ffe1a6034582 |
| Branches | Walk(0) | 71,028,372 | 70,209,631 | -1.2 % | 201,069 | 167,141 | -16.9 % | M1VectorsAikenTest#branches_elseIfChains · 4a0327b13914 |
| Branches | Walk(40) | 126,365,596 | 165,529,359 | +31.0 % | 430,229 | 505,797 | +17.6 % | M1VectorsAikenTest#branches_elseIfChains · 073be6299c3a |
| Counter2 | BurnInstance | 17,409,960 | 12,340,726 | -29.1 % | 61,488 | 37,828 | -38.5 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 8117a7233ba4 |
| Counter2 | Close | 89,890,835 | 103,676,109 | +15.3 % | 289,365 | 292,133 | +1.0 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · c47a6434b6c3 |
| Counter2 | CreateInstance | 82,788,680 | 82,590,513 | -0.2 % | 248,095 | 213,429 | -14.0 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 00636948176e |
| Counter2 | Increment | 70,433,724 | 69,600,731 | -1.2 % | 195,229 | 164,531 | -15.7 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · 53fc1ea4e9eb |
| Counter2 | Reset | 71,102,726 | 72,241,791 | +1.6 % | 197,149 | 173,355 | -12.1 % | Dsl2AikenTest#counter_onTheJvmAndOnChain · a719644b0cb1 |
| Escrow | BurnInstance | 17,553,960 | 12,244,726 | -30.2 % | 62,388 | 37,228 | -40.3 % | EscrowAikenTest#refund_bySeller_beforeDeadline · 50b0c62c83d7 |
| Escrow | CreateInstance | 99,561,161 | 94,040,935 | -5.5 % | 291,934 | 233,279 | -20.1 % | EscrowAikenTest#open · 158dd075173a |
| Escrow | Refund | 88,388,154 | 101,890,387 | +15.3 % | 284,622 | 286,732 | +0.7 % | EscrowAikenTest#refund_bySeller_beforeDeadline · daadf8e4e82c |
| Escrow | Release | 88,175,821 | 101,618,005 | +15.2 % | 283,621 | 285,830 | +0.8 % | EscrowAikenTest#release_byBuyer_paysTheSeller · a193dd79f3b3 |
| Guards | Check | 69,044,463 | 69,557,333 | +0.7 % | 189,335 | 164,106 | -13.3 % | GuardsAikenTest#untakenArmsAndShortCircuits_doNotRun_onTheJvmOrOnChain · 3675a1e95082 |
| Guards | CreateInstance | 82,772,680 | 81,742,513 | -1.2 % | 247,995 | 208,129 | -16.1 % | M1VectorsAikenTest#guards_untakenArmsAndShortCircuits · 6c95b35c7c5d |
| Guards | Set | 68,468,081 | 68,800,103 | +0.5 % | 186,533 | 161,533 | -13.4 % | GuardsAikenTest#untakenArmsAndShortCircuits_doNotRun_onTheJvmOrOnChain · c5220b7a35bb |
| Oracle | BurnInstance | 17,457,960 | 12,340,726 | -29.3 % | 61,788 | 37,828 | -38.8 % | M1VectorsAikenTest#oracle_initPostClose · 60312b4dc984 |
| Oracle | Close | 89,435,176 | 103,073,576 | +15.2 % | 287,800 | 289,861 | +0.7 % | M1VectorsAikenTest#oracle_initPostClose · e3a5bdfb9364 |
| Oracle | CreateInstance | 88,088,236 | 85,904,350 | -2.5 % | 262,248 | 219,890 | -16.2 % | M1VectorsAikenTest#oracle_initPostClose · cf80791e5508 |
| Oracle | Post | 98,088,826 | 102,022,713 | +4.0 % | 286,174 | 255,723 | -10.6 % | M1VectorsAikenTest#oracle_initPostClose · ea6bb1e084ff |
| Pledges | BurnInstance | 18,321,960 | 12,596,726 | -31.2 % | 67,188 | 39,428 | -41.3 % | Dsl2AikenTest#pledges_distribute_paysSharesInSourceOrder_andTheRemainder · 28a76fe78493 |
| Pledges | CreateInstance | 131,639,460 | 122,026,964 | -7.3 % | 386,770 | 303,180 | -21.6 % | Dsl2AikenTest#pledges_init_checksInputs_andHashes · df252d039ade |
| Pledges | Distribute | 165,536,307 | 217,437,985 | +31.4 % | 540,343 | 636,457 | +17.8 % | Dsl2AikenTest#pledges_distribute_paysSharesInSourceOrder_andTheRemainder · 91ce742df2d8 |
| Pledges | Pledge | 116,388,417 | 128,371,133 | +10.3 % | 298,695 | 292,683 | -2.0 % | Dsl2AikenTest#pledges_pledge_beforeTheDeadline_storesAnOption · 8a1a17863b61 |
| Pledges | Reassign | 108,261,650 | 115,213,349 | +6.4 % | 284,404 | 253,109 | -11.0 % | Dsl2AikenTest#pledges_reassign_comparesRecordsByValue_onBothSides · 2e6294cf4386 |
| Pledges | SetBacker | 97,830,717 | 105,869,886 | +8.2 % | 237,992 | 229,506 | -3.6 % | Dsl2AikenTest#pledges_setBacker_takesAnOptionInTheRedeemer · e9309e701e4e |
| Vault | BurnInstance | 17,505,960 | 12,404,726 | -29.1 % | 62,088 | 38,228 | -38.4 % | VaultAikenTest#close_afterUnlock · d10b9c3c7ffa |
| Vault | Close | 93,416,214 | 109,514,678 | +17.2 % | 300,612 | 310,992 | +3.5 % | VaultAikenTest#close_afterUnlock · b6ee0956d881 |
| Vault | CreateInstance | 88,848,087 | 86,664,201 | -2.5 % | 264,540 | 222,182 | -16.0 % | VaultAikenTest#open_withFirstDeposit · 035f16f9a6d6 |
| Vault | Deposit | 94,761,620 | 99,776,026 | +5.3 % | 273,941 | 249,304 | -9.0 % | VaultAikenTest#deposit_byAnyone · bb7895af688f |
| Vault | Withdraw | 134,060,533 | 146,931,710 | +9.6 % | 403,679 | 390,252 | -3.3 % | VaultAikenTest#withdraw_afterUnlock · 79c6a23b8cbb |
| Vectors | BurnInstance | 17,409,960 | 12,308,726 | -29.3 % | 61,488 | 37,628 | -38.8 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · c49df899bd97 |
| Vectors | Close | 88,753,222 | 106,028,367 | +19.5 % | 289,199 | 303,108 | +4.8 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 339933ea959d |
| Vectors | CreateInstance | 90,758,969 | 90,097,233 | -0.7 % | 252,799 | 215,777 | -14.6 % | M1VectorsAikenTest#vectors_bytesAtTheirDomainEdges · 3079191c3078 |
| Vectors | Cut | 88,951,859 | 89,557,876 | +0.7 % | 236,613 | 208,109 | -12.0 % | M1VectorsAikenTest#vectors_bytesAtTheirDomainEdges · 6082aff2cf43 |
| Vectors | Divide | 85,282,766 | 88,042,034 | +3.2 % | 221,550 | 202,006 | -8.8 % | M1VectorsAikenTest#vectors_integerSigns · e9d6e6225f53 |
| Vectors | Flag | 88,084,736 | 90,509,524 | +2.8 % | 230,287 | 206,720 | -10.2 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · ac6134c3c1a9 |
| Vectors | Give | 84,143,887 | 87,775,129 | +4.3 % | 227,082 | 207,573 | -8.6 % | M1VectorsAikenTest#vectors_booleanCollections_payments_andDestroy · 4bcca58767db |
| Vectors | Pick | 87,076,233 | 88,648,113 | +1.8 % | 228,317 | 202,943 | -11.1 % | M1VectorsAikenTest#vectors_anArgumentEqualToTheOwnPolicy_isNotRewritten · 72356e1a602b |

Of the 41 calls, 23 cost more CPU on Aiken and 8 more memory (`Walk(40)`, `distribute`, and the six destroys and
refunds that pay: `close`, `refund`, `release`). Every call carries its require keys (D7: about 48,000 CPU and 300
memory units against `-t silent`). The rest of the growth since the previous table comes from the processor changes
merged since (#238 r7 to r10: every check computed where JuLC computes it, the send freshness loop strict): the calls
that pay grew most, as `payout.paid` reads every output for every payout and decodes each output's credential and
datum, as JuLC's `paysKey` and `taggedWith` do. The JuLC figures did not move. Correctness comes first here: a cheaper
read that skipped an output JuLC refuses would let Aiken accept a transaction JuLC refuses.

- **Branches `walk`** (`Walk(40)`: +31.0 % CPU, +17.6 % memory). `steps` is a recursive nine-branch `if` chain, and the
  emitter's evaluation-order forcing binds and forces each level of the chain (a forced binding that is its block's
  value is emitted as the value since #229 r4), plus the strict reads.
- **Pledges `distribute`** (+31.4 % CPU, +17.8 % memory). It loops over the shares and pays each one, so `payout.paid`
  reads every output once per share. The cause beyond that has not been investigated yet.

The test writes the tables again on every run to `build/aiken-parity/measurements.md`.
