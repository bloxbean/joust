//// GENERATED from MapInbox.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// MapInbox's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/bigmap as j__bigmap
use joust/context.{Ctx}
use joust/funds.{DepositClaim, Funds}
use org/julclang/state/examples/dsl/map_inbox/types.{Config, Deposit_Bytes, Oracle_State, State}

/// MapInbox.jsc:13:3 `init()`
pub fn init(_params: Config, ctx: Ctx) -> State {
  State { admin: ctx.caller, price: 0, book: j__bigmap.empty() }
}

/// MapInbox.jsc:17:3 `action credit() receives`
pub fn credit(state: State, ctx: Ctx, funds: Funds) -> State {
  let j__deposits = deposits_in__key(funds.deposits, @"#memo:spend0.1")
  expect j__seq(j__deposits)
  // MapInbox.jsc:18:5
  expect or {
      !list.is_empty(j__deposits),
      fail @"nothing deposited",
    }
  let j__v1 = j__bigmap.get_int(state.book, ctx.caller, 0)
  expect j__seq(j__v1)
  let j__v2 = j__bigmap.set_int(state.book, ctx.caller, j__v1 + list.length(j__deposits))
  expect j__seq(j__v2)
  State { admin: state.admin, price: state.price, book: j__v2 }
}

/// MapInbox.jsc:22:3 `action quote() open`
pub fn quote(state: State, _params: Config, p: Oracle_State) -> State {
  expect or {
      check__oracle__state(p),
      fail @"#read:spend1.1",
    }
  let p__checked = dec__oracle__state(p, @"#read:spend1.1")
  expect j__seq(p__checked)
  State { admin: state.admin, price: p.price, book: state.book }
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A receiving action's deposits, each memo decoded as Key (ADR-0011 D3).
fn deposits_in__key(ds: List<DepositClaim>, k: String) -> List<Deposit_Bytes> {
  when ds is {
    [] -> []
    [d, ..rest] -> {
      let tail = deposits_in__key(rest, k)
      expect j__seq(tail)
      let memo = dec__key(d.memo, k)
      [Deposit_Bytes { value: d.value, memo }, ..tail]
    }
  }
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

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}
