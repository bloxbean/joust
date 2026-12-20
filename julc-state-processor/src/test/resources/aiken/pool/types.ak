//// Test fixture: Pool's types module.

use joust/payout.{Payout}

pub type State {
  admin: ByteArray,
  donated: Int,
  sold: Int,
  price: Int,
  step: Int,
}

pub type Sale {
  state: State,
  payouts: List<Payout>,
}
