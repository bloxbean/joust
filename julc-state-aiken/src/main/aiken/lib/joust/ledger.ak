//// Ledger types JOUST decodes with its own Aiken declaration (ADR-0026 M3; review F19 on #226): a mirror of JuLC's
//// ledger records, constructor for constructor and field for field, so every context the ledger produces decodes.
////
//// Aiken stdlib v3.0.0 types `RegisterCredential.deposit` and `UnregisterCredential.refund` as `Never`. Conway's
//// `transTxCert` passes `Just deposit` and `Just refund` for the deposit-carrying registration and unregistration from
//// protocol version 10 on (`Nothing` was a v9-only bug), so a typed decode of the stdlib's `Certificate` would refuse a
//// ledger-produced certificate that JuLC accepts. JOUST's `TxCert` keeps them as `Option<Lovelace>`, as JuLC's
//// `TxCert.RegStaking(Credential, Optional<BigInteger>)` and `TxCert.UnRegStaking(Credential, Optional<BigInteger>)` do.

use aiken/builtin
use aiken/crypto.{ScriptHash}
use aiken/math/rational.{Rational}
use cardano/address.{Credential}
use cardano/assets.{Lovelace}
use cardano/governance.{
  Constitution, GovernanceActionId, Mandate, ProtocolVersion,
}

/// JuLC's `TxCert` (Plutus V3 `TxCert`), in its constructor order.
pub type TxCert {
  RegStaking { credential: Credential, deposit: Option<Lovelace> }
  UnRegStaking { credential: Credential, refund: Option<Lovelace> }
  DelegStaking { credential: Credential, delegatee: Delegatee }
  RegDeleg { credential: Credential, delegatee: Delegatee, deposit: Lovelace }
  RegDRep { credential: Credential, deposit: Lovelace }
  UpdateDRep { credential: Credential }
  UnRegDRep { credential: Credential, refund: Lovelace }
  PoolRegister { pool_id: ByteArray, pool_vfr: ByteArray }
  PoolRetire { pub_key_hash: ByteArray, epoch: Int }
  AuthHotCommittee { cold: Credential, hot: Credential }
  ResignColdCommittee { cold: Credential }
}

/// JuLC's `Delegatee` (Plutus V3 `Delegatee`).
pub type Delegatee {
  Stake { pool_id: ByteArray }
  Vote { d_rep: DRep }
  StakeVote { pool_id: ByteArray, d_rep: DRep }
}

/// JuLC's `DRep` (Plutus V3 `DRep`).
pub type DRep {
  DRepCredential { credential: Credential }
  AlwaysAbstain
  AlwaysNoConfidence
}

/// JuLC's `ProposalProcedure` (review C3 on #243): the stdlib's record, with JOUST's `GovernanceAction`.
pub type ProposalProcedure {
  deposit: Lovelace,
  return_address: Credential,
  governance_action: GovernanceAction,
}

/// JuLC's `GovernanceAction`: the stdlib's constructors, fields and names, but a `ParameterChange`'s parameters, which
/// JuLC holds as opaque `PlutusData` (`ParameterChange(Optional<GovernanceActionId>, PlutusData, Optional<ScriptHash>)`),
/// are `Data`. The stdlib types them as its opaque `ProtocolParametersUpdate` (a map), so a typed decode with it would
/// walk a field JuLC never inspects (review C3 on #243).
pub type GovernanceAction {
  ProtocolParameters {
    ancestor: Option<GovernanceActionId>,
    new_parameters: Data,
    guardrails: Option<ScriptHash>,
  }
  HardFork {
    ancestor: Option<GovernanceActionId>,
    new_version: ProtocolVersion,
  }
  TreasuryWithdrawal {
    beneficiaries: Pairs<Credential, Lovelace>,
    guardrails: Option<ScriptHash>,
  }
  NoConfidence { ancestor: Option<GovernanceActionId> }
  ConstitutionalCommittee {
    ancestor: Option<GovernanceActionId>,
    evicted_members: List<Credential>,
    added_members: Pairs<Credential, Mandate>,
    quorum: Rational,
  }
  NewConstitution {
    ancestor: Option<GovernanceActionId>,
    constitution: Constitution,
  }
  NicePoll
}

/// JuLC's `Optional.isPresent` over an option's data: its constructor index is 0 (nothing else is read; review C9 on #243).
pub fn is_present(o: Data) -> Bool {
  builtin.fst_pair(builtin.un_constr_data(o)) == 0
}

/// JuLC's `Optional.isEmpty` over an option's data: its constructor index is 1 (nothing else is read).
pub fn is_empty(o: Data) -> Bool {
  builtin.fst_pair(builtin.un_constr_data(o)) == 1
}

