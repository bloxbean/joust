// The denominator comes from the declaration, including untouched contracts. Only state-changing
// operations participate. View calls and non-spending purposes have no lifecycle edge.
export function contractCoverage(graph, scriptDigest) {
  const calls = graph.groups.filter(g => ['create', 'update', 'close', 'object'].includes(g.id))
    .flatMap(g => g.calls.map(({ key, signature }) => ({ key, signature, confirmed: 0, rejected: 0 })));
  return { name: graph.name, scriptDigest, calls };
}

export function countEvent(contract, event) {
  if (event.contract !== contract.name || event.scriptDigest !== contract.scriptDigest) return;
  const call = contract.calls.find(c => c.key === event.key);
  if (call && ['confirmed', 'rejected'].includes(event.outcome)) call[event.outcome]++;
}

export function summary(contracts) {
  const calls = contracts.flatMap(c => c.calls);
  return { covered: calls.filter(c => c.confirmed > 0).length, total: calls.length };
}

export function label({ covered, total }) {
  const percent = total ? Number((100 * covered / total).toFixed(2)) + '%' : 'n/a';
  return covered + '/' + total + ' (' + percent + ')';
}
