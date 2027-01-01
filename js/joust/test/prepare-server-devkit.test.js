// #292. A browser with its own chain connection and deployment runs the generated client twice.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { cpSync, existsSync, mkdtempSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { build } from '../src/build.js';
import { deploy } from '../src/deploy.js';
import { loadConfig } from '../src/config.js';
import { serve } from '../src/serve.js';
import { repo } from './host/client.js';

const js = join(repo, 'js');
const up = await fetch('http://localhost:8080/api/v1/blocks/latest').then(r => r.ok, () => false);
const skip = up || process.env.JOUST_REQUIRE_DEVKIT ? false : 'DevKit not reachable';

async function packaged(t, root, origin) {
  const cwd = mkdtempSync(join(tmpdir(), 'joust-server-'));
  let child, exited;
  t.after(async () => {
    try {
      if (child) {
        child.kill('SIGTERM');
        assert.deepEqual(await exited, [0, null]);
        assert.ok(!existsSync(join(cwd, '.joust')));
      }
    } finally {
      rmSync(cwd, { recursive: true, force: true });
    }
  });
  // Use the actual tarballs and production dependencies. There is no source tree, page or deployer wallet.
  const tarballs = ['state-client', 'joust-runtime', 'joust'].map(pkg => execFileSync('npm',
    ['pack', '--silent', '--ignore-scripts', '--pack-destination', cwd], { cwd: join(js, pkg), encoding: 'utf8' }).trim());
  writeFileSync(join(cwd, 'package.json'), '{"private":true}');
  execFileSync('npm', ['install', '--prefer-offline', '--omit=peer', '--ignore-scripts', '--no-audit', '--no-fund', ...tarballs], { cwd });
  cpSync(join(root, 'build'), join(cwd, 'build'), { recursive: true });
  cpSync(join(root, 'joust.config.json'), join(cwd, 'joust.config.json'));
  assert.ok(!existsSync(join(cwd, 'page')));
  assert.ok(!existsSync(join(cwd, 'node_modules/vite')));
  child = spawn(process.execPath, ['node_modules/@julclang/joust/bin/joust.js', 'prepare-server',
    '--network', 'devkit', '--port', '0', '--origin', origin], { cwd, env: { PATH: '' } });
  exited = once(child, 'exit');
  let output = '';
  child.stdout.on('data', b => { output += b; });
  child.stderr.on('data', b => { output += b; });
  for (let i = 0; i < 700 && child.exitCode === null; i++) {
    const url = output.match(/http:\/\/127\.0\.0\.1:\d+\/joust\/service(?=\/prepare)/);
    if (url) return url[0];
    await delay(100);
  }
  throw Error('prepare-server failed to start: ' + output);
}

test('packaged prepare-server without Java and browser worker agree on Counter', { skip, timeout: 600_000 }, async t => {
  assert.ok(up);
  const { chromium } = await import('playwright');
  const { build: bundle } = await import('vite');
  const { default: CSL } = await import('@emurgo/cardano-serialization-lib-nodejs');
  const { tamperings } = await import('../../../examples/dapp/frontend/src/tamper.js');
  const { planOf, txHash, blockfrostChain } = await import('@julclang/state-client');
  const { devkitTopUp, devWallet } = await import('@julclang/joust-runtime');
  const root = mkdtempSync(join(tmpdir(), 'joust-prepare-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  symlinkSync(join(js, 'node_modules'), join(root, 'node_modules'), 'dir');
  const template = join(js, 'create-joust');
  cpSync(join(template, 'variants/jsc/contracts'), join(root, 'contracts'), { recursive: true });
  for (const file of ['joust.config.json', 'package.json', 'vite.config.js', 'page/engine.worker.js']) {
    cpSync(join(template, 'template', file), join(root, file));
  }
  const config = loadConfig(root);
  const result = await build({ root, src: config.contracts, out: config.out, log: () => {} });
  assert.ok(result.ok);
  // Never read a developer's JOUST_MNEMONIC, even when this test is run outside CI.
  const chain = blockfrostChain(config.networks.devkit.chain);
  const wallet = devWallet({ chain, index: 812 });
  async function topup(address) {
    await devkitTopUp(address, 500, config.networks.devkit.admin, { chain });
    for (let i = 0; i < 60 && !(await chain.utxosAt(address)).length; i++) await delay(1000);
  }
  await topup(wallet.address);
  await deploy({ root, config, wallet, log: () => {} });
  writeFileSync(join(root, 'page/index.html'), '<script type="module" src="./main.js"></script>');
  cpSync(join(js, 'joust/test/prepare-page.js'), join(root, 'page/main.js'));
  await bundle({ configFile: join(root, 'vite.config.js'), logLevel: 'error' });
  const site = await serve({ root, config, port: 0, log: () => {} });
  t.after(() => site.close());
  const service = await packaged(t, root, site.url);
  const browser = await chromium.launch();
  t.after(() => browser.close());
  const results = [];
  for (const remote of [false, true]) {
    const page = await browser.newPage();
    const requests = [];
    page.on('request', r => requests.push(r.url()));
    page.on('pageerror', e => t.diagnostic(e.message));
    await page.exposeFunction('topup', topup);
    await page.exposeFunction('alterPayout', (p, address) => {
      const variants = tamperings(CSL, p.cbor, [address]);
      const cbor = variants["the payout at the wallet key with a stranger's stake key"];
      assert.ok(cbor, 'close paid the owner');
      return { ...p, cbor, txHash: txHash(cbor), plan: planOf(cbor) };
    });
    await page.goto(site.url);
    const result = await page.evaluate(url => window.exercise(url), remote ? service : null);
    assert.equal(result.signatures, 3);
    assert.deepEqual(result.counts, [0, 1, null]);
    assert.match(result.refusal, /must be positive/);
    assert.equal(requests.some(u => u.startsWith(service)), remote);
    assert.equal(requests.some(u => new URL(u).pathname.endsWith('joust-runtime.js.wasm')), !remote);
    if (remote) assert.equal(page.workers().length, 0);
    assert.deepEqual(result.reviews.map(r => r[0]), ['init', 'increment', 'close']);
    results.push(result);
    await page.close();
  }
  assert.deepEqual(results[1], results[0]);
});
