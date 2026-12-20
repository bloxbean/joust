//// GENERATED from StashReader.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StashReader's transitions: one function per init, action, destroy and view of the .jsc, in source order, each
//// with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The
//// validator re-runs them; authorisation and every transaction check live in the validator, as in the Java
//// lowering.

use joust/value.{Value} as jvalue
use org/julclang/state/examples/dsl/stash_reader/types.{Config, Stash_State, State}

/// StashReader.jsc:11:3 `init()`
pub fn init(_params: Config) -> State {
  State { n: 0 }
}

/// StashReader.jsc:15:3 `action peek() open`
pub fn peek(_state: State, _params: Config, got: Stash_State) -> State {
  expect or {
      check__stash__state(got),
      fail @"#read:spend0.1",
    }
  State { n: got.n }
}

/// (generated) A Stash.State input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__stash__state(v: Stash_State) -> Bool {
  check__value(v.held)
}

/// (generated) A Value input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__value(v: Value) -> Bool {
  !jvalue.is_empty(jvalue.from_data(jvalue.data(v))) || jvalue.is_empty(v)
}
