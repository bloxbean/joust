import test from 'node:test';
import assert from 'node:assert/strict';
import { phases } from './timing.mjs';

test('reports dry run and mutation phases separately, including an interrupted dry run', () => {
  const lines = [];
  let now = 1000;
  const timer = () => phases('test', line => lines.push(line), () => now);
  const run = timer();
  run.line('INFO DryRunExecutor Starting initial test run (tap test runner)');
  now += 1500;
  run.line('INFO DryRunExecutor Initial test run succeeded. Ran 9 tests');
  now += 3000;
  run.end();
  const failure = timer();
  failure.line('Starting initial test run (tap)');
  now += 2700;
  failure.end();
  assert.deepEqual(lines, ['- test initial test run took 1.5 s', '- test mutation and reporting took 3.0 s',
    '- test initial test run did not complete after 2.7 s']);
});
