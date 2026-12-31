// The AI artifacts of the JOUST docsite (llmstxt.org convention, as julc.dev publishes them):
//   /llms.txt            a curated index: what JOUST is, the rules an agent must know, every page with its summary
//   /llms-full.txt       every page, in the sidebar's order, as one markdown file
//   /ai/starter-pack.md  the AI starter pack as raw markdown
//   /ai/index.md         the AI landing page as raw markdown
//   /ai/catalog.json     machine-readable: every annotation (from julc-state-api's sources, with its Javadoc and
//                        elements), every example (from examples/README.md), the packages, and the commands of both
//                        joust CLIs (from js/joust/bin/joust.js and julc-state-cli's JoustMain.java)
// Everything is generated from this repository at build time, so it stays in step with the code.

import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { SIDEBAR } from '../sidebar.mjs';
import { SITE } from '../site.config.mjs';

const WWW = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const REPO = process.env.JOUST_REPO ?? path.resolve(WWW, '..');
const CONTENT = path.join(WWW, 'src/content/docs');
const BASE = SITE.url.replace(/\/$/, '');

/** Every page of the sidebar, in order: { group, label, slug, file }. */
async function pages() {
  const out = [];
  for (const g of SIDEBAR) {
    for (const item of g.items ?? []) {
      if (!item.slug) continue;
      for (const f of [`${item.slug}.mdx`, `${item.slug}.md`, `${item.slug}/index.mdx`, `${item.slug}/index.md`]) {
        try {
          await fs.access(path.join(CONTENT, f));
          out.push({ group: g.label, label: item.label, slug: item.slug, file: f });
          break;
        } catch {}
      }
    }
  }
  return out;
}

