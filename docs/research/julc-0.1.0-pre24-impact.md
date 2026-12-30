# JuLC 0.1.0-pre24: impact on JOUST's validators

Date: 2026-12-30. JOUST at `feat/aiken-m4b-maps` (a3ba0842) with JuLC 0.1.0-pre22 and cardano-client-lib 0.8.0-pre8,
against the same tree with JuLC **0.1.0-pre24** and cardano-client-lib **0.8.0-pre9** (`chore/julc-0.1.0-pre24`).

## Summary

JuLC's COMPACT optimisation profile (`pv11-compact-preview2`, julc#356 / JuLC ADR-079) is its default since 0.1.0-pre23;
pre24 adds a fix to the VM's Wasm engine startup. JOUST moves from pre22 straight to pre24.
JOUST's contract sources do not change. The compiled scripts do, and so does generated code that embeds the verifiers'
hashes.

| | pre22 | pre24 | Change |
|---|---:|---:|---:|
| Script bytes, all 96 JuLC validators | 766,348 | 622,713 | **−18.7 %** |
| CPU, 287 redeemers of 188 recorded DevKit transactions | 34,657.5 M | 28,846.1 M | **−16.8 %** |
| Memory, the same redeemers | 107,718 k | 82,930 k | **−23.0 %** |
| Fees, the same transactions | 71.672 ADA | 65.251 ADA | **−9.0 %** |

- Every validator is smaller. None grew and none stayed the same size. The reductions run from −15.8 % to −25.5 %.
- Each of the 188 paired script transactions uses less CPU (−1.0 % to −30.7 %), less memory (−8.1 % to −34.6 %) and a
  lower fee. The 19 paired transactions that publish a reference script and run none are cheaper too, since each
  script is now smaller (the Dex publication goes from 0.622 to 0.548 ADA). The one other, a stake registration, keeps its fee
  (0.171 ADA).
- The largest scripts gain about 2.0–2.8 KB of headroom under the 15,000-byte reference-script limit. For example, Mix goes
  from 13,149 to 10,852 bytes.
- **A capability change.** A contract with ADR-0016 D1's sixteen keyed types was 18,169 bytes, over the limit, so it
  could not be deployed. It is now 13,464 bytes. `CapacityDevnetTest` now creates one on DevKit with sixteen heads and
  the largest `@Init` argument, a 7,826-byte transaction; until now that case was only projected.
- **Against the Aiken backend (ADR-0026).** On the 24 M1 contracts, JuLC is now smaller than Aiken on all 24 (8
  before). It is also cheaper on 48 of the 57 measured calls in both CPU and memory (36 for CPU and 9 for memory
  before). Aiken's script sizes are unchanged; the 33 Aiken scripts that embed the verifiers' hashes change bytes.

The effects that matter for JOUST's correctness are covered under "What changed in JOUST" below. In short: verdicts and
traces are unchanged in every parity, four-way and five-way test, apart from the cases ADR-0026 already admits and names
(below). The script hashes moved, and with them the pins keyed by hashes.

## Validator size

The figures come from every `META-INF/plutus/*.plutus.json` of the build. Each size is the length of the double-wrapped
`cborHex`, the same measure `StateContractHandle.scriptFor` holds to 15,000 bytes.

