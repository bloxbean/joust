//// GENERATED from Oracle.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Oracle's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/oracle/types.{State}

/// Oracle.jsc:10:3 `init(price: Int)`
pub fn init(price: Int, ctx: Ctx) -> State {
  // Oracle.jsc:11:5
  expect or {
      price > 0,
      fail @"price must be positive",
    }
  State { publisher: ctx.caller, price: price, updated_at: ctx.valid_from }
}

/// Oracle.jsc:16:3 `action post(newPrice: Int) only publisher`
pub fn post(state: State, new_price: Int, ctx: Ctx) -> State {
  // Oracle.jsc:17:5
  expect or {
      new_price > 0,
      fail @"price must be positive",
    }
  State { publisher: state.publisher, price: new_price, updated_at: ctx.valid_from }
}

/// Oracle.jsc:21:3 `destroy close() only publisher`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Oracle.jsc:22:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.publisher, j__amount1)
    }
  j__payouts2
}
