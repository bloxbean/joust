# ADR-0026: An optional Aiken on-chain backend for `.jsc` contracts

**Status:** Proposed (r1).
**Date:** 2026-12-20
**Requested by:** the maintainer (2026-12-20): "an adapter for Aiken, so instead of the JuLC validator, the Aiken
validator will be generated", as an **optional** adapter, for `.jsc` contracts (option (b) of the discussion: `.jsc`
lowered to Aiken; the off-chain side stays the Java lowering and the TypeScript/Wasm runtime as they are). The motive
is reach: Aiken is stable and has the largest contract-developer community on Cardano, so a JOUST that emits audited,
readable Aiken brings attention to JOUST first and to JuLC later. Size and budget are a side benefit, not the reason.
**Builds on:** ADR-0001 (the validator's invariants and the State IR, D12), ADR-0018 (`.jsc`: D1 the Java lowering, D5
the fixed encodings, D12 the ABI, D15 the interpreters and the differential legs), ADR-0015 (the toolchain, D3
transition programs), ADR-0020 (programs as the off-chain meaning; the program manifest, D8), ADR-0017 (the Gradle
plugin and the CLI).
**Amends:** ADR-0018 D1 for builds that choose the Aiken backend only (§3, D2). Nothing changes for JuLC builds.
**Evidence:** the spike on branch `spike/aiken-counter` (head `7c11a078`), reported in
`docs/research/aiken-backend-spike.md` on that branch ("the spike" below).
**Facts** are pinned to `main` at `faf25a12` unless a row says otherwise.
**Risk:** **high**. The generated Aiken validator is the security boundary of every contract built with it: a
translation that drops or weakens one of the validator's checks loses funds, and the JVM side would not notice (it runs
the Java lowering). The design therefore makes the existing JuLC validator the **specification** of the Aiken one (D3),
refuses what is not ported (D9), and puts the Aiken validator under every existing differential and attack test as a
new leg (D10).

## 1. Context

JOUST's `.jsc` front end already separates *what a contract means* from *how it is compiled*: the checker produces a
typed IR that holds no Java text, which both the Java emitter and the reference interpreters read (F1). Everything
after the Java emitter is shared with hand-written Java contracts: the processor reads the generated `@StateContract`
into its State IR (`ContractIR`, F3) and generates the JuLC validator, the clients, the description and the transition
programs from it.

An Aiken backend replaces one product of that pipeline, the **validator script**, and nothing else. The spike shows that
this is possible without touching the off-chain side: a hand-written Aiken twin of the `Counter2.jsc` validator,
written the way a generator would emit it, runs under the unchanged test kit with only `ContractSpec.scriptCborHex`
swapped, refuses all 60 attacks of the attack suite, agrees with the Java lowering on 1,765 differential cases, and is
smaller and cheaper than the JuLC script (F12–F15). The cost is elsewhere: the JuLC validator template has many feature
paths that each need an Aiken twin with a parity argument, and a few of JuLC's and Aiken's standard types differ in
semantics though not in encoding (F16).

### 1.1 Facts

