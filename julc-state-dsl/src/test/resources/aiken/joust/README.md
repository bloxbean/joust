A stand-in for the JOUST Aiken support library (`lib/joust/*.ak`, module `julc-state-aiken`, ADR-0026 D4), for
`JscV2AikenCompileTest` only: just the functions the M1 emitter calls (`AikenStd`), with the Java adapters' domains and
messages. Replace with the module's resources once `julc-state-aiken` (M1, PR 1) is merged, and delete this directory.
