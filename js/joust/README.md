# @julclang/joust

JOUST for JavaScript and TypeScript developers (ADR-0015): Cardano state contracts written in Java (`.java`) or
JOUST's DSL (`.jsc`), built with npm only. No JDK, JRE or GraalVM: the compiler runs as a Wasm engine.

```sh
npm create joust my-app && cd my-app && npm install
npx joust build      # contracts/ -> build/joust/ (validators, descriptions, typed clients, contracts.json)
npx joust test       # build, then test/*.test.js offline (an in-memory ledger: @julclang/joust/test)
npx joust deploy     # publishes the reference scripts; writes build/joust/deployments.<network>.json
npx joust playground # build, then a browser playground: every contract, test identities, an offline ledger
```

A `.jsc` contract's ABI manifest (`<Contract>.abi.json`, beside it) is committed; a build whose manifest is missing or
different fails until it is accepted with `joust build --accept-abi` (ADR-0018 D12). A build warns when a recorded
deployment's script is not the one it produces (a changed contract: earlier instances stay on the old one).

npm packages can ship on-chain libraries under `joust-lib/` (`.jsc` libraries, imported as `"@acme/fees/fees.jsc"`, and
Java library sources, imported with `java:` or by a hand-written Java contract). `joust.lock`, committed at the
project's root, pins each one the build uses by the hash of its on-chain sources (a Java library's: its source closure,
the only part of a package the build compiles); a build with a library that is not pinned, or that changed, fails until
it is accepted with `joust build --accept-lock` (ADR-0018 J12). `joust build --traces` keeps the contracts' traces in the scripts.

## Scenario regression tests

Save a Playground **Export scenario** download under `scenarios/` or use the starter Counter fixture.

```sh
npx joust scenario replay scenarios/counter.json
npx joust scenario test --coverage
```

The suite runs each JSON file in that directory and its subdirectories on a fresh offline ledger.
It checks confirmations and the stage and code of expected refusals. Add `"expectState": { "count": "5" }`
to a confirmed step to check selected instance fields. Mismatches fail the command and identify the file
and step. Use the default `build/joust` output directory for the npm dev host. For Gradle projects,
use `joust scenario test` through the native CLI.

### Compare transaction costs

Run the same fixture before and after changing a validator. Save the first JSON report outside the
scenario directory.

```sh
npx joust scenario test --profile
cp build/joust/joust.costs.json baseline.json
# Change the contract, then replay the same calls.
npx joust scenario test --compare baseline.json
```

Open `build/joust/joust.costs.html` for the comparison. Each confirmed step lists the fee in lovelace,
the signed transaction and validator sizes in bytes, and the CPU steps and memory units consumed
by all scripts. The declared budgets show how much execution the transaction allowed. The reference
script fee is already part of the total fee. The report excludes setup transactions and refused calls.

Matching uses the fixture filename, identity labels, clock, symbolic inputs, call sequence and step
number. Keep fixture names distinct. A changed exercise shows **no match**. A positive difference
means the new run cost more. Wallets are fresh on each run and ledger parameters may change, so
treat small differences as measurements of these two simulations. Use `joust` in Gradle projects.

## Reviewing a JSC upgrade

Run `npx joust abi diff app.Counter --upgrade --out review.json` in an npm project. This compiles in memory,
shows which sections of the local ABI manifest changed and compares the candidate script against current
and superseded records under the configured output directory. The optional JSON report includes an
`upgrade` field. The command does not deploy or accept an ABI.

Check every changed datum, redeemer and referenced type against the instances you plan to keep using.
A matching script digest covers the code before parameters are applied. Older records without a digest
can only be compared by policy for scripts without parameters. Unknown results require manual review.
Deployments do not store historical ABI manifests, so the local diff alone cannot establish compatibility.

## Browsing deployments and instance history

```sh
npx joust explore app.Counter --output deployments.html
npx joust explore app.Counter --network preview --instance "$POLICY$INSTANCE_ID" --output history.html
```

