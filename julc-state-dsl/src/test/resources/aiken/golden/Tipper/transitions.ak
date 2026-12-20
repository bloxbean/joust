//// GENERATED from Tipper.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Tipper's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/address as jaddr
use joust/context.{Ctx}
use joust/funds.{ForeignInstance, Funds} as jfunds
use joust/map as jmap
use joust/payout.{Payout}
use joust/value as jvalue
use org/julclang/state/examples/dsl/tipper/types.{Bonus, Config, Note, Outcome, Receipt, Received, State, Tips_Last, Tips_State}

/// Tipper.jsc:18:3 `init()`
pub fn init(_params: Config, ctx: Ctx) -> State {
  State { owner: ctx.caller, tipped: 0, last_tag: #"00" }
}

/// Tipper.jsc:23:3 `action tip(to: Key, tag: Bytes, amount: Int) payable open`
pub fn tip(state: State, params: Config, jar: Tips_State, to: ByteArray, tag: ByteArray, amount: Int, ctx: Ctx, funds: Funds) -> Received {
  expect or {
      check__key(to),
      fail @"#input:spend0.0",
    }
  expect or {
      check__tips__state(jar),
      fail @"#read:spend0.1",
    }
  let params__jar = dec__instance(params.jar, @"#params:spend0.0")
  expect j__seq(params__jar)
  let params__cap = j__int(params.cap)
  expect j__seq(params__cap)
  let jar__checked = dec__tips__state(jar, @"#read:spend0.1")
  expect j__seq(jar__checked)
  // Tipper.jsc:24:5
  expect or {
      (amount > 0) && (amount <= params.cap),
      fail @"tip out of range",
    }
  // Tipper.jsc:25:5
  expect or {
      ctx.received == amount,
      fail @"pay exactly the tip",
    }
  // Tipper.jsc:26:5
  expect or {
      jmap.size(jar.credits) < 20,
      fail @"the jar is full",
    }
  // Tipper.jsc:27:5
  let j__v1 = jvalue.without_lovelace(funds.received)
  expect j__seq(j__v1)
  expect or {
      jvalue.acceptable(j__v1, funds.policy),
      fail @"#accept:spend0.1",
    }
  // Tipper.jsc:28:5
  let j__target2 = params.jar
  let j__v3 = jvalue.lovelace(amount)
  expect j__seq(j__v3)
  let j__v4 = jvalue.without_lovelace(funds.received)
  expect j__seq(j__v4)
  let j__v5 = jvalue.add(j__v3, j__v4)
  expect j__seq(j__v5)
  let j__memo6 = Note { to: to, tag: tag }
  expect or {
      jvalue.depositable(j__v5),
      fail @"#deposit:spend0.1",
    }
  let j__deposits7 = jfunds.add_deposit([], j__target2, j__v5, j__memo6)
  expect or {
      jvalue.same(j__v1, funds.received),
      fail @"#funds:spend0.1",
    }
  Received { state: State { owner: state.owner, tipped: state.tipped + amount, last_tag: tag }, accepted: j__v1, deposits: j__deposits7 }
}

/// Tipper.jsc:33:3 `action refund(to: Key, amount: Int, bonus: Bool) only owner`
pub fn refund(state: State, to: ByteArray, amount: Int, bonus: Bool, funds: Funds) -> Outcome {
  expect or {
      check__key(to),
      fail @"#input:spend1.0",
    }
  // Tipper.jsc:34:5
  expect or {
      (amount > 0) && (amount <= state.tipped),
      fail @"refund out of range",
    }
  // Tipper.jsc:35:5
  let j__to8 = jaddr.wallet(to)
  let j__v9 = jvalue.lovelace(amount)
  expect j__seq(j__v9)
  expect or {
      jvalue.sendable(j__v9, funds.policy),
      fail @"#send:spend1.1",
    }
  let j__sends10 = jfunds.add_send([], j__to8, j__v9, jfunds.inline(Receipt { to: to, amount: amount }))
  // Tipper.jsc:36:5
  let j__sends14 = if bonus {
    // Tipper.jsc:37:7
    let j__to11 = jaddr.wallet(to)
    let j__v12 = jvalue.lovelace(2000000)
    expect j__seq(j__v12)
    expect or {
        jvalue.sendable(j__v12, funds.policy),
        fail @"#send:spend1.2",
      }
    let j__sends13 = jfunds.add_send(j__sends10, j__to11, j__v12, jfunds.inline(Bonus { factor: 2 }))
    j__sends13
  } else {
    j__sends10
  }
  expect j__seq(j__sends14)
  Outcome { state: State { owner: state.owner, tipped: state.tipped - amount, last_tag: state.last_tag }, sends: list.reverse(j__sends14) }
}

/// Tipper.jsc:42:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Tipper.jsc:43:5
  let j__amount15 = ctx.balance
  expect or {
      j__amount15 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts16 = if j__amount15 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount15)
    }
  j__payouts16
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}

