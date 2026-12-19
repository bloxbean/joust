# Spike: an Aiken backend for `.jsc` contracts

*Research note, 2026-12-20. Branch `spike/aiken-counter`. Input to the ADR that will decide whether, and how, JOUST gets
an optional second on-chain backend that emits an Aiken validator for `.jsc` contracts.*

## 1. Summary

**It works for the template counter, and nothing found so far argues against the plan.** The plan: the `.jsc` → Java
lowering stays and still produces all off-chain code; only the on-chain script is swapped. For Counter2.jsc, an Aiken
project written by hand the way a generator would emit it:

- is accepted by the JOUST test kit with only `ContractSpec.scriptCborHex` changed. The JuLC scenarios from `Dsl2Test`
  pass, so do 60 of 60 attacks from the `Attacks` suite and 9 wrong calls. The redeemers, datums and transactions come
  from the generated Java client, untouched, so the encodings agree byte for byte;
- hashes, under cardano-client-lib, to the hash Aiken reports. Deploy-time parameters applied by the runtime
  (`Program.applyParams`) give the same hash as `aiken blueprint apply`;
- agrees with the Java lowering's methods on 1765 differential cases (each transition exported with `aiken export` and
  run on JuLC's VM; 576 of them refused on both sides);
- can also provide the engine's **transition programs** with TransitionsGenerator's four-argument ABI. They agree with
  the JuLC ones on 40 calls. So an Aiken-backed contract can keep ADR-0015's rule that the engine runs the code the
  chain runs;
- is smaller and cheaper: 3,301 vs 4,319 bytes on chain (−24 %), and 14–19 % less CPU and 19–27 % less memory on
  every happy path (§5).

The real cost is not here. It is in the size of the generator: Counter2 uses about 20 of ValidatorGenerator's 119
helper templates. It is also in a few semantic gaps between JuLC's and Aiken's standard types (maps, byte slicing, std
bindings) that every IR construct beyond Counter2 has to close (§7).

## 2. What was built

| Path | What |
|---|---|
| `spikes/aiken/counter2/aiken.toml` | compiler `v1.1.23`, `aiken-lang/stdlib` `v3.0.0` (pinned; see §6.1) |
| `spikes/aiken/counter2/lib/joust/context.ak` | **support library**: `Ctx` (the wire twin of `org.julclang.state.api.Ctx`), `verify` (= `ctxValid`, I5/I6), `starts_at`, `ends_at`, `signed_by` |
| `spikes/aiken/counter2/lib/joust/instance.ak` | **support library**: `token_name` (= `ValuesLib.uniqueTokenName`), `is_instance_token`, `seed_consumed`, `mints_exactly_one`, `only_burns`, `id_of` (= `instanceIdOf`), `unique_output_with`, `is_state_address`, `exact_value`, `datum_fits`, `continues` |
| `spikes/aiken/counter2/lib/joust/payout.ak` | **support library**: `Payout`, `none`/`add`/`total` (= `Payouts`), `paid` (= `payoutsPaid`/`payoutsTagged`, I7) |
| `spikes/aiken/counter2/lib/counter2/types.ak` | emitted: `State`, `Lifecycle`, `Calls`, the limits (`min_ada`, `max_datum_bytes`, `max_validity_ms`) |
| `spikes/aiken/counter2/lib/counter2/transitions.ak` | emitted: one function per init/action/destroy/view, lowered from the IR the way an emitter walking `Ir.Method` would write them, plus 9 `aiken check` tests |
| `spikes/aiken/counter2/lib/counter2/programs.ak` | emitted: the engine's transition programs (ADR-0015 D3 ABI) |
| `spikes/aiken/counter2/validators/counter2.ak` | emitted: `validator counter2 { mint spend else }`, one script, so policy id = script hash = address credential |
| `spikes/aiken/build.gradle` | `aikenBuild` (`aiken build -t silent`), `aikenCheck` (`aiken check`, report to `build/aiken/check.json`), `aikenExport` (`aiken export` per transition and per program); the module is included only when an `aiken` binary is found (`settings.gradle`) |
| `spikes/aiken/src/test/java/.../Counter2AikenTest.java` | hash parity; `Dsl2Test`'s Counter2 scenario + `Attacks` on **both** scripts, with the size/budget table; malformed redeemers |
| `.../Counter2DifferentialTest.java` | `aiken export`ed transitions on JuLC's VM vs `Counter2.java`'s methods on the JVM |
| `.../Counter2TransitionProgramsTest.java` | Aiken transition programs vs the toolchain's JuLC ones (same ABI), with sizes and budgets |
| `.../ParamsApplicationTest.java` + `src/test/resources/param-probe.{ak,json}` | params applied by the runtime vs `aiken blueprint apply` |

