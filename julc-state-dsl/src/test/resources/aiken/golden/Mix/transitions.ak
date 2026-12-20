//// GENERATED from Mix.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Mix's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/bytes
use joust/context.{Ctx}
use joust/ledger as jledger
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/mix/types.{Config, Hero, Seat, State}

/// Mix.jsc:17:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { master: ctx.caller, is_open: True, arrivals: 0 }
}

/// Mix.jsc:21:3 `action setOpen(nowOpen: Bool) only master`
pub fn set_open(state: State, now_open: Bool) -> State {
  State { master: state.master, is_open: now_open, arrivals: state.arrivals }
}

/// Mix.jsc:25:3 `action admit(heroId: Bytes) admits Hero`
pub fn admit(state: State, _hero_id: ByteArray, _hero: Hero, _ctx: Ctx) -> State {
  // Mix.jsc:26:5
  expect or {
      state.is_open,
      fail @"closed",
    }
  State { master: state.master, is_open: state.is_open, arrivals: state.arrivals + 1 }
}

/// Mix.jsc:30:3 `owned init Hero.recruit(guild: shared)`
pub fn recruit(guild: State, ctx: Ctx) -> Hero {
  let guild__checked = dec__state(guild, @"#state:mint2.2")
  expect j__seq(guild__checked)
  // Mix.jsc:31:5
  expect or {
      guild.is_open,
      fail @"closed",
    }
  Hero { owner: ctx.caller, level: 1 }
}

/// Mix.jsc:35:3 `owned action Hero.levelUp() only owner`
pub fn level_up(state: Hero) -> Hero {
  let state__checked = dec__hero(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  Hero { owner: state.owner, level: state.level + 1 }
}

/// Mix.jsc:39:3 `owned action Hero.transfer(destination: into) only owner`
pub fn transfer(state: Hero, _destination: State, _ctx: Ctx) -> Hero {
  let state__checked = dec__hero(state, @"#state:spend3.1")
  expect j__seq(state__checked)
  state
}

/// Mix.jsc:43:3 `owned destroy Hero.retire() only owner`
pub fn retire(state: Hero, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__hero(state, @"#state:spend5.1")
  expect j__seq(state__checked)
  // Mix.jsc:44:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// Mix.jsc:47:3 `owned init Seat.take(mix: shared, code: Bytes)`
pub fn take(mix: State, code: ByteArray, ctx: Ctx) -> Seat {
  let mix__checked = dec__state(mix, @"#state:mint3.2")
  expect j__seq(mix__checked)
  // Mix.jsc:48:5
  expect or {
      mix.is_open,
      fail @"closed",
    }
  Seat { holder: ctx.caller, code: code, note: #"" }
}

/// Mix.jsc:52:3 `owned action Seat.write(text: Bytes) only holder`
pub fn write(state: Seat, text: ByteArray) -> Seat {
  let state__checked = dec__seat(state, @"#state:spend4.1")
  expect j__seq(state__checked)
  Seat { holder: state.holder, code: state.code, note: text }
}

/// Mix.jsc:56:3 `owned destroy Seat.free() only holder`
pub fn free(state: Seat, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__seat(state, @"#state:spend6.1")
  expect j__seq(state__checked)
  // Mix.jsc:57:5
  let j__amount3 = ctx.balance
  expect or {
      j__amount3 >= 0,
      fail @"#pay:spend6.1",
    }
  let j__payouts4 = if j__amount3 == 0 {
      []
    } else {
      payout.add([], state.holder, j__amount3)
    }
  j__payouts4
}

/// Mix.jsc:60:3 `owned destroy Seat.leave() only holder retire`
pub fn leave(state: Seat, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__seat(state, @"#state:spend7.1")
  expect j__seq(state__checked)
  // Mix.jsc:61:5
  let j__amount5 = ctx.balance
  expect or {
      j__amount5 >= 0,
      fail @"#pay:spend7.1",
    }
  let j__payouts6 = if j__amount5 == 0 {
      []
    } else {
      payout.add([], state.holder, j__amount5)
    }
  j__payouts6
}

/// Mix.jsc:64:3 `certify reg(cert: TxCert) quorum params.council params.quorum`
pub fn reg(_params: Config, cert: jledger.TxCert) -> Bool {
  when cert is {
    jledger.RegStaking { .. } -> True
    jledger.DelegStaking { .. } -> True
    _ -> False
  }
}

/// Mix.jsc:70:3 `invariant Hero.heroLevel`
pub fn invariant__hero_level(state: Hero) -> Bool {
  state.level > 0
}

/// Mix.jsc:71:3 `invariant Seat.shortNote`
pub fn invariant__short_note(state: Seat) -> Bool {
  bytes.length(state.note) <= 64
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Config) -> Bool {
  check__list__key(v.council)
}

/// (generated) A List<Key> input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: List<ByteArray>) -> Bool {
  list.all(v, fn(x) { check__key(x) })
}

/// (generated) A Key input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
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
    builtin.null_list(f3),
    fail k,
  }
  State { master: v0, is_open: v1, arrivals: v2 }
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

/// (generated) Decodes a Bool checked input, failing with k on another shape (ADR-0018 D5).
fn dec__bool(d: Data, k: String) -> Bool {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t <= 1 && builtin.null_list(fs),
    fail k,
  }
  t == 1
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

/// (generated) Decodes a Seat checked input, failing with k on another shape (ADR-0018 D5).
fn dec__seat(d: Data, k: String) -> Seat {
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
  let v1 = j__bytes(builtin.head_list(f1))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    !builtin.null_list(f2),
    fail k,
  }
  let v2 = j__bytes(builtin.head_list(f2))
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    builtin.null_list(f3),
    fail k,
  }
  Seat { holder: v0, code: v1, note: v2 }
}

/// (generated) An ByteArray leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__bytes(d: Data) -> ByteArray {
  if builtin.choose_data(d, False, False, False, False, True) {
    builtin.un_b_data(d)
  } else {
    fail
  }
}
