import { deploymentRecords } from './deployment-records.js';
import { escape } from './transition-html.js';
import { writeRegular } from './write-regular.js';

const hash = /^[a-f0-9]{64}$/;
const policyId = /^[a-f0-9]{56}$/;

function transaction(text, template) {
  const tx = text.split('#')[0];
  const label = '<code>' + escape(text) + '</code>';
  if (!hash.test(tx) || typeof template !== 'string' || !template.includes('{tx}')) return label;
  try {
    const url = new URL(template.replaceAll('{tx}', tx));
    if (['https:', 'http:'].includes(url.protocol) && !url.username && !url.password) {
      return '<a rel="noreferrer" href="' + escape(url.href) + '">' + label + '</a>';
    }
  } catch { /* An invalid explorer URL leaves the reference as text. */ }
  return label;
}

export async function explore({ config, name, network, instance, fetchImpl }) {
  const { records, warnings } = deploymentRecords(config.out);
  const rows = records.filter(r => (!network || r.network === network)
    && (r.title === name || (!name.includes('.') && r.title.split('.').at(-1) === name)));
  const titles = [...new Set(rows.map(r => r.title))];
  if (!titles.length) throw new Error(['No recorded deployment for ' + name, ...warnings].join('\n'));
  if (titles.length > 1) throw new Error('Ambiguous contract. Choose ' + titles.join(' or '));
  let history = '';
  if (instance) {
    if (!network) throw new Error('Specify --network to read instance history');
    const policies = new Set(rows.map(r => r.policy).filter(p => policyId.test(p)));
    const unit = hash.test(instance) && policies.size === 1 ? [...policies][0] + instance : instance;
    if (!/^[a-f0-9]{120}$/.test(unit) || !policies.has(unit.slice(0, 56))) {
      throw new Error('Use a recorded policy ID followed by the 32-byte instance ID (120 hex characters)');
    }
    const net = config.networks[network];
    if (!net?.chain || (net.provider && net.provider !== 'blockfrost')) throw new Error('Instance history needs a Blockfrost-style chain API');
    const projectId = net.projectIdEnv ? process.env[net.projectIdEnv] : net.projectId;
    if (net.projectIdEnv && !projectId) throw new Error('Set ' + net.projectIdEnv + ' to read instance history');
    const { blockfrostProvider } = await import('@julclang/state-client');
    const provider = blockfrostProvider(net.chain, { projectId, fetchImpl });
    const txs = await provider.assetHistory(unit);
    if (!txs.every(t => typeof t === 'string' && hash.test(t))) throw new Error('Invalid transaction history');
    history = '<section><h2>Instance history · ' + escape(network) + '</h2><code>' + unit + '</code>'
      + (txs.length ? '<p>Transactions moving this token, oldest first</p><ol>'
        + txs.map(t => '<li>' + transaction(t, net.explorer) + '</li>').join('') + '</ol>'
        : '<p>No transactions returned by this indexer.</p>') + '</section>';
  }
  const cards = rows.map(r => {
    const refs = r.references.map(ref => transaction(ref, config.networks[r.network]?.explorer));
    const field = (title, value) => value ? '<dt>' + title + '</dt><dd><code>' + escape(value) + '</code></dd>' : '';
    return '<section><h2>' + escape(r.network) + ' <span>' + r.state + '</span></h2><dl>'
      + field('Policy', r.policy ?? 'unknown') + field('Address', r.address)
      + field('Script digest before parameters', r.scriptDigest)
      + field('Superseded at', r.supersededAt) + field('Reason', r.reason)
      + (refs.length ? '<dt>Reference scripts</dt><dd>' + refs.join('<br>') + '</dd>' : '') + '</dl></section>';
  });
  return `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
<title>${escape(titles[0])} · JOUST deployments</title>
<style>
body{background:#eef1f8;color:#101d39;font:16px/1.55 system-ui,sans-serif;margin:0;overflow-wrap:anywhere}
main{max-width:860px;padding:32px 20px;margin:auto}h1,h2{margin:0 0 12px}h2{font-size:20px}
section{background:white;border:1px solid #d7e0ed;border-radius:14px;padding:20px;margin:16px 0}
header,a,dt{color:#086575;font-weight:600}header,span{font-size:13px;letter-spacing:.08em}
span{background:#e1f4f7;padding:4px 10px;border-radius:16px}dd{margin:0 0 10px}li{padding:4px}
</style></head><body><main><header>JOUST / DEPLOYMENTS</header><h1>${escape(titles[0])}</h1>
<p>Local deployment records. Superseded scripts may still hold live instances.</p>
${warnings.map(w => '<p>Warning · ' + escape(w) + '</p>').join('')}
${history}${cards.join('\n')}</main></body></html>\n`;
}

export async function exploreCommand(args, config) {
  const [name, ...flags] = args;
  const options = {};
  for (let i = 0; i < flags.length; i += 2) {
    const key = flags[i].slice(2), value = flags[i + 1];
    if (!flags[i].startsWith('--') || !['output', 'network', 'instance'].includes(key)
      || !value || value.startsWith('-') || options[key]) throw new Error('Check options with joust explore --help');
    options[key] = value;
  }
  if (!name || name.startsWith('-') || !/\.html?$/i.test(options.output)) throw new Error('Expected a contract and --output <file.html>');
  const page = await explore({ name, config, ...options });
  const problem = writeRegular(options.output, page);
  if (problem) throw new Error(options.output + ' ' + problem);
  console.log('Wrote deployment history to ' + options.output);
  return 0;
}
