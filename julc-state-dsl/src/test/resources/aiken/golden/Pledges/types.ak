//// GENERATED from Pledges.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Pledges's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// Pledges.jsc:15:1 The state.
pub type State {
  owner: ByteArray,
  goal: Int,
  deadline: Int,
  raised: Int,
  shares: List<Share>,
  tag: ByteArray,
  last_backer: Option<ByteArray>,
}

/// Pledges.jsc:8:1
pub type Share {
  to: ByteArray,
  bps: Int,
}
