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
  let params__max_age_ms = j__int(params.max_age_ms)
  expect j__seq(params__max_age_ms)
  let price__checked = dec__oracle__state(price, @"#read:spend0.1")
  expect j__seq(price__checked)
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

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Oracle.State input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__oracle__state(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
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

/// (generated) Decodes a Oracle.State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__oracle__state(d: Data, k: String) -> Oracle_State {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = dec__key(builtin.head_list(fs), k)
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = j__int(builtin.head_list(f1))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    !builtin.null_list(f2),
    fail k,
  }
  let v2 = j__int(builtin.head_list(f2))
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    builtin.null_list(f3),
    fail k,
  }
  Oracle_State { publisher: v0, price: v1, updated_at: v2 }
}

/// (generated) Decodes a Key checked input, failing with k on another shape (ADR-0018 D5).
fn dec__key(d: Data, k: String) -> ByteArray {
  let b = builtin.un_b_data(d)
  expect or {
    builtin.length_of_bytearray(b) == 28,
    fail k,
  }
  b
}
