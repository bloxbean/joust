// @julclang/joust-aiken (ADR-0026 D11, r24): the Node-only toolchain engine of JOUST's Aiken backend. `joust build`
// (@julclang/joust) loads it for a project with "onchain": "aiken", from the project's own dependencies, at its own
// version; this module only says where the engine is. The engine runs no process: the build runs the pinned compiler
// (@aiken-lang/aiken@1.1.23, or aiken on PATH) between the engine's two phases. Not for pages: no Aiken compiler runs in a
// browser (Q5).
import { fileURLToPath } from 'node:url';

/** The directory holding joust-toolchain-aiken.js and its .wasm. */
export const engineDir = fileURLToPath(new URL('../engine/', import.meta.url));
