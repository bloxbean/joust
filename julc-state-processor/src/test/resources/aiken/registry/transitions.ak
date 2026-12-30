//// Test fixture: Registry's transitions (the Java twin's lowering, by hand).

use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/registry/types.{Ballot, Entry, State, Withdrawal}

pub fn init(ctx: Ctx) -> State {
  State { admin: ctx.caller, open: True }
}

pub fn set_open(s__: State, open: Bool) -> State {
  State { ..s__, open: open }
}

pub fn cast(s: State, voter: ByteArray, choice: Int, _ctx: Ctx) -> Ballot {
  expect or {
      s.open,
      fail @"voting is closed",
    }
  expect or {
      choice >= 0 && choice < 10,
      fail @"choose 0 to 9",
    }
  Ballot { voter, choice }
}

pub fn change(s__: Ballot, choice: Int) -> Ballot {
  expect or {
      choice >= 0 && choice < 10,
      fail @"choose 0 to 9",
    }
  Ballot { ..s__, choice: choice }
}

pub fn leave(s__: Ballot, ctx: Ctx) -> List<Payout> {
  if ctx.balance > 0 {
    payout.add(payout.none(), s__.voter, ctx.balance)
  } else {
    payout.none()
  }
}

pub fn claim(name: ByteArray, tier: Int, guardians: List<ByteArray>, needed: Int, ctx: Ctx) -> Entry {
  Entry { name, owner: ctx.caller, stake: ctx.received, tier, guardians, needed }
}

pub fn grant(s: State, name: ByteArray, owner: ByteArray, ctx: Ctx) -> Entry {
  expect or {
      s.open,
      fail @"the registry is closed",
    }
  expect or {
      ctx.caller == s.admin,
      fail @"only the admin grants names",
    }
  Entry { name, owner, stake: 0, tier: 0, guardians: [owner], needed: 1 }
}

pub fn upgrade(s__: Entry, tier: Int, ctx: Ctx) -> Entry {
  Entry { ..s__, stake: s__.stake + ctx.received, tier: tier }
}

pub fn withdraw(s__: Entry, amount: Int, _ctx: Ctx) -> Withdrawal {
  expect or {
      amount > 0 && amount <= s__.stake,
      fail @"withdraw within the stake",
    }
  Withdrawal {
    state: Entry { ..s__, stake: s__.stake - amount },
    payouts: payout.add(payout.none(), s__.owner, amount),
  }
}

pub fn recover(s__: Entry, new_owner: ByteArray) -> Entry {
  Entry { ..s__, owner: new_owner }
}

pub fn release(s__: Entry, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), s__.owner, ctx.balance)
}

pub fn retire(s__: Entry, ctx: Ctx) -> List<Payout> {
  if ctx.balance > 0 {
    payout.add(payout.none(), s__.owner, ctx.balance)
  } else {
    payout.none()
  }
}

pub fn invariant__tier_in_range(s__: Entry) -> Bool {
  s__.tier >= 0 && s__.tier <= 3
}
