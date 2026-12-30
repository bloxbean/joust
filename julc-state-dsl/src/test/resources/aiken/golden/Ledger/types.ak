//// GENERATED from Ledger.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Ledger's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/bigmap.{MerkleMap}

/// Ledger.jsc:15:1 The state.
pub type State {
  admin: ByteArray,
  phase: Phase,
  limits: Pairs<ByteArray, Int>,
  balances: MerkleMap,
  supply: Int,
}

/// Ledger.jsc:9:1 Constructors in declaration order (their tags).
pub type Phase {
  Open
  Paused { reason: ByteArray }
  Closed { day: Int, by: ByteArray }
}
