//// GENERATED from Pool.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Pool's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/pool/types.{Outcome, State}

/// Pool.jsc:11:3 `init(price: Int, step: Int)`
pub fn init(price: Int, step: Int, ctx: Ctx) -> State {
  // Pool.jsc:12:5
  expect or {
      (price > 0) && (step >= 0),
      fail @"bad pricing",
    }
  State { admin: ctx.caller, donated: 0, sold: 0, price: price, step: step }
}

/// Pool.jsc:16:3 `action donate() payable batched`
pub fn donate(state: State, ctx: Ctx) -> State {
  // Pool.jsc:17:5
  expect or {
      ctx.received >= 1000000,
      fail @"donate at least 1 ADA",
    }
  State { admin: state.admin, donated: state.donated + ctx.received, sold: state.sold, price: state.price, step: state.step }
}

/// Pool.jsc:23:3 `action buy(maxPrice: Int) payable batched only open`
pub fn buy(state: State, max_price: Int, ctx: Ctx) -> Outcome {
  // Pool.jsc:24:5
  expect or {
      state.price <= max_price,
      fail @"price above the buyer's bound",
    }
  // Pool.jsc:25:5
  expect or {
      ctx.received >= state.price,
      fail @"pays less than the price",
    }
  // Pool.jsc:26:5
  let j__amount1 = ctx.received - state.price
  expect or {
      j__amount1 >= 0,
      fail @"#pay:intent1.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], ctx.caller, j__amount1)
    }
  Outcome { state: State { admin: state.admin, donated: state.donated, sold: state.sold + 1, price: state.price + state.step, step: state.step }, payouts: j__payouts2 }
}

/// Pool.jsc:30:3 `action withdraw(amount: Int) only admin`
pub fn withdraw(state: State, amount: Int, ctx: Ctx) -> Outcome {
  // Pool.jsc:31:5
  expect or {
      (amount > 0) && (amount <= ctx.balance),
      fail @"bad amount",
    }
  // Pool.jsc:32:5
  expect or {
      amount >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts3 = if amount == 0 {
      []
    } else {
      payout.add([], state.admin, amount)
    }
  Outcome { state: state, payouts: j__payouts3 }
}

/// Pool.jsc:36:3 `destroy close() only admin`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Pool.jsc:37:5
  let j__amount4 = ctx.balance
  expect or {
      j__amount4 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts5 = if j__amount4 == 0 {
      []
    } else {
      payout.add([], state.admin, j__amount4)
    }
  j__payouts5
}

/// Pool.jsc:40:3 `view nextPrice(): Int`
pub fn next_price(state: State) -> Int {
  state.price
}
