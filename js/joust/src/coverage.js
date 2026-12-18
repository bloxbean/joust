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

export const format = 'joust-transition-coverage-v1';

// Reconstruct counts against the current declaration. Never import labels, percentages or
// calls from the report. The Playground can select one contract out of a multi-contract run.
export function readCoverage(report, expected) {
  const invalid = () => { throw new Error('Invalid coverage or different build for ' + expected.name); };
  if (report?.format !== format || !Array.isArray(report.contracts)) invalid();
  const matches = report.contracts.filter(c => c?.name === expected.name);
  const [source] = matches;
  if (matches.length !== 1 || source.scriptDigest !== expected.scriptDigest ||
      !Array.isArray(source.calls) || source.calls.length !== expected.calls.length) invalid();
  const rows = new Map(source.calls.map(call => [call?.key, call]));
  const calls = expected.calls.map(call => {
    const row = rows.get(call.key);
    if (row?.signature !== call.signature) invalid();
    const merged = { ...call };
    for (const field of ['confirmed', 'rejected']) {
      if (!Number.isSafeInteger(row[field]) || row[field] < 0 || !Number.isSafeInteger(call[field] + row[field])) invalid();
      merged[field] += row[field];
    }
    return merged;
  });
  return { ...expected, calls };
}
