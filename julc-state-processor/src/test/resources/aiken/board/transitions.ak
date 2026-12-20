//// Test fixture: Board's transitions and invariants (the Java twin's lowering, by hand).

use aiken/collection/list
use joust/context.{Ctx}
use joust/payout
use t/aiken/board/types.{Config, Outcome, Settled, Spent, Stamped, State}
use cardano/address.{Credential}

pub fn init(
  _params: Config,
  members: List<ByteArray>,
  need: Int,
  keeper: Credential,
  ctx: Ctx,
) -> State {
  State { owner: ctx.caller, keeper, members, need, spent: 0 }
}

pub fn spend(state: State, to: ByteArray, amount: Int) -> Outcome {
  expect or {
      amount > 0,
      fail @"amount must be positive",
    }
  Outcome {
    state: State { ..state, spent: state.spent + amount },
    payouts: payout.add(payout.none(), to, amount),
    events: [Spent { to, amount }],
  }
}

pub fn set_members(state: State, new_members: List<ByteArray>, new_need: Int) -> State {
  State { ..state, members: new_members, need: new_need }
}

pub fn stamp(state: State, at: Int) -> Outcome {
  Outcome { state, payouts: payout.none(), events: [Stamped { at }] }
}

pub fn audit(state: State) -> State {
  State { ..state, spent: 0 }
}

pub fn close(state: State, ctx: Ctx) -> Settled {
  Settled { payouts: payout.add(payout.none(), state.owner, ctx.balance), events: [] }
}

pub fn invariant__within_cap(state: State, params: Config) -> Bool {
  state.spent <= params.cap
}

pub fn invariant__someone(state: State) -> Bool {
  list.length(state.members) > 0
}
