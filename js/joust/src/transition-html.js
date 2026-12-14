// A portable document from the declaration alone. No scripts, URLs to external assets,
// project paths, runtime configuration, instance data, identities or session history.
import { lifecycle, diagram } from './transitions.js';

export function selectGraph(descriptions, name) {
  const matches = descriptions.map(lifecycle).filter(g => g.name === name || (!name.includes('.') && g.name.split('.').at(-1) === name));
  if (!matches.length) throw new Error('No contract named ' + name);
  if (matches.length !== 1) throw new Error('Ambiguous contract ' + name + '. Choose ' + matches.map(g => g.name).sort().join(' or '));
  return matches[0];
}

export const escape = value => String(value).replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;');

// diagram supplies fixed tags and attributes. Only a text element receives a raw string child.
function svg(tag, attrs, ...children) {
  const properties = Object.entries(attrs).map(([k, v]) => ` ${k}="${escape(v)}"`).join('');
  return `<${tag}${properties}>${tag === 'text' ? escape(children[0]) : children.join('')}</${tag}>`;
}

export function transitionHtml(graph) {
  const list = fields => '<dl>' + fields.map(([label, value]) =>
    `<dt>${escape(label)}</dt><dd>${escape(value)}</dd>`).join('') + '</dl>';
  const state = graph.state?.length ? `<section id="state" tabindex="-1"><h2>State fields</h2>
    ${graph.state.map(t => `<h3>${escape(t.name)}</h3>${list(t.fields)}`).join('')}<a class="top" href="#diagram">Back to diagram ↑</a></section>` : '';
  const navigation = graph.groups.map(g => `<a href="#transition-${g.id}">${escape(g.title)} (${g.calls.length})</a>`);
  if (state) navigation.unshift('<a href="#state">State fields</a>');
  const groups = graph.groups.map(g => `
<section id="transition-${g.id}" tabindex="-1">
  <h2>${escape(g.title)}</h2>
  ${g.calls.map(c => `<details><summary><code>${escape(c.signature)}</code>
    <span>${escape(c.kind)}</span>${c.notes ? `<small>${escape(c.notes)}</small>` : ''}</summary>
    ${list(c.details ?? [])}</details>`).join('\n  ')}
  <a class="top" href="#diagram">Back to diagram ↑</a>
</section>`).join('\n');
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
<title>${escape(graph.name)} · JOUST transitions</title>
<style>
*{box-sizing:border-box}
body{background:#eef1f8;color:#101d39;font:16px/1.5 system-ui,sans-serif;margin:0;overflow-wrap:anywhere}
main{max-width:840px;padding:4vw 20px;margin:auto}
header{font-weight:700;letter-spacing:.14em;color:#086b7b;font-size:13px}
h1{margin:.25em 0 .65em;font-size:clamp(24px,4vw,36px)}
figure,section{background:#fff;border:1px solid #d7e0ed;border-radius:14px;padding:18px;margin:0 0 16px;break-inside:avoid}
svg{color:#086b7b;width:100%;max-width:650px;display:block;margin:auto}
a{color:#086b7b;font-weight:600}a text{text-decoration:underline}
figcaption,footer,small{font-size:14px;color:#495d7d}
figcaption{margin:12px 0 0}
h2{font-size:17px;margin:0 0 10px}
section:target,figure:target{outline:2px solid #086b7b}
nav{display:flex;flex-wrap:wrap;gap:8px 18px;margin:14px 0 22px}
nav,.top{font-size:14px}
details{border-top:1px solid #e3e8f1}
summary{cursor:pointer;padding:12px 0}
summary:focus-visible,a:focus-visible{outline:3px solid #086b7b;outline-offset:3px}
dl{display:grid;grid-template-columns:minmax(90px,30%) 1fr;gap:6px 14px;background:#f2f6fa;padding:14px;margin:0 0 14px}
dt{font-weight:600}dd{margin:0}h3{font:600 15px monospace}
code{font-size:15px;font-weight:bold}span{background:#e1f4f7;color:#086575;padding:3px 8px;font-size:12px;border-radius:12px}
small{margin-left:10px}
@media print{body{background:white}main{padding:0}}
</style></head>
<body><main><header>JOUST / TRANSITIONS</header>
<h1>${escape(graph.name)}</h1>
<figure id="diagram" tabindex="-1">${diagram(graph, svg)}<figcaption>Follow an arrow and expand an operation to see its declaration. A loop updates the same instance.
The diagram shows declared calls. Availability and results depend on inputs and ledger state.</figcaption></figure>
<nav aria-label="Contract sections">${navigation.join(' ')}</nav>
${state}
${groups || '<p>No declared operations.</p>'}
<footer>Static contract description. Run <code>joust playground</code> in the project to try a call.</footer>
</main></body></html>\n`;
}
