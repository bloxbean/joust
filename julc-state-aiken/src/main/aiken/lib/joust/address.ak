//// `.jsc`'s `Address` and `Credential` (ADR-0018 D5, M2) and `std/address`, with julc-state-api's `AddressAdapter`
//// meaning: the ledger's types (the stdlib's `cardano/address`, the same encoding as JuLC's ledger records), the
//// constructors the language offers, the checked-input rules (every hash 28 bytes, no staking pointer) and the decoders
//// a memo's address or credential goes through, failing with the call's key.
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin
use cardano/address.{
  Address, Credential, Inline, Pointer, Script, VerificationKey,
}

/// `keyCred(key)`. JuLC twin: `AddressAdapter.keyCred`.
pub fn key_cred(key: ByteArray) -> Credential {
  VerificationKey(key)
}

/// `scriptCred(hash)`. JuLC twin: `AddressAdapter.scriptCred`.
pub fn script_cred(hash: ByteArray) -> Credential {
  Script(hash)
}

/// `wallet(key)`: a key's enterprise address. JuLC twin: `AddressAdapter.wallet`.
pub fn wallet(key: ByteArray) -> Address {
  Address { payment_credential: VerificationKey(key), stake_credential: None }
}

/// `wallet(key, stakeKey)`. JuLC twin: `AddressAdapter.walletStaked`.
pub fn wallet_staked(key: ByteArray, stake_key: ByteArray) -> Address {
  Address {
    payment_credential: VerificationKey(key),
    stake_credential: Some(Inline(VerificationKey(stake_key))),
  }
}

/// `script(hash)`. JuLC twin: `AddressAdapter.script`.
pub fn script(hash: ByteArray) -> Address {
  Address { payment_credential: Script(hash), stake_credential: None }
}

/// `script(hash, stakeKey)`. JuLC twin: `AddressAdapter.scriptStaked`.
pub fn script_staked(hash: ByteArray, stake_key: ByteArray) -> Address {
  Address {
    payment_credential: Script(hash),
    stake_credential: Some(Inline(VerificationKey(stake_key))),
  }
}

/// `a.payment`. JuLC twin: `AddressAdapter.payment`.
pub fn payment(a: Address) -> Credential {
  a.payment_credential
}

/// `std/address` `paymentKey(a)`. JuLC twin: `AddressAdapter.paymentKey`.
pub fn payment_key(a: Address) -> Option<ByteArray> {
  when a.payment_credential is {
    VerificationKey(k) -> Some(k)
    Script(_) -> None
  }
}

/// `std/address` `paymentScript(a)`. JuLC twin: `AddressAdapter.paymentScript`.
pub fn payment_script(a: Address) -> Option<ByteArray> {
  when a.payment_credential is {
    VerificationKey(_) -> None
    Script(h) -> Some(h)
  }
}

/// The bytes of a credential of either kind. JuLC twin: `AddressAdapter.hashOf`.
pub fn hash_of(c: Credential) -> ByteArray {
  when c is {
    VerificationKey(k) -> k
    Script(h) -> h
  }
}

/// `a == b` for credentials, as JuLC compares them (JuLC twin: `AddressAdapter.sameCredential`; review C9 on #243): a
/// switch on each side's constructor, an unknown index failing as JuLC's exhaustive switch does, then the first field's
/// bytes. Never the whole data: a ledger value nothing decoded may carry a field more, which JuLC does not read.
pub fn same_credential(a: Credential, b: Credential) -> Bool {
  same_credential_data(a, b)
}

/// `same_credential` over the credentials' data.
pub fn same_credential_data(da: Data, db: Data) -> Bool {
  let pa = builtin.un_constr_data(da)
  let pb = builtin.un_constr_data(db)
  let ta = builtin.fst_pair(pa)
  let tb = builtin.fst_pair(pb)
  expect ta == 0 || ta == 1
  expect tb == 0 || tb == 1
  ta == tb && builtin.un_b_data(builtin.head_list(builtin.snd_pair(pa))) == builtin.un_b_data(
    builtin.head_list(builtin.snd_pair(pb)),
  )
}