The first command reads local records from the npm project's output directory and works offline.
Open the report in a browser to see addresses, policies, reference transactions and superseded scripts.
A network filter alone stays offline. With `--instance`, JOUST reads the selected network's Blockfrost-style
API and lists transactions moving the instance token in chronological order. Use the 56-character policy
ID and 64-character instance ID together, in lowercase hex. For a single recorded policy the instance ID
alone works. The indexer may lag. The history shows token movements without inferring the action or state.
Transaction links use the network's configured explorer. No wallet is needed.

## Transition coverage

Run `npx joust test --coverage` in an npm project. Each run starts fresh and combines all its
`@julclang/joust/test` offline ledgers. Each declared creation, update, close or owned/keyed operation
counts once when its transaction is applied. The total includes contracts that no test used. Views and
non-spending purposes are excluded. A refused preparation or submission appears separately, and a
declined wallet review earns no credit. For a composed transaction the outcome applies to each call.
This measures exercised methods, leaving input ranges, assertions and branches for your tests to check.

Open `build/joust/joust.coverage.html` offline or load `joust.coverage.json` under **Transitions → Load test JSON**
in the Playground. Both files follow the configured output directory. To include another run, save its JSON
and use `npx joust test --merge-coverage saved.json`. The contract set, scripts and signatures must match.
Counts add across reports. Only use each run once.

For CI, `npx joust test --min-coverage 80` enables the reports and fails below 80% across the project.
Use 0–100 with up to two decimal places. The exact fraction decides the result, and a positive minimum
requires at least one declared transition. Failed tests always fail the command.

## `joust verify` (preview)

Install the optional `@julclang/joust-proof` development dependency at the exact version of `@julclang/joust`.
The CLI compares a digest of the runner and interpreter against its engine metadata.
For verification, install a JDK 25 distribution
and a Z3 release and put `java` and `z3` on `PATH`. Ordinary npm builds still run without either. Pin
`@julclang/joust` in the npm lockfile and pin the JDK and Z3 distributions in CI. Set `JOUST_Z3_VERSION` to
the exact numeric solver version you installed, for example `4.13.0`.

```sh
npm i -D --save-exact "@julclang/joust-proof@$(node -p "require('./node_modules/@julclang/joust/package.json').version")"
npx joust verify                                      # every declared verification request
npx joust build --verify                              # same checked build and verification
npx joust verify --property demo.Counter/invariant/nonNegative
npx joust verify --backend z3 --expected required.json
```

For JSC, use `verify invariant` or a `verify action` block. In the Java preview, mark an existing
`@Invariant` with `@VerifyInvariant`, or add a proof-only `@ProofInvariant` or `@Ensures(action = "increment")`
method. The Java verifier reads attributed source and replays the translated model without running user classes.

JSC verification follows the project's `onchain` setting (`julc` or `aiken`). The solver checks
the JSC source model. The report identifies the compiler backend and the script built for that run.
To try it, add this declaration inside the JSC template's Counter and run `npx joust verify`.

```text
verify action increment {
  ensures grows = next.count > old.count
}
```

Both commands check the ABI and library lock before invoking the verifier. Review and accept changes separately.
Repeat `--property` to select exact IDs, including a named runtime invariant. This produces a partial run.
`--assurance high` also requires a proof of the compiled script. This mode currently fails on both backends.
Read the report under `build/joust/verification/run-*/`. After reviewing a successful run, commit a copy
of its `inventory.json` and pass its path to `--expected` to catch changes in CI. A source proof concerns
the model described in the report. Empty selections, inconclusive checks and failed checks exit nonzero.

## `joust-host --stdio`

An IDE or another protocol-1 client can launch the dev host after `joust build`. Run the installed entry from the project root.

```sh
node node_modules/@julclang/joust/bin/joust-host.js --stdio
```

