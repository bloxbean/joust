//// GENERATED from TwinReader.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// TwinReader's transitions: one function per init, action, destroy and view of the .jsc, in source order, each
//// with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The
//// validator re-runs them; authorisation and every transaction check live in the validator, as in the Java
//// lowering.

use aiken/builtin
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/twin_reader/types.{Config, State, Twin_Inner, Twin_State}

/// TwinReader.jsc:12:3 `init()`
pub fn init(_params: Config, ctx: Ctx) -> State {
  State { host: ctx.caller, seen: 0 }
}

/// TwinReader.jsc:17:3 `action look() open`
pub fn look(state: State, _params: Config, t: Twin_State) -> State {
  expect or {
      check__twin__state(t),
      fail @"#read:spend0.1",
    }
  State { host: state.host, seen: t.inner.n }
}

/// TwinReader.jsc:21:3 `destroy close() only host`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // TwinReader.jsc:22:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.host, j__amount1)
    }
  j__payouts2
}

/// (generated) A Twin.State input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__twin__state(v: Twin_State) -> Bool {
  check__twin__inner(v.inner)
}

/// (generated) A Twin.Inner input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__twin__inner(v: Twin_Inner) -> Bool {
  check__key(v.owner)
}

/// (generated) A Key input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
}
