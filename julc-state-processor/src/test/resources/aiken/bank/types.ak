//// Test fixture: Bank's types module (the state, the owned account, the withdrawal's result).

use joust/payout.{Payout}

pub type State {
  admin: ByteArray,
  paused: Bool,
  withdraw_limit: Int,
}

pub type Account {
  owner: ByteArray,
  balance: Int,
}

pub type Withdrawal {
  state: Account,
  payouts: List<Payout>,
}
