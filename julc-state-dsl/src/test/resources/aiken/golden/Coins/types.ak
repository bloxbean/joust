//// GENERATED from Coins.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Coins's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use cardano/address.{Address}
use joust/funds.{Send}
use joust/payout.{Payout}
use joust/value.{Value}

/// Coins.jsc:10:1 The state.
pub type State {
  owner: ByteArray,
  beneficiary: Address,
  minted: Int,
  label: ByteArray,
}

/// (generated) What an action with effects returns: the next state, then each kind of effect in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  sends: List<Send>,
  mint: Value,
}

/// (generated) What an action that takes native assets returns: the next state, what it accepted, its other effects (the Java lowering's Received).
pub type Received {
  state: State,
  sends: List<Send>,
  mint: Value,
  accepted: Value,
}

/// (generated) What a destroy returns when a destroy of the contract sends, mints, emits or deposits: its effects (the Java lowering's Settled).
pub type Settled {
  payouts: List<Payout>,
  sends: List<Send>,
}
