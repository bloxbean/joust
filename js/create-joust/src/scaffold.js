// A new JOUST app: template/ (the page app with a Java Counter), then the variants for the options chosen.
//   template node: a Node script (variants/node) instead of the page; template web: the page, as template/ is.
//   lang jsc: the Counter in JOUST's DSL (variants/jsc) instead of Java; lang java: the Java Counter, as template/ is.
// The generated client is the same for both languages, so the script, the page and the test do not change with lang.
import { cpSync, existsSync, readdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { fileURLToPath } from 'node:url';

export const TEMPLATES = ['node', 'web'];
export const LANGS = ['jsc', 'java'];
/** ADR-0026 D11: the on-chain backend; aiken (.jsc contracts only) adds the pinned compiler and the Aiken engine. */
export const ONCHAINS = ['julc', 'aiken'];
export const DEFAULTS = { template: 'node', lang: 'jsc', onchain: 'julc' };

/** The npm package of the compiler the Aiken backend pins (ADR-0026 D5), at its version. */
export const AIKEN_NPM = '@aiken-lang/aiken';
export const AIKEN_VERSION = '1.1.23';

/** What create-joust and the native joust say after a .jsc project (review r2 F4). */
export const LANGUAGE_PREVIEW = '.jsc is a language preview: the same file may compile to a different script hash in a later JOUST, so use it on DevKit and testnets and don\'t deploy it to hold value (README.md)';

const here = (p) => fileURLToPath(new URL(p, import.meta.url));

/** ADR-0018 D14: the .jsc template is a preview, and ships its ABI manifest (a first build needs one: JSC0003). */
const JSC_NOTE = `
**\`.jsc\` is a language preview** (ADR-0018). The same \`Counter.jsc\` may compile to a different script
hash in a later JOUST. Use it on DevKit and testnets and don't deploy it to hold value.
To rebuild a deployed contract, use the JOUST version recorded in \`build/joust/deployments.<network>.json\`.
Keep a copy of that file if you need it later, since Git ignores \`build/\`.

\`contracts/app/Counter.abi.json\` beside the contract records how the state and the calls are encoded on chain:
\`joust build\` fails when the encoding changes (JSC0002), until you accept the change with \`joust build --accept-abi\` and
commit the new manifest. The Java the build generates from the contract is in \`build/joust/generated/\`.
`;

/** ADR-0026 D11: what an "onchain": "aiken" project's README adds. */
const AIKEN_NOTE = `
**The validator is built with Aiken** (\`"onchain": "aiken"\` in \`joust.config.json\`, ADR-0026). \`joust build\` generates
the contract's Aiken validator with \`@julclang/joust-aiken\` and compiles it with the pinned compiler
(\`${AIKEN_NPM}@${AIKEN_VERSION}\`, whose install script fetches the binary: don't install with \`--ignore-scripts\`).
The Aiken project it compiled is kept in \`.joust/aiken/\` for audit. \`joust playground\` does not run Aiken builds.
`;

/** What the page needs, and a Node script does not. */
const PAGE_ONLY = {
  files: ['page', 'vite.config.js'],
  scripts: ['dev', 'dev:preview', 'build:page', 'build:page:preview', 'serve', 'serve:preview'],
  dependencies: ['@cardano-foundation/cardano-connect-with-wallet-core'],
  devDependencies: ['vite'],
};

/** Creates the app in {@code dir} (new or empty); returns the files it wrote, relative to dir. */
export function scaffold({ dir, template = DEFAULTS.template, lang = DEFAULTS.lang, onchain = DEFAULTS.onchain }) {
  if (!TEMPLATES.includes(template)) throw new Error(`unknown template '${template}' (${TEMPLATES.join(' or ')})`);
  if (!LANGS.includes(lang)) throw new Error(`unknown lang '${lang}' (${LANGS.join(' or ')})`);
  if (!ONCHAINS.includes(onchain)) throw new Error(`unknown onchain '${onchain}' (${ONCHAINS.join(' or ')})`);
  // ADR-0026 D1: the Aiken backend builds .jsc contracts only (a Java contract keeps JuLC's validator).
  if (onchain === 'aiken' && lang !== 'jsc') throw new Error('--onchain aiken builds .jsc contracts only: use --lang jsc');
  if (existsSync(dir) && readdirSync(dir).length) throw new Error(`${dir} is not empty`);

  cpSync(here('../template/'), dir, { recursive: true });
  renameSync(join(dir, 'gitignore'), join(dir, '.gitignore'));   // npm drops .gitignore from packages
  const pkgFile = join(dir, 'package.json');
  const pkg = JSON.parse(readFileSync(pkgFile, 'utf8'));
  pkg.name = basename(dir).toLowerCase().replace(/[^a-z0-9-_.]/g, '-');

  if (template === 'node') {
    for (const f of PAGE_ONLY.files) rmSync(join(dir, f), { recursive: true, force: true });
    for (const s of PAGE_ONLY.scripts) delete pkg.scripts[s];
    delete pkg.scripts['deploy:preview'];   // index.js funds its wallet from DevKit's faucet: DevKit only
    for (const d of PAGE_ONLY.dependencies) delete pkg.dependencies[d];
    for (const d of PAGE_ONLY.devDependencies) delete pkg.devDependencies[d];
    if (!Object.keys(pkg.devDependencies).length) delete pkg.devDependencies;
    // build, deploy (once per script) and run, in one command; then the test.
    pkg.scripts = { start: 'joust build && joust deploy && node index.js', ...pkg.scripts };
    cpSync(here('../variants/node/'), dir, { recursive: true });
  }
  if (lang === 'jsc') {
    rmSync(join(dir, 'contracts', 'app', 'Counter.java'));
    cpSync(here('../variants/jsc/'), dir, { recursive: true });
  }
  if (onchain === 'aiken') {
    // The pinned compiler and the Aiken engine, at this JOUST's version (the release sets @julclang/* in the template).
    pkg.devDependencies = { ...(pkg.devDependencies ?? {}), [AIKEN_NPM]: AIKEN_VERSION,
      '@julclang/joust-aiken': pkg.dependencies['@julclang/joust'] };
    const configFile = join(dir, 'joust.config.json');
    const config = JSON.parse(readFileSync(configFile, 'utf8'));
    writeFileSync(configFile, JSON.stringify({ contracts: config.contracts, out: config.out, onchain: 'aiken', ...config }, null, 2) + '\n');
  }
  writeFileSync(pkgFile, JSON.stringify(pkg, null, 2) + '\n');

  // The README names the contract's file and language.
  const readme = join(dir, 'README.md');
  const contract = lang === 'jsc' ? 'Counter.jsc' : 'Counter.java';
  writeFileSync(readme, readFileSync(readme, 'utf8')
    .replaceAll('{{jscNote}}', (lang === 'jsc' ? JSC_NOTE : '') + (onchain === 'aiken' ? AIKEN_NOTE : ''))
    .replaceAll('{{contract}}', contract)
    .replaceAll('{{language}}', lang === 'jsc' ? "JOUST's .jsc language" : 'Java'));
  return list(dir);
}

function list(dir, prefix = '') {
  return readdirSync(join(dir, prefix), { withFileTypes: true }).flatMap((e) => (e.isDirectory()
    ? list(dir, join(prefix, e.name)) : [join(prefix, e.name)])).sort();
}
