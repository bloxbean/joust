//// GENERATED from Ledger.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Ledger's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/bigmap as j__bigmap
use joust/bytes
use joust/context.{Ctx}
use joust/map as jmap
use joust/math
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/ledger/types.{Closed, Open, Paused, State}

/// Ledger.jsc:25:3 `init(limits: Map<Key, Int>)`
pub fn init(limits: Pairs<ByteArray, Int>, ctx: Ctx) -> State {
  expect or {
      check__map__key__int(limits),
      fail @"#input:mint0.1",
    }
  // Ledger.jsc:26:5
  expect or {
      list.all(limits, fn(j__entry1) {
    let Pair(_k, v) = j__entry1
    v > 0
  }),
      fail @"limits must be positive",
    }
  State { admin: ctx.caller, phase: Open, limits: limits, balances: j__bigmap.empty(), supply: 0 }
}

/// Ledger.jsc:30:3 `action pause(reason: Bytes) only admin`
pub fn pause(state: State, reason: ByteArray) -> State {
  // Ledger.jsc:31:5
  expect or {
      state.phase == Open,
      fail @"not open",
    }
  // Ledger.jsc:32:5
  expect or {
      bytes.length(reason) <= 32,
      fail @"reason too long",
    }
  State { admin: state.admin, phase: Paused { reason: reason }, limits: state.limits, balances: state.balances, supply: state.supply }
}

/// Ledger.jsc:36:3 `action close(day: Int) only admin`
pub fn close(state: State, day: Int, ctx: Ctx) -> State {
  // Ledger.jsc:37:5
  expect when state.phase is {
    Closed { .. } -> {
      // Ledger.jsc:38:17
      expect or {
          False,
          fail @"already closed",
        }
      True
    }
    _ -> {
      True
    }
  }
  State { admin: state.admin, phase: Closed { day: day, by: ctx.caller }, limits: state.limits, balances: state.balances, supply: state.supply }
}

/// Ledger.jsc:44:3 `action setLimit(who: Key, limit: Int) only admin`
pub fn set_limit(state: State, who: ByteArray, limit: Int) -> State {
  expect or {
      check__key(who),
      fail @"#input:spend2.0",
    }
  // Ledger.jsc:45:5
  expect or {
      limit >= 0,
      fail @"a limit is not negative",
    }
  let j__v3 = if limit == 0 {
    jmap.delete(state.limits, who)
  } else {
    jmap.set(state.limits, who, limit)
  }
  expect j__seq(j__v3)
  State { admin: state.admin, phase: state.phase, limits: j__v3, balances: state.balances, supply: state.supply }
}

/// Ledger.jsc:50:3 `action mint(to: Key, amount: Int) only admin`
pub fn mint(state: State, to: ByteArray, amount: Int) -> State {
  expect or {
      check__key(to),
      fail @"#input:spend3.0",
    }
  // Ledger.jsc:51:5
  expect or {
      state.phase == Open,
      fail @"not open",
    }
  // Ledger.jsc:52:5
  expect or {
      amount > 0,
      fail @"amount must be positive",
    }
  // Ledger.jsc:53:5
  let cap = when jmap.get(state.limits, to) is {
    Some(j__some4) -> j__some4
    None -> 0
  }
  // Ledger.jsc:54:5
  let j__v5 = j__bigmap.get_int(state.balances, to, 0)
  expect j__seq(j__v5)
  expect or {
      (j__v5 + amount) <= cap,
      fail @"over the holder's limit",
    }
  let j__v6 = j__bigmap.get_int(state.balances, to, 0)
  expect j__seq(j__v6)
  let j__v7 = j__bigmap.set_int(state.balances, to, j__v6 + amount)
  expect j__seq(j__v7)
  State { admin: state.admin, phase: state.phase, limits: state.limits, balances: j__v7, supply: state.supply + amount }
}

/// Ledger.jsc:59:3 `action transfer(to: Key, amount: Int)`
pub fn transfer(state: State, to: ByteArray, amount: Int, ctx: Ctx) -> State {
  expect or {
      check__key(to),
      fail @"#input:spend4.0",
    }
  // Ledger.jsc:60:5
  expect or {
      amount > 0,
      fail @"amount must be positive",
    }
  // Ledger.jsc:61:5
  let j__v8 = j__bigmap.get_int(state.balances, ctx.caller, 0)
  expect j__seq(j__v8)
  let left = j__v8 - amount
  // Ledger.jsc:62:5
  expect or {
      left >= 0,
      fail @"insufficient balance",
    }
  let j__v9 = j__bigmap.set_int(state.balances, ctx.caller, left)
  expect j__seq(j__v9)
  let j__v10 = j__bigmap.set_int(state.balances, ctx.caller, left)
  expect j__seq(j__v10)
  let j__v11 = j__bigmap.get_int(j__v10, to, 0)
  expect j__seq(j__v11)
  let j__v12 = j__bigmap.set_int(j__v9, to, j__v11 + amount)
  expect j__seq(j__v12)
  State { admin: state.admin, phase: state.phase, limits: state.limits, balances: j__v12, supply: state.supply }
}

/// Ledger.jsc:66:3 `view balanceOf(who: Key): Int`
pub fn balance_of(state: State, who: ByteArray) -> Int {
  j__bigmap.get_int(state.balances, who, 0)
}

/// Ledger.jsc:68:3 `view limitOf(who: Key): Int`
pub fn limit_of(state: State, who: ByteArray) -> Int {
  when jmap.get(state.limits, who) is {
    Some(j__some14) -> j__some14
    None -> 0
  }
}

/// Ledger.jsc:70:3 `view phaseCode(): Int`
pub fn phase_code(state: State) -> Int {
  when state.phase is {
    Open -> 0
    Paused { reason } -> 1 + bytes.length(reason)
    Closed { day, .. } -> 100 + day
  }
}

/// Ledger.jsc:77:3 `destroy settle() only admin`
pub fn settle(state: State, ctx: Ctx) -> List<Payout> {
  // Ledger.jsc:78:5
  expect or {
      j__bigmap.is_empty(state.balances),
      fail @"tokens remain",
    }
  // Ledger.jsc:79:5
  let j__payouts21 = when state.phase is {
    Closed { by, .. } -> {
      // Ledger.jsc:81:9
      let j__amount15 = math.quot(ctx.balance, 2)
      expect or {
          j__amount15 >= 0,
          fail @"#pay:spend5.1",
        }
      let j__payouts16 = if j__amount15 == 0 {
          []
        } else {
          payout.add([], by, j__amount15)
        }
      // Ledger.jsc:82:9
      let j__amount17 = ctx.balance - math.quot(ctx.balance, 2)
      expect or {
          j__amount17 >= 0,
          fail @"#pay:spend5.2",
        }
      let j__payouts18 = if j__amount17 == 0 {
          j__payouts16
        } else {
          payout.add(j__payouts16, state.admin, j__amount17)
        }
      j__payouts18
    }
    _ -> {
      // Ledger.jsc:85:9
      let j__amount19 = ctx.balance
      expect or {
          j__amount19 >= 0,
          fail @"#pay:spend5.3",
        }
      let j__payouts20 = if j__amount19 == 0 {
          []
        } else {
          payout.add([], state.admin, j__amount19)
        }
      j__payouts20
    }
  }
  expect j__seq(j__payouts21)
  list.reverse(j__payouts21)
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Map<Key, Int> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__map__key__int(v: Data) -> Bool {
  jmap.keys_ok_data(v, fn(k) { builtin.length_of_bytearray(k) == 28 })
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}
