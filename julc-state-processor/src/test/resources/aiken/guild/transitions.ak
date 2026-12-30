//// Test fixture: Guild's transitions (the Java twin's lowering, by hand).

use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/guild/types.{Hero, Item, State}

pub fn init(min_level: Int, ctx: Ctx) -> State {
  expect or {
      min_level > 0,
      fail @"the minimum level must be positive",
    }
  State { master: ctx.caller, open: True, arrivals: 0, min_level }
}

pub fn set_open(s__: State, open: Bool) -> State {
  State { ..s__, open: open }
}

pub fn admit(s__: State, _hero_id: ByteArray, hero: Hero, _ctx: Ctx) -> State {
  expect or {
      s__.open,
      fail @"the guild is closed",
    }
  expect or {
      hero.level >= s__.min_level,
      fail @"the hero's level is too low for this guild",
    }
  State { ..s__, arrivals: s__.arrivals + 1 }
}

pub fn admit_item(s__: State, _item: ByteArray, _ctx: Ctx) -> State {
  expect or {
      s__.open,
      fail @"the guild is closed",
    }
  s__
}

pub fn recruit(guild: State, ctx: Ctx) -> Hero {
  expect or {
      guild.open,
      fail @"the guild is closed",
    }
  Hero { owner: ctx.caller, level: 1 }
}

pub fn level_up(s__: Hero) -> Hero {
  Hero { ..s__, level: s__.level + 1 }
}

pub fn transfer(s__: Hero, source: State, _destination: State, _ctx: Ctx) -> Hero {
  expect or {
      source.open,
      fail @"the source guild is closed",
    }
  expect or {
      s__.level >= 2,
      fail @"a hero moves from level 2",
    }
  s__
}

pub fn retire(s__: Hero, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), s__.owner, ctx.balance)
}

pub fn forge(guild: State, power: Int, ctx: Ctx) -> Item {
  expect or {
      guild.open,
      fail @"the guild is closed",
    }
  expect or {
      power > 0 && power <= 10,
      fail @"a new item has power 1 to 10",
    }
  Item { owner: ctx.caller, power }
}

pub fn enchant(s__: Item, by: Int) -> Item {
  expect or {
      by > 0,
      fail @"enchant by a positive amount",
    }
  Item { ..s__, power: s__.power + by }
}

pub fn carry(s__: Item, _destination: State, _ctx: Ctx) -> Item {
  s__
}

pub fn scrap(s__: Item, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), s__.owner, ctx.balance)
}

pub fn invariant__hero_level(s__: Hero) -> Bool {
  s__.level > 0
}

pub fn invariant__item_power(s__: Item) -> Bool {
  s__.power <= 100
}

pub fn open(s__: State) -> Bool {
  s__.open
}