The client sends the build fingerprint, network, clock and limits in `initialize` and answers `chain/read` requests. The host loads the build and runtime engine into a worker, returns unsigned transactions, and reports diagnostics on stderr. Its `view` method reads instance state. Named views require the JVM host. The client owns signing, submission and the recovery journal. [Launch, digest and wire protocol](../../docs/protocol/dev-host-1.md#npm-host).

## The build engine's limits

`joust build` (and `joust dev`) runs the compiler engine on a worker thread with these limits, set in the environment;
an invalid value fails the build with the variable's name. `buildInWorker({ files, limits })` (exported) takes the same
limits as `{ stackMb, memoryMb, timeoutS }`, in the same ranges.

| Variable | Range | Default | What |
|---|---|---|---|
| `JOUST_ENGINE_STACK_MB` | 8–1024 | 8 | the worker's stack (large contracts recurse deeply in the compiler) |
| `JOUST_ENGINE_MEMORY_MB` | 256–65536 | 4096 | the worker's heap; a build that needs more fails with an out-of-memory error |
| `JOUST_ENGINE_TIMEOUT_S` | 1–86400 | 600 | one build's time, from when the worker starts it; past it the worker is stopped |

The engine runs in a host process of its own, started without the command line's Node flags and with `NODE_OPTIONS`
read as Node reads it and written back without its heap flags (`--max-old-space-size`, `--max-heap-size`, however
spelled or quoted). Every other option, preloads included (`--require`, `--import`: Yarn PnP, loaders), reaches the
host exactly as given. On Windows, which reads the environment ignoring case, every case variant of the variable is
replaced; elsewhere only `NODE_OPTIONS` itself is. So no inherited flag sets the worker's heap:
`JOUST_ENGINE_MEMORY_MB` is what V8 applies, and the host measures it before any build, refusing to build if it is not.
`loadToolchain()` runs builds on the caller's thread, which needs a stack of at
least 8 MB; `buildInWorker` provides one. On Node 22 the engines turn on Wasm exception references
(`--experimental-wasm-exnref`) themselves; newer Node has them on by default, and the flag is not set there (it would only print a warning).

## `joust playground`

```sh
npx joust playground                 # build, then open the playground (offline: an in-memory ledger, no node)
npx joust playground --no-open --port 5180
npx joust playground --mode devkit   # the same page on Yaci DevKit: test identities, Connect wallet (CIP-30)
```

A generated page for every contract the project builds, Java or `.jsc`, with no page or client code to write
(ADR-0024). It runs **offline**: an in-memory ledger (`@julclang/joust/test`'s) that checks the node's phase-1 rules it
models and evaluates the scripts with JuLC's VM, with the attack suite on every script transaction (a toggle in the
banner). It never attaches to or starts a network. `--mode devkit` runs the same page on a Yaci DevKit (below).

The same command works in a **Gradle project** (ADR-0024 M2): with the native `joust`, `joust playground` in a Gradle
build runs `./gradlew build joustHostSpec` (the build's own gates: `checkJscAbi`, the lock check; the playground never
accepts a change, so `--accept-abi` and `--accept-lock` are refused there: use `./gradlew acceptJscAbi` or
`./gradlew acceptJoustLock`), then the JVM dev host on a private, verified copy of the build (the snapshot whose digest
`joustHostSpec` recorded). The wrapper is the build's own (the nearest settings file's directory, looking only through
directories you own or list in `JOUST_SAFE_DIRS`, else the project's), and the JDK the spec names must be a JDK 25+
(its `release` file). Prerequisites: Node.js 22+ besides the project's JDK 25. The native `joust` runs a
`@julclang/joust` of its own version, never the project's: the first `joust playground` installs it with npm into
`~/.joust/playground/<version>` (npm checks the package's published integrity; no install script runs), later runs use
that copy, only while it is yours and private (mode 0700, no links) and complete for that version. The page is the same in every combination of Java or `.jsc` and npm or Gradle; the JVM host also runs named
views (on npm the page says views are not available). A rebuild during a session (`./gradlew build joustHostSpec`) marks
it stale; a new session runs the build again and uses the new snapshot.

### Transitions

Choose a contract and switch from **Operations** to **Transitions**. Follow a labelled arrow or select a method
to open its existing form. Only **Review** starts a call. On Counter, increment and reset both loop back to the
same live instance. Closing ends that instance. Owned and keyed objects have their own operations.

The diagram shows declared calls. It cannot infer every condition in the implementation or guarantee that a call
will succeed. **Recent calls** filters the session's last 20 attempts by contract. Expand a row to compare observed
instance values where available (up to 4,096 characters each). The normal review shows predicted changes before
signing. Use **History** for settlement, especially on DevKit. A new session or ledger reset clears the list.

Choose **Download HTML** to share the diagram, operation names, arguments and declared policies.
Follow the section links to the state fields or expand a method to inspect its inputs, redeemer
constructor, declared outputs and signer requirements. The file works offline, including its links. It omits session history, ledger data, network configuration and scripts.

From an npm project you can also run the following command.

```bash
npx joust visualize app.Counter --output counter.html
```

A simple name like `Counter` works when unique. The npm command compiles the current sources in memory,
as `abi diff` does. This previews the declaration even for an unaccepted ABI change. It does not accept changes
or write build artifacts. The output path is relative to the project root. An existing regular HTML file is replaced.

From a Gradle project use `joust visualize app.Counter --output counter.html`. The native CLI reuses the
Playground's versioned npm package and Node.js requirement. It runs the project's `./gradlew build joustHostSpec`,
including the ABI and lock checks, then reads descriptions from the same verified snapshot as the Playground.
The snapshot is released after reading. No browser, server or wallet is needed.

### A two-identity Counter walkthrough

1. `npx joust playground` builds through the usual gates (a changed `.jsc` ABI or `joust.lock` fails unless
   `--accept-abi` or `--accept-lock` is given) and opens the page. Alice, Bob and Carol are created in the page with
   1,000 ADA each.
2. Choose **Counter**. Each call the contract has is listed. One the dev host does not serve is shown disabled with its
   code: on npm, named views say `unsupported: views`.
3. As Alice, **init**. The first use publishes the contract's reference script. Each transaction is shown for review
   (fee, validity, required signers, the predicted state), signed by Alice only after **Approve**, submitted and
   confirmed. The history shows how many attacks ran and whether the scripts accepted any.
4. As Alice, **increment** by 5: the instance shows `count: 5`.
5. Choose Bob and **reset** Alice's counter: refused at stage `host` (`must be called by the key in 'owner'`), and
   nothing is signed.
6. **Advance time** moves the ledger's clock. **Reset ledger** starts a new ledger and dev host with the same identities.

How it works: the playground server launches the project's dev host (`joust-host --stdio`, protocol 1) and answers its
chain reads from the ledger. The page renders what the host describes, checks every body itself before an identity signs it
(protocol 1's D13 rules, as the conformance kit's reference checker decides them: `verifyHostResult` in
`@julclang/state-client`, plus the page verifier; publications included), shows for review what the body itself says
(fee, what the signer pays in all, validity, signers, outputs, and the state before, from the chain, and after, from
the body; the dev host's own prediction is folded apart and not used), and asks the server to submit. If a submission's
answer is lost, the page looks the transaction up in the session's history; if it is not there, it is shown as
"outcome unknown" (check the history before trying again). Keys never leave the page: the
server learns addresses only. A reload starts a new session with new identities.

The server listens on `127.0.0.1` only. Every request needs a per-run session token, and requests with another `Host`
or `Origin` are refused. The token is never in a URL, a file or a log line: the page pairs once. The command opens the
page through a private launcher file whose link carries a single-use pairing code (valid ten minutes); the page trades
it for the token and the code is spent (the launcher file is removed then). With `--no-open`, or when no browser can be
opened, the command prints such a single-use link instead. A spent or expired link pairs nothing: run `joust playground`
again. A paired tab keeps working across reloads.

What offline success means: the dev host built the transaction with this project's JOUST, the page's checks passed, the
ledger's modelled rules passed and the scripts accepted it. It is not a node's acceptance. The ledger refuses votes,
proposals, treasury donations and every certificate but stake (de)registration as `NotModelled` ("not modelled offline:
try DevKit"), and does not model rewards or collateral loss.

Supported: init, actions, destroy and owned calls; keyed calls; `@Quorum` calls; sends; MerkleMap contracts. Argument
forms cover integers, bytes (with a UTF-8 helper and identities' key hashes), Bool, Optional, records and sum types, lists,
maps with integer or byte-string keys, and Values, plus an asset offer for calls that take assets (`<policy>.<asset name>
<quantity>` per line). Anything else (untyped Plutus data, other map keys) is shown as UNSUPPORTED with the argument's
path. Calls the dev host refuses (`params`, `authorizedBy`, `unverifiable`: `@Params` contracts and governor-authorized
calls wait for ADR-0023) are shown disabled with the host's code.

- **Sends and MerkleMaps.** JOUST's shared output and map verifiers are anchored in the pinned build, like the contract's
  own script: a Gradle build's from its snapshot's julc-state-verifier entry, an npm build's from its runtime engine. A
  MerkleMap call's claims and their Merkle Patricia Forestry proofs are checked before signing, as the protocol's
  reference checker checks them. A send to an identity's key (`ctx.caller()`) lands at its enterprise address, which is the
  identity's own address, so it shows in the identity's balance.
- **`@Quorum`.** The call's card lists the other identities as co-signers. The caller approves and signs, then each
  co-signer approves the same checked body and adds its signature. Co-signers are this page's identities (a connected
  CIP-30 wallet cannot be one; sign a quorum call as an identity).
- **Keyed calls (ADR-0016).** Before its first request, each keyed operation (including a keyed contract's creation) gets
  a designated input: a lovelace-only output of at least 5 ADA at the payer that no other pending operation holds. It is
  committed with the operation record, keyed by the chain (a DevKit's genesis start time; never the build, so a rebuild
  does not hide a pending operation). Every attempt's checked hash and expiry are journaled before the body leaves the
  page (before a CIP-30 wallet sees it), and kept across signing errors and reloads. On DevKit the records live in
  IndexedDB and a write that does not commit stops the call; offline they live in page memory (they end with the
  session). Keyed calls are made by the page's identities; from a connected CIP-30 wallet they are not supported yet
  (shown disabled: a wallet may change its address between tries, which recovery cannot follow yet). On "may have
  landed" the page asks the chain about the recorded attempts: one final on the chain closes the operation (it is
  shown until you start another), one included but not final yet waits; one that can still land waits; when none is on the chain and none can land any more, the pending keyed
  operations panel asks you to acknowledge it before a new designation is chosen. A cooldown is shown as "prepare again
  at slot N" (offline, advance time); on DevKit a keyed window may start ahead (up to 60 slots) within the stability
  window.
- **Scenarios (D10).** "Export scenario" saves an offline session's calls as JSON: identities as labels,
  key hashes and created ids as symbols, the offline clock's origin and slot length, no keys, mnemonics or transaction
  bytes. Files over 1 MiB are refused. "Import scenario" replays one in a
  fresh offline session on the scenario's own clock (so a deadline in it means what it meant) with new identities, running every step through the same checks (without the review panel), and
  reports which steps had the same outcome. A scenario from another build is replayed with a warning naming the
  contracts whose scripts differ. A replay keeps each argument's positions and roles (a map entry stays key and
  value); it re-sorts only a @Quorum's key list (an argument named like a method's `@Quorum(keys = …)` field, and the
  co-signers) and puts map arguments back in canonical key order. Calls signed by a CIP-30 wallet are left out of an
  export (a replay has only new identities), and a session that kept an earlier ledger cannot be exported (its scenario
  would miss the calls that made that ledger). A scenario has at most 16 identities and 500 steps.

### DevKit mode

```sh
npx joust playground --mode devkit [--network devkit]   # the network: joust.config.json's (default "devkit")
joust playground --mode devkit                          # a Gradle project, with the native joust (as offline)
npx joust dev                                           # also serves it at /playground/ on a DevKit network
```

The same page and the same dev host, on a Yaci DevKit with Yaci Store (`yaci-devkit up --enable-yaci-store`).
`joust playground --mode devkit` attaches as `joust dev` does (starting the network's `start` command when it is not
running). Only a DevKit is accepted: a network with an `admin` API and network id 0, read through Yaci Store's API, whose
genesis (magic and start time) must be the admin API's (a public network's chain API behind a DevKit admin API is
refused; so are the public networks' magics).
Mainnet can never be selected, and public testnets are not supported in this version. Gradle projects work the same way,
over the JVM dev host. `joust dev` on a DevKit also serves the playground at `/playground/`, beside the project's own page
(which it never replaces): it names a private file to open, which forwards the browser there with the run's token (no
log line carries the token), and the playground keeps its own token, `Host` and `Origin` checks and sends no CORS headers.

- **Identities.** Alice, Bob and Carol are DevKit test identities: accounts 1, 2 and 3 of DevKit's public test
  mnemonic, derived in the page and labelled *test-only* (anyone can derive their keys: never use them with real
  funds). The server tops each one up from DevKit's faucet (the admin API's, nothing else) when it holds less than
  100 ADA; it learns only the addresses. `joust.config.json`'s `"playground": { "identityBase": 100 }` moves them to other accounts.