| Module | Validators | pre22 bytes | pre24 bytes | Change |
|---|---:|---:|---:|---:|
| `examples/bank` | 1 | 6,348 | 5,253 | −17.2 % |
| `examples/counter` | 1 | 4,279 | 3,407 | −20.4 % |
| `examples/crowdfund` | 1 | 6,298 | 5,213 | −17.2 % |
| `examples/dex` | 1 | 10,232 | 8,548 | −16.5 % |
| `examples/dsl` | 70 | 578,044 | 468,679 | −18.9 % |
| `examples/escrow` | 1 | 4,470 | 3,619 | −19.0 % |
| `examples/fees` | 2 | 15,035 | 12,362 | −17.8 % |
| `examples/guild` | 2 | 20,004 | 16,409 | −18.0 % |
| `examples/locker` | 2 | 24,305 | 19,732 | −18.8 % |
| `examples/market` | 1 | 11,193 | 9,237 | −17.5 % |
| `examples/oracle` | 2 | 9,249 | 7,401 | −20.0 % |
| `examples/pool` | 1 | 7,706 | 6,426 | −16.6 % |
| `examples/registry` | 1 | 12,272 | 10,289 | −16.2 % |
| `examples/rollup` | 1 | 8,661 | 7,186 | −17.0 % |
| `examples/staking` | 1 | 10,688 | 8,440 | −21.0 % |
| `examples/token` | 1 | 9,845 | 7,930 | −19.5 % |
| `examples/treasury` | 2 | 7,616 | 6,222 | −18.3 % |
| `examples/upgrade` | 2 | 9,437 | 7,587 | −19.6 % |
| `examples/vault` | 1 | 4,854 | 3,962 | −18.4 % |
| `julc-state-verifier` (MapVerifier, OutputVerifier) | 2 | 5,812 | 4,811 | −17.2 % |
| **all JuLC validators** | **96** | **766,348** | **622,713** | **−18.7 %** |

- Largest reductions: TreasuryGuardian −25.5 %, Guardian −25.5 %, MapVotes −23.7 %, Steward −22.9 %, StashReader
  −22.9 %. The governors and other withdraw-zero scripts gain the most.
- Smallest reductions: Keys −15.8 %, Studio −15.9 %, Registry (`examples/dsl`) −16.0 %, Ferry −16.1 %, Registry
  (`examples/registry`) −16.2 %.

### Headroom under the 15,000-byte reference-script limit

| Largest validators | pre22 | pre24 | Change | Headroom, pre22 → pre24 |
|---|---:|---:|---:|---:|
| Mix (`examples/dsl`) | 13,149 | 10,852 | −17.5 % | 1,851 → 4,148 |
| StakedDesk (`examples/dsl`) | 12,901 | 10,297 | −20.2 % | 2,099 → 4,703 |
| Mixed (`examples/dsl`) | 12,629 | 10,219 | −19.1 % | 2,371 → 4,781 |
| Safes (`examples/dsl`) | 12,576 | 10,115 | −19.6 % | 2,424 → 4,885 |
| StakedQueue (`examples/dsl`) | 12,575 | 10,064 | −20.0 % | 2,425 → 4,936 |
| Locker (`examples/dsl`) | 12,459 | 10,070 | −19.2 % | 2,541 → 4,930 |
| Coins (`examples/dsl`) | 12,441 | 10,369 | −16.7 % | 2,559 → 4,631 |
| Registry (`examples/dsl`) | 12,361 | 10,382 | −16.0 % | 2,639 → 4,618 |
| Inbox (`examples/dsl`) | 12,348 | 10,140 | −17.9 % | 2,652 → 4,860 |
| MapInbox (`examples/dsl`) | 12,308 | 9,938 | −19.3 % | 2,692 → 5,062 |
| Registry (`examples/registry`) | 12,272 | 10,289 | −16.2 % | 2,728 → 4,711 |
| Steward (`examples/dsl`) | 12,222 | 9,421 | −22.9 % | 2,778 → 5,579 |

Further cases from the tests:

