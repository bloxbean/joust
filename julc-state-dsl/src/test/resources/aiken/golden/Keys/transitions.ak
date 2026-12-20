//// GENERATED from Keys.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Keys's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use cardano/address.{Credential}
use joust/address as jaddr
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/keys/types.{Badge, Noted, Pass, Seat, SeatOutcome, State}

/// Keys.jsc:19:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { admin: ctx.caller, is_open: True }
}

/// Keys.jsc:23:3 `action setOpen(nowOpen: Bool) only admin`
pub fn set_open(state: State, now_open: Bool) -> State {
  State { admin: state.admin, is_open: now_open }
}

/// Keys.jsc:29:3 `owned init Badge.award(keys: shared)`
pub fn award(keys: State, ctx: Ctx) -> Badge {
  let keys__checked = dec__state(keys, @"#state:mint2.2")
  expect j__seq(keys__checked)
  // Keys.jsc:30:5
  expect or {
      keys.is_open,
      fail @"closed",
    }
  Badge { owner: ctx.caller, level: 1 }
}

/// Keys.jsc:34:3 `owned destroy Badge.drop() only owner`
pub fn drop(state: Badge, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__badge(state, @"#state:spend3.1")
  expect j__seq(state__checked)
  // Keys.jsc:35:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// Keys.jsc:41:3 `owned init Seat.take(code: Bytes, holder: Key, guard: Credential)`
pub fn take(code: ByteArray, holder: ByteArray, guard: Credential) -> Seat {
  expect or {
      check__key(holder),
      fail @"#input:mint3.3",
    }
  expect or {
      jaddr.credential_ok(guard),
      fail @"#input:mint3.4",
    }
  Seat { holder: holder, code: code, note: #"", guard: guard }
}

/// Keys.jsc:45:3 `owned init Seat.mine(code: Bytes, guard: Credential)`
pub fn mine(code: ByteArray, guard: Credential, ctx: Ctx) -> Seat {
  expect or {
      jaddr.credential_ok(guard),
      fail @"#input:mint4.3",
    }
  Seat { holder: ctx.caller, code: code, note: #"6d696e65", guard: guard }
}

/// Keys.jsc:50:3 `owned action Seat.write(text: Bytes) authorized guard`
pub fn write(state: Seat, text: ByteArray) -> SeatOutcome {
  let state__checked = dec__seat(state, @"#state:spend1.1")
  expect j__seq(state__checked)
  // Keys.jsc:51:5
  let j__events3 = [Noted { by: state.holder }]
  SeatOutcome { state: Seat { holder: state.holder, code: state.code, note: text, guard: state.guard }, events: j__events3 }
}

/// Keys.jsc:55:3 `owned destroy Seat.free() only holder`
pub fn free(state: Seat, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__seat(state, @"#state:spend4.1")
  expect j__seq(state__checked)
  // Keys.jsc:56:5
  let j__amount4 = ctx.balance
  expect or {
      j__amount4 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts5 = if j__amount4 == 0 {
      []
    } else {
      payout.add([], state.holder, j__amount4)
    }
  j__payouts5
}

/// Keys.jsc:59:3 `owned destroy Seat.leave() only holder retire`
pub fn leave(state: Seat, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__seat(state, @"#state:spend5.1")
  expect j__seq(state__checked)
  // Keys.jsc:60:5
  let j__amount6 = ctx.balance
  expect or {
      j__amount6 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts7 = if j__amount6 == 0 {
      []
    } else {
      payout.add([], state.holder, j__amount6)
    }
  j__payouts7
}

/// Keys.jsc:65:3 `owned init Pass.issue(holder: Bytes, owner: Key)`
pub fn issue(holder: ByteArray, owner: ByteArray) -> Pass {
  expect or {
      check__key(owner),
      fail @"#input:mint5.3",
    }
  Pass { holder: holder, owner: owner, uses: 0 }
}

/// Keys.jsc:69:3 `owned action Pass.use() only owner`
pub fn u_757365(state: Pass) -> Pass {
  let state__checked = dec__pass(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  Pass { holder: state.holder, owner: state.owner, uses: state.uses + 1 }
}

/// Keys.jsc:73:3 `owned destroy Pass.end() only owner retire`
pub fn end(state: Pass, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__pass(state, @"#state:spend6.1")
  expect j__seq(state__checked)
  // Keys.jsc:74:5
  let j__amount8 = ctx.balance
  expect or {
      j__amount8 >= 0,
      fail @"#pay:spend6.1",
    }
  let j__payouts9 = if j__amount8 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount8)
    }
  j__payouts9
}

/// Keys.jsc:77:3 `invariant Pass.fewUses`
pub fn invariant__few_uses(state: Pass) -> Bool {
  state.uses <= 100
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) Decodes a State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__state(d: Data, k: String) -> State {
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
  let v1 = dec__bool(builtin.head_list(f1), k)
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    builtin.null_list(f2),
    fail k,
  }
  State { admin: v0, is_open: v1 }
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

/// (generated) Decodes a Bool checked input, failing with k on another shape (ADR-0018 D5).
fn dec__bool(d: Data, k: String) -> Bool {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t <= 1 && builtin.null_list(fs),
    fail k,
  }
  t == 1
}

/// (generated) Decodes a Badge checked input, failing with k on another shape (ADR-0018 D5).
fn dec__badge(d: Data, k: String) -> Badge {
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
  Badge { owner: v0, level: v1 }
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

/// (generated) A Key input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
}

/// (generated) Decodes a Seat checked input, failing with k on another shape (ADR-0018 D5).
fn dec__seat(d: Data, k: String) -> Seat {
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
  let v1 = j__bytes(builtin.head_list(f1))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    !builtin.null_list(f2),
    fail k,
  }
  let v2 = j__bytes(builtin.head_list(f2))
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    !builtin.null_list(f3),
    fail k,
  }
  let v3 = jaddr.credential_from_data(builtin.head_list(f3), k)
  expect j__seq(v3)
  let f4 = builtin.tail_list(f3)
  expect or {
    builtin.null_list(f4),
    fail k,
  }
  Seat { holder: v0, code: v1, note: v2, guard: v3 }
}

/// (generated) An ByteArray leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__bytes(d: Data) -> ByteArray {
  if builtin.choose_data(d, False, False, False, False, True) {
    builtin.un_b_data(d)
  } else {
    fail
  }
}

/// (generated) Decodes a Pass checked input, failing with k on another shape (ADR-0018 D5).
fn dec__pass(d: Data, k: String) -> Pass {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = j__bytes(builtin.head_list(fs))
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = dec__key(builtin.head_list(f1), k)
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
  Pass { holder: v0, owner: v1, uses: v2 }
}
