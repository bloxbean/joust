# Verifying a contract

The preview checks source properties on direct calls. It runs a local Z3 process and replays
concrete witnesses. A passing result makes no claim about ledger acceptance, script size, fees,
execution budgets, or deployed bytes. See [ADR-0025](../adr/0025-native-formal-verification.md).

## Try the checked example

Use JDK 25 and put Z3 on PATH. The CI version is 4.13.0, available from the
`z3-solver==4.13.0.0` Python wheel in a virtual environment. Set `JOUST_Z3_VERSION=4.13.0`
to reject other versions. From the repo root, run the [Counter example](../../julc-state-proof/src/test/resources/verified/Counter.jsc).

```sh
./gradlew :julc-state-proof:verifyContracts --args='--src src/test/resources/verified'
```

This development runner reads the source directory relative to the proof module. It bypasses
project build checks. In an npm project, add the optional runner at the installed CLI version.
The CLI also checks the runner digest, since development builds can share a version.

```sh
npm i -D --save-exact "@julclang/joust-proof@$(node -p "require('./node_modules/@julclang/joust/package.json').version")"
```

Gradle resolves the runner through the plugin. In an application, run one of

```sh
joust verify
joust verify --property demo.Counter/action/increment/grows
joust build --verify
./gradlew joustVerify
```

The application commands compile first. Resolve any ABI or lock changes through the normal build
review process. Regular builds check the declarations without starting Z3. The npm verification
command requires Java too. Neither runner installs a solver.

### Use the configured on-chain backend

For a JSC project, keep the default JuLC backend or use the project's usual Aiken configuration
(`"onchain": "aiken"` in `joust.config.json` or `joust { onchain = 'aiken' }` in Gradle).
Aiken builds require the pinned Aiken v1.1.23 compiler and, for npm, the matching
`@julclang/joust-aiken` package. Run the same verification command in either project.
`--backend z3` selects the solver. The JSC properties and solver queries stay the same
when you switch compilers. The compiler's own restrictions on contracts still apply.

For the JSC Counter from `create-joust`, put this block inside `contract Counter` and run
`npx joust verify` from the project root.

```text
verify action increment {
  ensures grows = next.count > old.count
}
```

Expect `MODEL-VALID` for `app.Counter/action/increment/grows`. Change the guard from
`by > 0` to `by >= 0` and run again. The result becomes `REFUTED` with a zero increment.
Restore the guard before continuing.

## Declare checks

Inside the contract, select an existing executable invariant or define a proof-only predicate.
Use one block per action. A proof-only declaration has no on-chain cost.

```text
verify invariant nonNegative
verify invariant staticLowerBound = state.count >= 0
verify action increment {
  ensures grows = next.count > old.count
  ensures exactDelta = next.count == old.count + args.by
}
verify action reset {
  ensures authorized = signedBy(old.owner)
}
```

The example reports eight rows. The existing invariant generates three checks, on creation,
increment and reset. The other five check individual postconditions. Close destroys the instance
and has no successor. Adding the second invariant above generates three more rows.
Each step assumes only its own invariant. Action clauses assume no invariants. Typed inputs can
include unreachable states. A counterexample can therefore show that a stronger invariant is needed.

Try weakening the positive increment guard to `by >= 0`. A zero increment refutes `grows`
while preserving `exactDelta`. Replacing addition with subtraction can violate the invariant
before the output check rejects the call. The report distinguishes those two outcomes.

## Review evidence

Each run creates a new directory under `build/joust/verification` (npm uses the configured output's
`verification` directory). Read the path printed by this invocation. The report includes the source
hashes, inventory, SMT queries, statuses and replay data. With the JVM runner, set
`JOUST_JSC_RUN_VECTORS` to the absolute path of `js/jsc-interpreter/bin/run-vectors.js`
for a second check of JSC transitions and full calls. The npm command supplies that path.
The JVM independently evaluates the induction premise and the predicate on the concrete transition.
A failed replay keeps the solver assignment for inspection and fails the gate. The JSON
`violation` field distinguishes a solver-only assignment from a reproduced violation.

