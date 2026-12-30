//// GENERATED from Steward.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Steward's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use cardano/governance
use joust/address as jaddr
use joust/certs as j__certs
use joust/context.{Ctx}
use joust/funds.{Send} as jfunds
use joust/ledger as j__ledger
use joust/payout.{Payout}
use joust/time
use joust/value as jvalue
use org/julclang/state/examples/dsl/steward/types.{Config, State}

/// Steward.jsc:18:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { owner: ctx.caller }
}

/// Steward.jsc:22:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Steward.jsc:23:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend0.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// Steward.jsc:27:3 `withdraw take(amount: Int, to: Key, tip: Int) authorized params.gov`
pub fn take(params: Config, amount: Int, to: ByteArray, tip: Int, ctx: Ctx) -> List<Send> {
  expect or {
      check__key(to),
      fail @"#input:withdraw0.2",
    }
  let params__payee = dec__key(params.payee, @"#params:withdraw0.0")
  expect j__seq(params__payee)
  let params__deadline = j__int(params.deadline)
  expect j__seq(params__deadline)
  // Steward.jsc:28:5
  expect or {
      time.before(ctx, params.deadline),
      fail @"too late to withdraw",
    }
  // Steward.jsc:29:5
  expect or {
      tip <= amount,
      fail @"the tip is within the amount",
    }
  // Steward.jsc:30:5
  let j__sends6 = if (amount - tip) > 0 {
    // Steward.jsc:31:7
    let j__to3 = jaddr.wallet(to)
    let j__v4 = jvalue.lovelace(amount - tip)
    expect j__seq(j__v4)
    let j__sends5 = jfunds.add_send([], j__to3, j__v4, jfunds.no_datum())
    j__sends5
  } else {
    []
  }
  expect j__seq(j__sends6)
  // Steward.jsc:35:5
  let j__sends10 = if (tip > 1) || (tip < 0) {
    // Steward.jsc:36:7
    let j__to7 = jaddr.wallet(params.payee)
    let j__v8 = jvalue.lovelace(tip)
    expect j__seq(j__v8)
    let j__sends9 = jfunds.add_send(j__sends6, j__to7, j__v8, jfunds.no_datum())
    j__sends9
  } else {
    j__sends6
  }
  expect j__seq(j__sends10)
  list.reverse(j__sends10)
}

/// Steward.jsc:40:3 `certify anything(cert: TxCert) authorized params.gov`
pub fn anything(params: Config, cert: j__ledger.TxCert) -> Bool {
  let params__pool = j__bytes(params.pool)
  expect j__seq(params__pool)
  when cert is {
    j__ledger.RegStaking { deposit, .. } -> (when deposit is {
        Some(j__some11) -> j__some11
        None -> 0
      }) >= 0
    j__ledger.UnRegStaking { .. } -> True
    j__ledger.DelegStaking { delegatee, .. } -> {
      let j__v12 = delegatee_ok(delegatee, params.pool)
      expect j__seq(j__v12)
      j__v12 || j__certs.delegates_only_to(cert, params.pool)
    }
    j__ledger.RegDeleg { delegatee, deposit, .. } -> {
      let j__v13 = delegatee_ok(delegatee, params.pool)
      expect j__seq(j__v13)
      j__v13 && (deposit >= 0)
    }
    j__ledger.RegDRep { deposit, .. } -> deposit > 0
    j__ledger.UpdateDRep { .. } -> True
    j__ledger.UnRegDRep { .. } -> True
    j__ledger.PoolRegister { .. } -> True
    j__ledger.PoolRetire { .. } -> True
    j__ledger.AuthHotCommittee { .. } -> True
    j__ledger.ResignColdCommittee { .. } -> True
  }
}

/// Steward.jsc:55:3 `vote judge(voter: Voter, action: GovernanceActionId, choice: Vote) quorum params.council params.quorum`
pub fn judge(params: Config, _voter: governance.Voter, action: governance.GovernanceActionId, choice: governance.Vote) -> Bool {
  let params__banned = j__bytes(params.banned)
  expect j__seq(params__banned)
  // Steward.jsc:56:5
  let index_zero = action.proposal_procedure == 0
  (action.transaction != params.banned) && (index_zero || (when choice is {
        governance.Abstain -> True
        _ -> False
      }))
}

/// Steward.jsc:60:3 `fn delegateeOk`
pub fn delegatee_ok(d: j__ledger.Delegatee, pool: ByteArray) -> Bool {
  when d is {
    j__ledger.Stake { pool_id } -> pool_id == pool
    j__ledger.Vote { d_rep } -> when d_rep is {
        j__ledger.AlwaysAbstain -> True
        _ -> False
      }
    j__ledger.StakeVote { .. } -> False
  }
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  jaddr.credential_ok(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v)))) && check__list__key(builtin.head_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v))))) && check__key(builtin.head_list(builtin.tail_list(builtin.tail_list(builtin.tail_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v))))))))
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
