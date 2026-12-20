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
  let state__checked = dec__card(state, @"#state:spend0.1")
  expect j__seq(state__checked)
  Card { owner: state.owner, vouched: state.vouched + 1 }
}

/// Vouch.jsc:25:3 `owned destroy Card.tear() only owner`
pub fn tear(state: Card, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__card(state, @"#state:spend1.1")
  expect j__seq(state__checked)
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

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Config) -> Bool {
  check__list__key(v.keys)
}

/// (generated) A List<Key> input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: List<ByteArray>) -> Bool {
  list.all(v, fn(x) { check__key(x) })
}

/// (generated) A Key input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
}

/// (generated) Decodes a Card checked input, failing with k on another shape (ADR-0018 D5).
fn dec__card(d: Data, k: String) -> Card {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = dec__key(builtin.head_list(fs), k)
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = j__int(builtin.head_list(f1))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    builtin.null_list(f2),
    fail k,
  }
  Card { owner: v0, vouched: v1 }
}

/// (generated) Decodes a Key checked input, failing with k on another shape (ADR-0018 D5).
fn dec__key(d: Data, k: String) -> ByteArray {
  let b = builtin.un_b_data(d)
  expect or {
    builtin.length_of_bytearray(b) == 28,
    fail k,
  }
  b
}

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}