The schema 2 inventory lists route-specific assumptions and translation coverage. A modeled
route can have no selected property. Read the result rows to see exactly what was checked.
The CLI marks filtered runs as partial and names excluded and unsupported routes.
Each invocation that starts the proof runner retains its own report directory, including failures.
Archive any evidence you need, then remove old `run-*` directories or clean the build output.
Keep reviewed inventories outside the output tree. Regenerate and review older inventories before use.

Exit 0 means every requested check passed. The npm and native launchers use 2 for verification usage
errors they diagnose directly. A refutation, missing tool, unsupported check or inventory mismatch
returns nonzero (normally 1). Gradle may combine these into the same failure code.

Only `MODEL-VALID` passes the source gate. Each passing route also needs a successful call.
A false property, contradictory guards, unsupported translation, empty selection, missing solver,
timeout or tool error fails verification. Repeat `--property` for a partial run. An existing
runtime invariant can be selected by ID without a verify declaration.

For strict CI, review the successful run's `inventory.json`, copy it outside the output tree,
commit it and pass `--expected path/to/reviewed.json` with the same selection. The runner solves
again and compares sources, checks, selection, statuses, query digests, limits and solver version.
The inventory also records the JuLC dependency version and the build candidate for each selected
contract. Look under `candidates` for the backend, script or template hash and, for Aiken, compiler
version and build record digest. Switching backends requires a fresh review.
It never trusts a previous success report. Review any changed inventory before replacing it.

## Exact validator assurance

