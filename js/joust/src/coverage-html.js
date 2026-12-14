import { label, summary } from './coverage.js';
import { escape } from './transition-html.js';

// Render only the declaration and numeric outcomes. No browser scripts or remote resources.
export function coverageHtml(contracts) {
  const total = summary(contracts);
  const sections = contracts.map(c => {
    const rows = c.calls.map(call => `<li class="${call.confirmed ? 'covered' : 'missing'}">
      <span>${call.confirmed ? 'Covered' : 'Missing'}</span>
      <div><code>${escape(call.signature)}</code><small>${escape(call.key)}</small></div>
      <div>${call.confirmed} confirmed · ${call.rejected} rejected</div>
    </li>`).join('\n');
    return `<section><h2>${escape(c.name)} <small>${label(summary([c]))}</small></h2>
      ${rows ? '<ul>' + rows + '</ul>' : 'No declared transitions.'}</section>`;
  });
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
<title>Transition coverage · JOUST</title>
<style>
body{background:#eef1f8;color:#101d39;font:16px/1.5 system-ui,sans-serif;margin:0;overflow-wrap:anywhere}
main{max-width:880px;padding:4vw 20px;margin:auto}
header{font-weight:700;letter-spacing:.14em;color:#086b7b;font-size:13px}
h1{margin:8px 0;font-size:clamp(24px,4vw,36px)}
progress{width:100%;accent-color:#086b7b}
section{background:white;border:1px solid #d7e0ed;border-radius:14px;padding:18px;margin:18px 0}
h2{font-size:19px;margin:0 0 12px}h2 small{margin-left:8px}
ul{list-style:none;margin:0;padding:0}
li{display:grid;grid-template-columns:6em 1fr auto;align-items:center;border-top:1px solid #e3e8f1;gap:12px;padding:12px 0;break-inside:avoid}
code{font-size:15px;font-weight:bold}li small{display:block}small,p,li div:last-child{font-size:14px;color:#495d7d}
span{font-weight:650;font-size:13px;border-radius:12px;padding:4px 10px;text-align:center}
.covered span{background:#dcf5ef;color:#096252}.missing span{color:#854300;background:#fff0d7}
@media(max-width:600px){li{grid-template-columns:6em 1fr}li div:last-child{grid-column:2}}
@media print{body{background:white}main{padding:0}}
</style></head>
<body><main><header>JOUST / OFFLINE TESTS</header>
<h1>Transition coverage · ${label(total)}</h1>
${total.total ? `<progress aria-label="Covered transitions" max="${total.total}" value="${total.covered}"></progress>` : ''}
<p>A transition needs one confirmed call. Rejected calls are shown separately.
Views and non-spending purposes are excluded.</p>
${sections.join('\n')}
</main></body></html>\n`;
}
