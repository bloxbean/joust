//// GENERATED from Inbox.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Inbox's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/address as jaddr
use joust/context.{Ctx}
use joust/funds.{DepositClaim, Funds}
use joust/map as jmap
use joust/payout.{Payout}
use joust/value as jvalue
use org/julclang/state/examples/dsl/inbox/types.{Bonus, Deposit_Bytes, Deposit_Slip, Deposit_Value, Kind, Plain, Slip, State}

/// Inbox.jsc:18:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, urgent: 0, refs: 0, bonus: 0, tags: 0, shares: 0, extra: 0, reply: None, keys: 0, names: 0, flag: False, pick: None, kind: Plain }
}

/// Inbox.jsc:23:3 `action post() receives`
pub fn post(state: State, _ctx: Ctx, funds: Funds) -> State {
  let j__deposits = deposits_in__slip(funds.deposits, @"#memo:spend0.1")
  expect j__seq(j__deposits)
  // Inbox.jsc:24:5
  expect or {
      !list.is_empty(j__deposits),
      fail @"nothing deposited",
    }
  list.foldl(j__deposits, state, fn(d, st) {
    let j__v3 = jvalue.from_wire(d.memo.extra)
    expect j__seq(j__v3)
    let j__v4 = jvalue.lovelace_of(j__v3)
    expect j__seq(j__v4)
    State { owner: st.owner, urgent: st.urgent + (if d.memo.urgent {
      1
    } else {
      0
    }), refs: st.refs + (when d.memo.ref is {
      Some(j__some1) -> j__some1
      None -> 0
    }), bonus: st.bonus + (when d.memo.kind is {
      Bonus { factor } -> factor
      Plain -> 0
    }), tags: st.tags + list.length(d.memo.tags), shares: list.foldl(d.memo.shares, st.shares, fn(j__entry2, x) {
      let Pair(_k, v) = j__entry2
      x + v
    }), extra: st.extra + j__v4, reply: Some(d.memo.reply), keys: st.keys, names: st.names, flag: st.flag, pick: st.pick, kind: st.kind }
  })
}

/// Inbox.jsc:41:3 `action keyed() receives`
pub fn keyed(state: State, _ctx: Ctx, funds: Funds) -> State {
  let j__deposits = deposits_in__key(funds.deposits, @"#memo:spend1.1")
  expect j__seq(j__deposits)
  State { owner: state.owner, urgent: state.urgent, refs: state.refs, bonus: state.bonus, tags: state.tags, shares: state.shares, extra: state.extra, reply: state.reply, keys: state.keys + list.length(j__deposits), names: state.names, flag: state.flag, pick: state.pick, kind: state.kind }
}

/// Inbox.jsc:46:3 `action named() receives`
pub fn named(state: State, _ctx: Ctx, funds: Funds) -> State {
  let j__deposits = deposits_in__bytes(funds.deposits, @"#memo:spend2.1")
  expect j__seq(j__deposits)
  State { owner: state.owner, urgent: state.urgent, refs: state.refs, bonus: state.bonus, tags: state.tags, shares: state.shares, extra: state.extra, reply: state.reply, keys: state.keys, names: state.names + list.length(j__deposits), flag: state.flag, pick: state.pick, kind: state.kind }
}

/// Inbox.jsc:51:3 `action valued() receives`
pub fn valued(state: State, _ctx: Ctx, funds: Funds) -> State {
  let j__deposits = deposits_in__value(funds.deposits, @"#memo:spend3.1")
  expect j__seq(j__deposits)
  State { owner: state.owner, urgent: state.urgent, refs: state.refs, bonus: state.bonus, tags: state.tags, shares: state.shares, extra: state.extra, reply: state.reply, keys: state.keys, names: state.names + list.length(j__deposits), flag: state.flag, pick: state.pick, kind: state.kind }
}

/// Inbox.jsc:56:3 `action set(newFlag: Bool, newPick: Option<Int>, newKind: Kind) only owner`
pub fn set(state: State, new_flag: Bool, new_pick: Option<Int>, new_kind: Kind) -> State {
  State { owner: state.owner, urgent: state.urgent, refs: state.refs, bonus: state.bonus, tags: state.tags, shares: state.shares, extra: state.extra, reply: state.reply, keys: state.keys, names: state.names, flag: new_flag, pick: new_pick, kind: new_kind }
}

/// Inbox.jsc:60:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Inbox.jsc:61:5
  let j__amount6 = ctx.balance
  expect or {
      j__amount6 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts7 = if j__amount6 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount6)
    }
  j__payouts7
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A receiving action's deposits, each memo decoded as Slip (ADR-0011 D3).
fn deposits_in__slip(ds: List<DepositClaim>, k: String) -> List<Deposit_Slip> {
  when ds is {
    [] -> []
    [d, ..rest] -> {
      let tail = deposits_in__slip(rest, k)
      expect j__seq(tail)
      let memo = dec__slip(d.memo, k)
      expect j__seq(memo)
      [Deposit_Slip { value: d.value, memo }, ..tail]
    }
  }
}

