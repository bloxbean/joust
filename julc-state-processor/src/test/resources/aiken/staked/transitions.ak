//// Test fixture: Staked's transitions (the Java twin's lowering, by hand).

use aiken/collection/list
use aiken/collection/pairs
use cardano/address.{Address, VerificationKey}
use cardano/governance.{Abstain, GovernanceActionId, Vote, Voter, Yes}
use cardano/transaction.{NoDatum}
use joust/context.{Ctx}
use joust/funds.{Send}
use joust/ledger.{
  DelegStaking, ProposalProcedure, RegDRep, RegDeleg, RegStaking, Stake,
  TreasuryWithdrawal, TxCert, UpdateDRep,
}
use joust/payout.{Payout}
use joust/value
use t/aiken/staked/types.{Config, State}

fn wallet(key: ByteArray) -> Address {
  Address { payment_credential: VerificationKey(key), stake_credential: None }
}

pub fn open(_params: Config, ctx: Ctx) -> State {
  State { deposits: ctx.received }
}

pub fn deposit(s__: State, ctx: Ctx) -> State {
  expect or {
      ctx.received > 0,
      fail @"deposit some ADA",
    }
  State { deposits: s__.deposits + ctx.received }
}

pub fn close(_s__: State, params: Config, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), params.payee, ctx.balance)
}

pub fn collect(params: Config, amount: Int) -> List<Send> {
  if amount == 0 {
    []
  } else {
    [Send { to: wallet(params.payee), value: value.lovelace(amount), datum: NoDatum }]
  }
}

fn is_registration(cert: TxCert) -> Bool {
  when cert is {
    RegStaking { .. } -> True
    _ -> False
  }
}

fn delegates_only_to(cert: TxCert, pool: ByteArray) -> Bool {
  when cert is {
    DelegStaking { delegatee: Stake { pool_id }, .. } -> pool_id == pool
    RegDeleg { delegatee: Stake { pool_id }, .. } -> pool_id == pool
    _ -> False
  }
}

fn is_drep_lifecycle(cert: TxCert) -> Bool {
  when cert is {
    RegDRep { .. } -> True
    UpdateDRep { .. } -> True
    _ -> False
  }
}

pub fn certificate(params: Config, cert: TxCert) -> Bool {
  is_registration(cert) || delegates_only_to(cert, params.pool) || is_drep_lifecycle(
    cert,
  )
}

pub fn vote(_params: Config, _voter: Voter, _action: GovernanceActionId, vote: Vote) -> Bool {
  let abstains = vote == Abstain
  expect or {
      !abstains,
      fail @"no abstention",
    }
  vote == Yes
}

/// As the Java twin's totalOf: for each key (repeats included), its value through get, the first entry with that key
/// (#244 Fable r5 V112: not the sum of every entry's value).
pub fn proposal(params: Config, p: ProposalProcedure) -> Bool {
  when p.governance_action is {
    TreasuryWithdrawal { beneficiaries, .. } ->
      list.foldl(
        beneficiaries,
        0,
        fn(b, sum) {
          expect Some(v) = pairs.get_first(beneficiaries, b.1st)
          sum + v
        },
      ) <= params.cap
    _ -> True
  }
}
