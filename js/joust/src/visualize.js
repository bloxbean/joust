import { selectGraph, transitionHtml } from './transition-html.js';
import { writeRegular } from './write-regular.js';

async function npmDescriptions(config) {
  const { compile, diagnosticLine } = await import('./build.js');
  const result = await compile({ src: config.contracts, out: config.out });
  if (!result.ok) throw new Error(['Compilation failed', ...result.diagnostics.map(diagnosticLine)].join('\n'));
  return result.contracts.map(c => JSON.parse(c.descriptionJson));
}

// Build through the same ABI and lock checks as the playground. No session or host is launched.
async function gradleDescriptions() {
  const { gradleSource } = await import('./playground/gradle.js');
  const snapshot = await gradleSource(process.cwd(), { built: false }).open();
  try {
    return snapshot.entries.map(c => JSON.parse(c.description));
  } finally {
    snapshot.dispose();
  }
}

export async function visualize({ name, output, config, gradle }) {
  const descriptions = await (gradle ? gradleDescriptions() : npmDescriptions(config));
  const graph = selectGraph(descriptions, name);
  const problem = writeRegular(output, transitionHtml(graph));
  if (problem) throw new Error(output + ' ' + problem);
  console.log(`Wrote ${graph.name} transitions to ${output}`);
}
