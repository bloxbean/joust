//// GENERATED from Ferry.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Ferry's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// Ferry.jsc:15:1 The state.
pub type State {
  keeper: ByteArray,
  min_level: Int,
  arrivals: Int,
}

/// Ferry.jsc:18:9
pub type Pass {
  owner: ByteArray,
  level: Int,
}
