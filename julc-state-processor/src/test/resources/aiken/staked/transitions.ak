//// Test fixture: Staked's transitions (the Java twin's lowering, by hand).

use aiken/collection/list
use cardano/address.{Address, VerificationKey}
use cardano/certificate.{
  Certificate, DelegateBlockProduction, DelegateCredential,
  RegisterAndDelegateCredential, RegisterCredential,
  RegisterDelegateRepresentative, UpdateDelegateRepresentative,
}
use cardano/governance.{
  Abstain, GovernanceActionId, ProposalProcedure, TreasuryWithdrawal, Vote,
  Voter, Yes,
}
use cardano/transaction.{NoDatum}
use joust/context.{Ctx}
use joust/funds.{Send}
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

fn is_registration(cert: Certificate) -> Bool {
  when cert is {
    RegisterCredential { .. } -> True
    _ -> False
  }
}

fn delegates_only_to(cert: Certificate, pool: ByteArray) -> Bool {
  when cert is {
    DelegateCredential { delegate: DelegateBlockProduction { stake_pool }, .. } ->
      stake_pool == pool
    RegisterAndDelegateCredential {
      delegate: DelegateBlockProduction { stake_pool },
      ..
    } -> stake_pool == pool
    _ -> False
  }
}

fn is_drep_lifecycle(cert: Certificate) -> Bool {
  when cert is {
    RegisterDelegateRepresentative { .. } -> True
    UpdateDelegateRepresentative { .. } -> True
    _ -> False
  }
}

pub fn certificate(params: Config, cert: Certificate) -> Bool {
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

pub fn proposal(params: Config, p: ProposalProcedure) -> Bool {
  when p.governance_action is {
    TreasuryWithdrawal { beneficiaries, .. } ->
      list.foldl(beneficiaries, 0, fn(b, sum) { sum + b.2nd }) <= params.cap
    _ -> True
  }
}
