//// GENERATED from Escrow.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Escrow's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// Escrow.jsc:7:1 The state.
pub type State {
  buyer: ByteArray,
  seller: ByteArray,
  arbiter: ByteArray,
  amount: Int,
  deadline: Int,
}
