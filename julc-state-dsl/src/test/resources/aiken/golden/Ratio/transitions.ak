//// GENERATED from Ratio.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Ratio's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/math
use org/julclang/state/examples/dsl/ratio/types.{State}

/// Ratio.jsc:9:3 `init()`
pub fn init() -> State {
  State { total: 0, count: 1 }
}

/// Ratio.jsc:10:3 `action set(t: Int, c: Int) open`
pub fn set(_state: State, t: Int, c: Int) -> State {
  State { total: t, count: c }
}

/// Ratio.jsc:11:3 `invariant ratio`
pub fn invariant__ratio(state: State) -> Bool {
  let j__v1 = math.quot(state.total, state.count)
  expect j__seq(j__v1)
  j__v1 >= 0
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}
