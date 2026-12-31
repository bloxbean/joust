# Contributing to JOUST

Thank you for your interest in contributing to JOUST. JOUST is licensed under the [MIT License](LICENSE); by
contributing, you agree that your contributions are licensed under the same terms.

> **Note:** JOUST is an experimental research project. Most of its code is AI-generated, with human-assisted
> design, review, testing and verification. Please keep this in mind when you contribute.

Found a bug or want a feature? [Open an issue](https://github.com/bloxbean/joust/issues). Security issues go
through [SECURITY.md](SECURITY.md) instead, never a public issue.

## Prerequisites

- **JDK 25** (Temurin recommended). Gradle comes from the wrapper (`./gradlew`).
- **Node.js 22+** on the `PATH`, also for `./gradlew build`: the `.jsc` differential tests run the JavaScript
  reference interpreter (`js/jsc-interpreter`, no packages to install). The JavaScript packages under `js/` and the dApp
  example need it too.
- **Optional:** [Yaci DevKit](https://github.com/bloxbean/yaci-devkit) for the end-to-end tests, with Yaci Store on
  `localhost:8080` and the admin API on `:10000`. Tests tagged `devnet` skip themselves when it isn't running.
- **Optional:** Oracle GraalVM 25.3 with Web Image, and Binaryen, to rebuild the Wasm engines
  (`-PgraalvmHome=<path>`), and to build the native `joust` (`GRAALVM_HOME=<path> ./gradlew
  :julc-state-cli:nativeCompile`). Not needed for anything else.

## Build and test

```bash
./gradlew quickCheck --parallel     # what CI's build job runs: no Aiken backend, no DevKit, no short fuzz runs
./gradlew build -PnoDevnet          # everything except the DevKit tests (Aiken suites too, if aiken is installed)
./gradlew build                     # everything; DevKit tests run if DevKit is up
./gradlew :examples:vault:test      # one module
```

`quickCheck` (the same as `./gradlew build -Pjoust.quick`) is the everyday loop:

- **What it leaves out.** It turns the Aiken backend off: every Aiken suite skips with a notice, even when
  `~/.aiken/bin/aiken` is installed, and a `joust.aiken` set in a `gradle.properties` is ignored. It also leaves out the
  DevKit tests and the short fuzz runs. CI runs all of those in its own jobs (the `aiken*` jobs, the DevKit shards and
  the fuzz step).
- **CI-only checks.** CI's build job also passes `-PjoustHostTrace`, which runs the dev host's tests under `strace` in a
  network namespace. That needs Linux, so a local build does not run it.
- **How long it takes.** From clean it took about 25 minutes (`--parallel --no-daemon`) on an Apple M4 Max (16 cores, 128 GB),
  with other builds running.
- **Before a compiler change.** Before a change to the `.jsc` compiler, the Aiken backend or the processor, also run
  `./gradlew build -PnoDevnet` with the pinned Aiken installed.
- **When it refuses to run.** It refuses:
  - `-Pjoust.aiken.required=true`;
  - `-Pjoust.aiken=<path>` on the command line;
  - any run on CI (the `CI` or `GITHUB_ACTIONS` variable set) unless you pass `-Pjoust.quick.allowCi=true`.

  Gradle's abbreviations (`quickC`, `qC`) select it too.
- **On a small machine.** `--parallel` runs several test JVMs at once, with 1 to 2 GB of heap each. Leave it out on a
  small machine.

The whole-corpus script-hash checks are not part of `:julc-state-toolchain:test`. They run in three parallel parts as
`:julc-state-toolchain:hashTest`, and `checkHashTestResults` checks that all three ran. `JscLangScalingTest`, which
compares wall-clock times, is not part of `:julc-state-dsl:test` either: it runs as `:julc-state-dsl:scalingTest`, after
every other test task, so that no other test JVM runs beside it under `--parallel`. `check`, and so `build`, runs all
three.

On a GraalVM JDK, test JVMs and the Aiken mutation runs' child JVMs use HotSpot's C2 compiler (`-XX:-UseJVMCICompiler`).
With GraalVM's own JIT, they now and then fail with `NoClassDefFoundError` or "invalid header field" on intact jars.
`-Pjoust.jvmciJit=true` keeps the GraalVM JIT.

The Gradle JVM itself can fail the same way on GraalVM, which the flag does not reach. It has been seen in `--parallel`
builds as a `compileJava` failure: "Failed to load json schema", then `NoClassDefFoundError: com/networknt/schema/Error`.
Run Gradle on Temurin 25 (`JAVA_HOME`); keep GraalVM for `-PgraalvmHome` and the native `joust` only. Temurin, which CI
uses, is not affected.

Snapshot and development builds are not signed; a release version signs unless you pass `-PskipSigning`.

If a rebuilt module seems to be ignored by JuLC's source scan, stop the Gradle daemon (`./gradlew --stop`).
[CLAUDE.md](CLAUDE.md) lists this and the other gotchas we have hit, including JuLC's Java subset.

## JavaScript packages

From the repository root, use the same setup script as CI. It runs `npm ci` in `js/state-client`,
installs the other packages' pinned dependencies under `js/node_modules` and links this checkout's
`@julclang` packages there. Run it again after any `npm install --prefix js`, which can prune the links.

```sh
bash scripts/setup-js.sh
npm --prefix js/state-client test
```

For tests that build or run contracts, you also need the engines under `js/joust/engine` and
`js/joust-runtime/engine`. [Fetch the matching CI build from a trusted checkout](docs/contributing/reviewing.md)
or build them locally with GraalVM Web Image and Binaryen on `PATH`.

```sh
./gradlew :julc-state-runtime-wasm:runtimeWasm :julc-state-toolchain:toolchainWasm -PgraalvmHome="$GRAALVM_HOME"
```

Then try these offline checks. Some other suites need DevKit or a browser.

```sh
npm --prefix js/create-joust test
(cd js/joust && node --test test/offline-ledger.test.js)
(cd js/joust-runtime && node --test test/compat.test.js)
(cd js/examples/counter && npm ci --ignore-scripts && npm test)
```

Inside a generated npm app, `npm test` builds and runs the offline tests. To run the separate DevKit
test, start Yaci DevKit with Yaci Store, then run `npm run build`, `npm run deploy` and
`node --test test/devkit/counter.test.js` in that app.

## Where things are

The modules are described in the [README](README.md#modules). In short:

- `julc-state-api`: what a contract imports. It must stay compilable by JuLC **and** runnable on the JVM.
- `julc-state-processor`: the annotation processor that generates the validator, the client and the description.
- `julc-state-proof` checks [source properties](docs/reference/verification.md). Run its solver tests with `./gradlew :julc-state-proof:test -PjoustProof`.
- `julc-state-runtime`, `julc-state-testkit`, `julc-state-verifier`, `julc-state-dsl`, `julc-state-serve`,
  `julc-state-host`, `julc-state-server`, `julc-state-toolchain`, `julc-state-runtime-wasm`: runtime, tests, map verifier, `.jsc`, the
  adapter over generated clients, the stdio dev host, the prepare service and the Wasm engines.
- `js/*`: the npm packages. `examples/*`: example contracts with JVM, on-chain harness, attack-suite and DevKit tests.

## Design changes need an ADR

JOUST's design is recorded in Architecture Decision Records under [docs/adr](docs/adr). A change to what a
generated validator checks, to an annotation's meaning, to a wire or description format, or to what the page
verifier accepts starts as an ADR in its own pull request (status *Proposed*), reviewed before it is implemented.
Bug fixes and changes within an accepted ADR do not need a new one.

## Pull requests

1. Branch from `main`: `feat/<name>`, `fix/<name>`, `docs/<name>` or `chore/<name>`.
2. Add tests with the change. For a validator change, add on-chain harness tests and make sure the attack suite
   still rejects every mutation; for a fix, start with a failing test.
3. Run `./gradlew quickCheck --parallel`, and `./gradlew build -PnoDevnet` with Aiken installed if your change touches the
   compiler or the Aiken backend (and the DevKit tests, if it touches the runtime or the JS packages).
4. Open a pull request against `main` that says what changed and why, and how you tested it.
5. CI must pass: the build, the JavaScript tests and the DevKit shards.

Commit subjects use a short type prefix, as in the history: `feat(runtime): …`, `fix(processor): …`,
`docs(adr): …`, `chore(release): …`.

### Code owners

Changes to the release and build files (workflows, `gradle.properties`, `gradle/libs.versions.toml`, the root
Gradle files and the Gradle wrapper) need a review from a code owner (see [.github/CODEOWNERS](.github/CODEOWNERS)).
They decide what runs with the release credentials. Releases themselves are made by maintainers only; see
[docs/release-ops.md](docs/release-ops.md).

## Code style

- No enforced formatter: follow the style of the file you are changing.
- Contract code and anything bundled as on-chain sources must stay within JuLC's subset (records and sealed
  interfaces, immutable locals, no fixed-width numbers, no `throw`). The processor's lint catches some of this.
- Never compare `byte[]` with `equals` or `==` in code that runs on both sides; use `ByteStringLib.equals`.
- Use `Require.that(condition, "message")` for contract checks.
