//// GENERATED from Desk.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Desk's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/context.{Ctx}
use joust/funds.{DepositClaim, Funds}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/desk/types.{Config, Deposit_Bytes, Folder, Oracle_State, State}

/// Desk.jsc:15:3 `init()`
pub fn init(_params: Config, ctx: Ctx) -> State {
  State { clerk: ctx.caller, credits: 0, price: 0, filed: 0 }
}

/// Desk.jsc:19:3 `action credit() receives`
pub fn credit(state: State, _ctx: Ctx, funds: Funds) -> State {
  let j__deposits = deposits_in__key(funds.deposits, @"#memo:spend0.1")
  expect j__seq(j__deposits)
  // Desk.jsc:20:5
  expect or {
      !list.is_empty(j__deposits),
      fail @"nothing deposited",
    }
  State { clerk: state.clerk, credits: state.credits + list.length(j__deposits), price: state.price, filed: state.filed }
}

/// Desk.jsc:24:3 `action quote() open`
pub fn quote(state: State, _params: Config, p: Oracle_State) -> State {
  expect or {
      check__oracle__state(p),
      fail @"#read:spend1.1",
    }
  let p__checked = dec__oracle__state(p, @"#read:spend1.1")
  expect j__seq(p__checked)
  State { clerk: state.clerk, credits: state.credits, price: p.price, filed: state.filed }
}

/// Desk.jsc:28:3 `action shelve(id: Bytes) only clerk admits Folder`
pub fn shelve(state: State, _id: ByteArray, arriving: Folder, _ctx: Ctx) -> State {
  let arriving__checked = dec__folder(arriving, @"#state:spend2.4")
  expect j__seq(arriving__checked)
  State { clerk: state.clerk, credits: state.credits, price: state.price, filed: state.filed + arriving.pages }
}

/// Desk.jsc:32:3 `owned init Folder.start()`
pub fn start(ctx: Ctx) -> Folder {
  Folder { owner: ctx.caller, pages: 1 }
}

/// Desk.jsc:36:3 `owned action Folder.add() only owner`
pub fn add(state: Folder) -> Folder {
  let state__checked = dec__folder(state, @"#state:spend3.1")
  expect j__seq(state__checked)
  Folder { owner: state.owner, pages: state.pages + 1 }
}

/// Desk.jsc:40:3 `owned action Folder.tear() only owner`
pub fn tear(state: Folder) -> Folder {
  let state__checked = dec__folder(state, @"#state:spend4.1")
  expect j__seq(state__checked)
  Folder { owner: state.owner, pages: state.pages - 1 }
}

/// Desk.jsc:44:3 `owned action Folder.pass(to: into) only owner`
pub fn pass(state: Folder, _to: State, _ctx: Ctx) -> Folder {
  let state__checked = dec__folder(state, @"#state:spend5.1")
  expect j__seq(state__checked)
  state
}

/// Desk.jsc:48:3 `owned destroy Folder.shred() only owner`
pub fn shred(state: Folder, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__folder(state, @"#state:spend6.1")
  expect j__seq(state__checked)
  // Desk.jsc:49:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend6.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// Desk.jsc:52:3 `invariant Folder.somePages`
pub fn invariant__some_pages(state: Folder) -> Bool {
  state.pages >= 1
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

/// (generated) A Oracle.State input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__oracle__state(v: Oracle_State) -> Bool {
  check__key(v.publisher)
}

/// (generated) A Key input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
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

/// (generated) Decodes a Folder checked input, failing with k on another shape (ADR-0018 D5).
fn dec__folder(d: Data, k: String) -> Folder {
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
    builtin.null_list(f2),
    fail k,
  }
  Folder { owner: v0, pages: v1 }
}