| # | Fact | Source |
|---|---|---|
| F1 | The `.jsc` checker's output is `Ir`: "every name is resolved …, every expression carries its type, its time taint … and its source position, and no node holds Java text. The emitter and the interpreter share nothing but this IR and `Ty`." `JavaEmitter` lowers it to a Java `@StateContract`; `Interpreter` evaluates it. The IR is also written as versioned JSON (`<Name>.ir.json`) beside the generated Java on both build paths, which the JavaScript interpreter reads | `julc-state-dsl/.../v2/Ir.java:11-18`; `JavaEmitter.java:14`; `Interpreter.java`; `julc-state-dsl/.../JscMain.java:898`; ADR-0018 D15 |
| F2 | The IR leaks Java in two places: a `java:` library call is an `Ir.CallJava(library, fn, args, …)` node whose body is Java (JuLC) source, and each standard-library row (`Std.Binding`) carries its Java target (`targetClass`, `target`, `javaSignature`) next to its `.jsc` name (`module`, `name`), parameter and result types, domain text and policy | `Ir.java:501`, `:551`; `Std.java:38-39`, `:62-110` |
| F3 | The processor's State IR, `ContractIR`/`TransitionIR`, holds the contract's shape (limits, kinds, `signedBy`, `validAfter`/`validBefore`, payable, funds, params, quorum, owned and keyed types, purposes, …). Its types are Java source text (`ParamIR(name, type, kind)`, `type` = "source text of its type, as the generated code writes it"). `ContractReader` derives and validates the limits: `maxDatumBytes` in [16, 8192], `maxValidityMs` ≥ 60,000, `minAda` from the datum bound and the asset slots | `julc-state-processor/.../ir/ContractIR.java`, `TransitionIR.java`, `ParamIR.java`; `ContractReader.java:220`, `:308-330` |
| F4 | `ValidatorGenerator` (2,893 lines) writes the JuLC validator; its helpers are the executable form of the validator invariants (ADR-0001 I1–I14 and the later ADRs' checks). The shared withdraw-zero verifiers are referred to by hash only (`MAP_VERIFIER = MapVerifierInfo.hashLiteral()`) | `gen/ValidatorGenerator.java:121`; `gen/MapVerifierInfo.java:33-37` |
| F5 | The runtime takes a contract's script from `ContractSpec.scriptCborHex` when set (applying params with `Program.applyParams`), else from the validator class through `ValidatorScripts`, which reads `META-INF/plutus/<SimpleName>.plutus.json` **only from the validator class's own location** | `julc-state-runtime/.../StateContractHandle.java:177-183`; `ValidatorScripts.java:27-34`, `:73`, `:82` |
| F6 | `StateHarness.of(spec[, params])` evaluates whatever script `StateContractHandle.scriptFor(spec, params)` returns; the output and map verifiers are loaded separately through `ValidatorScripts` | `julc-state-testkit/.../StateHarness.java:77-101`, `:110-117` |
| F7 | `.jsc` correctness is checked by differential legs: the Java and JavaScript interpreters, the JVM method, the transition program and the validator (`FourWay`, "J3's four legs", plus the JS leg; `FiveWayFuzzTest`). `FourWay.useScript(cborHex)` already swaps the validator leg's script for another build of the contract (used for mutants) | `julc-state-toolchain/src/test/.../FourWay.java:69-80`, `:221-236`; `FiveWayFuzzTest.java:35`; ADR-0018 D15 |
| F8 | The toolchain (`Toolchain.build`) compiles validators in-process with JuLC and returns each contract's `scriptCborHex`, `scriptHash` and size; the ADR-0020 program manifest binds the transition programs to the **unapplied script** and the description | `julc-state-toolchain/.../Toolchain.java:69-84`, `:698-702`; `Manifests.java:53-58` |
| F9 | ADR-0018 D1: "`julc-state-dsl` parses and checks a `.jsc` 2 file and emits Java the JOUST processor compiles like hand-written code. No new on-chain construct, no direct UPLC or PIR output, no change to the processor's checks." | `docs/adr/0018-…md:84-91` |
| F10 | Aiken **v1.1.23** is the compiler the spike used. `aiken export --module M --name F` exports one function as a standalone UPLC program. `aiken-lang/stdlib` **v3.0.0** declares compiler v1.1.19; v4.0.0 (what `aiken new` proposes) declares v1.1.24 | local `aiken --version` → `aiken v1.1.23+8949565`; `aiken export --help`; the spike §6.1 |
| F11 | `aiken build` needs no network when the project's `build/packages` already holds the locked dependency: with every proxy variable pointed at a closed port, a copy of the spike's project built (stdlib "Fetched 1 package … from cache") | this ADR's author, 2026-12-20, `HTTPS_PROXY=http://127.0.0.1:9 … aiken build -t silent` in a copy of `spikes/aiken/counter2` → 0 errors |
| F12 | The npm package `@aiken-lang/aiken` (Apache-2.0, published by the Aiken project; versions up to 1.1.24, 1.1.23 included) installs the native binary by a `postinstall` that downloads the platform's release archive; its `bin` is `aiken`. There is no Wasm build of the compiler on npm (`@aiken-lang/aiken-wasm`, `aiken-wasm`: 404) | `npm view @aiken-lang/aiken versions bin license`; `npm pack @aiken-lang/aiken@1.1.23` → `install.js`, `binary-install.js`, `package.json` `scripts.postinstall` |
| F13 | Spike: the Aiken Counter2 validator under the unchanged test kit. `Dsl2Test`'s Counter2 scenario passes (happy paths, a 2^200 increment, 9 wrong calls refused); `Attacks.assertAllRejected` refuses 60 of 60 (init 21, increment 11, reset 12, close 16); removing the `exact_value` check makes the attack suite fail. Malformed redeemers are refused by both scripts | spike `Counter2AikenTest`; `./gradlew --no-watch-fs :spikes:aiken:test` (rerun by this ADR's author at `7c11a078`: 4 test classes, all pass) |
| F14 | Spike: encodings are identical. State `Constr 0 [I, B]`; redeemer constructors in declaration order; `Ctx`, `Payout` are `Constr 0` records; `TxOutRef` = Aiken's `OutputReference`; `Option` `Some` = 0, `None` = 1. CCL's script hash equals Aiken's `plutus.json` `hash` once Aiken's `compiledCode` (flat in one CBOR byte string) is wrapped in a second byte string, the form CCL and JuLC's `.plutus.json` use. `Program.applyParams` gives the same hash as `aiken blueprint apply` on a probe validator | spike §3, §6.2, §6.3 |
| F15 | Spike: each transition exported with `aiken export` and run on JuLC's VM agrees with the Java method on 1,765 cases (576 refused on both sides); Aiken transition programs with the engine's four-argument interface agree with the JuLC ones on 40 calls. Script 3,301 vs 4,319 bytes on chain (−24 %); CPU −14 % to −19 %, memory −19 % to −27 % on every happy path (Aiken built `-t silent`). Each trace level gives a different script hash | spike §5 |
| F16 | Spike: semantic gaps. `JulcMap` is an association list (insert prepends, duplicates stay; canonical order kept by `SortedMaps`), Aiken's `Dict` is sorted and unique; `.jsc`'s byte bindings have JOUST-defined domains (`BytesAdapter`), while Aiken's `bytearray.slice` takes an inclusive end index. `aiken check`/`build` print compile errors only to a terminal (piped: exit 1, no message) | spike §6.9, §7.2 |

