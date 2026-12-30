//// GENERATED from Studio.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Studio's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// Studio.jsc:7:1 The state.
pub type State {
  host: ByteArray,
  is_open: Bool,
  fee: Int,
}

/// Studio.jsc:10:9
pub type Seat {
  holder: ByteArray,
  row: Int,
}

/// Studio.jsc:11:9
pub type Pass {
  holder: ByteArray,
  level: Int,
}
