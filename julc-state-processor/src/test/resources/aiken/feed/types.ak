//// Test fixture: Feed's types module (the state only; the validator owns Lifecycle and Calls).

/// `state { publisher: Key, price: Int }`. On the wire: `Constr 0 [B publisher, I price]`.
pub type State {
  publisher: ByteArray,
  price: Int,
}
