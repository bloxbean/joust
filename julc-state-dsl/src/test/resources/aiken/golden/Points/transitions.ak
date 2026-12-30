//// GENERATED from Points.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Points's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/bigmap as j__bigmap
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/points/types.{State}

/// Points.jsc:8:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { admin: ctx.caller, supply: 0, points: j__bigmap.empty() }
}

/// Points.jsc:12:3 `action award(to: Key, n: Int) only admin`
pub fn award(state: State, to: ByteArray, n: Int) -> State {
  expect or {
      check__key(to),
      fail @"#input:spend0.0",
    }
  // Points.jsc:13:5
  expect or {
      n > 0,
      fail @"award a positive amount",
    }
  let j__v1 = j__bigmap.get_int(state.points, to, 0)
  expect j__seq(j__v1)
  let j__v2 = j__bigmap.set_int(state.points, to, j__v1 + n)
  expect j__seq(j__v2)
  State { admin: state.admin, supply: state.supply + n, points: j__v2 }
}

/// Points.jsc:18:3 `action spend(n: Int)`
pub fn spend(state: State, n: Int, ctx: Ctx) -> State {
  // Points.jsc:19:5
  let have = j__bigmap.get_int(state.points, ctx.caller, 0)
  expect j__seq(have)
  // Points.jsc:20:5
  expect or {
      (n > 0) && (have >= n),
      fail @"not enough points",
    }
  let j__v4 = if have == n {
    0
  } else {
    let j__v3 = j__bigmap.get_int(state.points, ctx.caller, 0)
    expect j__seq(j__v3)
    j__v3 - n
  }
  expect j__seq(j__v4)
  let j__v5 = j__bigmap.set_int(state.points, ctx.caller, j__v4)
  expect j__seq(j__v5)
  State { admin: state.admin, supply: state.supply - n, points: j__v5 }
}

/// Points.jsc:24:3 `action give(to: Key, n: Int)`
pub fn give(state: State, to: ByteArray, n: Int, ctx: Ctx) -> State {
  expect or {
      check__key(to),
      fail @"#input:spend2.0",
    }
  // Points.jsc:25:5
  let j__v7 = if n > 0 {
    let j__v6 = j__bigmap.get_int(state.points, ctx.caller, 0)
    expect j__seq(j__v6)
    j__v6 >= n
  } else {
    False
  }
  expect j__seq(j__v7)
  expect or {
      j__v7,
      fail @"not enough points",
    }
  // Points.jsc:26:5
  let j__v8 = j__bigmap.get_int(state.points, ctx.caller, 0)
  expect j__seq(j__v8)
  let points1 = j__v8 - n
  let j__v9 = j__bigmap.set_int(state.points, ctx.caller, points1)
  expect j__seq(j__v9)
  let j__v11 = if to == ctx.caller {
    points1
  } else {
    j__bigmap.get_int(state.points, to, 0)
  }
  expect j__seq(j__v11)
  let j__v12 = j__bigmap.set_int(j__v9, to, j__v11 + n)
  expect j__seq(j__v12)
  State { admin: state.admin, supply: state.supply, points: j__v12 }
}

/// Points.jsc:30:3 `destroy close() only admin`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Points.jsc:31:5
  expect or {
      (state.supply == 0) && j__bigmap.is_empty(state.points),
      fail @"points are still out",
    }
  // Points.jsc:32:5
  let j__amount13 = ctx.balance
  expect or {
      j__amount13 >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts14 = if j__amount13 == 0 {
      []
    } else {
      payout.add([], state.admin, j__amount13)
    }
  j__payouts14
}

/// Points.jsc:35:3 `view pointsOf(who: Key): Int`
pub fn points_of(state: State, who: ByteArray) -> Int {
  j__bigmap.get_int(state.points, who, 0)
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
