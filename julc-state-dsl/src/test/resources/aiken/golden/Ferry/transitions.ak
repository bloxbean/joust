//// GENERATED from Ferry.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Ferry's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/ferry/types.{Pass, State}

/// Ferry.jsc:20:3 `init(minLevel: Int)`
pub fn init(min_level: Int, ctx: Ctx) -> State {
  // Ferry.jsc:21:5
  expect or {
      min_level > 0,
      fail @"a level of at least 1",
    }
  State { keeper: ctx.caller, min_level: min_level, arrivals: 0 }
}

/// Ferry.jsc:25:3 `owned init Pass.issue(f: shared)`
pub fn issue(_f: State, ctx: Ctx) -> Pass {
  Pass { owner: ctx.caller, level: 1 }
}

/// Ferry.jsc:29:3 `owned init Pass.issueAt(f: shared, lv: Int)`
pub fn issue_at(_f: State, lv: Int, ctx: Ctx) -> Pass {
  Pass { owner: ctx.caller, level: lv }
}

/// Ferry.jsc:33:3 `owned action Pass.lift(to: into) only owner`
pub fn lift(state: Pass, to: State, _ctx: Ctx) -> Pass {
  let state__checked = dec__pass(state, @"#state:spend1.1")
  expect j__seq(state__checked)
  let to__checked = dec__state(to, @"#state:spend1.3")
  expect j__seq(to__checked)
  // Ferry.jsc:34:5
  expect or {
      to.arrivals < 2,
      fail @"the ferry is full",
    }
  Pass { owner: state.owner, level: state.level + 2 }
}

/// Ferry.jsc:38:3 `owned action Pass.lower(to: into) only owner`
pub fn lower(state: Pass, to: State, _ctx: Ctx) -> Pass {
  let state__checked = dec__pass(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  let to__checked = dec__state(to, @"#state:spend2.3")
  expect j__seq(to__checked)
  // Ferry.jsc:39:5
  expect or {
      state.level > 2,
      fail @"too low to lower",
    }
  // Ferry.jsc:40:5
  expect or {
      to.arrivals > 0,
      fail @"the ferry has not sailed yet",
    }
  Pass { owner: state.owner, level: state.level - 2 }
}

/// Ferry.jsc:44:3 `action board(passId: Bytes) admits Pass`
pub fn board(state: State, _pass_id: ByteArray, pass: Pass, _ctx: Ctx) -> State {
  let pass__checked = dec__pass(pass, @"#state:spend0.4")
  expect j__seq(pass__checked)
  // Ferry.jsc:45:5
  expect or {
      pass.level >= state.min_level,
      fail @"below the ferry's level",
    }
  State { keeper: state.keeper, min_level: state.min_level, arrivals: state.arrivals + 1 }
}

/// Ferry.jsc:49:3 `owned destroy Pass.scrap() only owner`
pub fn scrap(state: Pass, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__pass(state, @"#state:spend3.1")
  expect j__seq(state__checked)
  // Ferry.jsc:50:5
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

/// Ferry.jsc:53:3 `invariant Pass.cap`
pub fn invariant__cap(state: Pass) -> Bool {
  state.level <= 5
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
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
  Pass { owner: v0, level: v1 }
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

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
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
  State { keeper: v0, min_level: v1, arrivals: v2 }
}
