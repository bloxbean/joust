//// Ledger types JOUST decodes with its own Aiken declaration (ADR-0026 M3; review F19 on #226): a mirror of JuLC's
//// ledger records, constructor for constructor and field for field, so every context the ledger produces decodes.
////
//// Aiken stdlib v3.0.0 types `RegisterCredential.deposit` and `UnregisterCredential.refund` as `Never`. Conway's
//// `transTxCert` passes `Just deposit` and `Just refund` for the deposit-carrying registration and unregistration from
//// protocol version 10 on (`Nothing` was a v9-only bug), so a typed decode of the stdlib's `Certificate` would refuse a
//// ledger-produced certificate that JuLC accepts. JOUST's `TxCert` keeps them as `Option<Lovelace>`, as JuLC's
//// `TxCert.RegStaking(Credential, Optional<BigInteger>)` and `TxCert.UnRegStaking(Credential, Optional<BigInteger>)` do.

use aiken/builtin
use cardano/address.{Credential}
use cardano/assets.{Lovelace}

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

pub fn cert_credential(raw: Data) -> Credential {
  expect credential: Credential = builtin.head_list(
    builtin.snd_pair(builtin.un_constr_data(raw)),
  )
  credential
}

test registration_with_a_deposit_decodes() {
  let raw: Data = RegStaking(address.Script(#"00"), Some(2000000))
  let unreg: Data = UnRegStaking(address.Script(#"00"), Some(2000000))
  and {
    tx_cert(raw) == RegStaking(address.Script(#"00"), Some(2000000)),
    tx_cert(unreg) == UnRegStaking(address.Script(#"00"), Some(2000000)),
    cert_tag(unreg) == 1,
    cert_credential(raw) == address.Script(#"00"),
  }
}
