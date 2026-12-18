// Headless Playground replay (ADR-0024 D10). Every file gets its own host, clock, ledger and
// disposable identities. Only the build and the optional coverage collector span files.
import { lstatSync, readdirSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { generateMnemonic } from '@scure/bip39';
import { wordlist } from '@scure/bip39/wordlists/english';
import { loadEngine } from '@julclang/joust-runtime';
import { enterpriseAddress } from '@julclang/state-client';
import { devWallet } from '@julclang/state-client/devwallet';
import { offlineSession } from './playground/session.js';
import { anchorsFor, publishAll, run } from './playground/flow.js';
import { buildWarnings, importScenario, concrete, outcomeOf, sameOutcome, restoreMaps, stateMismatch } from '../playground/scenario.js';
import { costReport } from './test/costs.js';
import { isKeyedRequest, snapToUtxo, unwrapScript } from '../playground/check.js';
import { operationRequest } from '../playground/operations.js';
import { coverageOptions, coverageRun } from './test/run-coverage.js';
import { scriptDigest } from './test/record-transitions.js';

function identity(s, label) {
  const wallet = devWallet({ chain: null, mnemonic: generateMnemonic(wordlist, 256), networkId: 0 });
  const address = enterpriseAddress({ type: 'key', hash: wallet.keyHash }, 0);
  s.fund(address, 1_000_000_000n);
  return { label, address, keyHash: wallet.keyHash, signTx: wallet.signTx };
}

function scenarioFiles(dir) {
  return readdirSync(dir, { withFileTypes: true }).flatMap(entry => {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) return scenarioFiles(path);
    return entry.isFile() && entry.name.endsWith('.json') ? [path] : [];
  }).sort();
}

function readScenario(path) {
  const st = lstatSync(path);
  if (!st.isFile() || st.size > 1 << 20) throw new Error('Expected a regular scenario file of at most 1 MiB');
  const { scenario } = importScenario(readFileSync(path, 'utf8'));
  if (!scenario.steps.some(step => step.call)) throw new Error('A scenario test needs at least one call');
  for (const [index, step] of scenario.steps.entries()) {
    if (!step.call) continue;
    const e = step.expect;
    if (e !== 'confirmed' && !(e?.kind === 'refusal' && typeof e.stage === 'string' && typeof e.code === 'string')) {
      throw new Error('step ' + (index + 1) + ' needs an expected confirmation or refusal with stage and code');
    }
  }
  return scenario;
}

// Offline settlement is immediate. There are no outstanding attempts in this new ledger.
async function designate(s, call, caller) {
  const inputs = (await s.utxos(caller.address)).map(snapToUtxo).filter(u => u.value.size === 1 &&
    u.value.get('lovelace') >= 5_000_000n && !u.inlineDatum && !u.datumHash && !u.referenceScriptHash);
  const input = inputs.sort((a, b) => a.value.get('lovelace') < b.value.get('lovelace') ? -1 : 1)[0];
  if (!input) throw new Error('No free input for keyed operation');
  call.designated = input.ref;
  call.operation = operationRequest({ ...call, key: call.object, attempts: [] });
}

async function replayCall(s, step, identities, created, coverage, measure) {
  const call = concrete(step.call, identities, created);
  const caller = identities.find(i => i.label === step.as);
  const { description } = await anchorsFor(s, call.contract);
  const x = description['x-joust'];
  const meta = [...(x.creations ?? []), ...(x.actions ?? [])].find(m => m.kind === call.kind && m.name === call.method);
  if (!meta) throw new Error('Unknown transition ' + call.kind + ':' + call.method);
  restoreMaps(call, meta, description);
  const cosigners = (call.cosigners ?? []).map(key => {
    const signer = identities.find(i => i.keyHash === key);
    if (!signer) throw new Error('Unknown co-signer');
    return signer;
  });
  delete call.cosigners;
  await publishAll(s, call.contract, caller);
  if (isKeyedRequest(description, call)) await designate(s, call, caller);

  let result, outcome;
  try {
    result = await run(s, call, { caller, cosigners });
    outcome = 'confirmed';
  } catch (e) {
    // A setup, verification or host process error must never satisfy a negative test.
    if (!(e.stage === 'host' && e.kind === 'refusal') && e.stage !== 'ledger') throw e;
    outcome = outcomeOf(e);
  }
  if (result?.res.settlement) throw new Error('Settlement failed');
  // As in the Playground, a mutation warning is separate from the outcome of the original call.
  if (result?.res.acceptedAttacks.length) console.warn(call.contract + '.' + call.method + ': ' +
    result.res.acceptedAttacks.length + ' mutation(s) accepted by the scripts');
  const id = result?.report.created ?? null;
  created.push(id);
  if (coverage || measure) {
    const entry = s.entries.find(e => JSON.parse(e.description).preamble.title === call.contract);
    const digest = scriptDigest(entry.script);
    coverage?.observe({ contract: call.contract, key: call.kind + ':' + call.method, scriptDigest: digest,
      outcome: result ? 'confirmed' : 'rejected' });
    if (result && measure) measure(digest, { ...s.ledger.cost(result.res.txHash), scriptBytes: unwrapScript(entry.script).length / 2 });
  }
  const describe = x => x === 'confirmed' ? x : x.stage + '/' + x.code;
  if (!sameOutcome(outcome, step.expect)) throw new Error('expected ' + describe(step.expect) + ', got ' + describe(outcome));
  if (step.expectState) {
    const state = await s.view(call.contract, call.instance ?? id);
    const mismatch = stateMismatch(concrete(step.expectState, identities, created), state.value);
    if (mismatch) throw new Error('unexpected value at ' + mismatch);
  }
  return describe(outcome);
}

