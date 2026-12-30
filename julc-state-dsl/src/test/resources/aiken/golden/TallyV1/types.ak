//// GENERATED from TallyV1.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// TallyV1's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// TallyV1.jsc:10:1 The state.
pub type State {
  admin: ByteArray,
  successor: ByteArray,
  voters: List<ByteArray>,
  needed: Int,
  tags: Pairs<ByteArray, Int>,
  note: Option<ByteArray>,
  live: Bool,
  mode: Mode,
}

/// TallyV1.jsc:8:1 Constructors in declaration order (their tags).
pub type Mode {
  Plain
  Weighted { factor: Int }
}
