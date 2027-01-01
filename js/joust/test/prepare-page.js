// Browser fixture for prepare-server-devkit.test.js. The independent static site pins both the client and deployment.
import { blockfrostChain, httpService, VerificationError } from '@julclang/state-client';
import { devWallet } from '@julclang/state-client/devwallet';
import { engineWorker } from '@julclang/joust-runtime/page';
import { generateMnemonic } from '@scure/bip39';
import { wordlist } from '@scure/bip39/wordlists/english';
import { Counter } from '../build/joust/Counter.js';
import net from 'virtual:joust/network';

window.exercise = async url => {
  const chain = blockfrostChain(new URL(net.chain, location.href).href);
  const service = url ? httpService(url) : engineWorker(
    new Worker(new URL('./engine.worker.js', import.meta.url), { type: 'module' }), net);
  const result = { signatures: 0, counts: [], reviews: [] };
  const wallet = devWallet({ chain, mnemonic: generateMnemonic(wordlist), confirm: () => ++result.signatures });
  await window.topup(wallet.address);
  const deployment = net.deployments['app.Counter'];
  const counter = new Counter({ chain, service, deployment, onReview: ({ call, report }) => {
    result.reviews.push([call.meta.name, String(call.args.by ?? ''), report.next?.count?.toString() ?? null]);
  } });
  const { instance } = await counter.deploy(wallet);
  result.counts.push(Number((await instance.state()).count));
  await instance.increment(wallet, { by: 1n });
  result.counts.push(Number((await instance.state()).count));
  try { await instance.increment(wallet, { by: 0n }); }
  catch (e) { result.refusal = e.message; }
  if (url) {
    const altered = new Counter({ chain, deployment, service: {
      prepare: async call => window.alterPayout(await service.prepare(call), wallet.address),
    } });
    let refused = false;
    try { await altered.at(instance.id).close(wallet); }
    catch (error) {
      if (!(error instanceof VerificationError)) throw error;
      refused = true;
    }
    if (!refused || result.signatures !== 2) throw Error('Altered payout reached the wallet');
  }
  await instance.close(wallet);
  result.counts.push(await instance.read());
  return result;
};
