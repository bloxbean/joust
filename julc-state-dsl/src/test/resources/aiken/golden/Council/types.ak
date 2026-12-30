//// GENERATED from Council.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Council's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use cardano/address.{Credential}
use joust/payout.{Payout}

/// Council.jsc:7:1 The state.
pub type State {
  owner: ByteArray,
  keeper: Credential,
  members: List<ByteArray>,
  need: Int,
  spent: Int,
}

/// Council.jsc:11:9 The events (ADR-0009 D5): constructors in declaration order (their tags).
pub type Event {
  Spent { to: ByteArray, amount: Int }
  Joined { member: ByteArray }
  Stamped { from: Int }
  Closed
}

/// Council.jsc:8:3 The params (ADR-0009 D1).
pub type Config {
  board: List<ByteArray>,
  board_quorum: Int,
  auditor: Credential,
  cap: Int,
}

/// (generated) What an action with effects returns: the next state, then each kind of effect in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  payouts: List<Payout>,
  events: List<Event>,
}

/// (generated) What a destroy returns when a destroy of the contract sends, mints, emits or deposits: its effects (the Java lowering's Settled).
pub type Settled {
  payouts: List<Payout>,
  events: List<Event>,
}
