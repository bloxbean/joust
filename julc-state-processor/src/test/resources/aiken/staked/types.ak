//// Test fixture: Staked's types module (the state and the params).

pub type State {
  deposits: Int,
}

pub type Config {
  council: List<ByteArray>,
  quorum: Int,
  pool: ByteArray,
  payee: ByteArray,
  cap: Int,
}
