// joust build: contracts/**/*.java and *.jsc -> build/joust/ (ADR-0015 D9)
//   contracts.json        what the runtime needs: [{ description, script, transitions, manifest, built }]; the
//                         manifest binds the programs to the script and description (ADR-0020 D8)
//   <Contract>.json       the description (CIP-57 + x-joust v2)
//   <Contract>.plutus     the compiled validator (CBOR hex)
//   <Contract>.js/.d.ts   the typed client (joust-gen), importing @julclang/state-client
//   validators.json       the plain JuLC validators (governors, ...): [{ name, purpose, script, params }]
//   <Validator>.plutus    each one's compiled script (CBOR hex; parameters not applied)
//   joust.lock.json       the versions that built it (I7)
//   generated/            the Java each .jsc file lowered to, with its source map (ADR-0018 D12) and its checked IR
//                         (<Contract>.ir.json, D15: what the JavaScript reference interpreter evaluates)
// Beside each .jsc 2 file, <Contract>.abi.json: its ABI manifest, which the project commits; a build whose manifest
// differs, or is missing, fails unless accepted (--accept-abi: src/abi.js), so an encoding change cannot strand
// deployed instances.

import { readFileSync, writeFileSync, mkdirSync, readdirSync, rmSync, statSync, lstatSync, existsSync } from 'node:fs';
import { basename, dirname, join, relative, resolve } from 'node:path';
import { buildInWorker, engineLimits } from './toolchain.js';
import { outputCollision, artifactWriter } from './artifacts.js';
import { abiGate, manifestPath } from './abi.js';
import { libraryPackages, lockGate } from './libraries.js';
import { deploymentsShape, scriptDigest } from './deploy.js';
import { loadConfig, onchainOf } from './config.js';
import { AikenError, PROJECTS_DIR, locateAiken, locateEngine } from './aiken.js';

export const VERSION = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8')).version;

/**
 * The project's contract sources under `dir`: every .java and .jsc file, by path relative to it. Issue #92 (S12, review
 * of #82): a package's code is never project code, so the walk skips node_modules and dot-directories (.git, .joust, an
 * editor's) at any depth, and follows no link (a link to a file or a directory is skipped, as libraries.js skips them
 * under joust-lib/): with `contracts: "."`, or a package installed under contracts/, a package's sources would otherwise
 * escape the split-package rule and joust.lock, and could replace the project's own Require.
 */
export function sources(dir, keep = () => true, generatedDir) {
  const out = {};
  const walk = (d) => {
    if (d === generatedDir) return;
    const names = readdirSync(d);
    // A previous output directory may still be under the sources after an out setting changed (#202).
    if (d !== dir && basename(d) === 'generated' && names.includes('.joust-generated')
      && lstatSync(join(d, '.joust-generated')).isFile()) return;
    for (const n of names) {
      const p = join(d, n);
      const st = lstatSync(p);
      if (st.isSymbolicLink()) continue;
      if (st.isDirectory()) {
        if (n === 'node_modules' || n.startsWith('.')) continue;
        walk(p);
      } else if (st.isFile() && (p.endsWith('.java') || p.endsWith('.jsc'))) {
        const text = readFileSync(p, 'utf8');
        if (keep(relative(dir, p), text)) out[relative(dir, p)] = text;
      }
    }
  };
  if (existsSync(dir)) walk(dir);
  return out;
}

/**
 * One diagnostic as both build paths print it (ADR-0021 D9; the catalogue's shape, as Gradle's JscMain prints it):
 * `app/Counter.jsc:12:5: error[JSC0502]: message`, the file relative to the contracts directory; `error: message` when
 * there is no file. The `$joust` problem matcher of the VS Code extension reads this shape.
 */
export function diagnosticLine(d) {
  const where = d.file ? `${d.file}${d.line > 0 ? ':' + d.line : ''}${d.line > 0 && d.col > 0 ? ':' + d.col : ''}: ` : '';
  // A .jsc 2 diagnostic has a stable code (ADR-0018 D12): error[JSC0502].
  return `${where}${d.severity}${d.code ? '[' + d.code + ']' : ''}: ${d.message}`;
}

