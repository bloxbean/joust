//// The script purposes besides mint and spend (ADR-0010; ADR-0026 M3): what the JuLC validator's purpose entrypoints
//// decide before they run a handler. The owner of a certificate or a voter (a script credential), and the claimant of
//// a withdrawal's sends.

use aiken/crypto
use cardano/address.{Credential, Script, VerificationKey}
use cardano/certificate.{
  Certificate, DelegateCredential, RegisterAndDelegateCredential,
  RegisterCredential, RegisterDelegateRepresentative,
  UpdateDelegateRepresentative,
}
use cardano/governance.{
  ConstitutionalCommitteeMember, DelegateRepresentative, StakePool, Voter,
}
use cardano/transaction.{OutputReference}

/// A script credential's hash; a key fails.
///
/// JuLC twin: ValidatorGenerator's `scriptHashOf(c)`.
pub fn script_hash(c: Credential) -> ByteArray {
  when c is {
    Script(h) -> h
    VerificationKey(_) -> fail
  }
}

/// The script of a certificate the handler may judge: registration, delegation, registration with delegation, and
/// DRep registration and update. Any other certificate (unregistration, committee, pool) fails before the handler runs
/// (ADR-0010 r2).
///
/// JuLC twin: ValidatorGenerator's `certOwner(c)`.
pub fn cert_owner(c: Certificate) -> ByteArray {
  when c is {
    RegisterCredential { credential, .. } -> script_hash(credential)
    DelegateCredential { credential, .. } -> script_hash(credential)
    RegisterAndDelegateCredential { credential, .. } -> script_hash(credential)
    RegisterDelegateRepresentative { delegate_representative, .. } ->
      script_hash(delegate_representative)
    UpdateDelegateRepresentative { delegate_representative } ->
      script_hash(delegate_representative)
    _ -> fail
  }
}

/// The script of a voter: a DRep or a committee member; a stake pool fails.
///
/// JuLC twin: ValidatorGenerator's `voterOwner(v)`.
pub fn voter_owner(v: Voter) -> ByteArray {
  when v is {
    ConstitutionalCommitteeMember(c) -> script_hash(c)
    DelegateRepresentative(c) -> script_hash(c)
    StakePool(_) -> fail
  }
}

/// The claimant of a withdrawal's sends in the output registry: a reference no real input can have (index -1).
///
/// JuLC twin: ValidatorGenerator's `rewardRef(h)`.
pub fn reward_ref(h: ByteArray) -> OutputReference {
  OutputReference { transaction_id: crypto.blake2b_256(h), output_index: -1 }
}

// ------------------------------------------------------------------------------------------------ tests

const s = #"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

test owners_of_script_credentials() {
  and {
    script_hash(Script(s)) == s,
    voter_owner(DelegateRepresentative(Script(s))) == s,
    voter_owner(ConstitutionalCommitteeMember(Script(s))) == s,
    cert_owner(UpdateDelegateRepresentative(Script(s))) == s,
  }
}

test a_key_has_no_owner() fail {
  script_hash(VerificationKey(s)) == s || True
}

test a_stake_pool_voter_has_no_owner() fail {
  voter_owner(StakePool(s)) == s || True
}

test reward_ref_has_index_minus_one() {
  reward_ref(s).output_index == -1
}
