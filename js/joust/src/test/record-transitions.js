import { createHash } from 'node:crypto';

export const scriptDigest = script => createHash('sha256').update(script).digest('hex');

// Each offline ledger owns its pending preparations. A prepared body can still be declined or
// fail verification. Correlate by the actual body hash, including when calls are concurrent.
export function recordTransitions(contracts, emit, hashOf) {
  const scripts = new Map(contracts.map(c => [JSON.parse(c.description).preamble.title, scriptDigest(c.script)]));
  const pending = new Map();
  const publish = (calls, outcome) => {
    for (const call of calls) emit({ ...call, outcome });
  };
  return {
    observe(service) {
      const prepare = service.prepare.bind(service);
      service.prepare = async request => {
        const calls = (request.calls ?? [request]).filter(c => c.method && scripts.has(c.contract))
          .map(c => ({ contract: c.contract, scriptDigest: scripts.get(c.contract), key: c.kind + ':' + c.method }));
        let prepared;
        try {
          prepared = await prepare(request);
        } catch (error) {
          // A keyed call can ask the client to wait for a later slot and retry.
          if (error?.retryAtSlot == null) publish(calls, 'rejected');
          throw error;
        }
        if (calls.length) pending.set(hashOf(prepared.cbor), calls);
        return prepared;
      };
    },
    settle(hash, outcome) {
      const calls = pending.get(hash);
      if (!calls) return;
      pending.delete(hash);
      publish(calls, outcome);
    },
  };
}
