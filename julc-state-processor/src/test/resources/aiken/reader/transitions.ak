//// Test fixture: Reader's transitions.

use joust/funds.{ForeignInstance}
use t/aiken/reader/types.{Config, Feed_State, State}

pub fn init(_params: Config, source: ForeignInstance) -> State {
  State { last: 0, source }
}

pub fn peek(state: State, _params: Config, got: Feed_State) -> State {
  expect or {
      got.price > 0,
      fail @"a positive price",
    }
  State { ..state, last: got.price }
}

pub fn copy(state: State, _params: Config, got: Feed_State, bump: Int) -> State {
  State { ..state, last: got.price + bump }
}
