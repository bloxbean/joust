//// GENERATED from Mix.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Mix's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/bytes
use joust/context.{Ctx}
use joust/ledger as j__ledger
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
  // Mix.jsc:31:5
  expect or {
      guild.is_open,
      fail @"closed",
    }
  Hero { owner: ctx.caller, level: 1 }
}

/// Mix.jsc:35:3 `owned action Hero.levelUp() only owner`
pub fn level_up(state: Hero) -> Hero {
  Hero { owner: state.owner, level: state.level + 1 }
}

/// Mix.jsc:39:3 `owned action Hero.transfer(destination: into) only owner`
pub fn transfer(state: Hero, _destination: State, _ctx: Ctx) -> Hero {
  state
}

/// Mix.jsc:43:3 `owned destroy Hero.retire() only owner`
pub fn retire(state: Hero, ctx: Ctx) -> List<Payout> {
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
  // Mix.jsc:48:5
  expect or {
      mix.is_open,
      fail @"closed",
    }
  Seat { holder: ctx.caller, code: code, note: #"" }
}

/// Mix.jsc:52:3 `owned action Seat.write(text: Bytes) only holder`
pub fn write(state: Seat, text: ByteArray) -> Seat {
  Seat { holder: state.holder, code: state.code, note: text }
}

/// Mix.jsc:56:3 `owned destroy Seat.free() only holder`
pub fn free(state: Seat, ctx: Ctx) -> List<Payout> {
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
pub fn reg(_params: Config, cert: j__ledger.TxCert) -> Bool {
  when cert is {
    j__ledger.RegStaking { .. } -> True
    j__ledger.DelegStaking { .. } -> True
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

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__list__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) A List<Key> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: Data) -> Bool {
  list.all(builtin.un_list_data(v), fn(x) { check__key(x) })
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}
