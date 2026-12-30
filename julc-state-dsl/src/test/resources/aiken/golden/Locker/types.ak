//// GENERATED from Locker.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Locker's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/bigmap.{MerkleMap}
use joust/funds.{Send}
use joust/value.{Value}

/// Locker.jsc:7:1 The state.
pub type State {
  admin: ByteArray,
  token_policy: ByteArray,
  token_name: ByteArray,
  total: Int,
  balances: MerkleMap,
}

/// (generated) What an action with effects returns: the next state, then each kind of effect in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  sends: List<Send>,
}

/// (generated) What an action that takes native assets returns: the next state, what it accepted, its other effects (the Java lowering's Received).
pub type Received {
  state: State,
  accepted: Value,
}
