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
  let club__checked = dec__state(club, @"#state:mint2.2")
  expect j__seq(club__checked)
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
  let state__checked = dec__member(state, @"#state:spend1.1")
  expect j__seq(state__checked)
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
  let state__checked = dec__member(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  Member { owner: state.owner, guardians: state.guardians, needed: state.needed, notes: state.notes, tier: Gold { since: since }, best: state.best, until: state.until }
}

/// Members.jsc:49:3 `owned action Member.extend(by: Int) only owner after until`
pub fn extend(state: Member, by: Int, _ctx: Ctx) -> Member {
  let state__checked = dec__member(state, @"#state:spend3.1")
  expect j__seq(state__checked)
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
  let state__checked = dec__member(state, @"#state:spend4.1")
  expect j__seq(state__checked)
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

/// (generated) A List<Key> input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: List<ByteArray>) -> Bool {
  list.all(v, fn(x) { check__key(x) })
}

/// (generated) A Key input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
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
    builtin.null_list(f3),
    fail k,
  }
  State { owner: v0, is_open: v1, joined: v2 }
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

/// (generated) An empty Map<Key, Int>, typed as a map (as data: map data, ADR-0018 D5).
fn j__empty__map__key__int() -> Pairs<ByteArray, Int> {
  []
}

/// (generated) Decodes a Member checked input, failing with k on another shape (ADR-0018 D5).
fn dec__member(d: Data, k: String) -> Member {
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
  let v1 = dec__list__key(builtin.head_list(f1), k)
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
  let v3 = dec__map__key__int(builtin.head_list(f3), k)
  expect j__seq(v3)
  let f4 = builtin.tail_list(f3)
  expect or {
    !builtin.null_list(f4),
    fail k,
  }
  let v4 = dec__tier(builtin.head_list(f4), k)
  expect j__seq(v4)
  let f5 = builtin.tail_list(f4)
  expect or {
    !builtin.null_list(f5),
    fail k,
  }
  let v5 = dec__opt__note(builtin.head_list(f5), k)
  expect j__seq(v5)
  let f6 = builtin.tail_list(f5)
  expect or {
    !builtin.null_list(f6),
    fail k,
  }
  let v6 = j__int(builtin.head_list(f6))
  expect j__seq(v6)
  let f7 = builtin.tail_list(f6)
  expect or {
    builtin.null_list(f7),
    fail k,
  }
  Member { owner: v0, guardians: v1, needed: v2, notes: v3, tier: v4, best: v5, until: v6 }
}

/// (generated) Decodes a List<Key> checked input, failing with k on another shape (ADR-0018 D5).
fn dec__list__key(d: Data, k: String) -> List<ByteArray> {
  dec_items__key(builtin.un_list_data(d), k)
}

/// (generated) Decodes list items as Key, in order.
fn dec_items__key(xs: List<Data>, k: String) -> List<ByteArray> {
  when xs is {
    [] -> []
    [x, ..rest] -> {
      let v = dec__key(x, k)
      expect j__seq(v)
      [v, ..dec_items__key(rest, k)]
    }
  }
}

/// (generated) Decodes a Map<Key, Int> checked input, failing with k on another shape (ADR-0018 D5).
fn dec__map__key__int(d: Data, k: String) -> Pairs<ByteArray, Int> {
  dec_pairs__key__int(builtin.un_map_data(d), True, #"", k)
}

/// (generated) Decodes a canonical map's pairs (keys strictly ascending, D5).
fn dec_pairs__key__int(ps: Pairs<Data, Data>, first: Bool, prev: ByteArray, k: String) -> Pairs<ByteArray, Int> {
  when ps is {
    [] -> []
    [Pair(kd, vd), ..rest] -> {
      let key = builtin.un_b_data(kd)
      expect or {
        builtin.length_of_bytearray(key) == 28 && (first || jmap.before(prev, key)),
        fail k,
      }
      let val = j__int(vd)
      expect j__seq(val)
      let tail = dec_pairs__key__int(rest, False, key, k)
      [Pair(key, val), ..tail]
    }
  }
}

/// (generated) Decodes a Tier checked input, failing with k on another shape (ADR-0018 D5).
fn dec__tier(d: Data, k: String) -> Tier {
  let Pair(t, fs) = builtin.un_constr_data(d)
  if t == 0 {
    expect or {
      builtin.null_list(fs),
      fail k,
    }
    Basic
  } else {
    expect or {
      t == 1,
      fail k,
    }
    expect or {
      !builtin.null_list(fs),
      fail k,
    }
    let v0 = j__int(builtin.head_list(fs))
    expect j__seq(v0)
    let f1 = builtin.tail_list(fs)
    expect or {
      builtin.null_list(f1),
      fail k,
    }
    Gold { since: v0 }
  }
}

/// (generated) Decodes a Option<Note> checked input, failing with k on another shape (ADR-0018 D5).
fn dec__opt__note(d: Data, k: String) -> Option<Note> {
  let Pair(t, fs) = builtin.un_constr_data(d)
  if t == 0 {
    expect or {
      !builtin.null_list(fs) && builtin.null_list(builtin.tail_list(fs)),
      fail k,
    }
    let x = dec__note(builtin.head_list(fs), k)
    Some(x)
  } else {
    expect or {
      t == 1 && builtin.null_list(fs),
      fail k,
    }
    None
  }
}

/// (generated) Decodes a Note checked input, failing with k on another shape (ADR-0018 D5).
fn dec__note(d: Data, k: String) -> Note {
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
    builtin.null_list(f2),
    fail k,
  }
  Note { by: v0, text: v1 }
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
