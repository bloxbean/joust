//// GENERATED from Twin.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Twin's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/twin/types.{Inner, O, State}

/// Twin.jsc:13:3 `init(tag: Bytes)`
pub fn init(tag: ByteArray, ctx: Ctx) -> State {
  State { tag: tag, inner: Inner { owner: ctx.caller, n: 0 } }
}

/// Twin.jsc:18:3 `action touch() open`
pub fn touch(state: State) -> State {
  state
}

/// Twin.jsc:22:3 `owned init O.make(t: shared)`
pub fn make(_t: State, ctx: Ctx) -> O {
  O { owner: ctx.caller, n: 0 }
}

/// Twin.jsc:26:3 `owned action O.inc() only owner`
pub fn inc(state: O) -> O {
  let state__checked = dec__o(state, @"#state:spend1.1")
  expect j__seq(state__checked)
  O { owner: state.owner, n: state.n + 1 }
}

/// Twin.jsc:30:3 `owned destroy O.end() only owner`
pub fn end(state: O, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__o(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  // Twin.jsc:31:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) Decodes a O checked input, failing with k on another shape (ADR-0018 D5).
fn dec__o(d: Data, k: String) -> O {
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
  O { owner: v0, n: v1 }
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

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}
