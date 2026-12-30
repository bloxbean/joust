//// GENERATED from Points.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Points's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/bigmap.{MerkleMap}

/// Points.jsc:5:1 The state.
pub type State {
  admin: ByteArray,
  supply: Int,
  points: MerkleMap,
}
