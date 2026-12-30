//// Test fixture: Timed's transitions, as the Aiken emitter writes them.

use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/timed/types.{Outcome, State}

pub fn init(start: Int, end: Int, ctx: Ctx) -> State {
  State { total: ctx.received, owner: ctx.caller, start, end }
}

pub fn fund(state: State, ctx: Ctx) -> State {
  State { ..state, total: state.total + ctx.received }
}

pub fn skim(state: State, amount: Int, _ctx: Ctx) -> Outcome {
  expect or {
      amount > 0,
      fail @"skim must be positive",
    }
  Outcome {
    state: State { ..state, total: state.total - amount },
    payouts: payout.add(payout.none(), state.owner, amount),
  }
}

pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), state.owner, ctx.balance)
}

pub fn total(state: State) -> Int {
  state.total
}
