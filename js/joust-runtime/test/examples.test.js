// M3 on Yaci DevKit: the example contracts the described dispatcher already covers, through the npm path. Each is built
// from its Java source by the toolchain engine (as `joust build` does) and every call is prepared by the runtime engine,
// verified by @julclang/state-client and signed by a key wallet. Mirrors the examples' Java DevKit tests.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, mkdirSync, writeFileSync, existsSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { generateMnemonic } from '@scure/bip39';
import { wordlist } from '@scure/bip39/wordlists/english';
import CSL from '@emurgo/cardano-serialization-lib-nodejs';
import { joustRuntime, devkitClock, devkitTopUp, devkitMint, devkitSweep, devWallet, JoustContract, runComposed, ogmiosProvider } from '../src/index.js';
import { memoryRetryStore, PendingKeyedOperation, VerificationError, planOf } from '@julclang/state-client';
import { walletView, verifyRegistration, approvalsData, dataHex } from '@julclang/state-client';
import { build } from '../../joust/src/build.js';
import { tamperings } from '../../../examples/dapp/frontend/src/tamper.js';

const STORE = process.env.STORE ?? 'http://localhost:8080/api/v1';
// PROVIDER=ogmios runs every flow over Ogmios (ADR-0015 §13.9) instead of Yaci Store's Blockfrost-style API.
const PROVIDER = process.env.PROVIDER ?? 'blockfrost';
const OGMIOS = process.env.OGMIOS ?? 'http://localhost:1337';
const ADMIN = process.env.ADMIN ?? 'http://localhost:10000';
const ADA = 1_000_000n;
const EXAMPLES = new URL('../../../examples/', import.meta.url).pathname;

async function reachable() {
  try {
    return (await fetch(STORE + '/blocks/latest')).ok && (await fetch(ADMIN + '/local-cluster/api/admin/devnet')).ok;
  } catch {
    return false;
  }
}
const devkit = await reachable();
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** The plain validators the builds wrote (validators.json): governors. */
const validatorsBuilt = [];

/** The contracts of {@code examples/<name>}, built by the toolchain engine. */
async function built(name) {
  const out = mkdtempSync(join(tmpdir(), 'joust-ex-'));
  const r = await build({ root: join(EXAMPLES, name), src: 'src/main/java', out, log: () => {},
    // Contracts, their libraries and plain JuLC validators (governors); not the JVM apps.
    keep: (f, text) => f.endsWith('.jsc') || /@StateContract|@OnchainLibrary|^@(Withdraw|Spending|Minting|Multi)Validator\b/m.test(text) });
  assert.ok(r.ok, `${name} builds`);
  // Each validator once: two tests that build the same example would list its governors twice, which the runtime's
  // name lookup refuses as ambiguous (#200).
  const key = (v) => `${v.package ?? ''}.${v.name}`;
  if (existsSync(join(out, 'validators.json'))) for (const v of JSON.parse(readFileSync(join(out, 'validators.json'), 'utf8'))) {
    if (!validatorsBuilt.some((x) => key(x) === key(v))) validatorsBuilt.push(v);
  }
  return JSON.parse(readFileSync(join(out, 'contracts.json'), 'utf8'));
}

/**
 * JOUST_RECORD=<dir>: every engine-prepared call as an I3 fixture (ADR-0015), replayed on the JVM by
 * julc-state-runtime-wasm's EngineFixturesTest. Contracts are stored once, by the hash of their description.
 */
function recorder(group) {
  const dir = process.env.JOUST_RECORD;
  if (!dir) return undefined;
  let seq = 0;
  return (f) => {
    mkdirSync(join(dir, 'contracts'), { recursive: true });
    mkdirSync(join(dir, group), { recursive: true });
    const refs = f.contracts.map((d) => {
      const sha = createHash('sha256').update(d).digest('hex');
      const file = join(dir, 'contracts', sha + '.json');
      if (!existsSync(file)) writeFileSync(file, JSON.stringify(contractsByDescription.get(d)));
      return sha;
    });
    const name = `${String(++seq).padStart(3, '0')}-${f.call.method ?? f.call.kind}.json`;
    writeFileSync(join(dir, group, name), JSON.stringify({ ...f, contracts: refs }));
  };
}
const contractsByDescription = new Map();

async function setup(names, group = names.join('+')) {
  const contracts = (await Promise.all(names.map(built))).flat();
  for (const c of contracts) contractsByDescription.set(c.description, c);
  const rt = joustRuntime({ CSL, chainUrl: STORE, provider: PROVIDER === 'ogmios' ? ogmiosProvider(OGMIOS) : undefined, contracts, validators: validatorsBuilt, clock: await devkitClock(ADMIN), networkId: 0,
    ttlMs: 20_000, record: recorder(group) });
  const wallets = async (n, ada = 300) => {
    const ws = Array.from({ length: n }, () => devWallet({ CSL, chain: rt.chain, mnemonic: generateMnemonic(wordlist, 256) }));
    for (const w of ws) await devkitTopUp(w.address, ada, ADMIN, { CSL, chain: rt.chain });
    for (const w of ws) for (let i = 0; i < 30 && !(await rt.chain.utxosAt(w.address)).length; i++) await sleep(1000);
    return ws;
  };
  const contract = async (simple, payer, params) => {
    const c = contracts.find((x) => JSON.parse(x.description).preamble.title.endsWith('.' + simple));
    const d = JSON.parse(c.description);
    const deployment = await rt.ensureDeployment(d.preamble.title, payer, params);
    return new JoustContract({ CSL, description: d, deployment, service: rt.service, chain: rt.chain });
  };
  return { rt, wallets, contract, contracts };
}

/** Waits until the chain's clock (tip time) passes {@code ms}. */
async function untilChainTime(rt, clock, ms) {
  for (;;) {
    const slot = await rt.chain.tip();
    if (clock.zeroTimeMs + (slot - clock.zeroSlot) * clock.slotLengthMs > ms) return;
    await sleep(1000);
  }
}

const skip = devkit ? false : 'DevKit not reachable';

test('Vault: payable open and deposit, @ValidAfter withdraw and close', { skip, timeout: 600_000 }, async () => {
  const { rt, wallets, contract } = await setup(['vault']);
  const [owner, bob] = await wallets(2);
  const clock = await devkitClock(ADMIN);
  const vault = await contract('Vault', owner);
  const unlockAt = BigInt(Date.now() + 40_000);
  const v = vault.at((await vault.deploy(owner, { unlockAt }, { lovelace: 10n * ADA })).instance);
  await v.call(bob, 'deposit', {}, { lovelace: 5n * ADA });
  assert.equal((await v.state()).total, 15n * ADA);
  await assert.rejects(v.call(owner, 'withdraw', { amount: ADA }));                      // still locked
  await untilChainTime(rt, clock, Number(unlockAt) + 2_000);
  await assert.rejects(v.call(bob, 'withdraw', { amount: ADA }));                        // not the owner
  await v.call(owner, 'withdraw', { amount: 4n * ADA });
  assert.equal((await v.state()).total, 11n * ADA);
  await v.call(owner, 'close', {});
  assert.equal(await v.state(), null);
});

