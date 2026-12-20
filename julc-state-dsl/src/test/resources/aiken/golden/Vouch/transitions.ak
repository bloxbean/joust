//// GENERATED from Vouch.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Vouch's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/vouch/types.{Card, Config, State}

/// Vouch.jsc:12:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { host: ctx.caller, vouches: 0 }
}

/// Vouch.jsc:16:3 `owned init Card.make(v: shared)`
pub fn make(_v: State, ctx: Ctx) -> Card {
  Card { owner: ctx.caller, vouched: 0 }
}

/// Vouch.jsc:21:3 `owned action Card.endorse() quorum params.keys params.threshold`
pub fn endorse(state: Card) -> Card {
  Card { owner: state.owner, vouched: state.vouched + 1 }
}

/// Vouch.jsc:25:3 `owned destroy Card.tear() only owner`
pub fn tear(state: Card, ctx: Ctx) -> List<Payout> {
  // Vouch.jsc:26:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__list__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) A List<Key> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: Data) -> Bool {
  list.all(builtin.un_list_data(v), fn(x) { check__key(x) })
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}
