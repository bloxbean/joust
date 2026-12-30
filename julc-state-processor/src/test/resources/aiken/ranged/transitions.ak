//// Test fixture: Ranged's transitions, as the Aiken emitter writes them.

use t/aiken/ranged/types.{Bounds, First, Pick, Second, State}

pub fn init(owner: ByteArray) -> State {
  State { owner, n: 0 }
}

pub fn set(state: State, b: Bounds) -> State {
  State { ..state, n: b.lo }
}

pub fn choose(state: State, p: Pick) -> State {
  when p is {
    First -> State { ..state, n: 1 }
    Second -> State { ..state, n: 0 }
  }
}
