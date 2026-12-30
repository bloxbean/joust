//// GENERATED from Dex.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Dex's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/funds.{Send}
use joust/payout.{Payout}
use joust/value.{Value}

/// Dex.jsc:11:1 The state.
pub type State {
  admin: ByteArray,
  token_policy: ByteArray,
  token_name: ByteArray,
  lp_name: ByteArray,
  lp_supply: Int,
}

/// (generated) What an action that takes native assets returns: the next state, what it accepted, its other effects (the Java lowering's Received).
pub type Received {
  state: State,
  payouts: List<Payout>,
  sends: List<Send>,
  mint: Value,
  accepted: Value,
}

/// (generated) What a destroy returns when a destroy of the contract sends, mints, emits or deposits: its effects (the Java lowering's Settled).
pub type Settled {
  payouts: List<Payout>,
  sends: List<Send>,
}
