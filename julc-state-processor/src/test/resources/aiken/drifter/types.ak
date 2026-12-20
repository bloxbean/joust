//// Test fixture: Drifter's types module.

pub type State {
  admin: ByteArray,
  successor: ByteArray,
  count: Int,
}

pub type Config {
  payee: ByteArray,
  council: List<ByteArray>,
  needed: Int,
}
