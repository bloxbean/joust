// The landing page's code, copied from the create-joust template (what `npm create joust@latest` writes), without the
// files' comments. Keep these in step with js/create-joust:
//   JSC        variants/jsc/contracts/app/Counter.jsc   (the default contract)
//   JSC_TEST   template/test/counter.test.js           (the offline test `npm test` runs; its header comment left out)
//   JAVA       template/contracts/app/Counter.java     (the same contract in Java; package, imports and Javadoc left out)
export const JSC = `jsc 1
package app

contract Counter(maxDatumBytes = 128) {
  state { count: Int, owner: Key }

  init() {
    return { count: 0, owner: caller }
  }

  action increment(by: Int) {
    require(by > 0, "increment must be positive")
    return { ...state, count: count + by }
  }

  action reset() only owner {
    return { ...state, count: 0 }
  }

  destroy close() only owner {
    pay(owner, balance)
  }

  view count(): Int = count
}`;

export const JSC_TEST = `import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { offline } from '@julclang/joust/test';
import { Counter } from '../build/joust/Counter.js';

const contracts = JSON.parse(readFileSync(new URL('../build/joust/contracts.json', import.meta.url), 'utf8'));

test('a counter: create, increment, refuse, reset, close (offline)', { timeout: 300_000 }, async () => {
  const net = await offline({ contracts });
  const owner = await net.wallet(100);
  const counter = new Counter(await net.options('app.Counter', owner));
  const { instance } = await counter.deploy(owner, {});
  await instance.increment(owner, { by: 5n });
  await instance.increment(owner, { by: 2n });
  assert.equal((await instance.state()).count, 7n);
  await assert.rejects(instance.increment(owner, { by: 0n }), /increment must be positive/);
  // Only the owner can reset or close it.
  const stranger = await net.wallet(10);
  await assert.rejects(instance.reset(stranger));
  await instance.reset(owner);
  assert.equal((await instance.state()).count, 0n);
  await assert.rejects(instance.close(stranger));
  await instance.close(owner);
  assert.equal(await instance.state(), null);
  // Every mutation of the offline attack suite (a subset of the JVM testkit's: a replaced datum, skimmed or added value,
  // a redirected state output, a dropped signer, ...) was refused by the validators.
  assert.ok(net.ledger.attacks().length > 0);
  assert.deepEqual(net.ledger.acceptedAttacks(), []);
});`;

export const JAVA = `@StateContract(maxDatumBytes = 128)
public class Counter {

    public record State(BigInteger count, byte[] owner) {}

    @Init
    public static State init(Ctx ctx) {
        return new State(BigInteger.ZERO, ctx.caller());
    }

    @Action
    public static State increment(State s, BigInteger by) {
        Require.that(by.compareTo(BigInteger.ZERO) > 0, "increment must be positive");
        return new State(s.count().add(by), s.owner());
    }

    @Action
    @OnlyOwner
    public static State reset(State s) {
        return new State(BigInteger.ZERO, s.owner());
    }

    @Destroy
    @OnlyOwner
    public static JulcList<Payout> close(State s, Ctx ctx) {
        return Payouts.of(s.owner(), ctx.balance());
    }

    @View
    public static BigInteger count(State s) {
        return s.count();
    }
}`;

// Get started: one block per path, each as it runs (the Aiken one from the next release on).
// unreleased: the Aiken backend (create-joust --onchain aiken); the newest release refuses --onchain.
export const START_NPM = `npm create joust@latest my-app
cd my-app && npm install
npm test     # offline: build, test
yaci-devkit up --enable-yaci-store
npm start    # deploy, run on DevKit`;

export const START_AIKEN = `npm create joust@latest my-app \\
  -- --onchain aiken
cd my-app && npm install
npm test     # built by Aiken
ls .joust/aiken/   # kept for audit`;

export const START_GRADLE = `brew install bloxbean/tap/joust
joust new my-app -l java  # or -l jsc
cd my-app
./gradlew build   # and the tests
./gradlew run     # on DevKit`;
