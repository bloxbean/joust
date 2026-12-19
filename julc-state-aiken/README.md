# julc-state-aiken

The optional Aiken on-chain backend's module (ADR-0026 D4–D6). It holds no dsl or processor code and has no runtime
dependencies; the processor puts it on its path.

- **The JOUST Aiken support library**, `src/main/aiken/lib/joust/*.ak`: hand-written Aiken twins of the JuLC
  validator's checks (`context`, `instance`, `payout`, `debug`) and of the `.jsc` standard library's adapters with
  JOUST's meaning (`bytes`, `math`, `crypto`, `list`, `time`). Each function names its JuLC twin and has `aiken check`
  tests; failures trace the JVM adapters' messages word for word. Shipped as `META-INF/joust/aiken/support/**` (with an
  `index.txt`) and copied into every generated project as `lib/joust/`.
- **The vendored stdlib**, `src/main/aiken-stdlib/v3.0.0/` (aiken-lang/stdlib, Apache-2.0: its `LICENSE` is kept
  beside it), from the tag's git tree, with its tree hash in `src/main/aiken-stdlib/STDLIB.sha256`. Shipped as
  `META-INF/joust/aiken/stdlib/v3.0.0/**`; the Gradle build checks its tree hash against `STDLIB.sha256`, and every
  Aiken build checks the project's copy against `AikenPins.STDLIB_TREE_HASH` before and after the compiler runs (JSC1403).
  Symbolic links are refused wherever a tree is read (the vendoring script, the bundling, the project checks).
- **Java** (`org.julclang.state.aiken`): `AikenPins`, `AikenResources`, `AikenCompiler` (find, version-check and run the
  pinned compiler offline with `-D` and a limit on every run; JSC1401, JSC1404), `AikenProject` (assemble a hermetic
  project), `Blueprint` (`plutus.json`, read strictly; each handler's hash recomputed from its code), `ScriptHandOff`
  (JuLC's `.plutus.json`, exactly), `BuildRecord` (`META-INF/joust/onchain/<pkg>.<Name>.json`) and `AikenBuild` (all of
  it in one call; it refuses a `lib/joust` other than the shipped support library).

### Semantics notes

- **`math.exp_mod`** refuses what the JuLC validator refuses on-chain, which is the specification: `MathAdapter.expMod`'s
  two `require`s, then the PV11 `ExpModInteger` builtin's bounds (modulus at most 2^8191 - 1, the `m == 1` shortcut to
  0, base and exponent in [-2^8191, 2^8191 - 1]). `AdapterVectorsTest` checks it against the builtin on JuLC's VM on
  both sides of each bound. The JVM `MathAdapter` (`BigInteger.modPow`) has no such bounds: it answers where the chain
  fails, for operands of 2^8191 or more.
- **Ranges:** `list.range(a, b)` builds the list; `range_any`, `range_all`, `range_fold`, `range_filter` and
  `range_map` walk the bounds instead (`range_any`/`range_all` stop at the deciding element), so a consumer of a
  large range costs only what it visits.
- **The state** is the own output's inline datum (`instance.inline_datum`, failing as `OutputLib.getInlineDatum` does),
  never the spend handler's datum argument; `instance.exact_value` compares as Plutus data with the lovelace entry
  written out, as JuLC builds it.

## Pins

| | |
|---|---|
| Compiler | Aiken `v1.1.23` (`aikup install v1.1.23`, or `npm i -D @aiken-lang/aiken@1.1.23`) |
| Stdlib | aiken-lang/stdlib `v3.0.0`, commit `95e58c6c400eaf38ed213728c92f8e545e49967e` |
| Stdlib tree hash | `605a75e3cf24fcebb498a00b9d081209ab9bd52ac102f444be3350fdc2d0c26f` |

The tree hash is SHA-256 over the lines `<path>\t<sha256 of the file>\n`, sorted by path, for every vendored file.
Moving a pin moves every Aiken-backed script hash: it is a deliberate change, with the release notes and fixtures.

## Re-vendoring the stdlib

```bash
scripts/vendor-aiken-stdlib.sh v3.0.0           # re-fetch the tag into src/main/aiken-stdlib/, rewrite STDLIB.sha256
scripts/vendor-aiken-stdlib.sh --check v3.0.0   # compare what is vendored with the tag; writes nothing
```

After moving to another version, set `AikenPins.STDLIB_VERSION`, `STDLIB_COMMIT` and `STDLIB_TREE_HASH` to the values
the script prints, and update `AikenBuildTest.COUNTER2_SILENT`.

## Tests

```bash
./gradlew --no-watch-fs :julc-state-aiken:test                                  # skips the compiler's tests without it
./gradlew --no-watch-fs :julc-state-aiken:test -Pjoust.aiken.required=true      # fails instead (CI's Aiken job)
./gradlew --no-watch-fs :julc-state-aiken:test -Pjoust.aiken=/path/to/aiken     # a given binary
```

Without `-Pjoust.aiken` the tests look for `JOUST_AIKEN`, then `aiken` on `PATH`; only when none of these is set, they
fall back (tests only) to aikup's `~/.aiken/bin/aiken`. CI's `aiken` job (`.github/workflows/build.yml`) installs
`@aiken-lang/aiken@1.1.23`, prints the binary's SHA-256, runs the module with `-Pjoust.aiken.required=true` and checks
from the JUnit XML that no test was skipped. To work on the support library by hand, assemble a project (`AikenProject.builder("joust/support")
.build().writeTo(dir)`) and run `aiken check -D` and `aiken fmt --check lib/joust` in it.
