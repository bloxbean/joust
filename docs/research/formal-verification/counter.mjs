// Research example for the pinned Counter2 fixture only. See ../formal-verification-plan.md.
// Read the guard and count expressions from the IR. State the properties independently.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { load, fromHex } from '../../../js/jsc-interpreter/src/index.js';

const read = path => readFileSync(new URL('../../../' + path, import.meta.url), 'utf8');
const hash = text => createHash('sha256').update(text).digest('hex');
const text = read('js/jsc-interpreter/test/fixtures/Counter2.ir.json');
assert.equal(hash(text), '949580b0cfc21e94218db6a5731b2039a4b9fe8b1c40cb90812facebc3a4f919',
  'Fixture changed. Review all assumptions before reusing this experiment.');
const counter = load(text);
const ir = JSON.parse(text);
assert.equal(hash(read('examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Counter2.jsc')), ir.sourceSha256);
const method = name => ir.methods.find(m => m.name === name);
const inc = method('increment');
assert.deepEqual(ir.methods.filter(m => ['init', 'action'].includes(m.kind)).map(m => m.name),
  ['init', 'increment', 'reset']);
assert.deepEqual(method('reset').mods, [{ name: 'only', field: 'owner' }]);

// Only the integer projection. No key operations except the owner signature premise on reset.
function term(e) {
  if (e.node === 'Lit' && e.type === 'Int' && e.value === '0') return '0';
  if (e.node === 'StateField' && e.field === 'count') return 'count';
  if (e.node === 'LocalRef' && e.local === inc.params[0].id) return 'by';
  if ((e.node === 'Compare' && e.op === '>') || (e.node === 'Arith' && e.op === '+')) {
    return '(' + e.op + ' ' + term(e.left) + ' ' + term(e.right) + ')';
  }
  throw new Error('Unexpected expression ' + e.node);
}
const result = name => term(method(name).body.result.values[0]);
const guard = term(inc.body.stmts[0].cond);
const init = result('init'), add = result('increment'), reset = result('reset');
const start = '(>= count 0)';
const step = '(and ' + start + ' ' + guard + ')';
const authorized = '(and ' + start + ' ownerSigned)';

function query(label, conditions, expected, witness = false) {
  const input = [
    '(set-logic QF_LIA)', '(declare-const count Int)', '(declare-const by Int)',
    '(declare-const ownerSigned Bool)', ...conditions.map(c => '(assert ' + c + ')'),
    '(check-sat)', ...(witness ? ['(get-value (count))'] : []), ''
  ].join('\n');
  const answer = execFileSync('z3', ['-in'], { input, encoding: 'utf8', timeout: 5000 }).trim();
  assert.equal(answer.split('\n')[0], expected, label);
  console.log(label, answer);
  return answer;
}

query('init feasible', [], 'sat');
query('increment feasible', [step], 'sat');
query('reset feasible', [authorized], 'sat');
query('init breaks nonnegativity', ['(< ' + init + ' 0)'], 'unsat');
query('increment breaks nonnegativity', [step, '(< ' + add + ' 0)'], 'unsat');
query('reset breaks nonnegativity', [authorized, '(< ' + reset + ' 0)'], 'unsat');
query('increment fails strict growth', [guard, '(<= ' + add + ' count)'], 'unsat');
const model = query('reset decreases the count', [authorized, '(< ' + reset + ' count)'], 'sat', true);

// Reach the solver's positive count from init. Replay through full calls, including the modifier.
const n = BigInt(model.match(/\(count\s+(\d+)\)/)[1]);
const tx = { caller: fromHex('0a'.repeat(28)), received: 0n, balance: 0n, validFrom: 1000n, validTo: 2000n };
const initial = counter.call('init', null, [], tx).value;
const before = counter.call('increment', initial, [n], null).value;
const after = counter.call('reset', before, [], { ...tx, balance: 2_200_000n }).value;
assert.equal(initial.fields[0], 0n);
assert.equal(before.fields[0], n);
assert.equal(after.fields[0], 0n);
assert.ok(after.fields[0] < before.fields[0]);
console.log('JSC replay: init -> increment(' + n + ') -> owner reset, count 0 -> ' + n + ' -> 0');
