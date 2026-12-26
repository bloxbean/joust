import { existsSync, lstatSync, readdirSync, readFileSync, realpathSync } from 'node:fs';
import { basename, dirname, join, resolve } from 'node:path';
import { portableName } from './artifacts.js';

/**
 * The key of an output directory in the dev servers' registry (dev.js DEV_SNAPSHOTS): its real path, so the dev server
 * and a Vite config that names the project by another path (a link, /var and /private/var on macOS) find one entry.
 * #254 C179: the same before and after the directory exists (a first build that failed creates none): the real path of
 * its nearest existing ancestor, with the missing components after it.
 */
export function outputKey(dir) {
  let at = resolve(dir);
  const missing = [];
  for (;;) {
    try {
      if (existsSync(at)) return join(realpathSync.native(at), ...missing.reverse());
    } catch {
      // Unreadable: treat as missing and go up.
    }
    const up = dirname(at);
    if (up === at) return resolve(dir);
    missing.push(basename(at));
    at = up;
  }
}

/** The top-level regular files of a build's output directory, name -> bytes (a snapshot: issue #248). */
export function snapshotOutputs(dir) {
  const files = new Map();
  for (const name of readdirSync(dir).sort()) {
    const st = lstatSync(join(dir, name));
    if (st.isFile()) files.set(name, readFileSync(join(dir, name)));
  }
  return files;
}

/**
 * #254 C172: the file of a snapshot ({@code files}: name -> bytes) that is the output {@code name}: by its exact name, else
 * by the one name the artifact writer would treat as the same (portableName: NFC, case). checkOutputs refuses two files
 * that are one name, so the match is unique; the checker and every reader (the dev server, the Vite plugin) use this.
 */
export function outputName(files, name) {
  if (files.has(name)) return name;
  const key = portableName(name);
  for (const n of files.keys()) if (portableName(n) === key) return n;
  return undefined;
}
