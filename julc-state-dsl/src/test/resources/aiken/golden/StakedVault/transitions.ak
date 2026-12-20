//// GENERATED from StakedVault.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StakedVault's transitions: one function per init, action, destroy and view of the .jsc, in source order, each
//// with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The
//// validator re-runs them; authorisation and every transaction check live in the validator, as in the Java
//// lowering.

use aiken/builtin
use aiken/collection/list
use aiken/collection/pairs
use cardano/governance
use joust/address as jaddr
use joust/certs as j__certs
use joust/context.{Ctx}
use joust/funds.{Send} as jfunds
use joust/ledger as j__ledger
use joust/payout.{Payout}
use joust/value as jvalue
use org/julclang/state/examples/dsl/staked_vault/types.{Config, State}

/// StakedVault.jsc:14:3 `init() payable`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { deposits: ctx.received }
}

/// StakedVault.jsc:18:3 `action deposit() payable`
pub fn deposit(state: State, ctx: Ctx) -> State {
  // StakedVault.jsc:19:5
  expect or {
      ctx.received > 0,
      fail @"deposit some ADA",
    }
  State { deposits: state.deposits + ctx.received }
}

/// StakedVault.jsc:23:3 `destroy close() quorum params.council params.quorum`
pub fn close(_state: State, params: Config, ctx: Ctx) -> List<Payout> {
  let params__payee = dec__key(params.payee, @"#params:spend1.0")
  expect j__seq(params__payee)
  // StakedVault.jsc:24:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], params.payee, j__amount1)
    }
  j__payouts2
}

/// StakedVault.jsc:28:3 `withdraw collect(amount: Int) quorum params.council params.quorum`
pub fn collect(params: Config, amount: Int) -> List<Send> {
  let params__payee = dec__key(params.payee, @"#params:withdraw0.0")
  expect j__seq(params__payee)
  // StakedVault.jsc:29:5
  let j__sends6 = if amount > 0 {
    // StakedVault.jsc:30:7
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

/// StakedVault.jsc:35:3 `certify certificate(cert: TxCert) quorum params.council params.quorum`
pub fn u_6365727469666963617465(params: Config, cert: j__ledger.TxCert) -> Bool {
  let params__pool = j__bytes(params.pool)
  expect j__seq(params__pool)
  j__certs.is_registration(cert) || j__certs.delegates_only_to(cert, params.pool) || j__certs.is_drep_lifecycle(cert)
}

/// StakedVault.jsc:39:3 `vote vote(voter: Voter, action: GovernanceActionId, choice: Vote) quorum params.council params.quorum`
pub fn vote(_params: Config, _voter: governance.Voter, _action: governance.GovernanceActionId, _choice: governance.Vote) -> Bool {
  True
}

/// StakedVault.jsc:42:3 `propose proposal(p: ProposalProcedure)`
pub fn proposal(params: Config, p: j__ledger.ProposalProcedure) -> Bool {
  let params__cap = j__int(params.cap)
  expect j__seq(params__cap)
  when p.governance_action is {
    j__ledger.TreasuryWithdrawal { beneficiaries: withdrawals, .. } -> list.foldl(pairs.values(withdrawals), 0, fn(j__x7, j__acc8) { j__acc8 + j__x7 }) <= params.cap
    _ -> True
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

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}
