import assert from 'node:assert/strict';
import type { Cip30Api, JoustOptions } from '@julclang/state-client';
import type { Counter as JavaCounter } from './build/java/Counter.js';
import type { Counter as JscCounter } from './build/jsc/Counter.js';

export async function exercise(Counter: typeof JavaCounter | typeof JscCounter, options: JoustOptions,
                               owner: Cip30Api, visitor: Cip30Api) {
  const counter = new Counter(options);
  const { instance } = await counter.deploy(owner, {});
  assert.equal((await instance.state())?.count, 0n);

  // Anyone can increment. A rejected call must leave the count unchanged.
  await instance.increment(visitor, { by: 5n });
  await instance.increment(owner, { by: 2n });
  assert.equal((await instance.state())?.count, 7n);
  await assert.rejects(instance.increment(visitor, { by: 0n }), /increment must be positive/);
  await assert.rejects(instance.reset(visitor), /must be called by the key in 'owner'/);
  await assert.rejects(instance.close(visitor), /must be called by the key in 'owner'/);
  assert.equal((await instance.state())?.count, 7n);

  await instance.reset(owner);
  assert.equal((await instance.state())?.count, 0n);
  await instance.close(owner);
  assert.equal(await instance.state(), null);
}
