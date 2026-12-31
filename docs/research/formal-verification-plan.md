# Formal verification in Joust contracts

Research proposal · 15 December 2026 · Joust `b1cc69e9` · JuLC `0.1.0-pre22`

> [ADR-0025](../adr/0025-native-formal-verification.md) supersedes the syntax and delivery sequence in this exploratory note. Use the ADR for implementation and this note for the experiment and baseline measurements.

**Start with named, proof-only properties in a JSC contract.** Give the developer a source location and a replayable example when a claim fails. Add typed Java specifications once the same proof engine works on a small JSC subset. In parallel with the first prototype, test whether JuLC can verify the exact generated validator. Keep the two results separate.

The first useful question is “Does my transition compute the result I intended for every allowed input?” The second question is “Does this particular compiled script enforce that result on the ledger?” The second needs transaction semantics, an exact script and a connection between the two models. A successful source check alone answers only the first question.

## What writing a property could look like

Proposed syntax inside [Counter2.jsc](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Counter2.jsc), alongside its existing actions. The current parser does not accept this block.

```jsc
verify {
  invariant nonNegative = state.count >= 0

  on increment {
    ensures exactDelta = next.count == old.count + args.by
    ensures grows = next.count > old.count
    ensures sameOwner = next.owner == old.owner
  }

  on reset {
    ensures clears = next.count == 0
    ensures sameOwner = next.owner == old.owner
  }
}
```

- An invariant covers creation and **every** path producing a live state. An action postcondition covers that action alone. Moving `grows` to a claim about every update would be wrong because the owner can reset.
- Resolve `on` to a single declared entry point. Bind `old`, `next` and `args` by type, with argument names taken from that entry point. Init has no `old`. A terminal destroy has no `next`. Reject unsupported targets. Property IDs include contract, target and name. Scope the new words to this grammar so existing identifiers remain usable.
- Require a pure, total Boolean expression. Reuse JSC's type rules and diagnostics. Start without user assumptions, arbitrary calls, loops, quantifiers, raw SMT or Lean. No new `require`, client checks, redeemers or transaction fields.
- Existing `invariant name = ...` and Java `@Invariant` remain executable rules. Allow a separate request such as `prove invariant withinCap` inside `verify` to check whether the transition itself preserves an existing rule. A failed preservation check can be intentional when the rule acts as a final filter. Never remove the filter automatically.

### Java after the JSC prototype

Example additions inside [Counter.java](../../examples/counter/src/main/java/org/julclang/state/examples/counter/Counter.java). Both annotations are proposed. The method name supplies the property name.

```java
@ProofInvariant
static boolean nonNegative(State state) {
    return state.count().signum() >= 0;
}

@Ensures(action = "increment")
static boolean exactDelta(State old, BigInteger by, State next) {
    return next.count().equals(old.count().add(by));
}
```

Use source-retained annotations and resolve the target at compile time. Require static, single-return predicates. Check the parameter list against the old state, the declared action arguments in order and the returned state. Reject ambiguity, unrecognised calls and references from executable code to proof methods. Read attributed syntax without running arbitrary user Java. Prefer these typed methods to a second expression language embedded in annotation strings.

Source retention alone does **not** erase a method from the compiler's input. First test inline methods against JuLC library discovery, lint, reachability, packaging and byte identity. If they affect compilation, use the same signatures in a companion `CounterProofs` class in a verification-only source set, linked with `@ProofsFor(Counter.class)`. Start with the companion if necessary. Keep proof dependencies out of the on-chain source bundle.

## Evidence from this repository

| Finding | Design consequence |
| --- | --- |
| [JscV2](../../julc-state-dsl/src/main/java/org/julclang/state/dsl/v2/JscV2.java) checks into a package-private [Ir.Program](../../julc-state-dsl/src/main/java/org/julclang/state/dsl/v2/Ir.java). It retains typed expressions, resolved locals, positions, modifiers and bodies. Gradle and npm expose [format 2](../reference/jsc-2-ir.md). | Lower from the checked program before Java emission. Keep the parser and type checker authoritative. The existing strict IR readers reject extra fields. |
| [ContractIR](../../julc-state-processor/src/main/java/org/julclang/state/processor/ir/ContractIR.java) and [TransitionIR](../../julc-state-processor/src/main/java/org/julclang/state/processor/ir/TransitionIR.java) carry signatures, variants and modifiers. They do not describe how Java computes a new count. | Java needs an attributed body reader in addition to contract metadata. Reuse the [SubsetLint](../../julc-state-processor/src/main/java/org/julclang/state/processor/SubsetLint.java) integration pattern and the scoped javac query in [Toolchain](../../julc-state-toolchain/src/main/java/org/julclang/state/toolchain/Toolchain.java). |
| [JSC semantics §§2–2.7](../reference/jsc-2-semantics.md) separate modifiers, the body and output checks. [Ratio.jsc](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Ratio.jsc) can return a zero denominator. The full call refuses it in the invariant. | Proving preservation after assuming the output check is circular. Replay both the body result and the full call when a runtime filter intervenes. |
| [ADR-0020 §12](../adr/0020-offchain-uplc-transitions.md) distinguishes JVM execution, off-chain transition programs and compiled validators. [ADR-0009](../adr/0009-option-i-params-auth-invariants-events.md) defines runtime invariants. | Use differential tests for agreement on concrete vectors. Preserve existing restrictions on batching and Merkle-backed invariants. Keep the on-chain `julc-state-verifier` module reserved for its existing responsibilities. |

