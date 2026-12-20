//// Test fixture: Keys' transitions (the Java twin's lowering, by hand).

use cardano/address.{Credential}
use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/keys/types.{Handle, Note, Renamed, State, Touched, Used}

pub fn init(ctx: Ctx) -> State {
  State { admin: ctx.caller, open: True }
}

pub fn set_open(s__: State, open: Bool) -> State {
  State { ..s__, open: open }
}

pub fn register(s: State, handle: ByteArray, keeper: Credential, ctx: Ctx) -> Handle {
  expect or {
      s.open,
      fail @"registration is closed",
    }
  Handle { owner: ctx.caller, handle, keeper, uses: 0 }
}

pub fn touch(s__: Handle) -> Touched {
  let u = s__.uses + 1
  Touched {
    state: Handle { ..s__, uses: u },
    events: [Used { handle: s__.handle, uses: u }],
  }
}

pub fn reset(s__: Handle) -> Handle {
  Handle { ..s__, uses: 0 }
}

pub fn rename(s__: Handle, to: ByteArray) -> Touched {
  Touched {
    state: Handle { ..s__, handle: to },
    events: [Renamed { from: s__.handle, to }],
  }
}

pub fn retire(s__: Handle, ctx: Ctx) -> List<Payout> {
  if ctx.balance > 0 {
    payout.add(payout.none(), s__.owner, ctx.balance)
  } else {
    payout.none()
  }
}

pub fn jot(s: State, n: Int, ctx: Ctx) -> Note {
  expect or {
      s.open,
      fail @"registration is closed",
    }
  Note { owner: ctx.caller, n }
}

pub fn bump(s__: Note) -> Note {
  Note { ..s__, n: s__.n + 1 }
}

pub fn tear(s__: Note, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), s__.owner, ctx.balance)
}
