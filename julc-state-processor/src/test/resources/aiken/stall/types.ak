//// Test fixture: Stall's types module.

use joust/funds.{Deposit, ForeignInstance}

pub type Config {
  pot: ForeignInstance,
  fee_bps: Int,
}

pub type State {
  owner: ByteArray,
  sales: Int,
}

pub type Sale {
  state: State,
  deposits: List<Deposit>,
}
