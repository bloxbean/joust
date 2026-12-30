//// GENERATED from StakedDesk.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StakedDesk's transitions: one function per init, action, destroy and view of the .jsc, in source order, each
//// with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The
//// validator re-runs them; authorisation and every transaction check live in the validator, as in the Java
//// lowering.

use aiken/builtin
use aiken/collection/list
use cardano/governance
use joust/address as jaddr
use joust/certs as j__certs
use joust/context.{Ctx}
use joust/funds.{DepositClaim, Funds, Send} as jfunds
use joust/ledger as j__ledger
use joust/value as jvalue
use org/julclang/state/examples/dsl/staked_desk/types.{Config, Deposit_Bytes, Oracle_State, Received, State}

/// StakedDesk.jsc:14:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { clerk: ctx.caller, credits: 0, price: 0 }
}

/// StakedDesk.jsc:18:3 `action credit() receives`
pub fn credit(state: State, _ctx: Ctx, funds: Funds) -> State {
  let j__deposits = deposits_in__key(funds.deposits, @"#memo:spend0.1")
  expect j__seq(j__deposits)
  // StakedDesk.jsc:19:5
  expect or {
      !list.is_empty(j__deposits),
      fail @"nothing deposited",
    }
  State { clerk: state.clerk, credits: state.credits + list.length(j__deposits), price: state.price }
}

/// StakedDesk.jsc:23:3 `action quote() open`
pub fn quote(state: State, _params: Config, p: Oracle_State) -> State {
  expect or {
      check__oracle__state(p),
      fail @"#read:spend1.1",
    }
  let p__checked = dec__oracle__state(p, @"#read:spend1.1")
  expect j__seq(p__checked)
  State { clerk: state.clerk, credits: state.credits, price: p.price }
}

/// StakedDesk.jsc:27:3 `action lodge(policy: Hash, name: Bytes, qty: Int) payable`
pub fn lodge(state: State, policy: ByteArray, name: ByteArray, qty: Int, _ctx: Ctx, funds: Funds) -> Received {
  expect or {
      check__key(policy),
      fail @"#input:spend2.0",
    }
  // StakedDesk.jsc:28:5
  expect or {
      qty > 0,
      fail @"lodge something",
    }
  // StakedDesk.jsc:29:5
  let j__value1 = jvalue.asset(policy, name, qty)
  expect j__seq(j__value1)
  expect or {
      jvalue.acceptable_asset(policy, name, qty, funds.policy),
      fail @"#accept:spend2.1",
    }
  expect or {
      jvalue.same(j__value1, funds.received),
      fail @"#funds:spend2.1",
    }
  Received { state: state, accepted: j__value1 }
}

/// StakedDesk.jsc:33:3 `withdraw collect(amount: Int) quorum params.council params.quorum`
pub fn collect(params: Config, amount: Int) -> List<Send> {
  let params__payee = dec__key(params.payee, @"#params:withdraw0.0")
  expect j__seq(params__payee)
  // StakedDesk.jsc:34:5
  let j__sends5 = if amount > 0 {
    // StakedDesk.jsc:35:7
    let j__to2 = jaddr.wallet(params.payee)
    let j__v3 = jvalue.lovelace(amount)
    expect j__seq(j__v3)
    let j__sends4 = jfunds.add_send([], j__to2, j__v3, jfunds.no_datum())
    j__sends4
  } else {
    []
  }
  expect j__seq(j__sends5)
  j__sends5
}

/// StakedDesk.jsc:39:3 `certify certificate(cert: TxCert) quorum params.council params.quorum`
pub fn u_6365727469666963617465(params: Config, cert: j__ledger.TxCert) -> Bool {
  let params__pool = j__bytes(params.pool)
  expect j__seq(params__pool)
  j__certs.is_registration(cert) || j__certs.delegates_only_to(cert, params.pool)
}

/// StakedDesk.jsc:42:3 `vote decide(voter: Voter, action: GovernanceActionId, choice: Vote) quorum params.council params.quorum`
pub fn decide(_params: Config, _voter: governance.Voter, _action: governance.GovernanceActionId, _choice: governance.Vote) -> Bool {
  True
}

/// StakedDesk.jsc:44:3 `propose guard(p: ProposalProcedure)`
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
  check__list__key(builtin.head_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v))))) && check__key(builtin.head_list(builtin.tail_list(builtin.tail_list(builtin.tail_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v))))))))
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

/// (generated) A receiving action's deposits, each memo decoded as Key (ADR-0011 D3).
fn deposits_in__key(ds: List<DepositClaim>, k: String) -> List<Deposit_Bytes> {
  when ds is {
    [] -> []
    [d, ..rest] -> {
      let tail = deposits_in__key(rest, k)
      expect j__seq(tail)
      let memo = dec__key(d.memo, k)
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

/// (generated) A Oracle.State input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__oracle__state(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) Decodes a Oracle.State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__oracle__state(d: Data, k: String) -> Oracle_State {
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
  Oracle_State { publisher: v0, price: v1, updated_at: v2 }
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

/// (generated) An ByteArray leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__bytes(d: Data) -> ByteArray {
  if builtin.choose_data(d, False, False, False, False, True) {
    builtin.un_b_data(d)
  } else {
    fail
  }
}
