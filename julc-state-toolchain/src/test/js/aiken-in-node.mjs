// ADR-0026 D11 (r24): the Node-only Aiken engine (@julclang/joust-aiken) in Node, as `joust build` drives it with
// "onchain": "aiken": phase one in the engine, the pinned compiler on its project (js/joust/src/aiken.js, the npm build's own
// code), then phase two in the engine. The scripts, descriptions and resources must be Gradle's (examples/dsl-aiken, built
// with the same compiler), and every check of the JVM build must refuse a tampered report here too. The base engine's
// refusal of joust.onchain=aiken is build-in-node.mjs (issue #250 V400).
// #254 C140: the transition programs are the JuLC build's (the image's own joust.build on the same files), and the runtime
// engine initialises a contract from what phase two attached.
// Each `--module <label> <synced .jsc dir> <classes dir> <contracts>` (after the contracts; at least one) then builds a whole
// Aiken module of the Gradle path through the engine, every .jsc file it syncs (exactly <contracts> contracts), as
// AikenToolchainParityTest and its M3/M4 twins do on the JVM: the module's hand-off files and build records (the same set,
// byte for byte), each returned script, hash and size (the hand-off's), descriptions, pins and transition programs must be
// Gradle's. Every feature the JVM Aiken path builds then runs in the engine too (params,
// reads, owned and keyed objects, purposes, batched intents, maps, libraries), not only the M1 contracts above.
// Usage: node aiken-in-node.mjs <aiken engine dir> <runtime engine dir> <aiken binary> <dsl .jsc dir> <probe .jsc dir>
//   <dsl-aiken classes dir> <contract>... --module <label> <synced .jsc dir> <classes dir> <contracts> [--module ...]...

