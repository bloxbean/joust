#!/usr/bin/env node
// joust: JOUST contracts with npm only (ADR-0015 D9), the npm side of ADR-0017's one `joust` command.
//   joust build                 compile contracts/ (.java, .jsc) into build/joust/
//   joust verify                build and check declared properties with the JVM runner and Z3 (ADR-0025)
//   joust fmt [--check] [paths] format the .jsc files (contracts/ by default) in place
//   joust deploy [--network n]  publish the reference scripts; write build/joust/deployments.<n>.json
//   joust dev [--network n] [--port p]  attach to the chain (DevKit/Yaci Store, or Blockfrost), build, deploy, rebuild
//                               on save, serve the page with the chain API proxied at /chain
//   joust prepare-server [--network n] [--port p] [--origin url]  existing deployment, unsigned transactions only
//   joust serve [--network n] [--dir dist] [--port p]  serve a built page (vite build) as static files, with the chain
//                               API proxied at /chain (and a DevKit's faucet): nothing built, deployed or bundled
//   joust version | help | new
//
// ADR-0017 D5/D9: version, help (also `<cmd> --help`) and new are answered here and never run project code. Project
// commands run at the npm project's root, and by the project's own @julclang/joust: a global or other copy hands over.
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync, realpathSync } from 'node:fs';
import { constants } from 'node:os';
import { fileURLToPath } from 'node:url';
import { locate, resolveJoust } from '../src/project.js';

// The directory joust was started in: a project command runs at the project's root, and the paths it is given are this one's.
const INVOKED = process.cwd();
const VERSION = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8')).version;
const SELF = realpathSync(fileURLToPath(import.meta.url));

// A hand-over names its target; only that target honours it, and nothing this process starts inherits it (D5.5).
const deferredTo = process.env.JOUST_DEFERRED;
delete process.env.JOUST_DEFERRED;
const handedOver = deferredTo === SELF;

const COMMANDS = {
  verify: 'verify [--property <id>]... [--backend z3] [--assurance high] [--expected <file>] [--traces] [--src <dir>] [--out <dir>]   source-model preview (JDK 25, Z3 and @julclang/joust-proof)',
  build: 'build [--verify | [--accept-abi[=<Contract>@<committed>..<new>]] [--accept-lock]] [--traces]   compile contracts/ (.java, .jsc) into build/joust/',
  scenario: 'scenario replay <file.json> | scenario test [dir] [--profile] [--compare <file.json>] [--coverage] [--min-coverage <percent>] [--merge-coverage <file.json>]   replay Playground scenarios offline',
  explore: 'explore <Contract> --output <file.html> [--network <name> [--instance <unit>]]   browse deployments and optional token history',
  visualize: 'visualize <Contract> --output <file.html>   export an offline instance lifecycle and operation list',
  abi: 'abi diff <Contract> [--upgrade] [--out <file>]   (<Contract>: package.Name, or a Name only one contract has) the committed ABI manifest and the one the build computes now, with their SHA-256',
  fmt: 'fmt [--check] [<file or dir>...]   format the .jsc files (contracts/ by default) in place; --check lists those that are not (exit 0 formatted, 1 not formatted, 2 refused, 3 usage)',
  test: 'test [--coverage] [--min-coverage <percent>] [--merge-coverage <file.json>] [-- <node --test args>]   build, then run test/*.test.js offline (an in-memory ledger: @julclang/joust/test)',
  deploy: 'deploy [--network <name>]   publish the reference scripts; write build/joust/deployments.<name>.json',
  dev: 'dev [--network <name>] [--port <port>] [--accept-abi]   build, deploy, rebuild on save, serve the page',
  playground: 'playground [--mode offline|devkit] [--network <name>] [--port <port>] [--accept-abi] [--accept-lock] [--no-open]   build, then a browser playground for every contract: identities, forms, an offline ledger or Yaci DevKit (ADR-0024); in a Gradle project: ./gradlew build joustHostSpec and the JVM dev host',
  'prepare-server': 'prepare-server [--network <name>] [--port <port>] [--origin <origin>]...   prepare unsigned transactions for an existing deployment (mainnet use discouraged)',
  serve: 'serve [--network <name>] [--dir <dir>] [--port <port>]   serve a built page with the chain API proxied',
  version: 'version                     this joust\'s version',
  help: 'help [<command>]            this help',
  new: 'new <dir>                   how to create a project (npm create joust, or the native joust new)',
};

