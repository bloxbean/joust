//// GENERATED from Tipper.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Tipper's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/address as jaddr
use joust/context.{Ctx}
use joust/funds.{Funds} as jfunds
use joust/map as jmap
use joust/payout.{Payout}
use joust/value.{Value} as jvalue
use org/julclang/state/examples/dsl/tipper/types.{Bonus, Config, Note, Outcome, Receipt, Received, State, Tips_Last, Tips_State}

/// Tipper.jsc:18:3 `init()`
pub fn init(_params: Config, ctx: Ctx) -> State {
  State { owner: ctx.caller, tipped: 0, last_tag: #"00" }
}

/// Tipper.jsc:23:3 `action tip(to: Key, tag: Bytes, amount: Int) payable open`
pub fn tip(state: State, params: Config, jar: Tips_State, to: ByteArray, tag: ByteArray, amount: Int, ctx: Ctx, funds: Funds) -> Received {
  expect or {
      check__key(to),
      fail @"#input:spend0.0",
    }
  expect or {
      check__tips__state(jar),
      fail @"#read:spend0.1",
    }
  // Tipper.jsc:24:5
  expect or {
      (amount > 0) && (amount <= j__int(builtin.i_data(params.cap))),
      fail @"tip out of range",
    }
  // Tipper.jsc:25:5
  expect or {
      ctx.received == amount,
      fail @"pay exactly the tip",
    }
  // Tipper.jsc:26:5
  expect or {
      jmap.size(jar.credits) < 20,
      fail @"the jar is full",
    }
  // Tipper.jsc:27:5
  let j__v1 = jvalue.without_lovelace(funds.received)
  expect j__seq(j__v1)
  expect or {
      jvalue.acceptable(j__v1, funds.policy),
      fail @"#accept:spend0.1",
    }
  // Tipper.jsc:28:5
  let j__target2 = params.jar
  let j__v3 = jvalue.lovelace(amount)
  expect j__seq(j__v3)
  let j__v4 = jvalue.without_lovelace(funds.received)
  expect j__seq(j__v4)
  let j__v5 = jvalue.add(j__v3, j__v4)
  expect j__seq(j__v5)
  let j__memo6 = Note { to: to, tag: tag }
  expect or {
      jvalue.depositable(j__v5),
      fail @"#deposit:spend0.1",
    }
  let j__deposits7 = jfunds.add_deposit([], j__target2, j__v5, j__memo6)
  expect or {
      jvalue.same(j__v1, funds.received),
      fail @"#funds:spend0.1",
    }
  Received { state: State { owner: state.owner, tipped: state.tipped + amount, last_tag: tag }, accepted: j__v1, deposits: j__deposits7 }
}

/// Tipper.jsc:33:3 `action refund(to: Key, amount: Int, bonus: Bool) only owner`
pub fn refund(state: State, to: ByteArray, amount: Int, bonus: Bool, funds: Funds) -> Outcome {
  expect or {
      check__key(to),
      fail @"#input:spend1.0",
    }
  // Tipper.jsc:34:5
  expect or {
      (amount > 0) && (amount <= state.tipped),
      fail @"refund out of range",
    }
  // Tipper.jsc:35:5
  let j__to8 = jaddr.wallet(to)
  let j__v9 = jvalue.lovelace(amount)
  expect j__seq(j__v9)
  expect or {
      jvalue.sendable(j__v9, funds.policy),
      fail @"#send:spend1.1",
    }
  let j__sends10 = jfunds.add_send([], j__to8, j__v9, jfunds.inline(Receipt { to: to, amount: amount }))
  // Tipper.jsc:36:5
  let j__sends14 = if bonus {
    // Tipper.jsc:37:7
    let j__to11 = jaddr.wallet(to)
    let j__v12 = jvalue.lovelace(2000000)
    expect j__seq(j__v12)
    expect or {
        jvalue.sendable(j__v12, funds.policy),
        fail @"#send:spend1.2",
      }
    let j__sends13 = jfunds.add_send(j__sends10, j__to11, j__v12, jfunds.inline(Bonus { factor: 2 }))
    j__sends13
  } else {
    j__sends10
  }
  expect j__seq(j__sends14)
  Outcome { state: State { owner: state.owner, tipped: state.tipped - amount, last_tag: state.last_tag }, sends: list.reverse(j__sends14) }
}

/// Tipper.jsc:42:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Tipper.jsc:43:5
  let j__amount15 = ctx.balance
  expect or {
      j__amount15 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts16 = if j__amount15 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount15)
    }
  j__payouts16
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Key input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
}

/// (generated) A Tips.State input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__tips__state(v: Tips_State) -> Bool {
  check__key(v.owner) && check__map__key__int(v.credits) && check__value(v.taken) && check__opt__tips__last(v.last)
}

/// (generated) A Map<Key, Int> input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__map__key__int(v: Pairs<ByteArray, Int>) -> Bool {
  jmap.keys_ok(v, fn(k) { builtin.length_of_bytearray(k) == 28 })
}

/// (generated) A Value input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__value(v: Value) -> Bool {
  !jvalue.is_empty(jvalue.from_data(jvalue.data(v))) || jvalue.is_empty(v)
}

/// (generated) A Option<Tips.Last> input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__opt__tips__last(v: Option<Tips_Last>) -> Bool {
  when v is {
    Some(x) -> check__tips__last(x)
    None -> True
  }
}

/// (generated) A Tips.Last input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__tips__last(v: Tips_Last) -> Bool {
  check__key(v.by) && check__value(v.value)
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
