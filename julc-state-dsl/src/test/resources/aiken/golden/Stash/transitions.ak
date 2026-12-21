//// GENERATED from Stash.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Stash's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/value as jvalue
use org/julclang/state/examples/dsl/stash/types.{Config, State}

/// Stash.jsc:12:3 `init()`
pub fn init(params: Config) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  let params__v = jvalue.to_wire(jvalue.from_data(params.v))
  expect j__seq(params__v)
  let params__h = dec__key(params.h, @"#params:mint0.0")
  expect j__seq(params__h)
  let j__v1 = jvalue.from_wire(params.v)
  expect j__seq(j__v1)
  let j__v2 = jvalue.asset(params.h, #"01", 1)
  expect j__seq(j__v2)
  let j__v3 = jvalue.add(j__v1, j__v2)
  expect j__seq(j__v3)
  State { n: 7, held: jvalue.to_wire(j__v3) }
}

/// Stash.jsc:16:3 `action stay() open`
pub fn stay(state: State) -> State {
  state
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__value(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v)))) && check__key(builtin.head_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))
}

/// (generated) A Value input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__value(v: Data) -> Bool {
  !jvalue.is_empty(jvalue.from_data(v)) || builtin.null_list(builtin.un_map_data(v))
}

/// (generated) A Hash input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}

/// (generated) Decodes a Hash checked input, failing with k on another shape (ADR-0018 D5).
fn dec__key(d: Data, k: String) -> ByteArray {
  let b = builtin.un_b_data(d)
  expect or {
    builtin.length_of_bytearray(b) == 28,
    fail k,
  }
  b
}