/// A proposal's data as JOUST's `ProposalProcedure` (the script info's proposal, upcast to its data).
pub fn proposal(raw: Data) -> ProposalProcedure {
  expect p: ProposalProcedure = raw
  p
}

/// A certificate's data as JOUST's `TxCert` (the script info's certificate, upcast to its data).
/// A certificate's data as JOUST's `TxCert` (the script info's certificate, upcast to its data).
pub fn tx_cert(raw: Data) -> TxCert {
  expect cert: TxCert = raw
  cert
}

/// The certificate's constructor and its first field (every certificate's credential but a pool's), read from its data
/// without decoding the rest (JuLC's switch reads the constructor, then the record's first component).
pub fn cert_tag(raw: Data) -> Int {
  builtin.fst_pair(builtin.un_constr_data(raw))
}

/// The certificate's first field, as data (decoded by `credential_is_script` / `credential_hash`, as JuLC's switch).
pub fn cert_credential(raw: Data) -> Data {
  builtin.head_list(builtin.snd_pair(builtin.un_constr_data(raw)))
}

/// Whether a credential is a script's, decided on its data as JuLC's switch on `Credential` decides (AddressLib's
/// `isScriptAddress`): the constructor tag picks the arm, 0 a key and 1 a script, and any other tag fails; the arm's
/// field 0 is decoded as bytes (a missing or non-bytes field fails, a key's too); extra fields are never read. A `when`
/// on the typed value would take a clause for any other tag and never decode a key's hash.
pub fn credential_is_script(c: Data) -> Bool {
  let parts = builtin.un_constr_data(c)
  let tag = builtin.fst_pair(parts)
  expect tag == 0 || tag == 1
  expect
    builtin.length_of_bytearray(
      builtin.un_b_data(builtin.head_list(builtin.snd_pair(parts))),
    ) >= 0
  tag == 1
}

/// A credential's hash, of either kind, decided on its data as JuLC's switch decides (AddressLib's `credentialHash`): a
/// tag other than 0 and 1 fails; field 0 decoded as bytes; extra fields never read.
pub fn credential_hash(c: Data) -> ByteArray {
  let parts = builtin.un_constr_data(c)
  let tag = builtin.fst_pair(parts)
  expect tag == 0 || tag == 1
  builtin.un_b_data(builtin.head_list(builtin.snd_pair(parts)))
}

test registration_with_a_deposit_decodes() {
  let raw: Data = RegStaking(address.Script(#"00"), Some(2000000))
  let unreg: Data = UnRegStaking(address.Script(#"00"), Some(2000000))
  and {
    tx_cert(raw) == RegStaking(address.Script(#"00"), Some(2000000)),
    tx_cert(unreg) == UnRegStaking(address.Script(#"00"), Some(2000000)),
    cert_tag(unreg) == 1,
    cert_credential(raw) == {
      let c: Data = address.Script(#"00")
      c
    },
  }
}

test credentials_decode_as_julc_switches() {
  let script: Data = builtin.constr_data(1, [builtin.b_data(#"ab")])
  let key: Data = builtin.constr_data(0, [builtin.b_data(#"cd")])
  let extra: Data = builtin.constr_data(
    1,
    [builtin.b_data(#"ab"), builtin.i_data(0)],
  )
  and {
    credential_is_script(script),
    !credential_is_script(key),
    credential_is_script(extra),
    credential_hash(key) == #"cd",
    credential_hash(extra) == #"ab",
  }
}

test a_credential_of_another_tag_fails() fail {
  credential_is_script(builtin.constr_data(2, [builtin.b_data(#"ab")])) || True
}

test a_key_without_its_hash_fails() fail {
  credential_is_script(builtin.constr_data(0, [])) || True
}

test a_parameter_change_with_opaque_parameters_decodes() {
  // JuLC holds the parameters as opaque data: a constructor (d87980) decodes as well as a map.
  let action: Data = builtin.constr_data(
    0,
    [
      builtin.constr_data(1, []),
      builtin.constr_data(0, []),
      builtin.constr_data(1, []),
    ],
  )
  let raw: Data = builtin.constr_data(
    0,
    [builtin.i_data(1), builtin.constr_data(0, [builtin.b_data(#"01")]), action],
  )
  when proposal(raw).governance_action is {
    ProtocolParameters { ancestor: None, guardrails: None, .. } -> True
    _ -> False
  }
}

test an_option_is_read_by_its_tag_only() {
  let none_extra: Data = builtin.constr_data(1, [builtin.i_data(0)])
  and {
    is_empty(none_extra),
    !is_present(none_extra),
    is_present(Some(1)),
    is_empty(None),
    !is_empty(builtin.constr_data(2, [])),
    !is_present(builtin.constr_data(2, [])),
  }
}