test('Crowdfund: backers (a sorted map in the state), deadline, claim', { skip, timeout: 600_000 }, async () => {
  const { rt, wallets, contract } = await setup(['crowdfund']);
  const [creator, a, b, c] = await wallets(4);
  const clock = await devkitClock(ADMIN);
  const cf = await contract('Crowdfund', creator);
  const deadline = BigInt(Date.now() + 60_000);
  const k = cf.at((await cf.deploy(creator, { goal: 40n * ADA, deadline, minContribution: 2n * ADA })).instance);
  for (const w of [a, b, c]) await k.call(w, 'contribute', {}, { lovelace: 10n * ADA });
  await k.call(a, 'contribute', {}, { lovelace: 10n * ADA });                              // a repeat backer
  const s = await k.state();
  assert.equal(s.raised, 40n * ADA);
  assert.equal(s.backers.length, 3);
  assert.equal(s.backers.find(([pkh]) => pkh === a.keyHash)[1], 20n * ADA);
  await assert.rejects(k.call(creator, 'claim', {}));                                       // still running
  await untilChainTime(rt, clock, Number(deadline) + 2_000);
  await assert.rejects(k.call(b, 'refund', {}));                                            // the goal was reached
  await k.call(creator, 'claim', {});
  assert.equal(await k.state(), null);
});

test('Escrow: released by the buyer; refunded by anyone after the deadline', { skip, timeout: 600_000 }, async () => {
  const { rt, wallets, contract } = await setup(['escrow']);
  const [buyer, seller, arbiter, stranger] = await wallets(4);
  const clock = await devkitClock(ADMIN);
  const escrow = await contract('Escrow', buyer);
  const price = 20n * ADA;
  const deal = escrow.at((await escrow.deploy(buyer, { seller: seller.keyHash, arbiter: arbiter.keyHash,
    deadline: BigInt(Date.now() + 3_600_000) }, { lovelace: price })).instance);
  await assert.rejects(deal.call(seller, 'release', {}));
  await deal.call(buyer, 'release', {});
  assert.equal(await deal.state(), null);
  const deadline = BigInt(Date.now() + 30_000);
  const deal2 = escrow.at((await escrow.deploy(buyer, { seller: seller.keyHash, arbiter: arbiter.keyHash, deadline },
    { lovelace: price })).instance);
  await assert.rejects(deal2.call(stranger, 'refund', {}));
  await untilChainTime(rt, clock, Number(deadline) + 2_000);
  await deal2.call(stranger, 'refund', {});
  assert.equal(await deal2.state(), null);
});

test('Oracle and Shop: @SignedBy; @Params naming the oracle; @Reads of its price', { skip, timeout: 600_000 }, async () => {
  const { wallets, contract } = await setup(['oracle']);
  const [publisher, other, shopOwner, buyer] = await wallets(4);
  const oracle = await contract('Oracle', publisher);
  const o = oracle.at((await oracle.deploy(publisher, { price: 3_000_000n })).instance);
  await o.call(publisher, 'post', { price: 3_000_000n });
  assert.equal((await o.state()).price, 3_000_000n);
  await assert.rejects(o.call(other, 'post', { price: 1n }));
  // The shop's script carries its oracle (@Params); buy reads the oracle's state as a reference input (@Reads).
  const shop = await contract('Shop', shopOwner, { oracle: { policy: oracle.deployment.policy, instance: o.id }, maxAgeMs: 600_000n });
  const sh = shop.at((await shop.deploy(shopOwner, {})).instance);
  await sh.call(buyer, 'buy', { qty: 2n }, { lovelace: 6_000_000n });
  assert.equal((await sh.state()).sold, 2n);
  await assert.rejects(sh.call(buyer, 'buy', { qty: 1n }, { lovelace: 2_000_000n }), /pay exactly/);
  await sh.call(shopOwner, 'close', {});
  await o.call(publisher, 'close', {});
  assert.equal(await o.state(), null);
});

test('Token: MerkleMap balances, read discovery, the map verifier', { skip, timeout: 600_000 }, async () => {
  const { rt, wallets, contract, contracts } = await setup(['token']);
  const [admin, ann, ben] = await wallets(3);
  const token = await contract('Token', admin);
  assert.ok(token.deployment.mapVerifier?.referenceScripts?.length, 'the map verifier is pinned');
  const t = token.at((await token.deploy(admin, {})).instance);
  await t.call(admin, 'mint', { to: ann.keyHash, amount: 1000n });
  await t.call(admin, 'mint', { to: ben.keyHash, amount: 500n });
  await t.call(ann, 'transfer', { to: ben.keyHash, amount: 250n });   // the recipient's read depends on the sender's
  // I5 over map transactions: the dApp's tamperings, and the verifier's withdrawal changed, doubled or removed.
  const mapTamperings = (txHex) => {
    const out = tamperings(CSL, txHex, [ann.address]);
    const tx = CSL.Transaction.from_hex(txHex);
    const edit = (f) => {
      const b = CSL.TransactionBody.from_bytes(tx.body().to_bytes());
      f(b);
      return CSL.Transaction.new(b, tx.witness_set(), tx.auxiliary_data()).to_hex();
    };
    const ws = tx.body().withdrawals();
    const key = ws.keys().get(0);
    out['a non-zero withdrawal from the map verifier'] = edit((b) => {
      const w = CSL.Withdrawals.new();
      w.insert(key, CSL.BigNum.from_str('1000000'));
      b.set_withdrawals(w);
    });
    out['a second withdrawal to an attacker'] = edit((b) => {
      const w = CSL.Withdrawals.new();
      w.insert(key, CSL.BigNum.zero());
      w.insert(CSL.RewardAddress.new(0, CSL.Credential.from_keyhash(CSL.Ed25519KeyHash.from_hex('ee'.repeat(28)))), CSL.BigNum.zero());
      b.set_withdrawals(w);
    });
    out['the verifier\'s withdrawal removed'] = edit((b) => b.set_withdrawals(CSL.Withdrawals.new()));
    return out;
  };
  let refused = 0;
  for (let i = 0; ; i++) {
    let total = 0;
    const evil = { ...rt.service, async prepare(req) {
      const p = await rt.service.prepare(req);
      const all = Object.entries(mapTamperings(p.cbor));
      total = all.length;
      return { ...p, cbor: all[i][1] };
    } };
    const k = new JoustContract({ CSL, description: token.description, deployment: token.deployment, service: evil, chain: rt.chain });
    let asked = false;
    const watched = { ...ann, signTx: (...a) => { asked = true; return ann.signTx(...a); } };
    await assert.rejects(k.at(t.id).call(watched, 'transfer', { to: ben.keyHash, amount: 1n }), undefined, `tampering ${i}`);
    assert.equal(asked, false, `tampering ${i} reached the wallet`);
    refused++;
    if (i + 1 >= total) break;
  }
  console.log(`I5: ${refused} tamperings of an engine-built map transfer refused before signing`);
  // Another page, with an empty mirror (a second device): its mirror is rebuilt from the chain history (the claims in
  // the instance's map-verifier redeemers, each new root checked), then it calls the map (ADR-0015 §13.12 M4).
  // (Its chain is the Blockfrost-style API: Ogmios alone serves no history.)
  const rt2 = joustRuntime({ CSL, chainUrl: STORE, contracts,
    deployments: rt.deployments, clock: await devkitClock(ADMIN), networkId: 0, ttlMs: 20_000 });
  assert.equal(rt2.service.mirror.states.size, 1, 'the second page starts with no map');
  const t2 = new JoustContract({ CSL, description: token.description, deployment: token.deployment, service: rt2.service, chain: rt2.chain }).at(t.id);
  await t2.call(ben, 'transfer', { to: ann.keyHash, amount: 50n });
  assert.ok(rt2.service.mirror.states.size > 1, 'the second page rebuilt the map from the chain');
  // The first page's mirror missed that write: it catches up from the chain the same way.
  await t.call(ann, 'transfer', { to: ben.keyHash, amount: 50n });
  await t.call(ben, 'transfer', { to: ben.keyHash, amount: 100n });   // to itself
  await assert.rejects(t.call(ann, 'transfer', { to: ben.keyHash, amount: 751n }), /insufficient balance/);
  await t.call(ann, 'burn', { amount: 750n });                          // emptied: removed from the map
  assert.equal((await t.state()).supply, 750n);
  await assert.rejects(t.call(admin, 'close', {}), /still in circulation/);
  await t.call(ben, 'burn', { amount: 750n });
  await t.call(admin, 'close', {});
  assert.equal(await t.state(), null);
});