/**
 * ADR-0021 D7a: the build's lowering only, in memory (`joust abi diff`): the engine's { ok, diagnostics, generated }, nothing
 * written.
 */
export async function compile({ root = process.cwd(), src = 'contracts', out = 'build/joust', options = {} } = {}) {
  const files = sources(resolve(root, src), undefined, resolve(root, out, 'generated'));
  if (!Object.keys(files).length) throw new Error(`no .java or .jsc contracts under ${resolve(root, src)}`);
  const { packages, javaLibraries } = libraryPackages(root);
  return buildInWorker({ files, options, limits: engineLimits(), packages, javaLibraries });
}

/**
 * ADR-0026 D11 (r24): what an "onchain": "aiken" build needs, from the project: its Aiken engine (@julclang/joust-aiken
 * at this joust's version) and the pinned compiler, and where the compiler's projects are kept. Throws AikenError.
 */
export function aikenSetup(root) {
  const engine = locateEngine(root, VERSION);
  const compiler = locateAiken(root, { version: VERSION });
  return { engineDir: engine.dir, binary: compiler.binary, from: compiler.from, parent: resolve(root, PROJECTS_DIR) };
}

/**
 * Builds {@code root}'s contracts; returns { ok, contracts, diagnostics }. {@code onchain}: the on-chain backend, by
 * default joust.config.json's (ADR-0026 D11: "julc" or "aiken").
 */
