//// `.jsc`'s `std/certs` (ADR-0018 M3c, ADR-0010 r2), with julc-state-api's `Certs` meaning: each check tests one
//// certificate constructor exactly, over JOUST's `TxCert` (`joust/ledger`: JuLC's constructors in the ledger's tag order,
//// the deposit and refund as `Option<Int>`, review F19 on #226). A stake-and-vote delegation (`StakeVote`) is no
//// stake-only delegation.
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.
//// The dsl's module (the M3 interface note): the processor's purpose checks live in `joust/purposes`.

use cardano/address.{Credential, Script}
use joust/ledger.{
  AlwaysAbstain, DelegStaking, Delegatee, RegDRep, RegDeleg, RegStaking, Stake,
  StakeVote, TxCert, UnRegDRep, UnRegStaking, UpdateDRep, Vote,
}

/// `isRegistration(cert)`: a stake credential's registration (JuLC's `RegStaking`, with or without a deposit).
/// JuLC twin: `Certs.isRegistration`.
pub fn is_registration(cert: TxCert) -> Bool {
  when cert is {
    RegStaking { .. } -> True
    _ -> False
  }
}

/// `delegatesOnlyTo(cert, pool)`: a delegation (`DelegStaking` or `RegDeleg`) of stake only, to exactly `pool`.
/// JuLC twin: `Certs.delegatesOnlyTo`.
pub fn delegates_only_to(cert: TxCert, pool: ByteArray) -> Bool {
  when cert is {
    DelegStaking { delegatee, .. } -> stake_only_to(delegatee, pool)
    RegDeleg { delegatee, .. } -> stake_only_to(delegatee, pool)
    _ -> False
  }
}

/// `isDRepLifecycle(cert)`: a DRep's registration or update (JuLC's `RegDRep`, `UpdateDRep`).
/// JuLC twin: `Certs.isDRepLifecycle`.
pub fn is_drep_lifecycle(cert: TxCert) -> Bool {
  when cert is {
    RegDRep { .. } -> True
    UpdateDRep { .. } -> True
    _ -> False
  }
}

/// JuLC twin: `Certs.stakeOnlyTo` (the pool's hash compared by its bytes, `ByteStringLib.equals`).
fn stake_only_to(d: Delegatee, pool: ByteArray) -> Bool {
  when d is {
    Stake { pool_id } -> pool_id == pool
    _ -> False
  }
}

const cred: Credential =
  Script(#"01010101010101010101010101010101010101010101010101010101")

const pool_a: ByteArray =
  #"0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a"

const pool_b: ByteArray =
  #"0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"

test registration_is_only_reg_staking_with_or_without_a_deposit() {
  and {
    is_registration(RegStaking { credential: cred, deposit: Some(2000000) }),
    is_registration(RegStaking { credential: cred, deposit: None }),
    !is_registration(UnRegStaking { credential: cred, refund: Some(2000000) }),
    !is_registration(
      RegDeleg {
        credential: cred,
        delegatee: Stake { pool_id: pool_a },
        deposit: 2,
      },
    ),
    !is_registration(RegDRep { credential: cred, deposit: 2 }),
  }
}

test delegates_only_to_the_pool_and_stake_only() {
  and {
    delegates_only_to(
      DelegStaking { credential: cred, delegatee: Stake { pool_id: pool_a } },
      pool_a,
    ),
    delegates_only_to(
      RegDeleg {
        credential: cred,
        delegatee: Stake { pool_id: pool_a },
        deposit: 2,
      },
      pool_a,
    ),
    !delegates_only_to(
      DelegStaking { credential: cred, delegatee: Stake { pool_id: pool_b } },
      pool_a,
    ),
    !delegates_only_to(
      DelegStaking {
        credential: cred,
        delegatee: StakeVote { pool_id: pool_a, d_rep: AlwaysAbstain },
      },
      pool_a,
    ),
    !delegates_only_to(
      DelegStaking {
        credential: cred,
        delegatee: Vote { d_rep: AlwaysAbstain },
      },
      pool_a,
    ),
    !delegates_only_to(RegDRep { credential: cred, deposit: 2 }, pool_a),
  }
}

test drep_lifecycle_is_registration_or_update() {
  and {
    is_drep_lifecycle(RegDRep { credential: cred, deposit: 2 }),
    is_drep_lifecycle(UpdateDRep { credential: cred }),
    !is_drep_lifecycle(UnRegDRep { credential: cred, refund: 2 }),
    !is_drep_lifecycle(
      DelegStaking {
        credential: cred,
        delegatee: Vote { d_rep: AlwaysAbstain },
      },
    ),
  }
}