/// (generated) A Tips.State input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__tips__state(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v)))) && check__map__key__int(builtin.head_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v))))) && check__value(builtin.head_list(builtin.tail_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))) && check__opt__tips__last(builtin.head_list(builtin.tail_list(builtin.tail_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))))
}

/// (generated) A Map<Key, Int> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__map__key__int(v: Data) -> Bool {
  jmap.keys_ok_data(v, fn(k) { builtin.length_of_bytearray(k) == 28 })
}

/// (generated) A Value input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__value(v: Data) -> Bool {
  !jvalue.is_empty(jvalue.from_data(v)) || builtin.null_list(builtin.un_map_data(v))
}

/// (generated) A Option<Tips.Last> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__opt__tips__last(v: Data) -> Bool {
  let Pair(tag, fs) = builtin.un_constr_data(v)
  if tag == 0 {
    check__tips__last(builtin.head_list(fs))
  } else {
    True
  }
}

/// (generated) A Tips.Last input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__tips__last(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v)))) && check__value(builtin.head_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))
}

/// (generated) Decodes a Instance<Tips> checked input, failing with k on another shape (ADR-0018 D5).
fn dec__instance(d: Data, k: String) -> ForeignInstance {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0 && !builtin.null_list(fs),
    fail k,
  }
  let v0 = j__bytes(builtin.head_list(fs))
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = j__bytes(builtin.head_list(f1))
  expect j__seq(v1)
  expect or {
    builtin.null_list(builtin.tail_list(f1)),
    fail k,
  }
  ForeignInstance { policy: v0, instance: v1 }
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

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}

/// (generated) Decodes a Tips.State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__tips__state(d: Data, k: String) -> Tips_State {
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
  let v1 = dec__map__key__int(builtin.head_list(f1), k)
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    !builtin.null_list(f2),
    fail k,
  }
  let v2 = jvalue.to_wire(jvalue.from_data(builtin.head_list(f2)))
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    !builtin.null_list(f3),
    fail k,
  }
  let v3 = dec__opt__tips__last(builtin.head_list(f3), k)
  expect j__seq(v3)
  let f4 = builtin.tail_list(f3)
  expect or {
    builtin.null_list(f4),
    fail k,
  }
  Tips_State { owner: v0, credits: v1, taken: v2, last: v3 }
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

/// (generated) Decodes a Option<Tips.Last> checked input, failing with k on another shape (ADR-0018 D5).
fn dec__opt__tips__last(d: Data, k: String) -> Option<Tips_Last> {
  let Pair(t, fs) = builtin.un_constr_data(d)
  if t == 0 {
    expect or {
      !builtin.null_list(fs) && builtin.null_list(builtin.tail_list(fs)),
      fail k,
    }
    let x = dec__tips__last(builtin.head_list(fs), k)
    Some(x)
  } else {
    expect or {
      t == 1 && builtin.null_list(fs),
      fail k,
    }
    None
  }
}

/// (generated) Decodes a Tips.Last checked input, failing with k on another shape (ADR-0018 D5).
fn dec__tips__last(d: Data, k: String) -> Tips_Last {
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
  let v1 = jvalue.to_wire(jvalue.from_data(builtin.head_list(f1)))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    builtin.null_list(f2),
    fail k,
  }
  Tips_Last { by: v0, value: v1 }
}
