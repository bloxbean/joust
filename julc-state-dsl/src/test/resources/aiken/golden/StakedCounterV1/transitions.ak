//// GENERATED from StakedCounterV1.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StakedCounterV1's transitions: one function per init, action, destroy and view of the .jsc, in source order,
//// each with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The
//// validator re-runs them; authorisation and every transaction check live in the validator, as in the Java
//// lowering.

use aiken/builtin
use aiken/collection/list
use joust/address as jaddr
use joust/certs as j__certs
use joust/context.{Ctx}
use joust/funds.{Send} as jfunds
use joust/ledger as j__ledger
use joust/payout.{Payout}
use joust/value as jvalue
use org/julclang/state/examples/dsl/staked_counter_v1/types.{Config, State}

/// StakedCounterV1.jsc:14:3 `init() payable`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { admin: ctx.caller, successor: #"", count: 0 }
}

/// StakedCounterV1.jsc:18:3 `action increment()`
pub fn increment(state: State) -> State {
  State { admin: state.admin, successor: state.successor, count: state.count + 1 }
}

/// StakedCounterV1.jsc:22:3 `action setSuccessor(next: Bytes) only admin`
pub fn set_successor(state: State, next: ByteArray) -> State {
  // StakedCounterV1.jsc:23:5
  expect or {
      state.successor == #"",
      fail @"the successor is set once",
    }
  State { admin: state.admin, successor: next, count: state.count }
}

/// StakedCounterV1.jsc:27:3 `destroy upgrade() only admin migrates successor`
pub fn upgrade(_state: State, _ctx: Ctx) -> List<Payout> {
  []
}

/// StakedCounterV1.jsc:29:3 `withdraw collect(amount: Int) quorum params.council params.quorum`
pub fn collect(params: Config, amount: Int) -> List<Send> {
  let params__payee = dec__key(params.payee, @"#params:withdraw0.0")
  expect j__seq(params__payee)
  // StakedCounterV1.jsc:30:5
  let j__sends4 = if amount > 0 {
    // StakedCounterV1.jsc:31:7
    let j__to1 = jaddr.wallet(params.payee)
    let j__v2 = jvalue.lovelace(amount)
    expect j__seq(j__v2)
    let j__sends3 = jfunds.add_send([], j__to1, j__v2, jfunds.no_datum())
    j__sends3
  } else {
    []
  }
  expect j__seq(j__sends4)
  j__sends4
}

/// StakedCounterV1.jsc:35:3 `certify certificate(cert: TxCert) quorum params.council params.quorum`
pub fn u_6365727469666963617465(params: Config, cert: j__ledger.TxCert) -> Bool {
  let params__pool = j__bytes(params.pool)
  expect j__seq(params__pool)
  j__certs.is_registration(cert) || j__certs.delegates_only_to(cert, params.pool)
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__list__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v)))) && check__key(builtin.head_list(builtin.tail_list(builtin.tail_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))))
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