Reproduce: `./gradlew --no-watch-fs :spikes:aiken:test` (needs `~/.aiken/bin/aiken` v1.1.23 or `-Paiken=...`).
Aiken alone: `cd spikes/aiken/counter2 && aiken check && aiken build -t silent`.

## 3. Counter2 under JuLC: the checks and the wire

Counter2.jsc (`state { count: Int, owner: Key }`, `init()`, `increment(by)` with a `require`, `reset() only owner`,
`destroy close() only owner { pay(owner, balance) }`, `view current()`) lowers to `Counter2.java`. The processor then
generates `Counter2Validator`, and the Aiken validator mirrors it check for check:

| Where | JuLC check (`Counter2Validator`) | Aiken (`validators/counter2.ak`) |
|---|---|---|
| mint `CreateInstance` | id = `blake2b_256(seed.txId ‖ I2OSP(seed.index, 2))` | `instance.token_name(seed)` |
| | seed spent | `instance.seed_consumed` |
| | mints exactly `{id: 1}` under the policy (I1) | `instance.mints_exactly_one` |
| | exactly one output holds the token | `instance.unique_output_with` (`expect [o] = list.filter(...)`) |
| | that output: script address = policy, no stake credential (I12), no reference script | `instance.is_state_address`, `reference_script == None` |
| | `ctxValid(tx, ctx, balance 0, payable false)`: caller signed, received 0, balance 0, `validFrom`/`validTo` = finite inclusive lower / exclusive upper bound, width ≤ 3,600,000 ms (I5, I6) | `context.verify(ctx, self, 0, False, max_validity_ms)` |
| | inline datum == `init(ctx)` (I2), serialised ≤ 128 bytes (I13) | `output.datum == InlineDatum(initial)`, `instance.datum_fits` |
| | value exactly `{lovelace: MIN_ADA + received, policy.id: 1}` (I3) | `instance.exact_value` |
| mint `BurnInstance` | under the policy only burns, each −1, at least one (I9) | `instance.only_burns` |
| spend (every arm) | own input's single token under its own credential, qty 1, else fail (I10); 32 bytes (instance kind) | `instance.id_of`, `expect instance.is_instance_token(id)` |
| spend `Increment` | `continues`: unique token output, same address as own input, inline datum == `increment(state, by)`, no ref script, datum fits, in-lovelace ≥ MIN_ADA (I14), value exact at the same lovelace (I3, I4) | `instance.continues(...)` |
| spend `Reset` | `signedBy(owner)` + `continues` with `reset(state)` | `context.signed_by` + `instance.continues` |
| spend `Close` | `signedBy(owner)`; `ctxValid(tx, ctx, inLovelace, false)`; payouts = `close(state, ctx)`; total == in + received (I8); mint of id == −1; `payoutsPaid`: per recipient, outputs to its key tagged with the own `TxOutRef` as inline datum sum ≥ owed, each payout > 0, key 28 bytes (I7) | same five conjuncts, `payout.total`, `payout.paid(self.outputs, own_ref, payouts)` |

