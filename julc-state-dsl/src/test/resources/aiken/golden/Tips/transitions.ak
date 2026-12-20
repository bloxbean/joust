//// GENERATED from Tips.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Tips's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/address as jaddr
use joust/context.{Ctx}
use joust/funds.{DepositClaim, Funds} as jfunds
use joust/map as jmap
use joust/payout
use joust/value as jvalue
use org/julclang/state/examples/dsl/tips/types.{Deposit_Note, Last, Note, Outcome, Settled, State}

/// Tips.jsc:15:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, credits: j__empty__map__key__int(), taken: jvalue.to_wire(jvalue.none()), last: None }
}

/// Tips.jsc:20:3 `action credit() receives`
pub fn credit(state: State, ctx: Ctx, funds: Funds) -> State {
  let j__deposits = deposits_in__note(funds.deposits, @"#memo:spend0.1")
  expect j__seq(j__deposits)
  // Tips.jsc:21:5
  expect or {
      !list.is_empty(j__deposits),
      fail @"nothing deposited",
    }
  // Tips.jsc:22:5
  let next = list.foldl(j__deposits, state.credits, fn(d, m) {
    let j__v2 = jvalue.lovelace_of(d.value)
    expect j__seq(j__v2)
    jmap.set(m, d.memo.to, (when jmap.get(m, d.memo.to) is {
      Some(j__some1) -> j__some1
      None -> 0
    }) + j__v2)
  })
  expect j__seq(next)
  // Tips.jsc:23:5
  let u_617373657473 = list.foldl(j__deposits, jvalue.none(), fn(d, v) {
    let j__v4 = jvalue.without_lovelace(d.value)
    expect j__seq(j__v4)
    jvalue.add(v, j__v4)
  })
  expect j__seq(u_617373657473)
  // Tips.jsc:24:5
  let total = list.foldl(j__deposits, jvalue.none(), fn(d, v) { jvalue.add(v, d.value) })
  expect j__seq(total)
  let j__v7 = jvalue.from_wire(state.taken)
  expect j__seq(j__v7)
  let j__v8 = jvalue.add(j__v7, u_617373657473)
  expect j__seq(j__v8)
  State { owner: state.owner, credits: next, taken: jvalue.to_wire(j__v8), last: Some(Last { by: ctx.caller, value: jvalue.to_wire(total) }) }
}

/// Tips.jsc:29:3 `action claim() open`
pub fn claim(state: State, ctx: Ctx) -> Outcome {
  // Tips.jsc:30:5
  let due = when jmap.get(state.credits, ctx.caller) is {
    Some(j__some9) -> j__some9
    None -> 0
  }
  // Tips.jsc:31:5
  expect or {
      due > 0,
      fail @"no credit",
    }
  // Tips.jsc:32:5
  expect or {
      due >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts10 = if due == 0 {
      []
    } else {
      payout.add([], ctx.caller, due)
    }
  let j__v11 = jvalue.from_wire(state.taken)
  expect j__seq(j__v11)
  Outcome { state: State { owner: state.owner, credits: jmap.delete(state.credits, ctx.caller), taken: jvalue.to_wire(j__v11), last: state.last }, payouts: j__payouts10 }
}

/// Tips.jsc:38:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx, funds: Funds) -> Settled {
  // Tips.jsc:39:5
  let j__v12 = jvalue.from_wire(state.taken)
  expect j__seq(j__v12)
  let j__sends17 = if !jvalue.is_empty(j__v12) {
    // Tips.jsc:40:7
    let j__to13 = jaddr.wallet(state.owner)
    let j__v14 = jvalue.from_wire(state.taken)
    expect j__seq(j__v14)
    expect or {
        jvalue.sendable(j__v14, funds.policy),
        fail @"#send:spend2.1",
      }
    let j__v15 = jvalue.from_wire(state.taken)
    expect j__seq(j__v15)
    let j__sends16 = jfunds.add_send([], j__to13, j__v14, jfunds.inline(Last { by: state.owner, value: jvalue.to_wire(j__v15) }))
    j__sends16
  } else {
    []
  }
  expect j__seq(j__sends17)
  // Tips.jsc:42:5
  let j__amount18 = ctx.balance
  expect or {
      j__amount18 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts19 = if j__amount18 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount18)
    }
  Settled { payouts: j__payouts19, sends: j__sends17 }
}

/// Tips.jsc:45:3 `view lastValue(): Option<Last>`
pub fn last_value(state: State) -> Option<Last> {
  state.last
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) An empty Map<Key, Int>, typed as a map (as data: map data, ADR-0018 D5).
fn j__empty__map__key__int() -> Pairs<ByteArray, Int> {
  []
}

/// (generated) A receiving action's deposits, each memo decoded as Note (ADR-0011 D3).
fn deposits_in__note(ds: List<DepositClaim>, k: String) -> List<Deposit_Note> {
  when ds is {
    [] -> []
    [d, ..rest] -> {
      let tail = deposits_in__note(rest, k)
      expect j__seq(tail)
      let memo = dec__note(d.memo, k)
      expect j__seq(memo)
      [Deposit_Note { value: d.value, memo }, ..tail]
    }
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
  Note { to: v0, tag: v1 }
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

/// (generated) An ByteArray leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__bytes(d: Data) -> ByteArray {
  if builtin.choose_data(d, False, False, False, False, True) {
    builtin.un_b_data(d)
  } else {
    fail
  }
}
