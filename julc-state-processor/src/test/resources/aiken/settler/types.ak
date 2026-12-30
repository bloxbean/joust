//// Test fixture: Settler's types module (with the previous version's state).

pub type State {
  admin: ByteArray,
  count: Int,
}

pub type Config {
  previous: ByteArray,
  council: List<ByteArray>,
  needed: Int,
}

/// Drifter's state, as Drifter declares it.
pub type Drifter_State {
  admin: ByteArray,
  successor: ByteArray,
  count: Int,
}
