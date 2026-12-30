//// GENERATED from Wards.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Wards's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use cardano/address.{Address, Credential}
use joust/funds.{Send}
use joust/payout.{Payout}
use joust/value.{Value}

/// Wards.jsc:13:1 The state.
pub type State {
  owner: ByteArray,
  beneficiary: Address,
  guard: Credential,
}

/// Wards.jsc:11:1
pub type Share {
  to: Address,
  weight: Int,
}

/// (generated) What an action with effects returns: the next state, then each kind of effect in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  payouts: List<Payout>,
  sends: List<Send>,
}

/// (generated) What an action that takes native assets returns: the next state, what it accepted, its other effects (the Java lowering's Received).
pub type Received {
  state: State,
  accepted: Value,
}

/// (generated) What a destroy returns when a destroy of the contract sends, mints, emits or deposits: its effects (the Java lowering's Settled).
pub type Settled {
  payouts: List<Payout>,
  sends: List<Send>,
}
