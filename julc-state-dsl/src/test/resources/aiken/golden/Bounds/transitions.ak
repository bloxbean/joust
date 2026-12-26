//// GENERATED from Bounds.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Bounds's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/bigmap as j__bigmap
use joust/context.{Ctx}
use joust/math
use org/julclang/state/examples/dsl/bounds/types.{State}

/// Bounds.jsc:12:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, m: j__bigmap.empty() }
}

/// Bounds.jsc:17:3 `action write(e: Int, d: Int)`
pub fn write(state: State, e: Int, d: Int) -> State {
  let j__v1 = math.pow(2, 1024)
  expect j__seq(j__v1)
  let j__v2 = math.pow(j__v1, e)
  expect j__seq(j__v2)
  let j__v3 = j__bigmap.set_int_key(state.m, #"6b", j__v2 - d)
  expect j__seq(j__v3)
  State { owner: state.owner, m: j__v3 }
}

/// Bounds.jsc:22:3 `action discarded(e: Int, d: Int)`
pub fn discarded(state: State, e: Int, d: Int) -> State {
  let j__v4 = math.pow(2, 1024)
  expect j__seq(j__v4)
  let j__v5 = math.pow(j__v4, e)
  expect j__seq(j__v5)
  let j__v6 = j__bigmap.set_int_key(state.m, #"626967", j__v5 - d)
  expect j__seq(j__v6)
  let j__v7 = j__bigmap.get_int(j__v6, #"6b", 0)
  expect j__seq(j__v7)
  let j__v8 = j__bigmap.set_int_key(state.m, #"6b", j__v7 + 1)
  expect j__seq(j__v8)
  State { owner: state.owner, m: j__v8 }
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}
