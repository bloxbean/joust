//// Test fixture: Heir's types module (the state, the params, and the previous version's state).

pub type State {
  admin: ByteArray,
  count: Int,
  bonus: Int,
}

pub type Config {
  previous: ByteArray,
  council: List<ByteArray>,
  needed: Int,
}

/// Elder's state, as Elder declares it (an imported contract's type: `<Contract>_<Name>`).
pub type Elder_State {
  admin: ByteArray,
  successor: ByteArray,
  count: Int,
}