export async function build({ root = process.cwd(), src = 'contracts', out = 'build/joust', options = {}, log = console.log, keep, sourceOut = out,
  acceptAbi = false, acceptLock = false, traces = false, onchain, forVerification = false } = {}) {
  if (forVerification && (acceptAbi || acceptLock)) throw new Error('verification cannot accept ABI or lock changes');
  const dir = resolve(root, out);
  const generatedDir = join(dir, 'generated');
  const files = sources(resolve(root, src), keep, resolve(root, sourceOut, 'generated'));
  if (!Object.keys(files).length) throw new Error(`no .java or .jsc contracts under ${resolve(root, src)}`);
  // ADR-0018 D14 (M4c): the libraries the project's npm packages ship under joust-lib/ (.jsc, and Java on-chain sources).
  let packages;
  let javaLibraries;
  try {
    ({ packages, javaLibraries } = libraryPackages(root));
  } catch (e) {
    if (forVerification) console.error('error: ' + e.message);
    return { ok: false, contracts: [], diagnostics: [{ severity: 'error', message: e.message }] };
  }
  // ADR-0018 D12: joust build --traces keeps the contracts' traces in the scripts (Gradle: -Pjoust.traces).
  if (traces) options = { ...options, 'joust.traces': 'true' };
  // ADR-0026 D11 (r24): the on-chain backend. Under "aiken" the build runs the Node-only Aiken engine and the pinned
  // compiler (aiken.js); a missing engine or compiler is refused before anything runs.
  let aiken = null;
  try {
    onchain = onchain ?? onchainOf(loadConfig(root));
    if (onchain !== 'julc' && onchain !== 'aiken') throw new Error(`no on-chain backend ${onchain} (julc or aiken)`);
    if (onchain === 'aiken') {
      aiken = aikenSetup(root);
      options = { ...options, 'joust.onchain': 'aiken' };
      log(`onchain: aiken (${aiken.from}, ${aiken.binary})`);
    } else if (options['joust.onchain'] && options['joust.onchain'] !== 'julc') {
      throw new Error(`joust.onchain=${options['joust.onchain']} is given, but the project builds with ${onchain}`);
    }
  } catch (e) {
    // diagnosticLine prints the code (error[JSC1401]: ...): the message does not repeat it (#254 V707).
    const error = { severity: 'error', message: e.message,
      ...(e instanceof AikenError ? { code: e.code, source: 'aiken' } : {}) };
    console.error(diagnosticLine(error));
    return { ok: false, contracts: [], diagnostics: [error] };
  }
  const t = Date.now();
  // The worker's limits (issue #74): an invalid JOUST_ENGINE_* setting is the user's error, said before anything runs.
  const limits = engineLimits();
  let r;
  try {
    // On a worker with a set stack (ENGINE_STACK_MB), so a cold engine builds what the JVM builds (ADR-0018 J18, r12),
    // a heap limit and a time limit; with the npm packages' libraries (M4c).
    r = await buildInWorker({ files, options, limits, packages, javaLibraries, ...(aiken ? { aiken } : {}) });
  } catch (e) {
    // The engine's stack ran out past the front end (whose nesting cap keeps it within the stack, ADR-0018 J18): in
    // JuLC's passes, on a contract far larger than a script can be. Web Image surfaces that as a TypeError; the build
    // reports it and fails.
    r = { ok: false, contracts: [], diagnostics: [{ severity: 'error', source: 'toolchain', message: 'internal error: the'
      + ` toolchain engine failed (${e?.message ?? e}); a contract this large may exhaust the engine's stack`
      + ` (JOUST_ENGINE_STACK_MB=${limits.stackMb}, JOUST_ENGINE_MEMORY_MB=${limits.memoryMb}, JOUST_ENGINE_TIMEOUT_S=${limits.timeoutS}):`
      + ' build it on Gradle, or split it (please report it, with the file)' }],
      generated: [] };
  }
  for (const d of r.diagnostics) (d.severity === 'error' ? console.error : log)(diagnosticLine(d));
  const collision = r.ok && outputCollision(r.contracts, r.validators);
  if (collision) {
    const error = { severity: 'error', message: collision };
    console.error(diagnosticLine(error));
    return { ok: false, contracts: [], diagnostics: [...r.diagnostics, error] };
  }
  // ADR-0025 D7. Preserve the checked build inputs and outputs in memory for verify. Re-reading
  // the project (including a generated/ directory or a concurrently edited file) could prove a
  // different contract from the one that passed the ABI and lock gates.
  const snapshot = forVerification ? { files, engine: r.joust, artifacts: new Map() } : null;
  // ADR-0018 D12: the ABI gate first. Accepting is for a build that succeeded only.
  const refused = new Set();
  const abiErrors = abiGate({ generated: r.generated ?? [], srcDir: src, root, acceptAbi: r.ok && acceptAbi, log, refused });
  for (const e of abiErrors) console.error(e);
  // Then the generated Java and its source map, on disk as on the Gradle path (also when the build failed), from a
  // clean directory. Java whose manifest was refused is not written, so nothing can compile it (security S9).
  rmSync(generatedDir, { recursive: true, force: true });
  // The editor can recognize a custom output tree without reading config.out (ADR-0021 D4b).
  if (r.generated?.length) {
    mkdirSync(generatedDir, { recursive: true });
    writeFileSync(join(generatedDir, '.joust-generated'), '');
  }
  function writeGenerated(target, text) {
    writeFileSync(target, text);
    snapshot?.artifacts.set(relative(dir, target), text);
  }
  for (const g of r.generated ?? []) {
    if (refused.has(g.javaFile)) continue;
    if (snapshot && g.abi) files[relative(resolve(root, src), manifestPath(g, src, root))] = g.abi;
    const target = join(generatedDir, g.javaFile);
    mkdirSync(dirname(target), { recursive: true });
    writeGenerated(target, g.java);
    if (g.sourceMap) writeGenerated(target.replace(/\.java$/, '.jscmap.json'), g.sourceMap);
    // ADR-0018 D15 (M1b): the checked IR, which the JavaScript reference interpreter evaluates.
    if (g.ir) writeGenerated(target.replace(/\.java$/, '.ir.json'), g.ir);
  }
  if (!r.ok) return { ok: false, contracts: [], diagnostics: r.diagnostics, ...(abiErrors.length ? { abiErrors } : {}) };
  if (abiErrors.length) return { ok: false, contracts: [], diagnostics: r.diagnostics, abiErrors };
  // ADR-0018 J12: the build names every library it used with its hash; joust.lock pins those from outside the sources.
  const lockErrors = lockGate({ generated: r.generated ?? [], libraries: r.libraries ?? [], root, acceptLock, log,
    onLock: snapshot ? (text) => { files['joust.lock'] = text; } : undefined });
  for (const e of lockErrors) console.error(e);
  if (lockErrors.length) return { ok: false, contracts: [], diagnostics: r.diagnostics, lockErrors };
  mkdirSync(dir, { recursive: true });
  const artifacts = artifactWriter(dir, log);
  function publish(name, text, flat = false) {
    if (flat) artifacts.write(name, text);
    else writeFileSync(join(dir, name), text);
    snapshot?.artifacts.set(name, text);
  }
  const bundle = [];
  // ADR-0018 D12 (r12): each .jsc 2 contract's message map (the source map's `messages`): what every message its script
  // can trace means, at which File.jsc:line:col. The runtime names the position when it shows a refusal.
  const messagesOf = {};
  for (const g of r.generated ?? []) {
    if (!g.sourceMap) continue;
    const m = JSON.parse(g.sourceMap);
    if (m.messages) messagesOf[g.javaFile] = { source: g.jscFile, messages: m.messages };
  }
  // The client generator is loaded when there is a client to write, so the command line's checks before a build (no
  // contracts, a refused project) need no package (CI runs cli.test.js with Node built-ins only).
  const { generate } = r.contracts.length ? await import('@julclang/state-client/codegen') : {};
  for (const c of r.contracts) {
    const description = JSON.parse(c.descriptionJson);
    publish(c.name + '.json', JSON.stringify(description, null, 2) + '\n', true);
    publish(c.name + '.plutus', c.scriptCborHex + '\n', true);
    const { js, dts } = generate(description);
    artifacts.write(c.name + '.js', js);
    artifacts.write(c.name + '.d.ts', dts);
    // The programs' manifest (ADR-0020 D8): the engine checks it before it runs any of them.
    const manifest = c.manifestJson ? JSON.parse(c.manifestJson) : null;
    const map = messagesOf[`${c.packageName.replaceAll('.', '/')}/${c.name}.java`];
    // The script it explains: a map read from an audit file names its script (review r1 S1).
    const messages = map ? { ...map, scriptHash: c.scriptHash } : undefined;
    // Review r3 F9: the compiler that built each script (this package's version, the engine's JOUST and JuLC versions),
    // carried into each deployment record.
    // ADR-0026 D6: a contract built with Aiken carries its build record (compiler version and SHA-256, stdlib, support
    // library, trace level, script hash) into the bundle and its deployment records.
    const record = onchainRecord(r.aiken, c);
    bundle.push({ description: c.descriptionJson, script: c.scriptCborHex, transitions: c.transitions, manifest,
      built: { joust: VERSION, engine: r.joust ?? null, julc: r.julc ?? null, ...(record ? { onchain: record } : {}) },
      ...(messages ? { messages } : {}) });
    log(`${c.packageName}.${c.name}: ${c.scriptSizeBytes} bytes, hash ${c.scriptHash || '(parameterised)'}, `
      + `${Object.keys(c.transitions).length} transitions${record ? `, Aiken ${record.compiler.version}` : ''}`);
  }
  publish('contracts.json', JSON.stringify(bundle) + '\n');
  // Plain JuLC validators (a governor for @AuthorizedBy, ADR-0009 D3): their scripts, parameters applied at deployment.
  const validators = (r.validators ?? []).map((v) => ({ name: v.name, package: v.packageName, purpose: v.purpose,
    script: v.scriptCborHex, scriptHash: v.scriptHash, params: v.params, built: { joust: VERSION } }));
  for (const v of r.validators ?? []) {
    publish(v.name + '.plutus', v.scriptCborHex + '\n', true);
    log(`${v.packageName}.${v.name}: ${v.purpose} validator, ${v.scriptSizeBytes} bytes`
      + (v.params.length ? `, params ${v.params.map((p) => p.name + ': ' + p.type).join(', ')}` : `, hash ${v.scriptHash}`));
  }
  publish('validators.json', JSON.stringify(validators) + '\n');
  const outputs = artifacts.finish();
  publish('joust.lock.json', JSON.stringify({
    outputs,
    joust: VERSION, engine: { joust: r.joust ?? null, julc: r.julc ?? null }, descriptionVersion: 2,
    contracts: Object.fromEntries(r.contracts.map((c) => {
      const record = onchainRecord(r.aiken, c);
      return [`${c.packageName}.${c.name}`, { scriptHash: c.scriptHash, ...(record ? { onchain: record } : {}) }];
    })),
    ...(validators.length ? { validators: Object.fromEntries(validators.map((v) => [`${v.package}.${v.name}`, { purpose: v.purpose, scriptHash: v.scriptHash }])) } : {}),
  }, null, 2) + '\n');
  // During joust dev only the active network is staged. Check every live deployment before redeploying.
  for (const w of staleDeployments(resolve(root, sourceOut), r.contracts)) log(w);
  if (r.aiken?.project) log(`the Aiken project: ${relative(root, r.aiken.project)} (kept; aiken build -D -t compact rebuilds it)`);
  const destination = sourceOut === out ? ` into ${relative(root, dir)}` : ' for redeployment';
  log(`built ${r.contracts.length} contract(s)${destination} in ${Date.now() - t} ms`);
  return { ok: true, contracts: r.contracts, validators, diagnostics: r.diagnostics, ...(snapshot && { snapshot }) };
}