## 2. Threat model and trust assumptions

- **What is at stake.** Under the Aiken backend the Aiken script *is* the contract on chain. The JVM method, the
  transition program and the client all run the Java lowering (D2), so an Aiken validator that accepts more than the
  JuLC one would not be noticed by any off-chain check. The adversary is anyone who builds a transaction against the
  script (as in ADR-0001 §2): every check the JuLC validator makes must hold in the Aiken one.
- **Trusted:** the Aiken compiler at the pinned version, the pinned Aiken stdlib, the JOUST Aiken support library
  (hand-written, reviewed, shipped with JOUST, D4), the developer's machine and toolchain (as for JuLC today), and, as
  JOUST already assumes, the chain provider and the wallet.
- **Supply chain.** The compiler is a native binary the developer installs (directly, or through the
  `@aiken-lang/aiken` npm package, which downloads it at install, F12). JOUST does not download compilers; it checks
  the version it runs (D5). The stdlib is vendored by JOUST with a SHA-256 pin and never fetched at build time (D5, F11).
- **Not a goal:** defending against a malicious Aiken compiler, or a developer who edits the generated Aiken (the
  generated project is an output, rebuilt from the `.jsc` on every build; a hand-edit is overwritten).

## 3. Decision

### D1. An optional on-chain backend, chosen per build, for `.jsc` contracts only

