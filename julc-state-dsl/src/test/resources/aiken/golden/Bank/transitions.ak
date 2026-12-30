//// GENERATED from Bank.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Bank's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/bank/types.{Account, AccountOutcome, State}

/// Bank.jsc:13:3 `init(withdrawLimit: Int)`
pub fn init(withdraw_limit: Int, ctx: Ctx) -> State {
  State { admin: ctx.caller, paused: False, withdraw_limit: withdraw_limit }
}

/// Bank.jsc:17:3 `action setPaused(pause: Bool) only admin`
pub fn set_paused(state: State, pause: Bool) -> State {
  State { admin: state.admin, paused: pause, withdraw_limit: state.withdraw_limit }
}

/// Bank.jsc:21:3 `action setLimit(limit: Int) only admin`
pub fn set_limit(state: State, limit: Int) -> State {
  // Bank.jsc:22:5
  expect or {
      limit > 0,
      fail @"limit must be positive",
    }
  State { admin: state.admin, paused: state.paused, withdraw_limit: limit }
}

/// Bank.jsc:27:3 `owned init Account.open(bank: shared) payable`
pub fn open(bank: State, ctx: Ctx) -> Account {
  // Bank.jsc:28:5
  expect or {
      !bank.paused,
      fail @"the bank is paused",
    }
  Account { owner: ctx.caller, saved: ctx.received }
}

/// Bank.jsc:32:3 `owned action Account.deposit() payable only owner`
pub fn deposit(state: Account, ctx: Ctx) -> Account {
  // Bank.jsc:33:5
  expect or {
      ctx.received > 0,
      fail @"deposit must be positive",
    }
  Account { owner: state.owner, saved: state.saved + ctx.received }
}

/// Bank.jsc:38:3 `owned action Account.withdraw(bank: shared, amount: Int) only owner`
pub fn withdraw(state: Account, bank: State, amount: Int, _ctx: Ctx) -> AccountOutcome {
  // Bank.jsc:39:5
  expect or {
      !bank.paused,
      fail @"the bank is paused",
    }
  // Bank.jsc:40:5
  expect or {
      (amount > 0) && (amount <= bank.withdraw_limit),
      fail @"amount outside the withdrawal limit",
    }
  // Bank.jsc:41:5
  expect or {
      amount <= state.saved,
      fail @"insufficient balance",
    }
  // Bank.jsc:42:5
  expect or {
      amount >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts1 = if amount == 0 {
      []
    } else {
      payout.add([], state.owner, amount)
    }
  AccountOutcome { state: Account { owner: state.owner, saved: state.saved - amount }, payouts: j__payouts1 }
}

/// Bank.jsc:47:3 `owned destroy Account.close() only owner`
pub fn close(state: Account, ctx: Ctx) -> List<Payout> {
  // Bank.jsc:48:5
  let j__amount2 = ctx.balance
  expect or {
      j__amount2 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts3 = if j__amount2 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount2)
    }
  j__payouts3
}

/// Bank.jsc:51:3 `view paused(): Bool`
pub fn paused(state: State) -> Bool {
  state.paused
}
