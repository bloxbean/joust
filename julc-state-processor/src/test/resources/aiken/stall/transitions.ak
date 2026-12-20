//// Test fixture: Stall's transitions (the Java twin's lowering, by hand).

use joust/context.{Ctx}
use joust/funds.{Deposit}
use joust/payout.{Payout}
use joust/value
use t/aiken/stall/types.{Config, Sale, State}

pub fn init(params__: Config, ctx: Ctx) -> State {
  expect or {
      params__.fee_bps > 0 && params__.fee_bps < 10000,
      fail @"fee in (0, 100%)",
    }
  State { owner: ctx.caller, sales: 0 }
}

pub fn sell(s__: State, params__: Config, price: Int, ctx: Ctx) -> Sale {
  expect or {
      ctx.received == price && price >= 2000000,
      fail @"pay exactly the price, at least 2 ADA",
    }
  let fee = price * params__.fee_bps / 10000
  expect or {
      fee >= 1,
      fail @"the fee rounds to zero",
    }
  let memo: Data = ctx.caller
  Sale {
    state: State { owner: s__.owner, sales: s__.sales + price - fee },
    deposits: [
      Deposit {
        policy: params__.pot.policy,
        instance: params__.pot.instance,
        value: value.lovelace(fee),
        memo,
      },
    ],
  }
}

pub fn close(s__: State, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), s__.owner, ctx.balance)
}
