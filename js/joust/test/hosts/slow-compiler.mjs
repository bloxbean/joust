// A test engine host whose "onchain": "aiken" build hangs in its compiler (#254 C147, C154, C155): it reports ready, takes
// the build and starts a compiler that never finishes, as the worker does (in the host's process group, reporting
// nothing), and the compiler starts a process of its own. The supervisor's time limit must stop them all, not only this
// host. The engine directory chooses when the compiler starts: ".../slow" at once; ".../late" after aiken.startMs (a
// process starting as the build expires). The host's pid, each build's engine directory and every pid started go to
// stdout. ".../orphan" (C164): the compiler starts a long-lived process with streams of its own and exits at once, and
// the build answers (failed) as soon as the compiler has exited; the supervisor must stop what it left behind.
// ".../project" (C180): the build writes its working project under aiken.parent, holds it for aiken.holdMs, then reports
// whether it was still there and, as a successful build does, prunes the other projects beside it.
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { pruneProjects } from '../../src/aiken.js';

const send = (m) => process.connected && process.send(m);
send({ ready: true, heapLimitMb: 1000, upMb: 1064, downMb: 936 });
process.on('message', (m) => {
  send({ id: m.id, started: true });
  console.log(`host ${process.pid} engine ${m.aiken?.engineDir ?? '-'}`);
  if (!m.aiken || m.aiken.engineDir.endsWith('fast')) {
    send({ id: m.id, result: { ok: true, contracts: [], diagnostics: [] } });
    return;
  }
  const start = () => {
    // The "compiler" starts a child of its own (as a launcher does), prints both pids, and neither ends nor minds a hangup.
    const child = spawn(process.execPath, ['-e', `
      const { spawn } = require('node:child_process');
      const g = spawn(process.execPath, ['-e', 'process.on("SIGHUP", () => {}); setInterval(() => {}, 1000)'], { stdio: 'ignore' });
      console.log('compiler ' + process.pid + ' child ' + g.pid);
      process.on('SIGHUP', () => {});
      setInterval(() => {}, 1000);`], { stdio: ['ignore', 'pipe', 'ignore'] });
    child.unref();
    // Relayed, then let go: a process left behind must not hold the test's stdout open.
    child.stdout.once('data', (d) => {
      process.stdout.write(d);
      child.stdout.destroy();
    });
  };
  if (m.aiken.engineDir.endsWith('project')) {
    const started = Date.now();
    const mine = join(m.aiken.parent, `project-${process.pid}`);
    mkdirSync(mine, { recursive: true });
    writeFileSync(join(mine, 'aiken.toml'), 'name = "joust/contracts"\n');
    setTimeout(() => {
      const intact = existsSync(join(mine, 'aiken.toml'));
      pruneProjects(m.aiken.parent, mine);
      console.log(`build ${m.aiken.label} ${started} ${Date.now()} ${intact ? 'intact' : 'gone'}`);
      send({ id: m.id, result: { ok: true, contracts: [], diagnostics: [] } });
    }, m.aiken.holdMs ?? 1000);
    return;
  }
  if (m.aiken.engineDir.endsWith('orphan')) {
    const compiler = spawn(process.execPath, ['-e', `
      const { spawn } = require('node:child_process');
      const g = spawn(process.execPath, ['-e', 'process.on("SIGHUP", () => {}); setTimeout(() => {}, 30000)'], { stdio: 'ignore' });
      g.unref();
      console.log('compiler ' + process.pid + ' child ' + g.pid);`], { stdio: ['ignore', 'pipe', 'ignore'] });
    let said = '';
    compiler.stdout.on('data', (d) => { said += d; });
    compiler.once('close', () => {
      process.stdout.write(said);
      send({ id: m.id, result: { ok: false, contracts: [], diagnostics: [{ severity: 'error', message: 'aiken: no version' }] } });
    });
    return;
  }
  if (m.aiken.engineDir.endsWith('late')) setTimeout(start, Math.max(0, m.aiken.startMs ?? 0));
  else start();
});
process.on('disconnect', () => process.exit(0));
setInterval(() => {}, 1000);
