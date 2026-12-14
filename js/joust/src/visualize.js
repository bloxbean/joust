import { selectGraph, transitionHtml } from './transition-html.js';
import { writeRegular } from './write-regular.js';

async function descriptions(config) {
  const { compile, diagnosticLine } = await import('./build.js');
  const result = await compile({ src: config.contracts, out: config.out });
  if (!result.ok) throw new Error(['Compilation failed', ...result.diagnostics.map(diagnosticLine)].join('\n'));
  return result.contracts.map(c => JSON.parse(c.descriptionJson));
}

export async function visualize({ name, output, config }) {
  const graph = selectGraph(await descriptions(config), name);
  const problem = writeRegular(output, transitionHtml(graph));
  if (problem) throw new Error(output + ' ' + problem);
  console.log(`Wrote ${graph.name} transitions to ${output}`);
}
