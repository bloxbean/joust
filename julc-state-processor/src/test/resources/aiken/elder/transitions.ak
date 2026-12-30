//// Test fixture: Elder's transitions (the Java twin's lowering, by hand).

use aiken/primitive/bytearray
use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/elder/types.{State}

pub fn open(ctx: Ctx) -> State {
  State { admin: ctx.caller, successor: #"", count: 0 }
}

pub fn increment(s__: State) -> State {
  State { ..s__, count: s__.count + 1 }
}

pub fn set_successor(s__: State, successor: ByteArray) -> State {
  expect or {
      bytearray.length(successor) == 28,
      fail @"a successor is a script hash",
    }
  State { ..s__, successor: successor }
}

pub fn upgrade(_s__: State, _ctx: Ctx) -> List<Payout> {
  []
}
