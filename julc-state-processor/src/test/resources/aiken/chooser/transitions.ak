//// Test fixture: Chooser's transitions, as the Aiken emitter writes them.

use t/aiken/chooser/types.{Choice, State}

pub fn init(owner: ByteArray) -> State {
  State { owner, n: 0 }
}

pub fn choose(state: State, c: Choice) -> State {
  when c is {
    types.False { n } -> State { ..state, n }
    types.True -> State { ..state, n: 1 }
  }
}
