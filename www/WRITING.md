# Writing the JOUST docs

The site is Astro + Starlight. Pages are in `src/content/docs/<slug>.mdx`; the sidebar (and so every slug) is in
`sidebar.mjs`. The landing page is `src/pages/index.astro`. `npm run dev` serves it; `bash scripts/check-site.sh`
builds a private copy and checks every internal link (run it before you finish).

## Who reads this

Three readers, and the advanced reader each of them becomes:
- **Newcomers from any language** (TypeScript or JavaScript, Python, Rust, Go, and so on), often new to Cardano.
  They meet `.jsc` and npm first, and **never need Java**: Start here and the tutorials must not require a JDK. They
  need the why, a working first run and the next step. Explain each Cardano term once, where it is first needed
  (UTxO, datum, redeemer, minting policy, reference script, CIP-30), and link to the glossary.
- **Aiken developers.** They know eUTxO, want the plumbing generated (transactions, off-chain checks, typed clients),
  and want to read the validator in Aiken. Their front door is [For Aiken developers](/start/for-aiken-developers/).
- **Java developers.** They have the "JOUST for Java" group, and a Java tab on every page that shows contract code.
- **Advanced users**, building real apps. They need precise rules, limits, exact signatures and the reason behind
  each design choice. Explain the reason in the page itself; for the full argument, link to
  [Architecture decisions](/project/architecture-decisions/).

## Default language

- **Contract code:** `.jsc` first; Java second, in a synced tab, where the feature exists in Java.
- **Calling code:** TypeScript or JavaScript first; Java second.
- **Build and run commands:** npm (`npm create joust`, `npx joust ...`, `npm test`) first; Gradle second.
- A page that only makes sense with a JDK belongs in "JOUST for Java", or keeps the JDK part in a Gradle tab.
- `.jsc` is the default and the first language, and it is a **preview**: say so where a page tells the reader to
  depend on it (compiled hashes may still change; an independent security review of how `.jsc` compiles to the
  validator is pending). Never call it "recommended": that word waits for the review.

## Voice

- Plain, direct, confident. Short sentences. Active voice. Second person ("you write a state record").
- British spelling (behaviour, optimise, licence), as in the rest of the repository.
- No marketing filler ("revolutionary", "seamless", "simply"), no emojis, no exclamation marks.
- Say what something is for before how it works. Lead with the code when the code says it best.
- Every claim must be true of the code today. When something is planned or experimental, say so in an `Aside`.

## Accuracy rules (the most important part)

- **Never invent an API.** Every class, method, annotation, element, option, CLI flag, file name and default you
  mention must exist in the repository. Open the source and check it. Prefer code taken from `examples/` (real,
  tested contracts) over code you write; when you write code, make it consistent with the examples' style and
  with the APIs as they are.
- **`.jsc` code** follows `docs/reference/jsc-2-*.md` and the checker in `julc-state-dsl`: never write a modifier,
  `std` function, option or diagnostic code that is not there. Prefer `.jsc` taken from `examples/dsl` (tested
  twins of the Java examples), `examples/dsl-aiken*` and the templates in `js/create-joust`, and give the fence a
  `title` with the real path. A snippet you write yourself must compile: run it through `npx joust build` (or the
  toolchain) before it goes in a page.
- **Java contract code** is the JuLC subset of Java: `BigInteger` (never `int`/`long`), records and sealed interfaces,
  no generic records, immutable locals (loop accumulators aside), `Require.that(cond, "msg")`, `byte[]` compared with
  `ByteStringLib.equals` (never `==` or `.equals`). See `CLAUDE.md` (Gotchas) and `julc-state-api`.
- Cite the source when it helps an advanced reader: `julc-state-api/src/main/java/org/julclang/state/api/Ctx.java`,
  `examples/token/...`. Link to GitHub: `https://github.com/bloxbean/joust/blob/main/<path>`.
- No JOUST, JuLC or cardano-client-lib version numbers in pages: link to the releases page or write `<version>` (see
  **Versions** below; the build enforces it).
- **No ADR numbers or design ids in pages**: no `ADR-0022`, and no decision, invariant, milestone, finding or
  revision ids (`D3`, `I4`, `M3a`, `F13`, `C210`, `r24`), in prose or in headings. Readers do not know them. Say what
  the decision is instead. Only the Architecture decisions page names ADRs.