/// `a == b` for addresses (D6: structural, every part). JuLC twin: `AddressAdapter.sameAddress`.
pub fn same_address(a: Address, b: Address) -> Bool {
  a == b
}

/// Whether a send to `a` can be delivered: never to the contract's own script. JuLC twin: `AddressAdapter.notOwnScript`.
pub fn not_own_script(a: Address, policy: ByteArray) -> Bool {
  when a.payment_credential is {
    VerificationKey(_) -> True
    Script(h) -> h != policy
  }
}

// ---- checked inputs, decided on the data (review r1 on #236, M1)
//
// As the JuLC twin, on the data itself, not by matching the typed value: a params value (the validator's parameter,
// which Aiken does not validate) or a read state may hold any constructor, and a `when` on the typed value takes its
// last clause for any other tag and never counts fields. So every tag and every field count is checked here.

/// A checked input: the ledger's encoding of a credential (`Constr 0` or `1` with one field), holding a 28-byte hash.
/// JuLC twin: `AddressAdapter.credentialOk`.
pub fn credential_ok(c: Credential) -> Bool {
  let d: Data = c
  credential_data(builtin.un_constr_data(d))
}

/// A checked input: the ledger's encoding of an address (`Constr 0 [payment, staking]`), a checked payment credential,
/// and a staking part that is none (`Constr 1 []`) or a staking hash (`Constr 0 [Constr 0 [credential]]`) with a
/// checked credential; a pointer is refused. JuLC twin: `AddressAdapter.addressOk`.
pub fn address_ok(a: Address) -> Bool {
  let d: Data = a
  let Pair(tag, fields) = builtin.un_constr_data(d)
  if tag == 0 {
    when fields is {
      [p, s] ->
        credential_data(builtin.un_constr_data(p)) && stake_data(
          builtin.un_constr_data(s),
        )
      _ -> False
    }
  } else {
    False
  }
}

/// `AddressAdapter.credentialData`.
fn credential_data(c: Pair<Int, List<Data>>) -> Bool {
  let Pair(tag, fields) = c
  if tag == 0 || tag == 1 {
    when fields is {
      [h] -> builtin.length_of_bytearray(builtin.un_b_data(h)) == 28
      _ -> False
    }
  } else {
    False
  }
}

/// `AddressAdapter.stakeData`: none (`Constr 1 []`) or a staking hash (`Constr 0 [Constr 0 [credential]]`).
fn stake_data(s: Pair<Int, List<Data>>) -> Bool {
  let Pair(tag, fields) = s
  if tag == 1 {
    fields == []
  } else if tag == 0 {
    when fields is {
      [h] -> {
        let Pair(ht, hf) = builtin.un_constr_data(h)
        if ht == 0 {
          when hf is {
            [c] -> credential_data(builtin.un_constr_data(c))
            _ -> False
          }
        } else {
          False
        }
      }
      _ -> False
    }
  } else {
    False
  }
}

/// A credential decoded from data: `Constr 0` or `1` with one field, a 28-byte hash, else a failure with `k`. JuLC
/// twin: `AddressAdapter.credentialFromData`.
pub fn credential_from_data(d: Data, k: String) -> Credential {
  let Pair(tag, fields) = builtin.un_constr_data(d)
  when fields is {
    [h] ->
      if tag == 0 || tag == 1 {
        let b = builtin.un_b_data(h)
        if builtin.length_of_bytearray(b) == 28 {
          if tag == 0 {
            VerificationKey(b)
          } else {
            Script(b)
          }
        } else {
          fail k
        }
      } else {
        fail k
      }
    _ -> fail k
  }
}

