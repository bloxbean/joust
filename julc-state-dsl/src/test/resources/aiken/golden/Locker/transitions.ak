//// GENERATED from Locker.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Locker's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/address as jaddr
use joust/bigmap as j__bigmap
use joust/context.{Ctx}
use joust/funds.{Funds} as jfunds
use joust/payout.{Payout}
use joust/value as jvalue
use org/julclang/state/examples/dsl/locker/types.{Outcome, Received, State}

/// Locker.jsc:10:3 `init(tokenPolicy: Hash, tokenName: Bytes)`
pub fn init(token_policy: ByteArray, token_name: ByteArray, ctx: Ctx) -> State {
  expect or {
      check__key(token_policy),
      fail @"#input:mint0.1",
    }
  State { admin: ctx.caller, token_policy: token_policy, token_name: token_name, total: 0, balances: j__bigmap.empty() }
}

/// Locker.jsc:15:3 `action lock(qty: Int) payable`
pub fn lock(state: State, qty: Int, ctx: Ctx, funds: Funds) -> Received {
  // Locker.jsc:16:5
  expect or {
      qty > 0,
      fail @"lock a positive amount",
    }
  // Locker.jsc:17:5
  expect or {
      ctx.received == 0,
      fail @"the locker takes the token, not ADA",
    }
  // Locker.jsc:18:5
  let j__part1 = state.token_policy
  let j__part2 = state.token_name
  let j__value3 = jvalue.asset(j__part1, j__part2, qty)
  expect j__seq(j__value3)
  expect or {
      jvalue.acceptable_asset(j__part1, j__part2, qty, funds.policy),
      fail @"#accept:spend0.1",
    }
  let j__v4 = j__bigmap.get_int(state.balances, ctx.caller, 0)
  expect j__seq(j__v4)
  let j__v5 = j__bigmap.set_int(state.balances, ctx.caller, j__v4 + qty)
  expect j__seq(j__v5)
  expect or {
      jvalue.same(j__value3, funds.received),
      fail @"#funds:spend0.1",
    }
  Received { state: State { admin: state.admin, token_policy: state.token_policy, token_name: state.token_name, total: state.total + qty, balances: j__v5 }, accepted: j__value3 }
}

/// Locker.jsc:23:3 `action unlock(qty: Int) open`
pub fn unlock(state: State, qty: Int, ctx: Ctx, funds: Funds) -> Outcome {
  // Locker.jsc:24:5
  let had = j__bigmap.get_int(state.balances, ctx.caller, 0)
  expect j__seq(had)
  // Locker.jsc:25:5
  expect or {
      (qty > 0) && (qty <= had),
      fail @"not that many locked",
    }
  // Locker.jsc:26:5
  let j__to6 = jaddr.wallet(ctx.caller)
  let j__v7 = jvalue.asset(state.token_policy, state.token_name, qty)
  expect j__seq(j__v7)
  expect or {
      jvalue.sendable(j__v7, funds.policy),
      fail @"#send:spend1.1",
    }
  let j__sends8 = jfunds.add_send([], j__to6, j__v7, jfunds.no_datum())
  let j__v9 = j__bigmap.set_int(state.balances, ctx.caller, had - qty)
  expect j__seq(j__v9)
  Outcome { state: State { admin: state.admin, token_policy: state.token_policy, token_name: state.token_name, total: state.total - qty, balances: j__v9 }, sends: j__sends8 }
}

/// Locker.jsc:31:3 `destroy close() only admin`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Locker.jsc:32:5
  expect or {
      state.total == 0,
      fail @"tokens are still locked",
    }
  // Locker.jsc:33:5
  let j__amount10 = ctx.balance
  expect or {
      j__amount10 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts11 = if j__amount10 == 0 {
      []
    } else {
      payout.add([], state.admin, j__amount10)
    }
  j__payouts11
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Hash input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}
