# ADR-0025: Native formal verification for Joust contracts

**Status** — Proposed (r2, source preview implemented). [Usage and current limitations](../reference/verification.md).

**Date** — 2026-12-15

**Tracks** — [#135](https://github.com/bloxbean/joust/issues/135). Coordinates with [#41](https://github.com/bloxbean/joust/issues/41) and [#93](https://github.com/bloxbean/joust/issues/93).

**Baseline** — Joust `b1cc69e9`, JuLC `0.1.0-pre22`. The source preview now targets [JuLC 0.1.0-pre24](../../gradle/libs.versions.toml).

**Builds on** — [ADR-0009 D4](0009-option-i-params-auth-invariants-events.md), [ADR-0018](0018-jsc-2-immutable-contract-language.md),
[ADR-0017](0017-joust-cli-and-gradle-plugin.md), [ADR-0020 §12](0020-offchain-uplc-transitions.md) and
[ADR-0021](0021-jsc-language-server-and-vscode-extension.md).

## 1. Decision in brief

Developers declare named properties alongside their contract. **Joust checks the source transition with Z3 by
default. The planned high-assurance path uses JuLC to check the exact compiled validator with Lean 4 and
IOG Blaster.** The [pre22 pilot](../research/formal-verification/baseline.md) blocks artifact proofs.
High assurance currently fails for every selection. Each result names its subject, assumptions and limits. A property can pass on one subject and remain
unresolved on the other.

Ship JSC first. Java follows through a second typed frontend to the same verification model. Ordinary builds
type-check declarations. Only explicit verification invokes proof tools. Proof declarations add no validation
conditions, redeemer fields or script bytes. Existing runtime invariants keep their current meaning.

## 2. Context and trust boundary

[Counter2](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Counter2.jsc) illustrates three different
claims. A positive increment increases the count. Every live state reachable from creation has a nonnegative count.
Every accepted reset has the owner's signature. The first is a local postcondition, the second needs induction, and
the third needs a precisely identified subject. At source level we can check the declared authorization rule.
Only an independent check against the spending script can establish what that script enforces within a ledger model.

The [research note](../research/formal-verification-plan.md) records a [replayable experiment](../research/formal-verification/counter.mjs).
Z3 found a counterexample to an intentionally overbroad claim that no update ever decreases the count. The reference
interpreter replayed `init → increment(1) → reset`, giving `0 → 1 → 0`. That experiment manually projects one
fixture. Automatic translation and exact-script verification are deliverables below.

| Result subject | What a successful result establishes | What is trusted or excluded |
| --- | --- | --- |
| Source transition | A named property for every modeled input satisfying the reported premises. Complete induction covers arbitrary finite live traces in that model. | Trust the frontend, translation, domain and solver. No claim about compilation, transaction acceptance, budget, liveness or deployment. |
| Exact validator | A named property of successful executions of the identified script and purpose in JuLC's recorded model and bounds. | Trust the artifact binding, interpretation of the property and the dependencies of the reported proof class. Paths beyond fuel or decoding bounds remain uncovered. |
| Concrete replay | An identified execution produced the recorded result. | A witness or regression test. It cannot establish a universal claim. |

The primary risk is a convincing report for a weaker claim. Missing branches, circular assumptions, empty domains,
the wrong script, stale evidence and silently dropped properties all block success. No result certifies a contract as
generally safe. This ADR leaves general compiler correctness, off-chain application behavior and temporal properties
outside scope.

## 3. Decisions

### D1. Native JSC declarations

This complete example specifies the language extension. The ordinary invariant is executable. The three
`verify` declarations are proof requests. The example is intended for the new frontend.

```jsc
jsc 1
package demo

contract Counter(maxDatumBytes = 128) {
  state { count: Int, owner: Key }

  init() {
    return { count: 0, owner: caller }
  }

  action increment(by: Int) {
    require(by > 0, "increment must be positive")
    return { ...state, count: count + by }
  }

  action reset() only owner {
    return { ...state, count: 0 }
  }

  destroy close() only owner {
    pay(owner, balance)
  }

  invariant nonNegative = count >= 0

  verify invariant nonNegative

  verify action increment {
    ensures exactDelta = next.count == old.count + args.by
    ensures grows = next.count > old.count
    ensures sameOwner = next.owner == old.owner
  }

  verify action reset {
    ensures clears = next.count == 0
    ensures authorized = signedBy(old.owner)
  }
}
```

A developer who wants only a static property may instead write `verify invariant nonNegative = state.count >= 0`
without a runtime declaration of that name. Adding an ordinary `invariant` can change a script. Adding or editing
only a proof request must preserve it.

```text
member      ::= "verify" "invariant" name [ "=" predicate ]
              | "verify" "action" name "{" clause+ "}"
clause      ::= "ensures" name "=" predicate
```

- Resolve references after all members have been declared. The short form selects one existing state invariant
  and reuses its checked body. The definition form creates a proof-only predicate. Reject duplicates across those
  forms, shadowing a runtime invariant with a definition, missing targets and duplicate requests. Multiple named
  invariants are independent. Allow one nonempty block per direct action and unique clause names within it.
- Bind `state` to the state under examination in a proof-only invariant. In a clause, `old` is the input record,
  `next` the returned record and `args` the declared action arguments by name. In JSC, bind
  `reads.field` to the typed snapshot of a declared `reads params.field` on that action.
  Require explicit qualification.
  `signedBy(k)` tests the modeled transaction signer set by key content. It is available only in action clauses.
  `only owner` requires membership. It does not require the owner to be the sole signer or the caller.
- These words are contextual. A field named `next` remains accessible as `old.next`. Use existing JSC expression
  precedence, typing, naming and statement boundaries. Predicates must be total, pure and Boolean. No user
  assumptions, effects, arbitrary Java calls, raw solver text or recursive proof functions. Unknown names, illegal
  scopes and ill-typed declarations are build errors. A well-typed target outside the implemented model yields
  `UNSUPPORTED` during verification.
- The first grammar selects ordinary state invariants and direct actions. Init receives a base obligation
  automatically. Destroy has no next state, and views produce no state. Reject a view, init, destroy or owned
  method used as a direct action target. Later target kinds require a grammar and semantics amendment.
- Property identity is the fully qualified contract plus `/invariant/<name>` or `/action/<action>/<clause>`.
  For example, `demo.Counter/action/reset/authorized`. Source lines locate diagnostics and never determine identity.

### D2. Executable semantics and proof obligations

Use [JSC call semantics §§2–2.7](../reference/jsc-2-semantics.md). For each entry point `a`, build
`T_a(p,s,x,e,r,f)` from the checked implementation. Here `p` denotes fixed deployment parameters, `s` the
input state, `x` the arguments, `e` the environment, `r` the returned state and `f` the ordered effects.
Omit inapplicable slots. Quantify over all inputs of the declared domain. Keep the same parameters for every
step of one deployment.

**T covers steps 1–7.** Bind arguments, apply the declared modifiers, check inputs, evaluate the actual guards,
statements, selected branches and result, then collect successful effects. Preserve evaluation order, short-circuiting
and failures. A failed guard or operation refuses that path and discards its effects. A timeout gives no answer.
The transition-only interpreter skips modifiers, so its result alone is insufficient to define T.

**Exclude step 8 from T.** No generated output invariant or output quorum check may be assumed, including checks
for other invariants. The full call `C_a` adds step 8 back for replay and feasibility. A result that a runtime
filter refuses can therefore refute *preservation by the body*. This is useful even when the filter is intentional.
It does not by itself exhibit a transaction that the validator accepts.

For predicate `I`, let `holds(I,s)` mean that evaluation is defined and true at state `s` under the fixed `p`. Ask for a satisfying assignment to
each counterexample query. Any free input in the query is existential.

| Obligation | Counterexample query |
| --- | --- |
| Each creation route | `T_init(p,x,e,r,f) ∧ ¬holds(I,r)` |
| Each live update | `holds(I,s) ∧ T_a(p,s,x,e,r,f) ∧ ¬holds(I,r)` |
| Action clause P | `T_a(p,s,x,e,r,f) ∧ ¬holds(P,(p,s,x,e,r,f))` |

An action clause ranges over well-typed inputs, including unreachable states. It assumes no selected invariant.
Each inductive step assumes only its own predicate on the input. Selecting another property cannot strengthen
the premises. Mutual induction and additional assumptions are deferred. A countermodel for a step may show only
that the predicate is too weak for induction. Label reachability separately.

Enumerate creation and live-write routes from the contract before lowering any body. Partition by state subject.
A simple terminal destroy closes its trace and requires no preservation step. A migration into a contract is a
creation route. Never treat adoption as an ordinary terminal exit on the receiving side. An unmodeled creation,
batch, shared update or other possible writer blocks the entire affected invariant. An unrelated action clause
may still be checked if its complete dependencies are supported.

**Non-vacuity.** Check satisfiability of each row's premises without the negated claim. Also require a feasible
full source call with the same premises, including input I for an inductive step, for a passing row. Check a
witness for creation for every invariant. A satisfiable violation remains a failed obligation even if the full
call always refuses. Otherwise empty premises or no successful full call gives `VACUOUS`. An unmodeled filter
or inconclusive feasibility check prevents a pass. Local feasibility does not establish reachability from init
or availability for every parameter choice. Report it per entry point. A conditional Boolean expression obeys
the evaluated branch semantics. Do not present an unreachable branch as separately exercised.

### D3. The first supported domain

| Construct | Decision |
| --- | --- |
| State and arguments | Single direct instance, finite immutable records over `Int`, `Bool` and `Key`, projections, literals, construction, spread and local bindings. Check the same input shapes as the frontend. |
| Arithmetic | Mathematical integers, comparisons, equality, addition, subtraction, negation and multiplication by integer constants. Generate quantifier-free linear integer arithmetic with Boolean connectives and conditional terms. Never approximate with machine integers. |
| Keys and signers | Equality by content. Use symbolic key identities for the finite observed keys, with consistent membership for equal identities and fresh concrete 28-byte representatives for distinct ones. Permit any signer set consistent with the modeled calls. When the context supplies a caller, it must sign. A context-free action gains no signature premise. |
| Flow | Direct init and action, `open`, `only`, caller, `require`, conditionals, lazy Boolean operators and explicit returns. Include both arms with path conditions. Explicitly represent success or refusal. |
| Parameters and reads | Deployment parameters remain fixed across the step. Reads are typed snapshots without foreign invariants or ledger linkage. |
| Time and receipts | Only `usesCtx` routes assume a signed caller and `0 < validTo - validFrom <= maxValidityMs` (default 3,600,000 ms). `after(t)` uses `validFrom >= t` and `before(t)` uses `validTo <= t`. Context-free time and balance claims are unsupported. Payable receipts are nonnegative and other receipts are zero. Balance is independent of ledger outputs. |
| Payouts | Negative payments refuse the call. Sum positive declared lovelace payments by recipient on the executed branches. |
| Unsupported | Division and remainder, nonlinear products, recursive calls, loops, collection contents beyond §8, opaque libraries, asset effects, owned writers, batches, migrations, composition and script-purpose handlers. |

Unknown operations fail at the smallest complete dependent obligation. Reject any translation that would use an unconstrained
replacement value, drop a guard, assume a helper succeeds or infer a ledger rule. Bounded unrolling never
establishes induction. An ordinary
terminal `close` with a payout in D1 has no live result. Its payout is outside that invariant's footprint and must
appear as excluded coverage.

When extending the domain, add test vectors and an explicit interpretation per capability. Preserve ADR-0009's
and ADR-0018's restrictions on batched and Merkle-backed invariants. For owned objects, creation, replacement and
moves that change either holder require separate obligations. Keep owned proofs unsupported until every route is
enumerated. For time, use the whole validity window and the specified endpoints. A declared payout describes an
effect of the source call. Proof of delivery needs transaction outputs and their binding to the consumed instance.
Never infer that delivery from a change in an accounting field.

### D4. One checked model, two frontends

```text
JSC checked Ir.Program + checked declarations     Java attributed trees + ContractIR
                      \                          /
                       typed transitions and properties
                         |                         |
                source obligations           reviewed mappings
                         |                         |
                    SMT-LIB → Z3        exact UPLC + JuLC → Lean / Blaster
                         |                         |
                       per-subject reports and replay evidence
```

1. Extend `Syntax`, `Parser`, `Checker` and the [JSC frontend](../../julc-state-dsl/src/main/java/org/julclang/state/dsl/v2/JscV2.java).
   Keep proof expressions separate from executable declarations. Lower a fully checked program through a
   package-local adapter. Expression nodes retain types, resolved slots, operation identity and source spans.
   Never use the editor's recovering tree to run a proof. Update formatting, tree-sitter, highlighting,
   language-server navigation, rename and diagnostics together with the grammar.
2. Project into a closed, versioned model of declarations, routes, guards, successful and refused results, effects,
   dependencies and property targets. Share typed field and check identities with [#41](https://github.com/bloxbean/joust/issues/41)
   where available. Do not parse generated Java text or make that refactor a prerequisite. Derive each property
   from the author's declaration independently of the code being checked. Generating a desired expression by
   copying the implementation would test the translator against itself.
3. Recheck the source closure in memory for verification. Gradle records relative names and SHA-256
   digests at generation and Java compilation, checks them again at task completion, and caches the
   manifests with the outputs. Compare those inputs before proof construction, including imported
   JSC libraries against the exported IR. npm passes a private snapshot of the checked Wasm build.
   Keep [executable IR format 2](../reference/jsc-2-ir.md), ABI and descriptions unchanged.
   Write the verification inventory and evidence separately (schema 2). The proof and DSL jars
   share the package `org.julclang.state.dsl.v2` for access to package-private checked nodes.
   Run them together on the classpath at the same version.
4. Add an off-chain `julc-state-proof` runner and keep solver dependencies out of the on-chain
   `julc-state-verifier`, annotation processor, Web Image, editor and runtime. Generate deterministic, inspectable
   [SMT-LIB](https://smt-lib.org/logics.shtml) queries from typed nodes. Use generated symbol IDs and a separate
   source map. Invoke a pinned Z3 executable with argument arrays, bounded time, memory, output and query size.
   No raw contract text becomes a solver command. Malformed answers or a lost worker never count as refusal or success.

### D5. Java contract declarations

Use typed, source-retained annotations on methods of a Java `@StateContract`. The following methods
express two static obligations inside [Counter](../../examples/counter/src/main/java/org/julclang/state/examples/counter/Counter.java).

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

- Add `@VerifyInvariant` to an existing `@Invariant` method to select its executable predicate. `@ProofInvariant`
  defines an independent static predicate. Never combine those two roles. Method names supply stable property
  names. Reject overloaded property names and ambiguous targets.
- Proof methods must be static, return primitive `boolean` and contain a single pure return expression.
  Require the state's exact type for an invariant. An action clause receives the input state, declared user
  arguments in order and output state. Resolve the target and types at compilation. No implicit `Ctx`, params or
  effect argument in the first Java subset. References from executable code to proof methods are errors.
- [ContractIR](../../julc-state-processor/src/main/java/org/julclang/state/processor/ir/ContractIR.java) and
  [TransitionIR](../../julc-state-processor/src/main/java/org/julclang/state/processor/ir/TransitionIR.java)
  supply signatures and modifiers. Read **both** predicate and transition bodies via javac attribution following
  [SubsetLint](../../julc-state-processor/src/main/java/org/julclang/state/processor/SubsetLint.java) and the scoped query in
  [Toolchain](../../julc-state-toolchain/src/main/java/org/julclang/state/toolchain/Toolchain.java).
  Copy plain values within the query. Never retain compiler objects or execute user predicates to extract formulas.
- Match resolved symbols for record constructors and accessors, `Require.that` and reviewed `BigInteger` operations
  including `add`, `subtract`, `compareTo`, `signum` and value equality. Reject narrowing, byte-array reference
  equality and unrecognized calls. Translate each declared modifier even if the Java method body omits it.
- Source retention does not remove a method from JuLC's input. Ship inline methods only after the packaging,
  reachability and byte-identity checks in §7 pass. If they fail, defer inline Java support and amend this ADR
  before introducing a companion source set. Do not silently switch formats or translate arbitrary Java.

### D6. Exact-artifact assurance through JuLC

**Joust owns the property and its mapping to the generated contract. JuLC owns exact artifact binding, the
typed validator specification, Lean generation, IOG Blaster execution and the original certificate.** Use the
pinned [JuLC verification API](https://github.com/bloxbean/julc/blob/b782bf4c1858a779c4d2e60ae5273c8c888edfc9/docs/src/content/docs/guides/formal-verification/typed-dsl.md).
Do not maintain a second Blaster runner or generate arbitrary Lean from JSC.

1. Bind the selected property to the exact deployment candidate, compiler options, script bytes, script hash,
   blueprint entry, purpose and applied parameters. Compare both bytes and hash on any observational recompile.
   An unapplied template cannot stand for an applied deployment. A different optimizer profile or off-chain
   transition program cannot replace the validator. Report deployment identity only when that identity is checked.
2. The pinned [JuLC loader](https://github.com/bloxbean/julc/blob/b782bf4c1858a779c4d2e60ae5273c8c888edfc9/julc-cli/src/main/java/org/julclang/cli/cmd/verify/DslContractLoader.java)
   rebuilds a JuLC project. Test an exact project export first. If project reconstruction or schema projection
   fails, request a reusable compiler-owned adapter upstream. Keep the affected mapping unsupported meanwhile.
3. Select the purpose and dispatch variant explicitly. In the Java Counter baseline the spend datum is
   `@julc:Data`. The [generator](../../julc-state-processor/src/main/java/org/julclang/state/processor/gen/ValidatorGenerator.java)
   obtains the inline datum from the resolved own input. Derive the instance from that input and its token.
   Specify decoding, identity, uniqueness and output selection independently of validator helper results.
   A malformed or absent required output must fail the claimed relation, never make its antecedent false.
4. **Pilot** — for the spending purpose and Reset variant, successful execution must imply that the old owner's
   key occurs among the signatories. Include a successful Reset witness in the same domain and bounds. Check a
   second spender with a distinct key, and check that public Increment remains possible without owner authorization.
   Next, for Increment, require a unique continuing output at the required address carrying the same instance token,
   an inline state with the specified count delta and unchanged owner. Establish creation separately on the mint
   interface. Amount preservation and payout binding need their own goals.
5. The source proof of preservation before output checks and a script proof of invariant enforcement after them
   are different propositions. Give the latter its own mapped goal and wording for mint and each relevant spend.
   Record all required subgoals per property. No available mapping means `UNSUPPORTED`. A missing mapping cannot
   disappear from a requested high-assurance run.
6. Retain the JuLC certificate, workspace digests, solver and model versions, ledger-domain premises, target,
   builtin inventory, CEK fuel, recursion bounds and phase outcomes. Preserve the [JuLC result classes](https://github.com/bloxbean/julc/blob/b782bf4c1858a779c4d2e60ae5273c8c888edfc9/docs/src/content/docs/guides/formal-verification.md).
   Solver-backed Blaster results remain `SMT-VALID`. Reserve `KERNEL-PROVED` for the actual classified theorem
   with audited transitive axioms. Kernel-checked auxiliary lemmas cannot upgrade the main result.

### D7. CLI and build behavior

```sh
joust verify
joust verify --property demo.Counter/action/increment/grows
joust verify --assurance high --property demo.Counter/action/reset/authorized
joust build --verify
```

- Default verification selects every explicit request and runs the source model. `--backend z3` makes that default
  explicit. `--assurance high` adds required JuLC artifact results for the selection. It never falls back to a
  source-only success. The assurance option selects the two required subjects together.
- Repeat `--property` with exact qualified IDs to narrow the run. It may also select an existing named runtime
  invariant without editing source, supporting the first milestone. Never implicitly promote every runtime
  invariant to a mandatory proof. Report the full inventory and selection. Unknown selectors, empty selections
  and missing required properties fail. A filtered run identifies itself as partial.
- `joust build --verify` builds and verifies the same successful build snapshot. A plain build never installs
  or runs a solver. A syntactically valid proof request is not evidence of verification. Preserve the usual ABI,
  lock and project trust checks. Verification cannot accept changes to them.
- Extend `JoustMain` and the Gradle plugin with `joustVerify`. Translate verification arguments to task options
  and wire the build dependency explicitly. The npm CLI delegates to the same versioned JVM runner for the
  preview, requiring JDK 25 only for that additional command in npm projects. Document tool acquisition and
  pinning. Keep ordinary npm builds independent of a local JDK. No solving in browser workers.
- Keep the JVM runner in the opt-in `@julclang/joust-proof` package. Bundling the jars would
  increase the base CLI tarball from about 12.6 MB to 24 MB. Pin the runner version and verify
  its content digest against the engine package metadata before launch. An npm delegation of
  `build --verify` uses the dedicated `verify` command so an old CLI cannot ignore a build flag.
- Write a human summary and machine-readable report under `build/joust/verification/`. A successful invocation
  requires every selected obligation at every requested level to pass. All other outcomes exit nonzero. Read the
  report for classification, since a Gradle task failure can collapse different exit codes.

### D8. Results, counterexamples and CI

A result is keyed by property ID, subject, route, goal and backend. Report individual results even when a parent
property fails. Never average coverage into a passing score.

| Status | Meaning and gate |
| --- | --- |
| `MODEL-VALID` | Counterexample query unsatisfiable, feasibility established and coverage complete for that source obligation. Passes only the source requirement. |
| `SMT-VALID`, `KERNEL-PROVED` | Original JuLC verdict with applicable bounds, identity checks and non-vacuity evidence. Passes only the corresponding artifact requirement at the allowed class. |
| `REFUTED` | Satisfiable violation in the identified model or a JuLC refutation. Fails. Keep replay and reachability qualifications separate. |
| `VACUOUS` | No qualifying success or inconsistent premises. Fails. |
| `UNSUPPORTED`, `UNKNOWN`, `TIMEOUT`, `ERROR` | Missing semantics, inconclusive solving, resource limit or failed tooling/integrity checks. All fail. Preserve the underlying reason and JuLC outcome, including `UNDETERMINED` or `COULD-NOT-EVALUATE`. |

For example, after changing addition to subtraction in D1, a source diagnostic should read like this.

```text
Counter.jsc:24 REFUTED demo.Counter/invariant/nonNegative [increment] source/preservation
  Assumes arbitrary typed inputs, mathematical integers, received = 0, old state satisfies demo.Counter/invariant/nonNegative
  old.count = 0
  args.by = 1
  next.count = -1
  Full call invariant:nonNegative
Source-model preview (declared properties). No proof of compiled validators or ledger acceptance.
demo.Counter: 3/3 direct routes modeled (translation only)
  Excluded: DESTROY close
```

Replay reconstructs typed bindings and executes the JVM transition. It checks the selected premise
and conclusion with the concrete interpreter, including declared payments and signer membership.
A mismatch fails the run and retains solver-only evidence. JS independently checks the transition and
full call when enabled and supported. Unused transaction fields used to carry signers and reads through
the interpreter contribute no symbolic assumptions. Java uses the attributed projection. Execution of
compiled Java and UPLC is separate compatibility testing. A replay establishes no reachability claim.

Retain a versioned JSON report, canonical properties, exact queries, input digests, witnesses and original
certificates. Include source spans, the complete route inventory, supported and excluded constructs, premises,
bounds, compiler profile, tool and dependency versions, stage timings and hashes of generated evidence. Store
large integers losslessly. Separate volatile timings and paths from deterministic semantic digests. Write each run to a fresh
directory and publish a completion record atomically. Consumers must match the expected run and input digests.

Strict CI compares a reviewed, version-controlled inventory of expected IDs, property and domain digests,
required subjects, permitted result classes and bounds with the current report. Fail on missing, stale, changed
or unexpected entries until reviewed. Record the source and artifact digests for each run. Recompute on change.
Never update the expected inventory as a side effect of checking. CI needs no agent. [#93](https://github.com/bloxbean/joust/issues/93)
may suggest properties from tests, subject to the same independent review.

### D9. Compatibility and cost

No change to existing JSC syntax, runtime invariant behavior, ABI, transaction layout, wallet verification or
deployment workflow for projects without proof requests. Adding, moving or deleting only proof declarations
must preserve release validator bytes, script hashes, descriptions and public client interfaces. Input digests,
source maps, diagnostic locations and proof outputs may change. Check both build paths with the same target and
options. No changes to a validator to make it easier to prove.

The pinned [JuLC Blaster suite](https://github.com/bloxbean/julc/blob/b782bf4c1858a779c4d2e60ae5273c8c888edfc9/verification/blaster/README.md)
records slow preprocessing for some PV11 `Case Bool` artifacts. Benchmark the production profile first. A baseline
profile may be timed separately with its own hash, never substituted for production evidence. Record cold and
warm runs, tool acquisition, translation, preprocessing, solver time, peak memory, query count, bounds and
unresolved results. Report hardware and versions. Set CI limits from these measurements. An ordinary edit/build
loop never waits for Blaster.

## 4. Alternatives and consequences

- **Only check runtime invariants.** Concrete checks protect individual calls. They leave the author unable to
  distinguish an inductive update from one routinely stopped by the final check.
- **Start with generated Java or UPLC for every proof.** Both languages converge there, but source positions,
  branch conditions and field updates are already explicit in JSC. Recovering them from generated helpers adds
  work and couples local feedback to backend details.
- **Use only direct SMT.** This leaves the actual deployment candidate outside the evidence. Retain the separate
  JuLC integration and its trust classifications. Defer a third abstract Lean transition model and additional
  solvers until a concrete obligation requires them.
- **Add proof methods as runtime guards.** This changes contract behavior and cost, and can make the obligation
  circular. Keep executable enforcement explicit.

The cost is maintaining a small semantic translation and its tests for two languages. The narrow domain is
intentional. The initial example survey found only four of 67 JSC contracts met even a preliminary structural
filter, before accounting for division and time. Track coverage by action as well as by complete invariant.
Expand from measured gaps. Never market the preview as coverage of all contracts.

## 5. Invariants of the implementation

| ID | Required behavior |
| --- | --- |
| FV1 | Proof-only edits leave executable behavior and release artifacts unchanged. |
| FV2 | Every proof is tied to checked definitions and a complete inventory of the relevant routes. |
| FV3 | No generated output filter appears among the premises of a preservation or source postcondition query. |
| FV4 | A missing route, vacuous result, changed expectation or unresolved required check prevents success. |
| FV5 | Source, replay and exact-validator evidence remain distinguishable throughout the CLI, JSON and CI. |
| FV6 | A reported artifact result is bound to the exact script, purpose, mapped predicate, domain, bounds and JuLC evidence. |
| FV7 | Verification is reproducible from reviewed inputs without an LLM. No solver executes during normal builds. |

## 6. Delivery and dependencies

| Milestone | Deliverable and exit criterion |
| --- | --- |
| M0 · Baselines | After design review, record the existing source, ABI, validator hashes, successful witnesses and timing baselines. Independently attempt the D6 Reset mapping on Java Counter and JSC Counter2. Document a matching certificate or a precise upstream gap before freezing the mapping interface. A gap blocks artifact claims only. |
| M1 · Existing invariants | Select named runtime invariants by ID before adding grammar. Generate the D2 queries automatically from actual checked JSC for a scalar fixture with multiple predicates. Deliver feasibility, replay, JSON and negative controls. No hand-coded transition formula counts. |
| M2 · JSC preview | Ship D1, the source CLI and Gradle/npm parity, editor diagnostics, strict CI and a documented working example. Pass the source and compatibility gates in §7. |
| M3 · Exact artifacts | Ship high assurance only for reviewed JuLC mappings after the exact Reset pilot and a negative control. Add Increment and mint as independently gated capabilities. High assurance is unavailable until the requested capability exists and fails explicitly if requested prematurely. |
| M4 · Java preview | Build on the shared source model independently of M3. Deliver D5 for Java Counter, proving corresponding goals and replaying matching witnesses without changing the compiled validator. |
| M5 · Broader coverage | Prioritize [Vault](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Vault.jsc) with fixed parameters where applicable, validity intervals, payable amounts and declared payouts. Specify and test each extension before enabling it. Recount coverage. Track collections, ownership, Merkle state, composition and batching separately. |

## 7. Verification and acceptance

Use the [JSC harness](../../examples/dsl/src/test/java/org/julclang/state/examples/dsl/Dsl2Test.java) and
[Java Counter tests](../../examples/counter/src/test/java/org/julclang/state/examples/counter/CounterTest.java)
as the first catalogue. Their fixture constants are examples, never universal premises.

| Case | Required observation |
| --- | --- |
| D1 and a second independent invariant in an M1 fixture | A base row and one row per live writer for each invariant. No phantom next state for close. Positive examples for init, increment and reset. |
| Change init count to `-1` | Base violation even though the executable invariant rejects creation. |
| Change `count + by` to `count - by` | With count 0 and by 1 the transition returns −1. The full call refuses `invariant:nonNegative`. Preserve the failed induction result. |
| Weaken `by > 0` to `by >= 0` | Zero refutes `grows` while `exactDelta` remains valid. Replay a successful zero increment. |
| Make the guard contradictory | Report `VACUOUS` for an otherwise valid implication. No passing summary. |
| Add an unsupported writer or partial predicate | Withhold affected invariant results. Keep unrelated supported local claims visible. [Ratio](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Ratio.jsc) stays unsupported until division and predicate failure are modeled. |
| `counter_onTheJvmAndOnChain`, `reset_byOwner`, `reset_byNonOwner_rejected` | Demonstrate successful owner reset and refusal without the owner. Remove the signer condition in an isolated mutant, retain the original property and reproduce a failing authorization witness against that mutant's actual validator. |
| `increment_byAnyone`, `increment_wrongResult_rejected`, `increment_hugeNumberCannotOutgrowTheDatum` | Prove or classify the exact successor goal separately. A large arithmetic result can pass the source relation and exceed the 128-byte datum limit. |
| `create_wrongInitialState_rejected`, `create_ownerIsSomeoneElse_rejected` | Catalogue mint goals for initial count and owner. Spending evidence cannot satisfy them. |
| Compatibility and parity | Check with and without proof-only edits on Gradle and npm. Compare script bytes, ABI, descriptions, property digests and outcomes. Test invalid scopes, duplicate IDs, wrong types, formatting and source locations. |
| Evidence integrity | Fail on wrong purpose, different bytes or parameters, forged or stale report, absent property, missing solver, timeout, unknown response, fuel exhaustion and an always-rejecting validator. |

For D1, the current frontend lowered the executable portion with no warnings. The JS reference interpreter
reproduced the subtraction, zero-increment and contradictory-guard examples on isolated variants. These are
concrete checks. No native proof declarations, generated general SMT queries or Blaster certificates were tested
as part of this design.

### Traceability to issue #135

| Requested outcome | Decision and release check |
| --- | --- |
| Grammar, semantics, multiple named invariants and unchanged runtime enforcement | D1–D3, FV1–FV3, M1–M2 |
| Automatic Z3 result, counterexample replay, mutation, non-vacuity and worked example | D2–D4, D8, M1–M2 and §7 |
| Action postconditions, source mapping, model limits and deterministic strict CI | D1–D4, D7–D8, FV4–FV7 |
| Optional high assurance through JuLC with honest result classes | D6–D9, M0 and M3 |
| Java extension beyond the original issue | D5 and M4 |

The ADR settles the design. Implementation and acceptance evidence remain tracked separately. No issue is
closed by this document.

## 8. Preview implementation and M5 amendment

The [verification guide](../reference/verification.md) specifies the additional D1 scopes and D3
domain for deployment parameters, time, receipts, balance and declared lovelace payments.
The time and receipt restrictions are explicit input assumptions derived from the context model.
They do not restrict ordinary interpreter calls. A property covers all inputs in its stated domain.
An existence check establishes feasibility for at least one assignment, including parameters.

The runner translates checked JSC and attributed Java into the same typed nodes. Java currently
limits byte arrays to a 28-byte State.owner. Reports replay the attributed projection, with direct
Java replay and compiled validator identity checked separately in the Counter tests.
The [reviewed Counter inventory](../../julc-state-proof/src/test/resources/Counter.expected.json)
pins the example's source, checks, query digests, domain and tool requirements for CI.

The M5 extension models JSC byte strings by a bijection to the natural numbers. For length
`n`, add `(256^n - 1) / 255` to the unsigned value, preserving leading zeroes. Key and Hash stay
unsigned 224-bit values until widened. Options store presence and enums store a bounded constructor
tag. Equality checks only the active payload. The model inlines nonrecursive JSC functions,
preserving branch guards and rejecting partial output predicates. Allow arbitrary typed read
snapshots without foreign invariants or assumptions about ledger linkage.

Primitive lists expose only length and emptiness. For a quorum output check, a strictly increasing
sequence of distinct keys exists exactly when the threshold is positive and at most the length,
and the length is at most `2^224`. Apply this condition only to full-call feasibility.
Replay constructs ascending keys. This projection depends on rejecting every other observation
of list contents, including equality through a containing record. Empty maps and unobserved
fields use typed replay representatives. Reject operations on their contents. A contract may
declare unrelated owned objects while a direct State route is checked. Owned writers and
admissions remain outside the model. The [verification guide](../reference/verification.md)
lists the remaining limits. The Java projection is unchanged.

The [M5 corpus test](../../julc-state-proof/src/test/java/org/julclang/state/dsl/v2/ExampleCoverageTest.java)
uses 67 of the 68 contracts in `examples/dsl`. Guarded requires an external Java library.
Coverage rose from 20 to 108 of 224 direct creation and action routes, and from five to 20
contracts with every such route translated. The 108 routes include 59 initializers and 49 actions
across 62 contracts. Each supported route has a solver-generated
successful call replayed on the JVM and, with the CI runner configured, in JavaScript.
These counts measure coverage of the source model. The probe uses a constant true predicate.
Property and mutation tests separately check the strength of individual claims.

The [exact-script pilot](../research/formal-verification/baseline.md) is the M3 release gate.
The preview recomputes the candidate's hash and checks dispatch metadata. No property mapping
is enabled. The [JuLC #381](https://github.com/bloxbean/julc/pull/381) experiment supplied
the missing State projection but timed out before a verdict. A route-specific accepted witness
and positive and negative certificate tests remain prerequisites for high assurance.

Under ADR-0026 the application compiles with the selected on-chain backend before verification.
Both backends use the same JSC source model. The inventory records the JuLC version and the
candidate backend. For Aiken it checks the description against the separate compiler record and
the recomputed script hash. No validation of a build record implies a proof of the Aiken source
or of the final validator.