test('Locker: native assets accepted and sent back (the output verifier), balances in a MerkleMap', { skip, timeout: 600_000 }, async () => {
  const { rt, wallets, contract } = await setup(['locker']);
  const [admin, ann] = await wallets(2);
  const { policy, unit } = await devkitMint(CSL, rt.chain, ann, 'GOLD', 1000n);
  const gold = Buffer.from('GOLD').toString('hex');
  const locker = await contract('Locker', admin);
  assert.ok(locker.deployment.outputVerifier?.referenceScripts?.length, 'the output verifier is pinned');
  const l = locker.at((await locker.deploy(admin, { tokenPolicy: policy, tokenName: gold })).instance);
  await l.call(ann, 'lock', { qty: 400n }, { lovelace: 0n, assets: [[policy, [[gold, 400n]]]] });
  await l.call(ann, 'unlock', { qty: 150n });
  assert.equal((await l.state()).total, 250n);
  await assert.rejects(l.call(ann, 'unlock', { qty: 251n }), /not that many locked/);
  await l.call(ann, 'unlock', { qty: 250n });
  await l.call(admin, 'close', {});
  let back = 0n;
  for (const u of await rt.chain.utxosAt(ann.address)) back += u.value.get(unit) ?? 0n;
  const ent = CSL.EnterpriseAddress.new(0, CSL.Credential.from_keyhash(CSL.Ed25519KeyHash.from_hex(ann.keyHash))).to_address().to_bech32();
  for (const u of await rt.chain.utxosAt(ent)) back += u.value.get(unit) ?? 0n;
  assert.equal(back, 1000n, 'every token came back');
});

test('Dex: liquidity minted as LP tokens (ByAction), swaps both ways, LP burned', { skip, timeout: 900_000 }, async () => {
  const { rt, wallets, contract } = await setup(['dex']);
  const [admin, lp, trader] = await wallets(3, 500);
  const { policy } = await devkitMint(CSL, rt.chain, lp, 'HOSKY', 1_000_000n);
  const name = Buffer.from('HOSKY').toString('hex');
  const dex = await contract('Dex', admin);
  const d = dex.at((await dex.deploy(admin, { tokenPolicy: policy, tokenName: name })).instance);
  await d.call(lp, 'addLiquidity', { tokenIn: 100_000n }, { lovelace: 100n * ADA, assets: [[policy, [[name, 100_000n]]]] });
  const pool = await d.state();
  assert.equal(pool.lpSupply, 100n * ADA);
  const lpUnit = dex.deployment.policy + pool.lpName;
  // ADA -> token, with slippage protection: amountOut(in, reserveIn, reserveOut) with the 0.3% fee.
  const amountOut = (i, rIn, rOut) => (i * 997n * rOut) / (rIn * 1000n + i * 997n);
  const expect = amountOut(10n * ADA, 100n * ADA, 100_000n);
  await assert.rejects(d.call(trader, 'swapAdaForToken', { minOut: expect + 1n }, { lovelace: 10n * ADA }));
  await d.call(trader, 'swapAdaForToken', { minOut: expect }, { lovelace: 10n * ADA });
  await devkitSweep(CSL, rt.chain, trader);
  const sell = expect / 2n;
  await d.call(trader, 'swapTokenForAda', { tokenIn: sell, minOut: 1n }, { lovelace: 0n, assets: [[policy, [[name, sell]]]] });
  // The provider takes its liquidity out: LP burned.
  await devkitSweep(CSL, rt.chain, lp);
  const all = (await d.state()).lpSupply;
  await d.call(lp, 'removeLiquidity', { lp: all }, { lovelace: 0n, assets: [[dex.deployment.policy, [[pool.lpName, all]]]] });
  assert.equal((await d.state()).lpSupply, 0n);
  let left = 0n;
  for (const u of await rt.chain.utxosAt(lp.address)) left += u.value.get(lpUnit) ?? 0n;
  assert.equal(left, 0n, 'every LP token burned');
  await d.call(admin, 'close', {});
});

test('Fees: a sale deposits its fee into the Pot in the same transaction (composition, @Receives)', { skip, timeout: 900_000 }, async () => {
  const { rt, wallets, contract } = await setup(['fees']);
  const [owner, buyer] = await wallets(2);
  const pot = await contract('Pot', owner);
  const potId = (await pot.deploy(owner, {})).instance;
  const stall = await contract('Stall', owner, { pot: { policy: pot.deployment.policy, instance: potId }, feeBps: 500n });
  const stallId = (await stall.deploy(owner, {})).instance;
  // A deposit needs its receiver in the same transaction; the pot cannot collect nothing.
  await assert.rejects(stall.at(stallId).call(buyer, 'sell', { price: 10n * ADA }, { lovelace: 10n * ADA }));
  await assert.rejects(pot.at(potId).call(buyer, 'collect', {}));
  for (let i = 0; i < 2; i++) {
    await rt.compose(buyer, [
      { contract: stall, method: 'sell', instance: stallId, args: { price: 10n * ADA }, pay: { lovelace: 10n * ADA } },
      { contract: pot, method: 'collect', instance: potId, args: {} },
    ]);
  }
  let s = await pot.at(potId).state();
  assert.equal(s.collected, ADA);
  assert.equal(s.deposits, 2n);
  // The receiver may come first: its call sees the deposits made after it.
  await rt.compose(buyer, [
    { contract: pot, method: 'collect', instance: potId, args: {} },
    { contract: stall, method: 'sell', instance: stallId, args: { price: 20n * ADA }, pay: { lovelace: 20n * ADA } },
  ]);
  s = await pot.at(potId).state();
  assert.equal(s.collected, 2n * ADA);
  // I5 over composed transactions: every tampering is refused before the wallet is asked to sign.
  const steps = [
    { contract: stall, method: 'sell', instance: stallId, args: { price: 10n * ADA }, pay: { lovelace: 10n * ADA } },
    { contract: pot, method: 'collect', instance: potId, args: {} },
  ];
  let refused = 0;
  for (let i = 0; ; i++) {
    let total = 0;
    const evil = { ...rt.service, async prepare(req) {
      const p = await rt.service.prepare(req);
      const all = Object.entries(tamperings(CSL, p.cbor, [buyer.address]));
      total = all.length;
      return { ...p, cbor: all[i][1] };
    } };
    let asked = false;
    const watched = { ...buyer, signTx: (...a) => { asked = true; return buyer.signTx(...a); } };
    await assert.rejects(runComposed({ CSL, service: evil, chain: rt.chain, api: watched, steps }), /refused/, `tampering ${i}`);
    assert.equal(asked, false, `tampering ${i} reached the wallet`);
    refused++;
    if (i + 1 >= total) break;
  }
  console.log(`I5: ${refused} tamperings of an engine-built composed transaction refused before signing`);
});