**Coverage matters.** Generating the example suite produced 67 contract IR files. Twelve contain 16 runtime invariants. Only four contracts pass even this preliminary filter — scalar `Int/Bool/Key` state and init/action arguments, no deployment parameters or owned types, no migration init, no init/action payouts, and modifiers limited to `only` and `open`. They are Counter2, Ratio, Guards and Oracle. Ratio and Guards use division and Oracle reads time. This is a deliberately narrow first experiment. Prioritise useful action-level results even when the whole contract exceeds the supported subset. Do not describe a counter demo as broad coverage.

## A runnable experiment

Run [counter.mjs](formal-verification/counter.mjs) from the repository root with Node 22 and Z3 on PATH. The script reads the checked-in interpreter fixture, pins its digest and checks the source digest. It needs no network or Gradle build.

```sh
node docs/research/formal-verification/counter.mjs
```

The experiment extracts the integer guard and returned counts from Counter2's actual IR. It models the reset modifier with an owner-signature Boolean and states each claim independently. The run used Node 22.12.0 and Z3 4.13.0 and checked feasibility first.

| Query | Observed result |
| --- | --- |
| Can init, increment and owner reset each run in the model? | All three satisfiable |
| Can init return a negative count, or either live update turn a nonnegative count negative? | All three unsatisfiable |
| Can a positive increment fail to grow, even from an arbitrary integer count? | Unsatisfiable |
| Can a permitted reset decrease a nonnegative count? | Satisfiable with count 1. Full JSC interpreter replay gave `init → increment(1) → reset`, or `0 → 1 → 0`. |

This is a manually scoped arithmetic model of one fixture. It has no general translator and proves nothing about signatures, serialization, transaction validity or the compiled script. The replay establishes reachability for this one witness in the JSC interpreter. The intentionally false claim fails because reset behaves as designed.

I also regenerated the IR and compared Counter2 byte-for-byte with the fixture. The 15 selected JVM/harness tests and 48 JavaScript semantics tests passed. These commands reproduce the checks with a configured JDK 25 build.

```sh
./gradlew :examples:dsl:generateJsc :examples:counter:compileJava
cmp js/jsc-interpreter/test/fixtures/Counter2.ir.json \
  examples/dsl/build/generated/sources/jsc/java/main/org/julclang/state/examples/dsl/Counter2.ir.json
./gradlew :examples:dsl:test --tests '*Dsl2Test.counter_onTheJvmAndOnChain' \
  :examples:counter:test --tests '*CounterTest'
node --test js/jsc-interpreter/test/semantics.test.js
```

## What the solver checks

Define `Tₐ(s, x, e, s′)` as a supported call's input domain, declared modifiers, evaluated guards and **successful body result**, before output filters. Here `x` is the argument tuple and `e` is the modeled environment. Specify any deployment parameters once and keep them fixed across steps. Use the following counterexample queries. Free symbols range over the declared domains.

| Goal | Ask the solver whether this is possible |
| --- | --- |
| Establish invariant I | `T_init(x, e, s′) ∧ ¬I(s′)` for each creation path |
| Preserve I | `I(s) ∧ Tₐ(s, x, e, s′) ∧ ¬I(s′)` for each live update |
| Meet an action postcondition P | `Tₐ(s, x, e, s′) ∧ ¬P(s, x, e, s′)` |
| Check feasibility | The corresponding premises alone, before adding the negated goal |

Start with independent postconditions over all well-typed inputs. If later allowing an invariant premise, record its dependency and require complete base and preservation checks first. For a mutually inductive group, prove the conjunction together. Never assume the post-state invariant. For partial predicates added later, failure to evaluate the predicate is itself a violation. Model lazy branches and short-circuit operators on the paths where they execute.

An unsatisfiable counterexample query with satisfiable premises establishes the stated model property. Complete induction covers arbitrary finite sequences of modeled live steps. An ordinary destroy ends that sequence. If migration, batching, another creation route or a state-writing action lacks a translation, withhold the invariant result. A terminal payout is a separate obligation. An inductive-step witness may start in an unreachable state. Label it a failed induction step until a trace from init is found. Feasibility is a local check, never a liveness guarantee.

