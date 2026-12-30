//// GENERATED from TallyV2.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// TallyV2's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// TallyV2.jsc:10:1 The state.
pub type State {
  admin: ByteArray,
  voters: List<ByteArray>,
  count: Int,
  bonus: Int,
  live: Bool,
}

/// TallyV2.jsc:11:3 The params (ADR-0009 D1).
pub type Config {
  previous: ByteArray,
  council: List<ByteArray>,
  needed: Int,
  until: Int,
}

/// (generated) TallyV1's state, as its datum holds it (import contract, ADR-0011 D2).
pub type TallyV1_State {
  admin: ByteArray,
  successor: ByteArray,
  voters: List<ByteArray>,
  needed: Int,
  tags: Pairs<ByteArray, Int>,
  note: Option<ByteArray>,
  live: Bool,
  mode: TallyV1_Mode,
}

/// (generated) TallyV1's type TallyV1.Mode: constructors in declaration order.
pub type TallyV1_Mode {
  TallyV1_Plain
  TallyV1_Weighted { factor: Int }
}
