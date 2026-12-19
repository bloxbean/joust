//// Test fixture: Timed's types module, as the Aiken emitter writes it.

use joust/payout.{Payout}

/// The state.
pub type State {
  total: Int,
  owner: ByteArray,
  start: Int,
  end: Int,
}

/// What an action that pays returns: the next state and its payouts.
pub type Outcome {
  state: State,
  payouts: List<Payout>,
}
