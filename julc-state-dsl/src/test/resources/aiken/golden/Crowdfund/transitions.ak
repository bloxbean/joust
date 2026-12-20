//// GENERATED from Crowdfund.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Crowdfund's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/context.{Ctx}
use joust/map as jmap
use joust/payout.{Payout}
use joust/time
use org/julclang/state/examples/dsl/crowdfund/types.{Outcome, State}

/// Crowdfund.jsc:11:3 `init(goal: Int, deadline: Int, minContribution: Int)`
pub fn init(goal: Int, deadline: Int, min_contribution: Int, ctx: Ctx) -> State {
  // Crowdfund.jsc:12:5
  expect or {
      goal > 0,
      fail @"goal must be positive",
    }
  // Crowdfund.jsc:13:5
  expect or {
      min_contribution >= 2000000,
      fail @"minimum contribution is at least 2 ADA",
    }
  // Crowdfund.jsc:14:5
  expect or {
      time.before(ctx, deadline),
      fail @"deadline must be in the future",
    }
  State { creator: ctx.caller, goal: goal, deadline: deadline, min_contribution: min_contribution, raised: 0, backers: j__empty__map__key__int() }
}

/// Crowdfund.jsc:18:3 `action contribute() payable`
pub fn contribute(state: State, ctx: Ctx) -> State {
  // Crowdfund.jsc:19:5
  expect or {
      time.before(ctx, state.deadline),
      fail @"the campaign has ended",
    }
  // Crowdfund.jsc:20:5
  expect or {
      ctx.received >= state.min_contribution,
      fail @"below the minimum contribution",
    }
  // Crowdfund.jsc:21:5
  let prior = when jmap.get(state.backers, ctx.caller) is {
    Some(j__some1) -> j__some1
    None -> 0
  }
  let j__v2 = jmap.set(state.backers, ctx.caller, prior + ctx.received)
  expect j__seq(j__v2)
  State { creator: state.creator, goal: state.goal, deadline: state.deadline, min_contribution: state.min_contribution, raised: state.raised + ctx.received, backers: j__v2 }
}

/// Crowdfund.jsc:26:3 `action refund() open`
pub fn refund(state: State, ctx: Ctx) -> Outcome {
  // Crowdfund.jsc:27:5
  expect or {
      time.after(ctx, state.deadline),
      fail @"the campaign is still running",
    }
  // Crowdfund.jsc:28:5
  expect or {
      state.raised < state.goal,
      fail @"the goal was reached: no refunds",
    }
  // Crowdfund.jsc:29:5
  expect or {
      jmap.has(state.backers, ctx.caller),
      fail @"nothing to refund",
    }
  // Crowdfund.jsc:30:5
  let amount = when jmap.get(state.backers, ctx.caller) is {
    Some(j__some3) -> j__some3
    None -> 0
  }
  // Crowdfund.jsc:31:5
  expect or {
      amount >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts4 = if amount == 0 {
      []
    } else {
      payout.add([], ctx.caller, amount)
    }
  Outcome { state: State { creator: state.creator, goal: state.goal, deadline: state.deadline, min_contribution: state.min_contribution, raised: state.raised - amount, backers: jmap.delete(state.backers, ctx.caller) }, payouts: j__payouts4 }
}

/// Crowdfund.jsc:36:3 `destroy claim() only creator`
pub fn claim(state: State, ctx: Ctx) -> List<Payout> {
  // Crowdfund.jsc:37:5
  expect or {
      time.after(ctx, state.deadline),
      fail @"the campaign is still running",
    }
  // Crowdfund.jsc:38:5
  expect or {
      state.raised >= state.goal,
      fail @"the goal was not reached",
    }
  // Crowdfund.jsc:39:5
  let j__amount5 = ctx.balance
  expect or {
      j__amount5 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts6 = if j__amount5 == 0 {
      []
    } else {
      payout.add([], state.creator, j__amount5)
    }
  j__payouts6
}

/// Crowdfund.jsc:43:3 `destroy close() only creator`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Crowdfund.jsc:44:5
  expect or {
      time.after(ctx, state.deadline),
      fail @"the campaign is still running",
    }
  // Crowdfund.jsc:45:5
  expect or {
      jmap.is_empty(state.backers),
      fail @"backers still have funds in the campaign",
    }
  // Crowdfund.jsc:46:5
  let j__amount7 = ctx.balance
  expect or {
      j__amount7 >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts8 = if j__amount7 == 0 {
      []
    } else {
      payout.add([], state.creator, j__amount7)
    }
  j__payouts8
}

/// Crowdfund.jsc:49:3 `view raised(): Int`
pub fn raised(state: State) -> Int {
  state.raised
}

/// Crowdfund.jsc:50:3 `view contributionOf(backer: Key): Int`
pub fn contribution_of(state: State, backer: ByteArray) -> Int {
  when jmap.get(state.backers, backer) is {
    Some(j__some9) -> j__some9
    None -> 0
  }
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) An empty Map<Key, Int>, typed as a map (as data: map data, ADR-0018 D5).
fn j__empty__map__key__int() -> Pairs<ByteArray, Int> {
  []
}
