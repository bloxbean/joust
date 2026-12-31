# JOUST

Write a Cardano contract as state and actions in Java or JOUST's contract language (`.jsc`).
JOUST generates a validator and a typed client. The runtime computes the next state from your
code, and the validator checks the transaction against the same rules.

JOUST is an experimental research project. Use the offline ledger, DevKit or testnets.
Do not use it to hold real funds.

## Try Counter offline

With **Node.js 22+ and npm**, run these commands in a directory where you can create a project.
The first two npm commands download packages. The test uses an in-memory ledger, fresh wallets
and simulated ADA. It needs no JDK, Cardano node or DevKit.

```sh
npm create joust@latest my-counter
cd my-counter
npm install
npm test
```

Open `contracts/app/Counter.jsc`. Anyone can increment the count by a positive amount.
Only the owner can reset or close the counter. To start with Java instead, use
`npm create joust@latest my-java-counter -- --lang java` and follow the same steps in `my-java-counter`.

`npm test` runs `joust test`, which compiles the contract and runs `test/counter.test.js`.
Look for a passing test and zero failures. Follow the two increments in that file, then change
`by: 5n` to `by: 6n` and the expected count from `7n` to `8n`. Run `npm test` again.

Look in `build/joust/` for `Counter.plutus` (validator), `Counter.json` (description),
`Counter.js` and `Counter.d.ts` (client and types), and `contracts.json` (runtime bundle).
For a side-by-side comparison, run [one TypeScript client against both starter contracts](js/examples/counter/README.md).
It checks owner permissions, state changes and closure, and includes a feature and compatibility matrix.

## Guides

- [Java and Gradle](https://joust.julc.dev/start/quick-start-java/) covers the native CLI and JVM client.
- [JSC](https://joust.julc.dev/languages/jsc/) covers the preview language and its ABI manifest.
- [Node and npm](https://joust.julc.dev/start/quick-start-npm/) covers the CLI, browser app and DevKit.
- [TypeScript](https://joust.julc.dev/languages/typescript/) explains the generated client types.
- [Examples](examples/README.md) range from Counter to escrow, token, multisig and upgrade contracts.

## Build from source

From the repository root with JDK 25 and Node.js 22+, run the Java Counter tests without DevKit.

```sh
./gradlew :examples:counter:test -PnoDevnet
```

For the JavaScript packages, `bash scripts/setup-js.sh` installs dependencies and links the
checkout's packages. The compiler and runtime also need Wasm engines. See
[contributor setup](CONTRIBUTING.md#javascript-packages) for how to fetch or build them.
The [npm CLI guide in this checkout](js/joust/README.md) may describe features ahead of the latest release.

## Modules

| Area | Where to look |
|---|---|
| Contract API and compilation | [API](julc-state-api), [annotation processor](julc-state-processor), [JSC compiler](julc-state-dsl), [source verification](julc-state-proof) |
| Java development | [Runtime](julc-state-runtime), [test kit](julc-state-testkit), [map verifier](julc-state-verifier) |
| Project tools | [Gradle plugin](julc-state-gradle-plugin), [native CLI](julc-state-cli), [npm scaffolder](js/create-joust), [npm CLI](js/joust) |
| Clients and engines | [JS client and transaction verifier](js/state-client), [JS runtime](js/joust-runtime), [compiler Wasm](julc-state-toolchain), [runtime Wasm](julc-state-runtime-wasm) |
| Services | [Generated client adapter](julc-state-serve), [stdio dev host](julc-state-host), [transaction preparation server](julc-state-server) |
| Language tools and docs | [Editors](editors), [VS Code](js/vscode-joust), [reference interpreter](js/jsc-interpreter), [Tree-sitter](tree-sitter-jsc), [docs site](www) |

[Contributing](CONTRIBUTING.md) · [Design decisions](docs/adr) · [Reporting security issues](SECURITY.md) · [MIT license](LICENSE)
