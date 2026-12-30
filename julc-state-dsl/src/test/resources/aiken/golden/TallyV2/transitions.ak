//// GENERATED from TallyV2.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// TallyV2's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/bytes
use joust/context.{Ctx}
use joust/map as jmap
use joust/payout.{Payout}
use joust/time
use org/julclang/state/examples/dsl/tally_v2/types.{Config, State, TallyV1_Mode, TallyV1_Plain, TallyV1_State, TallyV1_Weighted}

/// TallyV2.jsc:14:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { admin: ctx.caller, voters: [], count: 0, bonus: 0, live: True }
}

/// TallyV2.jsc:18:3 `init migrate from params.previous(old: TallyV1.State, bonus: Int)`
pub fn migrate(params: Config, old: TallyV1_State, bonus: Int, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint2.0",
    }
  expect or {
      check__tally_v1__state(old),
      fail @"#old:mint2.1",
    }
  let old__checked = dec__tally_v1__state(old, @"#old:mint2.1")
  expect j__seq(old__checked)
  let params__until = j__int(params.until)
  expect j__seq(params__until)
  // TallyV2.jsc:19:5
  expect or {
      ctx.caller == old.admin,
      fail @"the admin adopts",
    }
  // TallyV2.jsc:20:5
  expect or {
      time.before(ctx, params.until),
      fail @"too late to adopt",
    }
  State { admin: old.admin, voters: old.voters, count: jmap.size(old.tags) + bytes.length(when old.note is {
    Some(j__some1) -> j__some1
    None -> #""
  }), bonus: bonus, live: old.live }
}

/// TallyV2.jsc:25:3 `action count() only admin`
pub fn count(state: State) -> State {
  State { admin: state.admin, voters: state.voters, count: state.count + 1, bonus: state.bonus, live: state.live }
}

/// TallyV2.jsc:29:3 `destroy close() quorum params.council params.needed`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // TallyV2.jsc:30:5
  let j__amount2 = ctx.balance
  expect or {
      j__amount2 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts3 = if j__amount2 == 0 {
      []
    } else {
      payout.add([], state.admin, j__amount2)
    }
  j__payouts3
}

/// TallyV2.jsc:33:3 `invariant sane`
pub fn invariant__sane(state: State) -> Bool {
  (state.count >= 0) && (state.bonus >= 0) && (state.bonus <= 100)
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v)))) && check__list__key(builtin.head_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))
}

/// (generated) A Hash input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}

/// (generated) A List<Key> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: Data) -> Bool {
  list.all(builtin.un_list_data(v), fn(x) { check__key(x) })
}

/// (generated) A TallyV1.State input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__tally_v1__state(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v)))) && check__list__key(builtin.head_list(builtin.tail_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))) && check__map__bytes__int(builtin.head_list(builtin.tail_list(builtin.tail_list(builtin.tail_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v))))))))
}

/// (generated) A Map<Bytes, Int> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__map__bytes__int(v: Data) -> Bool {
  jmap.keys_ok_data(v, fn(k) { builtin.length_of_bytearray(k) <= 64 })
}

/// (generated) Decodes a TallyV1.State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__tally_v1__state(d: Data, k: String) -> TallyV1_State {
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
  let v2 = dec__list__key(builtin.head_list(f2), k)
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
  let v4 = dec__map__bytes__int(builtin.head_list(f4), k)
  expect j__seq(v4)
  let f5 = builtin.tail_list(f4)
  expect or {
    !builtin.null_list(f5),
    fail k,
  }
  let v5 = dec__opt__bytes(builtin.head_list(f5), k)
  expect j__seq(v5)
  let f6 = builtin.tail_list(f5)
  expect or {
    !builtin.null_list(f6),
    fail k,
  }
  let v6 = dec__bool(builtin.head_list(f6), k)
  expect j__seq(v6)
  let f7 = builtin.tail_list(f6)
  expect or {
    !builtin.null_list(f7),
    fail k,
  }
  let v7 = dec__tally_v1__mode(builtin.head_list(f7), k)
  expect j__seq(v7)
  let f8 = builtin.tail_list(f7)
  expect or {
    builtin.null_list(f8),
    fail k,
  }
  TallyV1_State { admin: v0, successor: v1, voters: v2, needed: v3, tags: v4, note: v5, live: v6, mode: v7 }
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

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}

/// (generated) Decodes a Map<Bytes, Int> checked input, failing with k on another shape (ADR-0018 D5).
fn dec__map__bytes__int(d: Data, k: String) -> Pairs<ByteArray, Int> {
  dec_pairs__bytes__int(builtin.un_map_data(d), True, #"", k)
}

/// (generated) Decodes a canonical map's pairs (keys strictly ascending, D5).
fn dec_pairs__bytes__int(ps: Pairs<Data, Data>, first: Bool, prev: ByteArray, k: String) -> Pairs<ByteArray, Int> {
  when ps is {
    [] -> []
    [Pair(kd, vd), ..rest] -> {
      let key = builtin.un_b_data(kd)
      expect or {
        builtin.length_of_bytearray(key) <= 64 && (first || jmap.before(prev, key)),
        fail k,
      }
      let val = j__int(vd)
      expect j__seq(val)
      let tail = dec_pairs__bytes__int(rest, False, key, k)
      [Pair(key, val), ..tail]
    }
  }
}

/// (generated) Decodes a Option<Bytes> checked input, failing with k on another shape (ADR-0018 D5).
fn dec__opt__bytes(d: Data, k: String) -> Option<ByteArray> {
  let Pair(t, fs) = builtin.un_constr_data(d)
  if t == 0 {
    expect or {
      !builtin.null_list(fs) && builtin.null_list(builtin.tail_list(fs)),
      fail k,
    }
    let x = j__bytes(builtin.head_list(fs))
    Some(x)
  } else {
    expect or {
      t == 1 && builtin.null_list(fs),
      fail k,
    }
    None
  }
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

/// (generated) Decodes a TallyV1.Mode checked input, failing with k on another shape (ADR-0018 D5).
fn dec__tally_v1__mode(d: Data, k: String) -> TallyV1_Mode {
  let Pair(t, fs) = builtin.un_constr_data(d)
  if t == 0 {
    expect or {
      builtin.null_list(fs),
      fail k,
    }
    TallyV1_Plain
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
    TallyV1_Weighted { factor: v0 }
  }
}
