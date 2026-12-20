//// Test fixture: Dex's types module (the pool and the result records).

use joust/funds.{Send}
use joust/payout.{Payout}
use joust/value.{Value}

pub type State {
  admin: ByteArray,
  token_policy: ByteArray,
  token_name: ByteArray,
  lp_name: ByteArray,
  lp_supply: Int,
}

pub type Moved {
  state: State,
  payouts: List<Payout>,
  sends: List<Send>,
  mint: Value,
  accepted: Value,
}

pub type Closed {
  payouts: List<Payout>,
  sends: List<Send>,
}
