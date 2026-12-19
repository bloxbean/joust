//// GENERATED from Guards.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Guards's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/math
use org/julclang/state/examples/dsl/guards/types.{State}

/// Guards.jsc:9:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, n: 0 }
}

/// Guards.jsc:13:3 `action set(d: Int)`
pub fn set(state: State, d: Int) -> State {
  let j__v2 = if d == 0 {
    0
  } else {
    let j__v1 = math.quot(100, d)
    expect j__v1 == j__v1
    j__v1
  }
  expect j__v2 == j__v2
  State { owner: state.owner, n: j__v2 }
}

/// Guards.jsc:17:3 `action check(d: Int)`
pub fn check(state: State, d: Int) -> State {
  // Guards.jsc:18:5
  let j__v4 = if d == 0 {
    True
  } else {
    let j__v3 = math.quot(100, d)
    expect j__v3 == j__v3
    j__v3 > 1
  }
  expect j__v4 == j__v4
  expect or {
      j__v4,
      fail @"d too large",
    }
  State { owner: state.owner, n: d }
}
