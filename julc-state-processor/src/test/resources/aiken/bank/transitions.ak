//// Test fixture: Bank's transitions (the Java twin's lowering, by hand).

use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/bank/types.{Account, State, Withdrawal}

pub fn init(withdraw_limit: Int, ctx: Ctx) -> State {
  State { admin: ctx.caller, paused: False, withdraw_limit }
}

pub fn set_paused(s__: State, paused: Bool) -> State {
  State { ..s__, paused: paused }
}

pub fn set_limit(s__: State, withdraw_limit: Int) -> State {
  expect or {
      withdraw_limit > 0,
      fail @"limit must be positive",
    }
  State { ..s__, withdraw_limit: withdraw_limit }
}

pub fn open(bank: State, ctx: Ctx) -> Account {
  expect or {
      !bank.paused,
      fail @"the bank is paused",
    }
  Account { owner: ctx.caller, balance: ctx.received }
}

pub fn deposit(s__: Account, ctx: Ctx) -> Account {
  expect or {
      ctx.received > 0,
      fail @"deposit must be positive",
    }
  Account { ..s__, balance: s__.balance + ctx.received }
}

pub fn withdraw(s__: Account, bank: State, amount: Int, _ctx: Ctx) -> Withdrawal {
  expect or {
      !bank.paused,
      fail @"the bank is paused",
    }
  expect or {
      amount > 0 && amount <= bank.withdraw_limit,
      fail @"amount outside the withdrawal limit",
    }
  expect or {
      amount <= s__.balance,
      fail @"insufficient balance",
    }
  Withdrawal {
    state: Account { ..s__, balance: s__.balance - amount },
    payouts: payout.add(payout.none(), s__.owner, amount),
  }
}

pub fn close(s__: Account, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), s__.owner, ctx.balance)
}

pub fn paused(s__: State) -> Bool {
  s__.paused
}