test('Guild: a hero moves to another guild, which admits it in the same transaction (owned moves)', { skip, timeout: 900_000 }, async () => {
  const { rt, wallets, contract } = await setup(['guild']);
  const [master, ann] = await wallets(2);
  const guild = await contract('Guild', master);
  const a = (await guild.deploy(master, { minLevel: 1n })).instance;
  const b = (await guild.deploy(master, { minLevel: 2n })).instance;
  const hero = (await guild.at(a).create(ann, 'recruit', {})).object;
  await guild.at(a).object(hero).call(ann, 'levelUp', {});
  const move = [
    { contract: guild, method: 'transfer', instance: a, object: hero, into: b, args: {} },
    { contract: guild, method: 'admit', instance: b, args: { heroId: hero } },
  ];
  // A move needs the destination's consent: alone, it is refused.
  await assert.rejects(rt.compose(ann, [move[0]]), /no @Admits call|Script evaluation failed/);   // the engine or the page refuses it
  // I5 over a move: every tampering is refused before the wallet is asked to sign.
  let refused = 0;
  for (let i = 0; ; i++) {
    let total = 0;
    const evil = { ...rt.service, async prepare(req) {
      const p = await rt.service.prepare(req);
      const all = Object.entries(tamperings(CSL, p.cbor, [ann.address]));
      total = all.length;
      return { ...p, cbor: all[i][1] };
    } };
    let asked = false;
    const watched = { ...ann, signTx: (...x) => { asked = true; return ann.signTx(...x); } };
    await assert.rejects(runComposed({ CSL, service: evil, chain: rt.chain, api: watched, steps: move }), /refused/, `tampering ${i}`);
    assert.equal(asked, false, `tampering ${i} reached the wallet`);
    refused++;
    if (i + 1 >= total) break;
  }
  console.log(`I5: ${refused} tamperings of an engine-built move refused before signing`);
  await rt.compose(ann, move);
  assert.equal((await guild.at(b).state()).arrivals, 1n);
  const moved = await guild.at(b).object(hero).read();
  assert.equal(moved.value.level, 2n);
  await guild.at(b).object(hero).call(ann, 'levelUp', {});
  await guild.at(b).object(hero).call(ann, 'retire', {});
});

test('Treasury: @Quorum co-signers sign the same transaction; the guardian (@AuthorizedBy); events', { skip, timeout: 900_000 }, async () => {
  const { wallets, contract } = await setup(['treasury']);
  const members = (await wallets(3)).sort((x, y) => (x.keyHash < y.keyHash ? -1 : 1));
  const [a, b] = members;
  const [guardian, bob] = await wallets(2, 20);
  const council = members.map((m) => m.keyHash);
  const treasury = await contract('Treasury', a, { guardian: { $variant: 'PubKeyCredential', hash: guardian.keyHash }, maxPayout: 50n * ADA });
  const t = treasury.at((await treasury.deploy(a, { council, quorum: 2n }, { lovelace: 200n * ADA })).instance);
  // One signature is not a quorum: the engine's run of the validator refuses it before any wallet is asked.
  await assert.rejects(t.call(a, 'pay', { to: bob.keyHash, amount: 10n * ADA }));
  // The co-signer's wallet signs the same transaction; the page checks that only the named keys are required.
  let asked = 0;
  const watched = { ...b, signTx: (...x) => { asked++; return b.signTx(...x); } };
  const paid = await t.call(a, 'pay', { to: bob.keyHash, amount: 10n * ADA }, {}, { cosigners: [watched] });
  assert.equal(asked, 1);
  assert.deepEqual(paid.report.events, [{ $variant: 'Paid', to: bob.keyHash, amount: 10n * ADA }]);
  await assert.rejects(t.call(a, 'pay', { to: bob.keyHash, amount: ADA }, {}, { cosigners: [a] }), /named twice/);
  // I5: every tampering of an engine-built co-signed payment (an extra required signer among them) is refused before
  // either wallet is asked.
  let refused = 0;
  for (let i = 0, total = 1; i < total; i++) {
    const evil = { ...treasury.service, async prepare(req) {
      const p = await treasury.service.prepare(req);
      const all = Object.entries(tamperings(CSL, p.cbor, [a.address]));
      total = all.length;
      return { ...p, cbor: all[i][1] };
    } };
    const k = new JoustContract({ CSL, description: treasury.description, deployment: treasury.deployment, service: evil, chain: treasury.chain });
    let touched = false;
    const spy = (w) => ({ ...w, signTx: (...x) => { touched = true; return w.signTx(...x); } });
    await assert.rejects(k.at(t.id).call(spy(a), 'pay', { to: bob.keyHash, amount: ADA }, {}, { cosigners: [spy(b)] }), undefined, `tampering ${i}`);
    assert.equal(touched, false, `tampering ${i} reached a wallet`);
    refused++;
  }
  console.log(`I5: ${refused} tamperings of an engine-built co-signed payment refused before signing`);
  // @AuthorizedBy("params.guardian"), a key credential: the guardian's wallet co-signs, or calls itself.
  await assert.rejects(t.call(a, 'freeze', { frozen: true }), /guardian/);
  await t.call(a, 'freeze', { frozen: true }, {}, { cosigners: [guardian] });
  await assert.rejects(t.call(a, 'pay', { to: bob.keyHash, amount: ADA }, {}, { cosigners: [b] }));
  await t.call(guardian, 'freeze', { frozen: false });
  assert.equal((await t.state()).frozen, false);
  await t.call(a, 'rotate', { council: council.slice(0, 2), quorum: 2n }, {}, { cosigners: [b] });
  assert.deepEqual((await t.state()).council, council.slice(0, 2));
  await t.call(b, 'close', { to: a.keyHash }, {}, { cosigners: [a] });
  assert.equal(await t.state(), null);
});

