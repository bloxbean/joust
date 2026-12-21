//// Test fixture: Desk's transitions (the Java twin's lowering, by hand).

use aiken/primitive/bytearray
use joust/context.{Ctx}
use joust/funds.{Funds}
use joust/payout.{Payout}
use joust/value
use t/aiken/desk/types.{Added, Folder, Opened, State}

pub fn init(ctx: Ctx) -> State {
  State { clerk: ctx.caller, filed: 0 }
}

pub fn file(s__: State, n: Int) -> State {
  expect or {
      n > 0,
      fail @"file at least one",
    }
  State { ..s__, filed: s__.filed + n }
}

pub fn shelve(s__: State, _folder_id: ByteArray, arriving: Folder) -> State {
  State { ..s__, filed: s__.filed + arriving.pages }
}

pub fn start(
  _desk: State,
  token_policy: ByteArray,
  token_name: ByteArray,
  qty: Int,
  ctx: Ctx,
  _funds: Funds,
) -> Opened {
  expect or {
      bytearray.length(token_policy) == 28,
      fail @"token policy must be 28 bytes",
    }
  expect or {
      qty >= 0,
      fail @"a quantity is never negative",
    }
  let accepted =
    if qty == 0 {
      value.none()
    } else {
      value.asset(token_policy, token_name, qty)
    }
  Opened {
    state: Folder { owner: ctx.caller, token_policy, token_name, pages: 1 },
    accepted,
  }
}

pub fn add(s__: Folder, qty: Int, _ctx: Ctx, _funds: Funds) -> Added {
  expect or {
      qty > 0,
      fail @"add at least one token",
    }
  Added {
    state: Folder { ..s__, pages: s__.pages + 1 },
    accepted: value.asset(s__.token_policy, s__.token_name, qty),
  }
}

pub fn tear(s__: Folder, _ctx: Ctx, funds: Funds) -> Folder {
  expect or {
      value.quantity(funds.held, s__.token_policy, s__.token_name) > 0,
      fail @"the folder holds no token",
    }
  Folder { ..s__, pages: s__.pages - 1 }
}

pub fn pass(s__: Folder, _destination: State, _ctx: Ctx) -> Folder {
  s__
}

pub fn shred(s__: Folder, ctx: Ctx, funds: Funds) -> List<Payout> {
  expect or {
      value.is_empty(funds.held),
      fail @"empty the folder first",
    }
  payout.add(payout.none(), s__.owner, ctx.balance)
}

pub fn invariant__some_pages(s__: Folder) -> Bool {
  s__.pages > 0
}
