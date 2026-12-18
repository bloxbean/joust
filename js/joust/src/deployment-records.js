import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { deploymentsShape } from './deploy.js';

// Share the same selection and diagnostics between abi diff and the explorer.
// Export only public script metadata, even if a record contains extra fields.
export function deploymentRecords(out) {
  const records = [], warnings = [];
  if (!existsSync(out)) return { records, warnings };
  for (const entry of readdirSync(out, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) {
    const file = entry.name;
    const match = /^deployments\.(.+)\.json$/.exec(file);
    if (!match || /\.(?:unreadable|unmerged)-\d+\.json$/.test(file)) continue;
    const network = match[1];
    try {
      if (!entry.isFile()) throw new Error('expected a regular deployments file');
      let data;
      try { data = JSON.parse(readFileSync(join(out, file), 'utf8')); }
      catch { throw new Error('cannot read deployment JSON'); }
      const problem = deploymentsShape(data);
      if (problem || (!data.contracts && !data.superseded)) throw new Error(problem ?? 'missing deployments');
      if (data.network !== undefined && data.network !== network) throw new Error('network does not match file name');
      function add(title, state, item) {
        if (typeof title !== 'string' || !title) {
          warnings.push(file + ': missing contract title');
          return;
        }
        const string = key => typeof item[key] === 'string' ? item[key] : null;
        const references = Array.isArray(item.referenceScripts) ? item.referenceScripts.filter(x => typeof x === 'string') : [];
        const hasDigest = Object.hasOwn(item, 'scriptDigest');
        const scriptDigest = string('scriptDigest');
        if (hasDigest && !/^sha256:[0-9a-f]{64}$/.test(scriptDigest)) warnings.push(file + ': invalid script digest for ' + title);
        records.push({ file, network, title, state, policy: string('policy'), address: string('address'),
          scriptDigest, hasDigest, parameterized: Object.hasOwn(item, 'params'), references,
          supersededAt: string('supersededAt'), reason: string('reason') });
      }
      for (const [title, item] of Object.entries(data.contracts ?? {})) add(title, 'current', item);
      for (const item of data.superseded ?? []) add(item.title, 'superseded', item);
    } catch (error) {
      warnings.push(file + ': ' + error.message);
    }
  }
  return { records, warnings };
}