test('Treasury: a script governor (Guardian, built by joust build) approves @AuthorizedBy through a zero withdrawal', { skip, timeout: 900_000 }, async () => {
  const { rt, wallets, contract } = await setup(['treasury'], 'treasury-governor');
  const [a, owner, stranger] = await wallets(3, 100);
  // I5 for the registration: every tampering of the engine-built registration is refused before the wallet signs.
  const g0 = await rt.service.governor('deployment', validatorsBuilt.find((v) => v.name === 'Guardian').script,
    [CSL.PlutusData.new_bytes(Buffer.from(stranger.keyHash, 'hex')).to_hex()], stranger.address);
  const reg = await rt.service.governor('register', validatorsBuilt.find((v) => v.name === 'Guardian').script,
    [CSL.PlutusData.new_bytes(Buffer.from(stranger.keyHash, 'hex')).to_hex()], stranger.address);
  const view = await walletView(CSL, stranger);
  const chainNow = { params: await rt.chain.params(), tip: await rt.chain.tip() };
  assert.deepEqual(verifyRegistration({ CSL, txHex: reg.cbor, governor: g0, wallet: view, chain: chainNow, networkId: 0 }).problems, []);
  // The tampering of the TTL is relative to the tip: the registration has no TTL, and 0 + 500,000 slots lies below a
  // long-running DevKit's tip (a validity interval that already ended is not a long one).
  const regTamperings = Object.entries(tamperings(CSL, reg.cbor, [stranger.address], { tip: chainNow.tip }));
  const longTtl = CSL.Transaction.from_hex(Object.fromEntries(regTamperings)['a validity interval of days']).body().ttl_bignum();
  assert.ok(Number(longTtl.to_str()) >= chainNow.tip + 500_000, `the tampered TTL ${longTtl.to_str()} is days past the tip ${chainNow.tip}`);
  for (const [what, hex] of regTamperings) {
    assert.notDeepEqual(verifyRegistration({ CSL, txHex: hex, governor: g0, wallet: view, chain: chainNow, networkId: 0 }).problems, [], what);
  }
  assert.ok(verifyRegistration({ CSL, txHex: Object.fromEntries(regTamperings)['a validity interval of days'], governor: g0, wallet: view,
    chain: chainNow, networkId: 0 }).problems.some((x) => /validity interval/.test(x)), 'refused for its validity interval');
  assert.notDeepEqual(verifyRegistration({ CSL, txHex: reg.cbor, governor: { hash: '00'.repeat(28) }, wallet: view, chain: chainNow, networkId: 0 }).problems, []);
  console.log(`I5: ${regTamperings.length} tamperings of an engine-built governor registration refused before signing`);

  // The governor: Guardian with its owner applied, its stake credential registered once (checked, then signed).
  const guardian = await rt.ensureGovernor('Guardian', { owner: owner.keyHash }, owner);
  assert.equal(await rt.ensureGovernor('Guardian', { owner: owner.keyHash }, owner), guardian);
  const other = await rt.ensureGovernor('Guardian', [stranger.keyHash], stranger);
  assert.notEqual(other.hash, guardian.hash, 'the parameters pin the script');
  const treasury = await contract('Treasury', a, { guardian: { $variant: 'ScriptCredential', hash: guardian.hash }, maxPayout: 50n * ADA });
  const t = treasury.at((await treasury.deploy(a, { council: [a.keyHash], quorum: 1n }, { lovelace: 20n * ADA })).instance);
  await assert.rejects(t.call(a, 'freeze', { frozen: true }), /governor/);
  await assert.rejects(t.call(a, 'freeze', { frozen: true }, {}, { governor: { governor: other, signers: [stranger] } }), /governor/);
  await assert.rejects(t.call(a, 'fund', {}, { lovelace: ADA }, { governor: { governor: guardian, signers: [owner] } }), /no governor/);
  // Without its owner's signature the governor refuses (the engine evaluates it before any wallet is asked).
  await assert.rejects(t.call(a, 'freeze', { frozen: true }, {}, { governor: { governor: guardian } }));
  // I5: every tampering of an engine-built governed call is refused before either wallet is asked; and a governor
  // redeemer approving another action, or a service that drops the withdrawal.
  let refused = 0;
  const variants = (p) => {
    const all = Object.entries(tamperings(CSL, p.cbor, [a.address]));
    const tx = CSL.Transaction.from_hex(p.cbor);
    const ws = tx.witness_set();
    const rs = ws.redeemers();
    const out = CSL.Redeemers.new();
    for (let i = 0; i < rs.len(); i++) {
      const r = rs.get(i);
      out.add(r.tag().kind() === CSL.RedeemerTagKind.Reward
        ? CSL.Redeemer.new(r.tag(), r.index(), CSL.PlutusData.from_hex(dataHex(approvalsData(treasury.deployment.policy, t.id, 0))), r.ex_units()) : r);
    }
    ws.set_redeemers(out);
    all.push(['a governor approval of another action', CSL.Transaction.new(tx.body(), ws, tx.auxiliary_data()).to_hex()]);
    return all;
  };
  for (let i = 0, total = 1; i < total; i++) {
    const evil = { ...treasury.service, async prepare(req) {
      const p = await treasury.service.prepare(req);
      const all = variants(p);
      total = all.length;
      return { ...p, cbor: all[i][1] };
    } };
    const k = new JoustContract({ CSL, description: treasury.description, deployment: treasury.deployment, service: evil, chain: treasury.chain });
    let touched = false;
    const spy = (w) => ({ ...w, signTx: (...x) => { touched = true; return w.signTx(...x); } });
    await assert.rejects(k.at(t.id).call(spy(a), 'freeze', { frozen: true }, {}, { governor: { governor: guardian, signers: [spy(owner)] } }),
      undefined, `tampering ${i}`);
    assert.equal(touched, false, `tampering ${i} reached a wallet`);
    refused++;
  }
  console.log(`I5: ${refused} tamperings of an engine-built governed call refused before signing`);
  // The governor's owner co-signs the caller's transaction; or calls itself.
  let asked = 0;
  const watched = { ...owner, signTx: (...x) => { asked++; return owner.signTx(...x); } };
  await t.call(a, 'freeze', { frozen: true }, {}, { governor: { governor: guardian, signers: [watched] } });
  assert.equal(asked, 1);
  assert.equal((await t.state()).frozen, true);
  await t.call(owner, 'freeze', { frozen: false }, {}, { governor: { governor: guardian, signers: [owner] } });
  assert.equal((await t.state()).frozen, false);
});

