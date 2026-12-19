//// GENERATED from StdMath.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StdMath's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// StdMath.jsc:9:1 The state.
pub type State {
  owner: ByteArray,
  n: Int,
  r: Int,
  o: Option<Int>,
  xs: List<Int>,
  since: Int,
  up_to: Int,
}
