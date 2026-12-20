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
  // Registry.jsc:38:5
  expect or {
      (pick >= 0) && (pick < 10),
      fail @"choose 0 to 9",
    }
  Ballot { voter: state.voter, choice: pick }
}

/// Registry.jsc:43:3 `owned destroy Ballot.leave() only voter retire`
pub fn leave(state: Ballot, ctx: Ctx) -> List<Payout> {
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
  Entry { name: state.name, owner: state.owner, stake: state.stake + ctx.received, tier: new_tier, guardians: state.guardians, needed: state.needed }
}

/// Registry.jsc:66:3 `owned action Entry.withdraw(amount: Int) only owner`
pub fn withdraw(state: Entry, amount: Int) -> EntryOutcome {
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
  Entry { name: state.name, owner: new_owner, stake: state.stake, tier: state.tier, guardians: state.guardians, needed: state.needed }
}

/// Registry.jsc:78:3 `owned destroy Entry.release() only owner`
pub fn release(state: Entry, ctx: Ctx) -> List<Payout> {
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

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}

/// (generated) A List<Key> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: Data) -> Bool {
  list.all(builtin.un_list_data(v), fn(x) { check__key(x) })
}
