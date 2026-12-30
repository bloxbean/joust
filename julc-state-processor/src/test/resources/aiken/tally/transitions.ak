//// GENERATED from Tally.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Tally's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/bigmap as j__bigmap
use joust/context.{Ctx}
use t/aiken/tally/types.{State}

/// Tally.jsc:8:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, scores: j__bigmap.empty() }
}

/// Tally.jsc:12:3 `action bump(who: Key) only owner`
pub fn bump(state: State, who: ByteArray) -> State {
  expect or {
      check__key(who),
      fail @"#input:spend0.0",
    }
  let j__v1 = j__bigmap.get_int(state.scores, who, 0)
  expect j__seq(j__v1)
  let j__v2 = j__bigmap.set_int(state.scores, who, j__v1 + 1)
  expect j__seq(j__v2)
  State { owner: state.owner, scores: j__v2 }
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}
