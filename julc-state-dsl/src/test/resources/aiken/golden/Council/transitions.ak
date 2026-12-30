//// GENERATED from Council.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Council's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use cardano/address.{Credential}
use joust/address as jaddr
use joust/context.{Ctx}
use joust/payout
use org/julclang/state/examples/dsl/council/types.{Closed, Config, Joined, Outcome, Settled, Spent, Stamped, State}

/// Council.jsc:16:3 `init(members: List<Key>, need: Int, keeper: Credential)`
pub fn init(params: Config, members: List<ByteArray>, need: Int, keeper: Credential, ctx: Ctx) -> State {
  expect or {
      check__list__key(members),
      fail @"#input:mint0.1",
    }
  expect or {
      jaddr.credential_ok(keeper),
      fail @"#input:mint0.3",
    }
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { owner: ctx.caller, keeper: keeper, members: members, need: need, spent: 0 }
}

/// Council.jsc:21:3 `action spend(tos: List<Key>, amount: Int) quorum params.board params.boardQuorum`
pub fn spend(state: State, tos: List<ByteArray>, amount: Int) -> Outcome {
  expect or {
      check__list__key(tos),
      fail @"#input:spend0.0",
    }
  // Council.jsc:22:5
  let j__fx6 = list.foldl(tos, ([], []), fn(to, j__fx1) {
    let (j__payouts2, j__events3) = j__fx1
    // Council.jsc:23:7
    expect or {
        amount >= 0,
        fail @"#pay:spend0.1",
      }
    let j__payouts4 = if amount == 0 {
        j__payouts2
      } else {
        payout.add(j__payouts2, to, amount)
      }
    // Council.jsc:24:7
    let j__events5 = [Spent { to: to, amount: amount }, ..j__events3]
    (j__payouts4, j__events5)
  })
  expect j__seq(j__fx6)
  let (j__payouts7, j__events8) = j__fx6
  Outcome { state: State { owner: state.owner, keeper: state.keeper, members: state.members, need: state.need, spent: state.spent + (amount * list.length(tos)) }, payouts: list.reverse(j__payouts7), events: list.reverse(j__events8) }
}

/// Council.jsc:30:3 `action setMembers(newMembers: List<Key>, newNeed: Int) quorum members need`
pub fn set_members(state: State, new_members: List<ByteArray>, new_need: Int) -> Outcome {
  expect or {
      check__list__key(new_members),
      fail @"#input:spend1.0",
    }
  // Council.jsc:31:5
  let j__events12 = list.foldl(new_members, [], fn(m, j__events9) {
    // Council.jsc:32:7
    let j__events11 = if !list.any(state.members, fn(x) { x == m }) {
      // Council.jsc:33:9
      let j__events10 = [Joined { member: m }, ..j__events9]
      j__events10
    } else {
      j__events9
    }
    expect j__seq(j__events11)
    j__events11
  })
  expect j__seq(j__events12)
  Outcome { state: State { owner: state.owner, keeper: state.keeper, members: new_members, need: new_need, spent: state.spent }, payouts: [], events: list.reverse(j__events12) }
}

/// Council.jsc:40:3 `action stamp() authorized keeper`
pub fn stamp(state: State, ctx: Ctx) -> Outcome {
  // Council.jsc:41:5
  let j__events13 = [Stamped { from: ctx.valid_from }]
  Outcome { state: state, payouts: [], events: j__events13 }
}

/// Council.jsc:46:3 `action audit() authorized params.auditor`
pub fn audit(state: State) -> State {
  State { owner: state.owner, keeper: state.keeper, members: state.members, need: state.need, spent: 0 }
}

/// Council.jsc:50:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> Settled {
  // Council.jsc:51:5
  let j__events14 = [Closed]
  // Council.jsc:52:5
  let j__amount15 = ctx.balance
  expect or {
      j__amount15 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts16 = if j__amount15 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount15)
    }
  Settled { payouts: j__payouts16, events: j__events14 }
}

/// Council.jsc:55:3 `invariant withinCap`
pub fn invariant__within_cap(state: State, params: Config) -> Bool {
  let params__cap = j__int(params.cap)
  expect j__seq(params__cap)
  state.spent <= params.cap
}

/// Council.jsc:56:3 `invariant someone`
pub fn invariant__someone(state: State) -> Bool {
  list.length(state.members) > 0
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

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__list__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v)))) && jaddr.credential_ok(builtin.head_list(builtin.tail_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v))))))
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
