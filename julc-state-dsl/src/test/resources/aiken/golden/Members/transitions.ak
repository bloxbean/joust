//// GENERATED from Members.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Members's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/context.{Ctx}
use joust/map as jmap
use joust/payout
use org/julclang/state/examples/dsl/members/types.{Basic, Config, Gold, Left, Member, MemberOutcome, Note, Noted, Settled, State, Tier}

/// Members.jsc:19:3 `init()`
pub fn init(_params: Config, ctx: Ctx) -> State {
  State { owner: ctx.caller, is_open: True, joined: 0 }
}

/// Members.jsc:23:3 `action setOpen(nowOpen: Bool) only owner`
pub fn set_open(state: State, now_open: Bool) -> State {
  State { owner: state.owner, is_open: now_open, joined: state.joined }
}

/// Members.jsc:29:3 `owned init Member.join(club: shared, guardians: List<Key>, needed: Int, until: Int, tier: Tier) payable`
pub fn join(club: State, params: Config, guardians: List<ByteArray>, needed: Int, until: Int, tier: Tier, ctx: Ctx) -> Member {
  expect or {
      check__list__key(guardians),
      fail @"#input:mint2.2",
    }
  let params__fee = j__int(params.fee)
  expect j__seq(params__fee)
  // Members.jsc:30:5
  expect or {
      club.is_open,
      fail @"the club is closed",
    }
  // Members.jsc:31:5
  expect or {
      ctx.received >= params.fee,
      fail @"pay the fee",
    }
  Member { owner: ctx.caller, guardians: guardians, needed: needed, notes: j__empty__map__key__int(), tier: tier, best: None, until: until }
}

/// Members.jsc:36:3 `owned action Member.score(by: Key, points: Int) only owner before until`
pub fn score(state: Member, by: ByteArray, points: Int, _ctx: Ctx) -> MemberOutcome {
  expect or {
      check__key(by),
      fail @"#input:spend1.0",
    }
  // Members.jsc:37:5
  expect or {
      points > 0,
      fail @"a score is positive",
    }
  // Members.jsc:38:5
  let j__events1 = [Noted { by: by, score: points }]
  // Members.jsc:39:5
  let prior = when jmap.get(state.notes, by) is {
    Some(j__some2) -> j__some2
    None -> 0
  }
  let j__v3 = jmap.set(state.notes, by, prior + points)
  expect j__seq(j__v3)
  MemberOutcome { state: Member { owner: state.owner, guardians: state.guardians, needed: state.needed, notes: j__v3, tier: state.tier, best: Some(Note { by: by, text: #"6e6f746564" }), until: state.until }, events: j__events1 }
}

/// Members.jsc:44:3 `owned action Member.promote(since: Int) quorum guardians needed`
pub fn promote(state: Member, since: Int) -> Member {
  Member { owner: state.owner, guardians: state.guardians, needed: state.needed, notes: state.notes, tier: Gold { since: since }, best: state.best, until: state.until }
}

/// Members.jsc:49:3 `owned action Member.extend(by: Int) only owner after until`
pub fn extend(state: Member, by: Int, _ctx: Ctx) -> Member {
  // Members.jsc:50:5
  expect or {
      by > 0,
      fail @"extend by a positive amount",
    }
  // Members.jsc:51:5
  let bonus = when state.tier is {
    Basic -> 0
    Gold { since } -> if since > 0 {
        1
      } else {
        0
      }
  }
  Member { owner: state.owner, guardians: state.guardians, needed: state.needed, notes: state.notes, tier: state.tier, best: state.best, until: state.until + by + bonus }
}

/// Members.jsc:56:3 `owned destroy Member.leave() only owner`
pub fn leave(state: Member, ctx: Ctx) -> Settled {
  // Members.jsc:57:5
  let j__events4 = [Left { who: state.owner, notes: jmap.size(state.notes) }]
  // Members.jsc:58:5
  let j__amount5 = ctx.balance
  expect or {
      j__amount5 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts6 = if j__amount5 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount5)
    }
  Settled { payouts: j__payouts6, events: j__events4 }
}

/// Members.jsc:61:3 `view isOpen(): Bool`
pub fn is_open(state: State) -> Bool {
  state.is_open
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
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

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}

/// (generated) An empty Map<Key, Int>, typed as a map (as data: map data, ADR-0018 D5).
fn j__empty__map__key__int() -> Pairs<ByteArray, Int> {
  []
}
