# ADR-0025 M0 · Counter baselines

These historical experiments used pre22. For the current source verifier, see the
[verification guide](../../reference/verification.md). The probes below pin the original toolchain.

Reproduce from a Joust checkout with JDK 25, Node 22, Z3 and a JuLC 0.1.0-pre22 JVM CLI.

```sh
./gradlew :examples:counter:classes :examples:dsl:classes
python3 scripts/verification-baseline.py ../julc/julc-cli/build/install/julc-cli/bin/julc-cli --probe
node docs/research/formal-verification/counter.mjs
```

The script stages each generated validator, contract and bundled on-chain sources in a fresh JuLC project,
runs `verify dsl-init --purpose spending` and checks both the encoded bytes and the script hash against Joust.
The following measurements are for Joust b1cc69e9, JuLC b782bf4c, production pv11-safe, local JVM startup
and generation included. They measure projection, not solving.

| Contract | Bytes | Script hash | Elapsed |
| --- | ---: | --- | ---: |
| Counter | 4273 | f46416f87d4622250ec7554fc583bd1f9d46bf2de04521ceddefa5cb | 2.41 s |
| Counter2 | 4316 | 5de2e73fb4674a846230cb548335f0e095c3997043fcedfc7fc9c4ed | 2.74 s |

Both builds matched exactly. Both generated models expose Reset and the own input. Their datum is optional
raw DATA. The spending interface omits the nominal State type required by JuLC's strict decoder.
ContractTypeProjection exports only reachable types, DslPropertyValidator requires a known nominal type
for strict decoding, and VerificationProjectGenerator cannot lower the unconstrained @julc:Data definition
as a constructor. A typed Reset-owner obligation requires JuLC support for binding the missing state schema
and raw inline decoding. This blocks certification. Never substitute the off-chain transition or a wrapper
validator. The original positive and negative witnesses are listed in [ADR-0025 §7](../../adr/0025-native-formal-verification.md).

SHA-256 inputs at that revision

```text
1f31b6ae9f0e8b521aec8720f86e9bb06ac98ea3695272e7e1957576404c4e33  Counter.java
576fce6bd1392c03580ae57e0045190ac6692df29447415d0a58f54e4b29b3f0  Counter2.abi.json
7de5ceb29b00af101362af16a1534096ad6c4e59281cdb0f7cd397bd43c04df7  Counter2.jsc
```

Both owner reset and non-owner refusal passed in the [selected harness runs](../formal-verification-plan.md#a-runnable-experiment).

## Reset probe on the preview

With `--probe`, the script also compiles the [typed Reset-owner specification](ResetOwner.java.template)
against each generated model and invokes `julc verify dsl` on a fresh project. The property
selects Reset, resolves the own input, requires an inline State and checks its owner's membership in
the transaction signatories. Each build still matches the table above after adding the Java proof methods.
Both invocations fail in the property builder before Lean generation. The emitted diagnostics are

```text
Unknown or mismatched compiler-owned nominal type org.julclang.state.examples.counter.Counter.State
Unknown or mismatched compiler-owned nominal type org.julclang.state.examples.dsl.Counter2.State
```

A successful probe command reproduces this specific upstream limitation. It never counts as
a verified property. Any other verdict requires review of the generated workspace and probe log.

A separate [validator regression test](../../../julc-state-toolchain/src/test/java/org/julclang/state/toolchain/JscVerificationCompatibilityTest.java)
keeps the same authorization clause, compiles Counter2 twice and submits a non-owner Reset to
each script through StateHarness. The original refused it. The variant without `only owner`
accepted it. This supplies a concrete negative control, with no universal claim about either script.

```sh
./gradlew :julc-state-toolchain:test --tests '*JscVerificationCompatibilityTest'
```

## M3 experiment with JuLC PR [#381](https://github.com/bloxbean/julc/pull/381)

Use a separate JuLC checkout at `c7ee31960d24688bb25154ddc81e369d6b08fd54`.
This checkout and the unmodified release both print `0.1.0-pre22`. Use the
revision to distinguish them. No Joust dependency override is needed. From Joust
with JDK 25, Lean 4.24.0, Lake and Z3 4.15.2 on PATH, run

```sh
JULC=../julc-joust-m3
"$JULC/gradlew" -p "$JULC" :julc-cli:installDist -PskipSigning=true
./gradlew :examples:counter:classes :examples:dsl:classes
python3 scripts/verification-m3.py "$JULC/julc-cli/build/install/julc-cli/bin/julc-cli" --timeout 360
```

Pass `--example Counter` or `--example Counter2` to run a single pilot. An optional
`--packages` path points to a warmed Lake packages directory. The script copies it
into the new workspace. JuLC checks the pinned revisions. Each example retains
its staged sources, generated Java model, exact script, backend log and workspace
under `build/verification-m3/`. The deadline applies per `verify dsl` invocation,
including dependency acquisition. An external timeout or missing evidence exits
nonzero. A timeout supplies no JuLC verdict.

Both scripts reproduced the bytes and hashes in the table above with the production
`pv11-safe` optimizer. The new projection includes the exact nested State ID while
leaving the raw spend datum intact. The pilot checks the [Reset specification](ResetOwnerM3.java.template)
against the generated model. It pins the spending entry, profile, artifact,
blueprint digest, dependency revisions and guarantee digest. It uses fuel 1500,
recursive depth 4 and `DslDomain.NONE`.

The guarantee is conditional on a strictly decoded Reset (`Constr 1 []`). It
requires an own input. For a unique matching reference it requires inline
`State(count, owner)` and the owner's signature. The uniqueness premise matters
because Lean selects the first matching input and the validator helper selects
the last. Duplicate references and noncanonical redeemers are outside the
authorization claim. No ledger-validity theorem follows.

The eleven [Lean controls](ResetControls.lean) passed on each generated predicate.
They check positive and negative signers, public Increment, absence of input or
inline data, hash-only data, malformed state and the duplicate-reference premise.
They exercise the predicate independently of UPLC acceptance. The 24 selected
Joust tests also passed, including accepted owner Reset, rejected non-owner Reset,
public Increment and the weakened-guard counterexample.

```sh
./gradlew :julc-state-toolchain:test --tests '*JscVerificationCompatibilityTest' \
  :examples:counter:test --tests '*CounterTest*' :examples:dsl:test --tests '*Dsl2Test*'
```

JuLC's non-vacuity step asks whether **any** spend succeeds. An accepted Increment
can satisfy it. Even with a passing pilot, ADR-0025 D6 also requires an accepted
Reset witness under the same bounds. This experiment never enables high assurance.

### Local outcome on 2026-12-15

Both local backend invocations reached the 360-second external deadline while
Lean was compiling the generated `*Obligation.lean` module in the non-vacuity
phase. The runner had checked the toolchain and dependency revisions. Neither
run reached the witness search or produced a `verification-result.json`.
The [JuLC Blaster notes](https://github.com/bloxbean/julc/blob/c7ee31960d24688bb25154ddc81e369d6b08fd54/verification/blaster/README.md)
describe slow PV11 preprocessing. The timeout does not identify the precise
cause here. Switching to the baseline optimizer would change the subject.

To isolate the delay, copies outside the workspace contained the generated
obligation through `#import_uplc` alone, then through `#prep_uplc` at fuel 1500.
Run with `lake env lean` from each original workspace, both import-only files
decoded the exact script in 1.8 seconds each. Both files including preparation
exceeded a separate 45-second limit. This localizes the delay to preparation
before witness search. It does not establish which optimization causes it.
