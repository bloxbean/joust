// joust dev with the project's Vite: needs vite in js/node_modules (scripts/setup-js.sh), so it runs in the engines
// job's npm suite, not in the build job's command-line step (whose js/node_modules holds only the linked packages).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdirSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { dev } from '../src/dev.js';
import { unappliedHash } from '../src/pairing.js';
import { AA, described, writeBuild } from './dev-build.js';

test('#254 C168: joust dev refuses a project Vite config without the JOUST plugin; with it, Vite serves the page', async t => {
  const JS = new URL('../../', import.meta.url).pathname;
  // Without vite, dev serves the page directory as is and the refusal below never comes: say so, never skip.
  assert.ok(existsSync(join(JS, 'node_modules', 'vite', 'package.json')), `no vite in ${JS}node_modules: run scripts/setup-js.sh`);
  const root = mkdtempSync(join(tmpdir(), 'joust-vitecfg-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const net = { chain: 'http://chain.invalid', networkId: 0, clock: { zeroSlot: 0, zeroTimeMs: 1000, slotLengthMs: 1000 } };
  const config = { contracts: 'contracts', out: 'build/joust', network: 'devkit', networks: { devkit: net } };
  writeFileSync(join(root, 'joust.config.json'), JSON.stringify(config));
  mkdirSync(join(root, config.contracts));
  mkdirSync(join(root, config.out), { recursive: true });
  mkdirSync(join(root, 'page'));
  writeFileSync(join(root, 'page', 'index.html'), '<p>page</p>');
  mkdirSync(join(root, 'node_modules', '@julclang'), { recursive: true });
  symlinkSync(join(JS, 'node_modules', 'vite'), join(root, 'node_modules', 'vite'), 'dir');
  symlinkSync(join(JS, 'joust'), join(root, 'node_modules', '@julclang', 'joust'), 'dir');
  t.mock.method(globalThis, 'fetch', async () => new Response('{}'));
  const fakes = {
    getEngineFiles: () => ({ script: {}, wasm: {} }),
    wallet: {},
    compile: ({ out }) => {
      writeBuild(join(root, out), [{ description: described('app.Counter'), script: AA }]);
      return { ok: true };
    },
    runtime: ({ deployments, contracts }) => {
      const policy = unappliedHash(contracts[0].script);
      if (!deployments) return { ensureDeployment: () => ({ policy, address: policy, referenceScripts: [policy] }) };
      return { service: { prepare: () => ({}) } };
    },
  };
  writeFileSync(join(root, 'vite.config.js'), 'export default {};\n');
  // A dev server that starts when it should have refused is closed too: left open, it keeps the test file running.
  await assert.rejects(dev({ root, config, log: () => {}, port: 0 }, fakes).then((s) => { t.after(() => s.close()); return s; }),
    /vite\.config\.js does not use the JOUST Vite plugin: add joust\(\) from '@julclang\/joust\/vite' to its plugins/);
  assert.equal([...(globalThis[Symbol.for('@julclang/joust.dev-snapshots')]?.keys() ?? [])].some((k) => k.endsWith(join('joust-vitecfg-' + root.split('joust-vitecfg-')[1], config.out))), false,
    'nothing left registered');
  writeFileSync(join(root, 'vite.config.js'), "import { joust } from '@julclang/joust/vite';\n"
    + `export default { plugins: [joust({ root: ${JSON.stringify(root)} })] };\n`);
  const logs = [];
  const server = await dev({ root, config, log: (l) => logs.push(l), port: 0 }, fakes);
  t.after(() => server.close());
  assert.ok(logs.includes('serving the page with Vite'), logs.join('\n'));
});
