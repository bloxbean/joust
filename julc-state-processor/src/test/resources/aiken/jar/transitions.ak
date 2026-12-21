//// Test fixture: Jar's transitions (the Java twin's lowering, by hand).

use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/jar/types.{Sale, State}

pub fn init(price: Int, step: Int, ctx: Ctx) -> State {
  expect or {
      price > 0 && step >= 0,
      fail @"bad pricing",
    }
  State { admin: ctx.caller, donated: 0, sold: 0, price, step }
}

pub fn donate(s: State, memo: Int, ctx: Ctx) -> State {
  expect or {
      ctx.received >= 1000000,
      fail @"donate at least 1 ADA",
    }
  expect or {
      memo >= 0,
      fail @"memo must not be negative",
    }
  State { ..s, donated: s.donated + ctx.received }
}

pub fn withdraw(s: State, amount: Int, ctx: Ctx) -> Sale {
  expect or {
      amount > 0 && amount <= ctx.balance,
      fail @"bad amount",
    }
  Sale { state: s, payouts: payout.add(payout.none(), s.admin, amount) }
}

pub fn close(s: State, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), s.admin, ctx.balance)
}
