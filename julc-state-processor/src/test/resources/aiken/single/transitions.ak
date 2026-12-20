//// Test fixture: Single's transitions, as the Aiken emitter writes them.

use t/aiken/single/types.{State}

pub fn init(owner: ByteArray) -> State {
  State { owner, n: 0 }
}

pub fn set(state: State, max_validity_ms: Int) -> State {
  State { ..state, n: max_validity_ms }
}