Counter2 has no `@Params`, no assets, no maps, no time annotations, no owned objects. So the validator references no
shared verifier (OutputVerifier/MapVerifier), and no parameter is applied. §6.3 covers parameters on a separate probe.

**Encodings** (all checked by running the generated client's data through the Aiken script):

| Value | Encoding | Aiken type |
|---|---|---|
| `Counter2.State` | `Constr 0 [I count, B owner]` | `State { count: Int, owner: ByteArray }` |
| `Lifecycle` | `CreateInstance` = `Constr 0 [TxOutRef, Ctx]`, `BurnInstance` = `Constr 1 []` | `Lifecycle { CreateInstance { seed, ctx } BurnInstance }` |
| `TxOutRef` | `Constr 0 [B txId, I index]` (V3: the TxId is bare bytes) | stdlib `OutputReference` |
| `Calls` | `Increment` = `Constr 0 [I by]`, `Reset` = `Constr 1 []`, `Close` = `Constr 2 [Ctx]` (constructor = declaration order) | `Calls { Increment { by } Reset Close { ctx } }` |
| `Ctx` | `Constr 0 [B caller, I received, I balance, I validFrom, I validTo]` | `Ctx { caller, received, balance, valid_from, valid_to }` |
| `Payout` | `Constr 0 [B to, I lovelace]`; list order: `Payouts.add` prepends | `Payout { to, lovelace }`; `payout.add` prepends |
| Option (programs) | `Some` = `Constr 0 [x]`, `None` = `Constr 1 []` | Aiken `Option`, same |
| payout tag | inline datum = the own `TxOutRef` as Data | `InlineDatum(own_ref)` (upcast to Data) |

The JOUST description (`META-INF/joust/...Counter2.json`) and Aiken's `plutus.json` blueprint describe these types the
same way: constructor indices, field order and data types match. Only titles differ (`validFrom` vs `valid_from`).

## 4. How it maps onto what exists, and what is reused

| Existing piece | With an Aiken backend |
|---|---|
| `.jsc` parser/checker, typed IR (`julc-state-dsl` `v2/Ir.java`, serialised as `<Name>.ir.json` beside the generated Java) | **Reused as is.** The IR is language-neutral enough to emit Aiken from: Counter2's `.ir.json` has everything `transitions.ak` needed (`New`, `StateField`, `CtxRef`, `Require` with its message and position, `Arith`, `Compare`, and the `pay` statement). An `AikenEmitter` would sit beside `JavaEmitter`. |
| Java lowering (`JavaEmitter`) and everything after it: JVM client, `ClientGenerator`, descriptions, TS clients, the dev host, the prepare service | **Unchanged.** The client builds the same redeemers and datums; the only change is which script `ContractSpec.scriptCborHex` (or `META-INF/plutus/<Validator>.plutus.json`) holds. |
| Processor `ContractIR` (`minAda`, `maxDatumBytes`, `maxValidityMs`, kinds, `signedBy`, payable, storage…) | **Reused for the validator's shape.** `types.ak`'s limits and the validator's per-arm conjuncts come from `ContractIR`/`TransitionIR`. Its types are Java source text (`Counter2.State`, `BigInteger`), so the Aiken emitter takes the *types* from the `.jsc` IR's `Ty` and the *shape* from `ContractIR`. Natural host: the processor, reading the `.ir.json` that `generateJsc` already writes beside the Java. Alternatively, the DSL could compute the shape itself, but `minAda` is the processor's estimate. |
| `ValidatorGenerator`'s check list (invariants I1–I14, …) | **Reused as the specification.** Each JuLC helper became one Aiken support-library function with the same name and doc (§2). The emitted validator is then thin glue. The support library is written once by hand and versioned with JOUST, not generated. |
| Shared withdraw-zero verifiers (`OutputVerifier`, `MapVerifier`) | **Can stay JuLC-compiled.** Validators refer to them only by script hash (`MapVerifierInfo.hashLiteral()`), so an Aiken validator would embed the same 28-byte constants and check the same withdrawal/redeemer. Not exercised by Counter2. |
| Test kit (`StateHarness`, `Attacks`, `TxModel`, `Ledger`) | **Reused unchanged.** `StateHarness.of(spec)` evaluates whatever `scriptFor(spec, params)` returns. The spike changed nothing in the test kit. |
| Runtime (`StateContractHandle.scriptFor`, `policyIdFor`, params application, reference scripts) | **Reused unchanged**, provided the script is handed over in CCL's double-wrapped form (§6.2). |
| Transition programs (TransitionsGenerator, `UplcTransitions`, the JS engine) | **Either.** Keep the JuLC programs (they then implement the *Java* twin, and the chain runs Aiken), or emit Aiken programs with the same ABI (`programs.ak`, proven here) so the engine runs the chain's code. The second keeps ADR-0015's guarantee. |
| `.jscmap.json` message map (`JscMessages`) | **Reusable**: the Aiken `fail @"…"` messages are the same keys (`increment must be positive`, `#pay:spend2.1`). See §7.4. |

## 5. Size and budget

From `Counter2AikenTest.theJulcScenariosPassOnTheAikenScript`. Both scripts were evaluated by the same harness and
the same VM, on the same transactions. CPU/mem are summed over the transaction's script runs; `close` runs SPEND and
MINT. Aiken was built with `--trace-level silent`.

| | JuLC | Aiken | Δ |
|---|---:|---:|---:|
| script, flat bytes | 4,316 | 3,298 | −23.6 % |
| script, on chain (one CBOR wrap) | 4,319 | 3,301 | −23.6 % |
| init (MINT) cpu / mem | 82,788,680 / 248,095 | 71,487,383 / 180,057 | −13.7 % / −27.4 % |
| increment (SPEND) cpu / mem | 70,433,724 / 195,229 | 57,018,291 / 152,860 | −19.0 % / −21.7 % |
| reset (SPEND) cpu / mem | 71,102,726 / 197,149 | 58,812,596 / 158,618 | −17.3 % / −19.5 % |
| close (SPEND + MINT) cpu / mem | 107,300,795 / 350,853 | 90,439,679 / 275,558 | −15.7 % / −21.5 % |
| attacks refused (init / increment / reset / close) | 21 / 11 / 12 / 16 | 21 / 11 / 12 / 16 | |

Aiken with traces: `-t compact` gives 3,415 bytes, `-t verbose` 4,406. Each trace level gives a **different script
hash** (f9ef18… silent, 9562a4… compact, 73694e… verbose).

Transition programs (`Counter2TransitionProgramsTest`, maximum CPU over the inputs):

| program | JuLC bytes | Aiken bytes | JuLC max cpu | Aiken max cpu |
|---|---:|---:|---:|---:|
| init | 85 | 63 | 2,371,541 | 1,654,093 |
| increment | 192 | 104 | 4,161,959 | 3,156,347 |
| reset | 87 | 58 | 2,501,204 | 1,516,244 |
| close | 194 | 122 | 4,243,223 | 3,464,873 |

The Aiken code was written for readability, not hand-optimised. For example, `unique_output_with` builds a filtered
list, and `exact_value` constructs a `Value` and compares it. It still wins, mostly because Aiken's code generation
is better on these patterns. One counter is not a benchmark: the gap could shrink or grow on loops, maps and assets.

## 6. Encoding mismatches and friction, and how each was resolved

1. **Stdlib pinning.** `aiken new` (v1.1.23) proposes `aiken-lang/stdlib v4.0.0`, but v4.0.0's own `aiken.toml`
   declares `compiler = "v1.1.24"`. It compiled anyway, which is not something to rely on. Pinned `v3.0.0`
   (declares v1.1.19). `aiken.lock` records the tag only, **no content hash**, and the package is fetched from GitHub
   on first build (then cached).
2. **Script wrapping.** Aiken's `compiledCode` is the flat program in *one* CBOR byte string (what the ledger hashes).
   CCL's `PlutusV3Script.cborHex` and JuLC's `.plutus.json` `cborHex` use *two*. The spike adds one wrap
   (`AikenScripts.toCclCborHex`). With it, `StateContractHandle.policyIdFor` = Aiken's `hash`
   (`theRuntimeHashesTheAikenScriptAsAikenDoes`). Getting this wrong fails loudly: decoding or hashing breaks.
3. **Parameters.** The runtime applies `@Params` as one Data argument (`Program.applyParams`). For a probe validator
   `validator param(params: Params)`, that gives the same hash as `aiken blueprint apply d8799f420a0b07ff`
   (`ParamsApplicationTest`). Both keep the Data's CBOR as given, so any party must apply the *same* CBOR bytes
   (definite/indefinite lists) to get the same hash. The runtime already pins its own encoding. Only one parameter was
   tried; an Aiken validator with several parameters takes them outermost-first, which `applyParams(a, b)` matches,
   but JOUST only ever applies one record.
4. **`aiken export`'s calling convention.** Every argument is **Data**, including an `Int` (the program does
   `unIData`). The result is in Aiken's *internal* form: a record as Data, but `Int` as a UPLC integer and
   `List<Payout>` as a UPLC list of Data. Resolved in the differential test. For the engine ABI, `programs.ak` returns
   a record (`Step`), so the result is Data, as the engine expects.
