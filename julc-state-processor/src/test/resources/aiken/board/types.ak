//// Test fixture: Board's types module (the state, the params, the events and the result records).

use cardano/address.{Credential}
use joust/payout.{Payout}

pub type State {
  owner: ByteArray,
  keeper: Credential,
  members: List<ByteArray>,
  need: Int,
  spent: Int,
}

pub type Config {
  board: List<ByteArray>,
  board_quorum: Int,
  auditor: Credential,
  cap: Int,
}

pub type Event {
  Spent { to: ByteArray, amount: Int }
  Stamped { at: Int }
}

pub type Outcome {
  state: State,
  payouts: List<Payout>,
  events: List<Event>,
}

pub type Settled {
  payouts: List<Payout>,
  events: List<Event>,
}
