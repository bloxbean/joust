//// GENERATED from Jar.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Jar's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/jar/types.{Outcome, State}

/// Jar.jsc:8:3 `init(goal: Int) payable`
pub fn init(goal: Int, ctx: Ctx) -> State {
  // Jar.jsc:9:5
  expect or {
      goal > 0,
      fail @"the goal must be positive",
    }
  State { owner: ctx.caller, goal: goal, total: ctx.received, tips: 0 }
}

/// Jar.jsc:13:3 `action tip() payable batched`
pub fn tip(state: State, ctx: Ctx) -> State {
  // Jar.jsc:14:5
  expect or {
      ctx.received >= 1000000,
      fail @"tip at least 1 ADA",
    }
  State { owner: state.owner, goal: state.goal, total: state.total + ctx.received, tips: state.tips + 1 }
}

/// Jar.jsc:19:3 `action withdraw(amount: Int) only owner`
pub fn withdraw(state: State, amount: Int, ctx: Ctx) -> Outcome {
  // Jar.jsc:20:5
  expect or {
      (amount > 0) && (amount <= ctx.balance),
      fail @"bad amount",
    }
  // Jar.jsc:21:5
  expect if state.total < state.goal {
    // Jar.jsc:22:7
    expect or {
        (amount * 2) <= ctx.balance,
        fail @"before the goal, at most half",
      }
    True
  } else {
    True
  }
  // Jar.jsc:24:5
  expect or {
      amount >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts1 = if amount == 0 {
      []
    } else {
      payout.add([], state.owner, amount)
    }
  Outcome { state: state, payouts: j__payouts1 }
}

/// Jar.jsc:28:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Jar.jsc:29:5
  let j__amount2 = ctx.balance
  expect or {
      j__amount2 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts3 = if j__amount2 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount2)
    }
  j__payouts3
}

/// Jar.jsc:32:3 `view reached(): Bool`
pub fn reached(state: State) -> Bool {
  state.total >= state.goal
}
