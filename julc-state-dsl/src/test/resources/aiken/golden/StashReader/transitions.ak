//// GENERATED from StashReader.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StashReader's transitions: one function per init, action, destroy and view of the .jsc, in source order, each
//// with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The
//// validator re-runs them; authorisation and every transaction check live in the validator, as in the Java
//// lowering.

use aiken/builtin
use joust/value as jvalue
use org/julclang/state/examples/dsl/stash_reader/types.{Config, Stash_State, State}

/// StashReader.jsc:11:3 `init()`
pub fn init(_params: Config) -> State {
  State { n: 0 }
}

/// StashReader.jsc:15:3 `action peek() open`
pub fn peek(_state: State, _params: Config, got: Stash_State) -> State {
  expect or {
      check__stash__state(got),
      fail @"#read:spend0.1",
    }
  let got__checked = dec__stash__state(got, @"#read:spend0.1")
  expect j__seq(got__checked)
  State { n: got.n }
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Stash.State input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__stash__state(v: Data) -> Bool {
  check__value(builtin.head_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))
}

/// (generated) A Value input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__value(v: Data) -> Bool {
  !jvalue.is_empty(jvalue.from_data(v)) || builtin.null_list(builtin.un_map_data(v))
}

/// (generated) Decodes a Stash.State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__stash__state(d: Data, k: String) -> Stash_State {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = j__int(builtin.head_list(fs))
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = jvalue.to_wire(jvalue.from_data(builtin.head_list(f1)))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    builtin.null_list(f2),
    fail k,
  }
  Stash_State { n: v0, held: v1 }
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
