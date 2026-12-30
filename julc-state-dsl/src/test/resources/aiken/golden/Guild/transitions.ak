//// GENERATED from Guild.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Guild's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/guild/types.{Hero, Item, State}

/// Guild.jsc:14:3 `init(minLevel: Int)`
pub fn init(min_level: Int, ctx: Ctx) -> State {
  // Guild.jsc:15:5
  expect or {
      min_level > 0,
      fail @"the minimum level must be positive",
    }
  State { master: ctx.caller, is_open: True, arrivals: 0, min_level: min_level }
}

/// Guild.jsc:19:3 `action setOpen(nowOpen: Bool) only master`
pub fn set_open(state: State, now_open: Bool) -> State {
  State { master: state.master, is_open: now_open, arrivals: state.arrivals, min_level: state.min_level }
}

/// Guild.jsc:25:3 `action admit(heroId: Bytes) admits Hero`
pub fn admit(state: State, _hero_id: ByteArray, hero: Hero, _ctx: Ctx) -> State {
  // Guild.jsc:26:5
  expect or {
      state.is_open,
      fail @"the guild is closed",
    }
  // Guild.jsc:27:5
  expect or {
      hero.level >= state.min_level,
      fail @"the hero's level is too low for this guild",
    }
  State { master: state.master, is_open: state.is_open, arrivals: state.arrivals + 1, min_level: state.min_level }
}

/// Guild.jsc:32:3 `action admitItem(item: Bytes) admits Item`
pub fn admit_item(state: State, _item: ByteArray, _ctx: Ctx) -> State {
  // Guild.jsc:33:5
  expect or {
      state.is_open,
      fail @"the guild is closed",
    }
  state
}

/// Guild.jsc:39:3 `owned init Hero.recruit(guild: shared)`
pub fn recruit(guild: State, ctx: Ctx) -> Hero {
  // Guild.jsc:40:5
  expect or {
      guild.is_open,
      fail @"the guild is closed",
    }
  Hero { owner: ctx.caller, level: 1 }
}

/// Guild.jsc:44:3 `owned action Hero.levelUp() only owner`
pub fn level_up(state: Hero) -> Hero {
  Hero { owner: state.owner, level: state.level + 1 }
}

/// Guild.jsc:49:3 `owned action Hero.transfer(source: shared, destination: into) only owner`
pub fn transfer(state: Hero, source: State, _destination: State, _ctx: Ctx) -> Hero {
  // Guild.jsc:50:5
  expect or {
      source.is_open,
      fail @"the source guild is closed",
    }
  // Guild.jsc:51:5
  expect or {
      state.level >= 2,
      fail @"a hero moves from level 2",
    }
  state
}

/// Guild.jsc:55:3 `owned destroy Hero.retire() only owner`
pub fn retire(state: Hero, ctx: Ctx) -> List<Payout> {
  // Guild.jsc:56:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend7.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// Guild.jsc:61:3 `owned init Item.forge(guild: shared, power: Int)`
pub fn forge(guild: State, power: Int, ctx: Ctx) -> Item {
  // Guild.jsc:62:5
  expect or {
      guild.is_open,
      fail @"the guild is closed",
    }
  // Guild.jsc:63:5
  expect or {
      (power > 0) && (power <= 10),
      fail @"a new item has power 1 to 10",
    }
  Item { owner: ctx.caller, power: power }
}

/// Guild.jsc:67:3 `owned action Item.enchant(by: Int) only owner`
pub fn enchant(state: Item, by: Int) -> Item {
  // Guild.jsc:68:5
  expect or {
      by > 0,
      fail @"enchant by a positive amount",
    }
  Item { owner: state.owner, power: state.power + by }
}

/// Guild.jsc:73:3 `owned action Item.carry(destination: into) only owner`
pub fn carry(state: Item, _destination: State, _ctx: Ctx) -> Item {
  state
}

/// Guild.jsc:77:3 `owned destroy Item.scrap() only owner`
pub fn scrap(state: Item, ctx: Ctx) -> List<Payout> {
  // Guild.jsc:78:5
  let j__amount3 = ctx.balance
  expect or {
      j__amount3 >= 0,
      fail @"#pay:spend8.1",
    }
  let j__payouts4 = if j__amount3 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount3)
    }
  j__payouts4
}

/// Guild.jsc:86:3 `view open(): Bool`
pub fn open(state: State) -> Bool {
  state.is_open
}

/// Guild.jsc:83:3 `invariant Hero.heroLevel`
pub fn invariant__hero_level(state: Hero) -> Bool {
  state.level > 0
}

/// Guild.jsc:84:3 `invariant Item.itemPower`
pub fn invariant__item_power(state: Item) -> Bool {
  state.power <= 100
}