/**
 * The build record of contract {@code c} from an Aiken build's resources (META-INF/joust/onchain/<pkg>.<Name>.json, as the
 * processor writes it, ADR-0026 D6), parsed; null for a contract JuLC built. A record whose script hash is not the
 * contract's is refused (thrown): the record and the script are one build.
 */
export function onchainRecord(aiken, c) {
  const text = aiken?.resources?.[`META-INF/joust/onchain/${c.packageName ? c.packageName + '.' : ''}${c.name}.json`];
  if (text === undefined) return null;
  const record = JSON.parse(text);
  const description = JSON.parse(c.descriptionJson);
  if (record.scriptHash !== description['x-joust']?.onchain?.scriptHash) {
    throw new Error(`${c.packageName}.${c.name}: its Aiken build record names the script ${record.scriptHash}, its description`
      + ` ${description['x-joust']?.onchain?.scriptHash}: they are not one build (ADR-0026 D6)`);
  }
  return record;
}

/**
 * Review r2 S1 (ADR-0018): recorded deployments (deployments.<network>.json) this build no longer produces, as
 * warnings: a contract built to another script (a changed contract; by the digest of its script
 * before parameters, so @Params contracts too, else by its policy), a contract no longer built (renamed or removed), and
 * a file that cannot be read. Instances deployed earlier stay on the recorded script.
 */
