//// Test fixture: Rewarder's transitions (the Java twin's lowering, by hand).

use cardano/address.{Address, VerificationKey}
use cardano/certificate.{Certificate, RegisterCredential}
use cardano/governance.{GovernanceActionId, Vote, Voter}
use cardano/transaction.{NoDatum}
use joust/context.{Ctx}
use joust/funds.{Send}
use joust/value
use t/aiken/rewarder/types.{Config, State}

pub fn open(_params: Config) -> State {
  State { n: 0 }
}

pub fn bump(s__: State) -> State {
  State { n: s__.n + 1 }
}

pub fn collect(params: Config, amount: Int, memo: Int, _ctx: Ctx) -> List<Send> {
  expect or {
      memo >= 0,
      fail @"memo must not be negative",
    }
  [
    Send {
      to: Address {
        payment_credential: VerificationKey(params.payee),
        stake_credential: None,
      },
      value: value.lovelace(amount),
      datum: NoDatum,
    },
  ]
}

pub fn vote(_params: Config, _voter: Voter, _action: GovernanceActionId, _vote: Vote) -> Bool {
  True
}

pub fn certificate(_params: Config, cert: Certificate) -> Bool {
  when cert is {
    RegisterCredential { .. } -> True
    _ -> False
  }
}