5. **JuLC transition programs need PV11.** They `case` on builtin constants, which JuLC's VM refuses under its default
   PV10 target. The test evaluates both kinds exactly as `UplcTransitions` does (`LedgerEvaluationTarget.pv11`). Aiken's
   programs run under either.
6. **Requires.** Aiken has no statement-level `require`. The emitter writes
   `expect or { cond, fail @"message" }` (a bare `expect c || fail …` does not parse as intended). `fail` messages
   disappear with `-t silent`.
7. **The datum argument.** JuLC reads the state from the own input's *inline* datum. The Aiken `spend` takes
   `datum: Option<State>`, which V3 also fills from a datum hash. That is equivalent here, because a thread token only
   ever sits in an output whose inline datum the validator checked. An emitter could read the inline datum to be
   literal.
8. **Validator argument decoding.** Aiken checks the redeemer's and datum's shapes on entry. Malformed redeemers (an
   extra field, an unknown constructor, a field on `Reset`) are refused by **both** scripts (`malformedRedeemers`).
   Accept sets matched on every case tried.
9. **Diagnostics off a terminal.** `aiken check`/`build` print compile errors only to a TTY; piped, they exit 1 with no
   message (`aiken check` reports tests as JSON on stdout). A Gradle/npm integration must capture that JSON, or run
   aiken under a pseudo-terminal to report errors.