import { mkdtempSync, readFileSync, readdirSync, rmSync, existsSync, realpathSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { loadImage } from '../../../../js/joust-runtime/src/load.js';
import { compileProject, fromBase64, toBase64 } from '../../../../js/joust/src/aiken.js';

const argv = process.argv.slice(2);
const firstModule = argv.indexOf('--module');
const [engineDir, runtimeDir, binary, dslJsc, probeJsc, classes, ...contracts] = firstModule < 0 ? argv : argv.slice(0, firstModule);
const modules = [];
// #286 F4: the modules are required (without them only the M1 list above would run, and pass).
if (firstModule < 0) throw new Error('usage: at least one --module <label> <synced .jsc dir> <classes dir> <contracts>');
for (let i = firstModule; i < argv.length; i += 5) {
  if (argv[i] !== '--module' || i + 4 >= argv.length || !/^[1-9][0-9]*$/.test(argv[i + 4])) {
    throw new Error(`usage: --module <label> <synced .jsc dir> <classes dir> <contracts> (at ${argv.slice(i)})`);
  }
  modules.push({ label: argv[i + 1], synced: argv[i + 2], classes: argv[i + 3], count: Number(argv[i + 4]) });
}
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
// The report goes as JSON text (#254 C162).
const report = (one, run, over = {}) => ({ handle: one.handle, where: run.dir, before: toBase64(run.before),
  after: toBase64(run.after), blueprint: Buffer.from(run.blueprint).toString('base64'), versionExit: run.versionExit,
  versionOutput: run.versionOutput, binary: run.binary, compilerSha256: run.compilerSha256, ...over });
const attach = (one, run, over = {}) => engine.joust.aikenAttach(JSON.stringify(report(one, run, over)));

// The npm path, end to end.
let t = Date.now();
const one = phaseOne();
if (!one.result.ok || !one.handle) {
  fail(`phase one: ${JSON.stringify(one.result.diagnostics).slice(0, 2000)}`);
  process.exit(1);
}
console.log(`phase one: ${Object.keys(one.projectFiles).length} project files, trace level ${one.traceLevel}, ${Date.now() - t} ms`);
t = Date.now();
const run = await compileProject({ projectFiles: fromBase64(one.projectFiles), binary, traceLevel: one.traceLevel, parent });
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

// #254 C140: the transition programs (D2, D3: the runtime runs them) are the JuLC build's of the same files, and phase one
// warned about none.
const julc = engine.joust.build({ files, options: {}, javaLibraries: {}, packages: {} });
if (!julc.ok) fail(`the JuLC build: ${JSON.stringify(julc.diagnostics).slice(0, 1200)}`);
const notCompiled = [...one.result.diagnostics, ...two.result.diagnostics].filter((d) => d.message.includes('not compiled'));
if (notCompiled.length) fail(`transition programs not compiled: ${JSON.stringify(notCompiled).slice(0, 1200)}`);
for (const c of two.result.contracts) {
  const j = julc.contracts?.find((x) => x.name === c.name);
  const mine = c.transitions ?? {};
  if (!Object.keys(mine).length) fail(`${c.name}: no transition programs`);
  if (!j) fail(`${c.name}: not in the JuLC build`);
  else if (JSON.stringify(Object.entries(mine).sort()) !== JSON.stringify(Object.entries(j.transitions ?? {}).sort())) {
    fail(`${c.name}: the transition programs differ from the JuLC build's (${Object.keys(mine)} vs ${Object.keys(j.transitions ?? {})})`);
  } else {
    console.log(`${c.name}: ${Object.keys(mine).length} transition programs, the JuLC build's`);
  }
}

// #254 C140: the runtime engine prepares Counter2's init from the attached contract (its description, Aiken script,
// transition programs and manifest), over an in-memory chain (offline.js's snapshot shape).
{
  const runtime = await loadImage(resolve(runtimeDir, 'joust-runtime.js'));
  const counter = two.result.contracts.find((c) => c.name === 'Counter2');
  const params = JSON.parse(readFileSync(new URL('../../../../js/joust/src/test/protocol-params.json', import.meta.url), 'utf8'));
  const address = 'addr_test1qqgdzxp950m234e9m73ev5ydaq0s6y3rrxg8xudf466022vumuphxlrupnjqt0jpl34pyvrpr2sxrmcq4mm2xstrmx8snvqcx6';
  const zeroTimeMs = 1_700_000_000_000;
  const slot = Math.floor((Date.now() - zeroTimeMs) / 1000);
  const call = { contract: fqcn('Counter2'), kind: 'init', method: 'init', instance: null, object: null, args: {},
    pay: { lovelace: '0', assets: [] }, address,
    walletUtxos: [{ txHash: '11'.repeat(32), index: 0, address, value: [{ unit: 'lovelace', quantity: '300000000' }], datumHash: null,
      inlineDatum: null, referenceScriptHash: null }] };
  const snapshot = { tip: { slot, hash: '22'.repeat(32), height: slot, number: slot, epoch: 0, time: Math.floor((zeroTimeMs + slot * 1000) / 1000) },
    protocolParams: params, utxos: {}, assetUtxos: {}, outputs: [], absent: [], scripts: {} };
  const contractsIn = two.result.contracts.map((c) => ({ description: c.descriptionJson, script: c.scriptCborHex, transitions: c.transitions,
    manifest: c.manifestJson }));
  const prepare = () => runtime.joust.prepare({ call: JSON.stringify(call), snapshot: JSON.stringify(snapshot), contracts: contractsIn,
    zeroSlot: 0n, zeroTimeMs: BigInt(zeroTimeMs), slotLengthMs: 1000n, ttlMs: 20000n, networkId: 0, mapNodes: {} });
  // A chain where the contract's reference script is published at its own address (as joust deploys it), and nothing
  // else: each read the engine needs is answered from that (the snapshot's shape is a recorded prepare's).
  const refUtxo = { tx_hash: '33'.repeat(32), output_index: 0, amount: [{ unit: 'lovelace', quantity: '30000000' }], data_hash: null,
    inline_datum: null, reference_script_hash: counter?.scriptHash ?? null };
  let r = prepare();
  const asked = [];
  for (let i = 0; i < 12 && !r.ok && r.needKind; i++) {
    asked.push(`${r.needKind} ${r.needKey}`);
    if (r.needKind === 'utxos' || r.needKind === 'assetUtxos') {
      const holds = r.needKind === 'utxos' && r.needKey.startsWith('addr_test1w') && !snapshot.outputs.length;
      const wallet = r.needKind === 'utxos' && r.needKey === address ? [{ tx_hash: '11'.repeat(32), output_index: 0, address,
        amount: [{ unit: 'lovelace', quantity: '300000000' }], data_hash: null, inline_datum: null, reference_script_hash: null }] : [];
      snapshot[r.needKind][r.needKey] = holds ? [{ ...refUtxo, address: r.needKey }] : wallet;
      if (holds) {
        snapshot.outputs.push({ ...refUtxo, address: r.needKey });
        snapshot.scripts[counter.scriptHash] = { type: 'null', cborHex: counter.scriptCborHex };
      }
    } else {
      break;
    }
    r = prepare();
  }
  if (!r.ok) console.log(`  the runtime engine asked for: ${asked.join(', ')}`);
  if (!counter) fail('Counter2: not attached');
  else if (!r.ok || !r.cbor) fail(`Counter2.init in the runtime engine: ${JSON.stringify(r, (k, v) => (typeof v === "bigint" ? String(v) : v)).slice(0, 1200)}`);
  else console.log(`Counter2.init prepared by the runtime engine from the attached contract (${r.cbor.length / 2} bytes)`);
  // The check bites: the same contract without its programs (what phase two attached before C140) is refused.
  const bare = contractsIn.map((c) => (c.description === counter?.descriptionJson ? { ...c, transitions: {} } : c));
  const without = runtime.joust.prepare({ call: JSON.stringify(call), snapshot: JSON.stringify(snapshot), contracts: bare, zeroSlot: 0n,
    zeroTimeMs: BigInt(zeroTimeMs), slotLengthMs: 1000n, ttlMs: 20000n, networkId: 0, mapNodes: {} });
  if (without.ok) fail('Counter2.init was prepared without its transition programs');
  else console.log(`  without its programs: refused (${String(without.error).slice(0, 120)})`);
}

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
// #254 C149: a report that does not decode spends the handle (JSC1404); a valid report on it afterwards is refused.
{
  const o = phaseOne();
  if (!/^aiken-[0-9a-f]{32}$/.test(o.handle)) fail(`the handle is not opaque: ${o.handle}`);
  refused('an undecodable blueprint', attach(o, run, { blueprint: '!' }), 'JSC1404', 'cannot be read');
  refused('the handle after an undecodable report', attach(o, run), 'JSC1404', 'no phase one is waiting');
  // #254 C162: a member of the wrong type (an object for the blueprint, a string for the exit code) spends it too.
  for (const over of [{ blueprint: {} }, { versionExit: 'zero' }, { before: [] }]) {
    const p = phaseOne();
    refused(`a report with ${JSON.stringify(over)}`, attach(p, run, over), 'JSC1404', 'cannot be read');
    refused(`the handle after ${JSON.stringify(over)}`, attach(p, run), 'JSC1404', 'no phase one is waiting');
  }
}
// #254 C141: another project's blueprint (the same validators and wire types, another transition body) beside this
// build's own files is refused: the blueprint names its project (preamble.version).
{
  const changed = { ...files };
  const key = `${PKG}/Counter2.jsc`;
  changed[key] = changed[key].replace('require(by > 0,', 'require(by > 10,');
  if (changed[key] === files[key]) fail('Counter2.jsc has no require(by > 0,');
  const oOther = phaseOne(changed);
  const otherRun = await compileProject({ projectFiles: fromBase64(oOther.projectFiles), binary, traceLevel: oOther.traceLevel, parent });
  engine.joust.aikenDiscard({ handle: oOther.handle });
  refused('another project\'s blueprint', attach(phaseOne(), run, { blueprint: Buffer.from(otherRun.blueprint).toString('base64') }), 'JSC1404',
    'another project');
}
// #254 C150: the sources before the build are the project assembled too.
{
  const before = edit(run.before, (p) => p.startsWith('lib/') && !p.startsWith('lib/joust/'), appended);
  refused('other sources before the build', attach(phaseOne(), run, { before: toBase64(before) }), 'JSC1404', 'before its build');
}
// A discarded handle is spent too.
{
  const o = phaseOne();
  if (!engine.joust.aikenDiscard({ handle: o.handle }).ok) fail('discard');
  refused('a discarded handle', attach(o, run), 'JSC1404', 'no phase one is waiting');
}

// Each whole module, through the engine (AikenToolchainParityTest.compare's checks, on the npm path).
const filesUnder = (root, dir = root, out = []) => {
  for (const name of readdirSync(dir).sort()) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) filesUnder(root, p, out);
    else out.push(p.slice(root.length + 1).split(/[\\/]/).join('/'));
  }
  return out;
};
const isLibrary = (text) => /^jsc 1\s+library\s/.test(text);
let moduleContracts = 0;
for (const { label, synced, classes: gradle, count } of modules) {
  t = Date.now();
  // The .jsc files only: the npm build checks the ABI manifests itself (abiGate), and phase one refuses them.
  const all = {};
  for (const name of readdirSync(synced).filter((n) => n.endsWith('.jsc')).sort()) {
    all[`${PKG}/${name}`] = readFileSync(join(synced, name), 'utf8');
  }
  const expected = Object.values(all).filter((text) => !isLibrary(text)).length;
  if (expected !== count) {
    fail(`${label}: ${expected} .jsc contracts in ${synced}, ${count} expected`);
    continue;
  }
  const o = phaseOne(all);
  if (!o.result.ok || !o.handle) {
    const errors = o.result.diagnostics.filter((d) => d.severity === 'error');
    fail(`${label}: phase one: ${JSON.stringify(errors, (k, v) => (typeof v === 'bigint' ? String(v) : v)).slice(0, 2000)}`);
    if (o.handle) engine.joust.aikenDiscard({ handle: o.handle });
    continue;
  }
  const r = await compileProject({ projectFiles: fromBase64(o.projectFiles), binary, traceLevel: o.traceLevel, parent });
  const a = attach(o, r);
  if (!a.result.ok) {
    const errors = a.result.diagnostics.filter((d) => d.severity === 'error');
    fail(`${label}: attach: ${JSON.stringify(errors, (k, v) => (typeof v === 'bigint' ? String(v) : v)).slice(0, 2000)}`);
    continue;
  }
  const before = failures;
  if (a.result.contracts.length !== expected) fail(`${label}: ${a.result.contracts.length} contracts built, ${expected} .jsc contracts`);
  // #286 review F9: the returned contracts are Gradle's, by name, duplicates kept (npm consumes this array, not the resources).
  const returnedNames = a.result.contracts.map((c) => `${c.packageName}.${c.name}`).sort();
  const gradleNames = readdirSync(join(gradle, 'META-INF', 'joust', 'onchain')).filter((n) => n.endsWith('.json')).map((n) => n.slice(0, -5)).sort();
  if (JSON.stringify(returnedNames) !== JSON.stringify(gradleNames)) {
    fail(`${label}: the returned contracts ${JSON.stringify(returnedNames)} are not Gradle's ${JSON.stringify(gradleNames)}`);
  }
  // The hand-off files and build records: the same set as Gradle's, byte for byte.
  const written = filesUnder(gradle).filter((p) => p.startsWith('META-INF/plutus/') || p.startsWith('META-INF/joust/onchain/'));
  const handed = Object.keys(a.resources).sort();
  if (JSON.stringify(written) !== JSON.stringify(handed)) {
    fail(`${label}: the hand-off files and build records differ from Gradle's: only Gradle's ${written.filter((p) => !handed.includes(p))},`
      + ` only the engine's ${handed.filter((p) => !written.includes(p))}`);
  }
  for (const p of handed) {
    const f = join(gradle, ...p.split('/'));
    if (existsSync(f) && readFileSync(f, 'utf8') !== a.resources[p]) fail(`${label}: ${p} differs from Gradle's`);
  }
  // Each pin is the processor's (its generated sources, beside the Gradle build's classes).
  const generated = resolve(gradle, '../../../generated/sources/annotationProcessor/java/main');
  if (Object.keys(a.sources).length !== a.result.contracts.length) fail(`${label}: pins ${Object.keys(a.sources)}`);
  for (const [p, text] of Object.entries(a.sources)) {
    const f = join(generated, ...p.split('/'));
    if (!existsSync(f) || readFileSync(f, 'utf8') !== text) fail(`${label}: the pin ${p} differs from the processor's`);
  }
  // Each contract: its description, and its script the build record's (a parameterized script has no hash before its
  // params are applied: the result names none, and its pin names the unapplied one, as on the JVM).
  for (const c of a.result.contracts) {
    const fq = `${c.packageName}.${c.name}`;
    const description = join(gradle, 'META-INF', 'joust', `${fq}.json`);
    if (!existsSync(description) || readFileSync(description, 'utf8') !== c.descriptionJson) fail(`${label}: ${c.name}: the description differs from Gradle's`);
    const recordFile = join(gradle, 'META-INF', 'joust', 'onchain', `${fq}.json`);
    const record = existsSync(recordFile) ? JSON.parse(readFileSync(recordFile, 'utf8')) : {};
    if (!c.scriptCborHex) fail(`${label}: ${c.name}: no script after phase two`);
    if (c.scriptHash && record.scriptHash !== c.scriptHash) fail(`${label}: ${c.name}: Gradle's build record names ${record.scriptHash}, the engine built ${c.scriptHash}`);
    // #286 F4: the returned script, hash and size are the hand-off's (npm writes the returned values to .plutus and the
    // bundle): a parameterized validator's hash is empty in both.
    const handOff = join(gradle, 'META-INF', 'plutus', ...c.packageName.split('.'), `${c.validatorName}.plutus.json`);
    if (!existsSync(handOff)) fail(`${label}: ${c.name}: no hand-off file ${handOff}`);
    else {
      const h = JSON.parse(readFileSync(handOff, 'utf8'));
      if (c.scriptCborHex !== h.cborHex) fail(`${label}: ${c.name}: the returned script is not the hand-off's`);
      if (c.scriptHash !== h.hash) fail(`${label}: ${c.name}: the returned hash "${c.scriptHash}" is not the hand-off's "${h.hash}"`);
      if (c.scriptSizeBytes !== h.sizeBytes) fail(`${label}: ${c.name}: the returned size ${c.scriptSizeBytes} is not the hand-off's ${h.sizeBytes}`);
      if ((h.params !== '') !== (h.hash === '')) fail(`${label}: ${c.name}: the hand-off's hash "${h.hash}" and params "${h.params}" disagree`);
    }
    const pin = a.sources[`${c.packageName}.${c.validatorName}`.replaceAll('.', '/') + 'Aiken.java'];
    if (!record.scriptHash || !pin?.includes(`SCRIPT_HASH = "${record.scriptHash}";`)) fail(`${label}: ${c.name}: no pin naming ${record.scriptHash}`);
  }
  // The transition programs are the JuLC build's of the same files, and phase one warned about none.
  const j = engine.joust.build({ files: all, options: {}, javaLibraries: {}, packages: {} });
  if (!j.ok) fail(`${label}: the JuLC build: ${JSON.stringify(j.diagnostics).slice(0, 1200)}`);
  const skipped = [...o.result.diagnostics, ...a.result.diagnostics].filter((d) => d.message.includes('not compiled'));
  if (skipped.length) fail(`${label}: transition programs not compiled: ${JSON.stringify(skipped).slice(0, 1200)}`);
  for (const c of a.result.contracts) {
    const mine = c.transitions ?? {};
    const theirs = j.contracts?.find((x) => x.name === c.name);
    if (!Object.keys(mine).length) fail(`${label}: ${c.name}: no transition programs`);
    else if (!theirs) fail(`${label}: ${c.name}: not in the JuLC build`);
    else if (JSON.stringify(Object.entries(mine).sort()) !== JSON.stringify(Object.entries(theirs.transitions ?? {}).sort())) {
      fail(`${label}: ${c.name}: the transition programs differ from the JuLC build's`);
    }
  }
  moduleContracts += a.result.contracts.length;
  if (failures === before) {
    console.log(`${label}: ${a.result.contracts.length} contracts (${a.result.contracts.map((c) => c.name).join(', ')}), ${handed.length}`
      + ` hand-off files and build records, ${Object.keys(a.sources).length} pins and every description: Gradle's (${Date.now() - t} ms)`);
  }
}

const expectedContracts = modules.reduce((n, m) => n + m.count, 0);
if (moduleContracts !== expectedContracts) fail(`the modules built ${moduleContracts} contracts, ${expectedContracts} expected`);
else console.log(`the modules: ${moduleContracts} contracts through the engine, Gradle's`);
console.log(failures ? `${failures} failure(s)` : `the Aiken engine builds what Gradle builds, and refuses what it refuses (${Date.now() - started} ms)`);
process.exit(failures ? 1 : 0);
