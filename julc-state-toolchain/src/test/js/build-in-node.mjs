// ADR-0015 S1: the toolchain engine compiles contracts in Node (no JDK), with the same outputs as Gradle (I1).
// Usage: node build-in-node.mjs <engine dir> <examples dir> <example>...

import { readFileSync, readdirSync, statSync, existsSync } from 'node:fs';
import { join, relative, resolve } from 'node:path';
import { createRequire } from 'node:module';
import { enableExnref } from '../../../../js/joust-runtime/src/exnref.js';
// Wasm exception references: a flag on Node 22, on by default on newer Node (which only warns about the flag).
enableExnref();

const [engineDir, examples, ...modules] = process.argv.slice(2);
const started = Date.now();
const ready = new Promise((r) => { globalThis.onJulcReady = r; });
createRequire(import.meta.url)(resolve(engineDir, 'joust-toolchain.js'));
const engine = await ready;
console.log(`engine ready in ${Date.now() - started} ms (${engine.version ?? ''})`);

const walk = (dir) => readdirSync(dir).flatMap((n) => {
  const p = join(dir, n);
  return statSync(p).isDirectory() ? walk(p) : [p];
});

let failures = 0;
// A .jsc and a handwritten .java must not overwrite one another inside the engine (#199).
const pair = [['app/Counter.java', 'package app; public class Counter {}'],
  ['app/Counter.jsc', readFileSync(new URL('../../../../js/create-joust/variants/jsc/contracts/app/Counter.jsc', import.meta.url), 'utf8')]];
for (const entries of [pair, [...pair].reverse()]) {
  const r = engine.joust.build({ files: Object.fromEntries(entries), options: {}, javaLibraries: {} });
  if (r.ok || !r.diagnostics.some((d) => pair.every(([path]) => d.message.includes(path)))) {
    console.log('FAIL expected a diagnostic naming both Counter sources');
    failures++;
  }
}

// ADR-0026 Q5, issue #250 V400: the engine builds validators with JuLC only. With joust.onchain=aiken it refuses with
// JSC1401 and returns no contract; Java marked @OnchainBinding (lowered for the Aiken backend) is refused with JSC1405,
// by default and under joust.onchain=julc, and is never compiled with JuLC.
{
  const counter = readFileSync(new URL('../../../../js/create-joust/template/contracts/app/Counter.java', import.meta.url), 'utf8');
  const jsc = readFileSync(new URL('../../../../js/create-joust/variants/jsc/contracts/app/Counter.jsc', import.meta.url), 'utf8');
  const refused = (label, r, code, fragment) => {
    const d = r.diagnostics.find((x) => x.code === code && x.severity === 'error');
    const scripts = (r.contracts ?? []).filter((c) => c.scriptCborHex);
    if (r.ok || !d || (fragment && !d.message.includes(fragment)) || scripts.length) {
      console.log(`FAIL ${label}: expected ${code}${fragment ? ` naming "${fragment}"` : ''} and no script: `
        + JSON.stringify({ ok: r.ok, diagnostics: r.diagnostics, scripts: scripts.map((c) => c.name) }).slice(0, 1500));
      failures++;
    } else {
      console.log(`refused ${label}: ${code}`);
    }
  };
  for (const files of [{ 'app/Counter.java': counter }, { 'app/Counter.jsc': jsc }]) {
    const r = engine.joust.build({ files, options: { 'joust.onchain': 'aiken' }, javaLibraries: {} });
    refused(`joust.onchain=aiken (${Object.keys(files)[0]})`, r, 'JSC1401', 'never in a page or the Wasm engine');
    if ((r.contracts ?? []).length) {
      console.log(`FAIL joust.onchain=aiken returned contracts: ${r.contracts.map((c) => c.name)}`);
      failures++;
    }
  }
  refused('joust.onchain=other', engine.joust.build({ files: { 'app/Counter.java': counter }, options: { 'joust.onchain': 'plutarch' },
    javaLibraries: {} }), 'JSC1401', 'the on-chain backend is julc or aiken');
  const marked = counter.replace('@StateContract(', `@org.julclang.state.api.OnchainBinding(backend = "aiken", sha256 = "${'0'.repeat(64)}")\n@StateContract(`);
  if (marked === counter) throw new Error('the template Counter.java has no @StateContract( to mark');
  for (const options of [{}, { 'joust.onchain': 'julc' }]) {
    refused(`@OnchainBinding Java, options ${JSON.stringify(options)}`,
      engine.joust.build({ files: { 'app/Counter.java': marked }, options, javaLibraries: {} }), 'JSC1405', 'is annotated @OnchainBinding');
  }
  // The same Java unmarked builds (the baseline: the refusal is the mark's).
  const plain = engine.joust.build({ files: { 'app/Counter.java': counter }, options: {}, javaLibraries: {} });
  if (!plain.ok || !plain.contracts[0]?.scriptCborHex) {
    console.log(`FAIL the unmarked template Counter.java: ${JSON.stringify(plain.diagnostics).slice(0, 800)}`);
    failures++;
  }
}