A build chooses its on-chain backend: **`julc`** (the default, today's behaviour) or **`aiken`**.

- Gradle: `joust { onchain = 'aiken' }` (the plugin, ADR-0017 D1). npm: `"onchain": "aiken"` in `joust.config.json`.
  The JOUST build's own test modules may also pass the processor option directly.
- Under `aiken`, every `.jsc` contract of the build gets an Aiken validator. **Java `@StateContract`s are not
  affected**: they keep JuLC, in any build. A build may mix them (a Java contract and a `.jsc` one), since contracts
  refer to each other only through hashes and data (ADR-0011).
- The choice is build-wide in r1. A per-contract choice is Q1.
- No silent fallback (I7): a contract the Aiken backend cannot build fails the build with a JSC14xx diagnostic (D9);
  it is never built with JuLC instead.

### D2. One `.jsc` source, two lowerings; the off-chain side is unchanged

Under `aiken` the `.jsc` file is lowered twice, from the same checked `Ir`:

1. **To Java, as today** (ADR-0018 D1). The processor still reads the generated `@StateContract` and generates the
   client, the description, the transition programs and the dev-host and service adapters. Off-chain, a contract built
   with the Aiken backend is the same contract as one built with JuLC: same Java API, same TypeScript client, same
   description, same transition programs run by the engine (ADR-0020), same redeemers and datums on the wire.
2. **To Aiken**, for the validator only (D3).

The only off-chain differences are the script bytes, everything that follows from its hash (policy id, addresses, the
ADR-0020 manifest's script binding), and a backend record in the build outputs (D6).

ADR-0018 D1 is amended accordingly: for builds that choose `aiken`, the processor's JuLC validator is not the
deployed script; the Java lowering is otherwise unchanged and still the source of every off-chain artefact. JOUST
still emits no UPLC or PIR itself: Aiken is a source language, compiled by its own compiler.

**Transition programs stay JuLC-compiled** from the Java lowering (the maintainer's requirement that the off-chain side
stay as it is). ADR-0015's "the engine runs the code the chain runs" then holds only up to the agreement between the
two lowerings, which D10 checks on every differential vector. Aiken transition programs are feasible (F15) and are Q2.

### D3. Where the Aiken is generated: bodies from the `.jsc` IR, the validator from the State IR

Two generators, each the sibling of an existing one, so that each reads exactly what its twin reads:

- **`AikenEmitter`** (in `julc-state-dsl`, beside `JavaEmitter`, over `Ir`): the contract's own types (state, records,
  enums, the params record, events), its functions, and one Aiken function per init, action, destroy, owned and keyed
  method, invariant and purpose handler, with the same arguments and result as the Java method the `JavaEmitter`
  writes. It writes them as `lib/<contract path>/types.ak` and `lib/<contract path>/transitions.ak`, plus a **binding
  file** `<Name>.aiken.json`: for each Java type and method of the lowered contract, the Aiken type and function that
  stand for it. Standard-library calls go through the support library's adapters (D4), keyed by the binding's `.jsc`
  identity `(module, name)`, never by its Java target (F2).
- **`AikenValidatorGenerator`** (in `julc-state-processor`, beside `ValidatorGenerator`, over `ContractIR`): the
  validator itself (`validators/<contract>.ak`, one multi-handler `validator` with `mint`, `spend` and the purposes the
  contract has, and `else(_) { fail }`), so that policy id = script hash = address credential as under JuLC. It takes
  the contract's *shape* from `ContractIR` (limits, kinds, modifiers, storage, purposes; F3, the same values JuLC's
  validator uses, derived and validated once by `ContractReader`) and the *Aiken names of types and functions* from the
  binding file, since `ContractIR`'s types are Java text.

`ValidatorGenerator` is the **specification**: each check it writes for a contract has one Aiken counterpart, a
support-library function with the same name and the same documentation (the spike's `lib/joust/*` does this for the
checks Counter2 uses), and the generated Aiken validator is the same conjunction of checks per arm. A table in the code
(`AikenValidatorGenerator`'s check map) names, for each JuLC helper, its Aiken twin or "not ported"; a contract whose
`ContractIR` needs a helper that is not ported is refused (D9). The JuLC generator is not rewritten or generalised:
reuse is of its State IR, its check list and its tests, not of its templates.

Alternatives in §5.

### D4. The JOUST Aiken support library

The Aiken counterparts of the validator's helpers and of the `.jsc` standard library's adapters are **hand-written
Aiken**, reviewed like `julc-state-api`, shipped by JOUST and versioned with it, in a new module
**`julc-state-aiken`** (resources: the support library `lib/joust/*.ak`, the vendored stdlib; Java: the project
assembler, the compiler runner and the script hand-off of D5 and D6).

- Each generated Aiken project gets a **copy** of the support library (`lib/joust/…`), so the project is hermetic and
  can be read, audited and rebuilt with `aiken build` alone. Q3 asks whether to publish it as an Aiken package as well.
- **Semantics follow JOUST, not Aiken's defaults.** Where Aiken's standard functions differ from JuLC's (F16), the
  support library implements JOUST's meaning: a `.jsc` `Map` is the canonical association list JuLC uses (not Aiken's
  `Dict`); the byte adapters have `BytesAdapter`'s domains and failures; integer division and modulo follow the
  written semantics (`docs/reference/jsc-2-semantics.md`). Each adapter is tested against the semantics' vectors and
  the interpreters (D10).
