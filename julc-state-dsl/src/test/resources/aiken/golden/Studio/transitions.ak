//// GENERATED from Studio.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Studio's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/studio/types.{Pass, Seat, State}

/// Studio.jsc:13:3 `init(fee: Int)`
pub fn init(fee: Int, ctx: Ctx) -> State {
  // Studio.jsc:14:5
  expect or {
      fee >= 1000000,
      fail @"a fee of at least 1 ADA",
    }
  State { host: ctx.caller, is_open: True, fee: fee }
}

/// Studio.jsc:18:3 `action setOpen(nowOpen: Bool) only host`
pub fn set_open(state: State, now_open: Bool) -> State {
  State { host: state.host, is_open: now_open, fee: state.fee }
}

/// Studio.jsc:23:3 `owned init Seat.book(s: shared, row: Int) payable`
pub fn book(s: State, row: Int, ctx: Ctx) -> Seat {
  let s__checked = dec__state(s, @"#state:mint2.2")
  expect j__seq(s__checked)
  // Studio.jsc:24:5
  expect or {
      s.is_open,
      fail @"the studio is closed",
    }
  // Studio.jsc:25:5
  expect or {
      row > 0,
      fail @"rows start at 1",
    }
  // Studio.jsc:26:5
  expect or {
      ctx.received >= s.fee,
      fail @"a seat costs the fee",
    }
  Seat { holder: ctx.caller, row: row }
}

/// Studio.jsc:30:3 `owned action Seat.change(newRow: Int) only holder`
pub fn change(state: Seat, new_row: Int) -> Seat {
  let state__checked = dec__seat(state, @"#state:spend1.1")
  expect j__seq(state__checked)
  // Studio.jsc:31:5
  expect or {
      new_row > 0,
      fail @"rows start at 1",
    }
  Seat { holder: state.holder, row: new_row }
}

/// Studio.jsc:36:3 `owned destroy Seat.release(s: shared) payable only holder`
pub fn release(state: Seat, s: State, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__seat(state, @"#state:spend3.1")
  expect j__seq(state__checked)
  let s__checked = dec__state(s, @"#state:spend3.2")
  expect j__seq(s__checked)
  // Studio.jsc:37:5
  expect or {
      ctx.received == s.fee,
      fail @"the release costs the fee",
    }
  // Studio.jsc:38:5
  let j__amount1 = ctx.received
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], s.host, j__amount1)
    }
  // Studio.jsc:39:5
  let j__amount3 = ctx.balance
  expect or {
      j__amount3 >= 0,
      fail @"#pay:spend3.2",
    }
  let j__payouts4 = if j__amount3 == 0 {
      j__payouts2
    } else {
      payout.add(j__payouts2, state.holder, j__amount3)
    }
  list.reverse(j__payouts4)
}

/// Studio.jsc:43:3 `owned destroy Seat.leave() only holder`
pub fn leave(state: Seat, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__seat(state, @"#state:spend4.1")
  expect j__seq(state__checked)
  // Studio.jsc:44:5
  let j__amount5 = ctx.balance
  expect or {
      j__amount5 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts6 = if j__amount5 == 0 {
      []
    } else {
      payout.add([], state.holder, j__amount5)
    }
  j__payouts6
}

/// Studio.jsc:48:3 `owned init Pass.issue(s: shared)`
pub fn issue(s: State, ctx: Ctx) -> Pass {
  let s__checked = dec__state(s, @"#state:mint3.2")
  expect j__seq(s__checked)
  // Studio.jsc:49:5
  expect or {
      s.is_open,
      fail @"the studio is closed",
    }
  Pass { holder: ctx.caller, level: 1 }
}

/// Studio.jsc:53:3 `owned action Pass.raise() only holder`
pub fn raise(state: Pass) -> Pass {
  let state__checked = dec__pass(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  // Studio.jsc:54:5
  expect or {
      state.level < 3,
      fail @"the top level is 3",
    }
  Pass { holder: state.holder, level: state.level + 1 }
}

/// Studio.jsc:58:3 `owned destroy Pass.surrender() only holder`
pub fn surrender(state: Pass, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__pass(state, @"#state:spend5.1")
  expect j__seq(state__checked)
  // Studio.jsc:59:5
  let j__amount7 = ctx.balance
  expect or {
      j__amount7 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts8 = if j__amount7 == 0 {
      []
    } else {
      payout.add([], state.holder, j__amount7)
    }
  j__payouts8
}

/// Studio.jsc:65:3 `owned destroy Seat.tip(s: shared) payable open`
pub fn tip(_state: Seat, s: State, ctx: Ctx) -> List<Payout> {
  let s__checked = dec__state(s, @"#state:spend6.2")
  expect j__seq(s__checked)
  // Studio.jsc:66:5
  let j__amount9 = ctx.received
  expect or {
      j__amount9 >= 0,
      fail @"#pay:spend6.1",
    }
  let j__payouts10 = if j__amount9 == 0 {
      []
    } else {
      payout.add([], s.host, j__amount9)
    }
  j__payouts10
}

/// Studio.jsc:69:3 `view isOpen(): Bool`
pub fn is_open(state: State) -> Bool {
  state.is_open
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
  State { host: v0, is_open: v1, fee: v2 }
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

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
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
  let v1 = j__int(builtin.head_list(f1))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    builtin.null_list(f2),
    fail k,
  }
  Seat { holder: v0, row: v1 }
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
  Pass { holder: v0, level: v1 }
}