/// (generated) Decodes a Slip checked input, failing with k on another shape (ADR-0018 D5).
fn dec__slip(d: Data, k: String) -> Slip {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = dec__bool(builtin.head_list(fs), k)
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = dec__opt__int(builtin.head_list(f1), k)
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    !builtin.null_list(f2),
    fail k,
  }
  let v2 = dec__kind(builtin.head_list(f2), k)
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    !builtin.null_list(f3),
    fail k,
  }
  let v3 = dec__list__bytes(builtin.head_list(f3), k)
  expect j__seq(v3)
  let f4 = builtin.tail_list(f3)
  expect or {
    !builtin.null_list(f4),
    fail k,
  }
  let v4 = dec__map__key__int(builtin.head_list(f4), k)
  expect j__seq(v4)
  let f5 = builtin.tail_list(f4)
  expect or {
    !builtin.null_list(f5),
    fail k,
  }
  let v5 = jvalue.to_wire(jvalue.from_data(builtin.head_list(f5)))
  expect j__seq(v5)
  let f6 = builtin.tail_list(f5)
  expect or {
    !builtin.null_list(f6),
    fail k,
  }
  let v6 = jaddr.address_from_data(builtin.head_list(f6), k)
  expect j__seq(v6)
  let f7 = builtin.tail_list(f6)
  expect or {
    builtin.null_list(f7),
    fail k,
  }
  Slip { urgent: v0, ref: v1, kind: v2, tags: v3, shares: v4, extra: v5, reply: v6 }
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

/// (generated) Decodes a Option<Int> checked input, failing with k on another shape (ADR-0018 D5).
fn dec__opt__int(d: Data, k: String) -> Option<Int> {
  let Pair(t, fs) = builtin.un_constr_data(d)
  if t == 0 {
    expect or {
      !builtin.null_list(fs) && builtin.null_list(builtin.tail_list(fs)),
      fail k,
    }
    let x = j__int(builtin.head_list(fs))
    Some(x)
  } else {
    expect or {
      t == 1 && builtin.null_list(fs),
      fail k,
    }
    None
  }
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

/// (generated) Decodes a Kind checked input, failing with k on another shape (ADR-0018 D5).
fn dec__kind(d: Data, k: String) -> Kind {
  let Pair(t, fs) = builtin.un_constr_data(d)
  if t == 0 {
    expect or {
      builtin.null_list(fs),
      fail k,
    }
    Plain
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
    Bonus { factor: v0 }
  }
}

/// (generated) Decodes a List<Bytes> checked input, failing with k on another shape (ADR-0018 D5).
fn dec__list__bytes(d: Data, k: String) -> List<ByteArray> {
  dec_items__bytes(builtin.un_list_data(d), k)
}

/// (generated) Decodes list items as Bytes, in order.
fn dec_items__bytes(xs: List<Data>, k: String) -> List<ByteArray> {
  when xs is {
    [] -> []
    [x, ..rest] -> {
      let v = j__bytes(x)
      expect j__seq(v)
      [v, ..dec_items__bytes(rest, k)]
    }
  }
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

/// (generated) A receiving action's deposits, each memo decoded as Key (ADR-0011 D3).
fn deposits_in__key(ds: List<DepositClaim>, k: String) -> List<Deposit_Bytes> {
  when ds is {
    [] -> []
    [d, ..rest] -> {
      let tail = deposits_in__key(rest, k)
      expect j__seq(tail)
      let memo = dec__key(d.memo, k)
      expect j__seq(memo)
      [Deposit_Bytes { value: d.value, memo }, ..tail]
    }
  }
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

/// (generated) A receiving action's deposits, each memo decoded as Bytes (ADR-0011 D3).
fn deposits_in__bytes(ds: List<DepositClaim>, k: String) -> List<Deposit_Bytes> {
  when ds is {
    [] -> []
    [d, ..rest] -> {
      let tail = deposits_in__bytes(rest, k)
      expect j__seq(tail)
      let memo = j__bytes(d.memo)
      expect j__seq(memo)
      [Deposit_Bytes { value: d.value, memo }, ..tail]
    }
  }
}

/// (generated) A receiving action's deposits, each memo decoded as Value (ADR-0011 D3).
fn deposits_in__value(ds: List<DepositClaim>, k: String) -> List<Deposit_Value> {
  when ds is {
    [] -> []
    [d, ..rest] -> {
      let tail = deposits_in__value(rest, k)
      expect j__seq(tail)
      let memo = jvalue.from_data(d.memo)
      expect j__seq(memo)
      [Deposit_Value { value: d.value, memo }, ..tail]
    }
  }
}
