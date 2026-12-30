//// Test fixture: Counter2.jsc's types module as julc-state-dsl's AikenEmitter writes it (hand-written from the spike,
//// spike/aiken-counter): the state only; the validator owns Lifecycle and Calls (ADR-0026 D3).

/// Counter2.jsc:6:3 `state { count: Int, owner: Key }`. On the wire: `Constr 0 [I count, B owner]`.
pub type State {
  count: Int,
  owner: ByteArray,
}
