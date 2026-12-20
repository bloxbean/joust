//// GENERATED from Guild.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Guild's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// Guild.jsc:8:1 The state.
pub type State {
  master: ByteArray,
  is_open: Bool,
  arrivals: Int,
  min_level: Int,
}

/// Guild.jsc:11:9
pub type Hero {
  owner: ByteArray,
  level: Int,
}

/// Guild.jsc:12:9
pub type Item {
  owner: ByteArray,
  power: Int,
}
