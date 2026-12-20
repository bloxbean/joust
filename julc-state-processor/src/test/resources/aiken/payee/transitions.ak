//// Test fixture: Payee's transitions (the Java twin's lowering, by hand).

use cardano/address.{Address}
use joust/context.{Ctx}
use joust/map
use joust/payout.{Payout}
use t/aiken/payee/types.{Config, State}

pub fn init(_params__: Config, to: Address, ctx: Ctx) -> State {
  State { owner: ctx.caller, to, credits: [] }
}

pub fn redirect(s__: State, to: Address) -> State {
  State { ..s__, to }
}

pub fn credit(s__: State, params__: Config, who: ByteArray, n: Int) -> State {
  expect or {
      n <= params__.cap,
      fail @"over the cap",
    }
  // JulcMap's delete(k).insert(k, v): the key moves to the front.
  State { ..s__, credits: [Pair(who, n), ..map.delete(s__.credits, who)] }
}

pub fn close(s__: State, ctx: Ctx) -> List<Payout> {
  [Payout { to: s__.owner, lovelace: ctx.balance }]
}
