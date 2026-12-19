//// Test fixture: Bump's transitions, as the Aiken emitter writes them.

use t/aiken/bump/types.{State}

pub fn init(owner: ByteArray) -> State {
  State { owner, n: 0 }
}

pub fn bump(state: State) -> State {
  State { ..state, n: state.n + 1 }
}