for (const m of modules) {
  const files = {};
  for (const dir of ['src/main/java', 'src/main/jsc']) {
    const root = join(examples, m, dir);
    if (!existsSync(root)) continue;
    for (const p of walk(root)) {
      const text = readFileSync(p, 'utf8');
      if (p.endsWith('.jsc') || (p.endsWith('.java') && (text.includes('@StateContract') || text.includes('@OnchainLibrary')))) {
        files[relative(root, p)] = text;
      }
    }
  }
  // ADR-0018 D9 (M4b): examples/dsl imports the Java library of examples/compliance (its joustLibrary), as sources.
  const javaLibraries = {};
  if (m === 'dsl') {
    const root = join(examples, 'compliance', 'src/main/java');
    for (const p of walk(root)) if (p.endsWith('.java')) javaLibraries[relative(root, p)] = readFileSync(p, 'utf8');
  }
  const t = Date.now();
  const r = engine.joust.build({ files, options: {}, javaLibraries });
  // Review r3 F13: a built engine reports the versions it was built with, never 'dev'.
  if (!r.joust || r.joust === 'dev' || !r.julc || r.julc === 'dev') {
    console.log(`DIFF engine versions: joust ${r.joust}, julc ${r.julc}`);
    failures++;
  }
  const ms = Date.now() - t;
  if (!r.ok) {
    failures++;
    console.log(`FAIL ${m}: ${JSON.stringify(r.diagnostics, (k, v) => (typeof v === "bigint" ? Number(v) : v)).slice(0, 1500)}`);
    continue;
  }
  // ADR-0018 D12: the engine returns the Java each .jsc file lowered to (Gradle's, byte for byte) and its ABI manifest
  // (the committed one); D15 (M1b): and its checked IR (Gradle's Name.ir.json, byte for byte).
  for (const g of r.generated ?? []) {
    const gradle = join(examples, m, 'build/generated/sources/jsc/java/main', g.javaFile);
    const javaSame = existsSync(gradle) && readFileSync(gradle, 'utf8') === g.java;
    const committed = join(examples, m, 'src/main/jsc', g.jscFile.replace(/[^/]+\.jsc$/, ''), g.javaFile.split('/').pop().replace(/\.java$/, '.abi.json'));
    const abiSame = !g.abi || (existsSync(committed) && readFileSync(committed, 'utf8') === g.abi);
    const gradleIr = gradle.replace(/\.java$/, '.ir.json');
    const irSame = !g.abi || (!!g.ir && existsSync(gradleIr) && readFileSync(gradleIr, 'utf8') === g.ir);
    if (!javaSame || !abiSame || !irSame) {
      failures++;
      console.log(`DIFF generated ${g.javaFile}: java:${javaSame} abi:${abiSame} ir:${irSame}`);
    } else if (g.abi) {
      console.log(`same generated ${g.javaFile} (source map, ABI manifest, IR)`);
    }
  }
  for (const c of r.contracts) {
    const fq = `${c.packageName}.${c.name}`;
    const classes = join(examples, m, 'build/classes/java/main');
    const plutus = JSON.parse(readFileSync(join(classes, `META-INF/plutus/${c.validatorName}.plutus.json`), 'utf8'));
    const description = readFileSync(join(classes, `META-INF/joust/${fq}.json`), 'utf8');
    const source = readFileSync(join(examples, m, 'build/generated/sources/annotationProcessor/java/main', c.packageName.replaceAll('.', '/'), `${c.validatorName}.java`), 'utf8');
    const same = plutus.cborHex === c.scriptCborHex && description === c.descriptionJson && source === c.validatorSource;
    if (!same) failures++;
    console.log(`${same ? 'same' : 'DIFF'} ${fq} ${c.scriptSizeBytes} bytes ${c.scriptHash} (${ms} ms)`
      + (same ? '' : ` script:${plutus.cborHex === c.scriptCborHex} description:${description === c.descriptionJson} source:${source === c.validatorSource}`));
  }
}
console.log(failures ? `FAILURES ${failures}` : 'ALL SAME');
process.exit(failures ? 1 : 0);
