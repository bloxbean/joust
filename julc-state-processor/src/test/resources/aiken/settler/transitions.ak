//// Test fixture: Settler's transitions (the Java twin's lowering, by hand).

use joust/context.{Ctx}
use joust/funds.{Send}
use joust/ledger.{RegStaking, TxCert}
use t/aiken/settler/types.{Config, Drifter_State, State}

pub fn open(_params: Config, ctx: Ctx) -> State {
  State { admin: ctx.caller, count: 0 }
}

pub fn adopt(_params: Config, old: Drifter_State) -> State {
  State { admin: old.admin, count: old.count }
}

pub fn increment(s__: State) -> State {
  State { ..s__, count: s__.count + 1 }
}

pub fn collect(_params: Config, _amount: Int) -> List<Send> {
  []
}

pub fn certificate(_params: Config, cert: TxCert) -> Bool {
  when cert is {
    RegStaking { .. } -> True
    _ -> False
  }
}
