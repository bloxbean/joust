//// Test fixture: Feed's transitions, each failing its `require` as the Java twin does.

use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/feed/types.{State}

pub fn init(publisher: ByteArray, price: Int) -> State {
  expect or {
      price > 0,
      fail @"price must be positive",
    }
  State { publisher, price }
}

pub fn post(state: State, new_price: Int) -> State {
  expect or {
      new_price > 0,
      fail @"price must be positive",
    }
  State { ..state, price: new_price }
}

pub fn close(state: State, amount: Int, ctx: Ctx) -> List<Payout> {
  expect or {
      amount > 0,
      fail @"amount must be positive",
    }
  payout.add(payout.none(), state.publisher, ctx.balance)
}
