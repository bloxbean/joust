//// GENERATED from Tips.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Tips's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/funds.{Send}
use joust/payout.{Payout}
use joust/value.{Value}

/// Tips.jsc:12:1 The state.
pub type State {
  owner: ByteArray,
  credits: Pairs<ByteArray, Int>,
  taken: Value,
  last: Option<Last>,
}

/// Tips.jsc:9:1
pub type Note {
  to: ByteArray,
  tag: ByteArray,
}

/// Tips.jsc:10:1
pub type Last {
  by: ByteArray,
  value: Value,
}

/// (generated) A deposit a receiving action reads: its value and its memo, decoded (ADR-0011 D3).
pub type Deposit_Note {
  value: Value,
  memo: Note,
}

/// (generated) What an action that pays returns: the next state and its payouts in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  payouts: List<Payout>,
}

/// (generated) What a destroy returns when a destroy of the contract sends, mints, emits or deposits: its effects (the Java lowering's Settled).
pub type Settled {
  payouts: List<Payout>,
  sends: List<Send>,
}
