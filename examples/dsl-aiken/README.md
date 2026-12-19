# examples/dsl-aiken: the M1 contracts on the Aiken backend (ADR-0026 D10)

This module builds eight `.jsc` contracts of `examples/dsl` with the optional Aiken on-chain backend: Counter2, Pledges,
Vectors, Vault, Escrow, Oracle, Guards and Branches. It then runs the existing scenarios against both validators. The
`.jsc` files and their ABI manifests are synced from `examples/dsl` at build time (`syncJsc`), never copied into this
module. The two modules never share a class path, because their validators would share script resource names.

```bash
./gradlew :examples:dsl-aiken:test -Pjoust.aiken.required=true   # fail, rather than skip, without the pinned compiler
./gradlew :examples:dsl-aiken:test -PaikenMutants=false           # leave the mutation run out
./gradlew :examples:dsl-aiken:test -Pjoust.traces                 # both validators traced: compare refusal traces (I8)
./gradlew :examples:dsl-aiken:test -PdevnetOnly                   # the DevKit tests (Yaci DevKit up)
```

The compiler is Aiken v1.1.23. The build looks for it, in order, in `-Pjoust.aiken=<path>`, `JOUST_AIKEN`, `aiken` on
`PATH`, and aikup's `~/.aiken/bin/aiken`. Without it the module's tasks are disabled with a `[aiken] ... SKIPPED`
notice, so the default build stays green. `gradle/joust-aiken.gradle` wires the backend for this build's own modules;
it is the same wiring as the plugin's `joust { onchain = 'aiken' }`.

## What runs