`--assurance high` currently **always fails**. It records the candidate, checks the encoded
Plutus V3 script hash, and reports the required mint or spend dispatch separately from each
source row. This is an integrity check on build outputs. It does not establish equivalence
between source and validator. Missing or inconsistent artifacts are errors.
The [JuLC pilot](../research/formal-verification/baseline.md) reproduced the Counter scripts.
The follow-up with [JuLC #381](https://github.com/bloxbean/julc/pull/381) projected the
inline State decoder but timed out without a verdict. Upgrading to JuLC 0.1.0-pre24 does
not supply that missing evidence. No Blaster certificate is produced or accepted.
Source results establish no property of generated Aiken code or compiled UPLC.

## Java contracts

The [Java Counter](../../examples/counter/src/main/java/org/julclang/state/examples/counter/Counter.java)
uses static, source-retained declarations.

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

Use `@VerifyInvariant` together with an existing `@Invariant` to check its executable predicate.
Proof methods have one pure return expression. A postcondition takes the old state, user arguments
in declaration order and the new state. Java verification reads resolved javac symbols with
annotation processing disabled. The initial subset includes the nested State record, BigInteger
arithmetic and comparisons, direct guards, caller, `@OnlyOwner` and `@SignedBy`. Unsupported
bodies and modifiers fail the affected checks. Avoid primitive arithmetic and reference equality.
The report replays the attributed projection through the interpreter. The Counter example tests
separately exercise compiled Java methods. The verifier does not load user classes to execute proofs.

## Time, parameters and payouts

In [Vault](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Vault.jsc), add these members
before the contract's closing brace. [The regression test](../../julc-state-proof/src/test/java/org/julclang/state/dsl/v2/VaultProofTest.java)
does this in memory against the real example.

```text
verify invariant solvent = state.total >= 0
verify action deposit {
  ensures credited = next.total == old.total + received
  ensures positive = received > 0
}
verify action withdraw {
  ensures unlocked = validFrom >= old.unlockAt
  ensures authorized = signedBy(old.owner)
  ensures debited = next.total == old.total - args.amount
  ensures paid = paidTo(old.owner) == args.amount
}
```

The model checks nine obligations. It assumes a signed caller for a call with context, a finite
window **only on routes that use Ctx** with `0 < validTo - validFrom <= maxValidityMs` (default 3,600,000 ms), and a nonnegative
`received` for payable calls, zero otherwise. These assumptions restrict the input domain compared
with arbitrary raw interpreter calls. `before(t)` uses the end of the window, `validTo <= t`.
`after(t)` uses its start, `validFrom >= t`. Time and balance claims on context-free routes are unsupported.
An `only` guard requires the named signer. A read supplies a typed snapshot. Neither introduces
a caller or time window. Replay may fill unused transaction fields to carry signers or reads
through the interpreter. Those placeholders are absent from the symbolic inputs.
Balance on a Ctx route is a symbolic integer with no ledger relation.
Use `params.field` in either kind of predicate. Parameters are symbolic and fixed across a transition.
An induction proof applies to every modeled deployment. A feasibility witness shows one possible call,
not that every possible configuration permits one.

`paidTo(key)` sums declared lovelace payments to a matching key on the executed branches.
A negative amount refuses the call. A zero amount adds no payment. Replay compares the ordered
payouts. The check does not prove that a transaction delivers funds.

## More JSC properties

[Desk](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Desk.jsc) reads a price from
an Oracle. Its action declares `p: reads params.feed`. In a postcondition, name the read by
the parameter field, `reads.feed`. Only reads declared by that action are in scope.

```text
verify action quote {
  ensures copied = next.price == reads.feed.price
}
```

This proves that the action copies the supplied price. Changing the assignment to keep the old
price produces a replayable counterexample. The model allows every well-typed snapshot, so a
positive price, a recent timestamp or a particular on-chain origin needs separate evidence.
The snapshot appears under `vector.tx.reads` in replay data.

[StakedCounterV1](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/StakedCounterV1.jsc)
only lets the admin set a successor while the old byte string is empty. The empty string
`#` differs from the single zero byte `#00`. The action permits an empty replacement. The invariant below covers creation, increment and setting the successor.

```text
verify invariant nonNegative = state.count >= 0
verify action setSuccessor {
  ensures wasEmpty = old.successor == #
  ensures copied = next.successor == args.next
  ensures authorized = signedBy(old.admin)
}
```

[Pledges](../../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Pledges.jsc) lets the owner
set or clear an optional key. One equality checks both cases, including the key inside `Some`.

```text
verify action setBacker {
  ensures assigned = next.lastBacker == args.who
}
```

### Current JSC limits

| Feature | What the source model checks |
| --- | --- |
| Bytes and hashes | Content equality, literals, conditional selection, widening to Bytes and the 28-byte checks in `asKey` and `asHash`. |
| Options and enums | Construction, copying and equality of the active payload, plus lazy `??` in executable code. Pattern matching remains unsupported. |
| Lists of primitive values | Empty literals, copying, `.length` and `.isEmpty`. Membership, element access, iteration and list equality remain unsupported. |
| Quorum | A successful call must satisfy each applicable output quorum check. No output filter is assumed when searching for a violation. Actions requiring a signing quorum remain unsupported. |
| Other fields | Direct state writers can carry maps, BigMaps, composite lists, credentials, addresses and asset values. The model supports empty map construction. It rejects content comparisons, map operations and asset operations. |
| Helpers | Nonrecursive JSC functions whose bodies translate, including `min`, `max` and `abs`. |
| Owned objects | Ordinary instance writers can coexist with owned declarations. Proofs of owned methods, admissions and transfers remain unsupported. |

Replay uses concrete representatives for unobserved data, including empty maps and ascending keys.
It refuses oversized witnesses instead of bounding the solver's input domain. Closing payouts,
batches, migration, division, nonlinear products and cross-contract execution remain outside the preview.
The Java frontend retains the narrower subset described above.

### Reproduce the coverage count

From the repository root with the CI solver and Node available, run

```sh
JOUST_Z3_VERSION=4.13.0 JOUST_JSC_RUN_VECTORS="$PWD/js/jsc-interpreter/bin/run-vectors.js" \
  ./gradlew :julc-state-proof:test --tests '*ExampleCoverageTest' --info
```

The [corpus test](../../julc-state-proof/src/test/java/org/julclang/state/dsl/v2/ExampleCoverageTest.java)
checks translation and asks for one successful call on each supported route. It prints the exclusions
and totals. The [property tests](../../julc-state-proof/src/test/java/org/julclang/state/dsl/v2/ExpandedCoverageTest.java)
separately exercise correct and deliberately broken contracts.
