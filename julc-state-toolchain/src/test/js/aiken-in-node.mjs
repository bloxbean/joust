// ADR-0026 D11 (r24): the Node-only Aiken engine (@julclang/joust-aiken) in Node, as `joust build` drives it with
// "onchain": "aiken": phase one in the engine, the pinned compiler on its project (js/joust/src/aiken.js, the npm build's own
// code), then phase two in the engine. The scripts, descriptions and resources must be Gradle's (examples/dsl-aiken, built
// with the same compiler), and every check of the JVM build must refuse a tampered report here too. The base engine's
// refusal of joust.onchain=aiken is build-in-node.mjs (issue #250 V400).
// Usage: node aiken-in-node.mjs <aiken engine dir> <aiken binary> <dsl .jsc dir> <probe .jsc dir> <dsl-aiken classes dir> <contract>...

import { mkdtempSync, readFileSync, readdirSync, rmSync, existsSync, realpathSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { loadImage } from '../../../../js/joust-runtime/src/load.js';
import { compileProject, fromBase64, toBase64 } from '../../../../js/joust/src/aiken.js';

const [engineDir, binary, dslJsc, probeJsc, classes, ...contracts] = process.argv.slice(2);
const PKG = 'org/julclang/state/examples/dsl';
const started = Date.now();
const engine = await loadImage(resolve(engineDir, 'joust-toolchain-aiken.js'));
console.log(`Aiken engine ready in ${Date.now() - started} ms (${engine.version ?? ''})`);
let failures = 0;
const fail = (m) => {
  console.log('FAIL ' + m);
  failures++;
};

const files = {};
for (const c of contracts) {
  const dir = existsSync(join(dslJsc, PKG, `${c}.jsc`)) ? dslJsc : probeJsc;
  files[`${PKG}/${c}.jsc`] = readFileSync(join(dir, PKG, `${c}.jsc`), 'utf8');
}
const parent = realpathSync(mkdtempSync(join(tmpdir(), 'aiken-in-node-')));
process.on('exit', () => rmSync(parent, { recursive: true, force: true }));

const phaseOne = (f = files) => engine.joust.aikenPhaseOne({ files: f, options: { 'joust.onchain': 'aiken' }, javaLibraries: {}, packages: {} });
const attach = (one, run, over = {}) => engine.joust.aikenAttach({ handle: one.handle, where: run.dir, before: toBase64(run.before),
  after: toBase64(run.after), blueprint: Buffer.from(run.blueprint).toString('base64'), versionExit: run.versionExit,
  versionOutput: run.versionOutput, binary: run.binary, compilerSha256: run.compilerSha256, ...over });

// The npm path, end to end.
let t = Date.now();
const one = phaseOne();
if (!one.result.ok || !one.handle) {
  fail(`phase one: ${JSON.stringify(one.result.diagnostics).slice(0, 2000)}`);
  process.exit(1);
}
console.log(`phase one: ${Object.keys(one.projectFiles).length} project files, trace level ${one.traceLevel}, ${Date.now() - t} ms`);
t = Date.now();
const run = compileProject({ projectFiles: fromBase64(one.projectFiles), binary, traceLevel: one.traceLevel, parent });
console.log(`aiken build: ${Date.now() - t} ms in ${run.dir}`);
t = Date.now();
const two = attach(one, run);
if (!two.result.ok) {
  fail(`attach: ${JSON.stringify(two.result.diagnostics).slice(0, 2000)}`);
  process.exit(1);
}
console.log(`phase two: ${two.result.contracts.length} contracts, ${Object.keys(two.resources).length} resources, ${Date.now() - t} ms`);

// Gradle's outputs: the description and every resource the engine hands off, byte for byte.
const fqcn = (c) => `${PKG.replaceAll('/', '.')}.${c}`;
for (const c of contracts) {
  const got = two.result.contracts.find((x) => x.name === c);
  if (!got) {
    fail(`${c}: not built`);
    continue;
  }
  const gradle = readFileSync(join(classes, 'META-INF', 'joust', `${fqcn(c)}.json`), 'utf8');
  if (got.descriptionJson !== gradle) fail(`${c}: the description differs from Gradle's`);
  const hash = JSON.parse(got.descriptionJson)['x-joust']?.onchain?.scriptHash;
  if (!hash || hash !== got.scriptHash) fail(`${c}: the description names ${hash}, the script is ${got.scriptHash}`);
  const record = JSON.parse(readFileSync(join(classes, 'META-INF', 'joust', 'onchain', `${fqcn(c)}.json`), 'utf8'));
  if (record.scriptHash !== got.scriptHash) fail(`${c}: Gradle's build record names ${record.scriptHash}, the engine built ${got.scriptHash}`);
  else console.log(`${c}: ${got.scriptSizeBytes} bytes, ${got.scriptHash} (Gradle's)`);
}
const resources = Object.keys(two.resources);
if (!resources.some((p) => p.startsWith('META-INF/joust/onchain/'))) fail('no build records among the resources');
for (const p of resources) {
  const f = join(classes, ...p.split('/'));
  if (!existsSync(f)) fail(`${p}: not in Gradle's output`);
  else if (readFileSync(f, 'utf8') !== two.resources[p]) fail(`${p}: differs from Gradle's`);
}
if (!Object.keys(two.sources).every((p) => p.endsWith('Aiken.java'))) fail(`the pins: ${Object.keys(two.sources)}`);

// The handle is spent.
const refused = (label, r, code, fragment) => {
  const d = r.result.diagnostics.find((x) => x.code === code && x.severity === 'error');
  const scripts = r.result.contracts.filter((c) => c.scriptCborHex);
  if (r.result.ok || !d || !d.message.includes(fragment) || scripts.length || Object.keys(r.resources ?? {}).length) {
    fail(`${label}: expected ${code} naming "${fragment}", nothing attached: ${JSON.stringify(r.result.diagnostics).slice(0, 1200)}`);
  } else {
    console.log(`refused ${label}: ${code}`);
  }
};
refused('a spent handle', attach(one, run), 'JSC1404', 'no phase one is waiting');
refused('an unknown handle', attach({ handle: 'aiken-0' }, run), 'JSC1404', 'no phase one is waiting');

// Each tampered report, on a fresh phase one: refused with the JVM build's code and message.
const edit = (tree, pick, change) => {
  const out = { ...tree };
  const p = Object.keys(out).find(pick);
  out[p] = change(out[p]);
  return out;
};
const appended = (b) => Buffer.concat([Buffer.from(b), Buffer.from('// changed\n')]);
const cases = [
  ['a changed module', { after: edit(run.after, (p) => p.startsWith('lib/') && !p.startsWith('lib/joust/'), appended) }, 'JSC1404', 'is not the one assembled'],
  ['an added validator', { after: { ...run.after, 'validators/extra.ak': Buffer.from('// extra\n') } }, 'JSC1404', 'is not the one assembled'],
  ['a changed stdlib', { after: edit(run.after, (p) => p.startsWith('build/packages/aiken-lang-stdlib/lib/'), appended) }, 'JSC1403', 'the stdlib in'],
  ['a changed support library', { after: edit(run.after, (p) => p.startsWith('lib/joust/'), appended) }, 'JSC1404', 'the support library in'],
  ['another compiler', { versionOutput: 'aiken v1.1.24' }, 'JSC1401', 'JOUST runs only Aiken'],
  ['a failed --version', { versionExit: 1 }, 'JSC1401', '--version exited with 1'],
  ['a malformed blueprint', { blueprint: Buffer.from('{') }, 'JSC1404', 'is malformed'],
];
for (const [label, over, code, fragment] of cases) {
  const o = phaseOne();
  const r = { ...run, ...over };
  refused(label, attach(o, r, { before: toBase64(r.before), after: toBase64(r.after), blueprint: Buffer.from(r.blueprint).toString('base64') }), code, fragment);
}
// A blueprint with no compiler version of the pin.
{
  const o = phaseOne();
  const other = Buffer.from(Buffer.from(run.blueprint).toString('utf8').replaceAll('v1.1.23', 'v1.1.22'));
  refused('a blueprint of another compiler', attach(o, run, { blueprint: other.toString('base64') }), 'JSC1401', 'was written by Aiken');
}
// A discarded handle is spent too.
{
  const o = phaseOne();
  if (!engine.joust.aikenDiscard({ handle: o.handle }).ok) fail('discard');
  refused('a discarded handle', attach(o, run), 'JSC1404', 'no phase one is waiting');
}

console.log(failures ? `${failures} failure(s)` : `the Aiken engine builds what Gradle builds, and refuses what it refuses (${Date.now() - started} ms)`);
process.exit(failures ? 1 : 0);