export async function replayScenario(s, file, scenario, coverage, verbose, profile) {
  const contracts = {};
  for (const c of s.status().contracts.filter(c => c.served)) contracts[c.name] = { spend: (await anchorsFor(s, c.name)).policy };
  for (const warning of buildWarnings(scenario, { fingerprint: s.fingerprint, contracts })) console.warn(file + ': ' + warning);
  const identities = scenario.identities.map(label => identity(s, label));
  const created = [];
  let passed = true;
  for (const [index, step] of scenario.steps.entries()) {
    const label = file + ' step ' + (index + 1) + (step.call ? ' ' + step.call.contract + '.' + step.call.method : ' advance');
    if (step.advanceMs) {
      s.advance(step.advanceMs);
      created.push(null);
      continue;
    }
    try {
      const measure = profile && ((digest, cost) => {
        // Reporting failures must not skip state or outcome assertions on a confirmed call.
        try {
          profile.observe(file, scenario, index, digest, cost);
        } catch (error) {
          console.error(label + ' profile: ' + error.message);
          passed = false;
        }
      });
      const outcome = await replayCall(s, step, identities, created, coverage, measure);
      if (verbose) console.log(label + ' ' + outcome);
    } catch (error) {
      // Preserve indexes even for failures. A confirmed creation with a failed assertion still exists.
      if (created.length === index) created.push(null);
      console.error(label + ': ' + error.message);
      passed = false;
    }
  }
  return passed;
}

export async function scenarioCommand([mode, ...args], config, gradle) {
  const path = args[0] && !args[0].startsWith('-') ? args.shift() : null;
  if (!['test', 'replay'].includes(mode) || (mode === 'replay' && !path)) {
    console.error('usage: joust scenario replay <file.json> | joust scenario test [dir] [--coverage]');
    return 2;
  }
  let options, profile;
  try {
    let compare;
    const flags = [];
    for (let i = 0; i < args.length; i++) {
      if (args[i] === '--compare') {
        if (compare || !args[i + 1] || args[i + 1].startsWith('-')) throw new Error('--compare needs one baseline JSON file');
        compare = args[++i];
      } else if (args[i] !== '--profile') flags.push(args[i]);
    }
    options = coverageOptions(flags);
    if (compare || args.includes('--profile')) profile = costReport(config.out, compare);
  } catch (e) {
    console.error(e.message);
    return 2;
  }
  const files = mode === 'replay' ? [path] : scenarioFiles(path ?? 'scenarios');
  if (!files.length) throw new Error('No JSON scenarios found under ' + (path ?? 'scenarios'));
  const root = process.cwd();
  let source;
  if (gradle) {
    const { gradleSource } = await import('./playground/gradle.js');
    source = gradleSource(root, { built: false });
  } else {
    if (resolve(config.out) !== resolve('build/joust')) throw new Error('The offline dev host reads build/joust');
    const { build } = await import('./build.js');
    const result = await build({ src: config.contracts, out: config.out, traces: args.includes('--traces') });
    if (!result.ok) return 1;
  }
  const engine = await loadEngine();
  let fingerprint, coverage;
  let passed = 0;
  for (const [index, file] of files.entries()) {
    let session;
    try {
      const scenario = readScenario(file);
      session = await offlineSession({ id: 'scenario-' + index, root, engine, source, clock: scenario.clock, profile: !!profile });
      fingerprint ??= session.fingerprint;
      if (fingerprint !== session.fingerprint) throw new Error('Build changed during the suite');
      if (options.enabled) coverage ??= coverageRun(session.entries, config.out, options);
      const ok = await replayScenario(session, file, scenario, coverage, mode === 'replay', profile);
      console.log((ok ? 'PASS ' : 'FAIL ') + file);
      if (ok) passed++;
    } catch (e) {
      console.error('FAIL ' + file + ': ' + e.message);
    } finally {
      await session?.close();
    }
  }
  console.log('Scenarios passed: ' + passed + '/' + files.length);
  const status = passed === files.length ? 0 : 1;
  profile?.finish();
  return coverage ? coverage.finish(status) : status;
}