- **Connect wallet.** The page lists the browser's CIP-30 wallets (Yano first) through the Cardano Foundation's
  connector (`@cardano-foundation/cardano-connect-with-wallet-core`) and enables the chosen one for a testnet. A wallet
  on another network is refused. Point the wallet at this DevKit; a wallet that follows another testnet offers outputs
  the DevKit does not have, so its calls fail at `prepare`. The wallet's **change address** is the payer: calls spend
  only its outputs and return change to it (the page's check requires change at exactly that address), so funds at the
  wallet's other addresses are not used; on connect the faucet tops the change address up when it holds less than
  100 ADA. The wallet signs only after the page's own checks and your approval, as the test identities do; a body
  handed to a wallet is never discarded, even when the wallet declines (its inputs return when it expires).
- **Settlement.** A transaction is shown *submitted*, then *included* (in a block, with its slot: the state is read
  again), then *final* once the chain is 10 slots past it, as Yaci Store shows it at one chain point; the dev host is
  told each step, and a host whose answer disagrees with the chain is fenced (it prepares nothing more: start a new
  session). A DevKit reset (a new genesis, or a tip that goes back) ends the session. The node's refusal is shown at stage `ledger`; a transaction
  never included before its validity ends (60 s by default, `"playground": { "ttlMs": … }`) at stage `confirmation`.
  Neither is shown as confirmed.
- **The journal.** Before the page can sign a transaction, the playground records it (and, before a CIP-30 wallet sees
  it, that the wallet has it: it is then never discarded), and the latest slot its settlement can take, in `~/.joust/state/` (`JOUST_STATE_DIR` overrides it; private files, never in the project). A
  playground started again follows what the last one left. The journal is kept per project and per DevKit chain (its
  protocol magic and genesis start time): a reset DevKit starts empty, and the journal of the chain it replaced is
  reported once and removed. One playground at a time per project and DevKit (a lock); one session per playground (a
  second tab takes it over, and the first is told so). A journal that is missing or invalid while its high-water mark
  exists is lost history: the next session waits until the chain passes that mark, as it does when the DevKit's chain
  is found below the point where settled transactions left the journal. A lock left by a playground that stopped is
  never taken over: the playground names it and says how to remove it (as git does with `index.lock`).
- No time travel (the chain's clock is the DevKit's), no ledger reset (**New session** starts a new dev host on the same
  chain) and no attack suite (the node checks every transaction).

## `joust prepare-server`

A Node.js 22+ process can prepare unsigned transactions for a separate app. Start it
in an npm project with a complete existing build and deployment. The example allows a page on port 5173.

```sh
npx joust prepare-server --network devkit --port 5180 --origin http://127.0.0.1:5173
```

The server reads `joust.config.json` and the configured output directory, checks the deployment against the
chain and loads the runtime WASM in a worker. Restart it after rebuilding or redeploying. It needs no page,
Vite server, Java, mnemonic or private key. It never builds, deploys, funds a wallet, signs or submits.

```js
import { httpService } from '@julclang/state-client'
import { Counter } from './build/joust/Counter.js'

// Supply a trusted deployment record, an independent chain reader and a connected CIP-30 wallet.
const service = httpService('http://127.0.0.1:5180/joust/service')
const counter = new Counter({ service, chain, deployment })
const { instance } = await counter.deploy(wallet)
await instance.increment(wallet, { by: 1n })
await instance.close(wallet)
```

The service sees arguments, addresses and wallet UTxOs. Keep the deployment and chain reads under the app's
control. The browser checks the transaction locally before wallet review, with [known limitations](https://github.com/bloxbean/joust/issues/162).
We recommend DevKit or a testnet. A configured mainnet deployment (`networkId: 1`) starts with a warning
and needs no extra flag. We do not recommend mainnet use while these verifier gaps remain.
See the [CLI reference](../../www/src/content/docs/reference/joust-cli.mdx#standalone-prepare-server)
for origin rules, limits and provider settings.

## `joust dev`

Each save builds and prepares a deployment in a temporary directory. If the build, deployment or runtime setup
fails, the server keeps the previous clients, scripts, deployment record and prepare service together. This
protects local output. It cannot reverse transactions already submitted or ABI changes explicitly accepted
with `--accept-abi`.

```sh
npx joust dev                      # Yaci DevKit (Yaci Store's Blockfrost-compatible API), the default network
BLOCKFROST_PREVIEW_PROJECT_ID=... JOUST_MNEMONIC='...' npx joust dev --network preview
```

`joust dev` attaches to the network's chain, builds, deploys, and then rebuilds and redeploys whenever a contract is
saved. It serves the page (with Vite when the project has it) and, for the page:

| Path | What it serves |
|---|---|
| `/chain/...` | the network's chain API, proxied. A Blockfrost project id stays in the dev server and never reaches the page. |
| `/joust/network.json` | the network, its slot clock, the contracts URL and the current deployments |
| `/joust/network.json?bundle` | the same network with contracts and validators inline, so Vite loads one deployment in a single request |
| `/joust/...` | the build (`contracts.json`, clients, deployments) |
| `/dev/topup` | on a DevKit, funds a page's wallet: `POST { address, ada }` |

A page imports the build through the Vite plugin (`joust()` from `@julclang/joust/vite`), which serves each import of an
output from one checked snapshot of the build: a client (`build/joust/<Name>.js`) or a JSON output. Any other output
cannot be imported. A JSON output has a **default export only**, with no named exports for its top-level keys (#254
C185, C188). Read its members from the default export:

```js
// Not: import { preamble } from '../build/joust/Counter.json';
import description from '../build/joust/Counter.json';
const { preamble } = description;
```

A DevKit network may name a `start` command in `joust.config.json` (for example `"yaci-devkit up --enable-yaci-store"`)
for `joust dev` to run when the DevKit is not up.

## Networks

`joust.config.json` names the networks; `devkit` and `preview` are built in:

| Network | Chain API | Credentials |
|---|---|---|
| `devkit` | Yaci Store, `http://localhost:8080/api/v1` | none; admin API `http://localhost:10000` |
| `preview` | Blockfrost preview | the project id from `BLOCKFROST_PREVIEW_PROJECT_ID`; the deployer from `JOUST_MNEMONIC` |

Any Blockfrost-compatible API works through `"chain"`, with `"projectIdEnv"` naming the variable that holds its project
id. A project id is never read from the config file itself. Ogmios works with `"provider": "ogmios"` and
`"ogmios": url` (no history, so MerkleMaps built elsewhere cannot be rebuilt from it alone).

Calls are made with `@julclang/joust-runtime`. Node 22 or later.
