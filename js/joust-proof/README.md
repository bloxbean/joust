# @julclang/joust-proof

Optional JVM source verification runner and JavaScript replay interpreter for
[`@julclang/joust`](https://www.npmjs.com/package/@julclang/joust). Install both
packages at the same version. Put JDK 25 and Z3 on PATH and run `npx joust verify`.
No JDK or solver is bundled. The CLI checks the runtime digest before launching Java.

See the [verification guide](https://github.com/bloxbean/joust/blob/main/docs/reference/verification.md)
for examples, assumptions and limitations. This preview checks source properties only.
