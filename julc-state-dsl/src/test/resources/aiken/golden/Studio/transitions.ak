//// GENERATED from Studio.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Studio's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/collection/list
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/studio/types.{Pass, Seat, State}

/// Studio.jsc:13:3 `init(fee: Int)`
pub fn init(fee: Int, ctx: Ctx) -> State {
  // Studio.jsc:14:5
  expect or {
      fee >= 1000000,
      fail @"a fee of at least 1 ADA",
    }
  State { host: ctx.caller, is_open: True, fee: fee }
}

/// Studio.jsc:18:3 `action setOpen(nowOpen: Bool) only host`
pub fn set_open(state: State, now_open: Bool) -> State {
  State { host: state.host, is_open: now_open, fee: state.fee }
}

/// Studio.jsc:23:3 `owned init Seat.book(s: shared, row: Int) payable`
pub fn book(s: State, row: Int, ctx: Ctx) -> Seat {
  // Studio.jsc:24:5
  expect or {
      s.is_open,
      fail @"the studio is closed",
    }
  // Studio.jsc:25:5
  expect or {
      row > 0,
      fail @"rows start at 1",
    }
  // Studio.jsc:26:5
  expect or {
      ctx.received >= s.fee,
      fail @"a seat costs the fee",
    }
  Seat { holder: ctx.caller, row: row }
}

/// Studio.jsc:30:3 `owned action Seat.change(newRow: Int) only holder`
pub fn change(state: Seat, new_row: Int) -> Seat {
  // Studio.jsc:31:5
  expect or {
      new_row > 0,
      fail @"rows start at 1",
    }
  Seat { holder: state.holder, row: new_row }
}

/// Studio.jsc:36:3 `owned destroy Seat.release(s: shared) payable only holder`
pub fn release(state: Seat, s: State, ctx: Ctx) -> List<Payout> {
  // Studio.jsc:37:5
  expect or {
      ctx.received == s.fee,
      fail @"the release costs the fee",
    }
  // Studio.jsc:38:5
  let j__amount1 = ctx.received
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], s.host, j__amount1)
    }
  // Studio.jsc:39:5
  let j__amount3 = ctx.balance
  expect or {
      j__amount3 >= 0,
      fail @"#pay:spend3.2",
    }
  let j__payouts4 = if j__amount3 == 0 {
      j__payouts2
    } else {
      payout.add(j__payouts2, state.holder, j__amount3)
    }
  list.reverse(j__payouts4)
}

/// Studio.jsc:43:3 `owned destroy Seat.leave() only holder`
pub fn leave(state: Seat, ctx: Ctx) -> List<Payout> {
  // Studio.jsc:44:5
  let j__amount5 = ctx.balance
  expect or {
      j__amount5 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts6 = if j__amount5 == 0 {
      []
    } else {
      payout.add([], state.holder, j__amount5)
    }
  j__payouts6
}

/// Studio.jsc:48:3 `owned init Pass.issue(s: shared)`
pub fn issue(s: State, ctx: Ctx) -> Pass {
  // Studio.jsc:49:5
  expect or {
      s.is_open,
      fail @"the studio is closed",
    }
  Pass { holder: ctx.caller, level: 1 }
}

/// Studio.jsc:53:3 `owned action Pass.raise() only holder`
pub fn raise(state: Pass) -> Pass {
  // Studio.jsc:54:5
  expect or {
      state.level < 3,
      fail @"the top level is 3",
    }
  Pass { holder: state.holder, level: state.level + 1 }
}

/// Studio.jsc:58:3 `owned destroy Pass.surrender() only holder`
pub fn surrender(state: Pass, ctx: Ctx) -> List<Payout> {
  // Studio.jsc:59:5
  let j__amount7 = ctx.balance
  expect or {
      j__amount7 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts8 = if j__amount7 == 0 {
      []
    } else {
      payout.add([], state.holder, j__amount7)
    }
  j__payouts8
}

/// Studio.jsc:65:3 `owned destroy Seat.tip(s: shared) payable open`
pub fn tip(_state: Seat, s: State, ctx: Ctx) -> List<Payout> {
  // Studio.jsc:66:5
  let j__amount9 = ctx.received
  expect or {
      j__amount9 >= 0,
      fail @"#pay:spend6.1",
    }
  let j__payouts10 = if j__amount9 == 0 {
      []
    } else {
      payout.add([], s.host, j__amount9)
    }
  j__payouts10
}

/// Studio.jsc:69:3 `view isOpen(): Bool`
pub fn is_open(state: State) -> Bool {
  state.is_open
}
