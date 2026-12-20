//// GENERATED from StakedCounterV2.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StakedCounterV2's transitions: one function per init, action, destroy and view of the .jsc, in source order,
//// each with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The
//// validator re-runs them; authorisation and every transaction check live in the validator, as in the Java
//// lowering.

use aiken/builtin
use aiken/collection/list
use cardano/governance
use joust/address as jaddr
use joust/certs as j__certs
use joust/context.{Ctx}
use joust/funds.{Send} as jfunds
use joust/ledger as j__ledger
use joust/payout.{Payout}
use joust/value as jvalue
use org/julclang/state/examples/dsl/staked_counter_v2/types.{Config, StakedCounterV1_State, State}

/// StakedCounterV2.jsc:14:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { admin: ctx.caller, count: 0, step: 1 }
}

/// StakedCounterV2.jsc:18:3 `init migrate from params.previous(old: StakedCounterV1.State)`
pub fn migrate(params: Config, old: StakedCounterV1_State) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint2.0",
    }
  expect or {
      check__staked_counter_v1__state(old),
      fail @"#old:mint2.1",
    }
  let old__checked = dec__staked_counter_v1__state(old, @"#old:mint2.1")
  expect j__seq(old__checked)
  State { admin: old.admin, count: old.count, step: 1 }
}

/// StakedCounterV2.jsc:22:3 `action increment()`
pub fn increment(state: State) -> State {
  State { admin: state.admin, count: state.count + state.step, step: state.step }
}

/// StakedCounterV2.jsc:26:3 `destroy close() only admin`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // StakedCounterV2.jsc:27:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.admin, j__amount1)
    }
  j__payouts2
}

/// StakedCounterV2.jsc:30:3 `withdraw collect(amount: Int) quorum params.council params.quorum`
pub fn collect(params: Config, amount: Int) -> List<Send> {
  let params__payee = dec__key(params.payee, @"#params:withdraw0.0")
  expect j__seq(params__payee)
  // StakedCounterV2.jsc:31:5
  let j__sends6 = if amount > 0 {
    // StakedCounterV2.jsc:32:7
    let j__to3 = jaddr.wallet(params.payee)
    let j__v4 = jvalue.lovelace(amount)
    expect j__seq(j__v4)
    let j__sends5 = jfunds.add_send([], j__to3, j__v4, jfunds.no_datum())
    j__sends5
  } else {
    []
  }
  expect j__seq(j__sends6)
  j__sends6
}

/// StakedCounterV2.jsc:36:3 `certify certificate(cert: TxCert) quorum params.council params.quorum`
pub fn u_6365727469666963617465(_params: Config, cert: j__ledger.TxCert) -> Bool {
  j__certs.is_registration(cert)
}

/// StakedCounterV2.jsc:38:3 `vote decide(voter: Voter, action: GovernanceActionId, choice: Vote) quorum params.council params.quorum`
pub fn decide(_params: Config, _voter: governance.Voter, _action: governance.GovernanceActionId, _choice: governance.Vote) -> Bool {
  True
}

/// StakedCounterV2.jsc:40:3 `propose guard(p: ProposalProcedure)`
pub fn guard(_params: Config, _p: j__ledger.ProposalProcedure) -> Bool {
  True
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v)))) && check__list__key(builtin.head_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v))))) && check__key(builtin.head_list(builtin.tail_list(builtin.tail_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))))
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

/// (generated) A StakedCounterV1.State input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__staked_counter_v1__state(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) Decodes a StakedCounterV1.State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__staked_counter_v1__state(d: Data, k: String) -> StakedCounterV1_State {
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
  let v2 = j__int(builtin.head_list(f2))
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    builtin.null_list(f3),
    fail k,
  }
  StakedCounterV1_State { admin: v0, successor: v1, count: v2 }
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

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}
