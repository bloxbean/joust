//// Test fixture: Chooser's types module, as the Aiken emitter writes it.

/// The state.
pub type State {
  owner: ByteArray,
  n: Int,
}

/// A choice whose variants are named like Bool's.
pub type Choice {
  False { n: Int }
  True
}
