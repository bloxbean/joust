//// GENERATED from StdBytes.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StdBytes's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// StdBytes.jsc:9:1 The state.
pub type State {
  owner: ByteArray,
  b: ByteArray,
  n: Int,
  r: Int,
  flag: Bool,
}