- **Not in a release yet.** The site is published from `main`, so it can describe work that no release has. Where a
  page relies on such a feature, say so in one Aside, marked so it can be found and removed after the release:

  ```mdx
  {/* unreleased: <feature> */}
  <Aside type="note" title="In the next release">
  The Aiken backend is on `main` and comes with the next JOUST release; the newest
  [release](https://github.com/bloxbean/joust/releases) does not have it yet.
  </Aside>
  ```

  Not in the newest release: native `joust new` defaulting to `.jsc` on Gradle, source verification
  (`joust verify`, `build --verify`, `joustVerify` and `@julclang/joust-proof` require JDK 25 and Z3),
  the Aiken backend (`--onchain aiken`, `onchain = 'aiken'`, `@julclang/joust-aiken`);
  `joust scenario`, `joust explore`, `joust visualize`, `joust abi diff --upgrade`, `joust test --coverage`, the
  playground's transitions and coverage view and `TransitionCoverage`; the smaller JuLC scripts (sizes measured on
  `main`); the `withoutLovelace` fix; the Gradle plugin's `-Pjoust.traces`; Gradle's `joust visualize` and
  `joust scenario`; the template's `scenarios/` folder; `@julclang/state-client`'s `blake2b256Hex` export. Known bugs on
  `main` carry `{/* known-issue: <name> */}` beside their one-sentence note, so all of them can be removed together. Check `git log v<newest release>..origin/main` when in doubt.
- Numbers (script sizes, budgets, fees) only from the repository (examples/README.md tables, ADRs), with the
  context they were measured in.

## Facts every page can rely on

- **Status:** experimental and pre-release: a research and learning project, AI-generated with human-assisted design,
  testing and verification; not for production. Say so where a page tells the reader to depend on JOUST.
