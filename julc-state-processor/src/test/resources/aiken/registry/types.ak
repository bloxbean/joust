//// Test fixture: Registry's types module (the state, the keyed ballot and entry, the withdrawal's result).

use joust/payout.{Payout}

pub type State {
  admin: ByteArray,
  open: Bool,
}

pub type Ballot {
  voter: ByteArray,
  choice: Int,
}

pub type Entry {
  name: ByteArray,
  owner: ByteArray,
  stake: Int,
  tier: Int,
  guardians: List<ByteArray>,
  needed: Int,
}

pub type Withdrawal {
  state: Entry,
  payouts: List<Payout>,
}
