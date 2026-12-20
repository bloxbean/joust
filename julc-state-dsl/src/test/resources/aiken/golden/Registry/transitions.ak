//// GENERATED from Registry.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Registry's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/registry/types.{Ballot, Entry, EntryOutcome, State}

/// Registry.jsc:21:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { admin: ctx.caller, is_open: True }
}

/// Registry.jsc:25:3 `action setOpen(nowOpen: Bool) only admin`
pub fn set_open(state: State, now_open: Bool) -> State {
  State { admin: state.admin, is_open: now_open }
}

/// Registry.jsc:31:3 `owned init Ballot.cast(registry: shared, voter: Key, choice: Int)`
pub fn cast(registry: State, voter: ByteArray, choice: Int, _ctx: Ctx) -> Ballot {
  expect or {
      check__key(voter),
      fail @"#input:mint2.2",
    }
  let registry__checked = dec__state(registry, @"#state:mint2.2")
  expect j__seq(registry__checked)
  // Registry.jsc:32:5
  expect or {
      registry.is_open,
      fail @"voting is closed",
    }
  // Registry.jsc:33:5
  expect or {
      (choice >= 0) && (choice < 10),
      fail @"choose 0 to 9",
    }
  Ballot { voter: voter, choice: choice }
}

/// Registry.jsc:37:3 `owned action Ballot.change(pick: Int) only voter`
pub fn change(state: Ballot, pick: Int) -> Ballot {
  let state__checked = dec__ballot(state, @"#state:spend1.1")
  expect j__seq(state__checked)
  // Registry.jsc:38:5
  expect or {
      (pick >= 0) && (pick < 10),
      fail @"choose 0 to 9",
    }
  Ballot { voter: state.voter, choice: pick }
}

/// Registry.jsc:43:3 `owned destroy Ballot.leave() only voter retire`
pub fn leave(state: Ballot, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__ballot(state, @"#state:spend5.1")
  expect j__seq(state__checked)
  // Registry.jsc:44:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.voter, j__amount1)
    }
  j__payouts2
}

/// Registry.jsc:50:3 `owned init Entry.claim(name: Bytes, tier: Int, guardians: List<Key>, needed: Int) payable`
pub fn claim(name: ByteArray, tier: Int, guardians: List<ByteArray>, needed: Int, ctx: Ctx) -> Entry {
  expect or {
      check__list__key(guardians),
      fail @"#input:mint3.4",
    }
  Entry { name: name, owner: ctx.caller, stake: ctx.received, tier: tier, guardians: guardians, needed: needed }
}

/// Registry.jsc:55:3 `owned init Entry.grant(registry: shared, name: Bytes, owner: Key)`
pub fn grant(registry: State, name: ByteArray, owner: ByteArray, ctx: Ctx) -> Entry {
  expect or {
      check__key(owner),
      fail @"#input:mint4.3",
    }
  let registry__checked = dec__state(registry, @"#state:mint4.2")
  expect j__seq(registry__checked)
  // Registry.jsc:56:5
  expect or {
      registry.is_open,
      fail @"the registry is closed",
    }
  // Registry.jsc:57:5
  expect or {
      ctx.caller == registry.admin,
      fail @"only the admin grants names",
    }
  Entry { name: name, owner: owner, stake: 0, tier: 0, guardians: [owner], needed: 1 }
}

/// Registry.jsc:62:3 `owned action Entry.upgrade(newTier: Int) payable only owner`
pub fn upgrade(state: Entry, new_tier: Int, ctx: Ctx) -> Entry {
  let state__checked = dec__entry(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  Entry { name: state.name, owner: state.owner, stake: state.stake + ctx.received, tier: new_tier, guardians: state.guardians, needed: state.needed }
}

/// Registry.jsc:66:3 `owned action Entry.withdraw(amount: Int) only owner`
pub fn withdraw(state: Entry, amount: Int) -> EntryOutcome {
  let state__checked = dec__entry(state, @"#state:spend3.1")
  expect j__seq(state__checked)
  // Registry.jsc:67:5
  expect or {
      (amount > 0) && (amount <= state.stake),
      fail @"withdraw within the stake",
    }
  // Registry.jsc:68:5
  expect or {
      amount >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts3 = if amount == 0 {
      []
    } else {
      payout.add([], state.owner, amount)
    }
  EntryOutcome { state: Entry { name: state.name, owner: state.owner, stake: state.stake - amount, tier: state.tier, guardians: state.guardians, needed: state.needed }, payouts: j__payouts3 }
}

/// Registry.jsc:73:3 `owned action Entry.recover(newOwner: Key) quorum guardians needed`
pub fn recover(state: Entry, new_owner: ByteArray) -> Entry {
  expect or {
      check__key(new_owner),
      fail @"#input:spend4.0",
    }
  let state__checked = dec__entry(state, @"#state:spend4.1")
  expect j__seq(state__checked)
  Entry { name: state.name, owner: new_owner, stake: state.stake, tier: state.tier, guardians: state.guardians, needed: state.needed }
}

/// Registry.jsc:78:3 `owned destroy Entry.release() only owner`
pub fn release(state: Entry, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__entry(state, @"#state:spend6.1")
  expect j__seq(state__checked)
  // Registry.jsc:79:5
  let j__amount4 = ctx.balance
  expect or {
      j__amount4 >= 0,
      fail @"#pay:spend6.1",
    }
  let j__payouts5 = if j__amount4 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount4)
    }
  j__payouts5
}

/// Registry.jsc:83:3 `owned destroy Entry.retire() only owner retire`
pub fn retire(state: Entry, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__entry(state, @"#state:spend7.1")
  expect j__seq(state__checked)
  // Registry.jsc:84:5
  let j__amount6 = ctx.balance
  expect or {
      j__amount6 >= 0,
      fail @"#pay:spend7.1",
    }
  let j__payouts7 = if j__amount6 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount6)
    }
  j__payouts7
}

/// Registry.jsc:87:3 `invariant Entry.tierInRange`
pub fn invariant__tier_in_range(state: Entry) -> Bool {
  (state.tier >= 0) && (state.tier <= 3)
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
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
    builtin.null_list(f2),
    fail k,
  }
  State { admin: v0, is_open: v1 }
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

/// (generated) Decodes a Ballot checked input, failing with k on another shape (ADR-0018 D5).
fn dec__ballot(d: Data, k: String) -> Ballot {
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
  Ballot { voter: v0, choice: v1 }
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

/// (generated) A List<Key> input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: List<ByteArray>) -> Bool {
  list.all(v, fn(x) { check__key(x) })
}

/// (generated) Decodes a Entry checked input, failing with k on another shape (ADR-0018 D5).
fn dec__entry(d: Data, k: String) -> Entry {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = j__bytes(builtin.head_list(fs))
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = dec__key(builtin.head_list(f1), k)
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
    !builtin.null_list(f4),
    fail k,
  }
  let v4 = dec__list__key(builtin.head_list(f4), k)
  expect j__seq(v4)
  let f5 = builtin.tail_list(f4)
  expect or {
    !builtin.null_list(f5),
    fail k,
  }
  let v5 = j__int(builtin.head_list(f5))
  expect j__seq(v5)
  let f6 = builtin.tail_list(f5)
  expect or {
    builtin.null_list(f6),
    fail k,
  }
  Entry { name: v0, owner: v1, stake: v2, tier: v3, guardians: v4, needed: v5 }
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