- **Sixteen keyed types (ADR-0016 D1's cap).**
  - 18,169 → 13,464 bytes, so it now fits the limit.
  - ADR-0016 listed "sixteen heads do not fit a script" as a deviation, so its two exit criteria were only projections.
  - Both are now measured on DevKit by `CapacityDevnetTest`; ADR-0016 has a dated note.
- **Traced builds** (`-Pjoust.traces`).
  - Mix was over 15,000 bytes in the traced M3 build. Now no M3 contract is over the bound, so
    `AikenLegM3FourWayTest.TRACED_OVER_BOUND` is empty.
- **A 300-branch `.jsc` else-if chain** (`js/joust/test/cold-engine.test.js`): over 14,000 bytes before, 10,777 now.

## Execution budgets and fees

The budgets come from the recorded DevKit transactions of `fixtures/m0`: every example's flows through the JVM runtime.
Each was recorded once under pre22 and again under pre24, on fresh chains. Recordings are paired by call name and
occurrence, and the ex-units are each redeemer's as the runtime set them. 188 transactions with scripts pair up.

| Purpose | Redeemers | CPU pre22 → pre24 | CPU | Memory pre22 → pre24 | Memory |
|---|---:|---:|---:|---:|---:|
| spend | 147 | 22,584.3 M → 19,609.9 M | −13.2 % | 66,844 k → 54,005 k | −19.2 % |
| mint | 86 | 7,045.5 M → 5,859.7 M | −16.8 % | 21,240 k → 16,312 k | −23.2 % |
| withdraw (verifiers, governors, staking) | 53 | 5,009.2 M → 3,359.6 M | −32.9 % | 19,556 k → 12,542 k | −35.9 % |
| certificate | 1 | 18.6 M → 16.9 M | −8.6 % | 78 k → 71 k | −9.0 % |
| **all** | **287** | **34,657.5 M → 28,846.1 M** | **−16.8 %** | **107,718 k → 82,930 k** | **−23.0 %** |

| Example (`fixtures/m0`) | Script transactions | CPU | Memory | Fee |
|---|---:|---:|---:|---:|
| bank | 9 | −14.3 % | −20.7 % | −6.9 % |
| counter | 5 | −13.7 % | −21.2 % | −6.2 % |
| crowdfund | 6 | −12.7 % | −20.4 % | −6.8 % |
| dapp | 26 | −12.2 % | −19.3 % | −6.3 % |
| dex | 7 | −12.8 % | −17.2 % | −8.5 % |
| dsl | 14 | −17.6 % | −24.1 % | −10.0 % |
| escrow | 4 | −18.0 % | −24.5 % | −6.5 % |
| fees | 5 | −12.7 % | −17.5 % | −10.0 % |
| guild | 29 | −16.5 % | −22.9 % | −9.9 % |
| locker | 9 | −18.7 % | −24.2 % | −11.6 % |
| market | 9 | −13.9 % | −18.9 % | −9.2 % |
| oracle | 5 | −14.5 % | −21.3 % | −7.4 % |
| pool | 11 | −25.7 % | −31.6 % | −9.5 % |
| rollup | 7 | −17.2 % | −26.5 % | −8.7 % |
| staking | 5 | −16.7 % | −21.3 % | −10.2 % |
| token | 11 | −21.9 % | −27.2 % | −12.3 % |
| treasury | 6 | −14.1 % | −20.7 % | −7.9 % |
| upgrade | 6 | −12.7 % | −20.0 % | −6.9 % |
| vault | 4 | −15.7 % | −22.1 % | −6.5 % |
| wallet | 10 | −14.0 % | −21.3 % | −6.4 % |

Some examples' calls:

| Call | CPU pre22 → pre24 | Memory pre22 → pre24 | Fee (ADA) |
|---|---:|---:|---:|
| Counter.increment | 78.3 M → 69.5 M | 221 k → 178 k | 0.270 → 0.254 |
| Dex.addLiquidity | 337.6 M → 295.3 M | 1,013 k → 850 k | 0.478 → 0.436 |
| Dex.swapAdaForToken | 239.8 M → 212.5 M | 725 k → 605 k | 0.440 → 0.402 |
| Pool batch of 4 intents | 1,419.4 M → 983.0 M | 4,145 k → 2,712 k | 0.695 → 0.562 |
| Token.transfer (MerkleMap) | 599.7 M → 477.4 M | 2,086 k → 1,556 k | 0.607 → 0.527 |

Fees fall less than budgets because a fee also pays for the transaction's bytes and, per byte, for the reference scripts
it uses (`minFeeRefScriptCostPerByte`). The smaller scripts lower that reference-script part as well.

A batch's memory bound (ADR-0004 §6, about 8 intents) has more room: Pool's batch of four uses 35 % less memory.

## Against the Aiken backend (ADR-0026)

Aiken's output does not change in size: the 73 Aiken scripts (`examples/dsl-aiken`, `-m3`, `-m4`) total 570,770 bytes
before and after. The 33 that embed the verifiers' hashes change bytes and hash, but not size.

The 24 M1 contracts (`examples/dsl-aiken`'s parity measurements, default build):

| | pre22 | pre24 |
|---|---:|---:|
| JuLC bytes / Aiken bytes | 164,245 / 163,245 | 133,818 / 163,245 |
| Contracts where JuLC is smaller | 8 of 24 | **24 of 24** |
| CPU, 57 measured calls: JuLC ÷ Aiken | 0.95 | **0.81** |
| Memory, the same calls: JuLC ÷ Aiken | 1.09 | **0.84** |
| Calls where JuLC is cheaper (CPU / memory) | 36 / 9 | **48 / 48** |

The 66 contracts that both backends build (M1, M3 and M4):

| | JuLC pre22 | JuLC pre24 | Aiken |
|---|---:|---:|---:|
| Total bytes | 561,086 | 455,009 | 528,487 |
| JuLC ÷ Aiken | 1.06 | 0.86 | 1.00 |
| Contracts where JuLC is smaller | 19 | 58 | |

Eight are still smaller as Aiken: Armory, Bounds, Ledger, MapInbox, MapVotes, Points, Shelf and Token.

ADR-0026 D7 says a contract may fit the limit under one backend and not the other, and the fuzzing now produces such a
case. `FiveWayRegressions/aiken-over-script-limit.plan` is a generated contract whose JuLC script fits and whose Aiken
script (17,674 bytes) does not. Aiken refuses it with JSC1400, a size refusal of the Aiken backend alone. That outcome
is now counted in `GeneratedContracts` (`AIKEN_OVER_SCRIPT_LIMIT`). The JuLC-over-limit regression was enlarged to stay
over under COMPACT.

Correctness is unaffected:

- The Aiken legs (M1, M3, M4, in both the default and traced builds) give the same verdicts and complete trace lists as
  JuLC, except in the cases ADR-0026 admits, each named where it occurs:
  - Aiken refuses more at a D12 position. Rule 8 names the class of every such case, for example M3's class-2
    positions in Guild, Ferry and TallyV2.
  - I8 exceptions in the traced builds, where both refuse, Aiken's typed decode first and untraced, JuLC later with its
    key (D12's crossed cases):
    - M3: five TallyV2 refusals (the crossed migration cases, each pinned to JuLC's exact trace list).
    - M4's rule-8 raw edits: the 35 crossed class-2 edits across seven arms that `AikenLegM4FourWayTest` requires, and
      the 58 traced evaluations pinned in `aiken-m4-crossed.tsv` (for example Armory: JuLC traces `SetOpen: continues`,
      Aiken nothing).
  - The off-ledger pins hold the remaining Aiken-only refusals and differing trace lists exactly (22 rows).

  None is unexplained. This PR adds or widens none of them: no D12 class and no I8 row changed, and the off-ledger rows changed only in their digests.
- Aiken accepts nothing JuLC refuses: rule 8's "Aiken alone accepts" count is 0 everywhere.
- The off-ledger pins (`aiken-offledger-edits.tsv`, `aiken-raw-non-injective.tsv`) changed only in their digests,
  because the JuLC scripts behind them changed.
- The unpaired edits (`aiken-unpaired.tsv`) moved with the hashes. Which edits are order-dependent follows where the
  hashes sort, so identity rows were added and removed (m3: 73 of 102 replaced; m4: 34 Safes rows added; m4-traced: none
  left). No new family appeared, each leg's rows still sum to its `#edits` line, and every unpaired edit is still
  judged: an Aiken-alone acceptance is a STOP.

## What changed in JOUST

- `ProgramManifest.PROFILE` and `js/joust/src/manifest.js` name `pv11-compact-preview2`.
- **Script hashes.** Every JuLC script hash moved, so every recorded fixture and hash-keyed pin went stale.
  - `fixtures/m0`, `fixtures/m3` and `fixtures/host` were recorded again on DevKit.
  - Re-pinned: `fixtures/aiken/m1.json`, `julc-golden/hashes.txt` (the ten goldens that embed the verifiers' hashes),
    the parity TSVs, and the verifier hashes in tests.
  - The new verifier hashes are MapVerifier `0a889be2…` and OutputVerifier `08e35838…`.
  - Swapping the old verifier bytes back into the ten goldens reproduces every pre22 hash in both modes: those scripts
    moved only because of the hashes they embed.
- **Tests that depended on the old sizes:**
  - dex's `WalletAssetChangeTest`: a publication's change needed two wallet inputs at the old Dex size.
  - registry's `CapacityDevnetTest`: see Sixteen above.
  - the cold-engine bound.
  - `JscV2M3MatrixTest` and the five-way regressions, whose contracts had to grow to stay over the limit.
- **Tests that depended on the order of recordings or hashes:**
  - The ledger orders withdrawals by credential, and OutputVerifier (`08…`) now sorts before MapVerifier (`0a…`).
  - On a fresh chain the new verifier is published before a group's first call that needs it, which renumbers that
    group's recordings. For example, `market/0004-Market.buy` is now `0005`.
  - `fixtures/m0/dex` has four more recordings, a second `deploy_Dex` and three composed transactions: the flow of
    `DexWalletDevnetTest` (#152), which was added after dex was last recorded.
- **Compile time.** pre24, with its default COMPACT profile, compiles about 2x slower than pre22. The `safe` profile was
  not timed, so the share COMPACT has in this is not measured. Local times, from one Gradle run each on JDK 25 at
  this branch and at the pre22 base a3ba0842:
  - `JscFormatHashTest`: 237 → 474 s.
  - `JscV2HashStabilityTest`'s `behaviourNeutralEdits_leaveEveryScriptHash`: 398 → 809 s.
  - `aRealChange_movesTheScriptHash`: 44 → 88 s.

  On CI the only one of these to finish on pre24, `aRealChange`, went from 98 to 158 s (1.6x). Three tests ran past
  their limits: `JscFormatHashTest`, `behaviourNeutralEdits` and `AikenLegFourWayTest`'s launcher. From pre22's CI
  times (518, 888 and 525 s), these limits are set:

  | Limit | Was | Now |
  |---|---:|---:|
  | `JscFormatHashTest` | 10 min | 40 min |
  | `behaviourNeutralEdits` | 20 min | 60 min |
  | `AikenLegFourWayTest`'s launcher | 10 min | 30 min |
  | `AikenLegM4FourWayTest`'s launcher (205 s on pre22) | 10 min | 30 min |
  | `build` job | 90 min | 150 min |
  | `devnet` jobs | 60 min | 90 min |

  The `aiken` job is projected past GitHub's 360-minute job limit:
  - On pre24 it took 221 minutes to reach the legs (measured). 197 of those were its two mutation runs.
  - The legs took 98 minutes on pre22 (measured), and they compile, so they will slow down too.

  So the Aiken legs moved to a job of their own, `aiken-legs`: the four-way vectors of M1, M3 and M4, the five-way
  leg, rule 8 on generated programs, and the refusal-removal suites.

  The CI times quoted above are measurements. The new limits are sized from projections: pre22's CI times × 1.6–2.
  `aRealChange` is the only one of these tests with a measured pre24 CI time so far. Execution on chain is not
  affected: this is the cost of building.
- To keep the old output: `-Ajulc.optimization=safe` on the JuLC annotation processor. Deployed contracts are not
  affected; their scripts are what they were compiled to.
