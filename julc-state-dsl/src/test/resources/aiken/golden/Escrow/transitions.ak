//// GENERATED from Escrow.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Escrow's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/context.{Ctx}
use joust/payout.{Payout}
use joust/time
use org/julclang/state/examples/dsl/escrow/types.{State}

/// Escrow.jsc:11:3 `init(seller: Key, arbiter: Key, deadline: Int) payable`
pub fn init(seller: ByteArray, arbiter: ByteArray, deadline: Int, ctx: Ctx) -> State {
  expect or {
      check__key(seller),
      fail @"#input:mint0.1",
    }
  expect or {
      check__key(arbiter),
      fail @"#input:mint0.2",
    }
  // Escrow.jsc:12:5
  expect or {
      ctx.received > 0,
      fail @"the escrow must be funded",
    }
  // Escrow.jsc:13:5
  expect or {
      time.before(ctx, deadline),
      fail @"deadline must be in the future",
    }
  State { buyer: ctx.caller, seller: seller, arbiter: arbiter, amount: ctx.received, deadline: deadline }
}

/// Escrow.jsc:18:3 `destroy release() open`
pub fn release(state: State, ctx: Ctx) -> List<Payout> {
  // Escrow.jsc:19:5
  expect or {
      (ctx.caller == state.buyer) || (ctx.caller == state.arbiter),
      fail @"only the buyer or the arbiter can release",
    }
  // Escrow.jsc:20:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend0.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.seller, j__amount1)
    }
  j__payouts2
}

/// Escrow.jsc:24:3 `destroy refund() open`
pub fn refund(state: State, ctx: Ctx) -> List<Payout> {
  // Escrow.jsc:25:5
  expect or {
      (ctx.caller == state.seller) || (ctx.caller == state.arbiter) || time.after(ctx, state.deadline),
      fail @"only the seller or the arbiter can refund before the deadline",
    }
  // Escrow.jsc:26:5
  let j__amount3 = ctx.balance
  expect or {
      j__amount3 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts4 = if j__amount3 == 0 {
      []
    } else {
      payout.add([], state.buyer, j__amount3)
    }
  j__payouts4
}

/// Escrow.jsc:29:3 `view amount(): Int`
pub fn amount(state: State) -> Int {
  state.amount
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}