- The support library holds no contract-specific code; the generated files hold no hand-written check logic beyond
  calls into it (the spike's validator is thin glue over `lib/joust`).

### D5. Pinned, hermetic, reproducible Aiken builds

- **Compiler:** exactly the version JOUST pins (r1: **v1.1.23**, F10). The build runs `aiken --version` and refuses any
  other version (JSC1401) with the install instruction. The binary is found as `-Pjoust.aiken=<path>` / the
  `JOUST_AIKEN` environment variable / `aiken` on `PATH` (Gradle), or `node_modules/.bin/aiken` / `PATH` (npm, D11).
- **Stdlib:** `aiken-lang/stdlib` pinned (r1: **v3.0.0**, F10), **vendored** in `julc-state-aiken` with its SHA-256,
  copied into the project's `build/packages` with the lock entry before `aiken build`, so no build fetches anything
  (F11). The copy is checked against its hash first.
- **Trace level:** a deployable build is `-t silent`. `-Pjoust.traces` (the existing debug switch) builds `-t compact`
  instead; the `fail` messages are the same `require` keys the Java lowering uses, so a trace maps to its `.jsc` site
  through the existing message map. Since each trace level gives a different hash (F15), the level is part of the
  build record (D6).
- **Errors:** the runner captures the compiler's diagnostics (`aiken check`'s JSON report, and the compiler's text under
  a pseudo-terminal where needed, F16) and reports them with the generated file and line. A compile error in generated
  Aiken is a JOUST bug and says so.
- **Reproducibility:** the same `.jsc`, JOUST version, compiler, stdlib and trace level give the same script hash on
  every machine (I4); the examples' hashes are recorded in fixtures, as for JuLC.

### D6. The script hand-off: the rest of JOUST sees one script per contract

Aiken writes `plutus.json`; JOUST takes the validator's `compiledCode`, wraps it once more (F14), and hands it over as
the contract's script exactly where JuLC's would be:

- **Gradle:** the processor, under `aiken`, generates the validator class as a plain holder (no JuLC validator
  annotation, so JuLC does not compile it), and the Aiken build writes `META-INF/plutus/<Name>Validator.plutus.json`
  into the same class-output location, so `ValidatorScripts`' location rule (F5) finds exactly one script, the Aiken
  one. The Aiken build runs as part of `compileJava` (after the processor has written the validator source), so its
  output is that task's output.
- **Toolchain:** `Toolchain.build` returns the generated Aiken project for each such contract; the caller (Gradle's
  toolchain path, the npm CLI) builds it with the pinned compiler and passes the scripts back, and the toolchain then
  fills in `scriptCborHex`, `scriptHash` and size and writes the ADR-0020 manifest over that script (F8).
- **Build record:** beside the script, `META-INF/joust/<pkg>.<Name>.aiken.json` records `{backend: "aiken", compiler,
  stdlib (version, sha256), supportLibrary (JOUST version, sha256), traceLevel, scriptHash}`. The description gains an
  `x-joust.onchain` field with the same backend and hash, so the JS client and the dev host can show which backend
  built a contract; nothing else in the description changes (I6).

The runtime, the test kit, the dev host, the prepare service and the JS client need no change for the script itself
(F5, F6).

### D7. Size limits per backend

