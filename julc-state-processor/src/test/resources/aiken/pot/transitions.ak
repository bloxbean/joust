//// Test fixture: Pot's transitions (the Java twin's lowering, by hand).

use aiken/collection/list
use joust/context.{Ctx}
use joust/funds.{Funds}
use joust/payout.{Payout}
use joust/value
use t/aiken/pot/types.{State}

pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, collected: 0, deposits: 0 }
}

pub fn collect(s__: State, _ctx: Ctx, funds: Funds) -> State {
  let got =
    list.foldl(funds.deposits, 0, fn(d, total) { total + value.lovelace_of(d.value) })
  expect or {
      got > 0,
      fail @"nothing deposited",
    }
  State {
    owner: s__.owner,
    collected: s__.collected + got,
    deposits: s__.deposits + list.length(funds.deposits),
  }
}

pub fn hand_over(s__: State, new_owner: ByteArray) -> State {
  State { ..s__, owner: new_owner }
}

pub fn close(s__: State, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), s__.owner, ctx.balance)
}