const usage = (topic) => {
  if (topic && COMMANDS[topic]) return `joust ${COMMANDS[topic]}`;
  return [`joust ${VERSION} (npm): JOUST contracts with npm`, '', 'Usage: joust <command> [args]', '',
    ...Object.values(COMMANDS).map((l) => `  ${l}`), '',
    'Tests run with npm test. Gradle (Java) projects come from the native joust: brew install bloxbean/tap/joust.'].join('\n');
};

const args = process.argv.slice(2);
const [cmd] = args;
const end = args.indexOf('--');
const wantsHelp = (end < 0 ? args : args.slice(0, end)).some((a) => a === '--help' || a === '-h');

/** A word for the shell: as typed when plain, single-quoted otherwise (the hint is copied into a terminal). */
const shellWord = (w) => (/^[A-Za-z0-9._\/@:+-]+$/.test(w) ? w : `'${w.replaceAll("'", "'\\''")}'`);

/**
 * The options of `joust new` as the native joust reads them (-t x, --template x, --template=x, -t=x), for the hint: the
 * command that does what was asked, with every option kept (PR #282 review F2).
 */
function newOptions(rest) {
  const names = { '-t': 'template', '--template': 'template', '-l': 'lang', '--lang': 'lang', '--onchain': 'onchain',
    '-p': 'package', '--package': 'package' };
  const o = {};
  for (let i = 0; i < rest.length; i++) {
    const a = rest[i];
    const eq = a.indexOf('=');
    const name = a.startsWith('-') && eq > 0 ? a.slice(0, eq) : a;
    if (Object.hasOwn(names, name)) {   // not an inherited name: a directory called constructor stays a directory
      o[names[name]] = name === a ? rest[++i] : a.slice(eq + 1);
    } else if (!a.startsWith('-') && o.dir === undefined) {
      o.dir = a;
    }
  }
  return o;
}

function newCommand(rest) {
  const o = newOptions(rest);
  const dir = shellWord(o.dir ?? 'joust-app');
  const flag = (f, v) => (v === undefined ? [] : [`${f} ${shellWord(v)}`]);
  if (o.template === 'gradle' || o.package !== undefined) {
    const native = ['joust new', dir, ...flag('-t', o.template), ...flag('-l', o.lang), ...flag('--onchain', o.onchain),
      ...flag('-p', o.package)].join(' ');
    console.error('joust new: Gradle projects come from the native joust (brew install bloxbean/tap/joust, or the'
      + ' release archive at https://github.com/bloxbean/joust/releases): ' + native);
    return 2;
  }
  const flags = [...flag('--template', o.template), ...flag('--lang', o.lang), ...flag('--onchain', o.onchain)].join(' ');
  console.error(`joust new: the npm joust creates nothing itself. Run:\n\n  npm create joust ${dir}${flags ? ` -- ${flags}` : ''}\n`);
  return 2;
}