The script-size checks (ADR-0008, the toolchain's over-limit refusal) apply to the script actually deployed, so under
`aiken` they measure the Aiken script. A contract may fit under one backend and not the other.

### D8. What stays JuLC under the Aiken backend

- The **shared withdraw-zero verifiers** (`OutputVerifier`, `MapVerifier`) stay JuLC-compiled and contract-independent:
  the Aiken validator refers to them by the same hash constants JuLC's does (F4) and checks the same withdrawal and
  redeemer. An Aiken twin of the verifiers is possible later and not needed for parity.
- **`java:` libraries** (`Ir.CallJava`, F2) cannot be lowered to Aiken: a contract that imports one is refused under
  `aiken` (JSC1402). Q6.
- **Governors and other plain JuLC validators** of the build (ADR-0015 M3) stay JuLC.

### D9. Features grow by milestone; what is not ported is refused

Each milestone (§8) ports a set of `.jsc` features. A contract under `aiken` that uses a feature not yet ported is
refused at build time with **JSC1400** ("… is not supported by the Aiken backend yet; build with `onchain = julc`"),
naming the feature and the site. The checker decides features from the `Ir`; the processor's check map (D3) is a
second gate on the `ContractIR` side, so a feature missed by one is caught by the other. Diagnostic codes JSC1400–1419
are reserved for the backend (§7).

### D10. Verification: the Aiken validator is a leg of every existing test

- **A new differential leg.** Every `FourWay`/`FiveWayFuzzTest` contract that builds under `aiken` also runs its
  validator leg against the Aiken script (`FourWay.useScript`, F7): the Aiken validator must accept exactly what the
  JuLC validator and the interpreters accept, on every vector, including the fuzzed ones.
- **Attacks on both scripts.** Every example that builds under both backends runs its harness scenarios and
  `Attacks.assertAllRejected` against both. A mutation check per milestone: removing a check from the Aiken support
  library must make some attack or vector fail (F13 did this for `exact_value`).
- **Adapters against the semantics.** Each support-library adapter runs the written semantics' vectors (hand-written,
  independent of the code under test) through `aiken export` and compares with the interpreters.
- **Aiken's own tests.** The generated project carries `aiken check` tests for its transitions (the spike's nine), run
  by the build; they help an Aiken reader and are not the parity evidence.
- **On a real ledger.** Each milestone runs at least one DevKit end-to-end test per new feature family with the Aiken
  script (the existing devnet tests, script swapped).

### D11. npm projects

