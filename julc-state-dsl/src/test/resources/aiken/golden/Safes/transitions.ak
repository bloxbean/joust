//// GENERATED from Safes.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Safes's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/address as jaddr
use joust/bigmap as j__bigmap
use joust/context.{Ctx}
use joust/funds.{Funds} as jfunds
use joust/payout
use joust/value as jvalue
use org/julclang/state/examples/dsl/safes/types.{Safe, SafeCreated, Settled, State}

/// Safes.jsc:12:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { keeper: ctx.caller, is_open: True }
}

/// Safes.jsc:16:3 `owned init Safe.openSafe(s: shared, tokenPolicy: Hash, tokenName: Bytes, qty: Int) payable`
pub fn open_safe(s: State, token_policy: ByteArray, token_name: ByteArray, qty: Int, ctx: Ctx, funds: Funds) -> SafeCreated {
  expect or {
      check__key(token_policy),
      fail @"#input:mint2.2",
    }
  // Safes.jsc:17:5
  expect or {
      s.is_open,
      fail @"closed",
    }
  // Safes.jsc:18:5
  expect or {
      qty > 0,
      fail @"put something in",
    }
  // Safes.jsc:19:5
  let j__value1 = jvalue.asset(token_policy, token_name, qty)
  expect j__seq(j__value1)
  expect or {
      jvalue.acceptable_asset(token_policy, token_name, qty, funds.policy),
      fail @"#accept:mint2.1",
    }
  let j__v2 = j__bigmap.set_int_key(j__bigmap.empty(), token_name, qty)
  expect j__seq(j__v2)
  expect or {
      jvalue.same(j__value1, funds.received),
      fail @"#funds:mint2.1",
    }
  SafeCreated { state: Safe { owner: ctx.caller, token_policy: token_policy, token_name: token_name, quantity: qty, notes: j__v2 }, accepted: j__value1 }
}

/// Safes.jsc:23:3 `owned action Safe.note(key: Bytes, value: Int) only owner`
pub fn note(state: Safe, key: ByteArray, value: Int) -> Safe {
  let j__v3 = j__bigmap.set_int_key(state.notes, key, value)
  expect j__seq(j__v3)
  Safe { owner: state.owner, token_policy: state.token_policy, token_name: state.token_name, quantity: state.quantity, notes: j__v3 }
}

/// Safes.jsc:27:3 `owned destroy Safe.empty() only owner`
pub fn empty(state: Safe, ctx: Ctx, funds: Funds) -> Settled {
  // Safes.jsc:28:5
  let j__amount4 = ctx.balance
  expect or {
      j__amount4 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts5 = if j__amount4 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount4)
    }
  // Safes.jsc:29:5
  let j__to6 = jaddr.wallet(state.owner)
  let j__value7 = funds.held
  let j__sends8 = jfunds.add_send([], j__to6, j__value7, jfunds.no_datum())
  Settled { payouts: j__payouts5, sends: j__sends8 }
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
