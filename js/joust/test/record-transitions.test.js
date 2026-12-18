import { test } from 'node:test';
import assert from 'node:assert/strict';
import { recordTransitions } from '../src/test/record-transitions.js';

const call = { contract: 'app.Counter', kind: 'action', method: 'increment', args: { private: 'value' } };

test('only applied transactions cover calls, including each participant in a composition', async () => {
  const events = [];
  const recorder = recordTransitions([{ description: JSON.stringify({ preamble: { title: call.contract } }), script: '00' }],
    event => events.push(event), cbor => cbor);
  const service = { async prepare(r) { if (r.error) throw r.error; return { cbor: r.id }; } };
  recorder.observe(service);
  await service.prepare({ ...call, id: 'declined' });
  await service.prepare({ calls: [call, { ...call, method: 'reset' }], id: 'one' });
  assert.deepEqual(events, []);
  recorder.settle('unrelated', 'confirmed');
  recorder.settle('one', 'confirmed');
  recorder.settle('one', 'confirmed');
  await service.prepare({ ...call, id: 'two' });
  recorder.settle('two', 'rejected');
  const error = new Error('private');
  await assert.rejects(service.prepare({ ...call, error }), e => e === error);
  await assert.rejects(service.prepare({ ...call, error: { retryAtSlot: 9 } }));
  assert.deepEqual(events.map(e => [e.key, e.outcome]), [
    ['action:increment', 'confirmed'], ['action:reset', 'confirmed'],
    ['action:increment', 'rejected'], ['action:increment', 'rejected'],
  ]);
  assert.match(events[0].scriptDigest, /^[a-f0-9]{64}$/);
  assert.equal(events[0].contract, 'app.Counter');
  assert.doesNotMatch(JSON.stringify(events), /private|declined/);
});
