// Keep Stryker's own diagnostics on stderr. Only phase timings enter the job summary.
// Read the pinned core's lifecycle messages, so failed and timed-out initial runs also get a duration.
import { fileURLToPath } from 'node:url';
import { createInterface } from 'node:readline';

export function phases(set, log, time = () => performance.now()) {
  let initial, mutants;
  const elapsed = start => ((time() - start) / 1000).toFixed(1) + ' s';
  return {
    line(text) {
      if (initial === undefined && text.includes('Starting initial test run (')) initial = time();
      if (initial !== undefined && mutants === undefined && text.includes('Initial test run succeeded.')) {
        log('- ' + set + ' initial test run took ' + elapsed(initial));
        mutants = time();
      }
    },
    end() {
      if (mutants !== undefined) log('- ' + set + ' mutation and reporting took ' + elapsed(mutants));
      else if (initial !== undefined) log('- ' + set + ' initial test run did not complete after ' + elapsed(initial));
      else log('- ' + set + ' initial test timing unavailable');
    },
  };
}

if (fileURLToPath(import.meta.url) === process.argv[1]) {
  const timer = phases(process.argv[2], console.log);
  for await (const line of createInterface({ input: process.stdin })) {
    console.error(line);
    timer.line(line);
  }
  timer.end();
}
