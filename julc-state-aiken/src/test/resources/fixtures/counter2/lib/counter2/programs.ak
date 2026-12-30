//// Test fixture: Counter2.jsc as the Aiken emitter would write it (hand-written in the spike, spike/aiken-counter),
//// built against the shipped JOUST support library.
////
//// Counter2's transition programs for the runtime engine (ADR-0015 D3, ADR-0020): one function per init, action and
//// destroy, each exported on its own (`aiken export`) with the engine's ABI, the one TransitionsGenerator's programs
//// have. Four Data arguments (the target's value, the instance state for shared reads, the arguments as
//// `Constr 0 [args in declaration order]`, the Ctx), and a `Step` result. With these, the engine runs the code the chain
//// runs, as it does for a JuLC-compiled contract.

use counter2/transitions
use counter2/types.{State}
use joust/context.{Ctx}
use joust/payout.{Payout}

/// A transition program's result: `Constr 0 [next, payouts]`, `next` being `Some(value)` or `None` (the instance ends).
pub type Step {
  next: Option<State>,
  payouts: List<Payout>,
}

/// The arguments of a call without arguments: `Constr 0 []`.
pub type NoArgs {
  NoArgs
}

/// `increment`'s arguments: `Constr 0 [I by]`.
pub type IncrementArgs {
  by: Int,
}

pub fn init(_target: Data, _shared: Data, _args: NoArgs, ctx: Ctx) -> Step {
  Step { next: Some(transitions.init(ctx)), payouts: [] }
}

pub fn increment(
  target: State,
  _shared: Data,
  args: IncrementArgs,
  _ctx: Data,
) -> Step {
  Step { next: Some(transitions.increment(target, args.by)), payouts: [] }
}

pub fn reset(target: State, _shared: Data, _args: NoArgs, _ctx: Data) -> Step {
  Step { next: Some(transitions.reset(target)), payouts: [] }
}

pub fn close(target: State, _shared: Data, _args: NoArgs, ctx: Ctx) -> Step {
  Step { next: None, payouts: transitions.close(target, ctx) }
}
