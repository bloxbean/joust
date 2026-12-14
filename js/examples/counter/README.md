# One TypeScript client, two Counter contracts

Run the [Java](../../create-joust/template/contracts/app/Counter.java) and
[JSC](../../create-joust/variants/jsc/contracts/app/Counter.jsc) starter contracts with the same
[TypeScript client](client.ts). Both define `app.Counter`, so each has its own build directory and
fresh offline ledger. No wallet, DevKit or JDK is required.

## Run from a checkout

With Node.js 22+ and npm, start at the repository root. These commands install the published
Wasm engines and clients locally in the example. Keep the two package versions together.

```sh
cd js/examples/counter
npm install --ignore-scripts --no-save @julclang/joust@0.1.0-pre3 @julclang/state-client@0.1.0-pre3
npm test
```

Installation requires network access. Subsequent `npm test` runs work offline.
Look for both lines after the build output.

```text
java passed (0 → 7 → 0 → closed)
jsc passed (0 → 7 → 0 → closed)
```

**Working on JOUST itself?** To use this checkout's engines and packages, complete the
[JavaScript setup](../../../CONTRIBUTING.md#javascript-packages), then run the following from the root.
`npm ci` replaces any locally installed release packages with just TypeScript and its Node types.
JOUST imports then resolve through `js/node_modules`.

```sh
cd js/examples/counter
npm ci --ignore-scripts
npm test
```

## Feature and compatibility matrix

| Feature | Java contract | JSC contract | TypeScript caller |
|---|---|---|---|
| State | `BigInteger count`, `byte[] owner` | `Int`, `Key` | `state()` returns a `bigint` count and a hex owner while live |
| Creation | `@Init`, `ctx.caller()` | `init()`, `caller` | `deploy(owner, {})` creates an instance at zero |
| Public update | `@Action`, `Require.that` | `action`, `require` | Visitor adds `5n`, owner adds `2n`, zero is refused |
| Owner reset | `@OnlyOwner` | `only owner` | Visitor is refused, owner resets to zero |
| Owner close | `@Destroy @OnlyOwner` | `destroy … only owner` | Visitor is refused, owner's `close` ends the instance and `state()` returns `null` |
| Encoding | Description generated from Java | Build checks [Counter.abi.json](../../create-joust/variants/jsc/contracts/app/Counter.abi.json) | Generated description, client and type declarations must match |
| Deployment | Java validator and bundle | JSC validator and bundle | Each run uses its own `contracts.json` and reference script |

[build.js](build.js) compiles the template sources directly and compares `Counter.json`,
`Counter.js` and `Counter.d.ts` under `build/java` and `build/jsc`. TypeScript checks the shared calls
against both generated signatures in strict mode. [run.js](run.js) funds two test wallets per
ledger, runs the calls and checks that the validators reject the offline mutation suite.

Matching clients do **not** imply matching script hashes or interchangeable deployments.
Use each validator with its own build and deployment records. JSC is a preview language,
and compiler changes can affect the script hash. Use these examples only for testing.
