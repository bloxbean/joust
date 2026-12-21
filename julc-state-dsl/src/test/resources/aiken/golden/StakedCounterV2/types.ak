//// GENERATED from StakedCounterV2.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StakedCounterV2's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// StakedCounterV2.jsc:10:1 The state.
pub type State {
  admin: ByteArray,
  count: Int,
  step: Int,
}

/// StakedCounterV2.jsc:11:3 The params (ADR-0009 D1).
pub type Config {
  previous: ByteArray,
  council: List<ByteArray>,
  quorum: Int,
  payee: ByteArray,
}

/// (generated) StakedCounterV1's state, as its datum holds it (import contract, ADR-0011 D2).
pub type StakedCounterV1_State {
  admin: ByteArray,
  successor: ByteArray,
  count: Int,
}
