# ADR-0026: An optional Aiken on-chain backend for `.jsc` contracts

**Status:** Proposed (r6: responds to review round 5, F38–F40; revised through r37, see the revision history).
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
the Java lowering). The design therefore makes the existing JuLC validator the **specification** of the Aiken one,
recorded check by check and consumed as a set (D3a), refuses what is not ported through allow-lists (D9), and puts the
Aiken validator under every existing differential and attack test as a new leg with verdict equality and a
no-unexplained-mutant rule (D10).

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
smaller and cheaper than the JuLC script (F13–F15). The cost is elsewhere: the JuLC validator template has many feature
paths that each need an Aiken twin with a parity argument, and a few of JuLC's and Aiken's standard types differ in
semantics though not in encoding (F16).

### 1.1 Facts

| # | Fact | Source |
|---|---|---|
| F1 | The `.jsc` checker's output is `Ir`: "every name is resolved …, every expression carries its type, its time taint … and its source position, and no node holds Java text. The emitter and the interpreter share nothing but this IR and `Ty`." `JavaEmitter` lowers it to a Java `@StateContract`; `Interpreter` evaluates it. The IR is also written as versioned JSON (`<Name>.ir.json`) beside the generated Java on both build paths, which the JavaScript interpreter reads | `julc-state-dsl/.../v2/Ir.java:11-18`; `JavaEmitter.java:14`; `Interpreter.java`; `julc-state-dsl/.../JscMain.java:898`; ADR-0018 D15 |
| F2 | The IR leaks Java in two places: a `java:` library call is an `Ir.CallJava(library, fn, args, …)` node whose body is Java (JuLC) source, and each standard-library row (`Std.Binding`) carries its Java target (`targetClass`, `target`, `javaSignature`) next to its `.jsc` name (`module`, `name`), parameter and result types, domain text and policy | `Ir.java:501`, `:551`; `Std.java:38-39`, `:62-110` |
| F3 | The processor's State IR, `ContractIR`/`TransitionIR`, holds the contract's shape (limits, kinds, `signedBy`, `validAfter`/`validBefore`, payable, funds, params, quorum, owned and keyed types, purposes, …). Its types are Java source text (`ParamIR(name, type, kind)`, `type` = "source text of its type, as the generated code writes it"). `ContractReader` derives and validates the limits: `maxDatumBytes` in [16, 8192], `maxValidityMs` ≥ 60,000, `minAda` from the datum bound and the asset slots | `julc-state-processor/.../ir/ContractIR.java`, `TransitionIR.java`, `ParamIR.java`; `ContractReader.java:220`, `:308-330` |
| F4 | `ValidatorGenerator` (2,893 lines) writes the JuLC validator; its helpers and its inline per-arm conjuncts are the executable form of the validator invariants (ADR-0001 I1–I14 and the later ADRs' checks). Some checks are inline in the spend switch, not helpers: `isNode(id, ownOut, tag) && …`, `isObjectToken(id) && Builtins.constrTag(…) == tag && …`, `isInstanceToken(id) && …`, `isIntentToken(id) && …`, each arm reading the state from `OutputLib.getInlineDatum(ownOut)`. It also declares the validator-owned wire types (`Lifecycle`/`CreateInstance`/`BurnInstance`, `Calls` and its variants, `Holding_<T>`, `Intent`, `Link`, `Remove_<T>`), which the generated client constructs (`new V.CreateInstance(…)`, `new V.BurnInstance()`). The shared withdraw-zero verifiers are referred to by hash only (`MAP_VERIFIER = MapVerifierInfo.hashLiteral()`) | `gen/ValidatorGenerator.java:121`, `:133-235`, `:345-372`; `gen/ClientGenerator.java:125`, `:246`, `:314-319`; `gen/MapVerifierInfo.java:33-37` |
| F5 | The runtime takes a contract's script from `ContractSpec.scriptCborHex` when set (applying params with `Program.applyParams`), else from the validator class through `ValidatorScripts`, which reads `META-INF/plutus/<SimpleName>.plutus.json` **only from the validator class's own location** and refuses to load a parameterized validator without its parameters | `julc-state-runtime/.../StateContractHandle.java:177-183`; `ValidatorScripts.java:27-34`, `:73`, `:82` |
| F6 | `StateHarness.of(spec[, params])` evaluates whatever script `StateContractHandle.scriptFor(spec, params)` returns; the output and map verifiers are loaded separately through `ValidatorScripts` | `julc-state-testkit/.../StateHarness.java:77-101`, `:110-117` |
| F7 | `.jsc` correctness is checked by differential legs: the Java and JavaScript interpreters, the JVM method, the transition program and the validator (`FourWay`, "J3's four legs", plus the JS leg; `FiveWayFuzzTest`). `FourWay` takes the contract's spec from the Gradle build of `examples/dsl`; `FourWay.useScript(cborHex)` already swaps the validator leg's script for another build of the contract (used for mutants) | `julc-state-toolchain/src/test/.../FourWay.java:69-80`, `:193`, `:221-236`; `FiveWayFuzzTest.java:35`; ADR-0018 D15 |
| F8 | The toolchain (`Toolchain.build`) compiles validators in-process with JuLC and returns each contract's `scriptCborHex`, `scriptHash` and size, with `descriptionJson` and `manifestJson` produced in one pass; the ADR-0020 program manifest binds the transition programs to the **unapplied script** and the description | `julc-state-toolchain/.../Toolchain.java:69-84`, `:698-702`; `Manifests.java:53-58` |
| F9 | ADR-0018 D1: "`julc-state-dsl` parses and checks a `.jsc` 2 file and emits Java the JOUST processor compiles like hand-written code. No new on-chain construct, no direct UPLC or PIR output, no change to the processor's checks." | `docs/adr/0018-…md:84-91` |
| F10 | Aiken **v1.1.23** is the compiler the spike used. `aiken export --module M --name F` exports one function as a standalone UPLC program. `aiken-lang/stdlib` **v3.0.0** declares compiler v1.1.19; v4.0.0 (what `aiken new` proposes) declares v1.1.24. The v1.1.23 binary has no `ExpModInteger` builtin; it has quotient/remainder and the bitwise builtins | local `aiken --version` → `aiken v1.1.23+8949565`; `aiken export --help`; the spike §6.1; the strings of the binary (M1 plan, 2026-12-20) |
| F11 | `aiken build` needs no network when the project's `build/packages` already holds the locked dependency: with every proxy variable pointed at a closed port, a copy of the spike's project built (stdlib "Fetched 1 package … from cache"). The same hash came out with another project name, version, directory and an empty `HOME` | this ADR's author and the round-1 reviewer, 2026-12-20, `HTTPS_PROXY=http://127.0.0.1:9 … aiken build -t silent` in copies of `spikes/aiken/counter2` → 0 errors, hash `f9ef187e…0fd5` |
| F12 | The npm package `@aiken-lang/aiken` (Apache-2.0, published by the Aiken project; versions up to 1.1.24, 1.1.23 included) installs the native binary by a `postinstall` that downloads the platform's release archive (not covered by npm's lock file); its `bin` is `aiken`. There is no Wasm build of the compiler on npm (`@aiken-lang/aiken-wasm`, `aiken-wasm`: 404) | `npm view @aiken-lang/aiken versions bin license`; `npm pack @aiken-lang/aiken@1.1.23` → `install.js`, `binary-install.js`, `package.json` `scripts.postinstall` |
| F13 | Spike: the Aiken Counter2 validator under the unchanged test kit. `Dsl2Test`'s Counter2 scenario passes (happy paths, a 2^200 increment, 9 wrong calls refused); `Attacks.assertAllRejected` refuses 60 of 60 (init 21, increment 11, reset 12, close 16); removing the `exact_value` check makes the attack suite fail. Malformed redeemers (three shapes) are refused by both scripts | spike `Counter2AikenTest`; `./gradlew --no-watch-fs :spikes:aiken:test` (rerun at `7c11a078` by this ADR's author and the round-1 reviewer: 4 test classes, 7 tests, all pass) |
| F14 | Spike: encodings are identical. State `Constr 0 [I, B]`; redeemer constructors in declaration order; `Ctx`, `Payout` are `Constr 0` records; `TxOutRef` = Aiken's `OutputReference`; `Option` `Some` = 0, `None` = 1; the blueprint and the JOUST description agree on constructor indices, field order and data types (titles differ). CCL's script hash equals Aiken's `plutus.json` `hash` once Aiken's `compiledCode` (flat in one CBOR byte string) is wrapped in a second byte string, the form CCL and JuLC's `.plutus.json` use. `Program.applyParams` gives the same hash as `aiken blueprint apply` on a probe validator | spike §3, §6.2, §6.3 |
| F15 | Spike: each transition exported with `aiken export` and run on JuLC's VM agrees with the Java method on 1,765 cases (576 refused on both sides); Aiken transition programs with the engine's four-argument interface agree with the JuLC ones on 40 calls. Script 3,301 vs 4,319 bytes on chain (−24 %); CPU −14 % to −19 %, memory −19 % to −27 % on every happy path (Aiken built `-t silent`). Each trace level gives a different script hash (silent `f9ef18…`, compact `9562a4…`) | spike §5; compact hash reproduced by the round-1 reviewer |
| F16 | Spike and review: semantic and tooling gaps. `JulcMap` is an association list (insert prepends, duplicates stay; canonical order kept by `SortedMaps`), Aiken's `Dict` is sorted and unique; `.jsc`'s byte bindings have JOUST-defined domains (`BytesAdapter`), while Aiken's `bytearray.slice` takes an inclusive end index; Aiken's `/` floors where `.jsc`'s truncates. `aiken check`/`build` print compile errors and warnings only to a terminal (piped: exit 1, no message; `aiken check` writes nothing to stdout on a compile error). An unused `let` holding a check compiles with exit 0 and fails with `aiken build -D` (deny warnings) | spike §6.9, §7.2; the round-1 reviewer's probes at v1.1.23 |
| F17 | The processor writes each contract's description in round 1 (`describe`, `Filer.createResource(CLASS_OUTPUT, …)`), recognises `.jsc` output only for libraries, by a Javadoc marker kept equal to the dsl's by a test, and reads only the options `joust.traces`, `joust.jsMode`, `joust.transitions` | `julc-state-processor/.../JoustProcessor.java:43-63`, `:100-119` |
| F18 | Description consumers scan `META-INF/joust/` non-recursively and take every `*.json` there as a description: the dev host (`META-INF/joust/[^/]+\.json`, title = resource name), `joust-gen` (`META-INF/joust/*.json`), the playground | `julc-state-host/.../Launch.java:61`, `Contracts.java:82`; `js/state-client/bin/joust-gen.js:3`; `js/joust/src/playground/gradle.js:505-536` |
| F29 | *(r4)* Aiken v1.1.23 has no PV11 Value builtins: a module using `builtin.union_value` (or `insert_coin`, `lookup_coin`, `value_contains`, `value_data`, `un_value_data`) does not compile | the M2 plan's probe at v1.1.23; #236 |
| F30 | *(r4)* Aiken v1.1.23's optimiser rewrites a cast round trip to its argument: `b_data(un_b_data(x))` → `x`, `i_data(un_i_data(x))` → `x`, and a comparison such as `un_map_data(x) != []` no longer fails on a non-map `x`. It does not drop a failing call whose result is unused, and an unused `expect x: T = f(d)` still runs `f` and the cast; an unused `let` is dropped | #236 I7 (deposit memos, Option payloads, record fields accepted while JuLC refuses); #238 r6 V13 (an Aiken `fail` test of `un_map_data(i_data(5)) != []` passes); the M2 parity forcing-guard probes; the M3 `-D` probes |
| F31 | *(r4)* From protocol version 10 the ledger puts the deposit and the refund in a Plutus V3 registration or deregistration certificate (`Just deposit` / `Just refund`); `Nothing` was a version-9 behaviour kept for version 9 only. Aiken stdlib v3.0.0 types both fields `Never` | `cardano-ledger` `eras/conway/impl/src/Cardano/Ledger/Conway/TxInfo.hs`, `transTxCert` (master, 2026-12-20); stdlib v3.0.0 `cardano/certificate.ak:14-32` |
| F32 | *(r4)* The JuLC validator's helpers read transaction lists in full where the Aiken stdlib stops early: `ContextsLib.findOwnInput` visits every input and keeps the **last** match; the generated `madeAll`, `foreignState` (reads `ref.resolved()` before `!found`), quorum membership, `onlyBurns` and `ValuesLib` key searches read every element they pass; a constructor `switch` decodes the field of the arm it takes and fails on an unknown tag. Aiken's `list.find`/`any`/`all`/`has`, `transaction.find_input` and `assets.tokens`/`quantity_of`/`lovelace_of` stop at the first match or at the first key not smaller than the one sought | julc-stdlib 0.1.0-pre22 `ContextsLib.java:141`, `ValuesLib`; `ValidatorGenerator.java:1211`, `:1428-1432`, `:2121`, `:2250-2255`, `:2539-2552`; #238 r5/r6 probes, the M1 follow-up probes |

## 2. Threat model and trust assumptions

- **What is at stake.** Under the Aiken backend the Aiken script *is* the contract on chain. The JVM method, the
  transition program and the client all run the Java lowering (D2), so an Aiken validator that accepts more than the
  JuLC one would not be noticed by any off-chain check. The adversary is anyone who builds a transaction against the
  script (as in ADR-0001 §2), including with ill-typed redeemers and datums: every check the JuLC validator makes must
  hold in the Aiken one, and the Aiken validator must never accept what the JuLC one refuses (I2). *(r5)* This holds on any transaction data, hand-built contexts
  included. An on-chain adversary cannot hand-build a context; the rule is a margin, adopted because "the ledger
  cannot produce it" was wrong once already (F19).