**The distinction that matters for authors:** `require(by > 0)` legitimately restricts successful calls. Adding `require(next.count >= 0)` can likewise make preservation trivial while refusing useful inputs. Report the guards and filters, flag vacuity and consider an explicit “these inputs must succeed” property later. Source postconditions say nothing about the size of a datum, budget or transaction inclusion. For example, a huge integer increment may satisfy the arithmetic and exceed Counter2's 128-byte datum limit.

## Why start at the JSC level?

| Approach | Where it helps | Constraint |
| --- | --- | --- |
| Generate tests from the same properties | Fast replay, regression cases and coverage of concrete scenarios | Passing examples leave other inputs unexamined. |
| Translate checked JSC into solver queries | Direct access to guards, field updates and source locations. Supports induction over live updates. | Each supported operation needs a reviewed translation. The compiler and generated validator remain outside the claim. |
| Route both languages through generated Java | A common source representation for Java and JSC | Reconstructing JSC intent from emitted helpers, checked inputs and payout plumbing adds work before the first useful result. |
| Start at the compiled script with JuLC | One backend for both languages and evidence for the deployed bytes | Even a simple count property needs ledger input and output selection. Execution bounds and raw data projection limit which questions it can answer. |

Use the existing interpreters for replay, the checked program for source proofs and JuLC for selected ledger claims. Keep a single property definition when meanings coincide. If a backend cannot express a property exactly, report that explicitly.

## Implementation design

