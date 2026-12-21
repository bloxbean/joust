// A test engine host whose "onchain": "aiken" build hangs in its compiler (#254 C147): it reports ready, takes the
// build, starts a compiler that never finishes (its own process group, as aiken.js starts one) and reports it, as the
// worker does, then never answers. The supervisor's time limit must stop the compiler, not only this host. The host's pid
// and each build's engine directory go to stdout (C148: one host per engine directory).
import { spawn } from 'node:child_process';

const send = (m) => process.connected && process.send(m);
send({ ready: true, heapLimitMb: 1000, upMb: 1064, downMb: 936 });
process.on('message', (m) => {
  send({ id: m.id, started: true });
  console.log(`host ${process.pid} engine ${m.aiken?.engineDir ?? '-'}`);
  if (!m.aiken || m.aiken.engineDir.endsWith('fast')) {
    send({ id: m.id, result: { ok: true, contracts: [], diagnostics: [] } });
    return;
  }
  const child = spawn(process.execPath, ['-e', 'setInterval(() => {}, 1000)'], { detached: true, stdio: 'ignore' });
  child.unref();
  console.log(`compiler ${child.pid}`);
  send({ id: m.id, compiler: child.pid, alive: true });
});
process.on('disconnect', () => process.exit(0));
setInterval(() => {}, 1000);
