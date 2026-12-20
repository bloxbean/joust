//// GENERATED from Pot.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Pot's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/context.{Ctx}
use joust/funds.{Funds}
use joust/payout.{Payout}
use joust/value as jvalue
use org/julclang/state/examples/dsl/pot/types.{State}

/// Pot.jsc:10:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, collected: 0, deposits: 0 }
}

/// Pot.jsc:15:3 `action collect() receives`
pub fn collect(state: State, _ctx: Ctx, funds: Funds) -> State {
  // Pot.jsc:16:5
  let got = list.foldl(funds.deposits, 0, fn(d, acc) {
    let j__v1 = jvalue.lovelace_of(d.value)
    expect j__seq(j__v1)
    acc + j__v1
  })
  expect j__seq(got)
  // Pot.jsc:17:5
  expect or {
      got > 0,
      fail @"nothing deposited",
    }
  State { owner: state.owner, collected: state.collected + got, deposits: state.deposits + list.length(funds.deposits) }
}

/// Pot.jsc:22:3 `action handOver(newOwner: Key) only owner`
pub fn hand_over(state: State, new_owner: ByteArray) -> State {
  expect or {
      check__key(new_owner),
      fail @"#input:spend1.0",
    }
  State { owner: new_owner, collected: state.collected, deposits: state.deposits }
}

/// Pot.jsc:26:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Pot.jsc:27:5
  let j__amount2 = ctx.balance
  expect or {
      j__amount2 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts3 = if j__amount2 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount2)
    }
  j__payouts3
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