test('StakedVault: staked funds; the council delegates (@Certify) and collects rewards (@Withdraw) by quorum', { skip, timeout: 900_000 }, async () => {
  const { rt, wallets, contract } = await setup(['staking']);
  const council = (await wallets(3)).sort((x, y) => (x.keyHash < y.keyHash ? -1 : 1));
  const [a, b, c] = council;
  const [payee] = await wallets(1, 5);
  const pool = (await (await fetch(STORE + '/pools/registrations?page=0&count=1')).json())[0].pool_id;
  const params = { council: council.map((m) => m.keyHash), quorum: 2n, pool, payee: payee.keyHash, cap: 1000n * ADA };
  const vault = await contract('StakedVault', a, params);
  assert.ok(vault.deployment.address.startsWith('addr_test1x'), 'a base address staked to the script');
  const v = vault.at((await vault.deploy(a, {}, { lovelace: 100n * ADA })).instance);
  await v.call(b, 'deposit', {}, { lovelace: 20n * ADA });
  assert.equal((await v.state()).deposits, 120n * ADA);

  // The stake credential: registered once (checked to be only that), then delegated by a quorum.
  await vault.registerStake(a);
  await assert.rejects(vault.delegate(a, pool));                                  // one signature is not a quorum
  await assert.rejects(vault.delegate(a, 'ab'.repeat(28), { cosigners: [b] }));    // another pool: @Certify refuses
  // I5: every tampering of an engine-built delegation (and one to another pool) is refused before either wallet signs.
  const spy = (w, hit) => ({ ...w, signTx: (...x) => { hit.touched = true; return w.signTx(...x); } });
  const loop = async (what, run, extra = () => []) => {
    let refused = 0;
    for (let i = 0, total = 1; i < total; i++) {
      const evil = { ...vault.service, async prepare(req) {
        const p = await vault.service.prepare(req);
        const all = [...Object.entries(tamperings(CSL, p.cbor, [a.address])), ...extra(p)];
        total = all.length;
        return { ...p, cbor: all[i][1] };
      } };
      const k = new JoustContract({ CSL, description: vault.description, deployment: vault.deployment, service: evil, chain: vault.chain });
      const hit = { touched: false };
      await assert.rejects(run(k, hit), undefined, `${what} tampering ${i}`);
      assert.equal(hit.touched, false, `${what} tampering ${i} reached a wallet`);
      refused++;
    }
    console.log(`I5: ${refused} tamperings of an engine-built ${what} refused before signing`);
  };
  const otherPool = (p) => {
    const tx = CSL.Transaction.from_hex(p.cbor);
    const body = tx.body();
    const d = body.certs().get(0).as_stake_delegation();
    const certs = CSL.Certificates.new();
    certs.add(CSL.Certificate.new_stake_delegation(CSL.StakeDelegation.new(d.stake_credential(), CSL.Ed25519KeyHash.from_hex('ab'.repeat(28)))));
    body.set_certs(certs);
    return [['a delegation to another pool', CSL.Transaction.new(body, tx.witness_set(), tx.auxiliary_data()).to_hex()]];
  };
  await loop('delegation', (k, hit) => k.delegate(spy(a, hit), pool, { cosigners: [spy(b, hit)] }), otherPool);
  await vault.delegate(a, pool, { cosigners: [b] });
  // Rewards take epochs on DevKit: collecting the balance (zero now) still runs @Withdraw and its program.
  const amount = await rt.chain.rewards(vault.rewardAddress);
  await loop('reward collection', (k, hit) => k.collect(spy(a, hit), { amount, cosigners: [spy(c, hit)] }));
  await assert.rejects(vault.collect(a, { amount: amount + 1n, cosigners: [c] }));   // not the balance: the ledger and the validator refuse
  const collected = await vault.collect(a, { amount, cosigners: [c] });
  assert.equal(collected.report.withdrawn, amount);
  await v.call(b, 'close', {}, {}, { cosigners: [c] });
  assert.equal(await v.state(), null);
});

test('Pool: @Batched intents locked by users, one cancelled, the rest applied by a batcher', { skip, timeout: 900_000 }, async () => {
  const { wallets, contract } = await setup(['pool']);
  const [admin, batcher, u0, u1, u2, u3] = await wallets(6, 100);
  const pool = await contract('Pool', admin);
  const p = pool.at((await pool.deploy(admin, { price: 10n * ADA, step: ADA })).instance);
  const d0 = (await p.intent(u0, 'donate', {}, { lovelace: 5n * ADA })).intent;
  const d1 = (await p.intent(u1, 'donate', {}, { lovelace: 6n * ADA })).intent;
  // buy is batch-only (@Batched(only = true)): the buyer pays 20 and accepts up to 20; the change is paid out.
  await p.intent(u2, 'buy', { maxPrice: 20n * ADA }, { lovelace: 20n * ADA });
  // I5: every tampering of an engine-built intent lock is refused before the wallet is asked.
  let refused = 0;
  for (let i = 0, total = 1; i < total; i++) {
    const evil = { ...pool.service, async prepare(req) {
      const r = await pool.service.prepare(req);
      const all = Object.entries(tamperings(CSL, r.cbor, [u3.address]));
      total = all.length;
      return { ...r, cbor: all[i][1] };
    } };
    const k = new JoustContract({ CSL, description: pool.description, deployment: pool.deployment, service: evil, chain: pool.chain });
    let asked = false;
    const watched = { ...u3, signTx: (...x) => { asked = true; return u3.signTx(...x); } };
    await assert.rejects(k.at(p.id).intent(watched, 'buy', { maxPrice: 20n * ADA }, { lovelace: 20n * ADA }), undefined, `tampering ${i}`);
    assert.equal(asked, false, `tampering ${i} reached the wallet`);
    refused++;
  }
  console.log(`I5: ${refused} tamperings of an engine-built intent lock refused before signing`);
  await p.intent(u3, 'buy', { maxPrice: 20n * ADA }, { lovelace: 20n * ADA });
  await assert.rejects(async () => p.call(u2, 'buy', { maxPrice: 1n }, { lovelace: ADA }), /no action/);   // batch-only
  assert.equal((await p.pendingIntents()).length, 4);
  await assert.rejects(p.cancelIntent(u0, d1));                  // only its owner withdraws it
  await p.cancelIntent(u1, d1);
  // I5 for a batch: the batcher's wallet is never asked to sign a tampered one.
  refused = 0;
  for (let i = 0, total = 1; i < total; i++) {
    const evil = { ...pool.service, async prepare(req) {
      const r = await pool.service.prepare(req);
      const all = Object.entries(tamperings(CSL, r.cbor, [batcher.address]));
      total = all.length;
      return { ...r, cbor: all[i][1] };
    } };
    const k = new JoustContract({ CSL, description: pool.description, deployment: pool.deployment, service: evil, chain: pool.chain });
    let asked = false;
    const watched = { ...batcher, signTx: (...x) => { asked = true; return batcher.signTx(...x); } };
    await assert.rejects(k.at(p.id).batch(watched), undefined, `tampering ${i}`);
    assert.equal(asked, false, `tampering ${i} reached the wallet`);
    refused++;
  }
  console.log(`I5: ${refused} tamperings of an engine-built batch refused before signing`);
  const b = await p.batch(batcher);
  assert.equal(b.applied.length, 3, 'a donation and two buys');
  assert.ok(b.applied.includes(d0));
  const s = await p.state();
  assert.equal(s.donated, 5n * ADA);
  assert.equal(s.sold, 2n);
  assert.equal(s.price, 12n * ADA);
  assert.equal((await p.pendingIntents()).length, 0);
});

