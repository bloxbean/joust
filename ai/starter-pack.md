# AI starter pack

> Everything an AI agent needs to write correct JOUST contracts and clients on the first try. Ingest this file before generating JOUST code.

**Read this entire document before generating any JOUST code.** It states what JOUST is, how a project is laid out,
the shapes `.jsc` and the Java annotation processor accept, the rules that keep the off-chain and on-chain runs in
agreement, complete examples taken from the tested contracts in the repository, and the errors agents most often cause.
Follow it literally. When something you need is not here, look it up in `https://joust.julc.dev/llms-full.txt` or
`https://joust.julc.dev/ai/catalog.json`; never invent a keyword, function, annotation, class, method or option.

`.jsc` is the default language: write new contracts in `.jsc` (sections 3 and 4) unless the user asks for Java or the
project is a Java one (`src/main/java/**` with `@StateContract` classes); Java is section 5. This pack is written for
machine ingestion. For people, start at [How JOUST works](https://joust.julc.dev/start/how-it-works/).

---

## 1. What JOUST is

- JOUST ("State Contract Simplified", said "jowst") is a framework for Cardano smart contracts. A contract is a **state
  plus the actions that change it**: an `init` creates an instance, an `action` returns the next state, a `destroy`
  ends the instance and pays out what it holds, a `view` reads.
- Two languages, one model:
  - **.jsc** (the default): a small contract language that reads like TypeScript, in `contracts/**/*.jsc` (npm) or
    `src/main/jsc/**/*.jsc` (Gradle). It is a **preview**: a later JOUST may compile the same file to a different
    script hash, and an independent security review of how `.jsc` compiles to the validator is pending. Use it on Yaci
    DevKit and testnets.
  - **Java**: a class annotated `@StateContract`, a state record plus pure static methods (`@Init`, `@Action`,
    `@Destroy`, `@View`), in the JuLC subset of Java.
- The **same rules run twice**. Off chain (JOUST's runtime engine, WebAssembly in Node or a browser worker, or the JVM)
  they compute the next state and the client builds the transaction. On chain, the generated validator re-runs the
  call and requires the output datum to equal the result. Therefore contract code must give the **same answer in both
  runs**: every rule in sections 3.3 and 5.9 exists for that reason.
- The validator is compiled by **JuLC** (the Java to UPLC compiler, julc.dev), the default backend. A `.jsc` contract
  may instead use the **Aiken backend** (a preview): JOUST writes the validator as an Aiken project and compiles it with
  the pinned Aiken compiler; the client, the description and the transactions do not change. Java contracts always
  build with JuLC. See 2.3.

> **In the next release:** 
The Aiken backend and the commands `joust scenario`, `joust explore`, `joust visualize`, `joust abi diff --upgrade`,
`joust test --coverage` and `joust verify` are on `main` and come with the next JOUST release; the newest
[release](https://github.com/bloxbean/joust/releases) does not have them yet.

- The generated validator enforces, without your code: one-shot thread token per instance; exactly one continuing
  output at the same address holding the token; inline datum equals the call's result; exact value (no token dust);
  a verified caller, payment and validity window; payouts tagged against double satisfaction; the token burned on
  destroy; the datum within `maxDatumBytes`.
- What a build writes, per contract `X`:
  - npm (`joust build`, into `build/joust/`): `X.plutus` (the validator), `X.js` and `X.d.ts` (a typed JavaScript
    client), `X.json` (the description: CIP-57 plus `x-joust`), and `contracts.json` for all of them.
  - Gradle: `XValidator` (a JuLC multi-validator), `XClient` (a typed Java client on cardano-client-lib, CCL) and the
    description `META-INF/joust/<package>.X.json`.
- Status: experimental, pre-release, not for production. Never guess a version: take the newest release whose tag
  starts with `v` on https://github.com/bloxbean/joust/releases (not the "Development snapshot" entry), or run
  `npm view @julclang/joust version`. The npm packages (`create-joust`, `@julclang/joust`, `@julclang/joust-runtime`,
  `@julclang/state-client`, and `@julclang/joust-aiken` for the Aiken backend) are on npmjs.org. JOUST's Maven modules,
  its Gradle plugin `org.julclang.joust` and the JuLC they need are in `https://repo.bloxbean.org/maven/releases`
  (recent JOUST releases, and JuLC's, are on Maven Central too). A JOUST release brings the JuLC and CCL versions it was
  built with (`gradle/libs.versions.toml` at its tag).

## 2. Projects and commands

### 2.1 npm (Node 22+, no JDK): the default

`npm create joust@latest my-app` writes, by default (`--template node --lang jsc --onchain julc`):

```text
my-app/
├── contracts/app/Counter.jsc     # the contract (--lang java: Counter.java), any package; Counter.abi.json beside it
├── index.js                      # a Node script: deploys a counter on DevKit and calls it via build/joust/Counter.js
├── joust.config.json             # contracts dir, out dir, default network, networks ("onchain": "aiken" for Aiken)
├── package.json                  # scripts: start (build + deploy + node index.js), build, deploy, test
├── scenarios/counter.json        # a Playground scenario, replayed offline by joust scenario test
└── test/
    ├── counter.test.js           # npm test: offline, on an in-memory ledger (no chain, no DevKit)
    └── devkit/counter.test.js    # the same calls on Yaci DevKit (node --test 'test/devkit/*.test.js')
```

Options (after `--`): `--template node|web` (`web`: a page in `page/` with `index.html`, `main.js` and
`engine.worker.js`, plus `vite.config.js` and the scripts `dev`, `build:page` and `serve`, with `:preview` variants),
`--lang jsc|java`, `--onchain julc|aiken` (`aiken` needs `--lang jsc`).

```json title="joust.config.json"
{
  "contracts": "contracts",
  "out": "build/joust",
  "network": "devkit",
  "networks": {
    "devkit": { "chain": "http://localhost:8080/api/v1", "admin": "http://localhost:10000", "networkId": 0 }
  }
}
```

Commands (the project's own `@julclang/joust`: `npx joust <command>`, or the npm scripts):

| Command | What it does |
|---|---|
| `npm test` (`joust test`) | builds, then runs `test/*.test.js` with Node's test runner **offline**: `offline()` from `@julclang/joust/test` is an in-memory ledger that evaluates the validators and runs part of the attack suite on every script transaction. `--coverage`, `--min-coverage <percent>` |
| `joust build` | compiles `contracts/` (`.jsc` and `.java`) into `build/joust/`; `--accept-abi` accepts a new or changed ABI manifest, `--traces` keeps traces |
| `joust fmt [--check]` | formats the `.jsc` files in place (`--check` only lists the unformatted ones) |
| `joust abi diff <Contract> [--upgrade]` | the committed ABI manifest against the one the build computes now |
| `joust deploy [--network n]` | publishes the reference scripts; writes `build/joust/deployments.<network>.json` |
| `joust dev` | builds, deploys, rebuilds on save, serves the page with the chain API at `/chain` |
| `joust serve` | serves a built page (`vite build`) with the chain API proxied |
| `joust playground [--mode offline\|devkit]` | a browser playground for every contract: identities, forms, an offline ledger or DevKit |
| `joust scenario test [dir]` | replays Playground scenarios (`scenarios/*.json`) offline as regression tests |
| `joust visualize <Contract> --output f.html`, `joust explore <Contract> --output f.html` | an offline lifecycle diagram; a browser of deployments |

Networks `devkit` and `preview` are built in; preview reads the Blockfrost project id from
`BLOCKFROST_PREVIEW_PROJECT_ID` and the deployer from `JOUST_MNEMONIC`. Local network: `npm i -g @bloxbean/yaci-devkit`,
then `yaci-devkit up --enable-yaci-store` (Yaci Store API on `:8080`, admin API on `:10000`). Only the on-chain steps
(`npm start`, `joust deploy`, `joust dev`, the DevKit tests) need it.

### 2.2 Gradle (JDK 25)

```text
my-app/
├── build.gradle
└── src/
    ├── main/jsc/com/example/Pledges.jsc       # .jsc contracts (the generateJsc task), with Pledges.abi.json
    ├── main/java/com/example/Counter.java     # Java contracts: the only file you write per contract
    └── test/java/com/example/CounterTest.java # JVM tests + StateHarness tests
```

The native `joust` (`brew install bloxbean/tap/joust`, or a release archive; macOS arm64, Linux x86_64 and arm64)
writes such a project: `joust new my-app -l java`, or `joust new my-app -l jsc` for a `.jsc` contract on Gradle
(`-t node` and `-t web` write npm projects instead). Its `build.gradle` applies the Gradle plugin
`org.julclang.joust`, which adds the dependencies below at matching versions. By hand:

```groovy title="build.gradle"
repositories {
    mavenCentral()
    maven {          // BloxBean releases: JOUST, JuLC
        url = uri('https://repo.bloxbean.org/maven/releases')
        mavenContent { releasesOnly() }
    }
}
// gradle.properties: joustVersion=<version> (npm view @julclang/joust version; or the newest v... tag on
// https://github.com/bloxbean/joust/releases), julcVersion=<version> (the julc entry of gradle/libs.versions.toml at
// that release's tag)
dependencies {
    implementation "org.julclang:julc-state-runtime:$joustVersion"
    annotationProcessor "org.julclang:julc-state-processor:$joustVersion"
    annotationProcessor "org.julclang:julc-state-api:$joustVersion:onchain"   // on-chain sources for JuLC
    annotationProcessor "org.julclang:julc-annotation-processor:$julcVersion"
    testImplementation "org.julclang:julc-state-testkit:$joustVersion"
}
```

Inside the JOUST repository the same three processor-path entries are `project(':julc-state-processor')`,
`libs.julc.annotation.processor` and `project(path: ':julc-state-api', configuration: 'onchainSources')`.

Build outputs for `com.example.Counter`:
- `build/generated/sources/annotationProcessor/java/main/com/example/CounterValidator.java` and `CounterClient.java`;
- `build/classes/java/main/META-INF/plutus/CounterValidator.plutus.json` (the compiled script);
- `build/classes/java/main/META-INF/joust/com.example.Counter.json` (the description).

`.jsc` on Gradle: `generateJsc` lowers `src/main/jsc/**` to Java before `compileJava`; `acceptJscAbi` accepts a new or
changed ABI manifest. Processor options (`options.compilerArgs += [...]`): `-Ajulc.blueprint=false` is required for
contracts with `@Votes` or `@Propose` handlers.

From the next release `joust new my-app` defaults to `.jsc` on Gradle too.
Use `joust new my-app --onchain aiken` to create a Gradle project with the Aiken backend.

### 2.3 The Aiken backend (`.jsc` only, a preview, in the next release)

- Turn it on per project: `npm create joust@latest my-app -- --onchain aiken`, or `"onchain": "aiken"` in
  `joust.config.json`; on Gradle `joust { onchain = 'aiken' }` or `-Pjoust.onchain=aiken`.
- It needs the Aiken compiler at exactly the pinned version: `@aiken-lang/aiken` as a dev dependency (create-joust adds
  it, with `@julclang/joust-aiken`; do not install with `--ignore-scripts`, its install script fetches the binary), or
  `aiken` on PATH. A missing or wrong compiler is `JSC1401`.
- The generated Aiken project is kept for audit in `.joust/aiken/` (npm); `joust build` prints its path.
- Nothing else changes: the same `.jsc`, client, description and transactions; npm and Gradle build the same script.
- Limits: a construct the backend does not support yet, or an Aiken script over the 15,000-byte reference-script limit,
  is `JSC1400` (build with JuLC instead). The npm playground refuses an Aiken project (the Gradle playground runs it); pages and `joust dev` serve it. Java contracts always
  build with JuLC. Script sizes differ by contract: do not assume Aiken is smaller.

### 2.4 Source verification (preview in the next release)

[Source verification](https://joust.julc.dev/apps/verification/) requires JDK 25 and Z3. For npm projects add
`@julclang/joust-proof` at the exact version of `@julclang/joust` and run `npx joust verify`.
In Gradle run `./gradlew joustVerify`. Check the report for assumptions, excluded routes and counterexamples.
`MODEL-VALID` applies to the source model. Compiled validator proofs are unavailable.

## 3. .jsc contracts (the default language)

### 3.1 The shape: the template's Counter

```jsc title="js/create-joust/variants/jsc/contracts/app/Counter.jsc (its header comment left out)"
jsc 1
package app

contract Counter(maxDatumBytes = 128) {
  // The state, stored as the inline datum of the state UTxO.
  state { count: Int, owner: Key }

  // The deployer becomes the owner; the count starts at 0.
  init() {
    return { count: 0, owner: caller }
  }

  // Anyone can increment by a positive amount (it never reads caller: no signature needed, cheaper).
  action increment(by: Int) {
    require(by > 0, "increment must be positive")
    return { ...state, count: count + by }
  }

  // Only the owner can reset.
  action reset() only owner {
    return { ...state, count: 0 }
  }

  // Only the owner can close the counter; the deposit goes back to them.
  destroy close() only owner {
    pay(owner, balance)
  }

  // A read-only view (off-chain, no transaction).
  view count(): Int = count
}
```

- A file: the header `jsc 1` (optional; no other version exists), `package a.b.c`, any `import`s, `type`s, `enum`s and
  `fn`s, then **exactly one** `contract Name(options) { ... }`.
- Inside the contract: **exactly one** `state { ... }`, **exactly one** `init`, any number of `action`s, `view`s and
  `destroy`s, plus optional `params { ... }`, `event`s, `invariant`s and owned types.
- `init(args) [payable] { return { ...every field } }` returns the first state. An `action` returns the next state,
  usually `{ ...state, field: newValue }`. A `destroy` returns nothing and must pay out at least once
  (`pay(owner, balance)`). A `view name(args): T = expr` reads the state off chain (no transaction).
- Inside a method a bare field name (`count`) reads the **input** state; `state` is the whole input state; arguments are
  in scope by name. Nothing is ever mutated.
- The contract's package and name form its key: `app.Counter` (the key clients use, `rt.options('app.Counter')`).
- `<Contract>.abi.json` beside the `.jsc` file records how the state and the calls are encoded. It must be committed: a
  missing one is `JSC0003`, a changed one `JSC0002`, until you accept it (`joust build --accept-abi`; Gradle
  `acceptJscAbi`) and commit it. A changed encoding strands deployed instances.

### 3.2 The language in brief

Full reference: [.jsc reference](https://joust.julc.dev/languages/jsc-reference/); functions: [.jsc standard library](https://joust.julc.dev/languages/jsc-std/).

| Element | Syntax |
|---|---|
| Options | `contract Name(maxDatumBytes = 192)`: `minAda`, `maxDatumBytes` (default 512), `maxValidityMs` (default 3600000), `assetSlots`, and the flag `stakeSelf` |
| Types | `Int` (unbounded), `Bool`, `Bytes`, `Key` (28-byte key hash), `Hash` (28-byte script hash or policy id), `List<T>`, `Option<T>`, `Map<K, V>` (inline, canonical key order), `BigMap<K, Int \| Bytes>` (a Merkle map: a state field only), `Value`, `Address`, `Credential`, `type R = { a: Int }`, `enum E { A, B { x: Int } }` |
| Proof declarations (next release) | `verify invariant name` selects an executable invariant. `verify invariant name = expr` and `verify action increment { ensures grows = next.count > old.count }` are proof-only |
| Members | `state { owner: Key, goal: Int }`, `params { ... }`, `init(...)`, `action name(...) mods { ... }`, `destroy name(...) mods { ... }`, `view name(...): T = expr`, `fn name(...): T = expr`, `event Paid { to: Key, amount: Int }`, `invariant name = expr` |
| Owned objects | `owned Account { owner: Key, saved: Int }`, `owned init Account.open(bank: shared) payable { ... }`, `owned action Account.m(...) mods { ... }`, `owned destroy Account.close() only owner { ... }`; keyed: `owned T keyed by f { ... }` |
| Modifiers | `payable`, `only <field>`, `after <field>`, `before <field>`, `open`, `batched`, `batched only`, `quorum <keys> <threshold>`, `authorized <credential>`, `receives [T]`, `admits T`, `retire`, `migrates to <field>` |
| Statements | `const x = e`, `require(cond, "message")`, `pay(to, amount)`, `send(to, value[, datum])`, `mint(name, n)`, `burn(name, n)`, `accept(value)`, `emit(event)`, `deposit(instance, value, memo)`, `if c { } else { }`, `match e { P => ... }`, `for (const x of xs) { }` |
| Expressions | `c ? a : b`, `if`/`match` as values, `o ?? d`, `{ ...state, f: e }`, `Type { f }`, `[a, ...xs]`, `xs.fold(0, (acc, x) => acc + x)`, `xs.map(x => ...)`, `m.get(k)`, `m[k]` on a `BigMap<K, Int>` (0 when absent) |
| Built-ins | `caller`, `received`, `balance`, `validFrom`, `validTo`, `funds`, `params.f` (not in views or `fn`s, except `params` in views) |
| Prelude | `min`, `max`, `abs`, `utf8("...")`, `asKey(b)`, `asHash(b)`, `range(a, b)`, `Some(x)`, `None`, `after(t)`, `before(t)` |
| Imports | `import { blake2b_224 } from "std/crypto"`; modules `std/crypto`, `std/bytes`, `std/math`, `std/bits`, `std/list`, `std/value`, `std/address`, `std/certs`, `std/time` |
| Literals | `42`, `1_000`, `5 ada` (5,000,000 lovelace), `#deadbeef` (bytes), `true`, `false`, `"text"` (messages and `utf8` only) |
| Comments | `// ...`, `/* ... */` |

What the built-ins mean:

| Built-in | Meaning |
|---|---|
| `caller` | the caller's key hash. A method that reads it requires the transaction to be signed by that key; one that never reads it (and has no `only`) needs no signature, so anyone can call it and it is cheaper |
| `received` | the lovelace this call adds; zero unless the method is `payable` |
| `balance` | in an action: the instance's lovelace before the call, minus the min-ADA deposit; in a destroy: everything the UTxO holds, the deposit included |
| `validFrom`, `validTo` | the transaction's validity window (POSIX ms); time values, see 3.3 |
| `funds` | native assets: `funds.received`, `funds.held`, `funds.policy` (the contract's policy id), `funds.self` |

### 3.3 .jsc rules (MUST)

1. **Values are immutable.** No `let`, `var`, reassignment, `+=` or `++` (`JSC0128`, `JSC0130`, `JSC0135`). Bind with
   `const`, build new records with `{ ...state, f: e }`. Every `const` must be used (`JSC0215`).
2. **Rules are `require(cond, "message")`**, with a string literal message (`JSC0131`). It is what the client reports.
3. **Exactly one `init`** (`JSC0401`), returning every state field (`JSC0410`). An `init` cannot pay (`JSC0404`) and
   takes only `payable` as a modifier (`JSC0405`).
4. **Write a `destroy`** (or, with owned objects, an owned destroy): otherwise every instance's min-ADA deposit is locked
   forever. A destroy must pay out at least once (`JSC0409`): `pay(owner, balance)`.
5. **An action that can pay out, send, mint, burn or deposit must say who may call it**: `only <Key field>`, or `open`
   for anyone (`JSC0408`). Bound every amount by what the contract holds (`require(amount <= balance, ...)` or a tracked
   total).
6. **Modifiers name state fields, never parameters** (`JSC0310`): `only owner` needs a `Key` field `owner`
   (`JSC0311`); `after f` and `before f` an `Int` field.
7. **Equality is by value**: `==` and `!=` on every comparable type (bytes, records, lists, options, enums, maps).
   `===` is refused (`JSC0133`). A `BigMap` is not comparable.
8. **Time:** compare times only with `after(t)` and `before(t)`, at the top of a `require` (alone or under `&&`/`||`),
   or with the `after f` / `before f` modifiers; both hold for the whole validity window. A value computed from
   `validFrom`/`validTo` never decides a branch or makes an operation fail (`JSC0502`, `JSC0506`).
9. **Built-in names are not field names** (`JSC0208`): no state field called `balance`, `caller`, `received`,
   `state`, ... (`examples/dsl`'s Bank calls its account field `saved`).
10. **BigMap rules:** a `BigMap` is a state field only, with `Int` or `Bytes` values. Change it only as its own field:
    `{ ...state, balances: balances.set(k, v) }` (`set(k, 0)` removes an `Int` entry; `delete(k)` removes). Never bind
    it to a `const` (`JSC0813`), pass it to a `fn`, put it in a list or option, or compare it. `BigMap.empty()` only in
    an `init`; `m.isEmpty` only in a destroy. A method reads its own write through the chain:
    `balances.set(caller, left)[to]`.
11. **Inline `Map`s** stay canonical by themselves: use `set`, `delete`, `get` (an `Option`), `has`.
12. **`batched` actions** cannot use `only`, `after` or `before` (`JSC0417`): check `caller` and time in the body; a
    paying one says `open` (`JSC0420`). Not with `BigMap` state (`JSC0419`) or native assets (`JSC0424`). The batcher
    picks the order and time: take bounds (a minimum out, a maximum price) as arguments and check them.
13. **Payable methods with native assets:** a `payable` method that reads `funds`, sends, mints or burns must state what
    it takes in with `accept(v)`, `accept(Value.none())` for nothing (`JSC0423`).
14. **Owned objects:** each owned type needs an owned init (`JSC1208`) and an escape hatch, an owned destroy without
    `shared`, `before` or `after` (`JSC1209`). A contract with owned types has no instance `destroy` (`JSC1210`) and no
    `BigMap` state (`JSC1211`).
15. **Effects only in actions and destroys** (`JSC0413`): no `pay`, `send`, `mint`, `burn`, `accept` or `emit` in a
    `fn`, a view, a lambda or a value block. Lambdas are only direct arguments of list and map methods.
16. **Size:** set `maxDatumBytes` to the largest state you allow; a state that grows past it fails (off chain first).
    Keep scripts well under the 16 KB transaction limit.
17. **What `.jsc` cannot do (write Java instead):** plain validators that are not state contracts (a governor script),
    a guardrail that reads a proposed parameter change (`JSC1320`), and the combinations refused with `JSC1305`,
    `JSC1217`, `JSC0741` and `JSC0746` ([.jsc guide](https://joust.julc.dev/languages/jsc/#what-still-needs-java)).

### 3.4 .jsc examples

All are real files from `examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/`, tested against their Java
twins. Each starts with `jsc 1` and `package org.julclang.state.examples.dsl`.

Vault: payable, a time lock, payouts.

```jsc title="examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Vault.jsc (body)"
contract Vault(maxDatumBytes = 128) {
  state { owner: Key, unlockAt: Int, total: Int }

  // Opens a vault, optionally with a first deposit; the deployer owns it.
  init(unlockAt: Int) payable {
    require(before(unlockAt), "unlockAt must be in the future")
    return { owner: caller, unlockAt, total: received }
  }

  // Anyone can add funds.
  action deposit() payable {
    require(received > 0, "deposit must be positive")
    return { ...state, total: total + received }
  }

  // The owner takes funds out once the vault is unlocked.
  action withdraw(amount: Int) only owner after unlockAt {
    require(amount > 0, "amount must be positive")
    require(amount <= total, "insufficient funds")
    pay(owner, amount)
    return { ...state, total: total - amount }
  }

  // The owner closes an unlocked vault and takes everything, deposit included.
  destroy close() only owner after unlockAt {
    pay(owner, balance)
  }

  view total(): Int = total
  view unlockAt(): Int = unlockAt
}
```

Token: unbounded balances in a `BigMap`.

```jsc title="examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Token.jsc (body)"
contract Token(maxDatumBytes = 160) {
  state { admin: Key, supply: Int, balances: BigMap<Key, Int> }

  init() {
    return { admin: caller, supply: 0, balances: BigMap.empty() }
  }

  // The admin creates new tokens for a holder.
  action mint(to: Key, amount: Int) only admin {
    require(amount > 0, "amount must be positive")
    return { ...state, supply: supply + amount, balances: balances.set(to, balances[to] + amount) }
  }

  // A holder sends tokens; an emptied balance is removed from the map (set(k, 0) removes). The recipient's balance is
  // read through the debit, so a self-transfer keeps the balance.
  action transfer(to: Key, amount: Int) {
    require(amount > 0, "amount must be positive")
    const left = balances[caller] - amount
    require(left >= 0, "insufficient balance")
    return { ...state, balances: balances.set(caller, left).set(to, balances.set(caller, left)[to] + amount) }
  }

  // A holder destroys some of their tokens.
  action burn(amount: Int) {
    const left = balances[caller] - amount
    require(amount > 0 && left >= 0, "cannot burn that much")
    return { ...state, supply: supply - amount, balances: balances.set(caller, left) }
  }

  // The admin closes the token once everything has been burned.
  destroy close() only admin {
    require(supply == 0 && balances.isEmpty, "tokens are still in circulation")
    pay(admin, balance)
  }

  view balanceOf(holder: Key): Int = balances[holder]
  view supply(): Int = supply
}
```

The map lives off chain (a Merkle Patricia Forestry trie); the datum holds its 32-byte root. Each call proves only the
keys it reads and writes, and a shared withdraw-zero verifier script checks the proofs. The runtime supplies the
proofs; your code only reads and writes the field.

Bank: owned objects beside shared state.

```jsc title="examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Bank.jsc (body)"
contract Bank(maxDatumBytes = 160) {
  state { admin: Key, paused: Bool, withdrawLimit: Int }

  owned Account { owner: Key, saved: Int }

  init(withdrawLimit: Int) {
    return { admin: caller, paused: false, withdrawLimit }
  }

  action setPaused(pause: Bool) only admin {
    return { ...state, paused: pause }
  }

  action setLimit(limit: Int) only admin {
    require(limit > 0, "limit must be positive")
    return { ...state, withdrawLimit: limit }
  }

  // Opens an account for the caller, with a first deposit.
  owned init Account.open(bank: shared) payable {
    require(!bank.paused, "the bank is paused")
    return { owner: caller, saved: received }
  }

  owned action Account.deposit() payable only owner {
    require(received > 0, "deposit must be positive")
    return { ...state, saved: saved + received }
  }

  // Takes money out, within the bank's limit, unless the bank is paused.
  owned action Account.withdraw(bank: shared, amount: Int) only owner {
    require(!bank.paused, "the bank is paused")
    require(amount > 0 && amount <= bank.withdrawLimit, "amount outside the withdrawal limit")
    require(amount <= saved, "insufficient balance")
    pay(owner, amount)
    return { ...state, saved: saved - amount }
  }

  // The owner closes the account and takes everything (works even when the bank is paused).
  owned destroy Account.close() only owner {
    pay(owner, balance)
  }

  view paused(): Bool = paused
}
```

An owned method's bare names and `only` read the object; `bank: shared` is the instance state, read by reference input,
so accounts never contend. More: most Java examples have a `.jsc` twin in `examples/dsl` (Dex, Treasury, Escrow,
Crowdfund, Pool, Oracle and others).

### 3.5 .jsc anti-patterns

Each BAD line is refused with the code shown; each GOOD one compiles.

```jsc
// BAD: reassignment (JSC0128 for let, JSC0130 for n = ...)
let n = saved
// GOOD
const n = saved + 1

// BAD: === (JSC0133)
require(caller === owner, "not the owner")
// GOOD (or simply the modifier only owner)
require(caller == owner, "not the owner")

// BAD: pays with no audience (JSC0408)
action take(amount: Int) {
  pay(caller, amount)
  return { ...state }
}
// GOOD: authorised and bounded
action take(amount: Int) only owner {
  require(amount > 0 && amount <= balance, "bad amount")
  pay(owner, amount)
  return { ...state }
}

// BAD: a time value decides (JSC0502)
require(validFrom >= deadline, "too early")
// GOOD: holds for the whole window
require(after(deadline), "too early")

// BAD: a built-in name as a state field (JSC0208)
state { owner: Key, balance: Int }
// GOOD
state { owner: Key, saved: Int }

// BAD: a BigMap bound to a const (JSC0813)
const b = balances
// GOOD: changed only as its own field
return { ...state, balances: balances.set(to, balances[to] + amount) }

// BAD: a destroy that pays nothing (JSC0409)
destroy close() only owner { require(true, "ok") }
// GOOD
destroy close() only owner { pay(owner, balance) }
```

### 3.6 .jsc errors

Diagnostics print `file.jsc:line:col: error[JSCnnnn]: message` on both build paths. Every code is in the
[diagnostics catalogue](https://github.com/bloxbean/joust/blob/main/docs/reference/jsc-2-diagnostics.md).

| Code | Message (shortened) | Fix |
|---|---|---|
| `JSC0003` | no ABI manifest ... beside this file | `joust build --accept-abi` (Gradle `acceptJscAbi`), review it, commit it |
| `JSC0002` | the ABI manifest ... differs from the committed one | an encoding changed: if intended (nothing deployed to keep), accept and commit; otherwise undo the change |
| `JSC0128`, `JSC0130`, `JSC0135` | values are immutable in .jsc | `const`, and `{ ...state, f: e }` |
| `JSC0133` | write ==: .jsc equality is always by value | `==` |
| `JSC0208` | '...' is a built-in name, so it cannot be a state field | rename the field |
| `JSC0215` | '...' is never used | use it, or remove it (checks are `require`) |
| `JSC0401` | the contract needs an init(...) | add exactly one `init` |
| `JSC0408` | ... can pay out, send, mint, burn or deposit, so it must say who may call it | `only <field>` or `open` |
| `JSC0409` | a destroy ends the instance, so it must pay out what it holds | `pay(owner, balance)` |
| `JSC0413` | pay(...) ... is allowed only in an action or destroy | move the effect into the method |
| `JSC0502` | a time value cannot decide here | `require(after(t), ...)` / `before(t)` |
| `JSC0813` | a BigMap cannot be bound to a const | change it only as its state field |
| `JSC1400` | ... is not supported by the Aiken backend yet / over the 15000-byte reference-script limit | build with JuLC (`"onchain": "julc"`, the default) |
| `JSC1401` | the Aiken compiler is missing, not configured, or not the pinned version | `npm i -D` the pinned `@aiken-lang/aiken` (create-joust adds it), or the pinned `aiken` on PATH |
| A call rejected with your `require` message | the rule failed off chain | expected: the call is invalid; nothing was signed or submitted |

## 4. Calling and testing from JavaScript

### 4.1 Offline (`npm test`)

```js title="js/create-joust/template/test/counter.test.js (excerpt)"
import { offline } from '@julclang/joust/test';
import { Counter } from '../build/joust/Counter.js';

const contracts = JSON.parse(readFileSync(new URL('../build/joust/contracts.json', import.meta.url), 'utf8'));

test('a counter: create, increment, refuse, reset, close (offline)', { timeout: 300_000 }, async () => {
  const net = await offline({ contracts });
  const owner = await net.wallet(100);
  const counter = new Counter(await net.options('app.Counter', owner));
  const { instance } = await counter.deploy(owner, {});
  await instance.increment(owner, { by: 5n });
  await instance.increment(owner, { by: 2n });
  assert.equal((await instance.state()).count, 7n);
  await assert.rejects(instance.increment(owner, { by: 0n }), /increment must be positive/);
  // Only the owner can reset or close it.
  const stranger = await net.wallet(10);
  await assert.rejects(instance.reset(stranger));
  await instance.reset(owner);
  assert.equal((await instance.state()).count, 0n);
  await assert.rejects(instance.close(stranger));
  await instance.close(owner);
  assert.equal(await instance.state(), null);
  // Every mutation of the offline attack suite (a subset of the JVM testkit's: a replaced datum, skimmed or added value,
  // a redirected state output, a dropped signer, ...) was refused by the validators.
  assert.ok(net.ledger.attacks().length > 0);
  assert.deepEqual(net.ledger.acceptedAttacks(), []);
});
```

`offline({ contracts })` is an in-memory ledger: `net.wallet(ada)` makes a funded wallet, `net.options(key, wallet)`
the client options. No DevKit and no JDK. Write one offline test per action and per rule, with a refused case for each
`require` and each modifier.

### 4.2 On Yaci DevKit

```js title="js/create-joust/template/test/devkit/counter.test.js (excerpt)"
import { generateMnemonic } from '@scure/bip39';
import { wordlist } from '@scure/bip39/wordlists/english';
import { joustRuntime, devWallet, devkitTopUp } from '@julclang/joust-runtime';
import { Counter } from '../../build/joust/Counter.js';

const read = (f) => JSON.parse(readFileSync(new URL(f, import.meta.url), 'utf8'));
const contracts = read('../../build/joust/contracts.json');
const deployed = read('../../build/joust/deployments.devkit.json');
const config = read('../../joust.config.json');

test('a counter: create, increment, refuse, close', { timeout: 300_000 }, async () => {
  const rt = joustRuntime({ chainUrl: deployed.chain, contracts, clock: deployed.clock, networkId: deployed.networkId,
    deployments: deployed.contracts, ttlMs: 20_000 });
  // A fresh DevKit wallet with 100 ADA from the faucet.
  const wallet = devWallet({ chain: rt.chain, mnemonic: generateMnemonic(wordlist, 256) });
  await devkitTopUp(wallet.address, 100, config.networks.devkit.admin, { chain: rt.chain });
  for (let i = 0; i < 30 && !(await rt.chain.utxosAt(wallet.address)).length; i++) await new Promise((r) => setTimeout(r, 1000));

  const counter = new Counter(rt.options('app.Counter'));
  const { instance } = await counter.deploy(wallet, {});
  await instance.increment(wallet, { by: 5n });
  await instance.increment(wallet, { by: 2n });
  assert.equal((await instance.state()).count, 7n);
  await assert.rejects(instance.increment(wallet, { by: 0n }), /increment must be positive/);
  await instance.close(wallet);
  assert.equal(await instance.state(), null);
```

Generated client shape (`build/joust/X.js`, typed by `X.d.ts`): `new X(options)`; `x.deploy(wallet, args)` returns
`{ instance, ... }`; `x.at(id)`; `instance.<action>(wallet, args)` with arguments by name (`Int` is a `BigInt`:
`5n`); payable calls take a third argument `{ lovelace: 5_000_000n }`; `instance.state()` (`null` once destroyed),
`instance.read()`. Owned objects: `instance.<ownedInit>(wallet, args, pay)` returns `{ object }`;
`instance.<type>(objectId)`; `instance.objects()`. Bytes and key hashes are lowercase hex strings. In a page, the
options come from `engineWorker(...)` (`@julclang/joust-runtime/page`) and a CIP-30 wallet, and every transaction is
verified against the description before the wallet signs (`VerificationError` otherwise).

## 5. Java contracts

Write Java when the user asks for it, when the project is a Java one, or for what `.jsc` cannot express (3.3, rule 17).
The model is the same as in `.jsc`; the Java names differ: `@Init` (`init`), `@Action` (`action`), `@Destroy`
(`destroy`), `@View` (`view`), `Ctx` (the built-ins `caller`, `received`, `balance`, `validFrom`, `validTo`), `Funds`
(`funds`), `Require.that` (`require`), `@SignedBy`/`@OnlyOwner` (`only`), `@ValidAfter`/`@ValidBefore`
(`after`/`before`), `MerkleMap` (`BigMap`).

### 5.1 Class shape

```java
@StateContract(maxDatumBytes = 128)          // a public top-level class
public class Counter {
    public record State(BigInteger count, byte[] owner) {}   // the state: the type @Init returns
    @Init    public static State init(Ctx ctx) { ... }                              // exactly one
    @Action  public static State increment(State s, BigInteger by) { ... }          // any number
    @Destroy public static JulcList<Payout> close(State s, Ctx ctx) { ... }         // should exist
    @View    public static BigInteger count(State s) { ... }                        // off-chain reads
}
```

- Every contract method is `public static`, not generic, uniquely named (no overloading).
- A method has exactly one kind: `@Init`, `@Action`, `@Destroy`, `@View`, `@OwnedInit`, `@OwnedAction`,
  `@OwnedDestroy`, or a purpose handler (`@Withdraw`, `@Certify`, `@Votes`, `@Propose`). Modifiers
  (`@Payable`, `@OnlyOwner`, `@SignedBy`, `@ValidAfter`, `@ValidBefore`, `@Quorum`, `@AuthorizedBy`, `@Batched`,
  `@Receives`, `@MigrateTo`, `@Admits`) go on top of a kind.
- Plain `static` helper methods without an annotation are allowed (they are compiled on chain too).
- The state record is the return type of `@Init`. Its name is free (`State`, `Pool`, ...).

### 5.2 Parameter order (enforced)

| Method | Parameters, in this order |
|---|---|
| `@Init` | [`@Params` record], arguments..., [`Ctx`], [`Funds`] |
| `@Action`, `@Destroy` | state, [`@Params` record], [`@Reads` foreign states...], arguments..., [`Ctx`], [`Funds`] |
| `@OwnedInit` | [`@Shared` state], [`@Params`], arguments..., [`Ctx`], [`Funds`] |
| `@OwnedAction`, `@OwnedDestroy` | owned record, [`@Shared` state], [`@Into` state, moves only], [`@Params`], arguments..., [`Ctx`], [`Funds`] |
| `@View` | state, arguments... (no `Ctx`) |
| `@Invariant` | state (or owned record), [`@Params` record]; returns `boolean` |

- `Ctx` is the last parameter, or the last before `Funds`. `Funds` is always last.
- `@Payable` needs `Ctx`. `@Destroy` needs `Ctx` (it must pay out `ctx.balance()`). `@Batched` needs `Ctx`.
- Arguments become redeemer fields: use `BigInteger`, `byte[]`, `boolean`, records, `JulcList<...>`. Never type an
  argument `Value` (it mis-decodes on chain): use `PlutusData` if you must.
- Reserved parameter names: `ctx` (only for the `Ctx` parameter), `maps`, `funds`, `assetsIn`; in `@Init` also `seed`
  and `instance`.
- `MerkleMap`/`MapEntry` are never parameters (only state components).

### 5.3 Return shapes (enforced)

| Kind | Returns |
|---|---|
| `@Init` | the state record (its return type defines the contract's state type) |
| `@OwnedInit` | the owned record, or a record with `state` (the owned record) and `accepted` only: a creation cannot pay out, send, mint or emit events |
| `@Action`, `@OwnedAction` | the state, or a record with `state` and any of: `payouts` (`JulcList<Payout>`), `sends` (`JulcList<Send>`), `deposits` (`JulcList<Deposit>`), `mint` (`Value`), `accepted` (`Value`), `events` (`JulcList<E>` of event records) |
| `@Destroy`, `@OwnedDestroy` | `JulcList<Payout>`, or a record **without** `state` and with at least one of `payouts`, `sends`, `deposits`, `mint` |
| `@View` | any value (not `void`) |

- Result record components must use exactly these names. Any other name is an error.
- A `@Payable` method that takes `Funds` must return a record with `accepted`: exactly the native assets it takes in.
  `accepted` without `@Payable` and `Funds` is an error.

### 5.4 `Ctx` and `Funds`

```java
public record Ctx(byte[] caller, BigInteger received, BigInteger balance, BigInteger validFrom, BigInteger validTo) {}
public record Funds(byte[] policy, byte[] self, Value received, Value held, JulcList<DepositClaim> deposits) {}
```

| Field | Meaning |
|---|---|
| `ctx.caller()` | key hash of the caller; the generated validator requires the transaction to be signed by it |
| `ctx.received()` | lovelace this call adds (zero unless `@Payable`) |
| `ctx.balance()` | in an action: the contract's lovelace before the call minus the min-ADA deposit; in a destroy: everything the UTxO holds, deposit included; zero in init |
| `ctx.validFrom()`, `ctx.validTo()` | the transaction's validity interval, POSIX ms, `[from, to)`; checked equal to the transaction's bounds, width at most `maxValidityMs` |
| `funds.policy()` | this contract's policy id (name your own tokens with it) |
| `funds.self()` | token name of what the method acts on (instance id, or object id) |
| `funds.received()` | native assets the caller adds (no lovelace), empty unless `@Payable` |
| `funds.held()` | native assets the UTxO holds before the call, without lovelace and its own thread token |
| `funds.deposits()` | deposits from other contracts, only in a `@Receives` action |

A method without `Ctx` needs no signature and is cheaper (anyone can call it).

### 5.5 `@StateContract` elements

| Element | Type | Default | Meaning |
|---|---|---|---|
| `minAda` | `long` | `0` (computed) | lovelace locked in each state UTxO; `0` computes it from `maxDatumBytes` and `assetSlots`; a value below that is an error |
| `maxDatumBytes` | `int` | `512` | largest datum allowed (16 to 8192); checked on chain and by the runtime |
| `maxValidityMs` | `long` | `3600000` | widest validity interval (at least 60000) |
| `assetSlots` | `int` | `-1` | native assets a UTxO may hold (0 to 64), for the min-ADA computation |
| `stakeSelf` | `boolean` | `false` | stake state UTxOs to the contract's own script; needs `@Withdraw` and `@Certify` handlers |

### 5.6 Annotations (all of them)

All in `org.julclang.state.api`.

| Annotation | Target | Elements | Meaning |
|---|---|---|---|
| `@StateContract` | class | see 5.5 | marks the contract |
| `@VerifyInvariant` | method | | also check an existing `@Invariant` with Z3 (next release) |
| `@ProofInvariant` | method | | proof-only predicate over one state (next release) |
| `@Ensures` | method | `String action` | proof-only postcondition over the old state, ordered arguments and new state (next release) |
| `@Init` | method | | creates an instance (exactly one per contract) |
| `@Action` | method | | a state transition |
| `@Destroy` | method | | ends the instance, burns its token, pays everything out |
| `@View` | method | | an off-chain read |
| `@Payable` | method | | the call may receive lovelace (and assets with `Funds`); needs `Ctx` |
| `@OnlyOwner` | method | | shorthand for `@SignedBy("owner")` |
| `@SignedBy` | method | `String value` | signed by the key hash in the named `byte[]` field of the current state |
| `@ValidAfter` | method | `String value` | validity interval starts at or after the time in the named state field |
| `@ValidBefore` | method | `String value` | validity interval ends at or before the time in the named state field |
| `@Quorum` | method | `String keys`, `String threshold` | M-of-N signatures: `keys` names a `JulcList<byte[]>` state field (strictly ascending), `threshold` a `BigInteger` field |
| `@AuthorizedBy` | method | `String value` | a script credential (`"params.guardian"`, a `Credential` of the params) must authorise the call through a zero withdrawal |
| `@Params` | record | | deploy-time parameters (one record per contract); each parameter set is its own script |
| `@Invariant` | method | | `static boolean` over the state (and params), checked on every output state |
| `@Owned` | record | | an owned object type: each object is its own UTxO |
| `@OwnedInit`, `@OwnedAction`, `@OwnedDestroy` | method | | create, change, close an owned object |
| `@Shared` | parameter | | the instance state, read-only by reference input, in an owned method |
| `@Into` | parameter | | marks an `@OwnedAction` as a move of the object into another instance |
| `@Admits` | method | `String value` (default `""`) | an instance `@Action` that admits a moved object (names the owned type when several have moves) |
| `@Batched` | method | `boolean only` (default `false`) | the action may also run as an intent applied by a batcher; `only = true`: only as an intent |
| `@Reads` | parameter | `String value` | another contract's state by reference input; names a `ForeignInstance` field of the params (`"params.oracle"`) |
| `@Receives` | method | | an action that takes deposits from other contracts (needs `Funds`) |
| `@MigrateTo` | method | `String value` | on an instance `@Destroy`: migrate to the successor whose policy is in the named `byte[]` field |
| `@Migrate` | method | `String from` | a creation that adopts a previous contract's instance (`from = "params.previous"`) |
| `@Withdraw`, `@Certify`, `@Votes`, `@Propose` | method | | purpose handlers: reward withdrawals, certificates, DRep votes, proposals (params-governed) |

`@SignedBy`, `@OnlyOwner`, `@ValidAfter`, `@ValidBefore`, `@Quorum` and `@AuthorizedBy` read the current state, so
they are errors on `@Init`: check `ctx.caller()` and use `Require.that` in the body instead. Full reference:
[Annotations](https://joust.julc.dev/reference/annotations/).

### 5.7 State API (signatures)

```java
// Rules
Require.that(boolean condition, String message)            // JVM: throws RequireException(message); on chain: trace + fail
// Time (against the whole validity interval)
Clock.after(Ctx ctx, BigInteger t)    // ctx.validFrom() >= t
Clock.before(Ctx ctx, BigInteger t)   // ctx.validTo() <= t
// Payouts: lovelace to a payment key hash
record Payout(byte[] to, BigInteger lovelace)
Payouts.none(); Payouts.of(byte[] to, BigInteger lovelace); Payouts.add(JulcList<Payout> p, byte[] to, BigInteger lovelace); Payouts.total(JulcList<Payout> p)
// Sends: any value, any address, any datum (needs Funds in the contract)
record Send(Address to, Value value, OutputDatum datum)
Sends.none(); Sends.of(Address to, Value value, OutputDatum datum); Sends.add(JulcList<Send> s, Address to, Value value, OutputDatum datum)
Datum.inline(PlutusData d); Datum.none()
// Native assets
Assets.none(); Assets.of(byte[] policy, byte[] name, BigInteger q); Assets.lovelace(BigInteger q)
Assets.add(Value a, Value b); Assets.subtract(Value a, Value b); Assets.quantity(Value v, byte[] policy, byte[] name)
Assets.lovelaceOf(Value v); Assets.withoutLovelace(Value v); Assets.isEmpty(Value v); Assets.covers(Value a, Value b)
// Small inline maps with byte[] keys, kept in canonical order
SortedMaps.put(JulcMap<byte[], BigInteger> m, byte[] k, BigInteger v); SortedMaps.remove(m, k); SortedMaps.getOr(m, k, BigInteger otherwise)
// Unbounded maps (MerkleMap state components)
MerkleMaps.empty(); MerkleMaps.isEmpty(MerkleMap m); MerkleMaps.contains(m, byte[] key)
MerkleMaps.get(m, byte[] key, byte[] otherwise); MerkleMaps.getInt(m, byte[] key, BigInteger otherwise)
MerkleMaps.put(m, byte[] key, byte[] value); MerkleMaps.putInt(m, byte[] key, BigInteger value); MerkleMaps.remove(m, byte[] key)
// Deposits into another contract's instance
record ForeignInstance(byte[] policy, byte[] instance)
Deposits.none(); Deposits.of(ForeignInstance target, Value value, PlutusData memo); Deposits.add(...); Deposits.lovelace(JulcList<DepositClaim> d)
```

Imports: `org.julclang.state.api.*` (one class per import), `org.julclang.core.types.JulcList` and `JulcMap`,
`org.julclang.ledger.Value`, `Address`, `Credential`, `PubKeyHash`, `OutputDatum`, `org.julclang.stdlib.lib.ByteStringLib`,
`CryptoLib`. Full reference: [State API](https://joust.julc.dev/reference/state-api/).

### 5.8 Java examples

All are real files from `examples/` in the repository, tested on the JVM, by the harness with the attack suite, and on
Yaci DevKit.

#### Counter: actions, owner, destroy, view

```java title="examples/counter/src/main/java/org/julclang/state/examples/counter/Counter.java"
package org.julclang.state.examples.counter;

import org.julclang.core.types.JulcList;
import org.julclang.state.api.Action;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.Destroy;
import org.julclang.state.api.Init;
import org.julclang.state.api.OnlyOwner;
import org.julclang.state.api.Payout;
import org.julclang.state.api.Payouts;
import org.julclang.state.api.Require;
import org.julclang.state.api.StateContract;
import org.julclang.state.api.View;

import java.math.BigInteger;

@StateContract(maxDatumBytes = 128)
public class Counter {

    public record State(BigInteger count, byte[] owner) {}

    @Init
    public static State init(Ctx ctx) {
        return new State(BigInteger.ZERO, ctx.caller());
    }

    /** Anyone can increment by a positive amount (no Ctx: no signature needed, cheaper). */
    @Action
    public static State increment(State s, BigInteger by) {
        Require.that(by.compareTo(BigInteger.ZERO) > 0, "increment must be positive");
        return new State(s.count().add(by), s.owner());
    }

    @Action
    @OnlyOwner
    public static State reset(State s) {
        return new State(BigInteger.ZERO, s.owner());
    }

    @Destroy
    @OnlyOwner
    public static JulcList<Payout> close(State s, Ctx ctx) {
        return Payouts.of(s.owner(), ctx.balance());
    }

    @View
    public static BigInteger count(State s) {
        return s.count();
    }
}
```

#### Vault: payable, time lock, payouts in a Result record

```java title="examples/vault/src/main/java/org/julclang/state/examples/vault/Vault.java (body)"
@StateContract(maxDatumBytes = 128)
public class Vault {

    public record State(byte[] owner, BigInteger unlockAt, BigInteger total) {}

    /** An action that pays out returns the next state and its payouts. */
    public record Result(State state, JulcList<Payout> payouts) {}

    @Init
    @Payable
    public static State open(BigInteger unlockAt, Ctx ctx) {
        Require.that(Clock.before(ctx, unlockAt), "unlockAt must be in the future");
        return new State(ctx.caller(), unlockAt, ctx.received());
    }

    @Action
    @Payable
    public static State deposit(State s, Ctx ctx) {
        Require.that(ctx.received().compareTo(BigInteger.ZERO) > 0, "deposit must be positive");
        return new State(s.owner(), s.unlockAt(), s.total().add(ctx.received()));
    }

    @Action
    @OnlyOwner
    @ValidAfter("unlockAt")
    public static Result withdraw(State s, BigInteger amount, Ctx ctx) {
        Require.that(amount.compareTo(BigInteger.ZERO) > 0, "amount must be positive");
        Require.that(amount.compareTo(s.total()) <= 0, "insufficient funds");
        return new Result(new State(s.owner(), s.unlockAt(), s.total().subtract(amount)), Payouts.of(s.owner(), amount));
    }

    @Destroy
    @OnlyOwner
    @ValidAfter("unlockAt")
    public static JulcList<Payout> close(State s, Ctx ctx) {
        return Payouts.of(s.owner(), ctx.balance());
    }

    @View
    public static BigInteger total(State s) {
        return s.total();
    }
}
```

#### Token: unbounded balances in a MerkleMap

```java title="examples/token/src/main/java/org/julclang/state/examples/token/Token.java (body)"
@StateContract(maxDatumBytes = 160)
public class Token {

    public record State(byte[] admin, BigInteger supply, MerkleMap balances) {}

    @Init
    public static State create(Ctx ctx) {
        return new State(ctx.caller(), BigInteger.ZERO, MerkleMaps.empty());
    }

    @Action
    @SignedBy("admin")
    public static State mint(State s, byte[] to, BigInteger amount) {
        Require.that(amount.compareTo(BigInteger.ZERO) > 0, "amount must be positive");
        BigInteger balance = MerkleMaps.getInt(s.balances(), to, BigInteger.ZERO);
        return new State(s.admin(), s.supply().add(amount), MerkleMaps.putInt(s.balances(), to, balance.add(amount)));
    }

    /** A holder sends tokens; an emptied balance is removed from the map. */
    @Action
    public static State transfer(State s, byte[] to, BigInteger amount, Ctx ctx) {
        Require.that(amount.compareTo(BigInteger.ZERO) > 0, "amount must be positive");
        BigInteger fromBalance = MerkleMaps.getInt(s.balances(), ctx.caller(), BigInteger.ZERO);
        Require.that(fromBalance.compareTo(amount) >= 0, "insufficient balance");
        BigInteger left = fromBalance.subtract(amount);
        MerkleMap debited = left.compareTo(BigInteger.ZERO) == 0
                ? MerkleMaps.remove(s.balances(), ctx.caller())
                : MerkleMaps.putInt(s.balances(), ctx.caller(), left);
        BigInteger toBalance = MerkleMaps.getInt(debited, to, BigInteger.ZERO);   // reads the debit on a self-transfer
        return new State(s.admin(), s.supply(), MerkleMaps.putInt(debited, to, toBalance.add(amount)));
    }

    /** The admin closes the token once everything has been burned. */
    @Destroy
    @SignedBy("admin")
    public static JulcList<Payout> close(State s, Ctx ctx) {
        Require.that(s.supply().compareTo(BigInteger.ZERO) == 0 && MerkleMaps.isEmpty(s.balances()),
                "tokens are still in circulation");
        return Payouts.of(s.admin(), ctx.balance());
    }

    @View
    public static BigInteger balanceOf(State s, byte[] holder) {
        return MerkleMaps.getInt(s.balances(), holder, BigInteger.ZERO);
    }
}
```

The map lives off chain (a Merkle Patricia Forestry trie); the datum holds its 32-byte root. Each call proves only the
keys it reads and writes, and a shared withdraw-zero verifier script checks the proofs. The runtime supplies the
proofs; your code only calls `MerkleMaps` helpers.

#### Bank: owned objects beside shared state

```java title="examples/bank/src/main/java/org/julclang/state/examples/bank/Bank.java (body)"
@StateContract(maxDatumBytes = 160)
public class Bank {

    public record State(byte[] admin, boolean paused, BigInteger withdrawLimit) {}

    @Owned
    public record Account(byte[] owner, BigInteger balance) {}

    public record Withdrawal(Account state, JulcList<Payout> payouts) {}

    @Init
    public static State init(BigInteger withdrawLimit, Ctx ctx) {
        return new State(ctx.caller(), false, withdrawLimit);
    }

    @Action
    @SignedBy("admin")
    public static State setPaused(State s, boolean paused) {
        return new State(s.admin(), paused, s.withdrawLimit());
    }

    /** Opens an account for the caller, with a first deposit. */
    @OwnedInit
    @Payable
    public static Account open(@Shared State bank, Ctx ctx) {
        Require.that(!bank.paused(), "the bank is paused");
        return new Account(ctx.caller(), ctx.received());
    }

    @OwnedAction
    @SignedBy("owner")
    public static Withdrawal withdraw(Account a, @Shared State bank, BigInteger amount, Ctx ctx) {
        Require.that(!bank.paused(), "the bank is paused");
        Require.that(amount.compareTo(BigInteger.ZERO) > 0 && amount.compareTo(bank.withdrawLimit()) <= 0,
                "amount outside the withdrawal limit");
        Require.that(amount.compareTo(a.balance()) <= 0, "insufficient balance");
        return new Withdrawal(new Account(a.owner(), a.balance().subtract(amount)), Payouts.of(a.owner(), amount));
    }

    /** The owner closes the account and takes everything (works even when the bank is paused). */
    @OwnedDestroy
    @SignedBy("owner")
    public static JulcList<Payout> close(Account a, Ctx ctx) {
        return Payouts.of(a.owner(), ctx.balance());
    }
}
```

Owned-object rules: each `@Owned` type needs at least one `@OwnedInit` and an `@OwnedDestroy` **without** `@Shared` (the
escape hatch: an owner can always close their object). A contract with owned objects cannot have an instance
`@Destroy`. In an owned method `@SignedBy`/`@OnlyOwner` name fields of the owned record; without one, anyone can call it
on anyone's object (the processor warns). The `@Shared` state is read by reference input, so owned objects never contend.

#### Native assets: Funds, accepted, sends, mint (Dex)

```java title="examples/dex/src/main/java/org/julclang/state/examples/dex/Dex.java (excerpt)"
@StateContract(maxDatumBytes = 256, assetSlots = 2)
public class Dex {

    public record Pool(byte[] admin, byte[] tokenPolicy, byte[] tokenName, byte[] lpName, BigInteger lpSupply) {}
    public record Moved(Pool state, JulcList<Payout> payouts, JulcList<Send> sends, Value mint, Value accepted) {}

    /** Swaps ctx.received() lovelace for at least minOut tokens. */
    @Action @Payable
    public static Moved swapAdaForToken(Pool p, BigInteger minOut, Ctx ctx, Funds funds) {
        BigInteger out = amountOut(ctx.received(), ctx.balance(), Assets.quantity(funds.held(), p.tokenPolicy(), p.tokenName()));
        Require.that(out.signum() > 0 && out.compareTo(minOut) >= 0, "slippage: output below minOut");
        return new Moved(p, Payouts.none(),
                Sends.of(wallet(ctx.caller()), Assets.of(p.tokenPolicy(), p.tokenName(), out), new OutputDatum.NoOutputDatum()),
                Assets.none(), Assets.none());
    }

    /** The enterprise address of a key: never the caller's fee-paying base address */
    static Address wallet(byte[] key) {
        return new Address(new Credential.PubKeyCredential(new PubKeyHash(key)), Optional.empty());
    }
}
```

Mint your own tokens under `funds.policy()`: positive quantities in `mint` mint, negative burn
(`Assets.subtract(Assets.none(), tokens)`). `accepted` lists exactly the native assets the call takes in.

#### Params, quorum, events, invariant (Treasury)

```java title="examples/treasury/src/main/java/org/julclang/state/examples/treasury/Treasury.java (excerpt)"
@StateContract(maxDatumBytes = 640)
public class Treasury {
    @Params
    public record Config(Credential guardian, BigInteger maxPayout) {}

    public record State(JulcList<byte[]> council, BigInteger quorum, boolean frozen) {}

    public sealed interface Event permits Paid, CouncilChanged, Frozen {}
    public record Paid(byte[] to, BigInteger amount) implements Event {}
    public record CouncilChanged(BigInteger members, BigInteger quorum) implements Event {}
    public record Frozen(boolean frozen) implements Event {}

    public record Spent(State state, JulcList<Payout> payouts, JulcList<Event> events) {}
    public record Changed(State state, JulcList<Event> events) {}

    @Init @Payable
    public static State open(Config cfg, JulcList<byte[]> council, BigInteger quorum, Ctx ctx) {
        return new State(council, quorum, false);
    }

    @Action @Quorum(keys = "council", threshold = "quorum")
    public static Spent pay(State s, Config cfg, byte[] to, BigInteger amount, Ctx ctx) {
        Require.that(!s.frozen(), "the treasury is frozen");
        Require.that(amount.signum() > 0 && amount.compareTo(cfg.maxPayout()) <= 0, "amount out of range");
        Require.that(amount.compareTo(ctx.balance()) <= 0, "not enough funds");
        JulcList<Event> none = JulcList.empty();
        return new Spent(s, Payouts.of(to, amount), none.prepend(new Paid(to, amount)));
    }

    @Action @AuthorizedBy("params.guardian")
    public static Changed freeze(State s, boolean frozen) {
        JulcList<Event> none = JulcList.empty();
        return new Changed(new State(s.council(), s.quorum(), frozen), none.prepend(new Frozen(frozen)));
    }

    @Invariant
    public static boolean reachable(State s) {
        return s.quorum().signum() > 0 && s.quorum().compareTo(BigInteger.valueOf(s.council().size())) <= 0;
    }
}
```

### 5.9 Java rules (MUST)

#### The JuLC subset (contract code compiles to UPLC)

1. Integers are `BigInteger`. Never `int`, `long`, `short`, `byte`, `double`, `float`, `Integer`, `Long`, and never
   `intValue()`/`longValue()`: the processor's lint rejects them ("fixed-width numbers diverge between the JVM and
   on-chain. Use BigInteger"). Compare with `compareTo`/`signum`, never `==`. Constants: `BigInteger.ZERO`, `ONE`,
   `TWO`, `TEN`, `BigInteger.valueOf(997)`.
2. Data types are `record`s and `sealed interface`s with record variants. No classes with fields, no generic records,
   no enums in contract types.
3. Locals are immutable (declare a new local instead of reassigning); only loop accumulators may be reassigned.
4. No `throw`, `try`/`catch`, `null`, reflection, streams, lambdas stored in variables, `Function.apply`, varargs.
5. Call static methods through the imported simple class name (`MerkleMaps.getInt(...)`, not a fully qualified name).
6. Read a component of a call's result through a typed local: `Account a = f(x); a.balance()`, not `f(x).balance()`.
7. An empty list or map goes into a typed local first: `JulcList<Event> none = JulcList.empty();`,
   `JulcMap<byte[], BigInteger> none = JulcMap.empty();`.
8. `byte[]` is a bytestring; `boolean` and `String` (messages) are fine.

#### JOUST rules

1. **Never compare `byte[]` with `==` or `.equals`.** On chain they compare bytes, on the JVM references: the two runs
   disagree. Use `ByteStringLib.equals(a, b)` (`org.julclang.stdlib.lib.ByteStringLib`).
2. **Every rule is `Require.that(cond, "message")`.** Use a literal message; it is what the client reports.
3. **Exactly one `@Init`**, returning the state record.
4. **Write a `@Destroy`** (or owned objects with `@OwnedDestroy`): otherwise every instance's min-ADA deposit is locked
   forever (the processor warns). A destroy pays out everything: `Payouts.of(owner, ctx.balance())`.
5. **Pay out only what the contract holds.** Check `amount <= ctx.balance()` (or a tracked total), and authorise who
   may take it (`@OnlyOwner`, `@SignedBy`, `@Quorum`, or a `ctx.caller()` check).
6. **A method without `Ctx` can be called by anyone, unsigned.** Add `Ctx` (and an authorisation) when the caller matters.
7. **Time:** use `Clock.after(ctx, t)` / `Clock.before(ctx, t)` or `@ValidAfter`/`@ValidBefore`; they hold for the
   whole validity window. Never compare `validFrom`/`validTo` by hand in a way that holds only for part of it.
8. **Inline maps in the state** (`JulcMap<byte[], BigInteger>`) must stay in canonical key order: always update them
   with `SortedMaps.put/remove/getOr`. Never `JulcMap.insert` (it prepends, duplicates stay) and never
   `getOrDefault` (not on chain). The runtime refuses a non-canonical state.
9. **MerkleMap rules:** a `MerkleMap` (or `MapEntry`) only as a direct component of the state record or an owned record;
   create with `MerkleMaps.empty()`; read and write only through `MerkleMaps` helpers; never construct one, never pass
   one as an argument, never read `.reads()`, `.writes()` or `.root()`. A `@Destroy` should check
   `MerkleMaps.isEmpty(...)` (the processor warns). Not combinable with `@Batched`, `@Invariant`, `@Reads` of map
   state, `@Migrate`/`@MigrateTo`, or instance-level maps beside owned objects.
10. **Size:** set `maxDatumBytes` to the largest state you allow; a state that grows past it fails (on the JVM first).
    Keep scripts well under the 16 KB transaction limit (several owned types plus moves plus maps exceeded it).
11. **Payouts go to key hashes** (paid to the key's enterprise address). A `Send` to a person must use an enterprise
    address (`new Address(new Credential.PubKeyCredential(new PubKeyHash(key)), Optional.empty())`), never the
    caller's fee-paying base address.
12. **`@Batched` actions** need `Ctx`; `ctx.caller()` is the intent's owner. They cannot use `@SignedBy`, `@OnlyOwner`,
    `@ValidAfter`, `@ValidBefore`, `@Quorum`, `@AuthorizedBy`, events, params, `@Reads`, `Funds`, sends or mint.
    The batcher picks the order and time: take bounds (a minimum out, a maximum price) as arguments and check them. A
    batch holds about 8 intents.
13. **`@Params`** is one record per contract; a method takes it right after the state (first in `@Init`). `@Quorum`
    key lists must be strictly ascending.
14. **Native assets:** a native `Value` cannot be a loop accumulator (use recursion). Do not cast a record to
    `PlutusData` (`(PlutusData) (Object) r` throws on the JVM); build data with `Builtins.constrData`/`bData`/`iData`.
15. **Do not name** a method like a generated client member, or a parameter `maps`, `funds`, `assetsIn`
    (or `seed`/`instance` in `@Init`); rename when the processor says so.
16. **Contracts with `@Votes` or `@Propose`** need `-Ajulc.blueprint=false`.

### 5.10 Java anti-patterns

```java
// BAD: fixed-width numbers (rejected by the lint)
int count = s.count().intValue() + 1;
// GOOD
BigInteger count = s.count().add(BigInteger.ONE);

// BAD: reference comparison on the JVM, byte comparison on chain
Require.that(ctx.caller() == s.owner(), "not the owner");
Require.that(Arrays.equals(ctx.caller(), s.owner()), "not the owner");   // not on chain
// GOOD (or simply @OnlyOwner)
Require.that(ByteStringLib.equals(ctx.caller(), s.owner()), "not the owner");

// BAD: exceptions
if (amount.signum() <= 0) throw new IllegalArgumentException("bad amount");
// GOOD
Require.that(amount.signum() > 0, "amount must be positive");

// BAD: reassigning a local
BigInteger total = s.total();
total = total.add(ctx.received());
// GOOD
BigInteger total = s.total().add(ctx.received());

// BAD: insert prepends and keeps duplicates; key order is not canonical
JulcMap<byte[], BigInteger> backers = s.backers().insert(ctx.caller(), amount);
// GOOD
JulcMap<byte[], BigInteger> backers = SortedMaps.put(s.backers(), ctx.caller(), amount);

// BAD: a MerkleMap passed in, or its internals read
public static State load(State s, MerkleMap balances) { ... }
byte[] root = s.balances().root();
// GOOD: only MerkleMaps helpers on the state's own component
BigInteger b = MerkleMaps.getInt(s.balances(), who, BigInteger.ZERO);

// BAD: paying out with no limit and no authorisation
@Action public static Result take(State s, BigInteger amount, Ctx ctx) {
    return new Result(s, Payouts.of(ctx.caller(), amount));
}
// GOOD: authorised and bounded
@Action @OnlyOwner public static Result take(State s, BigInteger amount, Ctx ctx) {
    Require.that(amount.signum() > 0 && amount.compareTo(ctx.balance()) <= 0, "bad amount");
    return new Result(s, Payouts.of(s.owner(), amount));
}

// BAD: deadline compared against one end of the window only by hand
Require.that(ctx.validTo().compareTo(s.deadline()) > 0, "too early");
// GOOD
Require.that(Clock.after(ctx, s.deadline()), "too early");

// BAD: a creation guarded by a state-reading annotation (there is no state yet)
@Init @OnlyOwner public static State init(Ctx ctx) { ... }
// GOOD: the creator becomes the owner
@Init public static State init(Ctx ctx) { return new State(BigInteger.ZERO, ctx.caller()); }
```

### 5.11 Calling and testing from Java

```java title="examples/counter (CounterApp.java and CounterTest.java, excerpts)"
CounterClient counter = CounterClient.deploy(runtime, alice);       // runs Counter.init on the JVM, then submits
counter.increment(bob, BigInteger.valueOf(5));
try {
    counter.reset(bob);   // not the owner: rejected on the JVM, nothing is submitted
} catch (RequireException e) { ... }
var closed = counter.close(alice);                                   // closed.txHash(), closed.payouts()

// Tests: the compiled validator, against runtime-shaped transactions, plus the attack suite
final StateHarness<Counter.State> h = StateHarness.of(CounterClient.SPEC);
var live = h.live(new Counter.State(BigInteger.valueOf(3), ALICE), BigInteger.ZERO);
var next = Counter.increment(live.state(), BigInteger.TEN);
var tx = h.act(live, new CounterValidator.Increment(BigInteger.TEN), next, null, null);
h.assertAccepted(tx);
Attacks.assertAllRejected(h, tx);
h.assertRejected(h.act(live, new CounterValidator.Increment(BigInteger.TEN), new Counter.State(BigInteger.valueOf(999), ALICE), null, null), "wrong next state");
```

A payable creation takes the lovelace last: `VaultClient.deploy(runtime, alice, unlockAt, tenAda)`,
`vault.deposit(bob, fiveAda)`.

### 5.12 Java errors

| Message (or symptom) | Cause | Fix |
|---|---|---|
| `'int' in a @StateContract ... Use BigInteger` / `fixed-width arithmetic` | `int`/`long`/`double` or `intValue()` in contract code | Use `BigInteger` everywhere |
| `a @StateContract needs exactly one @Init method, found N` | none or several `@Init` | Exactly one `@Init` |
| `@Init must return the state record` | `@Init` returns something else | Return the state record (it defines the state type) |
| `contract methods must be public static` | instance method or not public | `public static` |
| `contract method names must be unique (no overloading)` | overloads | Rename |
| `@Action must return the state (...) or a record with a 'state' component and any of ...` | wrong return type or component name | Return the state or a record with the exact component names |
| `@Destroy needs a Ctx parameter` | destroy without `Ctx` | Add `Ctx ctx` last; pay out `ctx.balance()` |
| `@Payable needs a Ctx parameter, to read ctx.received()` | `@Payable` without `Ctx` | Add `Ctx ctx` |
| `Ctx must be the last parameter, or the last before Funds` | parameter order | Move `Ctx` to the end (before `Funds`) |
| `only the first parameter may be the state` | the state passed twice or late | The state is parameter 1 |
| `@SignedBy, @OnlyOwner, @ValidAfter and @ValidBefore check the current state, which @Init does not have` | auth annotation on `@Init` | Use `ctx.caller()` and `Require.that` in the body |
| `a @Payable method with Funds must return a record with 'accepted' (Value)` | asset-aware payable method | Add an `accepted` component listing the assets taken in |
| `a MerkleMap or MapEntry can only be a component of the state record` | map passed as an argument | Keep maps in the state |
| `MerkleMap.root() in a @StateContract` | internals read | Use `MerkleMaps` helpers |
| `@Batched cannot use @SignedBy, @OnlyOwner, @ValidAfter or @ValidBefore` | batched action with auth or time annotations | Check `ctx.caller()` and `Clock` in the body |
| `@Batched actions and MerkleMap state cannot be combined yet` | batching plus maps | Choose one |
| `@StateContract(minAda = N) is below the M lovelace a state UTxO with a K-byte datum needs` | `minAda` too low | Remove `minAda` (computed) or raise it |
| `owned objects of type X need an escape hatch: an @OwnedDestroy on X without @Shared` | no unconditional close | Add an `@OwnedDestroy` that does not take `@Shared` |
| `a contract with @Owned objects cannot @Destroy its instance` | instance destroy plus owned objects | Remove the instance `@Destroy` |
| Warning: `this @StateContract has no @Destroy method` | instances can never end | Add a `@Destroy` |
| `RequireException: <your message>` (JVM, before submitting) | a rule failed off chain | Expected: the call is invalid; nothing was submitted |
| `the new state is N bytes, over X's maxDatumBytes (M)` | state too large | Raise `maxDatumBytes` or bound the state |
| `the new X state contains a map whose keys are not in canonical order` | inline map built without `SortedMaps` | Use `SortedMaps.put/remove` |
| Works on the JVM, fails on chain on a `byte[]` check | `==`/`.equals` on `byte[]` | `ByteStringLib.equals` |
| `Undefined variable: OutputLib` (or another stdlib class) | a rebuilt `julc-state-api` jar on the processor path of a long-lived Gradle daemon hid the library sources | Put the API on the processor path through the `onchainSources` directory artifact (in the JOUST build), not the plain jar; `./gradlew --stop` |
| `PastHorizon` on Yaci DevKit | validity interval beyond the DevKit's short horizon | Keep the TTL short (the DevKit runtime uses 20 s, `ttlMs: 20_000` in JS) |

More: [Troubleshooting](https://joust.julc.dev/reference/troubleshooting/).

## 6. Checklist before submitting code

For `.jsc`:
1. Is every value bound once with `const` (no `let`, no reassignment), and is every `const` used?
2. Is every rule a `require(cond, "literal message")`?
3. Is there exactly one `init`, returning every state field, and a `destroy` (or an owned escape hatch) that pays out?
4. Does every method that can pay, send, mint, burn or deposit say `only <field>` or `open`, and is every amount
   bounded by what the contract holds?
5. Are times compared only with `after`/`before` (in a `require`, or as modifiers)?
6. Is no state field named after a built-in (`balance`, `caller`, `received`, ...)?
7. Is every `BigMap` changed only as its own state field?
8. Is `<Contract>.abi.json` accepted and committed beside the `.jsc` file?
9. Does every keyword, `std` function and modifier you used appear in section 3 (or in the
   [.jsc reference](https://joust.julc.dev/languages/jsc-reference/))?

For Java:
1. Is every number `BigInteger`, compared with `compareTo`/`signum`?
2. Is every `byte[]` comparison `ByteStringLib.equals`?
3. Is every rule a `Require.that(cond, "literal message")`, with no `throw`, `null` or `try`?
4. Are all locals assigned once (loop accumulators aside)?
5. Is there exactly one `@Init`, returning the state record, and a `@Destroy` (or owned escape hatches)?
6. Do parameters follow the order: state, [params], [reads], arguments, [`Ctx`], [`Funds`]? Does every `@Payable`,
   `@Destroy` and `@Batched` method take `Ctx`?
7. Does each action return the state, or a record whose component names are exactly `state`, `payouts`, `sends`,
   `deposits`, `mint`, `accepted`, `events`?
8. Is every payout authorised and bounded by what the contract holds?
9. Are inline state maps updated only through `SortedMaps`, and MerkleMaps only through `MerkleMaps`?
10. Does every annotation, class and method you used appear in sections 5.6 and 5.7 (or in `/ai/catalog.json`)?

For both:
1. Is `maxDatumBytes` large enough for the largest state the rules allow?
2. Did you write a test for each method and each rule, with a refused case per rule? (`.jsc` and npm: offline tests run
   by `npm test`; Java: JVM tests and, with `julc-state-testkit`, harness tests with `Attacks.assertAllRejected`.)
3. Did you run the build and the tests: `npm test` (it builds first), or `./gradlew build`?

If any answer is no, fix the code before you present it.
