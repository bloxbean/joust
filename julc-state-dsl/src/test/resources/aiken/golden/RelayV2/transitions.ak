//// GENERATED from RelayV2.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// RelayV2's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/relay_v2/types.{Config, Oracle_State, RelayV1_State, State}

/// RelayV2.jsc:14:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { admin: ctx.caller, successor: #"", count: 0 }
}

/// RelayV2.jsc:18:3 `init migrate from params.previous(old: RelayV1.State)`
pub fn migrate(params: Config, old: RelayV1_State) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint3.0",
    }
  expect or {
      check__relay_v1__state(old),
      fail @"#old:mint3.1",
    }
  let old__checked = dec__relay_v1__state(old, @"#old:mint3.1")
  expect j__seq(old__checked)
  State { admin: old.admin, successor: #"", count: old.count }
}

/// RelayV2.jsc:22:3 `action tick() batched`
pub fn tick(state: State, _ctx: Ctx) -> State {
  State { admin: state.admin, successor: state.successor, count: state.count + 1 }
}

/// RelayV2.jsc:26:3 `action peek() open`
pub fn peek(state: State, _params: Config, latest: Oracle_State) -> State {
  expect or {
      check__oracle__state(latest),
      fail @"#read:spend1.1",
    }
  let latest__checked = dec__oracle__state(latest, @"#read:spend1.1")
  expect j__seq(latest__checked)
  State { admin: state.admin, successor: state.successor, count: latest.price }
}

/// RelayV2.jsc:30:3 `action setSuccessor(next: Bytes) only admin`
pub fn set_successor(state: State, next: ByteArray) -> State {
  // RelayV2.jsc:31:5
  expect or {
      state.successor == #"",
      fail @"the successor is set once",
    }
  State { admin: state.admin, successor: next, count: state.count }
}

/// RelayV2.jsc:35:3 `destroy upgrade() only admin migrates successor`
pub fn upgrade(_state: State, _ctx: Ctx) -> List<Payout> {
  []
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) A Hash input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}

/// (generated) A RelayV1.State input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__relay_v1__state(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) Decodes a RelayV1.State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__relay_v1__state(d: Data, k: String) -> RelayV1_State {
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
  let v2 = j__int(builtin.head_list(f2))
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    builtin.null_list(f3),
    fail k,
  }
  RelayV1_State { admin: v0, successor: v1, count: v2 }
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

/// (generated) An ByteArray leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__bytes(d: Data) -> ByteArray {
  if builtin.choose_data(d, False, False, False, False, True) {
    builtin.un_b_data(d)
  } else {
    fail
  }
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

/// (generated) A Oracle.State input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__oracle__state(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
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
