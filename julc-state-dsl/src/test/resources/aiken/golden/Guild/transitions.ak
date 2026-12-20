//// GENERATED from Guild.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Guild's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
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
  let hero__checked = dec__hero(hero, @"#state:spend1.4")
  expect j__seq(hero__checked)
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
  let guild__checked = dec__state(guild, @"#state:mint2.2")
  expect j__seq(guild__checked)
  // Guild.jsc:40:5
  expect or {
      guild.is_open,
      fail @"the guild is closed",
    }
  Hero { owner: ctx.caller, level: 1 }
}

/// Guild.jsc:44:3 `owned action Hero.levelUp() only owner`
pub fn level_up(state: Hero) -> Hero {
  let state__checked = dec__hero(state, @"#state:spend3.1")
  expect j__seq(state__checked)
  Hero { owner: state.owner, level: state.level + 1 }
}

/// Guild.jsc:49:3 `owned action Hero.transfer(source: shared, destination: into) only owner`
pub fn transfer(state: Hero, source: State, _destination: State, _ctx: Ctx) -> Hero {
  let state__checked = dec__hero(state, @"#state:spend4.1")
  expect j__seq(state__checked)
  let source__checked = dec__state(source, @"#state:spend4.2")
  expect j__seq(source__checked)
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
  let state__checked = dec__hero(state, @"#state:spend7.1")
  expect j__seq(state__checked)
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
  let guild__checked = dec__state(guild, @"#state:mint3.2")
  expect j__seq(guild__checked)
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
  let state__checked = dec__item(state, @"#state:spend5.1")
  expect j__seq(state__checked)
  // Guild.jsc:68:5
  expect or {
      by > 0,
      fail @"enchant by a positive amount",
    }
  Item { owner: state.owner, power: state.power + by }
}

/// Guild.jsc:73:3 `owned action Item.carry(destination: into) only owner`
pub fn carry(state: Item, _destination: State, _ctx: Ctx) -> Item {
  let state__checked = dec__item(state, @"#state:spend6.1")
  expect j__seq(state__checked)
  state
}

/// Guild.jsc:77:3 `owned destroy Item.scrap() only owner`
pub fn scrap(state: Item, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__item(state, @"#state:spend8.1")
  expect j__seq(state__checked)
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

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) Decodes a Hero checked input, failing with k on another shape (ADR-0018 D5).
fn dec__hero(d: Data, k: String) -> Hero {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = dec__key(builtin.head_list(fs), k)
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = j__int(builtin.head_list(f1))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    builtin.null_list(f2),
    fail k,
  }
  Hero { owner: v0, level: v1 }
}

/// (generated) Decodes a Key checked input, failing with k on another shape (ADR-0018 D5).
fn dec__key(d: Data, k: String) -> ByteArray {
  let b = builtin.un_b_data(d)
  expect or {
    builtin.length_of_bytearray(b) == 28,
    fail k,
  }
  b
}

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}

/// (generated) Decodes a State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__state(d: Data, k: String) -> State {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = dec__key(builtin.head_list(fs), k)
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = dec__bool(builtin.head_list(f1), k)
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    !builtin.null_list(f2),
    fail k,
  }
  let v2 = j__int(builtin.head_list(f2))
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    !builtin.null_list(f3),
    fail k,
  }
  let v3 = j__int(builtin.head_list(f3))
  expect j__seq(v3)
  let f4 = builtin.tail_list(f3)
  expect or {
    builtin.null_list(f4),
    fail k,
  }
  State { master: v0, is_open: v1, arrivals: v2, min_level: v3 }
}

/// (generated) Decodes a Bool checked input, failing with k on another shape (ADR-0018 D5).
fn dec__bool(d: Data, k: String) -> Bool {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t <= 1 && builtin.null_list(fs),
    fail k,
  }
  t == 1
}

/// (generated) Decodes a Item checked input, failing with k on another shape (ADR-0018 D5).
fn dec__item(d: Data, k: String) -> Item {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = dec__key(builtin.head_list(fs), k)
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = j__int(builtin.head_list(f1))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    builtin.null_list(f2),
    fail k,
  }
  Item { owner: v0, power: v1 }
}
