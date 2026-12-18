import { lstatSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { pruneOutputs } from './artifacts.js';

function snapshot(file) {
  const st = lstatSync(file, { throwIfNoEntry: false });
  if (!st) return null;
  if (!st.isFile()) throw new Error('expected a regular file at ' + file);
  return readFileSync(file);
}

// Build and prepare away from the live server. Only a successful candidate reaches the
// synchronous switch below. A deployment already submitted on chain cannot be undone.
export async function stageDevelopment({ out, network, log, build, prepare, activate }) {
  if (!network || /[/\\]/.test(network)) throw new Error('invalid network name');
  mkdirSync(dirname(out), { recursive: true });
  const temp = mkdtempSync(join(dirname(out), '.joust-stage-'));
  const dir = join(temp, 'next');
  const backup = join(temp, 'previous');
  let cleanup = true;
  try {
    mkdirSync(dir);
    mkdirSync(backup);
    const record = 'deployments.' + network + '.json';
    const previous = snapshot(join(out, record));
    if (previous) writeFileSync(join(dir, record), previous);
    if (!(await build(dir)).ok) return false;
    const next = await prepare(dir);
    const current = snapshot(join(out, record));
    if (previous ? !current || !previous.equals(current) : current) {
      throw new Error(record + ' changed during redeploy. Rebuild to retry.');
    }

    const lock = 'joust.lock.json';
    const { outputs } = JSON.parse(readFileSync(join(dir, lock), 'utf8'));
    const undo = [];
    function save(file) {
      const saved = join(backup, String(undo.length));
      renameSync(file, saved);
      undo.push(() => renameSync(saved, file));
    }
    function publish(name) {
      const target = join(out, name);
      const source = join(dir, name);
      const old = lstatSync(target, { throwIfNoEntry: false });
      if (old) {
        if (name === 'generated' ? !old.isDirectory() : !old.isFile()) throw new Error('unexpected output type at ' + target);
        save(target);
      }
      if (lstatSync(source, { throwIfNoEntry: false })) {
        renameSync(source, target);
        undo.push(() => renameSync(target, source));
      }
    }
    // No awaits between replacing files and swapping the in-memory service. Keep
    // unrelated reports, other networks and edited stale outputs in place.
    mkdirSync(out, { recursive: true });
    try {
      for (const name of new Set([...readdirSync(dir), 'generated'])) if (name !== lock) publish(name);
      pruneOutputs(out, outputs, log, save);
      publish(lock);
      activate(next);
    } catch (error) {
      const failures = [];
      for (const restore of undo.reverse()) {
        try { restore(); } catch (e) { failures.push(e); }
      }
      if (failures.length) {
        cleanup = false;
        throw new AggregateError([error, ...failures], 'could not restore all outputs. Recover from ' + temp);
      }
      throw error;
    }
    return true;
  } finally {
    if (cleanup) {
      try { rmSync(temp, { recursive: true, force: true }); }
      catch (e) { log('warning: could not remove ' + temp + ' (' + e.message + ')'); }
    }
  }
}