test('Upgrade: v1 migrates into v2 in one transaction (a creation inside a composition)', { skip, timeout: 900_000 }, async () => {
  const { rt, wallets, contract } = await setup(['upgrade']);
  const [admin] = await wallets(1, 100);
  const v1 = await contract('CounterV1', admin);
  const v2 = await contract('CounterV2', admin, { previous: v1.deployment.policy });
  const old = v1.at((await v1.deploy(admin, {}, { lovelace: 10n * ADA })).instance);
  await old.call(admin, 'increment', {});
  await old.call(admin, 'increment', {});
  await old.call(admin, 'setSuccessor', { successor: v2.deployment.policy });
  const funds = (await old.read()).lovelace;
  const steps = [
    { contract: v1, method: 'upgrade', instance: old.id },
    { contract: v2, method: 'adopt', instance: old.id },
  ];
  // An adoption alone is refused (the engine runs v2's validator, which needs v1's migrating destroy).
  await assert.rejects(rt.compose(admin, [steps[1]]));
  // I5: every tampering of the engine-built upgrade is refused before the wallet is asked.
  let refused = 0;
  for (let i = 0, total = 1; i < total; i++) {
    const evil = { ...rt.service, async prepare(req) {
      const p = await rt.service.prepare(req);
      const all = Object.entries(tamperings(CSL, p.cbor, [admin.address]));
      total = all.length;
      return { ...p, cbor: all[i][1] };
    } };
    let asked = false;
    const watched = { ...admin, signTx: (...x) => { asked = true; return admin.signTx(...x); } };
    await assert.rejects(runComposed({ CSL, service: evil, chain: rt.chain, api: watched, steps }), /refused/, `tampering ${i}`);
    assert.equal(asked, false, `tampering ${i} reached the wallet`);
    refused++;
  }
  console.log(`I5: ${refused} tamperings of an engine-built upgrade refused before signing`);
  const r = await rt.compose(admin, steps);
  const adopted = r.report.calls[1].created;
  assert.ok(adopted, 'the adopted instance id');
  assert.equal(r.report.calls[1].next.count, 2n);
  assert.equal(await old.state(), null, 'v1 ended');
  const nv = v2.at(adopted);
  assert.equal((await nv.read()).lovelace, funds, 'the funds moved');
  await nv.call(admin, 'increment', {});
  assert.equal((await nv.state()).count, 3n);
});

