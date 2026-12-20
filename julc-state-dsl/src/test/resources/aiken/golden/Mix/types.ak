//// GENERATED from Mix.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Mix's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// Mix.jsc:10:1 The state.
pub type State {
  master: ByteArray,
  is_open: Bool,
  arrivals: Int,
}

/// Mix.jsc:14:9
pub type Hero {
  owner: ByteArray,
  level: Int,
}

/// Mix.jsc:15:9
pub type Seat {
  holder: ByteArray,
  code: ByteArray,
  note: ByteArray,
}

/// Mix.jsc:11:3 The params (ADR-0009 D1).
pub type Config {
  council: List<ByteArray>,
  quorum: Int,
  pool: ByteArray,
}