10. **Naming.** Aiken fields are snake_case (`valid_from`); the wire does not care, but blueprint titles differ from
   the description's.

## 7. Risks and open questions for the ADR

1. **Generator size and parity.** ValidatorGenerator has 119 helper templates (owned objects, intents, keyed lists,
   assets, deposits, purposes, quorum, maps…). Counter2 used about 20. Every feature needs an Aiken twin *and* a parity
   argument. Proposal: ship the backend per feature, refuse (a compile error) any `.jsc` that uses a feature not yet
   ported, and run the `Attacks` suite and the existing scenarios against both backends for every example that
   compiles under both.
2. **Standard-type semantics, not encodings, are the hard part.** JuLC's `JulcMap` is an association list (insert
   prepends, duplicates stay, canonical order maintained by `SortedMaps`). Aiken's `Dict` is sorted and unique. `.jsc`
   byte bindings (`slice`, `take`, `byteAt` via `BytesAdapter`) have JOUST-defined domain behaviour, while Aiken's
   `bytearray.slice` takes an inclusive end index. Each `Std.Binding` and `MapOp` needs an Aiken adapter in the support
   library with JOUST's semantics, checked against the reference interpreter. The four/five-way harness
   (`JscV2FourWayTest`: interpreter, JVM, transition program, validator) should gain an Aiken leg. That is the natural
   gate.
