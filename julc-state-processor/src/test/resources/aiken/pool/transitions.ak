//// Test fixture: Pool's transitions (the Java twin's lowering, by hand).

use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/pool/types.{Sale, State}

pub fn init(price: Int, step: Int, ctx: Ctx) -> State {
  expect or {
      price > 0 && step >= 0,
      fail @"bad pricing",
    }
  State { admin: ctx.caller, donated: 0, sold: 0, price, step }
}

pub fn donate(s: State, ctx: Ctx) -> State {
  expect or {
      ctx.received >= 1000000,
      fail @"donate at least 1 ADA",
    }
  State { ..s, donated: s.donated + ctx.received }
}

pub fn buy(s: State, max_price: Int, ctx: Ctx) -> Sale {
  expect or {
      s.price <= max_price,
      fail @"price above the buyer's bound",
    }
  expect or {
      ctx.received >= s.price,
      fail @"pays less than the price",
    }
  let change = ctx.received - s.price
  let next = State { ..s, sold: s.sold + 1, price: s.price + s.step }
  if change > 0 {
    Sale { state: next, payouts: payout.add(payout.none(), ctx.caller, change) }
  } else {
    Sale { state: next, payouts: payout.none() }
  }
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