| Test | What it checks |
|---|---|
| `Dsl2AikenTest`, `GuardsAikenTest`, `VaultAikenTest`, `EscrowAikenTest`, `*DescriptionAikenTest` | The scenario tests of `examples/dsl`, `examples/vault` and `examples/escrow`, copied at build time (`copyScenarios`). `StateHarness.of` becomes `AikenLegs.of`. |
| `M1VectorsAikenTest` | The toolchain's four-way vectors (Vectors, Branches) and Oracle's and Guards' calls, as transactions, each under the attack suite. |
| `M1RefusalsAikenTest` | Transactions that a validator missing one check would accept: a token of the wrong kind, an oversized initial datum, a burn redeemer that mints, every require. |
| `AikenParityTest` | I6 (descriptions, clients, generated Java and message maps equal, except the backend field and the marker), I1 (wire shapes), I5 (one script, the blueprint's), I4 (two fresh offline builds give `fixtures/aiken/m1.json`), and the verdict summary. |
| `AikenMutationTest` | I7: each validator conjunct, support-library check and transition require is switched off in turn. Every mutant must be killed or justified as equivalent. |
| `AikenDevnetTest`, `VaultDevnetAikenTest`, `EscrowDevnetAikenTest` | The Aiken scripts on Yaci DevKit, through the generated clients. The policy ids are the Aiken scripts' hashes. |

`AikenLegs` makes every evaluation run on both validators. The testkit's harness evaluates the Aiken script, and an
observer (`StateHarness.observer`) evaluates `examples/dsl`'s JuLC script on the same script context. The only change
is that the script's own hash is replaced (value maps are sorted again). The two verdicts must be equal. When both
sides are traced, the refusal's trace class must match too.

## Results (2026-12-20, emitter #229 r2, processor #230 r1)

- **Verdict equality: 4,113 evaluations, 0 mismatches.** Branches 702, Counter2 96, Escrow 108, Guards 408, Oracle 119,
  Pledges 172, Vault 122, Vectors 2,386. Every contract has accepted and refused transactions. With `-Pjoust.traces`
  2,156 refusals were compared by trace class, with 0 mismatches.
- **Mutants: 223 (164 validator conjuncts, 15 support-library checks, 44 transition requires).** 195 were killed and 28
  survived, all justified as equivalent in `AikenMutationTest.EQUIVALENT`. None failed to compile. The equivalent ones:
  - Destroy arms, `allocated:in+received` (7 mutants). Every M1 destroy pays exactly `ctx.balance`, and `context.verify`
    binds the balance to the input's lovelace and `received` to 0.
  - `mint:CreateInstance datumFits` for the four inits without arguments (4 mutants). Their initial datum is under 50
    bytes. The inits with unbounded arguments are killed.
  - `context.ends_at_or_before` (1 mutant). No M1 validator uses it.
  - The generated `#pay` requires (16 mutants). `payout.paid` refuses every payout that is not positive.
- **DevKit.** Counter2 (deploy, two increments, reset, close) and Oracle (deploy, post, close) ran through
  `AikenDevnetTest`. Vault and Escrow ran through their examples' own DevKit flows. The node evaluated the Aiken scripts.

### Script sizes (bytes, flat-encoded)

| Contract | JuLC | Aiken | Change |
|---|---:|---:|---:|
| Counter2 | 4,319 | 2,794 | -35.3 % |
| Pledges | 6,562 | 4,417 | -32.7 % |
| Vectors | 6,188 | 4,307 | -30.4 % |
| Vault | 4,936 | 3,310 | -32.9 % |
| Escrow | 4,612 | 2,941 | -36.2 % |
| Oracle | 4,398 | 2,814 | -36.0 % |
| Guards | 3,323 | 2,363 | -28.9 % |
| Branches | 4,993 | 3,822 | -23.5 % |
| **total** | 39,331 | 26,768 | -31.9 % |

### Budgets

Each row is the first accepted evaluation of each call, measured on the same script context on both validators.

| Contract | Call | JuLC CPU | Aiken CPU | CPU | JuLC mem | Aiken mem | Mem |
|---|---|---:|---:|---:|---:|---:|---:|
| Branches | CreateInstance | 82,772,680 | 66,995,695 | -19.1 % | 247,995 | 161,604 | -34.8 % |
| Branches | Grade | 72,392,897 | 57,807,080 | -20.1 % | 207,078 | 152,270 | -26.5 % |
| Branches | Power | 96,724,032 | 63,072,106 | -34.8 % | 298,503 | 170,065 | -43.0 % |
| Branches | Settle | 145,079,978 | 131,366,591 | -9.5 % | 445,471 | 363,488 | -18.4 % |
| Branches | Walk | 126,365,596 | 344,927,010 | +173.0 % | 430,229 | 1,332,164 | +209.6 % |
| Counter2 | BurnInstance | 17,409,960 | 12,172,473 | -30.1 % | 61,488 | 40,090 | -34.8 % |
| Counter2 | Close | 89,890,835 | 80,776,606 | -10.1 % | 289,365 | 241,110 | -16.7 % |
| Counter2 | CreateInstance | 82,788,680 | 67,283,695 | -18.7 % | 248,095 | 163,404 | -34.1 % |
| Counter2 | Increment | 70,433,724 | 56,119,515 | -20.3 % | 195,229 | 145,913 | -25.3 % |
| Counter2 | Reset | 71,102,726 | 57,769,820 | -18.8 % | 197,149 | 150,771 | -23.5 % |
| Escrow | BurnInstance | 17,553,960 | 12,076,473 | -31.2 % | 62,388 | 39,490 | -36.7 % |
| Escrow | CreateInstance | 99,561,161 | 78,591,467 | -21.1 % | 291,934 | 182,626 | -37.4 % |
| Escrow | Refund | 90,998,833 | 83,162,239 | -8.6 % | 291,496 | 248,078 | -14.9 % |
| Escrow | Release | 88,175,821 | 79,741,257 | -9.6 % | 283,621 | 238,973 | -15.7 % |
| Guards | Check | 69,044,463 | 56,316,117 | -18.4 % | 189,335 | 146,988 | -22.4 % |
| Guards | CreateInstance | 82,772,680 | 66,883,695 | -19.2 % | 247,995 | 160,904 | -35.1 % |
| Guards | Set | 68,468,081 | 55,558,887 | -18.9 % | 186,533 | 144,415 | -22.6 % |
| Oracle | BurnInstance | 17,457,960 | 12,108,473 | -30.6 % | 61,788 | 39,690 | -35.8 % |
| Oracle | Close | 89,435,176 | 80,174,073 | -10.4 % | 287,800 | 238,838 | -17.0 % |
| Oracle | CreateInstance | 88,088,236 | 70,565,532 | -19.9 % | 262,248 | 169,665 | -35.3 % |
| Oracle | Post | 98,088,826 | 83,213,597 | -15.2 % | 286,174 | 216,419 | -24.4 % |
| Pledges | BurnInstance | 18,321,960 | 12,508,473 | -31.7 % | 67,188 | 42,190 | -37.2 % |
| Pledges | CreateInstance | 131,639,460 | 105,483,112 | -19.9 % | 386,770 | 249,671 | -35.4 % |
| Pledges | Distribute | 165,536,307 | 182,918,442 | +10.5 % | 540,343 | 531,812 | -1.6 % |
| Pledges | Pledge | 116,388,417 | 110,568,772 | -5.0 % | 298,695 | 257,445 | -13.8 % |
| Pledges | Reassign | 108,261,650 | 100,115,536 | -7.5 % | 284,404 | 228,869 | -19.5 % |
| Pledges | SetBacker | 97,830,717 | 90,807,242 | -7.2 % | 237,992 | 205,330 | -13.7 % |
| Vault | BurnInstance | 17,505,960 | 12,236,473 | -30.1 % | 62,088 | 40,490 | -34.8 % |
| Vault | Close | 93,416,214 | 85,108,355 | -8.9 % | 300,612 | 254,074 | -15.5 % |
| Vault | CreateInstance | 88,848,087 | 71,357,383 | -19.7 % | 264,540 | 172,157 | -34.9 % |
| Vault | Deposit | 94,761,620 | 81,861,665 | -13.6 % | 273,941 | 213,366 | -22.1 % |
| Vault | Withdraw | 134,060,533 | 120,817,013 | -9.9 % | 403,679 | 328,051 | -18.7 % |
| Vectors | BurnInstance | 17,409,960 | 12,188,473 | -30.0 % | 61,488 | 40,190 | -34.6 % |
| Vectors | Close | 88,753,222 | 84,167,619 | -5.2 % | 289,199 | 256,351 | -11.4 % |
| Vectors | CreateInstance | 90,758,969 | 74,838,415 | -17.5 % | 252,799 | 166,052 | -34.3 % |
| Vectors | Cut | 88,951,859 | 76,124,660 | -14.4 % | 236,613 | 189,791 | -19.8 % |
| Vectors | Divide | 85,282,766 | 74,608,818 | -12.5 % | 221,550 | 183,688 | -17.1 % |
| Vectors | Flag | 93,804,318 | 83,178,999 | -11.3 % | 247,246 | 200,190 | -19.0 % |
| Vectors | Give | 110,456,732 | 100,148,651 | -9.3 % | 308,796 | 263,012 | -14.8 % |
| Vectors | Pick | 87,076,008 | 75,214,897 | -13.6 % | 228,317 | 184,625 | -19.1 % |

Two calls cost more on Aiken.

- **Branches `walk`** (+173 % CPU, +210 % memory). `steps` is a recursive nine-branch `if` chain. The emitter's
  evaluation-order forcing (#229 r1) binds and forces every level of the chain (`expect j__seq(...)`), and does so again
  at each recursive call.
- **Pledges `distribute`** (+10.5 % CPU, -1.6 % memory). It loops over the shares. The cause has not been
  investigated yet.

The test writes the tables again on every run to `build/aiken-parity/measurements.md`.