`joust build` with `"onchain": "aiken"` runs the toolchain engine as today, then the pinned `aiken` (from the
project's `@aiken-lang/aiken` dev dependency at the pinned version, or `PATH`; F12), then hands the scripts back (D6).
`create-joust --onchain aiken` adds the dependency and the config line. In a page or worker (the browser engine, the
playground) there is no Aiken compiler (F12): an `aiken` build there is refused with a message (Q5); the runtime
engine itself is unaffected, since it never compiles validators.

## 4. Invariants

| # | Invariant | Decisions | Checked by |
|---|---|---|---|
| I1 | **Wire identity.** For every type of a contract, the Aiken validator decodes and produces exactly the Plutus data the Java lowering, the runtime and the JS codec use (ADR-0018 D5, the ABI manifest) | D2, D3 | every leg runs the generated client's data; the ABI manifest is backend-independent |
| I2 | **Acceptance parity.** On every differential and fuzz vector, the Aiken validator accepts iff the JuLC validator accepts and the interpreters' outcome is acceptance | D3, D10 | the Aiken leg in `FourWay`/`FiveWayFuzzTest` |
| I3 | **Check-list parity.** Every check the JuLC validator makes for a contract has its Aiken counterpart in the Aiken validator; a check with no counterpart makes the build fail (no silent drop) | D3, D9 | the check map; a test per ported helper; the per-milestone mutation check |
| I4 | **Pinned and reproducible.** The build makes no network access; it runs only the pinned compiler with the vendored stdlib (hash-checked) and the trace level recorded; equal inputs give equal script hashes on any machine | D5 | a clean-directory build twice compared; an offline build test; recorded fixture hashes |
| I5 | **One script per contract.** Under `aiken`, the runtime class path and the toolchain output hold exactly one script per `.jsc` contract, the Aiken one; JuLC's validator for it is neither compiled nor shipped | D6 | `checkPlutusResources`; a test that loads the script through `ValidatorScripts` and compares with `plutus.json` |
| I6 | **Off-chain unchanged.** For the same `.jsc`, the clients, the description (except `x-joust.onchain`), the ABI and the transition programs are identical under both backends | D2, D6 | a build comparison test over the examples |
| I7 | **Fail closed.** A missing or wrong compiler, a stdlib hash mismatch, an unported feature, a `java:` import, or a compile error stops the build; nothing falls back to JuLC | D1, D5, D8, D9 | negative build tests per case |
| I8 | **Same refusal keys.** With traces, an Aiken refusal's message is the same `require` key the JVM reports, and maps to the same `.jsc` site | D5 | a test per milestone over the examples' refusals |
| I9 | **Size checked on the deployed script.** The size limits apply to the Aiken script under `aiken` | D7 | the toolchain's over-limit test under `aiken` |

## 5. Alternatives considered

- **Transpile Java contract bodies to Aiken** (option (a) of the discussion). Covers Java contracts too, but JuLC's
  Java subset leans on JuLC's library surface (`JulcList`, `JulcMap`, `Assets`, the ledger types, library sources) and
  its semantics; translating that faithfully is a second compiler. Rejected; `.jsc` is small, checked, and already has
  a language-neutral IR (F1).
- **Contract bodies written in Aiken, run off-chain as UPLC** (option (c)). Keeps "same code both sides" at the UPLC
  level, but drops the Java and `.jsc` developer experience and the typed clients for those contracts. Rejected for
  now; it would be a different product (JOUST for Aiken developers' own code).
- **Generate the whole Aiken validator in `julc-state-dsl`** from `Ir`, without the processor. Simpler wiring (the
  project could be built before `compileJava`), but the validator's shape (limits, `minAda`, storage, purposes) is
  derived and validated by `ContractReader` (F3); doing it again in the DSL is a second source of truth that would
  drift from JuLC's validator. Rejected in favour of D3.
- **Generalise `ValidatorGenerator` into a backend-neutral template.** Its 2,893 lines interleave JuLC idioms
  (typed-local accessors, `Builtins`, library calls) with the checks; abstracting them would touch every JuLC
  validator for no JuLC benefit, and the JuLC output must stay byte-stable. Rejected: D3 reuses its State IR, check
  list and tests, not its templates.
- **Translate the generated UPLC, or Plutus data, rather than source.** No readable artefact for an Aiken audience,
  which is the point. Rejected.
- **Fetch the stdlib at build time** (Aiken's default). Not hermetic, and `aiken.lock` pins a tag without a content
  hash (spike §6.1). Rejected (D5).

## 6. Consequences

- `.jsc` developers can ship an Aiken validator that Aiken developers and auditors can read, rebuild and test with
  Aiken's own tools, while keeping JOUST's typed clients, descriptions and runtime.
- JOUST maintains a second validator generator and a support library, in lockstep with every validator feature.
  Each new JuLC validator feature needs an Aiken counterpart, or a JSC1400 refusal under `aiken`, in the same PR.
- CI needs the pinned Aiken compiler; the build stays green without it (the Aiken tests are skipped with a notice when
  no compiler is found, as the spike does), and a CI job with it runs the Aiken legs.
- "The engine runs the chain's code" (ADR-0015) becomes "the engine runs the Java lowering's code, differentially
  checked against the chain's" for Aiken-backed contracts, until Q2.
- Scripts are smaller and cheaper on the examples measured so far (F15); this is not a guarantee.

## 7. Compatibility

- **Default unchanged.** JuLC builds produce byte-identical outputs to today (no new field in their descriptions or
  manifests; the `x-joust.onchain` field is written only under `aiken`).
- **The ABI** (ADR-0018 D12) is backend-independent; switching a contract's backend does not change its ABI, but it
  does change its script hash, policy id and addresses: it is a new deployment, as any script change is.
- **Diagnostics:** JSC1400–JSC1419 are reserved for the on-chain backend; r1 uses JSC1400 (feature not ported),
  JSC1401 (compiler missing or wrong version), JSC1402 (`java:` import under `aiken`), JSC1403 (stdlib hash mismatch),
  JSC1404 (Aiken compile error in generated code: a JOUST bug). `docs/reference/jsc-2-diagnostics.md` gains the rows.
- **Versions:** compiler v1.1.23 and stdlib v3.0.0 in r1; moving either is a deliberate JOUST change that moves every
  Aiken-backed script hash, recorded in the release notes and the fixtures.

## 8. Milestones

Each milestone is one or more stacked PRs; each ends with I1–I9 holding for the features it ports, a DevKit run, and
the reviews the project requires.

- **M1. Foundations and the core language.** *Entry:* this ADR accepted (design). *Scope:* `julc-state-aiken` (support
  library for instances, `Ctx`, payouts, bytes, math; vendored stdlib; compiler runner; project assembly; script
  hand-off, D4–D6); `AikenEmitter` for the core language (Int, Bool, Bytes, Key, Hash, records, enums, `Option`,
  `List`, `match`, functions and recursion, `require`, the `std/bytes`, `std/math` and `std/crypto` bindings);
  `AikenValidatorGenerator` for init, actions, destroys (payouts), `only`/`after`/`before`, `received`/`balance`,
  views off-chain; the Gradle option; JSC1400–1404; the Aiken leg in `FourWay` for the M1 contracts. *Exit:* the
  `examples/dsl` contracts within M1's features (at least the counters, vault, escrow, crowdfund where they fit) build
  under `aiken` and pass their scenarios, attacks and differential vectors on the Aiken script; one DevKit end-to-end.
- **M2. Values, effects and composition.** *Entry:* M1. *Scope:* `Value`, sends, mints, deposits, `receives`, params
  (`Config`), events, quorum, `authorized`, invariants, `reads`, inline `Map` (the canonical association list); the
  output verifier by hash (D8). *Exit:* the M2 ports of `examples/dsl` (dex, treasury, oracle, … where they fit) on both
  backends; DevKit runs for sends and deposits.
- **M3. Objects, intents and purposes.** *Entry:* M2. *Scope:* owned objects (moves, admits), keyed objects, batched
  intents, purpose handlers (withdraw, certify, vote, propose), `stakeSelf`, migrate. *Exit:* the M3 ports (bank,
  locker, guild, market, registry, staking, … where they fit) on both backends; DevKit runs.
- **M4. Maps, libraries, npm and docs.** *Entry:* M3. *Scope:* `BigMap` (the map verifier by hash), `.jsc` libraries
  (`library` files as Aiken modules), the npm path (D11) and `create-joust --onchain aiken`, the CLI, a reference page
  (`docs/reference/aiken-backend.md`: what is generated, how to audit it, the pins), the playground's refusal (Q5).
  *Exit:* every `examples/dsl` contract builds under `aiken` (or is refused for a recorded reason: a `java:` import, a
  size limit), and an npm project created with `--onchain aiken` builds, tests offline and runs on DevKit.

## 9. Verification

D10 lists the tests. The evidence is independent where it can be: the written semantics' vectors are hand-written; the
interpreters share nothing with either lowering but the IR; the JuLC validator is an independent implementation of the
same checks; the ledger (DevKit) evaluates the Aiken script with its own evaluator and cost model. No value is derived
from the Aiken code under test. Passing tests are not a security argument on their own: each ported helper's Aiken
twin is reviewed against its JuLC original, check by check, in the PR that ports it.

## 10. Open questions

- **Q1. Per-contract backend choice.** (a) build-wide only (r1); (b) a per-contract list in the build configuration;
  (c) a contract option in `.jsc`. Lean (a) now, (b) later if asked: the language stays backend-neutral either way.
- **Q2. Aiken transition programs.** (a) JuLC programs from the Java lowering (r1, D2); (b) Aiken programs with the
  engine's interface (feasible, F15), which restores "the engine runs the chain's code" at the cost of an
  `aiken export` per transition and a second program manifest variant. Lean (a), revisit after M4.
- **Q3. The support library as an Aiken package.** (a) copied into each generated project only (r1, hermetic); (b)
  also published (for example `bloxbean/joust-aiken`) for Aiken developers to depend on. Lean (a); (b) needs a release
  process and brings back the pinning problem.
- **Q4. Compiler and stdlib versions.** v1.1.23 with stdlib v3.0.0 (what the spike verified), or v1.1.24 with stdlib
  v4.0.0 (newest, F10). Lean v1.1.23/v3.0.0 for M1, then a deliberate bump.
- **Q5. Aiken builds in the browser.** No Wasm compiler is published (F12). Lean: refused in pages and the playground
  in r1; revisit if the Aiken project publishes one.
- **Q6. `java:` libraries under `aiken`.** (a) refused (r1, D8); (b) an Aiken twin per library, certified like the
  Java one. Lean (a).

## 11. Related findings (out of scope)

- JuLC finds validators by simple name (bloxbean/julc#326, CLAUDE.md); under `aiken` the same resource-name rule holds
  (D6), so nothing new, but the Aiken validator names follow the same scheme.
- The Aiken project's `aiken.lock` records no content hash (spike §6.1); D5 avoids depending on it.

## Revision history

- **r1** (2026-12-20): initial proposal, after the spike (`spike/aiken-counter` at `7c11a078`).