test('Registry: keyed objects (ADR-0016 M3): heads, inserts, keyed actions, a removal, retires; D11 refusals and retries', { skip, timeout: 1_800_000 }, async () => {
  const { rt, wallets, contract } = await setup(['registry']);
  const [admin, ann, bob] = await wallets(3, 400);
  const reg = await contract('Registry', admin);
  // The instance with its two heads (D3), prepared by the engine and verified by the page (D11).
  const created = await reg.deploy(admin, {});
  const inst = reg.at(created.instance);
  assert.ok(created.report.keyed.deposits > 0n, 'the heads were funded');
  const entries = inst.keyed('Entry');
  const ballots = inst.keyed('Ballot');
  assert.deepEqual(await entries.keys(), []);
  // A ballot (signedKey) and a keyed action on it.
  const cast = await ballots.insert(ann, 'cast', { voter: ann.keyHash, choice: 3n });
  assert.equal(cast.key, ann.keyHash);
  await ballots.object(ann.keyHash).call(ann, 'change', { choice: 7n });
  assert.equal((await ballots.find(ann.keyHash)).value.choice, 7n);
  // A name (payable), a payable keyed action, a withdrawal paid to the owner.
  const NAME = '6e616d65';
  const OTHER = '6f74686572';
  await entries.insert(ann, 'claim', { name: NAME, tier: 1n, guardians: [ann.keyHash], needed: 1n }, { lovelace: 5n * ADA });
  const name = entries.object(NAME);
  await name.call(ann, 'upgrade', { tier: 2n }, { lovelace: 2n * ADA });
  await name.call(ann, 'withdraw', { amount: ADA });
  assert.equal((await name.read()).value.stake, 6n * ADA);

  // Each tampering's own reason (F85): the verifier rule that refuses it.
  const EXPECTED = {
    'an extra output to an attacker': /others receive|loses/,
    'the collateral return to an attacker': /collateral return goes elsewhere/,
    'another call': /redeemer/,
    'a stake delegation certificate': /certificates/,
    'is_valid = false': /is_valid/,
    'an extra required signer': /required signer/,
    'a validity interval of days': /validity interval/,
    'phishing metadata': /auxiliary data/,
    'a foreign mint': /mint/,
    'an inflated fee': /fee|balance|loses/,
  };
  // I5: every tampering of an engine-built keyed action is refused by the page's verifier before the wallet is asked.
  // The hostile service describes its tampered transaction with a matching plan (F85), so the plan check plays no part.
  let refused = 0;
  for (let i = 0, total = 1; i < total; i++) {
    let what = '';
    const evil = { ...rt.service, async prepare(req) {
      const p = await rt.service.prepare(req);
      const all = Object.entries(tamperings(CSL, p.cbor, [ann.address]));
      total = all.length;
      what = all[i][0];
      return { ...p, cbor: all[i][1], plan: planOf(all[i][1]) };
    } };
    const k = new JoustContract({ CSL, description: reg.description, deployment: reg.deployment, service: evil, chain: rt.chain });
    let asked = false;
    const watched = { ...ann, signTx: (...x) => { asked = true; return ann.signTx(...x); } };
    await assert.rejects(k.at(inst.id).keyed('Entry').object(NAME).call(watched, 'upgrade', { tier: 3n }, { lovelace: ADA }),
      (e) => e instanceof VerificationError && !e.problems.some((x) => /plan does not describe/.test(x))
        && (!EXPECTED[what] || e.problems.some((x) => EXPECTED[what].test(x))), `tampering ${i} (${what})`);
    assert.equal(asked, false, `tampering ${i} reached the wallet`);
    refused++;
  }
  console.log(`I5: ${refused} tamperings of an engine-built keyed action refused by the verifier before signing`);
  // The plan check on its own: a tampered transaction with the honest plan is refused for the plan.
  {
    const stale = { ...rt.service, async prepare(req) {
      const p = await rt.service.prepare(req);
      return { ...p, cbor: tamperings(CSL, p.cbor, [ann.address])['an extra output to an attacker'] ?? p.cbor };
    } };
    const k = new JoustContract({ CSL, description: reg.description, deployment: reg.deployment, service: stale, chain: rt.chain });
    await assert.rejects(k.at(inst.id).keyed('Entry').object(NAME).call(ann, 'upgrade', { tier: 3n }, { lovelace: ADA }), /plan does not describe/);
  }

  // A second name after the first: its anchor is cooling down, so the engine names the slot to prepare again at and
  // the page waits (D7 step 5); the window then starts within the page's limits.
  const t0 = Date.now();
  // D11 on a real insert, by the page's rules (R-F5): the engine prepares with the page's designated input; a hostile
  // service then skims the relinked anchor into the wallet's change, or spends another input than the designated one.
  const anchorUnit = (await entries.find(NAME)) && entries.unit(NAME);
  const skim = (cbor) => {
    const tx = CSL.Transaction.from_hex(cbor);
    const b = tx.body();
    const outs = CSL.TransactionOutputs.new();
    for (let i = 0; i < b.outputs().len(); i++) {
      const o = b.outputs().get(i);
      const v = o.amount();
      const coin = BigInt(v.coin().to_str());
      const holds = v.multiasset()?.get_asset(CSL.ScriptHash.from_hex(anchorUnit.slice(0, 56)), CSL.AssetName.new(Buffer.from(anchorUnit.slice(56), 'hex')))?.to_str() === '1';
      const isChange = o.address().to_bech32() === bob.address && !o.has_plutus_data();
      if (holds) v.set_coin(CSL.BigNum.from_str(String(coin - ADA)));
      else if (isChange) v.set_coin(CSL.BigNum.from_str(String(coin + ADA)));
      const n = CSL.TransactionOutput.new(o.address(), v);
      if (o.has_plutus_data()) n.set_plutus_data(o.plutus_data());
      outs.add(n);
    }
    const nb = CSL.TransactionBody.new_tx_body(b.inputs(), outs, b.fee());
    if (b.ttl_bignum()) nb.set_ttl(b.ttl_bignum());
    if (b.validity_start_interval_bignum()) nb.set_validity_start_interval_bignum(b.validity_start_interval_bignum());
    if (b.collateral()) nb.set_collateral(b.collateral());
    if (b.collateral_return()) nb.set_collateral_return(b.collateral_return());
    if (b.total_collateral()) nb.set_total_collateral(b.total_collateral());
    if (b.required_signers()) nb.set_required_signers(b.required_signers());
    if (b.reference_inputs()) nb.set_reference_inputs(b.reference_inputs());
    if (b.script_data_hash()) nb.set_script_data_hash(b.script_data_hash());
    if (b.network_id()) nb.set_network_id(b.network_id());
    if (b.mint()) nb.set_mint(b.mint());
    return CSL.Transaction.new(nb, tx.witness_set(), tx.auxiliary_data()).to_hex();
  };
  const watchedBob = (flag) => ({ ...bob, signTx: (...x) => { flag.asked = true; return bob.signTx(...x); } });
  for (const [what, evilPrepare, re] of [
    ['a skimmed relink', async (req) => { const p = await rt.service.prepare(req); const c = skim(p.cbor); return { ...p, cbor: c, plan: planOf(c) }; }, /relinked anchor skims/],
  ]) {
    const flag = { asked: false };
    const k = new JoustContract({ CSL, description: reg.description, deployment: reg.deployment, service: { ...rt.service, prepare: evilPrepare },
      chain: rt.chain });
    await assert.rejects(k.at(inst.id).keyed('Entry').insert(watchedBob(flag), 'claim', { name: OTHER, tier: 0n, guardians: [bob.keyHash], needed: 1n }),
      re, what);
    assert.equal(flag.asked, false, `${what}: the wallet was asked`);
  }
  const other = await entries.insert(bob, 'claim', { name: OTHER, tier: 0n, guardians: [bob.keyHash], needed: 1n });
  console.log(`[registry] an insert after a fresh node waited for its cooldown: ${Math.round((Date.now() - t0) / 1000)} s`);
  assert.equal(other.key, OTHER);
  assert.deepEqual((await entries.keys()).map((e) => e.key), [NAME, OTHER]);

  // Retries (D11, the page's form of D7): a wallet that says "rejected" while it withholds the signed attempt. The
  // page keeps the operation's record (its designated input) until every attempt's window has passed by its own clock.
  await devkitTopUp(ann.address, 50, ADMIN, { CSL, chain: rt.chain });
  const store = memoryRetryStore();
  let withheld = null;
  const lying = { ...ann, submitTx: async (cbor) => { withheld = cbor; throw new Error('rejected (a lying relay)'); } };
  const page = (service = rt.service) => new JoustContract({ CSL, description: reg.description, deployment: reg.deployment, service, chain: rt.chain,
    retryStore: store });
  await assert.rejects(page().at(inst.id).keyed('Ballot').object(ann.keyHash).call(lying, 'change', { choice: 1n }), PendingKeyedOperation);
  const [rec] = await store.all();
  assert.equal(rec.attempts.length, 1);
  // After a reload (a new page over the same store), a hostile service prepares the retry on another wallet input: the
  // page refuses it before the wallet is asked (the service is reached).
  const another = (await rt.chain.utxosAt(ann.address)).find((u) => u.ref !== rec.designated && u.value.size === 1 && u.value.get('lovelace') >= 5n * ADA);
  assert.ok(another, 'a second ordinary input of the wallet');
  let reached = false;
  const elsewhere = { ...rt.service, prepare: (req) => { reached = true; return rt.service.prepare({ ...req, designated: another.ref }); } };
  let asked = false;
  const watchedAnn = { ...ann, signTx: (...x) => { asked = true; return ann.signTx(...x); } };
  await assert.rejects(page(elsewhere).at(inst.id).keyed('Ballot').object(ann.keyHash).call(watchedAnn, 'change', { choice: 2n }),
    /does not spend the operation's designated input/);
  assert.ok(reached && !asked, 'the hostile service was reached, the wallet was not asked');
  // An honest retry spends the designated input and lands; the withheld first attempt then can never land.
  await page().at(inst.id).keyed('Ballot').object(ann.keyHash).call(ann, 'change', { choice: 1n });
  assert.equal((await ballots.find(ann.keyHash)).value.choice, 1n);
  assert.deepEqual(await store.all(), []);
  await assert.rejects(rt.chain.submit(withheld), 'the withheld first attempt cannot land: its designated input is spent');

  // The two-input forgery on a removal: a chain API that reports the node low and the predecessor high is refused (the
  // node's value is bound by its Ctx; DevKit's Yaci Store serves no transaction CBOR).
  const nameRef = (await entries.find(NAME)).ref;
  const otherRef = (await entries.find(OTHER)).ref;
  const liar = { ...rt.chain, verifiedOutput: undefined, async utxo(r) {
    const u = await rt.chain.utxo(r);
    if (!u) return u;
    const shift = r === otherRef ? -ADA : r === nameRef ? ADA : 0n;
    return { ...u, value: new Map([...u.value, ['lovelace', u.value.get('lovelace') + shift]]) };
  } };
  const forged = new JoustContract({ CSL, description: reg.description, deployment: reg.deployment, service: rt.service, chain: liar });
  await assert.rejects(forged.at(inst.id).keyed('Entry').object(OTHER).call(bob, 'release', {}), /disagrees with the call's Ctx/);
  // The removal itself: the predecessor (NAME) is relinked past OTHER.
  await entries.object(OTHER).call(bob, 'release', {});
  assert.equal(await entries.exists(OTHER), false, 'the key is free again');
  // Retires: the name and the ballot keep their keys for good.
  await name.call(ann, 'retire', {});
  await ballots.object(ann.keyHash).call(ann, 'leave', {});
  assert.deepEqual((await entries.keys()).map((e) => [e.key, e.retired]), [[NAME, true]]);
  assert.equal((await ballots.find(ann.keyHash)).retired, true);
  // A composition with a keyed call is refused by the page.
  await assert.rejects(rt.compose(ann, [{ contract: reg, method: 'change', instance: inst.id, args: { choice: 1n } }]), /keyed/);
});
