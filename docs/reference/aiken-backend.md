# The Aiken on-chain backend: reference

ADR-0026. With the Aiken backend, a `.jsc` contract's validator is generated as Aiken and compiled by the pinned
Aiken compiler instead of JuLC. This page lists what the backend generates, how to audit a build, what it refuses,
its size bounds, and how to turn it on in each build path. The guide is
`www/src/content/docs/languages/aiken-backend.mdx`. The code named here is the authority. Every claim names where it
is implemented or tested.

## What is generated

Only `.jsc` contracts use this backend. Hand-written Java `@StateContract`s keep JuLC's validator.

| Step | Output | Where |
|---|---|---|
| Lowering (`JscV2.lowerAiken`) | Each contract's Java (the same as under JuLC, plus the mark below), its Aiken modules `types.ak` and `transitions.ak`, and a binding file `bindings/<package>.<Contract>.aiken.json` (schema `joust.aiken.binding/2`, or `/3` for a contract that uses an M3 feature: owned or keyed types, a purpose handler, a migration, a batched action, stakeSelf) that maps each `.jsc` name to Aiken and holds each module's SHA-256 | Gradle writes them under `build/generated/aiken/` (`generateJsc --onchain aiken --aiken-out`). The toolchain and npm keep them in memory |
| The mark | `@org.julclang.state.api.OnchainBinding(backend = "aiken", sha256 = "<SHA-256 of the binding file>")` on the generated contract class. It is the only thing that selects the backend (`OnchainBindings`, `AikenContracts.verifyBinding`) | the generated Java (npm: `build/joust/generated/`) |
| Generation (`AikenContracts.generate`) | The holder, client and description, as under JuLC. The Aiken validator is generated from the State IR (`AikenValidatorGenerator`), and the modules are checked against the binding (`AikenContracts.checkModule`) | in memory |
| The project (`AikenProject`) | `aiken.toml`, `aiken.lock`, the vendored stdlib (aiken-lang/stdlib v3.0.0) under `build/packages/aiken-lang-stdlib/`, the support library `lib/joust/`, the contracts' modules under `lib/<package path>/<contract>/`, and each validator at `validators/<package path>/<contract>/script.ak` (`Binding.validatorModule`: derived from the qualified name, so two contracts of one name in two packages build side by side) | a fresh `project-<random>` directory, kept (see below) |
| Compile | `aiken build -D -t <level>` (`AikenCompiler.buildSnapshot`; `js/joust/src/aiken.js` `compileProject`). `-D` turns warnings into errors. JOUST builds use `compact`, traced or not (`Built.traceLevel`, `BuildRecord`): a traced build's validator also names its checks, which gives it another hash | `plutus.json` in the project |
| Attach (`AikenContracts.attach`, `AikenToolchain.attachScripts`) | The scripts, after the wire check (`AikenWireCheck`, which compares each validator's blueprint types with the State IR). Also the script hand-off files, a build record per contract, the pin `<Holder>Aiken.SCRIPT_HASH`, the final description with `x-joust.onchain = {"backend": "aiken", "scriptHash": "<hash of the unapplied script>"}`, and the ADR-0020 manifest over each attached script | jar resources (Gradle), `Attached.resources()` (toolchain), the outputs of `joust build` (npm) |

The holder is the generated validator class, so the pin is `<Contract>ValidatorAiken.SCRIPT_HASH`
(`AikenContracts.Prepared`, the pin source it writes).

The build record is `META-INF/joust/onchain/<package>.<Contract>.json` (`BuildRecord`):

```json
{"backend": "aiken", "compiler": {"version": "v1.1.23+…", "sha256": "…"}, "stdlib": {"version": "v3.0.0", "treeHash": "…"},
 "supportLibrary": {"joustVersion": "…", "treeHash": "…"}, "traceLevel": "compact", "scriptHash": "…"}
```

A contract that imports `.jsc` libraries (M4) also has `"libraries": {"<package>.<Library>": {"source": "fees.jsc",
"sha256": "…"}}`, with the SHA-256 of each library file as written. Only those contracts have the entry. It lists every
library the contract imports, directly or through other libraries, dependency-first: every library whose code or types
are written into its modules. A library that an imported contract (`import contract`) uses is not listed. The importer's
modules hold none of that library's text, only the imported contract's types. Those types cannot use a library's type:
the checker refuses that on both backends (JSC0746).

A library has no Aiken modules or binding of its own. Its records and enums go into each importer's `types.ak` under
their own names. A build's types share one namespace, so they never meet the importer's types. Its fns go into the
importer's `transitions.ak`, marked with the library's file (`AikenEmitter`), under a name derived from the library's
fqcn: `lib__`, the fqcn with each dot written `_` and each capital `_` plus its lower case, `__`, and the fn's name
(`lib__org_julclang_state_examples_dsl__fees__fee`, `AikenNames.libraryFn`). No name of the importer has that form. So a
library fn named like one of the importer's methods builds, as it does on JuLC (`AikenLibraryNameClashFourWayTest`). The importer's binding names each library file with its SHA-256 (`"libraries"`). So editing a library
changes the binding, the importer's `@OnchainBinding` mark, the manifest's hash of its Java, and its build record
(`AikenToolchainPhasesTest`). A refusal inside a library is reported at the importer's import of that library, and names
the library's own position.

A type, enum or variant keeps its `.jsc` name in Aiken, unless the generated Aiken uses that name itself (a prelude or
stdlib type such as `Ordering` or `Input`, the support library's `Payout`, the validator's wire types:
`AikenNames.RESERVED_TYPES`, which is `AikenDeclarations.RESERVED`). The processor's set is derived from the validator's unqualified imports (`AikenDeclarations.IMPORTS`), every library type's Aiken name, and a base list (the prelude, the stdlib types reached through another type such as `VerificationKeyHash` and `PaymentCredential`, and the wire types). `AikenReservedTypesTest` holds the dsl's copy to it. Such a name is written with `__` (`Ordering__`, its variant `Less__`), and so is its
helpers' name fragment (`eq__ordering__`). No declared name has an underscore (JSC0206), and no generated name with one
ends in it, so the renamed name is no other's. Only the name changes: Aiken encodes a constructor by its index and
fields, so the data is the same. The processor's I1 check derives the same name (`AikenBindingReader.ownTypeName`; its
set is the dsl's, `AikenReservedTypesTest`). Contract and library types are treated alike
(`AikenReservedTypeNamesFourWayTest`). A declared type named like one of the contract's generated redeemer constructors
(`Call<Variant>` for an action or destroy, `Init<Variant>` for an owned init: a type `CallBump` beside an action `bump`)
is renamed the same way (`CallBump__`), by a set the dsl (`AikenNames.generatedCtors`) and the processor
(`AikenBindingReader.generatedCtors`) derive alike (`AikenDslCorpusTest` compares them for every example;
`AikenGeneratedCtorNamesFourWayTest`).

A contract with an init and views but no action or destroy has no `Calls`, and JuLC's validator has no SPEND entrypoint:
JuLC's dispatch fails every spend at the purpose tag, untraced, before it reads anything. The Aiken validator's spend
handler does the same (`spend(_datum: Option<State>, _redeemer: Data, …) { fail }`). Its datum argument keeps the state's
type, uncast, so the state is in the blueprint and the wire check walks it against the description's `x-joust.state`
(`AikenActionlessFourWayTest`, which also reads such a contract from another).

A `BigMap` (M4) is `joust/bigmap`'s `MerkleMap`, the datum's `root`, `reads` and `writes`. The reads and writes are
kept as undecoded `List<Data>` and read lazily, as JuLC reads them. The validator reads the map verifier's claims from
its Rewarding redeemer, by the verifier's hash (ADR-0026 D8). The wire check allows `Data` there and nowhere else
(`AikenWireCheck.MERKLE_MAP`, `AikenWireCheckMerkleMapTest`), apart from the spend redeemer of a contract without
actions or destroys, above.

The npm build writes it as the contract's `built.onchain` entry in `contracts.json`, and as `contracts.<key>.onchain`
in `joust.lock.json` (`build.js` `onchainRecord`). The npm build refuses a record whose `scriptHash` differs from the
description's.

## How to audit a build

1. **The kept Aiken project.** It is the exact tree that was compiled. Rebuild it with `aiken build -D -t compact` and
   compare the `plutus.json`.
   - Gradle: `build/aiken/project-<random>/` (`-Ajoust.aiken.work`; the plugin empties `build/aiken` before each build).
   - npm: `.joust/aiken/project-<random>/` (`aiken.js` `PROJECTS_DIR`). After a successful build only the last project
     is kept (`pruneProjects`). A failed compile keeps its project and names it in the error.
   - JVM toolchain: the `parent` passed to `AikenToolchain.compileAndAttach`.
2. **The binding's SHA-256.** The mark's `sha256` is the digest of the binding file. The processor (and the
   toolchain's generator) refuse a binding with another digest, a binding for another contract, and a module that is
   not the one the binding hashes (JSC1405, `AikenContracts.verifyBinding`, `checkVerified`, `checkModules`).
3. **The pin, `<Contract>ValidatorAiken.SCRIPT_HASH`.** The runtime loads an Aiken contract's script only when the pin
   comes from the validator class's own location and names the hash of the script it read (`StateContractHandle`).
4. **A `.jsc` library's code (M4).** A library has no module of its own: each importer's `types.ak` and `transitions.ak`
   hold it as one block, from `// ---- begin .jsc library <package>.<Library> (<file>, sha256 <hex>): its …` to
   `// ---- end .jsc library <package>.<Library> ----` (`AikenEmitter.libraryHeader`). The SHA-256 is the library file's,
   as the importer's binding and build record list it. To check that two contracts carry the same library code, cut the
   two blocks out of each importer's modules and compare them: the block's text does not depend on the importer (its
   temporaries are numbered from the block's start, its fns' names come from the library's fqcn, and its locals keep
   their names whatever the importer declares, since a library's body calls no function of the importer). Each declaration in the block is marked with
   the library's file and line (`/// fees.jsc:16:1`). A refusal in a library is reported at the importer's import of
   that library, or of the library that brings it in, with the library's own file and position.
5. **The description's `x-joust.onchain.scriptHash`.** It is the hash of the **unapplied** script, so for a
   parameterized contract it is neither the policy id nor an address.
6. **The pairing check.** Every consumer that pairs a description with a script it read separately refuses a missing or
   malformed hash, another build's hash, and a backend that differs from the client's:
   - on the JVM, `ScriptPairing` (julc-state-runtime): `DescribedContract`, the prepare service's `ServedContract`, the
     dev host's `Contracts`, and the Wasm engine's `EngineSession`;
   - in JavaScript, `checkScriptPairing` (`@julclang/state-client`, `onchain.js`): the playground's snapshot and
     anchors (`playground/check.js`), and `joust dev` and the Vite plugin (`js/joust/src/pairing.js` `checkOutputs`).
     Issue #248.

   `checkOutputs` checks one snapshot of the output directory's top-level files. `joust dev` runs it on each build
   before deploying it and again on the snapshot it activates and serves; `vite build` runs it once per build; Vite on
   its own (without `joust dev`) runs it on the snapshot it serves until the output directory changes. Standalone
   `joust deploy` does not run it: it deploys `contracts.json` as it finds it, and the pages that use the deployment
   check the deployment then. `checkOutputs` requires the following (#254 C144, C158–C160, C163, C172–C175):
   - no two files are one name as the artifact writer sees them (case, Unicode normalisation), and each output is read
     by the one name the check resolved;
   - each contract's `<Name>.json`, `<Name>.plutus`, `<Name>.js` and `<Name>.d.ts` are the bundle's description,
     script and generated client (the client is regenerated and compared byte for byte);
   - every validator has its `.plutus`, and there are no orphans;
   - an entry with transition programs has a program manifest, and the manifest passes the runtime's rules
     (`ProgramManifest`, mirrored in `js/joust/src/manifest.js`): its form, contract, compiler, script, description
     (canonical JSON), substitutions, and each program's hash and argument layout. The JuLC version is checked only by
     the engine that evaluates the programs, since a build cannot know which engine that will be. The mirror reads the
     manifest as `contracts.json` parses it, so it does not see what JSON parsing erases (a duplicate member, `2.0` for
     `2`). Neither does the engine: the runtime (`js/joust-runtime/src/service.js`) serialises a parsed manifest again
     before the engine checks it. Those spellings are a known gap (#259);
   - `joust.lock.json` names the same contracts, each contract's script hash (none for one with `@Params`), the same
     build records and validators, and exactly the flat outputs, each with its bytes;
   - the active `deployments.<network>.json` is the selected network's, and each of its records is of a contract of
     this build: by its script digest whenever the record names one (required with `@Params`), and by its policy for a
     contract without `@Params`, each checked on its own. Otherwise the check refuses and says to redeploy; superseded
     records are kept as history.

   A page reaches the build's outputs only through that snapshot:
   - `joust dev` serves `/joust/` from the snapshot, plus canonical `generated/` paths with no link in them and other
     networks' deployment records;
   - its page route never serves the output directory;
   - the Vite plugin turns each import of an output into a module from the snapshot: a client (`.js`) or a JSON output;
     importing any other output is refused. A JSON output's module has a default export only, with no named exports
     for its top-level keys (C188): write `import description from '…/Counter.json'; const { preamble } = description;`
     where a page had `import { preamble } from '…/Counter.json'`. Under the dev server each activation is a new generation: the modules of
     the last one are dropped and the page reloads. Every module made from the snapshot (clients and JSON modules alike)
     and the network module carry their generation. Each module is made at load, from one snapshot: its content and
     its generation stamp come from that snapshot together, also when a request is still in flight across an
     activation (a JSON output's module is the plugin's, under an id Vite's JSON plugin does not take). A page whose
     modules came from two generations stops with a reload message instead of pairing them. Under `joust dev` the network module fetches the bundle of its generation (another
     is answered 409); under Vite on its own it is built from the same checked snapshot as the clients, and Vite serves
     the engine it names (`/@joust/engine/`). The dev server registers its snapshot by the output directory's real path
     (the real path of its nearest existing ancestor while it does not exist yet), so a project config that names the
     project by another path finds it, also after a first build that failed;
   - Vite's `server.fs.deny` covers the output directory by its path and by its real path, and a `publicDir` that
     overlaps it by either is refused. Both use the same real path as the registry (that of the nearest existing
     ancestor), so they hold when the directory appears only after a first build that failed. `joust dev` refuses a
     project's Vite config that does not use the JOUST plugin.

   What the dev snapshot does not defend against. The project's own files are trusted (ADR-0026), so these are
   limitations, not checks:
   - a link the developer makes inside the project to the output directory, under another name: Vite serves it as a
     page file (#254 C168);
   - a page's own asset URL into the output directory (`new URL('../build/joust/Counter.plutus', import.meta.url)`):
     Vite's asset pipeline reads the file as it is, outside the snapshot, and worker builds have no JOUST plugin. Pages
     import outputs as modules (#254 C169);
   - a regular file put under `generated/` by hand after activation, and a change to another network's deployment record:
     `joust dev` serves both from the directory as they are. Only the build writes `generated/` (#254 C170);
   - on Windows, processes the compiler started after the engine host has exited: they are no longer in its process
     tree, so `taskkill /T` cannot find them, and nothing ties them to the build (a Job Object would; #254 C165). A
     `taskkill` that fails is reported.
6. **The build record.** It names the compiler binary's SHA-256, the stdlib's and the support library's tree hashes,
   the trace level and the script hash. The compiler's SHA-256 is recorded, not pinned: the binary differs per
   platform. The version is pinned.

## What each build checks around the compiler

The JVM build (`AikenBuild.compile`) and the npm build (`AikenEngine.attach`) run the same checks, from
`ProjectChecks` and `AikenContracts.compiled`/`finish`, over a map of the project's files:

| Check | Refusal |
|---|---|
| The compiler reports `aiken v1.1.23` or `aiken v1.1.23+<commit>`, from `--version` exiting 0 (`AikenVersion.check`; npm: also before the build, `aiken.js` `checkVersion`) | JSC1401 |
| The tree the compiler was given, and the tree after the compile, are the project assembled: every source, nothing added (`treeHashOf`) | JSC1404 "is not the one assembled" |
| The vendored stdlib is present and matches its pinned tree hash, before and after the compile (`ProjectChecks.before`/`after`) | JSC1403 |
| The support library `lib/joust/` did not change during the compile | JSC1404 |
| The blueprint parses (`BlueprintSnapshot.of`) and was written by the pinned compiler | JSC1404 "is malformed", JSC1401 "was written by Aiken …" |
| The blueprint is for Plutus v3 (`preamble.plutusVersion`) | JSC1404 "is for Plutus …" |
| The blueprint was compiled from this project: its `preamble.version` is the project's version, `0.0.0+<tree hash>`, which JOUST writes into `aiken.toml` (`AikenProject.version`). The tree hash covers the project's files and its `aiken.toml`, rendered with a placeholder version (so the project's name is included); and the blueprint's `preamble.title` must be the project's name | JSC1404 "it is another project's", "names the project …" |
| The build record's trace level is the one phase one asked for (`finish`, `attachScripts`). This is all that is checked: neither the blueprint nor any other compiler output records the level a project was compiled at, so a caller that compiles at another level than it reports cannot be caught. The build commands the level (`aiken build -D -t <level>`) and records it; an audit that recompiles the kept project at the recorded level and gets other script hashes shows the difference | JSC1404 |
| The compiler's SHA-256, which goes into the build record, is 64 lower-case hex digits | JSC1404 |

On npm the compiler runs in Node (`aiken.js` `compileProject`), and the engine never runs a process. The run is
offline: every proxy variable points at a closed port, and `NO_COLOR` is set. It runs in an owner-only directory
whose sources (`lib/`, `validators/`) are read-only during the compile. The engine checks what the run reports, and each phase-one handle
is used once (`AikenEngine`). Handles are random. `joust.aikenAttach` takes the report as JSON text and reads and spends the
handle before it decodes anything else, so a report that cannot be decoded spends its handle (#254 C149, C162).

`joust build` owns the compiler's processes (#254 C154, C155, C164):
- each Aiken build runs in an engine host of its own, which leads a process group; every process the build starts (the
  version check, the compiler, and anything those start) stays in it. Builds that share a project parent
  (`.joust/aiken`) run one at a time, since a build that succeeds prunes the other working projects there (#254 C180).
  The queue is keyed by the parent's real path (that of its nearest existing ancestor before it exists), so every
  spelling of one parent shares it (C186). Builds in separate `joust` processes are not coordinated;
- when the build settles (it succeeded, failed or expired: `JOUST_ENGINE_TIMEOUT_S`), or `joust` exits or is
  interrupted, the whole group is killed, so nothing the compiler started outlives its build, also a process left by a
  compiler that exited first. Nothing depends on a process being reported first. On Windows the host's process tree is
  killed (`taskkill /T`; see the limitations above);
- a failed compile is not run again under a pseudo-terminal. The error shows what the compiler printed, without
  escapes, and gives the command that shows its full diagnostics in a terminal. `AikenEngineTest` and `aiken-in-node.mjs` (`toolchainAikenWasmTest`) show that each
tampered report is refused with these codes.

## Refusals

Codes JSC1400–JSC1419 are reserved for the backend (`AikenException`).

| Code | When |
|---|---|
| JSC1400 | A feature outside the supported subset (`AikenGate`; the message names it and the milestone that adds it). Also `std/math`'s `expMod`, which Aiken v1.1.23 has no builtin for (`AikenGate.NOT_PORTABLE`), a generated program past the shape limits below (each a measured Aiken v1.1.23 limit; the message names it), or a contract whose qualified name would shadow the fully qualified `@OnchainBinding` mark (`org`, or a prefix of `org.julclang.state.api.OnchainBinding`; `AikenGate.markable`) |
| JSC1401 | No compiler, or not v1.1.23, or `--version` failed (`AikenCompiler`, `AikenVersion`; npm: `aiken.js` `locateAiken`, and also a missing `@julclang/joust-aiken` engine or one at another version, `locateEngine`). Also: `joust.onchain=aiken` given to the base toolchain or its Wasm engine (`Toolchain.build`: "never in a page or the Wasm engine", Q5), and a `joust.onchain` other than `julc` or `aiken` |
| JSC1402 | A `java:` import, or a call of one: a Java body has no Aiken twin (`AikenGate`) |
| JSC1403 | The vendored stdlib does not match its pinned tree hash |
| JSC1404 | `aiken build` failed or warned under `-D` (a JOUST bug: report it with the kept project). Also a malformed blueprint, a changed project, support library or trace level, or an unchecked failure while attaching, pinning, describing or writing the manifest (`AikenToolchain.attachScripts`, issue #250 V402). On npm also an unknown or spent phase-one handle |
| JSC1405 | The generated Java and its binding disagree: a missing, stale or foreign binding, a misplaced or malformed `@OnchainBinding`, or a class compiled by JuLC that uses a marked contract. The base toolchain and its Wasm engine also refuse any `.java` file marked `@OnchainBinding`, whatever `joust.onchain` is (`Toolchain`, issue #250 V400) |

The backend never falls back to JuLC (ADR-0026 I7). A contract it refuses is not built at all.

Pages, page workers and `joust playground` never build with Aiken (Q5):

- the runtime engine has no Aiken code;
- the base toolchain engine refuses `joust.onchain=aiken` with JSC1401;
- `joust playground` refuses an npm project with `"onchain": "aiken"` before anything runs (`config.js`
  `playgroundRefusal`), and `joust dev` mounts no playground for one. In a Gradle project, `joust playground` still runs
  the Gradle-built snapshot, Aiken contracts included: it builds nothing, and checks each Aiken description against its
  script (`playground/gradle.js`).

## Size bounds

The limits on generated Aiken (`AikenEmitter`, checked by `AikenGate`, JSC1400 "nesting too deep" or "too large")
count the generated Aiken, not the `.jsc` source:

| Limit | Value |
|---|---|
| Nesting depth of a generated function (`MAX_DEPTH`) | 128 |
| Statements per generated function (`MAX_STATEMENTS`) | 250 |
| `if`/`else if` branches per generated function (`MAX_BRANCHES`) | 200 |
| Levels of grouping parentheses in a generated expression (`MAX_GROUPING`) | 12 |

The script itself is measured at attach, on both build paths (the processor's and the toolchain's, `AikenContracts.deployable`),
before anything is handed off. The measure is what the runtime checks before it deploys a reference script
(`StateContractHandle`): the length of the double-CBOR byte string (`ScriptHandOff.deployedBytes`, the hand-off file's
`cborHex`), 6 bytes more than the flat script's `sizeBytes` at these sizes; the ledger's transaction envelope around it adds about 10
bytes. Over the runtime's 15,000-byte limit the build fails with JSC1400 (count and limit in the message): an Aiken
script that can never be deployed is not written. The size is measured before params are applied. A traced build
(`joust.traces`) is for evaluation and is never the deployable one: over the limit it is attached with a JSC9015 warning
(its size, and that a default build of that size is refused; the traced build is larger than the default one, whose own size is checked by its own build), as a JuLC-built script over the limit is; the runtime refuses to deploy
either.

## How to turn it on

All three paths need **Aiken v1.1.23**.

### Gradle

```groovy
joust {
    onchain = 'aiken'          // or -Pjoust.onchain=aiken; the default is 'julc'
}
```

The plugin (`JoustPlugin`) refuses any other value. It looks for the compiler only under `aiken`, in this order:
`-Pjoust.aiken=<path>`, `JOUST_AIKEN`, `aiken` on `PATH`, then aikup's `~/.aiken/bin/aiken`.

### Toolchain (JVM)

`Toolchain.build` refuses `joust.onchain=aiken` (JSC1401, naming `AikenToolchain`). The Aiken backend's two phases
are `AikenToolchain`, which the base Web Image cannot reach:

```java
AikenToolchain.Built built = AikenToolchain.build(files, options);   // .jsc, .java and each contract's .abi.json
AikenToolchain.Attached attached = AikenToolchain.compileAndAttach(built, AikenCompiler.locate(null), workDir);
// attached.result(): contracts with scripts; attached.resources(): META-INF/… files; attached.sources(): the pins
```

### npm

```sh
npm create joust@latest my-app -- --onchain aiken        # .jsc only (--lang jsc, the default)
```

`create-joust --onchain aiken` adds two dev dependencies and the config line:

- `@aiken-lang/aiken@1.1.23`, the compiler;
- `@julclang/joust-aiken`, the Node-only Aiken engine, at the project's `@julclang/joust` version;
- `"onchain": "aiken"` in `joust.config.json`.

`create-joust` refuses `--lang java` with `--onchain aiken`. To add the backend to an existing project:

```sh
npm i -D @aiken-lang/aiken@1.1.23 @julclang/joust-aiken@<your @julclang/joust version>
```

and add `"onchain": "aiken"` to `joust.config.json`. `config.js` `onchainOf` accepts only `julc` (the default) and
`aiken`.

`joust build` then works as follows (`build.js`, `toolchain-worker.js`):

1. It finds the engine (`locateEngine`). The package version must be this `joust`'s, and both engine files must be
   present.
2. It finds the compiler (`locateAiken`). This is the real binary that `@aiken-lang/aiken`'s install script puts at
   `node_modules/@aiken-lang/aiken/node_modules/.bin_real/aiken`, never the package's launcher, and the package must
   be at version 1.1.23. If the package is absent, it takes `aiken` on `PATH`, which must be a binary and not a
   script. A missing engine or compiler is JSC1401 with an install hint, before anything runs.
3. In one message to the build worker, so the handle never leaves it:
   - the engine's phase one;
   - the compiler on the project;
   - the engine's phase two (`aikenAttach`), which runs the checks above and attaches.
4. It writes the usual outputs. Each Aiken description names its script's hash, and the build records go into
   `contracts.json` and `joust.lock.json`.

The ABI manifests are checked by `joust build`'s own gate, as for JuLC builds, and `--accept-abi` works the same way.

The Aiken engine is a separate image, `joust-toolchain-aiken` (`:julc-state-toolchain:toolchainAikenWasm`,
`JoustToolchainAikenWasm`). It contains the base engine's entries plus `joust.aikenPhaseOne`, `joust.aikenAttach` and
`joust.aikenDiscard`. Its `-H:AbortOnTypeReachable` list (`wasmAikenUnreachable`) keeps out:

- `ProcessBuilder`;
- the JVM runner's process result (`AikenCompiler$Run`);
- the directory build (`AikenBuild*`);
- the processor's backend (`AikenBackend*`);
- the DSL CLI's Aiken output (`JscMain$Aiken*`).

`AikenCompiler` itself can be reached only as the declaring type of `AikenCompiler$TraceLevel`. `checkWasmUnreachable`
admits it only because its single way to run a process is `ProcessBuilder`, which aborts the image. The base engine's
list (`wasmUnreachable`) still keeps out the whole backend.
