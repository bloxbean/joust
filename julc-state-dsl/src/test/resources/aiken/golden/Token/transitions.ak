//// GENERATED from Token.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Token's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/bigmap as j__bigmap
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/token/types.{State}

/// Token.jsc:10:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { admin: ctx.caller, supply: 0, balances: j__bigmap.empty() }
}

/// Token.jsc:15:3 `action mint(to: Key, amount: Int) only admin`
pub fn mint(state: State, to: ByteArray, amount: Int) -> State {
  expect or {
      check__key(to),
      fail @"#input:spend0.0",
    }
  // Token.jsc:16:5
  expect or {
      amount > 0,
      fail @"amount must be positive",
    }
  let j__v1 = j__bigmap.get_int(state.balances, to, 0)
  expect j__seq(j__v1)
  let j__v2 = j__bigmap.set_int(state.balances, to, j__v1 + amount)
  expect j__seq(j__v2)
  State { admin: state.admin, supply: state.supply + amount, balances: j__v2 }
}

/// Token.jsc:22:3 `action transfer(to: Key, amount: Int)`
pub fn transfer(state: State, to: ByteArray, amount: Int, ctx: Ctx) -> State {
  expect or {
      check__key(to),
      fail @"#input:spend1.0",
    }
  // Token.jsc:23:5
  expect or {
      amount > 0,
      fail @"amount must be positive",
    }
  // Token.jsc:24:5
  let j__v3 = j__bigmap.get_int(state.balances, ctx.caller, 0)
  expect j__seq(j__v3)
  let left = j__v3 - amount
  // Token.jsc:25:5
  expect or {
      left >= 0,
      fail @"insufficient balance",
    }
  let j__v4 = j__bigmap.set_int(state.balances, ctx.caller, left)
  expect j__seq(j__v4)
  let j__v5 = j__bigmap.set_int(state.balances, ctx.caller, left)
  expect j__seq(j__v5)
  let j__v6 = j__bigmap.get_int(j__v5, to, 0)
  expect j__seq(j__v6)
  let j__v7 = j__bigmap.set_int(j__v4, to, j__v6 + amount)
  expect j__seq(j__v7)
  State { admin: state.admin, supply: state.supply, balances: j__v7 }
}

/// Token.jsc:30:3 `action burn(amount: Int)`
pub fn burn(state: State, amount: Int, ctx: Ctx) -> State {
  // Token.jsc:31:5
  let j__v8 = j__bigmap.get_int(state.balances, ctx.caller, 0)
  expect j__seq(j__v8)
  let left = j__v8 - amount
  // Token.jsc:32:5
  expect or {
      (amount > 0) && (left >= 0),
      fail @"cannot burn that much",
    }
  let j__v9 = j__bigmap.set_int(state.balances, ctx.caller, left)
  expect j__seq(j__v9)
  State { admin: state.admin, supply: state.supply - amount, balances: j__v9 }
}

/// Token.jsc:37:3 `destroy close() only admin`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Token.jsc:38:5
  expect or {
      (state.supply == 0) && j__bigmap.is_empty(state.balances),
      fail @"tokens are still in circulation",
    }
  // Token.jsc:39:5
  let j__amount10 = ctx.balance
  expect or {
      j__amount10 >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts11 = if j__amount10 == 0 {
      []
    } else {
      payout.add([], state.admin, j__amount10)
    }
  j__payouts11
}

/// Token.jsc:42:3 `view balanceOf(holder: Key): Int`
pub fn balance_of(state: State, holder: ByteArray) -> Int {
  j__bigmap.get_int(state.balances, holder, 0)
}

/// Token.jsc:43:3 `view supply(): Int`
pub fn supply(state: State) -> Int {
  state.supply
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
