//// GENERATED from Treasury.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Treasury's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/address as jaddr
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/treasury/types.{Config, CouncilChanged, Frozen, Outcome, Paid, State}

/// Treasury.jsc:16:3 `init(council: List<Key>, quorum: Int) payable`
pub fn init(params: Config, council: List<ByteArray>, quorum: Int, _ctx: Ctx) -> State {
  expect or {
      check__list__key(council),
      fail @"#input:mint0.1",
    }
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { council: council, quorum: quorum, frozen: False }
}

/// Treasury.jsc:20:3 `action fund() payable`
pub fn fund(state: State, ctx: Ctx) -> State {
  // Treasury.jsc:21:5
  expect or {
      ctx.received > 0,
      fail @"fund with some ADA",
    }
  state
}

/// Treasury.jsc:26:3 `action pay(to: Key, amount: Int) quorum council quorum`
pub fn pay(state: State, params: Config, to: ByteArray, amount: Int, ctx: Ctx) -> Outcome {
  expect or {
      check__key(to),
      fail @"#input:spend1.0",
    }
  let params__max_payout = j__int(params.max_payout)
  expect j__seq(params__max_payout)
  // Treasury.jsc:27:5
  expect or {
      !state.frozen,
      fail @"the treasury is frozen",
    }
  // Treasury.jsc:28:5
  expect or {
      (amount > 0) && (amount <= params.max_payout),
      fail @"amount out of range",
    }
  // Treasury.jsc:29:5
  expect or {
      amount <= ctx.balance,
      fail @"not enough funds",
    }
  // Treasury.jsc:30:5
  expect or {
      amount >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts1 = if amount == 0 {
      []
    } else {
      payout.add([], to, amount)
    }
  // Treasury.jsc:31:5
  let j__events2 = [Paid { to: to, amount: amount }]
  Outcome { state: state, payouts: j__payouts1, events: j__events2 }
}

/// Treasury.jsc:36:3 `action rotate(newCouncil: List<Key>, newQuorum: Int) quorum council quorum`
pub fn rotate(state: State, new_council: List<ByteArray>, new_quorum: Int) -> Outcome {
  expect or {
      check__list__key(new_council),
      fail @"#input:spend2.0",
    }
  // Treasury.jsc:37:5
  let j__events3 = [CouncilChanged { members: list.length(new_council), quorum: new_quorum }]
  Outcome { state: State { council: new_council, quorum: new_quorum, frozen: state.frozen }, payouts: [], events: j__events3 }
}

/// Treasury.jsc:42:3 `action freeze(on: Bool) authorized params.guardian`
pub fn freeze(state: State, on: Bool) -> Outcome {
  // Treasury.jsc:43:5
  let j__events4 = [Frozen { frozen: on }]
  Outcome { state: State { council: state.council, quorum: state.quorum, frozen: on }, payouts: [], events: j__events4 }
}

/// Treasury.jsc:48:3 `destroy close(to: Key) quorum council quorum`
pub fn close(_state: State, to: ByteArray, ctx: Ctx) -> List<Payout> {
  expect or {
      check__key(to),
      fail @"#input:spend4.0",
    }
  // Treasury.jsc:49:5
  let j__amount5 = ctx.balance
  expect or {
      j__amount5 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts6 = if j__amount5 == 0 {
      []
    } else {
      payout.add([], to, j__amount5)
    }
  j__payouts6
}

/// Treasury.jsc:53:3 `invariant reachable`
pub fn invariant__reachable(state: State) -> Bool {
  (state.quorum > 0) && (state.quorum <= list.length(state.council))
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
  jaddr.credential_ok(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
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
