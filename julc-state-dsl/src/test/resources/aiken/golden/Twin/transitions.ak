//// GENERATED from Twin.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Twin's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/twin/types.{Inner, O, State}

/// Twin.jsc:13:3 `init(tag: Bytes)`
pub fn init(tag: ByteArray, ctx: Ctx) -> State {
  State { tag: tag, inner: Inner { owner: ctx.caller, n: 0 } }
}

/// Twin.jsc:18:3 `action touch() open`
pub fn touch(state: State) -> State {
  state
}

/// Twin.jsc:22:3 `owned init O.make(t: shared)`
pub fn make(_t: State, ctx: Ctx) -> O {
  O { owner: ctx.caller, n: 0 }
}

/// Twin.jsc:26:3 `owned action O.inc() only owner`
pub fn inc(state: O) -> O {
  O { owner: state.owner, n: state.n + 1 }
}

/// Twin.jsc:30:3 `owned destroy O.end() only owner`
pub fn end(state: O, ctx: Ctx) -> List<Payout> {
  // Twin.jsc:31:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}