export function staleDeployments(dir, contracts) {
  const out = [];
  const built = new Map(contracts.map((c) => [`${c.packageName}.${c.name}`, c]));
  const files = existsSync(dir) ? readdirSync(dir).filter((f) => /^deployments\..+\.json$/.test(f)).sort() : [];
  const tail = 'instances deployed earlier stay on that script; to call them, keep the build that made it (joust deploy keeps'
    + ' superseded records)';
  for (const f of files) {
    let recorded;
    try {
      recorded = JSON.parse(readFileSync(join(dir, f), 'utf8'));
      const problem = deploymentsShape(recorded);
      if (problem) throw new Error(problem);
    } catch (e) {
      out.push(`warning: ${f} cannot be read (${e.message}): its deployments are not checked against this build; joust deploy keeps it`
        + ' beside the new file');
      continue;
    }
    for (const [title, d] of Object.entries(recorded.contracts ?? {})) {
      const c = built.get(title);
      if (!c) {
        out.push(`warning: ${f} records ${title}, which this build does not produce (renamed or removed): ${tail}`);
        continue;
      }
      const digest = scriptDigest(c.scriptCborHex);
      if (d.scriptDigest) {
        if (d.scriptDigest !== digest) out.push(`warning: ${f} records ${title} with another script than this build's: ${tail}`);
      } else if (d.params !== undefined) {
        out.push(`warning: ${f} records ${title} with params but no script digest (deployed by an earlier JOUST): it cannot be`
          + ' checked against this build; deploy again to record one');
      } else if (d.policy && c.scriptHash) {
        if (d.policy !== c.scriptHash) out.push(`warning: ${f} records ${title} at script ${d.policy}, which this build does not produce (it builds ${c.scriptHash}): ${tail}`);
      } else {
        out.push(`warning: ${f} records ${title} with neither a script digest nor a policy: it cannot be checked against this build`);
      }
    }
  }
  return out;
}