async function project() {
  // Previous releases ignored unknown build flags. Never send them a verification
  // request disguised as an ordinary build, even through a global launcher.
  const delegated = [...args];
  if (cmd === 'build') {
    const count = args.filter(a => a === '--verify').length;
    if (count > 1 || args.some(a => a.startsWith('--verify=')) ||
        (!count && args.some(a => /^--(?:assurance|expected|property|backend)(?:=|$)/.test(a)))) {
      console.error('joust build: unsupported option or missing --verify (see joust verify --help)');
      return 2;
    }
    if (count) {
      delegated[0] = 'verify';
      delegated.splice(delegated.indexOf('--verify'), 1);
    }
  }
  const p = locate();
  if (!p) {
    // No trusted project from here (none, the filesystem root, or one in a directory another user owns): never act on
    // the working directory with this copy (ADR-0017 D9; PR #55 IC10).
    console.error(`joust: '${cmd}' needs a JOUST project, and none was found from ${process.cwd()} (a joust.config.json,`
      + ' or a package.json depending on @julclang/joust, in a directory you own; JOUST_SAFE_DIRS lists others).'
      + ' Create one with npm create joust.');
    return 2;
  }
  if (p.kind === 'gradle') {
    // These commands use the playground's Gradle snapshot and the build's own wrapper.
    if (!['playground', 'visualize', 'scenario'].includes(cmd)) {
      console.error(`joust: ${p.root} is a Gradle build; this is the npm joust. Use ./gradlew (or the native joust:`
        + ' brew install bloxbean/tap/joust).');
      return 2;
    }
    process.chdir(p.root);
  }
  if (p?.kind === 'npm') {
    const own = resolveJoust(p.root);
    if (!own) {
      // The project chooses the implementation (ADR-0017 D4): never this copy in its place (PR #55 IC3).
      console.error(`joust: ${p.root} is an npm project without @julclang/joust installed; run npm install first`
        + ` (then joust ${cmd}, or npm run <script>)`);
      return 1;
    }
    if (own.bin !== SELF) {
      if (handedOver) {
        console.error(`joust: handed over to ${SELF}, but ${p.root} resolves to ${own.bin}; not handing over again`);
        return 1;
      }
      // Ctrl-C reaches the child too: this process waits for it and returns its status (128 + n for a signal).
      process.on('SIGINT', () => {});
      const r = spawnSync(process.execPath, [own.bin, ...delegated], {
        cwd: p.root, stdio: 'inherit', env: { ...process.env, JOUST_DEFERRED: own.bin },
      });
      if (r.status !== null) return r.status;
      return r.signal ? 128 + (constants.signals[r.signal] ?? 0) : 1;
    }
    process.chdir(p.root);   // as npm run: joust.config.json and contracts/ are the root's
  }
  const { loadConfig } = await import('../src/config.js');
  let config;
  try { config = loadConfig(); }
  catch (error) {
    if (cmd === 'prepare-server') throw Error('Cannot read joust.config.json');
    throw error;
  }
  const flag = (name) => {
    const i = args.indexOf('--' + name);
    return i >= 0 ? args[i + 1] : undefined;
  };
  if (cmd === 'verify' || (cmd === 'build' && args.some((a) => /^--verify(?:=|$)/.test(a)))) {
    const { verify } = await import('../src/verify.js');
    return verify(config, args);
  }
  switch (cmd) {
    case 'build': {
      const { build } = await import('../src/build.js');
      // ADR-0021 D7a (ADR-0018 D12 amended): --accept-abi=<Contract>@<committed-sha256|none>..<new-sha256> accepts that one
      // contract, bound to the two manifests reviewed; a bare --accept-abi accepts every changed manifest, as before.
      const bound = args.find((a) => a.startsWith('--accept-abi='));
      let acceptAbi = args.includes('--accept-abi');
      if (bound) {
        const { parseBoundAcceptance } = await import('../src/abi.js');
        acceptAbi = parseBoundAcceptance(bound.slice('--accept-abi='.length));
        if (!acceptAbi) {
          console.error('joust build: --accept-abi=<Contract>@<committed-sha256 or none>..<new-sha256> (from joust abi diff <Contract>)');
          return 2;
        }
      }
      const r = await build({ src: flag('src') ?? config.contracts, out: flag('out') ?? config.out, acceptAbi,
        acceptLock: args.includes('--accept-lock'), traces: args.includes('--traces') });
      return r.ok ? 0 : 1;
    }
    case 'scenario': {
      const { scenarioCommand } = await import('../src/scenarios.js');
      return scenarioCommand(args.slice(1), config, p.kind === 'gradle');
    }
    case 'explore': {
      const { exploreCommand } = await import('../src/explore.js');
      return exploreCommand(args.slice(1), config);
    }
    case 'visualize': {
      const [, name, option, output] = args;
      if (args.length !== 4 || !name || name.startsWith('-') || option !== '--output'
        || output.startsWith('-') || !/\.html?$/i.test(output)) {
        console.error('usage: joust ' + COMMANDS.visualize);
        return 2;
      }
      const { visualize } = await import('../src/visualize.js');
      await visualize({ name, output, config, gradle: p.kind === 'gradle' });
      return 0;
    }
    case 'abi': {
      // ADR-0021 D7a: `joust abi diff <Contract>`, what Accept ABI… shows before anything is accepted. Writes nothing into
      // the project (the build runs in memory); --out writes the diff as JSON (the extension's own storage).
      if (args[1] !== 'diff' || !args[2] || args[2].startsWith('-')) {
        console.error(`usage: joust ${COMMANDS.abi}`);
        return 2;
      }
      const { compile } = await import('../src/build.js');
      const { abiDiff } = await import('../src/abi.js');
      const r = await compile({ src: flag('src') ?? config.contracts, out: config.out });
      if (!r.generated?.length) {
        for (const d of r.diagnostics ?? []) console.error(`${d.severity}${d.code ? `[${d.code}]` : ''}: ${d.message}`);
        return 1;
      }
      const d = abiDiff({ generated: r.generated, srcDir: flag('src') ?? config.contracts, contract: args[2] });
      if (d.error) {
        console.error(`joust abi diff: ${d.error}`);
        return 1;
      }
      console.log(`${d.contract} (${d.file})`);
      console.log(`--- committed ${d.path} sha256 ${d.committed.sha256}`);
      console.log(d.committed.text ?? '(none)');
      console.log(`+++ now sha256 ${d.now.sha256}`);
      console.log(d.now.text);
      console.log(d.committed.sha256 === d.now.sha256 ? 'unchanged' : `accept it with: joust build --accept-abi=${d.contract}@${d.committed.sha256}..${d.now.sha256}`);
      if (args.includes('--upgrade')) {
        const { upgradeReport, printUpgrade } = await import('../src/upgrade.js');
        d.upgrade = upgradeReport(d, r, config.out);
        printUpgrade(d.upgrade);
      }
      const out = flag('out');
      if (out) {
        const { writeFileSync } = await import('node:fs');
        writeFileSync(out, JSON.stringify(d, null, 2) + '\n');
      }
      return 0;
    }
    case 'fmt': {
      // ADR-0021 r9 §15: the engine's lang.format; a file that does not parse is reported and left as it was (F4).
      // #120 F5: exit 0 formatted, 1 not formatted (--check), 2 refused, 3 usage. S3: the default target only inside the project.
      const { fmt, defaultTarget, FMT_USAGE } = await import('../src/fmt.js');
      const paths = args.slice(1).filter((a) => a !== '--check');
      if (paths.some((a) => a.startsWith('-'))) {
        console.error(`usage: joust ${COMMANDS.fmt}`);
        return FMT_USAGE;
      }
      // #120 F10: named paths are the invoking directory's (the command itself runs at the project's root).
      const { resolve: resolvePath } = await import('node:path');
      let targets = paths.map((p) => resolvePath(INVOKED, p));
      if (!targets.length) {
        const t = defaultTarget(process.cwd(), config.contracts);
        if (t.error) {
          console.error(`joust fmt: ${t.error}`);
          return FMT_USAGE;
        }
        targets = [t.path];
      }
      return fmt({ paths: targets, check: args.includes('--check'), root: process.cwd(), contracts: defaultTarget(process.cwd(), config.contracts).path ?? null });
    }
    case 'deploy': {
      const { deploy } = await import('../src/deploy.js');
      await deploy({ config, networkName: flag('network') });
      return 0;
    }
    case 'prepare-server':
    case 'dev':
    case 'serve': {
      let d;
      if (cmd === 'prepare-server') {
        const { prepareServer, prepareOptions } = await import('../src/prepare-server.js');
        d = await prepareServer({ config, ...prepareOptions(args.slice(1)) });
      } else {
        const run = cmd === 'dev' ? (await import('../src/dev.js')).dev : (await import('../src/serve.js')).serve;
        d = await run({ config, networkName: flag('network'), dir: flag('dir'),
          port: flag('port') ? Number(flag('port')) : undefined, acceptAbi: args.includes('--accept-abi') });
      }
      const stop = async () => { await d.close(); process.exit(0); };
      process.on('SIGINT', stop);
      process.on('SIGTERM', stop);
      process.on('SIGHUP', stop);   // a closed terminal stops it as Ctrl-C does (the journal's lock released)
      return undefined;   // keeps running
    }
    case 'playground': {
      // ADR-0024 D3: offline by default (it never attaches to or starts a network); --mode devkit on a Yaci DevKit only.
      const { playground } = await import('../src/playground/index.js');
      let p;
      try {
        p = await playground({ config, mode: flag('mode') ?? 'offline', networkName: flag('network'),
          port: flag('port') ? Number(flag('port')) : undefined, acceptAbi: args.includes('--accept-abi'),
          acceptLock: args.includes('--accept-lock'), open: !args.includes('--no-open') });
      } catch (e) {
        console.error(e.message);
        return 1;
      }
      const stop = async () => { await p.close(); process.exit(0); };
      process.on('SIGINT', stop);
      process.on('SIGTERM', stop);
      process.on('SIGHUP', stop);   // a closed terminal stops it as Ctrl-C does (the journal's lock released)
      return undefined;   // keeps running
    }
    case 'test': {
      // ADR-0018 D14 (M4c): build, then the project's tests (test/*.test.js) with Node's runner. They run offline when
      // they use @julclang/joust/test (an in-memory ledger, the validators evaluated by the runtime engine); nothing here
      // needs a chain.
      const options = args.slice(1, end < 0 ? undefined : end);
      const { coverageOptions, withCoverage } = await import('../src/test/run-coverage.js');
      let coverage;
      try {
        coverage = coverageOptions(options);
      } catch (error) {
        console.error('joust test: ' + error.message);
        return 2;
      }
      const { build } = await import('../src/build.js');
      const r = await build({ src: config.contracts, out: config.out, traces: options.includes('--traces') });
      if (!r.ok) return 1;
      const { readdirSync } = await import('node:fs');
      const tests = existsSync('test') ? readdirSync('test').filter((f) => f.endsWith('.test.js')).sort().map((f) => `test/${f}`) : [];
      if (!tests.length) {
        console.error('joust test: no test/*.test.js');
        return 1;
      }
      const run = env => spawnSync(process.execPath, ['--test', '--test-concurrency=1', ...(end >= 0 ? args.slice(end + 1) : []), ...tests],
        { stdio: 'inherit', env: { ...process.env, JOUST_OFFLINE: '1', ...env } }).status ?? 1;
      return coverage.enabled ? withCoverage(r.contracts, run, config.out, coverage) : run();
    }
    default:
      console.error(`joust: unknown command '${cmd}' (this is the npm joust, @julclang/joust ${VERSION})\n\n${usage()}`);
      return 2;
  }
}

async function main() {
  if (!cmd) {
    console.log(usage());
    return 0;
  }
  if (wantsHelp) {
    console.log(usage(cmd.startsWith('-') || cmd === 'help' ? args[1] : cmd));
    return 0;
  }
  if (['version', '--version', '-V', '-v'].includes(cmd)) {
    console.log(`joust ${VERSION} (npm)`);
    return 0;
  }
  if (cmd === 'help') {
    console.log(usage(args[1]));
    return 0;
  }
  if (cmd === 'new') return newCommand(args.slice(1));
  if (cmd.startsWith('-')) {
    console.error(`joust: unknown option ${cmd} (this is the npm joust; see joust help)`);
    return 2;
  }
  return project();
}

try {
  const code = await main();
  if (code !== undefined) process.exit(code);
} catch (e) {
  console.error('joust: ' + e.message);
  process.exit(e.code === 'JOUST_USAGE' ? 2 : 1);
}