/// An address decoded from data: `Constr 0 [payment, staking]`, the payment a credential as `credential_from_data`'s,
/// the staking part `Constr 1 []` or `Constr 0 [Constr 0 [credential]]`, else a failure with `k`. JuLC twin:
/// `AddressAdapter.addressFromData`.
pub fn address_from_data(d: Data, k: String) -> Address {
  let Pair(tag, fields) = builtin.un_constr_data(d)
  when fields is {
    [p, s] ->
      if tag == 0 {
        let pay = credential_from_data(p, k)
        // Forced here: the payment part is checked before the staking part is unpacked, as the JuLC twin does, so a
        // memo wrong in both refuses with `k` (review r1 on #236, C4).
        expect credential_ok(pay)
        let Pair(st, sf) = builtin.un_constr_data(s)
        if st == 1 {
          when sf is {
            [] -> Address { payment_credential: pay, stake_credential: None }
            _ -> fail k
          }
        } else if st == 0 {
          when sf is {
            [h] -> {
              let Pair(ht, hf) = builtin.un_constr_data(h)
              when hf is {
                [c] ->
                  if ht == 0 {
                    Address {
                      payment_credential: pay,
                      stake_credential: Some(Inline(credential_from_data(c, k))),
                    }
                  } else {
                    fail k
                  }
                _ -> fail k
              }
            }
            _ -> fail k
          }
        } else {
          fail k
        }
      } else {
        fail k
      }
    _ -> fail k
  }
}

// ------------------------------------------------------------------------------------------------ tests

// Review r1 on #236 (M1): tags and field counts are checked on the data; AddressVectorsTest applies malformed data
// (which typed literals cannot hold) and compares with the JuLC twin.

const k28 = #"00000000000000000000000000000000000000000000000000000001"

test constructors_and_reads() {
  and {
    payment_key(wallet(k28)) == Some(k28),
    payment_script(wallet(k28)) == None,
    payment_script(script(k28)) == Some(k28),
    payment(wallet_staked(k28, k28)) == key_cred(k28),
    !not_own_script(script(k28), k28),
    not_own_script(wallet(k28), k28),
    address_ok(script_staked(k28, k28)),
    !address_ok(wallet(#"01")),
    !address_ok(
      Address {
        payment_credential: script_cred(k28),
        stake_credential: Some(Pointer(1, 2, 3)),
      },
    ),
    credential_ok(script_cred(k28)),
  }
}

test decoding_from_data() {
  let a = wallet_staked(k28, k28)
  let d: Data = a
  let c: Data = script_cred(k28)
  address_from_data(d, @"k") == a && credential_from_data(c, @"k") == script_cred(
    k28,
  )
}

test a_short_hash_fails_decoding() fail {
  let c: Data = key_cred(#"01")
  credential_from_data(c, @"k") == key_cred(#"01") || True
}

test a_pointer_fails_decoding() fail {
  let a: Data = Address {
    payment_credential: key_cred(k28),
    stake_credential: Some(Pointer(1, 2, 3)),
  }
  address_from_data(a, @"k") == wallet(k28) || True
}

test same_credential_reads_the_tag_and_the_first_field_only() {
  let key: Data = builtin.constr_data(0, [builtin.b_data(#"0a")])
  let extra: Data = builtin.constr_data(
    0,
    [builtin.b_data(#"0a"), builtin.i_data(0)],
  )
  let script: Data = builtin.constr_data(1, [builtin.b_data(#"0a")])
  and {
    same_credential(VerificationKey(#"0a"), VerificationKey(#"0a")),
    !same_credential(VerificationKey(#"0a"), Script(#"0a")),
    !same_credential(Script(#"0a"), Script(#"0b")),
    same_credential_data(extra, key),
    same_credential_data(key, extra),
    !same_credential_data(extra, script),
  }
}

test same_credential_fails_on_an_unknown_constructor() fail {
  same_credential_data(
    builtin.constr_data(2, [builtin.b_data(#"0a")]),
    builtin.constr_data(0, [builtin.b_data(#"0a")]),
  ) || True
}