function split(raw) {
  if (!raw.startsWith('---')) return { fm: {}, body: raw };
  const end = raw.indexOf('\n---', 3);
  const fm = {};
  for (const line of raw.slice(3, end).split('\n')) {
    const m = /^([A-Za-z_]+):\s*(.*)$/.exec(line);
    if (m) fm[m[1]] = m[2].replace(/^["']|["']$/g, '').trim();
  }
  return { fm, body: raw.slice(end + 4).replace(/^\n+/, '') };
}

// The Starlight components the docs use: only these tags are MDX to remove (a `<Payout>` in code is a type).
const COMPONENTS = 'Tabs|TabItem|Aside|Steps|Card|CardGrid|LinkCard|FileTree|Badge|Icon';

/** MDX to plain markdown for a reader without a renderer: imports and components dropped, their text kept. */
function plain(body) {
  // Fenced code and inline code pass through untouched: they hold generics (`JulcList<Payout>`) and braces.
  const parts = body.split(/(^```[^\n]*\n[\s\S]*?^```[^\n]*$)/m);
  return parts.map((part, i) => (i % 2 ? part : prose(part))).join('').replace(/\n{3,}/g, '\n\n').trim();
}

function prose(text) {
  const spans = [];
  const kept = text.replace(/`[^`\n]+`/g, (m) => `\u0000${spans.push(m) - 1}\u0000`);
  return kept
    .replace(/\{\/\*[\s\S]*?\*\/\}[ \t]*\n?/g, '')   // MDX comments: the unreleased and version markers
    .replace(/^\s*import\s.+?from\s+['"][^'"]+['"];?\s*$/gm, '')
    .replace(/<TabItem\s+label="([^"]+)"[^>]*>/g, '\n**$1:**\n')
    .replace(/<Aside(?:\s+type="([a-z]+)")?(?:\s+title="([^"]*)")?[^>]*>/g, (_, type, title) => `\n> **${title || (type ? type[0].toUpperCase() + type.slice(1) : 'Note')}:** `)
    .replace(/<LinkCard\s+[^>]*title="([^"]+)"[^>]*href="([^"]+)"[^>]*\/>/g, '- [$1]($2)')
    .replace(/<Card\s+[^>]*title="([^"]+)"[^>]*>/g, '\n**$1.** ')
    .replace(new RegExp(`</?(?:${COMPONENTS})(?:\\s[^>]*)?/?>`, 'g'), '')
    .replace(/\]\(\/(?!\/)/g, `](${BASE}/`)
    .replace(/\u0000(\d+)\u0000/g, (_, n) => spans[Number(n)]);
}

// Headings move down a level or more; fenced code keeps its lines (a `## JOUST` in a CLAUDE.md example is not a heading).
const demote = (body, by) => body.split(/(^```[^\n]*\n[\s\S]*?^```[^\n]*$)/m)
  .map((part, i) => (i % 2 ? part : part.replace(/^(#{1,4})\s/gm, (_, h) => '#'.repeat(Math.min(6, h.length + by)) + ' ')))
  .join('');
const urlOf = (slug) => `${BASE}/${slug}/`;

/** The annotations of julc-state-api: name, targets, summary (Javadoc) and elements. */
async function annotations() {
  const dir = path.join(REPO, 'julc-state-api/src/main/java/org/julclang/state/api');
  const out = [];
  for (const f of (await fs.readdir(dir)).filter((x) => x.endsWith('.java')).sort()) {
    const src = await fs.readFile(path.join(dir, f), 'utf8');
    const m = /(\/\*\*[\s\S]*?\*\/)\s*(?:@[A-Za-z]+(?:\([^)]*\))?\s*)*public\s+@interface\s+(\w+)/.exec(src);
    if (!m) continue;
    const doc = m[1].replace(/^\/\*\*|\*\/$/g, '').split('\n').map((l) => l.replace(/^\s*\*\s?/, '')).join(' ')
      .replace(/\{@code ([^}]+)\}/g, '`$1`').replace(/\{@link ([^}]+)\}/g, '`$1`').replace(/<\/?p>/g, ' ').replace(/\s+/g, ' ').trim();
    const target = /@Target\(([^)]*)\)/.exec(src)?.[1]?.replace(/ElementType\./g, '').replace(/[{}\s]/g, '') ?? '';
    const elements = [...src.matchAll(/(?:\/\*\*([\s\S]*?)\*\/\s*)?([\w.<>\[\]]+)\s+(\w+)\(\)\s*(?:default\s+([^;]+))?;/g)].map((e) => ({
      name: e[3], type: e[2], default: e[4]?.trim() ?? null,
      doc: e[1] ? e[1].split('\n').map((l) => l.replace(/^\s*\*\s?/, '')).join(' ').replace(/\{@code ([^}]+)\}/g, '`$1`').replace(/\s+/g, ' ').trim() : null,
    }));
    out.push({ name: '@' + m[2], target: target.split(',').filter(Boolean), summary: doc, elements });
  }
  return out;
}

/** The examples, from examples/README.md's table. */
async function examples() {
  const md = await fs.readFile(path.join(REPO, 'examples/README.md'), 'utf8');
  const out = [];
  for (const line of md.split('\n')) {
    const m = /^\| `([a-z]+)` \| (.+) \|$/.exec(line);
    if (m) out.push({ name: m[1], path: `examples/${m[1]}`, url: `${SITE.repo}/tree/main/examples/${m[1]}`, exercises: m[2].replace(/\*\*/g, '') });
  }
  return out;
}

/** The commands of the npm joust (js/joust/bin/joust.js) and of the native joust (julc-state-cli's JoustMain). */
async function commands() {
  const clean = (s) => s.replace(/\\'/g, "'").replace(/\s*\(ADR-\d+[^)]*\)/g, '').trim();
  const split = (line) => {
    const m = /^(.*?\S)\s{2,}(\S.*)$/.exec(line);
    return m ? { command: `joust ${m[1]}`, summary: m[2] } : { command: `joust ${line}`, summary: '' };
  };
  const npmSrc = await fs.readFile(path.join(REPO, 'js/joust/bin/joust.js'), 'utf8');
  const block = /const COMMANDS = \{([\s\S]*?)\n\};/.exec(npmSrc)?.[1] ?? '';
  const npm = [...block.matchAll(/^\s+\w+: '((?:[^'\\]|\\.)*)',?$/gm)].map((m) => split(clean(m[1])));
  const javaSrc = await fs.readFile(path.join(REPO, 'julc-state-cli/src/main/java/org/julclang/state/cli/JoustMain.java'), 'utf8');
  const native = [...javaSrc.matchAll(/COMMANDS\.put\("\w+", "((?:[^"\\]|\\.)*)"\);/g)].map((m) => split(clean(m[1])));
  if (!npm.length || !native.length) throw new Error('generate-ai: no joust commands found in js/joust/bin/joust.js or JoustMain.java');
  return { npm, native };
}

export async function generateAi({ outDir, logger = console }) {
  const list = await pages();
  const docs = await Promise.all(list.map(async (p) => ({ ...p, ...split(await fs.readFile(path.join(CONTENT, p.file), 'utf8')) })));
  const bySlug = Object.fromEntries(docs.map((d) => [d.slug, d]));

  // llms.txt
  const idx = [];
  idx.push(`# ${SITE.name}`, '', `> ${SITE.description}`, '');
  idx.push('Key facts an AI agent should know before generating JOUST code:', '');
  idx.push(
    '- A contract is a **state plus the actions that change it**. The default language is **.jsc** (a preview: a compiled hash may still change, and an independent security review of how .jsc compiles to the validator is pending): `contract Counter(maxDatumBytes = 128) { state { count: Int, owner: Key } init() { ... } action increment(by: Int) { ... } destroy close() only owner { pay(owner, balance) } view count(): Int = count }`. In **Java** it is a class annotated `@StateContract`: a state record plus pure static methods `@Init`, `@Action`, `@View`, `@Destroy`.',
    '- The **same rules run twice**: off chain (the runtime engine, WebAssembly in Node or a browser worker, or the JVM) to compute the next state and build the transaction, and on chain in the generated validator, which re-runs the call and requires the output datum to equal the result.',
    '- **Start with npm** (Node 22+, no JDK): `npm create joust@latest my-app` writes a .jsc Counter (`-- --lang java` for Java, `-- --template web` for a browser page). `npm test` is `joust test`: it builds, then runs test/*.test.js **offline** on an in-memory ledger, with part of the attack suite (no chain needed). `npm start` (or `npx joust deploy`) runs on Yaci DevKit (`yaci-devkit up --enable-yaci-store`). npm and Gradle are both supported paths.',
    '- Generated typed clients, `build/joust/<Contract>.js` and `.d.ts`: `new Counter(options)`, `counter.deploy(wallet, args)` returns `{ instance }`, `instance.<action>(wallet, args)` (Int arguments are BigInt), `instance.state()`. A page verifies every transaction against the contract description before a CIP-30 wallet signs.',
    '- **The validator** is compiled by JuLC (Java to UPLC), the default. The **Aiken backend** (a preview, in the next release, .jsc only) writes the validator as an Aiken project, kept in `.joust/aiken/`, and compiles it with the pinned Aiken compiler; the client and the transactions do not change: `npm create joust@latest my-app -- --onchain aiken`, `"onchain": "aiken"` in joust.config.json, or Gradle `joust { onchain = \'aiken\' }`. Java contracts always build with JuLC.',
    '- **.jsc rules:** values are immutable (`const`, no reassignment); `Int` is unbounded; `==` compares by value; rules are `require(cond, "message")`; payouts are `pay(to, amount)`; modifiers `only <field>`, `after <field>`, `before <field>`, `payable`, `open`; an action that can pay needs `only <field>` or `open`; compare times only with `after(t)`/`before(t)`, at the top of a `require`; `<Contract>.abi.json` is committed beside the .jsc file.',
    '- **Java rules:** contract code is the **JuLC subset of Java**: records and sealed interfaces, `BigInteger` (never int/long), immutable locals, `Require.that(cond, "msg")`, `ByteStringLib.equals` for byte arrays (never `==` or `.equals`), no generic records, no exceptions. Java projects use JDK 25 and Gradle: the native `joust new my-app -l java` (or `-l jsc`) writes a build with the Gradle plugin `org.julclang.joust`; the generated `<Name>Client` runs on cardano-client-lib (`CounterClient.deploy(runtime, account)`).',
    '- **Source verification** (preview in the next release) uses `joust verify` with JDK 25 and Z3. npm needs `@julclang/joust-proof` matching `@julclang/joust`. Gradle provides `./gradlew joustVerify`. A pass covers declared source properties under the reported assumptions. It gives no guarantee about compiled validators.',
    '- State lives in one UTxO per instance (inline datum + a one-shot thread token). Larger state: BigMaps (`BigMap<K, V>` in .jsc, `MerkleMap` in Java: an off-chain trie whose proofs are checked on chain), owned objects (one UTxO each), keyed objects (one per key), batched intents.',
    '- Status: experimental and pre-release, not for production. Releases: https://github.com/bloxbean/joust/releases (never guess a version: `npm view @julclang/joust version`). The npm packages are on npmjs.org; the Maven modules and the Gradle plugin are in the BloxBean release repository (https://repo.bloxbean.org/maven/releases), recent releases on Maven Central too.',
    '',
  );
  idx.push('## Start here for AI agents', '');
  idx.push(`- [AI starter pack](${BASE}/ai/starter-pack/): the one file to ingest before writing JOUST code: rules, idioms, patterns, errors and fixes.`);
  idx.push(`- [llms-full.txt](${BASE}/llms-full.txt): every page of this site as one markdown file.`);
  idx.push(`- [catalog.json](${BASE}/ai/catalog.json): every annotation (with its elements), every example, the packages and the CLI commands, machine-readable.`, '');
  let group = null;
  for (const d of docs) {
    if (d.group !== group) {
      group = d.group;
      idx.push(`## ${group}`, '');
    }
    idx.push(`- [${d.fm.title ?? d.label}](${urlOf(d.slug)}): ${d.fm.description ?? ''}`.trimEnd());
    if (docs[docs.indexOf(d) + 1]?.group !== group) idx.push('');
  }
  idx.push('## Optional', '', `- [Source code](${SITE.repo}): the JOUST repository (Java modules, js/ packages, examples, ADRs in docs/adr).`, '');

  // llms-full.txt
  const full = [`# ${SITE.name}: the full documentation`, '', `> ${SITE.description}`, '', `Source: ${BASE}/ (generated ${new Date().toISOString().slice(0, 10)})`, ''];
  group = null;
  for (const d of docs) {
    if (d.group !== group) {
      group = d.group;
      full.push(`## ${group}`, '');
    }
    full.push(`### ${d.fm.title ?? d.label}`, '', `URL: ${urlOf(d.slug)}`, '', demote(plain(d.body), 3), '');
  }

  const catalog = {
    name: SITE.name, url: BASE, repo: SITE.repo, generatedAt: new Date().toISOString(),
    annotations: await annotations(),
    examples: await examples(),
    packages: {
      // npm (npmjs.org): create-joust writes a project; @julclang/joust is the npm joust CLI and toolchain;
      // @julclang/joust-aiken is the Aiken backend and @julclang/joust-proof supplies the optional verification runner (next release).
      npm: ['create-joust', '@julclang/joust', '@julclang/joust-runtime', '@julclang/state-client', '@julclang/joust-aiken', '@julclang/joust-proof'],
      // Maven (the BloxBean release repository; recent releases on Maven Central too): the published modules
      // (build.gradle's publishedModules; julc-state-aiken and julc-state-proof from the next release). The Gradle plugin adds them.
      maven: ['org.julclang:julc-state-api', 'org.julclang:julc-state-processor', 'org.julclang:julc-state-runtime',
        'org.julclang:julc-state-testkit', 'org.julclang:julc-state-verifier', 'org.julclang:julc-state-dsl',
        'org.julclang:julc-state-serve', 'org.julclang:julc-state-host', 'org.julclang:julc-state-server',
        'org.julclang:julc-state-aiken', 'org.julclang:julc-state-proof'],
      gradlePlugin: 'org.julclang.joust',
    },
    // npm: the project's own joust (npx joust, npm test). native: the joust from Homebrew (bloxbean/tap/joust) or a
    // release archive; it creates projects and hands Gradle commands to ./gradlew.
    cli: await commands(),
    pages: docs.map((d) => ({ title: d.fm.title ?? d.label, description: d.fm.description ?? '', url: urlOf(d.slug), group: d.group })),
  };

  await fs.mkdir(path.join(outDir, 'ai'), { recursive: true });
  await fs.writeFile(path.join(outDir, 'llms.txt'), idx.join('\n'));
  await fs.writeFile(path.join(outDir, 'llms-full.txt'), full.join('\n'));
  await fs.writeFile(path.join(outDir, 'ai/catalog.json'), JSON.stringify(catalog, null, 2) + '\n');
  for (const [slug, file] of [['ai/starter-pack', 'ai/starter-pack.md'], ['ai', 'ai/index.md']]) {
    const d = bySlug[slug];
    if (d) await fs.writeFile(path.join(outDir, file), `# ${d.fm.title}\n\n> ${d.fm.description ?? ''}\n\n${plain(d.body)}\n`);
  }
  logger.info(`[ai] llms.txt, llms-full.txt, ai/starter-pack.md, ai/index.md, ai/catalog.json (${docs.length} pages, ${catalog.annotations.length} annotations, ${catalog.examples.length} examples)`);
  return catalog;
}

export const SERVED = ['/llms.txt', '/llms-full.txt', '/ai/starter-pack.md', '/ai/index.md', '/ai/catalog.json'];
