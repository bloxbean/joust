//// Test fixture: Ranged's types module, as the Aiken emitter writes it.

/// The state.
pub type State {
  owner: ByteArray,
  n: Int,
}

/// A range.
pub type Bounds {
  lo: Int,
  hi: Int,
}

/// A choice.
pub type Pick {
  First
  Second
}
