import { isDeepStrictEqual } from 'node:util';
import { scriptDigest } from './deploy.js';
import { deploymentRecords } from './deployment-records.js';

function manifestChanges(diff, warnings) {
  if (diff.committed.text == null) return { status: 'no baseline', changed: [] };
  try {
    const old = JSON.parse(diff.committed.text), now = JSON.parse(diff.now.text);
    if (![old, now].every(x => x && typeof x === 'object' && !Array.isArray(x) && x.abi && x.datum && x.redeemers)) {
      throw new Error();
    }
    const keys = new Set([...Object.keys(old), ...Object.keys(now)]);
    const changed = [...keys].filter(k => !isDeepStrictEqual(old[k], now[k]));
    const status = changed.length ? 'changed' : diff.committed.text === diff.now.text ? 'unchanged' : 'formatting only';
    return { status, changed };
  } catch {
    warnings.push('cannot compare ABI sections. Inspect the raw manifests');
    return { status: 'unknown', changed: [] };
  }
}

export function upgradeReport(diff, result, out) {
  const { records, warnings } = deploymentRecords(out);
  const manifest = manifestChanges(diff, warnings);
  const candidate = result.ok && result.contracts?.find(c => [c.packageName, c.name].filter(Boolean).join('.') === diff.contract);
  const digest = candidate?.scriptCborHex ? scriptDigest(candidate.scriptCborHex) : null;
  if (!digest) warnings.push('no compiled script for ' + diff.contract + '. Check compiler diagnostics');
  function compare(row) {
    if (!digest) return 'unknown';
    if (row.scriptDigest) return /^sha256:[0-9a-f]{64}$/.test(row.scriptDigest)
      ? (row.scriptDigest === digest ? 'same' : 'different') : 'unknown';
    if (!row.parameterized && candidate.scriptHash && /^[0-9a-f]{56}$/.test(row.policy)) {
      return candidate.scriptHash === row.policy ? 'same' : 'different';
    }
    return 'unknown';
  }
  const deployments = records.filter(r => r.title === diff.contract).map(row => ({ ...row, script: compare(row) }));
  return { manifest, digest, deployments, warnings };
}

export function printUpgrade(report, log = console.log) {
  const { manifest, digest, deployments, warnings } = report;
  log('ABI manifest: ' + manifest.status + (manifest.changed.length ? ' (' + manifest.changed.join(', ') + ')' : ''));
  log('Candidate script before parameters: ' + (digest ?? 'unknown'));
  if (!deployments.length) log('No matching deployments found.');
  for (const row of deployments) log(row.file + ' ' + row.state + ' ' + (row.policy ?? '(no policy)') + ' — script ' + row.script);
  for (const warning of warnings) log('warning: ' + warning);
  log('The ABI baseline is the local manifest. Check deployed encodings, applied parameters and live instances before upgrading.');
}
