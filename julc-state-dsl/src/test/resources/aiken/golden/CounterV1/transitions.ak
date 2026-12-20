//// GENERATED from CounterV1.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// CounterV1's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/counter_v1/types.{State}

/// CounterV1.jsc:10:3 `init() payable`
pub fn init(ctx: Ctx) -> State {
  State { admin: ctx.caller, successor: #"", count: 0 }
}

/// CounterV1.jsc:14:3 `action increment()`
pub fn increment(state: State) -> State {
  State { admin: state.admin, successor: state.successor, count: state.count + 1 }
}

/// CounterV1.jsc:18:3 `action setSuccessor(newSuccessor: Bytes) only admin`
pub fn set_successor(state: State, new_successor: ByteArray) -> State {
  State { admin: state.admin, successor: new_successor, count: state.count }
}

/// CounterV1.jsc:23:3 `destroy upgrade() only admin migrates successor`
pub fn upgrade(_state: State, _ctx: Ctx) -> List<Payout> {
  []
}
