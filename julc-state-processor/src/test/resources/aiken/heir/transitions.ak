//// Test fixture: Heir's transitions (the Java twin's lowering, by hand).

use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/heir/types.{Config, Elder_State, State}

pub fn open(_params: Config, ctx: Ctx) -> State {
  State { admin: ctx.caller, count: 0, bonus: 0 }
}

pub fn adopt(_params: Config, old: Elder_State, bonus: Int, ctx: Ctx) -> State {
  expect or {
      ctx.caller == old.admin,
      fail @"the admin adopts",
    }
  State { admin: old.admin, count: old.count, bonus }
}

pub fn bump(s__: State) -> State {
  State { ..s__, count: s__.count + 1 }
}

pub fn close(s__: State, ctx: Ctx) -> List<Payout> {
  [Payout { to: s__.admin, lovelace: ctx.balance }]
}

pub fn invariant__sane(s__: State) -> Bool {
  s__.bonus >= 0 && s__.bonus <= 100
}
