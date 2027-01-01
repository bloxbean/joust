# Using JOUST with AI

> The files this site publishes for AI agents, how to give them to Claude Code, Cursor or a chat assistant, and how to check what an agent writes.

JOUST is newer than the training data of today's models, so an AI agent knows nothing about it. Left alone, it writes
code that looks like TypeScript, plain Java, Aiken or Solidity and does not compile. This site publishes the context an agent
needs, generated from the repository at build time, so it stays in step with the code.

## TL;DR

Give your agent the [AI starter pack](https://joust.julc.dev/ai/starter-pack/) before it writes any JOUST code. For questions beyond it, add
the full documentation dump.

| File | What it holds | When to use it |
|---|---|---|
| [`/ai/starter-pack.md`](https://joust.julc.dev/ai/starter-pack/) | The rules, idioms, canonical contracts, anti-patterns and an error-to-fix table, as raw markdown | Always. It is written for machine ingestion: dense, explicit and imperative |
| [`/llms.txt`](https://joust.julc.dev/llms.txt) | A curated index ([llmstxt.org](https://llmstxt.org/) convention): what JOUST is, the key rules, every page with its summary | For agents that browse: it tells them which page to fetch |
| [`/llms-full.txt`](https://joust.julc.dev/llms-full.txt) | Every page of this site in sidebar order, as one markdown file | For long-lived projects and full coverage (guides, reference, tutorials) |
| [`/ai/catalog.json`](https://joust.julc.dev/ai/catalog.json) | Every annotation of `julc-state-api` (targets, elements, defaults, Javadoc), every example, the npm and Maven packages, and the commands of both `joust` CLIs | For tools and agents that want structured data instead of prose |
| `/ai/index.md` | This page as raw markdown | When you paste setup instructions into a tool |

`catalog.json` is built from the annotation sources in `julc-state-api`, the table in `examples/README.md` and the
command lists of the two `joust` CLIs, so an annotation element or a command the agent finds there exists in the code.

## Per-tool setup

### Claude Code

Claude Code reads `CLAUDE.md` at the start of every session. Put the starter pack in your project:

```sh
curl -o CLAUDE.md https://joust.julc.dev/ai/starter-pack.md
```

If your project already has a `CLAUDE.md`, keep it and add a short section instead, so the agent fetches the pack when
it needs it:

```md title="CLAUDE.md"
## JOUST
This project writes Cardano contracts with JOUST: .jsc contracts in contracts/ (or a @StateContract in Java).
Before writing or changing contract code, read https://joust.julc.dev/ai/starter-pack.md and follow it strictly:
- .jsc: immutable values (const, { ...state, f: e }), require(cond, "msg"), pay(to, amount); a method that
  can pay says `only <field>` or `open`; times only through after(t)/before(t) in a require;
- Java: the JuLC subset: BigInteger (never int/long), records, immutable locals, Require.that(cond, "msg"),
  ByteStringLib.equals for byte[] (never == or .equals);
- after every change run the build and the tests: npm test (it builds first), or ./gradlew build.
For anything the pack does not cover, look it up in https://joust.julc.dev/llms-full.txt.
```

For all your projects at once, add one line to `~/.claude/CLAUDE.md`:

```md
When working in a JOUST project, follow the rules at https://joust.julc.dev/ai/starter-pack.md
```

### Cursor

Cursor applies the rules in `.cursor/rules/` to the project:

```sh
mkdir -p .cursor/rules
curl -o .cursor/rules/joust.mdc https://joust.julc.dev/ai/starter-pack.md
```

### ChatGPT, Claude.ai and other chat assistants

For a project (a Claude project, a custom GPT), attach `starter-pack.md` and `llms-full.txt` as project files. For a
one-off conversation, paste the recommended prompt below.

### Codex, Aider and other coding agents

Most agents have a project context file (an `AGENTS.md`, a conventions file, an "always include" list). Put
`https://joust.julc.dev/ai/starter-pack.md` there, or download it into the repository and point the tool at the file.

## Working without an MCP server

JOUST has no MCP server. You do not need one: the feedback loop is your build, which an agent with a shell can run
itself. The build rejects a malformed contract with a message that names the rule (a `.jsc` error also has a stable
code, such as `JSC0408`), and the tests run your contract's calls and its compiled validator. Tell the agent to run
them after each change and to read the messages: they are written to be acted on.

| Path | The agent runs | What it catches |
|---|---|---|
| npm (`.jsc` or Java) | `npm test` | The `.jsc` checker's errors (`error[JSC0408]: ... must say who may call it`), the processor's and JuLC's errors, then the tests, offline: each call on an in-memory ledger, with the validators evaluated and part of the attack suite run. No JDK, no chain |
| Gradle | `./gradlew build` | The same build errors, the numeric lint (`int`/`long` in a Java contract), and the JVM and harness tests |

## A recommended prompt

Paste this at the start of a conversation, then describe your contract:

```text
I am writing a Cardano smart contract with JOUST (State Contract Simplified), in .jsc. A
contract is a state plus its actions: one init, actions that return the next state, views,
and a destroy that pays out what the instance holds. The same rules run off chain (to build
the transaction) and on chain (where the generated validator re-runs the call and checks
the output datum equals its result).

Read the JOUST AI starter pack at https://joust.julc.dev/ai/starter-pack.md and follow it
strictly. In particular:
- Values are immutable: const, and { ...state, f: e } for the next state. No let, no
  reassignment. Int is the only number type.
- Rules are require(condition, "message"). Payouts are pay(to, amount). Equality is ==.
- A method that can pay, send, mint, burn or deposit says `only <Key field>` or `open`;
  bound every amount by what the contract holds.
- Compare times only with after(t) / before(t) inside a require, or the after/before
  modifiers.
- No state field named balance, caller, received or another built-in name.
- Use only keywords, modifiers and std functions the pack lists; if unsure, say so instead
  of inventing one.

Contract to write: <describe the state, who may do what, and when>.
Then write offline tests (test/*.test.js with offline() from @julclang/joust/test) for each
action, with a refused case for each rule, and run npm test.
```

For Java, ask for "a @StateContract class in the JuLC subset of Java (BigInteger only, records, immutable locals,
`Require.that`, `ByteStringLib.equals` for `byte[]`)" instead, with JVM tests and, if the project has
`julc-state-testkit`, `StateHarness` tests with `Attacks.assertAllRejected`.

## Verify what the agent writes

An agent's code that compiles is not yet a correct contract. Check it the way the examples are checked, from cheapest
to most realistic.

1. **Build.** `npx joust build` (or `./gradlew build`). The `.jsc` checker and the processor enforce the contract's
   shape and the rules. A warning matters too: a contract without a `destroy` locks every instance's min-ADA deposit
   forever.

2. **Test offline.** `npm test` builds, then runs `test/*.test.js` on an in-memory ledger: each call is prepared as on a
   chain and the generated validators evaluate it. Ask for a test per action and a refused case per rule
   (`assert.rejects(..., /the require message/)`) and per modifier (a stranger calling an `only owner` action). The
   ledger also mutates every script transaction (the datum replaced, value skimmed or added, the state output
   redirected, a signer dropped) and requires the validators to refuse each mutation:
   `assert.deepEqual(net.ledger.acceptedAttacks(), [])`. With Java and Gradle, the same checks are JVM tests of the
   methods and `StateHarness` tests with `Attacks.assertAllRejected(h, tx)` (from `julc-state-testkit`).

3. **Try it by hand.** `npx joust playground` opens a browser playground for every contract: identities, forms and an
   offline ledger, or Yaci DevKit with `--mode devkit`.

4. **Run it on Yaci DevKit.** The generated client builds, submits and confirms real transactions on a local network:
   `npm start`, or the template's `test/devkit/` tests (Java: the examples' tests tagged `devnet`, skipped when DevKit
   is not running).

5. **Read the rules yourself.** Ask: who can call each method (`only`, `open`, a check on `caller`)? What stops a
   payout larger than the balance? Can every instance and owned object be closed? The
   [security model](https://joust.julc.dev/contracts/security-model/) lists what the generated validator checks for you and what remains
   your contract's job.

> **Caution:** 
JOUST is experimental and pre-release, and `.jsc` is a preview. Its releases are on npmjs.org and in the BloxBean
release repository (recent ones on Maven Central too). An agent that "remembers" a version or a registry is guessing:
take the version from the newest release whose tag starts with `v` on the
[releases page](https://github.com/bloxbean/joust/releases) (or `npm view @julclang/joust version`), and the setup from
the [Quick start](https://joust.julc.dev/start/quick-start/) (npm) or the [Java quick start](https://joust.julc.dev/start/quick-start-java/).

## Why this works

The starter pack gives an agent, in one read, what it cannot infer from TypeScript or Java alone: the `.jsc` language
and its rules, the subset of Java JuLC compiles, the reason the off-chain and on-chain runs must agree (and the traps
where they would not, such as time values, `byte[]` equality and fixed-width numbers), and complete examples taken from
the tested contracts in `examples/`. The build's error messages close the loop: they name the rule that was broken, so
the agent can fix its own code.

If an agent keeps getting a pattern wrong, [open an issue](https://github.com/bloxbean/joust/issues): the failure
probably belongs in the starter pack.

## Next steps

  - [AI starter pack](https://joust.julc.dev/ai/starter-pack/)
  - [Testing](https://joust.julc.dev/contracts/testing/)
  - [.jsc reference](https://joust.julc.dev/languages/jsc-reference/)
  - [Annotations](https://joust.julc.dev/reference/annotations/)
  - [Troubleshooting](https://joust.julc.dev/reference/troubleshooting/)
