import { lstatSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';

/** The top-level regular files of a build's output directory, name -> bytes (a snapshot: issue #248). */
export function snapshotOutputs(dir) {
  const files = new Map();
  for (const name of readdirSync(dir).sort()) {
    const st = lstatSync(join(dir, name));
    if (st.isFile()) files.set(name, readFileSync(join(dir, name)));
  }
  return files;
}
