//// GENERATED from Kiosk.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Kiosk's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/context.{Ctx}
use joust/payout.{Payout}
use joust/time
use org/julclang/state/examples/dsl/kiosk/types.{Config, Oracle_State, State}

/// Kiosk.jsc:14:3 `init()`
pub fn init(_params: Config, ctx: Ctx) -> State {
  State { owner: ctx.caller, sold: 0 }
}

/// Kiosk.jsc:19:3 `action buy(qty: Int) payable`
pub fn buy(state: State, params: Config, price: Oracle_State, qty: Int, ctx: Ctx) -> State {
  expect or {
      check__oracle__state(price),
      fail @"#read:spend0.1",
    }
  // Kiosk.jsc:20:5
  expect or {
      qty > 0,
      fail @"buy at least one credit",
    }
  // Kiosk.jsc:21:5
  expect or {
      time.before(ctx, price.updated_at + params.max_age_ms),
      fail @"stale price",
    }
  // Kiosk.jsc:22:5
  expect or {
      ctx.received == (qty * price.price),
      fail @"pay exactly qty * price",
    }
  State { owner: state.owner, sold: state.sold + qty }
}

/// Kiosk.jsc:26:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Kiosk.jsc:27:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// (generated) A Oracle.State input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__oracle__state(v: Oracle_State) -> Bool {
  check__key(v.publisher)
}

/// (generated) A Key input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
}
