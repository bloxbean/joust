//// GENERATED from Guards.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Guards's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/context.{Ctx}
use org/julclang/state/examples/dsl/guards/types.{State}

/// Guards.jsc:9:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, n: 0 }
}

/// Guards.jsc:13:3 `action set(d: Int)`
pub fn set(state: State, d: Int) -> State {
  State { owner: state.owner, n: if d == 0 {
    0
  } else {
    builtin.quotient_integer(100, d)
  } }
}

/// Guards.jsc:17:3 `action check(d: Int)`
pub fn check(state: State, d: Int) -> State {
  // Guards.jsc:18:5
  expect or {
      (d == 0) || (builtin.quotient_integer(100, d) > 1),
      fail @"d too large",
    }
  State { owner: state.owner, n: d }
}