3. **Java leaking through the IR.** `CallJava`/`javaLibraries` (`java:` imports of certified JuLC libraries) cannot be
   lowered to Aiken: refuse them under the Aiken backend, or require an Aiken twin. `Std.Binding` carries Java targets
   (`targetClass`, `javaSignature`); only `(module, name)` should identify a binding for other backends.
   `ContractIR`'s types are Java source text. The `.jsc` `Ty` must be the type source for Aiken.
4. **Which transition programs the engine runs.** If it keeps JuLC programs while the chain runs Aiken, "the engine runs
   the chain's code" (ADR-0015) no longer holds, and two compilers must agree, covered only by differential tests.
   Emitting Aiken programs (proven feasible) restores it but adds an `aiken export` per transition to every build.
5. **Toolchain.** Gradle can `Exec` the `aiken` binary (done here). The npm/Wasm toolchain (`joust.build` in Node, the
   Web Image engines) cannot spawn a native binary in a browser. Options: require a native `aiken` for Aiken-backed
   builds (CLI only), or compile the Aiken compiler to Wasm (it is Rust; the Aiken playground runs it in a browser, but
   there is no supported npm package to depend on; needs investigation), or build Aiken scripts ahead of time and ship
   `plutus.json` as an artifact. Also: hermetic builds need the stdlib vendored (the lock file pins no hash; fetching
   from GitHub at build time is not acceptable for releases). JOUST's own `joust.lock` (SHA-256 pins) is the model.
6. **Reproducibility and pinning.** The script hash depends on the compiler version, the stdlib version **and the trace
   level**. All three must be pinned per contract (recorded in the description/manifest), or an upgrade silently
   changes every policy id and address. `aiken build` outputs should be checked into fixtures, like `fixtures/m0`.
7. **Traces vs `Require` message keys.** JOUST's JVM side throws `RequireException` with the key, and `JscMessages`
   maps keys to `.jsc` sites. The Aiken `fail @"key"` strings are the same keys, but they exist on chain only with
   `-t compact`/`verbose` (+3.5 % / +33 % size, different hash). Decide: silent by default (as JuLC), with a debug build
   flavour whose traces map through the same `.jscmap.json`.
8. **Who owns the support library.** `lib/joust/*` is audited Aiken code shipped with JOUST, at JOUST's version. Is it
   an Aiken package (`bloxbean/joust-aiken`, depended on by tag) or copied into each generated project? Copying keeps
   builds hermetic and reviewable. A package is nicer for Aiken developers but brings back the pinning problem.
9. **Script-size headroom differs.** Aiken is smaller here, but `.jsc` contracts that are near 16 KB under JuLC might
   fit under Aiken and not the other way round, so a contract's size limit check must be per backend.
10. **Canonical encodings.** Inline-datum equality is Data equality on both sides, so canonical encodings
   (CCL's sorted map keys, `SortedMaps`) matter equally for both backends. Nothing new, but the Aiken support library
   must not reorder anything the JVM does not.

## 8. Not covered by the spike

Params on a real contract (only a probe), assets, maps (`MapVerifier` by hash), owned/keyed objects, intents,
composition, purposes, time annotations, events, and DevKit (Yaci) end to end. The harness evaluates scripts with
JuLC's VM; a DevKit run would also exercise the ledger's own evaluator and cost model. That is the obvious first step
of an implementation milestone, using the existing `DslDevnetTest` path with the Aiken script swapped in.
