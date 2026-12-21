//// GENERATED from Safes.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Safes's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/bigmap.{MerkleMap}
use joust/funds.{Send}
use joust/payout.{Payout}
use joust/value.{Value}

/// Safes.jsc:7:1 The state.
pub type State {
  keeper: ByteArray,
  is_open: Bool,
}

/// Safes.jsc:10:9
pub type Safe {
  owner: ByteArray,
  token_policy: ByteArray,
  token_name: ByteArray,
  quantity: Int,
  notes: MerkleMap,
}

/// (generated) What a destroy returns when a destroy of the contract sends, mints, emits or deposits: its effects (the Java lowering's Settled).
pub type Settled {
  payouts: List<Payout>,
  sends: List<Send>,
}

/// (generated) What an owned init that accepts returns: the new object and what it accepted (the Java lowering's SafeCreated).
pub type SafeCreated {
  state: Safe,
  accepted: Value,
}
