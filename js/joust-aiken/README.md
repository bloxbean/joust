# @julclang/joust-aiken

JOUST's optional Aiken backend for npm projects (ADR-0026 D11). It holds the Node-only toolchain engine
(`engine/joust-toolchain-aiken.js` and its `.wasm`). `joust build` uses it to generate a `.jsc` contract's Aiken
validator and to attach the script that the pinned Aiken compiler builds.

You don't use this package directly. `npm create joust -- --onchain aiken` adds it to a project, along with the
compiler and the config line:

```sh
npm i -D @julclang/joust-aiken@<your @julclang/joust version> @aiken-lang/aiken@1.1.23
```

```json
{ "onchain": "aiken" }
```

The engine runs no process. Between its two phases, `joust build` runs the real Aiken binary that `@aiken-lang/aiken`
installs, or `aiken` on PATH, at v1.1.23. The engine then checks that build the same way the Gradle build checks its
own. No Aiken compiler runs in a page, a worker or the playground, so those refuse an Aiken build (Q5).

See `docs/reference/aiken-backend.md` in the JOUST repository.
