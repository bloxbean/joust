//// GENERATED from Counter2.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Counter2's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/counter2/types.{State}

/// Counter2.jsc:8:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { count: 0, owner: ctx.caller }
}

/// Counter2.jsc:12:3 `action increment(by: Int)`
pub fn increment(state: State, by: Int) -> State {
  // Counter2.jsc:13:5
  expect or {
      by > 0,
      fail @"increment must be positive",
    }
  State { count: state.count + by, owner: state.owner }
}

/// Counter2.jsc:17:3 `action reset() only owner`
pub fn reset(state: State) -> State {
  State { count: 0, owner: state.owner }
}

/// Counter2.jsc:21:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Counter2.jsc:22:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// Counter2.jsc:25:3 `view current(): Int`
pub fn current(state: State) -> Int {
  state.count
}