- **Versions: never write a JOUST version number in a page.** Releases come often and a number in a page goes stale.
  Point to the [releases page](https://github.com/bloxbean/joust/releases) instead, and write `<version>` where a
  command or a build file needs one (`id 'org.julclang.joust' version '<version>'`). Where the reader must pick a
  version, say how: the newest release whose tag starts with `v` (not the "Development snapshot" entry), or
  `npm view @julclang/joust version`. Do not repeat JuLC's or cardano-client-lib's version either: a JOUST release
  brings the ones it was built with (they are in `gradle/libs.versions.toml` at the release's tag), and the Gradle
  plugin adds them for you. Name a specific version only where it is the point (a troubleshooting entry about one
  release, say), worded so it does not go stale, and put the marker `joust-version-ok: <that version>` on the same
  line (in MDX prose, `{/* joust-version-ok: 1.2.3-pre4 */}`; in a code block, a comment in the block's language). A
  marker exempts only the version it names, on its own line. `npm run build` runs `scripts/check-versions.mjs` first;
  it fails on any other prerelease version literal (`<major>.<minor>.<patch>-pre<n>...`) under `src/`, and on final
  versions in the shapes pages use (`create-joust@1.2.3`, `@julclang/joust@1.2.3`, `joustVersion=1.2.3`,
  `version '1.2.3'`, `org.julclang:julc-state-api:1.2.3`), and prints how many markers it honoured.
- **Getting started goes through npm:** pages tell a new reader to run `npm create joust@latest my-app` (Node 22).
  Java readers use the native `joust new` (Homebrew or a release's archives); give it `-l jsc` for a `.jsc` Gradle
  project across releases. On main the native CLI also defaults to `.jsc` and accepts `--onchain julc|aiken`.
  Then the reader checks the project's JOUST version against the releases page.
  A JOUST checkout (`git clone`) is for running the examples or building unreleased code, never the first step.
- **Java path:** JDK 25 and Gradle. JOUST's releases (pre-releases so far) are in the BloxBean release repository,
  `https://repo.bloxbean.org/maven/releases`, with the JuLC they need (recent releases are on Maven Central too). `joust new`
  (the native `joust`, from Homebrew `bloxbean/tap/joust` or a release's archives) writes a project whose
  `build.gradle` applies the Gradle plugin `org.julclang.joust`, which adds every dependency at matching versions.
  Dependencies by hand: see [Gradle builds](/apps/gradle-builds/) and any `examples/<name>/build.gradle`.
- **npm path:** Node 22 or newer, no JDK, no GraalVM: `npm create joust@latest my-app`. It is a supported path, as
  Gradle is (never call it experimental or second; never call Java "the first-class path"). The packages
  (`@julclang/joust`, `@julclang/joust-runtime`, `@julclang/state-client`, `@julclang/joust-aiken`, `create-joust`)
  are on npmjs.org. They run JOUST's toolchain and runtime as Wasm built with GraalVM Web Image; mention that only
  where it matters (the engine's size, a browser limit).
- **Status, said once per page where it matters:** the project is experimental and pre-release (see above); `.jsc` is
  a preview (see "Default language"); the Aiken backend is a preview; the native `joust` exists for macOS arm64 and
  Linux x86_64 and arm64.
- **The Aiken backend** is a build option for `.jsc` contracts, not a language. Turn it on with
  `npm create joust@latest my-app -- --onchain aiken` or `"onchain": "aiken"` in `joust.config.json`, or in Gradle
  with `joust { onchain = 'aiken' }`. It needs the Aiken compiler at exactly the pinned version (`@aiken-lang/aiken`
  as a dev dependency, which `create-joust` adds, or `aiken` on PATH). Java contracts always build with JuLC. Pages
  and workers never compile: `joust dev` and `vite build` serve them an Aiken build. The npm playground refuses an
  Aiken project; a Gradle project's playground runs it. It is not in a release yet (see above).
- **Yaci DevKit** is the local network: `yaci-devkit up --enable-yaci-store` (Yaci Store's Blockfrost-compatible API
  on `:8080`, admin API on `:10000`, Yaci Viewer explorer on `:5173`).
- **Preview** (public testnet) through Blockfrost: `BLOCKFROST_PREVIEW_PROJECT_ID` (never in a page; `joust dev` and
  `joust serve` proxy it at `/chain`) and `JOUST_MNEMONIC` (the deployer key, for `joust deploy`).
- **Names:** JOUST ("jowst"; tagline "State Contract Simplified"); JuLC (the Java to UPLC compiler JOUST builds on, julc.dev);
  cardano-client-lib (CCL); Yaci DevKit; Yaci Store. Artifacts `org.julclang:julc-state-{api,processor,runtime,testkit}`;
  packages `org.julclang.state.*`.

## Page shape

```mdx
---
title: Token balances in a MerkleMap
description: One sentence, under 160 characters: what the reader gets from this page. (Used in llms.txt too.)
---

import { Tabs, TabItem, Aside, Steps, Card, CardGrid, LinkCard, FileTree, Badge } from '@astrojs/starlight/components';

Opening paragraph: what this is and when you need it.

## Sections...

## Next steps
<LinkCard title="..." href="/contracts/merklemaps/" />
```

- Import only the components you use.
- **Tabs, three kinds, the same labels and order everywhere** (so a reader's choice follows them across pages):
  - contract code: `<Tabs syncKey="contract">` with `<TabItem label=".jsc">` then `<TabItem label="Java">`;
  - calling code: `<Tabs syncKey="client">` with `<TabItem label="TypeScript">` (or `JavaScript`) then
    `<TabItem label="Java">`;
  - build and run commands: `<Tabs syncKey="build">` with `<TabItem label="npm">` then `<TabItem label="Gradle">`.

  Never label a build path "Java". Where a feature does not exist in `.jsc`, keep the Java tab and say in the `.jsc`
  tab what to use instead. Use ```` ```jsc ````, ```` ```java ````, ```` ```ts ````, ```` ```js ````, ```` ```sh ````,
  ```` ```json ```` fences. Give a fence a `title="examples/dsl/.../Token.jsc"` when it shows a real file.
- **Tutorials** use `<Steps>` for the ordered parts, end with a working result the reader can see, and say what each
  step taught. Build on a real example: its `.jsc` twin in `examples/dsl` first, the Java one in `examples/<name>`
  in the Java tab. A run step must be one that works: from a template or a tested flow, never untested.
- **Guides** explain one feature fully: what, when, how (with code), the rules and limits, what is generated and
  checked on chain, pitfalls, and links to the reference.
- **Reference** pages are exhaustive and scannable: tables of every element, option and default, from the source.
- Tables for comparisons and options; `Aside` (note, tip, caution, danger) for anything a reader must not miss.

## MDX pitfalls

- In prose, `{`, `}` and `<` start JSX: put them in code spans (`` `Map<Key, Int>` ``) or escape them (`\{`).
- Leave a blank line around components and inside them before markdown content.
- Internal links are absolute and end with a slash: `[MerkleMaps](/contracts/merklemaps/)`. Only link to slugs in
  `sidebar.mjs` (plus `/ai/`, `/llms.txt`, `/llms-full.txt`, `/ai/catalog.json`). Anchors: `#section-slug`.
