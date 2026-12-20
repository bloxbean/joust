//// Test fixture: Drifter's transitions (the Java twin's lowering, by hand).

use aiken/primitive/bytearray
use cardano/certificate.{Certificate, RegisterCredential}
use joust/context.{Ctx}
use joust/funds.{Send}
use joust/payout.{Payout}
use t/aiken/drifter/types.{Config, State}

pub fn open(_params: Config, ctx: Ctx) -> State {
  State { admin: ctx.caller, successor: #"", count: 0 }
}

pub fn set_successor(s__: State, next: ByteArray) -> State {
  expect or {
      bytearray.length(s__.successor) == 0,
      fail @"the successor is set once",
    }
  State { ..s__, successor: next }
}

pub fn upgrade(_s__: State, _ctx: Ctx) -> List<Payout> {
  []
}

pub fn collect(_params: Config, _amount: Int) -> List<Send> {
  []
}

pub fn certificate(_params: Config, cert: Certificate) -> Bool {
  when cert is {
    RegisterCredential { .. } -> True
    _ -> False
  }
}