- **Trusted:** the Aiken compiler at the pinned version, the pinned Aiken stdlib, the JOUST Aiken support library
  (hand-written, reviewed, shipped with JOUST, D4), the developer's machine and toolchain (as for JuLC today), and, as
  JOUST already assumes, the chain provider and the wallet.
- **Supply chain.** The compiler is a native binary the developer installs (directly, or through the
  `@aiken-lang/aiken` npm package, whose `postinstall` download npm's lock file does not cover, F12). JOUST does not
  download compilers. It checks the version the binary reports and **records** the SHA-256 of the binary it ran in the
  build record (D5); it does not pin per-platform digests in r2, so a binary that lies about its version is caught only
  by a reader of the record or by the reproducibility check against the recorded fixture hashes (I4). The stdlib is
  vendored by JOUST with a tree hash and never fetched at build time (D5, F11).
- **Not a goal:** defending against a malicious Aiken compiler, or a developer who edits the generated Aiken (the
  generated project is an output, rebuilt from the `.jsc` on every build; a hand-edit is overwritten).

## 3. Decision

### D1. An optional on-chain backend, chosen per build, for `.jsc` contracts only

A build chooses its on-chain backend: **`julc`** (the default, today's behaviour) or **`aiken`**.

- Gradle: `joust { onchain = 'aiken' }` (the plugin, ADR-0017 D1). npm: `"onchain": "aiken"` in `joust.config.json`.
  The JOUST build's own modules pass the same settings to `generateJsc` and the processor directly (D6).
- Under `aiken`, every `.jsc` contract of the build gets an Aiken validator. **Java `@StateContract`s are not
  affected**: they keep JuLC, in any build. A build may mix them (a Java contract and a `.jsc` one), since contracts
  refer to each other only through hashes and data (ADR-0011).
- **What selects the Aiken path for a contract is the generated source itself** (D3a): `generateJsc` under `aiken`
  marks the Java it writes, and the processor builds an Aiken validator for exactly the marked contracts. A marked
  contract is never built with JuLC.
- The choice is build-wide in r2. A per-contract choice is Q1.
- No silent fallback (I7): a contract the Aiken backend cannot build fails the build with a JSC14xx diagnostic (D9);
  it is never built with JuLC instead.

### D2. One `.jsc` source, two lowerings; the off-chain side is unchanged

Under `aiken` the `.jsc` file is lowered twice, from the same checked `Ir`:

1. **To Java, as today** (ADR-0018 D1). The processor still reads the generated `@StateContract` and generates the
   client, the description, the transition programs and the dev-host and service adapters. Off-chain, a contract built
   with the Aiken backend is the same contract as one built with JuLC: same Java API, same TypeScript client, same
   description (but for the backend field of D6), same transition programs run by the engine (ADR-0020), same
   redeemers and datums on the wire.
2. **To Aiken**, for the validator only (D3).

The only off-chain differences are the script bytes, everything that follows from its hash (policy id, addresses, the
ADR-0020 manifest's script binding), the description's `x-joust.onchain` field, and the build record (D6).

ADR-0018 D1 is amended accordingly: for builds that choose `aiken`, the processor's JuLC validator is not the
deployed script; the Java lowering is otherwise unchanged and still the source of every off-chain artefact. JOUST
still emits no UPLC or PIR itself: Aiken is a source language, compiled by its own compiler.

**Transition programs stay JuLC-compiled** from the Java lowering (the maintainer's requirement that the off-chain side
stay as it is). ADR-0015's "the engine runs the code the chain runs" then holds only up to the agreement between the
two lowerings, which D10 checks on every differential vector. Aiken transition programs are feasible (F15) and are Q2.

### D3. Where the Aiken is generated: bodies from the `.jsc` IR, the validator from the State IR

Two generators, each the sibling of an existing one, so that each reads exactly what its twin reads:

- **`AikenEmitter`** (in `julc-state-dsl`, beside `JavaEmitter`, over `Ir`): the contract's own types (state, records,
  enums, the params record, events), its functions, its checked-input functions, and one Aiken function per init,
  action, destroy, owned and keyed method, invariant and purpose handler, with the same arguments and result as the
  Java method the `JavaEmitter` writes, and the same `require` and `#…` message keys (one shared table in the dsl
  produces the keys for both emitters, so the JuLC output does not change). It writes
  `lib/<contract path>/types.ak`, `lib/<contract path>/transitions.ak` and the **binding file** (D3a).
  Standard-library calls go through the support library's adapters (D4), keyed by the binding's `.jsc` identity
  `(module, name)`, never by its Java target (F2). Its walk is an exhaustive `switch` over the sealed `Ir` node types
  with no `default` (D9).
- **`AikenValidatorGenerator`** (in `julc-state-processor`, beside `ValidatorGenerator`, over `ContractIR`): the
  validator (`validators/<contract>.ak`, one multi-handler `validator` with `mint`, `spend` and the purposes the
  contract has, and `else(_) { fail }`), so that policy id = script hash = address credential as under JuLC, **and the
  validator-owned wire types** of F4 (`Lifecycle`, `Calls` and its variants, `Holding_<T>`, `Intent`, `Link`,
  `Remove_<T>`), in `ValidatorGenerator`'s constructor order and field order (`seed`, params, then `ctx`; `into` at
  field 0 of a move; the object id at field 0 of an `@Admits` action). It takes the contract's *shape* from
  `ContractIR` (limits, kinds, modifiers, storage, purposes; F3, the values JuLC's validator uses, derived and
  validated once by `ContractReader`), and every *Aiken type and function name* from the binding file, so the
  processor never parses Java type text.
- **The state is read from the own input's inline datum**, explicitly, as JuLC's validator does (F4): the generated
  `spend` handler ignores its datum argument (which Plutus V3 also fills from a witnessed datum hash) and fails when
  the own input has no inline datum. The same holds for every token kind (instances, objects, intents, keyed nodes).
- **The validator class under `aiken`** is a *holder*: `ValidatorGenerator`'s redeemer and holding declarations and
  its constants, with no JuLC validator annotation and no entrypoints, so the client compiles unchanged (it constructs
  the nested records, F4) and JuLC compiles no validator for the contract. `ValidatorGenerator` gains a method that
  writes this holder from the same declarations; its JuLC output stays byte-identical (the existing hash and fixture
  tests guard it).

`ValidatorGenerator` is the **specification**, and the Aiken validator must be the same conjunction of checks per arm
(D3a). The JuLC generator is not rewritten or generalised: reuse is of its State IR, its declarations, its recorded
check list and its tests, not of its templates. Alternatives in §5.

### D3a. The binding file and the recorded check list (new in r2)

- **Selector and binding.** Under `aiken`, `generateJsc` writes, per contract, `<fqcn>.aiken.json` into a dedicated
  output directory (not a source directory), and marks the generated Java with the backend and the SHA-256 of that
  binding file. *(r9, r10)* The mark is a **source-retained annotation** on the contract class,
  `@org.julclang.state.api.OnchainBinding(backend = "aiken", sha256 = "<64 lower-case hex>")`, written fully qualified
  with no import and read through javac's model. r2–r8 used a Javadoc marker, which review showed cannot be parsed
  robustly (#242 C19, C26, C27). The guarantee that a marked contract never gets a JuLC script is layered (r10):
  1. **Load side (primary).** The generated client's spec records `onchain = "aiken"`. The Aiken build writes, in one
     step, the script resources and a pin `<Holder>Aiken.SCRIPT_HASH`. For an aiken spec, `scriptFor` refuses unless
     the pin loads through the holder's class loader from the holder's own code source, and equals the hash of the
     unapplied script read beside the holder. JuLC specs are unchanged. The pin checks the pairing; it does not
     authenticate (whoever can write the output location can write both).
  2. **Selection.** Only a direct mark on a plain `@StateContract` selects Aiken. A repeated mark, a mark in a genuine
     `@Repeatable` container, or a mark on a validator or library is JSC1405; a mark nested in an ordinary annotation's
     array is not a mark. Generation runs from source only (a contract read from a class file is JSC1405). The Aiken
     build runs in the round after the contract is queued; a marked contract first seen later is JSC1404. Contract
     names that would shadow the mark's qualified name are JSC1400.
  3. **Compile side (defence in depth, scoped in r11).** After javac's normal attribution (ANALYZE), never during
     processing rounds, JOUST's processor refuses with JSC1405 any class of *this compilation* that JuLC would
     compile and whose final javac-resolved references reach a marked type, and any marked contract the Aiken backend
     did not process. The toolchain applies the same check to its roots and library pool. A refuse-only exact-text
     check of the dsl's provenance line catches stale JuLC-lowered Java. The check runs only when the compilation
     contains a marked type, so builds without the Aiken backend see no change. It is not a guarantee. Out of scope:
     marked contracts reached only through compiled dependencies (class files plus `META-INF/plutus-sources`), whose
     source-retained mark javac cannot see (left to bloxbean/julc#411). A JuLC validator that calls a marked
     contract's functions is the user's own, separate validator, with its own hash; it never becomes the contract's
     script, which layer 1 guarantees. Every path that serves or advertises a contract script (`scriptFor`, the dev
     host's catalogue) goes through layer 1's check.
  Trust model: the build and its plugins are trusted; a processor that claims `@StateContract` to supply its own
  validator is a hostile build (an upstream JuLC check is requested in bloxbean/julc#411). Stale class-path copies
  are general build hygiene and affect JuLC builds equally. The processor
  (option `joust.aiken.emitted=<dir>`, a declared input of the compile task) builds an Aiken validator for exactly the
  marked contracts, refuses a marked contract whose binding file is missing or whose hash differs (so a stale binding
  from an earlier `generateJsc` cannot pair with newer Java), and refuses a binding file for an unmarked contract.
- **Binding schema** (versioned): the contract's Aiken module path; per Java type that appears in the contract's
  records, state, params, events and method signatures, its Aiken type expression (including built-in generics, so
  `JulcList<Counter2.Foo>` has an entry); per method, the Aiken function and its full signature by parameter position,
  with the Java parameter names it stands for. The processor checks the binding against `TransitionIR` (names, order,
  `hasCtx`, return kind) and fails with an internal error on a mismatch.
- **Recorded check list.** `ValidatorGenerator` records, per contract and per arm (mint create, mint burn, each spend
  variant, each purpose), the ordered identifiers of the checks it emits: helpers and inline conjuncts alike (for
  example `kind:instance`, `kind:object`, `tag:<T>`, `seedSpent`, `mintsExactlyOne`, `continues`, `signed:<field>`,
  `after:<field>`, `allocated`, `paid`). Recording does not change its output text. `AikenValidatorGenerator` consumes
  exactly that set: for each identifier it emits the Aiken twin (a support-library function or an inline conjunct of
  the same name), and it refuses (JSC1400) any identifier it has no twin for. I3 is then a set equality between the
  recorded list and the list the Aiken generator reports having emitted, tested over every example and every fuzzed
  contract.
- **Allow-lists.** `AikenValidatorGenerator` names every component of `ContractIR`, `TransitionIR` and their nested
  records as *supported* or *refused*; a test reflects over the record components and fails on any component it does
  not name, so a property added for JuLC later cannot pass through unnoticed.

### D4. The JOUST Aiken support library

The Aiken counterparts of the validator's checks and of the `.jsc` standard library's adapters are **hand-written
Aiken**, reviewed like `julc-state-api`, shipped by JOUST and versioned with it, in a new module
**`julc-state-aiken`** (resources: the support library `lib/joust/*.ak`, the vendored stdlib; Java: the project
assembler, the compiler runner, the blueprint reader and the script hand-off of D5 and D6). It depends on neither the
dsl nor the processor.

- Each generated Aiken project gets a **copy** of the support library (`lib/joust/…`), so the project is hermetic and
  can be read, audited and rebuilt with `aiken build` alone. Q3 asks whether to publish it as an Aiken package as well.
- **Semantics follow JOUST, not Aiken's defaults.** Where Aiken's standard functions differ from JuLC's (F16), the
  support library implements JOUST's meaning: a `.jsc` `Map` is the canonical association list JuLC uses (not Aiken's
  `Dict`); the byte adapters have `BytesAdapter`'s domains, failures and messages; `/` and `%` are
  `quotient_integer`/`remainder_integer` (truncation), never Aiken's flooring `/`; `expMod` is **refused** (JSC1400)
  *(r4; #227 C13)*: v1.1.23 has no `ExpModInteger` builtin (F10), and no loop matches the builtin's flat cost; an
  in-bounds call exhausts the budget (`expMod(3, 2^3000, 7)`: 14.1M CPU on JuLC's builtin, `BudgetExhausted` in Aiken).
  #228 (the JVM adapter's mismatch with the chain) is a separate matter. Each adapter is tested
  against the written semantics' vectors and the interpreters (D10).
- Under `-Pjoust.traces` each support-library check traces the **same check name** JuLC's traced validator does
  (`debug.check(ok, name)`, the twin of JuLC's `check`), so a refusal names the failing check on both backends.
- The support library holds no contract-specific code; the generated files hold no hand-written check logic beyond
  calls into it.

### D5. Pinned, hermetic, strict, reproducible Aiken builds

- **Compiler:** exactly the version JOUST pins (r2: **v1.1.23**, F10). The build runs `aiken --version` and refuses any
  other version (JSC1401) with the install instruction (`aikup`, or `npm i -D @aiken-lang/aiken@1.1.23`). The binary is
  found as `-Pjoust.aiken=<path>` / the `JOUST_AIKEN` environment variable / `aiken` on `PATH` (Gradle), or
  `node_modules/.bin/aiken` / `PATH` (npm, D11). JOUST writes the generated `aiken.toml`'s `compiler` field itself and
  checks it equals the pin. The SHA-256 of the binary that ran is recorded (D6); digests are not pinned (§2).
- **Stdlib:** `aiken-lang/stdlib` pinned (r2: **v3.0.0**, F10), **vendored** in `julc-state-aiken` from the tag's git
  tree (the tag's commit pinned), with a **tree hash** (SHA-256 over the sorted `(path, sha256(file))` pairs; a GitHub
  tarball is not byte-stable). It is checked against the hash (JSC1403) and copied with its lock entry into the
  project's `build/packages` before `aiken build`, which then fetches nothing (F11); the runner also points every proxy
  variable at a closed port, so an attempted fetch fails instead of succeeding silently.
- **Strict:** generated projects build with `--deny` (`-D`): a warning (an unused `let`, an unused argument) fails the
  build (F16). This holds for the support library too.
- **Trace level** *(r7, from the M1 review, Codex D7)*: every build is `-t compact`, so the deployable build keeps the
  transition `require` keys exactly as JuLC's default build does. The validator-check names are emitted (through
  `debug.check`) only when `-Pjoust.traces` (the existing debug switch) is set, again as JuLC does. (r2–r6 made the
  deployable build `-t silent`, which dropped the keys that JuLC keeps; measured cost of keeping them: M1 +4.3 % size,
  still 9.8 % below JuLC; a constant +48k CPU per evaluation.) The `fail` messages are the same `require` keys the Java lowering uses, so a trace maps to its `.jsc` site
  through the existing message map, and check names trace as in D4. Since each trace level gives a different hash
  (F15), the level is part of the build record (D6).
- **Errors (JSC1404):** a compile error in generated Aiken is a JOUST bug and says so. Since the compiler prints
  diagnostics only to a terminal (F16), the runner re-runs the failing command under a pseudo-terminal where the
  platform offers one (`script` on macOS and Linux) and reports its text; elsewhere JSC1404 names the kept project
  directory and the command to re-run in a terminal. The project is kept for inspection either way.
- **Reproducibility:** the same `.jsc`, JOUST version, compiler, stdlib and trace level give the same script hash on
  every machine (I4); the examples' hashes are recorded in fixtures (`fixtures/aiken/*.json`), as for JuLC.

### D6. The script hand-off and the order of products

**Order of products, on both paths:** the generated Java and the Aiken sources (D3), then the Aiken script, then the
script hand-off file, the build record and the `<Holder>Aiken` pin, then the description, then (toolchain) the
ADR-0020 manifest over that script. *(r13, replacing r2–r12's "the description does not depend on the script"; #230
D38, D51)* The description's `x-joust.onchain` holds `{"backend": "aiken", "scriptHash": "<56 hex>"}`, the hash of
the **unapplied** script (for a parameterized contract it is neither the policy id nor an address; consumers keep
the two apart). So the description is written after the Aiken build: in the processor's build round, and in the
toolchain by `attachScripts` (phase one's description has no hash and is never final). **Every consumer that pairs a
description with a script it resolved separately** (`DescribedContract`, the prepare service's `ServedContract`, the
dev host's `Contracts`, the Wasm engine's catalogue, the JS playground's snapshot and anchors) refuses an Aiken
description whose `scriptHash` is missing, malformed or unequal to the hash of the unapplied script it holds, and a
description whose backend disagrees with the generated client's spec. Description consumers that take no script
ignore the field (I6).

- **Gradle (the processor builds the script).** The processor builds the Aiken project in its last round
  (`processingOver`), after every round has written its holders and Aiken sources: it assembles the project
  (`julc-state-aiken`), runs the pinned compiler, and writes the hand-off file and the build record through the
  `Filer` into `CLASS_OUTPUT`, beside the holder class, so `ValidatorScripts`' location rule (F5) finds exactly one
  script, the Aiken one, in directories and jars alike. This works for any build tool that runs the processor (Gradle,
  Maven, plain javac), and keeps the compile task's outputs its own. The compile task declares the Aiken inputs: the
  binding directory, the compiler's path and reported version (a value source that runs `aiken --version`), `onchain`
  and the trace level; the support library and stdlib digests are inputs through the `julc-state-aiken` jar on the
  processor path. A changed compiler, `JOUST_AIKEN` or `-Pjoust.traces` therefore re-runs the compile and cannot leave
  a stale script behind an up-to-date task. An IDE's own compile that runs the processor without the Aiken options
  fails on the first marked contract with JSC1401 (no compiler configured); one that does not run the processor
  produces a holder with no script, which `ValidatorScripts` refuses at load. Process execution lives in the
  processor only, never in `JoustGenerators` (shared with the toolchain's Web Image).
- **Toolchain (two phases).** `Toolchain.build(files, options)` with `onchain = aiken` returns, for each `.jsc`
  contract, everything but the script: the generated Java and client, the description, the transition programs, and
  the Aiken project as a file map, with `scriptCborHex`, `scriptHash`, size and manifest empty. Its caller builds each
  project with the pinned compiler (D5) and calls `Toolchain.attachScripts(result, compiledCodeByValidator)`, which
  wraps each script (F14), fills in `scriptCborHex`, `scriptHash` and size, applies the size limits (D7) and writes
  the ADR-0020 manifest over the attached script. A test checks that the toolchain's and Gradle's outputs agree under
  `aiken`, as `ToolchainParityTest` does for JuLC.
- **The hand-off file** is JuLC's `.plutus.json` schema exactly (`META-INF/plutus/<Name>Validator.plutus.json`, read by
  `ValidatorScripts`): type `PlutusScriptV3`, the double-wrapped `cborHex` (F14), the hash, the size, the validator's
  class name, and the single `PARAMS` parameter when the contract has `@Params`, so `ValidatorScripts.load` keeps
  refusing a parameterized validator without its parameters (F5).
- **The build record** is `META-INF/joust/onchain/<pkg>.<Name>.json`, outside the description namespace (F18:
  consumers scan `META-INF/joust/` non-recursively): `{backend: "aiken", compiler: {version, sha256}, stdlib: {version,
  treeHash}, supportLibrary: {joustVersion, treeHash}, traceLevel, scriptHash}`, and *(r27)* an optional
  `libraries: {<fqcn>: {source, sha256}}` for an importer of `.jsc` libraries (D12).

The runtime, the test kit, the dev host, the prepare service and the JS client need no change for the script itself
(F5, F6); a test checks that description consumers ignore the build record.

### D7. Size and budget per backend

The script-size checks (ADR-0008, the toolchain's over-limit refusal) apply to the script actually deployed, so under
`aiken` they measure the Aiken script. A contract may fit under one backend and not the other. Aiken checks the full
shape of a typed redeemer on entry (D10, I2), a cost paid on every spend that grows with the redeemer; each milestone
reports the size and budget of its ported contracts on both backends.

### D8. What stays JuLC under the Aiken backend

- The **shared withdraw-zero verifiers** (`OutputVerifier`, `MapVerifier`) stay JuLC-compiled and contract-independent:
  the Aiken validator refers to them by the same hash constants JuLC's does (F4) and checks the same withdrawal and
  redeemer. An Aiken twin of the verifiers is possible later and not needed for parity.
- **`java:` libraries** (`Ir.CallJava`, F2) cannot be lowered to Aiken: a contract that imports one is refused under
  `aiken` (JSC1402). Q6.
- **Governors and other plain JuLC validators** of the build (ADR-0015 M3) stay JuLC.
- **Composition across backends** (a JuLC contract and an Aiken contract through `Compose`, deposits and `reads`) is
  supported and tested (D10): contracts meet only through hashes and data.

### D9. Features grow by milestone; what is not ported is refused, through allow-lists

Each milestone (§8) ports a set of `.jsc` features. A contract under `aiken` that uses a feature not yet ported is
refused at build time with **JSC1400** ("… is not supported by the Aiken backend yet; build with `onchain = julc`"),
naming the feature and the site. There are two gates, both allow-lists:

- **dsl:** `AikenEmitter`'s walk (and the gate in front of it, which runs before any file is written) is an exhaustive
  `switch` over the sealed `Ir` statement, expression and type nodes with no `default`, plus an explicit list of
  supported method kinds, modifiers, program-level features and `(module, name)` standard-library rows; a new IR node
  or row does not compile, or is refused, until it is classified.
- **processor:** the recorded check list (D3a) is consumed as a set, and every `ContractIR`/`TransitionIR` component
  is classified (D3a). An identifier or component with no Aiken twin is JSC1400.

*(r4)* The gates apply through imports: a contract whose imported contract or library is refused under `aiken` is
refused too (JSC1400 at the import).

Diagnostic codes JSC1400–1419 are reserved for the backend (§7).

### D10. Verification: the Aiken validator is a leg of every existing test

- **Where the Aiken script comes from.** A twin module, `examples:dsl-aiken`, builds the `.jsc` contracts of the
  milestone with `onchain = aiken` (the same files, synced from `examples/dsl`, never on a shared class path with it:
  same simple names and script resources). Its scenario and port tests run there. `FourWay` takes the Aiken script of
  a contract from that module's output by file path and runs its validator leg against both scripts
  (`FourWay.useScript`, F7). From M2, `FiveWayFuzzTest`'s generated contracts get their Aiken scripts through the
  toolchain's two phases (D6), one `aiken build` per generated contract (about 0.2 s for Counter2).
- **Verdict equality.** Every transaction the harness evaluates in these tests (scenarios, attacks, `FourWay` and
  fuzz vectors) is evaluated by both scripts, and the verdicts must be equal (I2). Attack and vector counts are
  reported per contract and must be equal on both scripts.
- **Ill-typed data.** The fuzz vectors gain ill-typed redeemers and datums (an unused field of the wrong type, a
  trailing field, an unknown constructor); there the rule is "Aiken accepts ⇒ JuLC accepts" (I2).
- **No surviving mutant.** Every support-library check function and every generated per-arm conjunct has a mutant (the
  check replaced by `True`, or the conjunct dropped) that some attack or vector kills; a milestone cannot exit with a
  surviving mutant. This extends the JuLC side's per-guard mutants (`FourWay.mutants`) to the Aiken leg.
  *(r3)* "Surviving" means **unexplained**. A mutant may survive only if it is a listed **equivalent**. A listed
  equivalent is a mutant where the mutated check provably cannot change a verdict on any context the ledger can produce.
  *(r5)* A check that D12 requires on any data is never an equivalent on the ground that the ledger cannot produce
  its input: its mutant is killed by a raw-context vector (rule 8).
  Typical cases: a later typed decode repeats the check; a builtin fails on exactly the same inputs; the ledger rules
  make the condition false. Each equivalent is listed in the test code with its reason, and an independent reviewer
  must confirm it before the milestone exits. A list of pending, not-yet-killed mutants is allowed while work is in
  progress, but only if the list can only shrink, and it is never an exit state. The CI checker fails on any survivor
  that is not listed, on any mutant that does not compile, on any broken run, and on zero mutants.
  *(r4; F21, F22)* The rules the checker enforces:
  1. **A kill per kind.** A *kind* is a recorded check identifier without its name part (`invariant`, `quorumShape`,
     `#pay`, …), a user `require`, or one support-library conjunct. Every kind ported by a milestone is killed alone at
     least once in that milestone, on a listed or a test-only contract. An equivalent is always one instance (contract,
     arm, mutant) of a kind killed elsewhere. The checker reports kills per kind and fails on a kind with none.
  2. **What counts as a kill.** A verdict difference; or, in the traced build only, a refusal of another I8 trace
     class (reported apart from verdict kills); or, for a support-library conjunct, a failing unit test of its module
     after an unmutated baseline run (a *boundary kill*, reported apart).
  3. **No circular reasons.** A reason may cite only checks whose own mutant is killed alone in the same run, never a
     listed equivalent. Checks that mask one another form a **group**; the group mutant (all members removed together)
     is killed by a verdict difference, and its members are confirmed **one by one** (r6): for a member *m*, a vector
     is recorded on which the mutant that removes every member **except** *m* still refuses and the full group mutant
     accepts. That pair shows that *m* alone stops what the whole group would let through. The checker evaluates both
     halves. A group spans one contract; a member that appears on several contracts is confirmed per contract. This
     per-member confirmation is required for each DEAD entry, and for each mutant of a kind whose kills are all trace
     or boundary kills; such a kind satisfies rule 1 only when all of them are confirmed this way.
  4. **Exemptions**, each named and each with a boundary vector the checker verifies exists: **LEDGER** (a ledger rule
     makes the condition false on every contract; killed with a context the ledger would refuse where the harness
     allows it; r6: never for a check D12 requires on any data, which rule 8 must kill), **BUILTIN** (a builtin fails on exactly the same inputs), *(r21, #245 C84)* a LEDGER or BUILTIN exemption relieves rule 3 only where the masking failure is the ledger's or a builtin's; where a generated or library check masks the condition, the checks form a group under rule 3, confirmed member by member, **DEAD** (r5: dead **on every contract by
     construction of the generator or the support library**, for example masked by another generated check or
     statement, or a tautology such as `paid([])` where the payouts are the literal `[]`). A DEAD entry also needs rule 3's
     per-member confirmation; the only exception is a check with no group at all (nothing masks it, as in a
     tautology), which the entry states and rule 7's reviewer confirms. *(r14, #234 V208)* A DEAD exemption of a whole
     kind relieves no instance of this: each mutant of the kind, reachable from the redeemer or not, is a confirmed
     member of a group whose kill is a verdict, and its reason names the generated check that masks it.
     A check that is dead only because the listed contracts' own code masks it is **not** exempt: it needs a test-only
     contract without the mask, or the pair below, which then counts as the kind's rule-1 kill.
     A check masked by the contract's own code (an invariant that the transition always satisfies) is killed by a
     pair: a transition mutant that breaks the mask is refused with the check and accepted without it. The checker
     verifies both halves.
     **REDECODE** (r5): a later generated decode refuses the same input with the same key (for example `#read`
     followed by the read state's decoder); it needs a vector on which the unmutated validator and the mutant both
     refuse, with that key (r6). *(r23, #245 C83)* A check that cannot raise its key on any input (it answers True or
     fails untraced), whose every failure the later generated decode repeats on the same value, is instead an
     individually named equivalent: the entry states that proof, rule 7's reviewer confirms it, and the checker
     verifies a vector on which the check's own failure occurs and both the unmutated validator and the mutant refuse
     untraced. No pattern or kind-wide entry is allowed.
  5. **The list's form.** Entries name exact mutants (contract, arm, check) with their scope (contracts, milestone) and
     reason; no pattern. An entry that matches no **surviving** mutant in scope fails the run, and so does an exemption whose kind is killed
     (r5). Each milestone exit
     re-confirms every entry whose reason depends on the feature set.
  6. **Pending lists.** The exit run (`--milestone-exit`, a CI step on each milestone's exit PR, r5) fails on any non-empty pending
     list. An addition to a pending
     list needs the same review as an equivalent.
  7. **Independence.** The reviewer who confirms an equivalent, an exemption or a group is not the author of the check,
     the mutant or the entry, and the confirmation is recorded in the milestone's exit PR.
  8. **Raw-context differential** (r5; F34). For every arm's accepted fixture transaction, each element and field of
     every list or map a helper or generated code reads, at least inputs, reference inputs, outputs, signatories, mint, withdrawals,
     certificates, redeemers, votes, proposal procedures and the datums map (r6; the covered lists are reported), is
     replaced by malformed data before and after the match, constructor tags in credentials, datums and
     addresses are put out of range, and value keys are reordered and repeated. Both validators evaluate each context.
     The gate: Aiken accepts ⇒ JuLC accepts; equal verdicts outside D12's refuse-more classes; a non-zero count per
     list and arm kind, reported per milestone. The mutation run (rules 1–4) includes rule 8's contexts among its
     vectors (r6).
     *(r34, #253 r5; rewritten in r35 for F54–F58, F60: three harness faults showed that an edit made separately in
     each build need not be the same edit.)*
     - **Bases** *(r35, F56)*. Every distinct context of an arm that both validators accept (exact duplicates folded,
       no cap) is a base, in every leg and build. An arm is a redeemer constructor of a description, purpose
       handlers included; its contexts are those of its script's evaluations, whichever transaction they belong to.
       An arm with no jointly accepted context has no base and is uncovered. *(r35, #253 r7)* A context on which the renaming
       is not one-to-one over the pair's byte strings is not a base. Such a context's own data holds a value the
       renaming targets, for example the other build's hash as an argument (#234 C5). It is found by that predicate,
       never by a list. It is no coverage. *(r36, F63; r37, F67)* Each build evaluates its own edits of it, on its
       own context: JuLC refusing and Aiken accepting stops the milestone; JuLC accepting and Aiken refusing is
       admitted only at an exact D12 position of that build's own context; where both refuse, the same checks or a
       listed crossed case; where both accept, equal complete traces. Any other difference, of verdict or trace,
       fails the gate. Results are counted, never as coverage. The set is pinned per leg and build by base digest, so a new one fails until reviewed,
       and the arm still needs a base. *(r36, F63)* A context with a negative quantity in any input's or output's
       value is not a base either, since no ledger builds it (#234 V208). Its count is printed per leg and pinned.
       The mutation runs (rules 1–4) take one ledger base per arm, kept apart from off-ledger contexts, for their
       rule-8 vectors: a mutant left alive for want of a vector is an unexplained survivor,
       which fails the gate already.
     - **Off-ledger contexts** *(r35; r36, F61, F63; #245 r7–r8, #253)*. A context the ledger cannot build is
       off-ledger. The decision is made in one place in the testkit, on **every evaluated context** (a base and
       each edit of it) in both builds. An edit that removes the reason is judged as a ledger context. The reasons
       are a closed list:
       - (a) it holds an own-policy token name the policy cannot mint. This is decided structurally from the
         description: the kinds of token the policy has. An unknown description judges nothing unmintable. The mint
         probe below is its regression, not its proof;
       - (b) its script info has another arity;
       - (c) its spend datum argument is not the one the ledger builds from the spent input: `Some` of the inline
         datum or of the hashed datum, and `None` when there is no datum. This includes a spend of no input, a
         spent input whose datum is not an output datum, and a context that is not a script context.
       On an off-ledger context the verdicts are compared, and the complete trace lists where both accept. An
       Aiken-only acceptance is still an I2 failure. Each Aiken-only refusal is pinned per leg, build, arm, base and
       edit, and is never classified or admitted. A difference of traces where both refuse is pinned the same way.
       A review of a new or changed row checks that its reason is one of (a)–(c) and holds on the refused context,
       in both builds, and is independent under rule 7. These pins are the only exception to D12's "only in the
       classes below" and to I8, and they apply only to contexts no ledger builds (D12 and I8 say so).
       Off-ledger contexts are not coverage. Inside a five-way plan, an off-ledger base fails the plan. For every
       excluded name and mint arm, a gate evaluates a control that both builds accept, and a probe minting one of
       the name that both must refuse. Its count is pinned. The processor's raw-context gate follows the same rule,
       with the same predicate.
     - **Positions.** *(r36, F62)* Rule 8 admits an Aiken-only refusal on a ledger context only at a position D12
       defines. For classes 1 and 2 these are listed in D12 class 2's **matching** paragraph, which is the single
       definition.
     - **The processor's gate** *(r35, #253)*. The processor's tests run rule 8 too. Each JuLC evaluation is paired
       with the Aiken evaluation of the same build, identified by the trace option recorded when the test compiled
       it, never inferred from a program's contents. An evaluation of an unknown build fails the gate. Traces are
       compared as complete strings. A crossed case is admitted only from the inventory of the generated program and
       description. A missing origin, description or source gives an empty inventory, so nothing is admitted. The
       gate takes positions from the same testkit decisions as the legs. A fault in one base is recorded, the
       remaining bases still run, and the class then fails. *(r36, F64)* The Coverage clause does not apply to this
       gate: its bases are hand-built tests, and they are never read as arm coverage.
     - **The renaming** *(r35, F57)*. Its domain is byte strings at value positions of the base pair: the scripts'
       hashes and policies, and values computed from them (on M3, the governor's approval target, which hashes the
       purpose). The renaming each arm learns is pinned, so a new learned value fails until reviewed. It is learned from the base pair alone, never from map keys, and must be one-to-one: a value
       seen renamed two ways, or two values renamed to one, is not learned. It must reproduce the base exactly;
       otherwise every edit of that arm is untranslated.
     - **Pairing** *(r35, F54)*. Each edit family edits each build's own base and reads its values from the context
       it edits. Each build's edit is compared with its own base as a set of changed places (constructor field, list
       item, map entry named by its renamed key and occurrence, a node's kind, tag or size, an entry added or
       removed, the order of shared entries). Both sets empty: **vacuous**. It is no edit, is never evaluated and
       never counts as coverage. One empty, or the two sets not the same places: **untranslated**. Otherwise the two
       edited contexts must be byte-identical under the renaming. A map keyed by a renamed hash keeps its order
       where the renaming keeps every pair of keys in order. A map whose base keys are strictly ascending is
       re-sorted, unless the edit reordered it. Otherwise the renamed key's adjacent entries move to the one place
       where the new key has the same orientation as the old key has in its own edited map: ascending, every key
       before it below and every key after above (unsigned, lexicographic), or the mirror. *(r36, F54)* A key with
       neither orientation in its own map, no such place, or more than one makes the edit untranslated. An
       untranslated pair is never evaluated, and the gate fails. A self-test is required: the three #253 r5 faults
       and a one-sided no-op must each fail the gate (`RawTranslationTest`, `AikenRawContextGatePairingTest`).
     - **The unpaired set** *(r35, F55, F58)*. A pair that is untranslated only because both edits hold the same
       entries in another order, in a map where the renamed hash and another key sort on opposite sides, cannot be
       translated (V602). Membership is computed by that predicate, never listed. Each build evaluates its own edit:
       JuLC refusing and Aiken accepting stops the milestone. Any other difference, of verdict or of trace, fails
       the gate. It ends only as a harness fault that is fixed, or as an exact D12 position added by an ADR revision
       with a direction test, recorded in the exit PR and confirmed by a reviewer independent under rule 7. There is
       no standing exception outside D12. Equal verdicts are counted, never as rule-8 pairs or as coverage. The set
       is pinned per leg and build by edit identity (contract, arm, family and changed places), with a count per
       identity and a digest over every edit by base. One edit leaving while another enters, or moving between
       bases, fails the pin. Each milestone report prints the set on its own line.
     - **Verdicts on pairs.** Both accept: equal complete trace lists. Both refuse: the same checks, or an I8
       crossed case D12 lists. JuLC accepts and Aiken refuses: only at an exact D12 position.
     - **Coverage** *(r35, F60)*. Every arm must be edited by at least one pair, and every required list under every
       arm kind. A Unit-redeemer purpose arm is matched by purpose alone only when the description has exactly one
       handler for that purpose; two such handlers fail the gate. An arm may be excluded only when no context of its
       script can be accepted by both validators. The reason is a test over the description, so a change voids it,
       and it needs the review rule 7 gives an equivalent. An excluded arm that is edited fails as stale. The VOTE and
       PROPOSE arms are never excluded, since §8 relies on this differential for them.
     - *(r35)* Measured with every base at #253 c30ec0b7, before #253 r7 (restated at the M3 exit PR's head): dsl-aiken 122,788 edits, M1/M2 725,459 (4,822 unpaired)
       and M3 938,945 (464 unpaired untraced, 619 traced), with 18,487 native M3 evaluations. In every build: 0
       accepted by Aiken alone, 0 untranslated, 0 unpaired differences, and every Aiken-only refusal on a ledger base
       at an exact D12 position.
  9. **Static allow-list** (r5 as a deny-list; r6 inverted; F34). A test over every function of the support library's ledger-facing modules
     (`instance`, `payout`, `value`, `ledger`, `auth`, `address`, and *r27* `bigmap`) and of the generated modules allows a stdlib call
     only through an **allow-list** (r6: inverted from a deny-list), each entry
     citing the JuLC line that reads in the same way. Known early-exit or ordered readers (`list.any`/`all`/`find`/
     `has`/`count`/`at`/`is_empty`, `pairs.get_first`/`has_key`, `transaction.find_input`,
     `assets.tokens`/`quantity_of`/`lovelace_of`/`policies`, `dict.*`) are never on it unless such a citation holds,
     and a decoded list compared with `[]` and not otherwise consumed is refused.
  The harness may change behaviour for the mutation run only through explicit, documented opt-ins (for example
  `StateHarness.unpaidNegativePayouts`), never by default.
- **Check-list set equality** (I3) over every example and fuzzed contract (D3a).
- **Static wire check** (I1). For every type of every Aiken-built contract, Aiken's `plutus.json` blueprint and the
  JOUST description agree on constructor indices, field order and data types (titles ignored); no vector is needed.
  *(r27)* One narrow exception, for `MerkleMap`'s reads and writes items: D12, "BigMap claims are read lazily".
- **Adapters against the semantics.** Each support-library adapter runs the written semantics' vectors (hand-written,
  independent of the code under test) through `aiken export` and compares with the interpreters and the JVM adapters.
- **Aiken's own tests.** The generated project carries `aiken check` tests for its transitions; they help an Aiken
  reader and are not the parity evidence.
- **On a real ledger.** Each milestone runs a DevKit end-to-end test per feature family it ports, with the Aiken script.
- **Cross-backend composition.** One example per composition family (deposits and `reads` in M2, `Compose` and moves in
  M3) with one contract on each backend.
- **No silent skip.** Without a compiler, Aiken tests are skipped with a notice and `examples:dsl-aiken` is left out,
  so the default build stays green. Under `-Pjoust.aiken.required=true` a missing or wrong compiler fails the build;
  CI's Aiken job and the release workflow set it, install the pinned compiler (`npm i -g @aiken-lang/aiken@1.1.23`),
  record its SHA-256, and assert that a non-zero number of Aiken legs ran (a test that counts them per milestone).

### D11. npm projects

`joust build` with `"onchain": "aiken"` runs the toolchain engine (phase one), the pinned `aiken` (from the project's
`@aiken-lang/aiken` dev dependency at the pinned version, or `PATH`; F12), then `attachScripts` (D6).
`create-joust --onchain aiken` adds the dependency and the config line. In a page or worker (the browser engine, the
playground) there is no Aiken compiler (F12): an `aiken` build there is refused with a message (Q5); the runtime
engine itself is unaffected, since it never compiles validators. *(r24, M4)* The toolchain's Web Image stays free of
every Aiken class and of process launching. The npm path uses a second, Node-only image (the Aiken toolchain engine,
shipped in an optional package that `create-joust --onchain aiken` adds) that carries the Aiken emitter and both
phases but still cannot launch a process: the CLI's JavaScript runs the pinned compiler between the phases, and phase
two re-checks the project tree, the support library, the stdlib and the compiler version on the returned bytes with
the same checks the JVM path runs. The npm playground refuses `"onchain": "aiken"`, as pages and workers do.

### D12 (r3, rewritten in r4). Decisions made during implementation

Scope: M1 and M2, decided in the reviews of #227–#242 (see "Open at r5/r6" for what is not yet settled). Entries marked **(M3, provisional)** come from the M3 branches and
are confirmed or withdrawn by the M3 review. Each decision was settled correctness-first: where safety and cost pulled
apart, the check stayed and the cost was measured.

Provisional entries are outside the sentences "pinned by raw-data probes" and "pinned by a test that asserts the
direction" until the M3 review confirms them (r5).
*(r29)* The M3 review has confirmed all seven entries marked **(M3, provisional)**, none withdrawn (Fable's final pass on
#244 at a8df6202). The mark is kept below for history and now reads as confirmed. One class-4 sub-position, the script
info's index (Publishing/Proposing field 0) when it is not an Int, still needs a test pin (#263). Only Aiken's typed
`publish` and `propose` handlers decode that index. Governed arms, and `propose` when all four purposes are handled,
run in the `else` fallback, which never binds it, so they accept where JuLC accepts *(r31, F53)*.

**Equal on any data: how the Aiken validator reads.** I2 forbids the Aiken validator to accept what JuLC refuses, on
any data, not only on contexts the ledger produces. The reviews found that the Aiken stdlib's reading habits break
this on hand-built data (F30, F32). The rules, each pinned by raw-data probes with the malformed element before and
after the match:
- **Kind checks.** Every Int/Bytes leaf is kind-checked on the data (`choose_data`) before it is unpacked; records,
  lists, maps and variants are rebuilt only from checked tags and arities (F30). Emptiness of a decoded list is tested
  with `null_list(un_*_data(x))`; a decoded list compared with `[]` must also be consumed (folded or matched) by the
  same code, so its decode cannot be dropped (F30; r5). A regression test per class of forcing site feeds a
  malformed, unused value and asserts the refusal.
- **Ledger values by key.** Every lookup in a transaction's value searches by key as JuLC's `ValuesLib` does (keys
  compared as data, first match, only the matching quantity decoded), never with the stdlib's ordered lookups. On
  out-of-order or repeated keys both validators give the same verdict and traces.
- **No early exit where JuLC reads in full.** Loops over inputs, reference inputs, outputs, signatories, mint entries
  and quorum keys read every element JuLC reads (F32): the own input is found by a fold that keeps the **last** match;
  `made_all`, `foreign_state`, `seed_consumed`, `signed_by`, quorum membership, `only_burns` and `paid` are folds.
  Where JuLC itself stops early (`any`, `all`, `find`, map `get`), Aiken stops at the same element.
- **Switches dispatch on the tag.** Where JuLC decodes a credential, datum or address with a constructor `switch`
  (`paysKey`, `taggedWith`, `isStateAddress`, `credentialHash`), Aiken dispatches on the raw tag, decodes the taken
  arm's field and fails on an unknown tag; it never compares the whole value or answers `False` for an arm it did not
  read.
- **Lazy where JuLC is lazy.** Where JuLC casts without checking and reads fields on demand, Aiken does the same: a
  governor's Approvals redeemer is read field by field in JuLC's order, with no constructor or arity check (this
  reverses r3's "Approvals" refusal, which a keeper script can reach: F23).
- **Eager where JuLC is eager.** A value JuLC computes as a statement before the conjunction (the expected value of a
  create; **(M3, provisional)** the expected value of an owned create, and a withdraw's `allocated` value) is computed at the same position, so a failing builtin
  (`insertCoin` beyond 2^127) fails at the same point with the same trace.
- **Certificates (M3, provisional)** are read through JOUST's own `joust/ledger.TxCert`, with `Option<Lovelace>` deposit and refund,
  never through the stdlib's `Certificate` (F31). The vendored stdlib v3.0.0 has no other `Never`
  field. *(r29)* The other governance types were checked against the ledger by the M3 review: every ledger-shaped
  value decodes (all 11 `TxCert` constructors, all 7 governance actions including a committee update's quorum, and the
  `Voter`, `Vote` and `GovernanceActionId` forms), with negative controls.

**Params and read states are checked at entry.** A transition checks every read state, and every params field the
method reads, once at entry with the memo decoders; the body then reads and copies the **original** data, as JuLC
does. A params field that is never read is not decoded.

**Refusing more than JuLC.** Allowed only in the classes below, each with its reason and pinned by a test that
asserts the direction (Aiken refuses, JuLC accepts). *(r36, F61)* This is stated over contexts a ledger can build.
On an off-ledger context (D10 rule 8: an unmintable own-policy name, another script-info arity, or a spend datum
argument the ledger would not build) Aiken-only refusals are pinned, never admitted, and Aiken-only acceptance is
still an I2 failure:
1. **The entry check** (`#params:`, `#read:`): a params field read only on a branch not taken; a part of a field copied
   whole; a Key or Hash params field of another length read in an action (JuLC checks params keys only in an init);
   for read states, a never-read field, an extra field, a wrong tag. *(r37, #253 r8 C345)* Only a params field the
   arm's method reads has a position. The expected trace is the emitted decode's, computed from the field and the
   vector, never from the observed refusal: untraced where a builtin fails, the arm's `#params:` key where a guard
   fails. This holds in both builds, since every build keeps the `fail` keys and the transitions module is the same
   in both. *Reason:* params are the deployer's own data (an
   init checks them, and an honest deployment is well-formed); a read state is written by a JOUST validator, whose
   outputs are deep-checked (ADR-0018 D5), and only `.jsc` contracts can be read (JSC0741).
2. **Typed decodes of states a JOUST validator writes:** a foreign read state with a malformed unread field; the own
   state and the redeemer (D10's typed decode: an unused field of the wrong type, a trailing field); a Holding, shared
   or arriving object state, a move's destination, a migrate's prior state **(M3, provisional)**. *Reason:* as class 1 for states; for the redeemer, only a
   non-canonical builder reaches it and the canonical form is always available.
   **Matching** *(r34, #253 r5; r35, F59; r36, F62, the single definition of class 1 and 2 positions; rule 8
   points here).* A position exists only for an edit inside the **inline datum payload** of the input named below,
   except the redeemer's. The tag under the datum wrapper never has a position. A token's own policy is the
   contract's; other policies' tokens beside it do not affect the match. The arm is resolved from the description
   by its redeemer's purpose and constructor index.
   - **The own state**, on an action, a destroy and the batch arm: the spent input at the script info's out-ref, at
     the own script, whose own-policy tokens are exactly one 32-byte instance token of quantity 1. On a contract
     whose actions mint, its own fungible tokens may sit beside it (ADR-0007 D2b). No other reserved kind may.
   - **A Holding**, on an owned call and a move: the spent input at the out-ref and the own script, whose own-policy
     tokens are exactly one object (`0x4F`) token of quantity 1, with nothing beside it. On a contract with several
     owned types, its datum carries the arm's `Holding_<Type>` tag.
   - **No own-state position** on any other arm: a keyed call (`0x4B`), an intent call, InBatch, CancelIntent, or a
     constructor that resolves to no single kind. This fails closed.
   - **The admitted place sets for the own state and a Holding** *(r37, F66)*: the input's payload with the same
     edit set in the script info's Spending datum argument, as the ledger builds it. Optionally, the same edit at the
     same path in the arm's resolved continuing output's payload, where the value at that path equals the spent one
     (an unused field carried through by the method). Both validators decode the spent input's resolved datum
     (`ownOut`'s inline datum), not the argument. An edit of the input alone leaves the argument unequal to the
     input's datum, so it is off-ledger by rule 8's reason (c): pinned, never a position. An edit of the argument or
     the output alone has no position. The edit families on the spent input set the argument alike. Nothing
     else in the context may differ. Each two-position row has a spent-only twin, which Aiken refuses at the same
     point (the same failure and trace), so the refusal is the input's typed decode. The output edit only decides
     whether JuLC refuses at `continues`.
   - **A read state** (class 1 or 2) *(r37, F69)*: the only reference input under its out-ref, at the read
     contract's state address, whose read-contract policy tokens are exactly its 32-byte instance token, of quantity
     1, the instance the entry check resolves.
   - **The redeemer** *(r37, F68)*: the contract arm's own typed redeemer, never a governor's Approvals and never
     another script's entry in the redeemers map. Rule 8 admits no redeemer position: its edits are of the context's
     inputs. The redeemer's class-2 cases are pinned by D10's typed-decode tests.
   - **A migrate's prior state** *(r37, F69)*: the input the redeemer's seed names (the last under that out-ref), at
     the address of the instance the migrate's read names, holding its single 32-byte instance token, as both
     validators select it (by its script credential, as the generated accessors read it).
   - **A move's destination:** the destination input both validators select: its state address, the destination
     instance token of quantity 1, the admit constructor and the object argument. Any other input has no position.
   - **An owned call's shared state** *(r37, F69)*: the first reference input at the state address that holds
     exactly one token of the instance the held object names, as both validators read it. Rule 8 admits no
     arriving-object position.
   - **r30's two positions:** below, each with its own match. The creation's instance state uses the shared state's
     selection.
   The datum edits that count include, but are not limited to, an unused field of the wrong type, a trailing field
   and a field under another constructor: any edit inside the matched payload counts.
   *(r30, from rule 8 over M3 on #253)* Two more positions, each matched exactly and tested in both directions
   (AikenLegRawI8Test):
   - **a creation's instance state:** on an `ownedInit`/`keyedInit` mint arm whose method reads the instance
     (`policies.shared`), the reference input at the own script address that holds the 32-byte instance token of the
     instance the redeemer names *(r31, F48)*. *Reason (r31, F50):* a datum under that token is always a value the
     validator itself wrote. Init writes the init method's result; Adopt writes the adopted result; every continuing
     spend writes the method's result (`continues`/`continuesValue`, the batch); every ending spend burns the token.
     Each written value is well-formed by induction: the method runs over checked inputs and a boundary-checked
     redeemer. (`datumFits` is only a size bound and is not part of this argument.) The argument depends on
     ContractReader refusing `@Migrate` together with owned objects or keyed types, since Adopt checks a prior datum
     only by tag and field count. Under an Aiken deployment, every writer decodes with types, so the same holds there.
   - **an intent on the batch:** on the batch arm, an input at the own address that holds an own 29-byte `0x49` intent
     token and whose `instance` (field 0) is the instance being batched *(r31, F49)*; for other intents both validators
     read field 0 only. createIntent is the only writer: it requires the output's inline datum to equal the MINT
     redeemer's intent.
     JuLC's strict boundary check refuses a malformed redeemer (pinned by
     `PoolTest#createIntent_aMalformedIntent_isRefusedAtTheBoundary`, six shapes). Intents never continue: the batch
     and CancelIntent burn them. *Condition (r31, F51):* the strict check does not look inside opaque Data, so the
     argument holds while `Intent` has no Data-typed field and `@Batched` is refused with assets, as both are today. A
     change to either reopens this position.
3. **A deposit claim with a malformed `by`.** *Reason:* the OutputVerifier's own `spends(tx, d.by())` refuses the
   transaction anyway.
4. **Malformed ledger-built purpose values** **(M3, provisional)**, at exactly these positions *(r12, #244 V105)*:
   the script info's argument (Publishing field 1, the certificate; Voting field 0, the voter; Proposing field 1, the
   proposal procedure); the script info's index (Publishing/Proposing field 0) when it is not an Int, on Aiken's typed `publish`/`propose`
   handlers only *(r31, F53)*; and this
   voter's entry in the votes map (each action id and each of its votes; *(r15, V111)* a later vote with an extra
   field is refused too; other voters' entries are read by neither).
   Examples: certificate shapes (an extra field, an Int deposit, an Int delegatee), a voter credential with an extra
   field, a governance action id of another shape (#243 C10). *Reason:* the script info and the votes map are built
   by the ledger (`transTxCert`, F31; the votes map from the transaction body), always well-formed.
5. **A malformed params field in a purpose handler**, which runs without an init **(M3, provisional; widened in
   r12)**: a Key of another length, or any field of the wrong shape, even one the selected branch never reads
   (#244 C24/V106: a 27-byte payee, a cap given as bytes). It is class 1's entry check applied to a handler.
   *Reason:* params are fixed at deployment; only a mis-deployed contract meets it, and it then refuses everything.

Withdrawn in r5: a state address with extra fields (it existed only while `is_state_address` compared the whole
address, which the tag-dispatch rule forbids). Withdrawn in r4: negative output quantities (the sign checks were restored; the two validators now agree), unsorted
values (the by-key reads make the verdicts equal), a certificate deposit `Some` (reachable, F19; fixed), the Approvals
redeemer (reachable, F23; fixed).

**I8 exceptions.** On ill-typed data where both validators refuse, these trace differences are allowed and no others:
- the entry check's single trace with a `#params:` or `#read:` prefix, where JuLC raises a later key. *(r15, #244
  V111: the `#old:` entry is withdrawn; Aiken never traces `#old:` where JuLC does not, in 33,883 edits.)* (`#state:` was withdrawn in r6b: own states, owned objects
  included, are decoded by the composed validator's typed `expect` before any transition runs, which is the class-2
  refusal; #243 removed the redundant transition-level decode, and a structural test pins the typed reads.) (the
  typed differentials assert zero entry-check refusals on well-typed inputs);
- *(r7, widened in r8)* crossed cases of classes 1 and 2: an ill-typed own state, foreign read state or params
  field, or *(r15, M3, provisional)* a migrate's prior state, on a transaction that JuLC refuses with a key (for the
  prior state, *(r20)* whichever key JuLC raises: `#old:`, an adopt check such as `adopt: shapeOk`, or a `require` message; Aiken untraced). The entry check or typed decode refuses first, with its
  prefix or untraced (Codex D12 on #230; C25, C26 on #238). Each position is pinned by a crossed regression with a
  well-typed control that traces the same key on both. *(r32, #262 V1005)* This includes the spent own state under a
  constructor its type does not have, on a transaction that JuLC refuses at the arm's continuing-output check (Armory
  `SetOpen`, Shop `SetTier`: `…: continues`), while Aiken's typed decode refuses untraced. The M4 leg asserts the
  exact set, each with a well-typed control. *(r35, #262 V1005, V1012; at b33566de)* None in the default build. In the traced build, the carried
  family (the spent state's inner constructor 1–5, retagged alike in the continuing output) on seven arms, each at the
  arm's `continues` check, gives 35 edits. r32 counted 10, on two arms. The spent-only family stays refuse-more in both builds. The crossed case is
  also evaluated on every M4 arm (the spent state under constructor 1, with the arm's wrong continuing state):
  58 evaluations over 29 arms per build, pinned in `aiken-m4-crossed.tsv`;
- *(r13)* **spread lists, against the JVM only** (#231): for a list literal with a spread whose items can fail,
  the JVM's run of the generated Java (receiver-first `prepend`) may report another `require` key than the two
  validators, which agree with each other (JuLC and Aiken both run the items in source order). This is I8's JVM leg
  only; Aiken is not reordered to match a pre-existing JVM/JuLC disagreement. Pinned by a three-way regression that
  asserts JuLC = Aiken and records the JVM key; withdrawn when #231 is fixed (a change to the JuLC lowering, outside
  this ADR, since it changes JuLC script hashes);
- *(r17, #238 C46)* crossed cases of class 3: a deposit claim with a malformed `by` on a transaction JuLC refuses with
  any later key: a transition key (e.g. `nothing deposited`, `#memo:…`) or an arm check (e.g. `<Action>: ctxOk`, which
  JuLC traces in the traced build only); Aiken's typed decode of the claim refuses first, untraced (*r19*).
  As for classes 1, 2 and 4, the refuse-more check runs before the transition, so a later JuLC key is not reached.
  Pinned by both crossed rows of #238 with well-typed controls (restoring `by` restores equal traces), in both builds;
- *(r12, M3, provisional)* crossed cases of class 4: a malformed ledger-built purpose value on a transaction JuLC
  refuses later with a key (e.g. `certify: allowed`); Aiken's typed decode refuses first, untraced. Pinned by the five
  certificate shapes in #244's `certify_certificatesOfEveryShape`, each with a well-typed control. *(r35)* Rule 8 applies it only when
  Aiken refuses untraced and every one of JuLC's traces, compared as a complete string, is one of the arm's own
  checks, taken from the generated program. For a Unit-redeemer purpose arm, those are its purpose's checks. *(r35,
  #253 r7; confirmed by the reviewer in r36, F65)* The handler's own `require` keys count as its checks too: keys
  present in that handler in both builds (the `fail` messages of the handler's function in the emitted Aiken, kept
  where the JuLC program holds them). This mirrors
  class 3's later keys (r19): the decode refuses before the handler body runs, so JuLC's later key is not reached
  (AikenGovernanceDecodeTest, a voter's action id with a field more, JuLC `no abstention`). Another handler's key is not
  admitted. Each occurrence is pinned, with a well-typed control that traces the same key on both
  (`AikenPurposesEvaluationTest#vote_anAbstention_failsTheHandler_butNotAfterAFalseAnswer`);
- *(r7)* on a spend whose datum argument and redeemer are both malformed, both refuse untraced but in another order:
  Aiken's validator lowering casts the typed redeemer before the body, so the datum-option check cannot run first
  without making the redeemer's blueprint schema opaque (which I1 refuses);
- a failing typed `expect` is untraced: a deposit claim (JuLC traces `settle: valueOk`); malformed params at create
  (JuLC fails untraced, Aiken traces an earlier `create: invariant_<i>`). *(r16, #238: the `create: paramsQuorum_<i>`
  case is withdrawn: the quorum check reads every key JuLC reads, and `AikenQuorumParamsDifferentialTest` requires
  equal traces.)*

**BigMap claims are read lazily (M4, r26).** `joust/bigmap` is the Aiken twin of `MerkleMaps` and the contract side
of `MapWitnesses`. JuLC reads a map's claims lazily: `get` fails on a miss, `claim_for` decodes a claim's
policy, owner and field only until it finds one, and `open` takes field 0 of each read proof undecoded. A typed
`List<MapEntry>` on the Aiken side would decode every claim eagerly and so refuse more than JuLC outside this section's
classes. So the Aiken library type `MerkleMap` is `{root, reads: List<Data>, writes: List<Data>}`, and each read
follows JuLC's order and laziness. The datum is `Constr 0 [B root, List reads, List writes]` on both sides, so the
bytes are identical. **I1 exception, the only one:** in `AikenWireCheck`, the items of the library type
`org.julclang.state.api.MerkleMap`'s `reads` and `writes` fields may be `Data` in the blueprint where the description
gives the library `MapEntry`. The description item must be exactly the library `MapEntry`: one constructor, index 0,
the fields `key` (bytes), `present` (inline Bool) and `value` (bytes), in that order. Anything else stays refused as
an internal error: any other `Data`-typed field, the same pairing outside `MerkleMap`, `root` typed `Data`, a whole
map field typed `Data`, or a `MapEntry` of another shape. Pinned by `AikenWireCheckMerkleMapTest`
(`anyOtherDataTypedField_isRefused`, `merkleMapItems_otherThanTheLibraryMapEntry_areRefused`,
`aMapEntryOfAnotherShape_isRefused`, `theBuiltTally_passes_itsMerkleMapItemsDataInAikenAndMapEntriesInTheDescription`).
*(r27, F42, F43)* The order and laziness are gated, not only claimed: rule 8's raw edits reach inside the map
verifier's `MapClaims` redeemer (the claims, each claim's fields, the read and write proofs and each entry, before and
after the match; `AikenLegM4FourWayTest.rule8_rawEdits_includingInsideTheMapClaimsRedeemer_agreeOnEveryM4Arm`), and
rule 9 covers `bigmap` (its one reader, `pairs.get_first` in `claims`, cites the JuLC redeemer lookup). Since the
Aiken `MapEntry` no longer appears in the blueprint, the entry shape Aiken writes is pinned separately: `bigmap.ak`'s
`entry_is_the_jvm_map_entrys_encoding` against raw data and CBOR, and `BigMapEntryEncodingTest` against the JVM's
encoding of `MapEntry`.

**`.jsc` libraries are inlined, not emitted as modules (M4, r26).** M4's scope said "library files as Aiken modules".
Instead, an importer's `types.ak` takes the library's records and enums, and its `transitions.ak` takes the
library's functions, marked with the library's source positions. *(r27, F44)* Unlike an imported contract's types,
which M2 writes as `C_T`, library items get a deterministic Aiken name derived from the library's fqcn, independent
of the importer, so a library name never clashes with the importer's own names and a build JuLC accepts is never
refused for a clash. A library file lowers to its Java class only, and stays an `@OnchainLibrary` for JuLC. Identity follows the
transition-source rule (#242 C160): the importer's binding lists `libraries[{fqcn, source, sha256}]`, with the SHA-256
of the `.jsc` file as written (*r27, F46*: every library the importer imports, directly or through other libraries,
dependency first: exactly the libraries whose text is written into its modules; a library used only inside an
`import contract`'s methods is not listed, since none of its text is written, and a library type in an imported
contract's state is refused on both backends, JSC0746), and the build record gains an optional `libraries` map. So a library edit changes the
importer's `@OnchainBinding` mark and the manifest's source hash. A refusal inside a library is reported at the
importer's `import` *of that library* (or, for one reached transitively, the first import that brings it in),
quoting the library's own position (*r27*, F45). Why inline: each importer is compiled as its own Aiken
project, so a shared module would be copied into each anyway; inlining needs no new module path rule and keeps one
audit unit per contract. *(r27, F47)* What inlining gives up: the record holds the hash of the `.jsc` file, not of
the emitted text. To keep the twin auditable, each library is one contiguous block in `types.ak` and one in
`transitions.ak`, opened by `// ---- begin .jsc library <fqcn> (<file>, sha256 <hex>) …` and closed by an end line,
with temporaries numbered from the block's start, so the blocks are byte-equal across importers (pinned by a test);
the reference's audit section says how to extract and compare them.

**Value without builtins** (F29). `joust/value` is a hand-written `Pairs<ByteArray, Pairs<ByteArray, Int>>` that
reproduces JuLC's `NativeValueSemantics`, including the `UnValueData` validity rule, on every public entry; it is pinned
by more than 9,000 vectors against JuLC's VM. The `*_unchecked` helpers skip only the validity walk of their canonical
operand; the entry being inserted is still length- and range-checked. **Precondition:** the operand is a value from
`from_ledger`, `value.none()`/`value.lovelace`, or the result of a function of the module other than `to_wire`
(including the unchecked helpers applied to such values, as in fold accumulators); never a redeemer, datum, memo or
params value, and never a stored field before `from_wire`. Every call site states where its operand comes from, and
each milestone's exit review lists and confirms the call sites.

**The binding is verified structurally and fails closed.** Before the build, the processor walks javac's resolved types
from the bound methods and compares records and enums by FQCN, field order, derived Aiken types (including type
arguments) and constructor order against the generated `types.ak`. The types module must have exactly the form the dsl
writes. The shared generation boundary (used by the processor and the toolchain) runs every module check itself.

**Milestone lists moved.** StdMath leaves M1 (`expMod` refused, D4). Shop moves to M4 (it imports a `.jsc` library).
Inbox and Treasury move to M2 (all their features are M2's). TwinReader stays in M3: it imports Twin, which has an
owned type (an M3 feature), and D9's recursive rule refuses a contract whose import is refused. Guild and Studio join
M3.

**Open at r5/r6** (not yet settled; tracked in the PRs): #238 V12 (`by_action`'s address read: Aiken accepts six
shapes JuLC refuses, until `is_state_address` dispatches on the tag; fixed on m1a `edeb78f4`, not yet on #238); #242
C11, C12 (P1: the toolchain's JuLC path builds Aiken-marked Java; phase two accepts another build's blueprint) and C13
(the binding is not compared with the attributed Java at the shared boundary); the M1 follow-up round 2 on #227/#230. Closing conditions (r6): V12 closes before M2's exit; C11–C13 close before
#242 is merged; the M1 round closes before #227/#230 are merged. D12 records decisions; a PR still in CHANGES
REQUESTED has not settled its own.

**Pre-existing bugs found:** #237 (`withoutLovelace` differed between the JVM/interpreters and the chain; fixed by
#239, off-chain follows on-chain); #231, #232, #233 (filed during M1 review); #240 (AssetTx should refuse an entry with
an empty policy and a non-empty name); #241 (the toolchain's transition program accepts an out-of-order Map memo that
the interpreter and both validators refuse).

## 4. Invariants

| # | Invariant | Decisions | Checked by |
|---|---|---|---|
| I1 | **Wire identity.** For every type of a contract, the Aiken validator decodes and produces exactly the Plutus data the Java lowering, the runtime and the JS codec use (ADR-0018 D5, the ABI manifest) | D2, D3 | the static blueprint-vs-description check over every type; every leg runs the generated client's data; *r27*: `MerkleMap`'s items by D12's BigMap entry and its encoding pin |
| I2 | **Acceptance parity.** On well-typed data (every scenario, attack, differential and fuzz vector), the Aiken validator's verdict equals the JuLC validator's and the interpreters'. On arbitrary data, the Aiken validator accepts only what the JuLC validator accepts | D3, D10, D12 | verdict equality in `examples:dsl-aiken`, the Aiken leg of `FourWay`/`FiveWayFuzzTest`; ill-typed fuzz vectors; the raw-context differential and the static allow-list (D10 rules 8, 9; r5) |
| I3 | **Check-list parity.** The checks the Aiken validator emits per arm equal, as a set, the checks `ValidatorGenerator` records for that arm; an identifier with no Aiken twin fails the build (no silent drop) | D3a, D9 | set equality over every example and fuzzed contract; the component-classification test; no unexplained surviving mutant (D10) |
| I4 | **Pinned and reproducible.** The build makes no network access; it runs only the pinned compiler with the vendored stdlib (tree-hash-checked), with `--deny` and the trace level recorded; equal inputs give equal script hashes on any machine | D5 | a clean-directory build twice compared; an offline build test; recorded fixture hashes |
| I5 | **One script per contract.** Under `aiken`, the runtime class path and the toolchain output hold exactly one script per `.jsc` contract, the Aiken one, in JuLC's hand-off schema; JuLC's validator for it is neither compiled nor shipped | D3, D6 | `checkPlutusResources`; a test that loads the script through `ValidatorScripts` and compares with `plutus.json`, for a contract with and without `@Params` (loaded with and without params) |
| I6 | **Off-chain unchanged.** For the same `.jsc`, the clients, the description (except `x-joust.onchain`), the ABI and the transition programs are identical under both backends; description consumers ignore the build record | D2, D6 | a build comparison test over the examples; a consumer test |
| I7 | **Fail closed.** A missing or wrong compiler, a stdlib hash mismatch, a compiler warning, an unported feature, a `java:` import, a missing or stale binding file, or a compile error stops the build; nothing falls back to JuLC | D1, D3a, D5, D8, D9 | negative build tests per case |
| I8 | **Same refusal keys and check names.** On well-typed data, in **both** builds (r7), an Aiken refusal's message is the same `require` key the JVM reports (mapping to the same `.jsc` site) *(r22)* whenever JuLC's validator refuses at a `require`; a refusal before any `require` (a validator check, or a library failure such as `MerkleMaps.missing`, which is untraced by design) has no JVM key to match, and there Aiken's trace list equals JuLC's; with traces on, a failing validator check also traces the same name as JuLC's. On ill-typed data where both refuse, only the differences D12 lists are allowed (r4); *(r35)* where both accept, the complete trace lists are equal. *(r36, F61)* On an off-ledger context (D10 rule 8), trace differences where both refuse are pinned, never admitted; where both accept, traces are still compared | D4, D5, D12 | a test per milestone over the examples' refusals; rule 8's verdicts on pairs and on the unpaired set (D10) |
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
  derived and validated by `ContractReader` (F3), and the wire types and check list are `ValidatorGenerator`'s (F4);
  doing them again in the DSL is a second source of truth that would drift from JuLC's validator. Rejected in favour of
  D3.
- **Generalise `ValidatorGenerator` into a backend-neutral template.** Its 2,893 lines interleave JuLC idioms
  (typed-local accessors, `Builtins`, library calls) with the checks; abstracting them would touch every JuLC
  validator for no JuLC benefit, and the JuLC output must stay byte-stable. Rejected: D3 reuses its State IR,
  declarations, recorded check list and tests, not its templates.
- **A separate Gradle task, or an action on `compileJava`, builds the script** (r1's wording). A separate task cannot
  write beside the class (overlapping outputs; `ValidatorScripts` refuses a script elsewhere, F5), and an action on
  `compileJava` works only under Gradle. Rejected for the processor's last round (D6).
- **The script hash in the description.** Forces the description after the Aiken build on both paths and misleads for
  parameterized contracts. Rejected (D6).
- **Translate the generated UPLC, or Plutus data, rather than source.** No readable artefact for an Aiken audience,
  which is the point. Rejected.
- **Fetch the stdlib at build time** (Aiken's default). Not hermetic, and `aiken.lock` pins a tag without a content
  hash (spike §6.1). Rejected (D5).

## 6. Consequences

- `.jsc` developers can ship an Aiken validator that Aiken developers and auditors can read, rebuild and test with
  Aiken's own tools, while keeping JOUST's typed clients, descriptions and runtime.
- JOUST maintains a second validator generator and a support library, in lockstep with every validator feature. A new
  JuLC validator check or `ContractIR` component fails the Aiken gates (D3a) until it is ported or refused, so the
  lockstep is enforced by tests, not only by process.
- CI needs the pinned Aiken compiler in one job; the default build stays green without it, and the Aiken job cannot
  pass without running the Aiken legs (D10).
- "The engine runs the chain's code" (ADR-0015) becomes "the engine runs the Java lowering's code, differentially
  checked against the chain's" for Aiken-backed contracts, until Q2.
- Scripts are smaller on almost every example measured (F15; the M1 and M2 tables: about 10–30 % in total, with
  exceptions such as Stash at 1.21×). CPU is lower on state, object and batch arms, but Value-heavy spends cost more:
  Aiken has no Value builtins (F29), and matching JuLC's reads exactly (D12) adds work. At #238 `8c29c1d1`, Dex
  close costs 286.45M CPU against JuLC's 179.51M (+60 %); the M2 parity measurements (to be cited by commit in its PR)
  put some asset spends higher (Coins up to about 2.3×). Aiken's entry checks add a per-spend cost that grows
  with the redeemer (D7). *(r4)*

## 7. Compatibility

- **Default unchanged.** JuLC builds produce byte-identical outputs to today: no new field in their descriptions or
  manifests, the same validator source (the holder method and the recorded check list do not change it).
- **The ABI** (ADR-0018 D12) is backend-independent; switching a contract's backend does not change its ABI, but it
  does change its script hash, policy id and addresses: it is a new deployment, as any script change is.
- **Diagnostics:** JSC1400–JSC1419 are reserved for the on-chain backend; r2 uses JSC1400 (feature not ported),
  JSC1401 (compiler missing, not configured, or wrong version), JSC1402 (`java:` import under `aiken`), JSC1403 (stdlib
  hash mismatch), JSC1404 (Aiken compile error or warning in generated code: a JOUST bug), JSC1405 (binding file
  missing, stale or unexpected). `docs/reference/jsc-2-diagnostics.md` gains the rows.
- **Versions:** compiler v1.1.23 and stdlib v3.0.0 in r2; moving either is a deliberate JOUST change that moves every
  Aiken-backed script hash, recorded in the release notes and the fixtures.

## 8. Milestones

Each milestone is one or more stacked PRs. **Common exit gates** (every milestone, for every contract it lists):
the contract builds under `aiken`; verdict equality and equal attack and vector counts on both scripts (D10); no
unexplained surviving mutant and no pending list (D10, r4); the raw-context differential and the static
allow-list (D10 rules 8, 9; r5); check-list set equality (I3); the static wire check (I1); no skipped Aiken leg under
`-Pjoust.aiken.required=true`; a DevKit run per feature family ported (*r25*: except M3's VOTE and PROPOSE handlers, which the runtime cannot submit on either backend, #255; until then the four-way leg and the raw-context fuzz cover them); the size and budget table on both backends;
I4–I9 for the contracts listed; the reviews the project requires.

The contract lists below are this ADR's; a milestone's first PR may move a contract to another milestone, earlier or later (r4), only with the
feature that forces it named in the PR, and every `examples/dsl` contract is assigned by M4.

- **M1. Foundations and the core language.** *Entry:* this ADR accepted (design). *Scope:* `julc-state-aiken`
  (support library for instances, `Ctx`, payouts, time, bytes, math (without `expMod`, D4), crypto, lists; vendored
  stdlib; runner; project assembly; hand-off and build record, D4–D6); `AikenEmitter` for the core language (Int,
  Bool, Bytes, Key, Hash, records, enums, `Option`, `List`, `match`, functions and recursion, `require`, checked inputs,
  the `std/bytes`, `std/math`, `std/crypto`, `std/list` and time bindings); the binding file and the recorded check
  list (D3a); `AikenValidatorGenerator` and the holder for init, actions, destroys (payouts), `only`/`after`/`before`,
  `received`/`balance`, views off-chain; the Gradle plugin option and the processor's last-round build;
  JSC1400–1405; `examples:dsl-aiken`; the Aiken leg in `FourWay`. *Contracts:* Counter2, Pledges, Vectors, Vault,
  Escrow, Oracle, Guards, Branches (StdMath moved out in r3: `expMod` is refused, D4). *Test-only contracts its gates
  rely on (r4):* `StdMathRest` (the rest of `std/math`), `Probe` (checks no listed contract reaches, for example
  `allocated` on a split).
- **M2. Values, effects, composition and the toolchain.** *Entry:* M1. *Scope:* `Value`, sends, mints, deposits,
  `receives`, params (`Config`), events, quorum, `authorized`, invariants, `reads`, inline `Map` (the canonical
  association list), `std/bits`, imported contracts (`import contract`, needed by deposits and `reads`); the output
  verifier by hash (D8); the toolchain's two phases (D6) and the Aiken leg in `FiveWayFuzzTest` with ill-typed vectors;
  cross-backend deposits and `reads`. *Contracts:* Crowdfund, StdBytes, Coins, Wards, Dex, Pot, Council, Ratio, Stash,
  StashReader, Tips, Tipper, Stall, Kiosk, Inbox, Treasury (r3: Shop moved to M4, D12).
- **M3. Objects, intents and purposes.** *Entry:* M2. *Scope:* owned objects (moves, admits), keyed objects, batched
  intents, purpose handlers (withdraw, certify, vote, propose), `stakeSelf`, migrate; cross-backend `Compose` and
  moves. *Contracts:* Bank, Market, Twin, Jar, Pool, Registry, Ferry, Vouch, Keys, Members, CounterV1,
  Guardrail, OwnedIntents, TallyV1, TallyV2, CounterV2, Mix, Mixed, RelayV1, RelayV2, TwinReader, Desk,
  StakedCounterV1, StakedCounterV2, StakedDesk, StakedQueue, StakedVault, Steward, Guild, Studio (r4: both use only
  M3 features), StakedMint (*r33*, #253: the one `stakeSelf` contract whose actions mint, so the staked arm of the
  state-address check runs; Coins and Dex pass the literal `False` there).
- **M4. Maps, libraries, npm and docs.** *Entry:* M3. *Scope:* `BigMap` (the map verifier by hash), `.jsc` libraries
  (`library` files, inlined into each importer: *r26*, D12), the npm path (D11) and `create-joust --onchain aiken`, the
  CLI, a reference page (`docs/reference/aiken-backend.md`: what is generated, how to audit it, the pins), the
  playground's refusal (Q5). *Contracts:* every remaining `examples/dsl` contract. *Exit, in addition:* refusals only
  for JSC1402 (Guarded, which imports a `java:` library), for `expMod` (StdMath; refused for its budget, D4)
  and for a measured size limit, each listed with its numbers;
  *(r28: the final list, from #262)* a contract with a `java:` import (JSC1402: Guarded); `std/math.expMod`
  (StdMath: Aiken v1.1.23 has no ExpModInteger builtin and a square-and-multiply loop exhausts the budget on
  StdMath's own call); the measured limits of the pinned compiler, each a JSC1400 naming the limit and the count:
  the transaction size limit (no examples/dsl contract is over it in the default build), measured on the hand-off
  exactly as the runtime measures it. *(r32, #262 C305/V1008)* A traced build over the limit attaches with JSC9015, as
  a JuLC script over the limit does: traced builds are for evaluation only, and every deployment path refuses an
  applied script over 15,000 bytes whatever built it (`StateContractHandle.scriptFor`). Coins, Mix, Mixed and Registry
  cross the limit only when traced. Then four shape limits, JOUST's bounds set well
  below what Aiken v1.1.23 measured (nesting 128, grouping parentheses 12, statements per function 250, `if`
  branches per function 200; the examples' peaks are 11, 4, 34 and 12, below half of each, pinned by a test); and
  a contract named `org` or whose qualified name prefixes `org.julclang.state.api.OnchainBinding` (the mark is
  written fully qualified with no import, D3a, so that every other name stays legal). Every other build JuLC
  accepts builds on Aiken: library names are fqcn-derived (D12), a declared type that collides with a generated
  name is renamed `X__` (titles only; I1 compares them through the same rule), validator modules sit under their
  package path, and a contract with an init and views but no action gets a spend handler that fails before reading
  anything, as JuLC's dispatch does;
  an npm project created with `--onchain aiken` builds, tests offline and runs on DevKit.

## 9. Verification

D10 lists the tests. The evidence is independent where it can be: the written semantics' vectors are hand-written; the
interpreters share nothing with either lowering but the IR; the JuLC validator is an independent implementation of the
same checks, and the recorded check list makes "the same checks" a tested set rather than a claim; the ledger (DevKit)
evaluates the Aiken script with its own evaluator and cost model. No value is derived from the Aiken code under test.
Passing tests are not a security argument on their own: each ported check's Aiken twin is reviewed against its JuLC
original, check by check, in the PR that ports it.

## 10. Open questions

- **Q1. Per-contract backend choice.** (a) build-wide only (r2); (b) a per-contract list in the build configuration;
  (c) a contract option in `.jsc`. Lean (a) now, (b) later if asked: the language stays backend-neutral either way, and
  the per-contract marker of D3a already makes (b) a build-configuration change.
- **Q2. Aiken transition programs.** (a) JuLC programs from the Java lowering (r2, D2); (b) Aiken programs with the
  engine's interface (feasible, F15), which restores "the engine runs the chain's code" at the cost of an
  `aiken export` per transition and a second program manifest variant. Lean (a), revisit after M4.
- **Q3. The support library as an Aiken package.** (a) copied into each generated project only (r2, hermetic); (b)
  also published (for example `bloxbean/joust-aiken`) for Aiken developers to depend on. Lean (a); (b) needs a release
  process and brings back the pinning problem.
- **Q4. Compiler and stdlib versions.** v1.1.23 with stdlib v3.0.0 (what the spike verified), or v1.1.24 with stdlib
  v4.0.0 (newest, F10). Lean v1.1.23/v3.0.0 for M1, then a deliberate bump.
- **Q5. Aiken builds in the browser.** No Wasm compiler is published (F12). Lean: refused in pages and the playground
  in r2; revisit if the Aiken project publishes one.
- **Q6. `java:` libraries under `aiken`.** (a) refused (r2, D8); (b) an Aiken twin per library, certified like the
  Java one. Lean (a).
- **Q7. Compiler digests.** (a) record only (r2, §2); (b) pin known per-platform digests of the pinned release. Lean
  (a): the reproducibility check against recorded hashes already catches a different compiler's output.

## 11. Related findings (out of scope)

- JuLC finds validators by simple name (bloxbean/julc#326, CLAUDE.md); under `aiken` the same resource-name rule holds
  (D6), so nothing new, but the Aiken validator names follow the same scheme.
- The Aiken project's `aiken.lock` records no content hash (spike §6.1); D5 avoids depending on it.

## Revision history

- **r1** (2026-12-20): initial proposal, after the spike (`spike/aiken-counter` at `7c11a078`).
- **r2** (2026-12-20; responds to the review of `c5bacf04`): F1 → D6 rewritten: order of products, the processor builds
  the script in its last round and writes through the `Filer`, declared compile inputs, IDE behaviour, the toolchain's
  two phases (`attachScripts`) with a parity test; the description's field holds the backend only. F2 → new D3a
  (marker + binding file with the binding's hash, schema, checks against `TransitionIR`), D3 gives the validator-owned
  wire types to `AikenValidatorGenerator` and defines the holder; I1 gains the static blueprint check. F3 → D3a's
  recorded check list consumed as a set and the component classification; D9's two allow-lists; D10's verdict
  equality and no-surviving-mutant rule; I3 restated. F4 → D3 reads the inline datum explicitly; I2 restated
  (verdict equality on well-typed data, "Aiken accepts ⇒ JuLC accepts" on arbitrary data); ill-typed fuzz vectors;
  D7 notes the entry-check cost. F5 → D5: `--deny`, JSC1404 via a pseudo-terminal or a named directory and command, the
  compiler's SHA-256 recorded (§2, Q7). F6 → the build record moved to `META-INF/joust/onchain/`; the hand-off file is
  JuLC's schema with `PARAMS`; I5's test covers params. F7 → D10 names the source: `examples:dsl-aiken` for `FourWay`,
  the toolchain's two phases (now M2) for `FiveWayFuzzTest`. F8 → D10's `-Pjoust.aiken.required` with a counted-legs
  assertion in CI and the release workflow. F9 → §8's common exit gates and named contract lists. F10 → check-name
  traces (D4, I8), cross-backend composition (D8, D10), the `compiler` field written and checked (D5). Also new: F17,
  F18; F10 (the fact) notes the missing `ExpModInteger`; JSC1405.
- **r3** (2026-12-20; after the M1 and M2 implementation reviews, PRs #227–#238): D10 defines "surviving" as
  unexplained: listed equivalents need a written reason and independent confirmation, and pending lists are never an
  exit state. New D12 records the implementation decisions: the optimiser's cancellation and the per-leaf kind checks;
  the entry check of params and read states; the refuse-more classes and the I8 exception; Value without builtins and
  the canonical-only unchecked helpers; structural, fail-closed binding verification; milestone list moves; #237/#239.
- **r4** (2026-12-20; responds to the review of `e32eb17d`): F19 → D12: certificates through JOUST's own `TxCert` with
  Option deposit/refund, the class withdrawn, F31. F20 → the sign checks restored (I2 and §2 unchanged); negative
  quantities and unsorted values withdrawn. F21, F22 → D10 rules 1–7 (kill per kind, trace and boundary kills, groups,
  LEDGER/BUILTIN/DEAD exemptions, exact entries, stale entries fail, `--milestone-exit`, independence); §8's gate
  reworded. F23 → each refuse-more class has its own reason; class 1 uses the emitter's full list; class 2 cites
  ADR-0018 D5 and JSC0741 and includes D10's typed decode; Approvals withdrawn (reachable; `approves` now reads lazily
  like JuLC). F24 → I8 scoped to well-typed data and pointed at D12; the exceptions listed. F25 → the unchecked
  precondition as the code states it, the standing call-site rule. F26 → D4's `expMod` clause is the refusal with the
  budget reason; M1 scope; §6; `StdMathRest` and `Probe` named; §8 allows moves either way. F27 → D12 scoped to M1/M2,
  M3 entries marked provisional. F28 → TwinReader's reason; D9's import rule; issues described; F29–F30 facts. New:
  D12's "equal on any data" rules (kind checks and `null_list`, by-key value reads, no early exit, last-match own input,
  tag dispatch, lazy and eager positions) from the M1 follow-ups and #238 r5/r6; F32; Guild and Studio in M3; #241.
- **r5** (2026-12-20; responds to the review of `cef603bf`): F33 → D10 rule 3 (a group kill counts only on a vector
  every lone member still refuses; trace/boundary-only kinds need such a group), rule 4 (DEAD only by construction of
  the generator or library, on every contract; contract-masked checks need a test-only contract or the verified pair;
  "where such a mutant exists" replaced; new REDECODE). F34 → D10 rules 8 (raw-context differential) and 9 (static
  deny-list), the equivalent definition amended, I2's "Checked by", §8's gate, §2's margin sentence. F35 → class 4
  withdrawn; "Open at r5" list; "settled" reworded. F36 → `#state:`, `#old:`, the extra class-2 states, certificates and
  the M3 eager positions marked provisional; the governance-type sentence narrowed. F37 → M4's `expMod` reason; rule 5
  (no surviving mutant; a killed exemption is stale); rule 6 names the CI step; §6 cites `8c29c1d1`; "every lookup";
  the `[]` rule stated on the value.
- **r6** (2026-12-20; responds to the review of `5f9f689f`): F38 → D10 rule 3 confirms each group member separately
  (the mutant removing all members but *m* still refuses; the full group accepts), groups span one contract; required
  for DEAD entries and trace/boundary-only kinds. F39 → rule 8 covers every list or map a helper reads (votes,
  proposals, datums map named; coverage reported); rule 9 inverted to an allow-list of stdlib readers. F40 → mutation
  includes rule 8's contexts; LEDGER excludes any-data checks; REDECODE's vector stated; the contract-masked rule moved
  next to DEAD; the eager wording restored; closing conditions on the open list.
- **r6a** (2026-12-20; P3 wording from the approving review of `00690eda`, F41): DEAD's single exception stated
  once; rule 9 named the static allow-list everywhere and scoped by module; rule 8 covers generated code too; D12's
  pointer to "Open at r5/r6".
- **r6b** (2026-12-20; from #243's r2 review, R9): the provisional `#state:` I8 exception withdrawn; own states rest on
  the validator's typed decode (class 2), pinned by a structural test.
- **r7** (2026-12-20; from the M1 review, Codex D7/D9): D5's trace level: every build `-t compact`, keys kept in the
  deployable build as in JuLC, check names only with `-Pjoust.traces`; I8 covers both builds; the spend-boundary order
  exception added to D12's I8 list.
  Also (r7): the crossed class-2 case (ill-typed own state on a transaction JuLC refuses later) listed among the I8
  exceptions.
- **r8** (2026-12-20; from #238's r8 review, C25/C26): the crossed I8 exception covers classes 1 and 2 (params, read
  states, own states), each pinned with a control; the alternative (a traced decode at every primitive leaf) cost
  script size on contracts near the 15,000-byte bound for no verdict difference.
- **r9** (2026-12-20; from #242's r4 review, C26/C27): D3a's mark is a source-retained annotation, not a Javadoc
  marker; every public generation entry point refuses an annotated contract under JuLC.
- **r10** (2026-12-21; from #230's round-6 review, D22–D28): D3a's guarantee is layered: a load-side pin of the
  script hash (primary), direct-mark selection from source only, and resolved-reference refusal at compile time.
- **r11** (2026-12-21; from #230's round-7 review, D29–D37): the compile-side layer is scoped. It runs after ANALYZE,
  only in compilations with a marked type, and leaves compiled dependencies to JuLC (bloxbean/julc#411). Every path
  that serves a contract script goes through the load-side pin.
- **r12** (2026-12-21; from #244's r3 reviews, V105, C19, C24): class 4 names its positions; class 5 covers any
  malformed purpose-handler params field; crossed class-4 cases join the I8 list. `#old:` is kept, pinned through an
  emitted migrate (V107).
- **r13** (2026-12-21; from #230's final re-check, D40, D48–D51): D6's description carries the unapplied script hash
  and is written after the build; every consumer that pairs a description with a separately resolved script checks
  it. I8 gains the spread-list exception on its JVM leg until #231.
- **r14** (2026-12-21; from #234's re-check, V208): a DEAD kind still needs every instance confirmed, with the masking
  check named.
- **r15** (2026-12-21; from #244's r4 reviews, V111, C41): the `#old:` I8 entry withdrawn (the observed difference is a
  crossed class-2 case on a migrate's prior state, now named there and pinned); class 4 covers each vote of this
  voter's entries. `adopt: paramsQuorum_<i>` is not an exception: the quorum check reads every key JuLC reads (C41).
- **r16** (2026-12-21; from #238's C41 port): the `create: paramsQuorum_<i>` I8 case withdrawn (40 rows equal in both
  builds).
- **r17** (2026-12-21; from #238's final pass, C46): crossed class-3 cases join the I8 list, pinned.
- **r18** (2026-12-21; from #244 r5): the crossed prior-state case names JuLC's key generally (`#old:` or `adopt: shapeOk`).
- **r19** (2026-12-21; from #238's Fable final pass, V300): the crossed class-3 entry names any later JuLC key, an arm
  check such as `<Action>: ctxOk` as well as transition keys.
- **r20** (2026-12-21; from #244 Fable r5, V114): the crossed prior-state case names whichever key JuLC raises
  (`#old:`, any adopt check, a `require` message), not two named keys.
- **r21** (2026-12-21; from #245 Codex r1, C84): a LEDGER or BUILTIN exemption relieves rule 3 only where the
  masking failure is the ledger's or a builtin's; a generated or library check that masks the condition makes a group.
- **r22** (2026-12-21; from #245 Codex r1, C85): I8's JVM-key clause applies when JuLC's validator refuses at a
  `require`; a refusal before any `require` is compared Aiken against JuLC, trace list for trace list.
- **r23** (2026-12-21; from #245 Codex r1, C83): a REDECODE check that cannot raise its key on any input becomes an
  individually named equivalent with a proof and an untraced both-refuse vector, in place of a citation.
- **r24** (2026-12-21; M4a design): D11's npm path runs a Node-only Aiken toolchain image in an optional package; the
  browser image stays Aiken-free; the compiler runs in the CLI between the phases; the playground refuses `aiken`.
- **r25** (2026-12-21; from #253 Fable r1, V603): the DevKit gate's exception for M3's VOTE and PROPOSE handlers (#255).
- **r26** (2026-12-22; from the M4b branch): D12 gains two M4 entries. BigMap claims are read lazily, as JuLC reads
  them, with the one narrow I1 exception for `MerkleMap`'s reads and writes items and its tests. `.jsc` libraries are
  inlined into each importer rather than emitted as modules, with library hashes in the binding and the build record.
  M4's scope line is updated to match.
- **r27** (2026-12-22; Fable's r26 review, F42–F47, all P3): the BigMap entry names its gates (rule 8 inside
  `MapClaims`, rule 9 over `bigmap`) and the entry-encoding pin; the library entry states which libraries are listed
  (transitive, dependency first), where a refusal is placed, the fqcn-derived names (no Aiken-only clash refusal), and
  the contiguous, hash-headed blocks; cross-references from I1, D10's wire check, rule 9 and the build record; the
  status line.
- **r28** (2026-12-22; from #262): M4's exit lists the final refusals with their numbers: `java:` imports, `expMod`,
  the measured size and shape limits of the pinned compiler, and the `org`/mark-prefix name; every other build JuLC
  accepts builds on Aiken (the name-collision, same-simple-name and init-only cases are built, not refused).
- **r29** (2026-12-22; Fable's final pass on #244): the seven M3 provisional D12 entries are confirmed, none
  withdrawn; the governance-type check is recorded; the unpinned class-4 index sub-position is noted (#263), along with
  the fallback branches that do not decode it.
- **r30** (2026-12-22; rule 8 over M3 on #253): D12 class 2 gains two exact positions, a creation's instance state
  and an intent on the batch, with the write-side checks that justify each. Rule 8 over M3 then gives 54,312 edits,
  0 accepted by Aiken alone, and 131 refused only by Aiken, all classified.
- **r31** (2026-12-22; Fable's review of r29–r30, F48–F53): F48 narrows the creation position to arms that read the
  instance, and to the instance the redeemer names; F49 narrows the intent position to intents of the batched instance;
  F50 gives the creation reason as an induction over the writers, Adopt included, with the migrate exclusion as a
  dependency; F51 states the intent position's condition; F53 names the handlers that decode the script-info index;
  F52, the evidence, is pushed with #245 r4 and #253's next round.
- **r32** (2026-12-22; #262 r2, C305/C307, V1005/V1008): I8's crossed cases of classes 1 and 2 name the spent own
  state under an undeclared constructor (Armory, Shop; asserted exactly); M4's size-limit line says a traced build
  over the limit warns (JSC9015) and deployment refuses it on every path.
- **r33** (2026-12-23; #253 r4): M3's contract list adds StakedMint, a `stakeSelf` contract with minting actions.
- **r34** (2026-12-23; #253 r5, Codex C195/C197/C199, Fable V616): rule 8 requires edited pairs to be structural
  translations, sets aside the hash-order-dependent edits as a pinned, one-way unpaired set, compares traces on
  accepted pairs, and gates coverage per arm. D12 class 2 states how the own state and a Holding are matched, with
  the edit carried into the continuing output.
- **r35** (2026-12-25; Fable's review of r33–r34, F54–F60; #245 r7–r8; #253 r5–r7; #262): rule 8 defines its bases (every
  jointly accepted context; one per arm in mutation runs), the renaming (domain, one-to-one), non-vacuity and the
  changed-place comparison, the map forms, orientation, and how an unpaired difference may end (only by a harness fix
  or an ADR revision). The unpaired pin is by identity and digest, its traces are compared, and excluding an arm needs
  a review. D12 class 2's matching is worded to F59, and class 4's crossed case covers Unit purpose arms. I8 compares
  traces on accepted ill-typed pairs. The M4 crossed counts are restated: 35 traced edits on seven arms, and 58 evaluations over 29 arms per build. Class 4's crossed case admits the handler's own `require` keys (provisional). A move's spent Holding
  is class 2's Holding state. Off-ledger bases are defined: compared on verdicts only, refusals pinned and never
  admitted, mint proofs gated, and the same rule in the processor gate. Class 1/2 positions are payload-only: on the exact
  singleton instance token for reads, and on the arm's own token kind for the spent input. A context on which the
  renaming is not one-to-one is no base (pinned). The processor's gate pairs evaluations by recorded build identity.
- **r36** (2026-12-25; Fable's review of r35, F61–F65 and F54's remainder): off-ledger is decided on every evaluated
  context in both builds, with a closed list of reasons (the unmintable name decided structurally, the datum-hash
  case and its sub-cases). Off-ledger contexts compare traces where both accept, their pins are the scoped
  exception named in D12 and I8, and reviewing a pin row has a stated check. The class 1 and 2 positions have a
  single definition, in D12 class 2's matching paragraph, listed per arm kind with the admitted place sets.
  Non-injective contexts are evaluated per build, as in the unpaired set. Negative-quantity contexts are no base,
  and the mutation base is a ledger base. The processor gate's wording is tightened, and the pairing orientation
  and self-test are stated. Class 4's handler-key crossed case is confirmed (F65) and no longer provisional.
- **r37** (2026-12-25; Fable's review of r36, F66–F69): the own state's and a Holding's position needs the edit set
  in the datum argument too, as the ledger builds it. An input-only edit is off-ledger by reason (c). Non-injective
  contexts follow the full verdict rule. Rule 8 admits no redeemer or arriving-object position. The read-state,
  migrate-prior and shared-state matches follow the code's selections. Class 1's params trace form follows the
  emitted decode, not the build (#253 r8 C345).
