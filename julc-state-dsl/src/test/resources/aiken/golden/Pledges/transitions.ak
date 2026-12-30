//// GENERATED from Pledges.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Pledges's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/bytes
use joust/context.{Ctx}
use joust/crypto
use joust/math
use joust/payout.{Payout}
use joust/time
use org/julclang/state/examples/dsl/pledges/types.{Share, State}

/// Pledges.jsc:26:3 `init(goal: Int, deadline: Int, shares: List<Share>, label: Bytes)`
pub fn init(goal: Int, deadline: Int, shares: List<Share>, label: ByteArray, ctx: Ctx) -> State {
  expect or {
      check__list__share(shares),
      fail @"#input:mint0.3",
    }
  // Pledges.jsc:27:5
  expect or {
      goal > 0,
      fail @"the goal must be positive",
    }
  // Pledges.jsc:28:5
  expect or {
      list.all(shares, fn(s) { s.bps > 0 }),
      fail @"every share must be positive",
    }
  // Pledges.jsc:29:5
  let j__v1 = total(shares)
  expect j__seq(j__v1)
  expect or {
      j__v1 == 10000,
      fail @"shares must total 100%",
    }
  // Pledges.jsc:30:5
  expect or {
      bytes.length(label) <= 64,
      fail @"label too long",
    }
  let j__v2 = bytes.slice(crypto.blake2b_224(label), 0, 8)
  expect j__seq(j__v2)
  State { owner: ctx.caller, goal: goal, deadline: deadline, raised: 0, shares: shares, tag: j__v2, last_backer: None }
}

/// Pledges.jsc:34:3 `action pledge() payable`
pub fn pledge(state: State, ctx: Ctx) -> State {
  // Pledges.jsc:35:5
  expect or {
      ctx.received >= 1000000,
      fail @"pledge at least 1 ADA",
    }
  // Pledges.jsc:36:5
  expect or {
      time.before(ctx, state.deadline),
      fail @"pledging closed",
    }
  State { owner: state.owner, goal: state.goal, deadline: state.deadline, raised: state.raised + ctx.received, shares: state.shares, tag: state.tag, last_backer: Some(ctx.caller) }
}

/// Pledges.jsc:41:3 `view shareOf(who: Key): Int`
pub fn share_of(state: State, who: ByteArray) -> Int {
  (when list.find(state.shares, fn(s) { s.to == who }) is {
    Some(j__some3) -> j__some3
    None -> Share { to: who, bps: 0 }
  }).bps
}

/// Pledges.jsc:43:3 `view isShareholder(who: Key): Bool`
pub fn is_shareholder(state: State, who: ByteArray) -> Bool {
  list.has(list.map(state.shares, fn(s) { s.to }), who)
}

/// Pledges.jsc:45:3 `view digitsRaised(): Int`
pub fn digits_raised(state: State) -> Int {
  digits(state.raised)
}

/// Pledges.jsc:48:3 `action reassign(from: Share, to: Key) only owner`
pub fn reassign(state: State, from: Share, to: ByteArray) -> State {
  expect or {
      check__share(from),
      fail @"#input:spend1.0",
    }
  expect or {
      check__key(to),
      fail @"#input:spend1.1",
    }
  // Pledges.jsc:49:5
  expect or {
      list.has(state.shares, from),
      fail @"no such share",
    }
  // Pledges.jsc:50:5
  let moved = list.map(state.shares, fn(s) {
    if s == from {
      Share { to: to, bps: s.bps }
    } else {
      s
    }
  })
  State { owner: state.owner, goal: state.goal, deadline: state.deadline, raised: state.raised, shares: moved, tag: state.tag, last_backer: state.last_backer }
}

/// Pledges.jsc:55:3 `action setBacker(who: Option<Key>) only owner`
pub fn set_backer(state: State, who: Option<ByteArray>) -> State {
  expect or {
      check__opt__key(who),
      fail @"#input:spend2.0",
    }
  State { owner: state.owner, goal: state.goal, deadline: state.deadline, raised: state.raised, shares: state.shares, tag: state.tag, last_backer: who }
}

/// Pledges.jsc:60:3 `destroy distribute() only owner`
pub fn distribute(state: State, ctx: Ctx) -> List<Payout> {
  // Pledges.jsc:61:5
  expect or {
      time.after(ctx, state.deadline) || (state.raised == 0),
      fail @"too early",
    }
  // Pledges.jsc:62:5
  let j__payouts13 = if state.raised >= state.goal {
    // Pledges.jsc:63:7
    let j__payouts8 = list.foldl(state.shares, [], fn(s, j__payouts5) {
      // Pledges.jsc:64:9
      let j__amount6 = math.quot(ctx.balance * s.bps, 10000)
      expect or {
          j__amount6 >= 0,
          fail @"#pay:spend3.1",
        }
      let j__payouts7 = if j__amount6 == 0 {
          j__payouts5
        } else {
          payout.add(j__payouts5, s.to, j__amount6)
        }
      j__payouts7
    })
    expect j__seq(j__payouts8)
    // Pledges.jsc:66:7
    let j__amount9 = ctx.balance - list.foldl(state.shares, 0, fn(s, acc) { acc + math.quot(ctx.balance * s.bps, 10000) })
    expect or {
        j__amount9 >= 0,
        fail @"#pay:spend3.2",
      }
    let j__payouts10 = if j__amount9 == 0 {
        j__payouts8
      } else {
        payout.add(j__payouts8, state.owner, j__amount9)
      }
    j__payouts10
  } else {
    // Pledges.jsc:68:7
    let j__amount11 = ctx.balance
    expect or {
        j__amount11 >= 0,
        fail @"#pay:spend3.3",
      }
    let j__payouts12 = if j__amount11 == 0 {
        []
      } else {
        payout.add([], state.owner, j__amount11)
      }
    j__payouts12
  }
  expect j__seq(j__payouts13)
  list.reverse(j__payouts13)
}

/// Pledges.jsc:10:1 `fn total`
pub fn total(shares: List<Share>) -> Int {
  list.foldl(shares, 0, fn(s, acc) { acc + s.bps })
}

/// Pledges.jsc:13:1 `fn digits`
pub fn digits(n: Int) -> Int {
  if n < 10 {
    1
  } else {
    let j__v14 = digits(math.quot(n, 10))
    expect j__seq(j__v14)
    1 + j__v14
  }
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A List<Share> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__share(v: Data) -> Bool {
  list.all(builtin.un_list_data(v), fn(x) { check__share(x) })
}

/// (generated) A Share input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__share(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}

/// (generated) A Option<Key> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__opt__key(v: Data) -> Bool {
  let Pair(tag, fs) = builtin.un_constr_data(v)
  if tag == 0 {
    check__key(builtin.head_list(fs))
  } else {
    True
  }
}