1. **Check once.** Extend `Syntax`, `Parser`, `Checker` and `JscV2` in [dsl/v2](../../julc-state-dsl/src/main/java/org/julclang/state/dsl/v2). Keep checked proof declarations adjacent to, but separate from, the executable program. Use a package-local adapter to project both into an immutable verification model. Never run proofs against the editor's partial recovery tree. Update `JscLang`, formatting, tree-sitter, highlighting and negative diagnostics with the grammar.
2. **Share a small, closed model.** Include typed state/argument slots, resolved operations, conditions, result expressions, property IDs and source spans. Enumerate every entry point and explicit unsupported reason. Generate a separate versioned verification input for Gradle and the npm toolchain from the same checked build. Preserve executable IR format 2. Refuse stale, unknown or incomplete inputs. Bind the report to sources, imports, lockfile, model and property digests, compiler options, target and solver version. Proof edits may change source hashes and locations. Require identical ABI and deployed script bytes for proof-only edits under the same release settings.
3. **Keep solving optional.** Put solver code in a new off-chain `julc-state-proof` tool. Emit inspectable [SMT-LIB QF_LIA](https://smt-lib.org/logics.shtml) queries for unbounded linear integer arithmetic, Booleans and conditionals. Model keys solely by content equality and signer membership, preserving equality aliases. For example, assign symbolic integer identities to keys and constrain equal identities to have equal membership. No arithmetic on identities. Pin Z3 for CI, cap time, memory and query size, and never run it inside javac, the editor, Web Image or a wallet. Trust includes the checker, translation, modeled environment and solver.
4. **Explain results.** Propose `joust verify` via `JoustMain`, Gradle `joustVerify` in `JoustPlugin`, and an npm project command. Use one version-matched runner initially, documenting any local JDK requirement for npm. Normal builds type-check declarations without invoking the solver. Emit source diagnostics plus JSON, the exact queries and replay vectors. Use distinct results for established, counterexample, vacuous, unsupported, unknown and tool error. Fail requested verification on anything except full establishment, including zero selected claims. Include an explicit target inventory so deleted claims and newly unsupported actions are visible in CI.
5. **Replay and compare.** Reconstruct typed witnesses, rerun the JSC interpreters and compare against generated Java, transition UPLC and `StateHarness` where applicable. Distinguish a model witness, a reproduced source call and a validator-accepted transaction. A mismatch on the same modeled semantics blocks release of that translation. A validator refusal from an excluded constraint gets its own explanation. Keep a regression vector for every confirmed discrepancy.

### Reuse JuLC for the compiled script

JuLC's pinned [verification guide](https://github.com/bloxbean/julc/blob/b782bf4c1858a779c4d2e60ae5273c8c888edfc9/docs/src/content/docs/guides/formal-verification.md) and [typed Java DSL](https://github.com/bloxbean/julc/blob/b782bf4c1858a779c4d2e60ae5273c8c888edfc9/docs/src/content/docs/guides/formal-verification/typed-dsl.md) describe an experimental Lean/Blaster pipeline with artifact-bound evidence. Use it for a separate validator result. Do not duplicate symbolic UPLC execution in Joust.

I inspected the generated Java Counter validator and its CIP-57 blueprint. The mint and spend entries share script hash `f46416f87d4622250ec7554fc583bd1f9d46bf2de04521ceddefa5cb`. The spend datum schema is `@julc:Data`. [ValidatorGenerator](../../julc-state-processor/src/main/java/org/julclang/state/processor/gen/ValidatorGenerator.java) reads the actual inline state from the resolved own input. Its `Calls` variants include Increment, Reset and Close. Thus a generic “datum.owner signed every spend” both lacks a typed owner field and wrongly covers public increments. JSC Counter2 also compiles to a different script hash. Each needs its own evidence.

**First artifact experiment**

1. Use the exact JuLC pin. Its [DslContractLoader](https://github.com/bloxbean/julc/blob/b782bf4c1858a779c4d2e60ae5273c8c888edfc9/julc-cli/src/main/java/org/julclang/cli/cmd/verify/DslContractLoader.java) expects a JuLC project and rebuilds it. Test a generated project with the same library sources and options, or expose an upstream adapter for Joust's compiler-owned schema and blueprint. Require byte and script-hash agreement before proceeding. Select spending explicitly.
2. Check whether the DSL can express strict decoding of the own input, the Reset variant and the signatories. The first goal is to show that every successful modeled Reset includes the input owner's signature. Establish a feasible Reset, and use a deliberately false property as a control. If raw data projection is missing, document the minimal reviewed JuLC adapter needed. Do not substitute a typed wrapper validator.
3. Next, select the continuing output by instance token and address, require uniqueness and decode the inline state. Check the Increment relation against its redeemer. Handle creation on the mint interface separately. Record bounds, domain, parameter application, exact property and JuLC certificate. Preserve JuLC's distinction between `SMT-VALID` within recorded fuel and `KERNEL-PROVED`. A timeout or unsupported interface remains unresolved.

I checked that the Java Counter script's builtin tags fall within the pinned [generator's allowlist](https://github.com/bloxbean/julc/blob/b782bf4c1858a779c4d2e60ae5273c8c888edfc9/julc-cli/src/main/java/org/julclang/cli/cmd/verify/VerificationProjectGenerator.java). I did not run a JuLC proof. Schema projection, symbolic cost and successful certificate generation remain open. Even a certificate for Reset would leave general compiler correctness open. For the longer-term relation between ledger steps and abstract steps, see [Structured Contracts in the EUTxO Ledger Model](https://doi.org/10.4230/OASIcs.FMBC.2024.10).

## Delivery plan and decision gates

| Milestone | Deliverable | Exit test |
| --- | --- | --- |
| M0 · Two feasibility checks | Replace the fixture-specific projection with a checked-IR visitor. In a separate experiment attempt the JuLC Reset goal above. | Counter2 yields nonnegativity, exact delta, owner preservation and strict growth. Replay a false claim. Record a matching JuLC result or the precise gap. A gap blocks only the artifact track. |
| M1 · JSC preview | Inline grammar, types, solver and CLI for direct single-instance init/actions. Include immutable records, `Int`, `Bool`, key equality, caller, `only`, guards, branches, addition, subtraction and multiplication by constants. | A changed guard from `>` to `>=` breaks strict growth at zero. A contradictory guard is vacuous. An unsupported writer blocks induction. A proof-only edit leaves script bytes and ABI unchanged. Gradle and npm agree on properties and outcomes. |
| M2 · Useful coverage | Add fixed scalar parameters, explicit validity windows, payable inputs and declared payouts. Model [Vault](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Vault.jsc) withdrawal as total decreasing by amount and a payout obligation to the old owner. | Exercise zero, full withdrawal and time boundaries. Distinguish declared payouts from amounts actually delivered on the ledger. Recount supported actions and complete contracts. Keep [Guards](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Guards.jsc) and Ratio unsupported until definedness, lazy evaluation and signed division toward zero are tested. |
| M3 · Java parity | Read attributed record construction, accessors, `BigInteger` operations, `Require.that` and supported modifiers into the same model. Add typed proof methods, checking both processor and embedded javac paths. | Java Counter and JSC Counter2 agree on corresponding claims and witnesses. Reject byte-array reference equality, unknown helpers and narrowing conversions. No new proof code in validators. |
| M4 · Artifact preview | Enable explicit artifact verification only for reviewed mappings that passed M0. Archive the original JuLC result with the source report. | Reject mismatched scripts, wrong purposes, stale certificates and insufficient coverage. Keep a separate verdict per property and artifact. |

**First implementation PR:** introduce the model and Counter2 tests behind an internal API, with no public syntax or packaging commitment. Include the negative, vacuous and unsupported examples. Use the results to write an ADR before freezing grammar or distributing a solver. Defer collection sums, Merkle proofs, owned/keyed objects, batches, cross-contract composition, recursion and temporal liveness until each has explicit semantics and independent tests.
