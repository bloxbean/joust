//// GENERATED from Stall.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Stall's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/context.{Ctx}
use joust/funds as jfunds
use joust/math
use joust/payout.{Payout}
use joust/value as jvalue
use org/julclang/state/examples/dsl/stall/types.{Config, Outcome, State}

/// Stall.jsc:13:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  // Stall.jsc:14:5
  expect or {
      (j__int(builtin.i_data(params.fee_bps)) > 0) && (j__int(builtin.i_data(params.fee_bps)) < 10000),
      fail @"fee in (0, 100%)",
    }
  State { owner: ctx.caller, sales: 0 }
}

/// Stall.jsc:19:3 `action sell(price: Int) payable open`
pub fn sell(state: State, params: Config, price: Int, ctx: Ctx) -> Outcome {
  // Stall.jsc:20:5
  expect or {
      (ctx.received == price) && (price >= 2000000),
      fail @"pay exactly the price, at least 2 ADA",
    }
  // Stall.jsc:21:5
  let fee = math.quot(price * j__int(builtin.i_data(params.fee_bps)), 10000)
  // Stall.jsc:22:5
  expect or {
      fee >= 1,
      fail @"the fee rounds to zero",
    }
  // Stall.jsc:23:5
  let j__target1 = params.pot
  let j__v2 = jvalue.lovelace(fee)
  expect j__seq(j__v2)
  let j__memo3 = ctx.caller
  expect or {
      jvalue.depositable(j__v2),
      fail @"#deposit:spend0.1",
    }
  let j__deposits4 = jfunds.add_deposit([], j__target1, j__v2, j__memo3)
  Outcome { state: State { owner: state.owner, sales: state.sales + price - fee }, deposits: j__deposits4 }
}

/// Stall.jsc:27:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Stall.jsc:28:5
  let j__amount5 = ctx.balance
  expect or {
      j__amount5 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts6 = if j__amount5 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount5)
    }
  j__payouts6
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}
