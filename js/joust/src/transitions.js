// The declaration describes operations, not every reachable value of the datum. Only the root
// operations belong on the instance diagram. An owned object can disappear while its parent lives.
const groups = [
  ['create', 'Create instance', ['init', 'migrate']],
  ['update', 'Update instance', ['action']],
  ['close', 'Close instance', ['destroy']],
  ['object', 'Owned and keyed objects', ['ownedInit', 'ownedAction', 'ownedDestroy', 'keyedInit', 'keyedAction', 'keyedRemove', 'keyedRetire']],
  ['view', 'Read-only views', ['view']],
  ['intent', 'Batch-only intents', ['intent']],
  ['other', 'Other operations', []],
];

// Keep the shareable page limited to declaration fields. Descriptions also contain
// recipes and build metadata, which the document never needs.
function typeLabel(schema, depth = 0) {
  if (!schema || depth > 12) return;
  const nested = child => typeLabel(child, depth + 1) ?? 'Data';
  if (schema.$ref?.startsWith('#/definitions/')) return schema.$ref.slice(14);
  if (schema.dataType === 'list') return 'List<' + nested(schema.items) + '>';
  if (schema.dataType === 'map') return 'Map<' + nested(schema.keys) + ', ' + nested(schema.values) + '>';
  const alternatives = schema.anyOf?.map(item => item.title).join(',');
  if (alternatives === 'False,True') return 'Bool';
  if (alternatives === 'Some,None') return 'Optional<' + nested(schema.anyOf[0].fields?.[0]) + '>';
  if (schema.description === 'Any Plutus data.') return 'Data';
  return schema.dataType;
}

function operationDetails(m, kind, signedKey) {
  const fields = [];
  const add = (title, value) => { if (value) fields.push([title, value]); };
  const inputs = (m.args ?? []).map(arg => {
    const type = typeLabel(arg.schema);
    return arg.name + (type ? ' · ' + type : arg.type ? ' · ' + arg.type : '');
  });
  add('Arguments', inputs.join(', ') || 'None');
  const r = m.redeemer;
  if (r?.purpose && typeof r.constructor === 'string' && Number.isInteger(r.index)) {
    add('Redeemer', r.purpose + ' · ' + r.constructor + ' (index ' + r.index + ')');
  }
  if (m.ctx) add('Context', 'Uses the transaction context');
  if (m.takesAssets) add('Assets', 'Accepts native assets');
  for (const [key, label] of [['signedBy', 'Signed by'], ['authorizedBy', 'Authorized by'], ['validAfter', 'Valid after'], ['validBefore', 'Valid before']]) {
    const values = m.policies?.[key];
    if (Array.isArray(values)) add(label, values.filter(v => typeof v === 'string').join(', '));
  }
  if (signedKey) add('Signed key', signedKey);
  const quorum = m.policies?.quorum;
  if (quorum) {
    add('Quorum keys', quorum.keys);
    add('Quorum threshold', quorum.threshold);
  }
  if (kind === 'intent' && m.call) add('Intent', m.call.constructor + ' (index ' + m.call.index + ')');
  if (kind === 'view') add('Returns', typeLabel(m.returns));
  else {
    const results = ['state', 'payouts', 'sends', 'mint', 'accepted', 'events', 'deposits'];
    add('Declared outputs', results.filter(key => m.returns?.[key] === true).join(', '));
  }
  return fields;
}

function stateFields(description, schema) {
  const key = typeLabel(schema);
  const types = description.definitions?.[key]?.anyOf ?? [];
  return types.map(type => ({
    name: type.title ?? key,
    fields: (type.fields ?? []).map(field => [field.title, typeLabel(field) ?? 'data']),
  }));
}

export function lifecycle(description) {
  const x = description?.['x-joust'];
  if (!x?.contract) throw new Error('Expected a JOUST contract description');
  const rows = groups.map(([id, title]) => ({ id, title, calls: [] }));
  const add = (m, kind) => {
    const index = groups.findIndex(([, , kinds]) => kinds.includes(kind));
    const args = (m.args ?? []).map(a => a.type ? `${a.name}: ${a.type}` : a.name);
    const signedKey = kind === 'keyedInit' && x.keyed?.find(t => t.simple === m.keyed && t.signedKey)?.key;
    const notes = [
      signedKey && 'Signed key ' + signedKey,
      m.policies?.authorizedBy?.length && 'Authorized by ' + m.policies.authorizedBy.join(', '),
      m.policies?.signedBy?.length && 'Signed by ' + m.policies.signedBy.join(', '),
      m.policies?.quorum && 'Quorum', m.payable && 'Payable', m.returns?.payouts && 'Payouts',
      m.returns?.sends && 'Sends', m.returns?.events && 'Events', m.policies?.migrateTo && 'Migration',
    ].filter(Boolean).join(' · ');
    // Unrecognised kinds belong to the last group (other), never a guessed edge.
    rows.at(index).calls.push({ name: m.name, kind, key: kind + ':' + m.name, signature: m.name + '(' + args.join(', ') + ')', notes,
      details: operationDetails(m, kind, signedKey) });
  };
  for (const m of [...(x.creations ?? []), ...(x.actions ?? [])]) add(m, m.kind);
  for (const m of x.intents?.calls ?? []) if (m.only) add(m, 'intent');
  for (const m of x.views ?? []) add(m, 'view');
  for (const m of x.purposes ?? []) add(m, m.purpose);
  return { name: x.package ? x.package + '.' + x.contract : x.contract, groups: rows.filter(g => g.calls.length),
    state: stateFields(description, x.state) };
}

// Both the live DOM and the standalone document render the same small diagram. Keep arbitrary
// method names in the wrapping list underneath it, with the same group labels as the arrows.
export function diagram(graph, svg, selected = false) {
  const labels = new Map(graph.groups.map(g => [g.id, g.calls.map(c => c.name).join(' · ')]));
  const line = (d) => svg('path', { d, fill: 'none', stroke: 'currentColor', 'stroke-width': 2 });
  const text = (x, y, label) => svg('text', { x, y, 'text-anchor': 'middle', 'font-size': 14, fill: 'currentColor' }, label);
  const edge = (id, x, y, fallback, path) => {
    const names = labels.get(id);
    const label = names.length <= (id === 'update' ? 33 : 8) ? names : fallback;
    return svg('a', { href: '#transition-' + id, 'aria-label': fallback + ' · ' + names },
      line(path), text(x, y, label));
  };
  const node = (x, label, active) => [
    svg('rect', { x, y: 85, width: 116, height: 48, rx: 13, stroke: 'currentColor',
      'stroke-width': active ? 3 : 1, fill: 'currentColor', 'fill-opacity': active ? 0.18 : 0.04 }),
    text(x + 58, 114, label),
  ];
  const parts = [...node(202, selected ? 'Selected' : 'Active', selected)];
  if (labels.has('create')) parts.push(...node(4, 'No instance'),
    edge('create', 160, 94, 'Create', 'M120 109 H200 M192 102 L200 109 L192 116'));
  if (labels.has('update')) parts.push(edge('update', 260, 27, 'Update',
    'M231 85 V59 Q231 42 248 42 H272 Q289 42 289 59 V82 M282 74 L289 82 L296 74'));
  if (labels.has('close')) parts.push(...node(400, 'Closed'),
    edge('close', 358, 94, 'Close', 'M318 109 H398 M390 102 L398 109 L390 116'));
  return svg('svg', { viewBox: labels.has('update') ? '0 0 520 150' : '0 68 520 82', role: 'img',
    'aria-label': 'Instance lifecycle. ' + graph.groups.map(g => g.title).join(', ') }, ...parts);
}
