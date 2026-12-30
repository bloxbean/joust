//// GENERATED from StakedQueue.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StakedQueue's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// StakedQueue.jsc:8:1 The state.
pub type State {
  admin: ByteArray,
  count: Int,
}

/// StakedQueue.jsc:9:3 The params (ADR-0009 D1).
pub type Config {
  council: List<ByteArray>,
  quorum: Int,
  pool: ByteArray,
  payee: ByteArray,
}
