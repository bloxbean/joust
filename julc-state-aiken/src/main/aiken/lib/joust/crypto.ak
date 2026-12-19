//// `.jsc`'s `std/crypto` rows (ADR-0026 D4; jsc-2-semantics.md §3.10, §3.11). The hashes are total. `verify_ed25519`
//// has julc-state-api's `CryptoAdapter` domain and messages: a key that is not 32 bytes or a signature that is not 64
//// fails the call (where the builtin fails); otherwise it answers as the ledger's builtin does.

use aiken/builtin

/// `std/crypto` `sha2_256(b)`: the 32-byte digest.
///
/// JuLC twin: `CryptoLib.sha2_256(b)`.
pub fn sha2_256(b: ByteArray) -> ByteArray {
  builtin.sha2_256(b)
}

/// `std/crypto` `sha3_256(b)`: the 32-byte digest.
///
/// JuLC twin: `CryptoLib.sha3_256(b)`.
pub fn sha3_256(b: ByteArray) -> ByteArray {
  builtin.sha3_256(b)
}

/// `std/crypto` `blake2b_256(b)`: the 32-byte digest.
///
/// JuLC twin: `CryptoLib.blake2b_256(b)`.
pub fn blake2b_256(b: ByteArray) -> ByteArray {
  builtin.blake2b_256(b)
}

/// `std/crypto` `blake2b_224(b)`: the 28-byte digest.
///
/// JuLC twin: `CryptoLib.blake2b_224(b)`.
pub fn blake2b_224(b: ByteArray) -> ByteArray {
  builtin.blake2b_224(b)
}

/// `std/crypto` `verifyEd25519(key, msg, sig)`: whether `sig` is `key`'s Ed25519 signature of `msg`, by the ledger's
/// (libsodium's) rules. Fails when `key` is not 32 bytes (checked first), or `sig` is not 64.
///
/// JuLC twin: `CryptoAdapter.verifyEd25519(key, msg, sig)`.
pub fn verify_ed25519(key: ByteArray, msg: ByteArray, sig: ByteArray) -> Bool {
  if builtin.length_of_bytearray(key) != 32 {
    fail @"verifyEd25519: the key must be 32 bytes"
  } else if builtin.length_of_bytearray(sig) != 64 {
    fail @"verifyEd25519: the signature must be 64 bytes"
  } else {
    builtin.verify_ed25519_signature(key, msg, sig)
  }
}

// ---- tests (RFC 8032 test 1; jsc-2-semantics.md §3.11 "by hand") -------------------------------------------------------

const rfc8032_key =
  #"d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"

const rfc8032_sig =
  #"e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b"

test rfc8032_test_1_verifies() {
  verify_ed25519(rfc8032_key, #"", rfc8032_sig)
}

test rfc8032_test_1_with_another_message_is_false() {
  !verify_ed25519(rfc8032_key, #"00", rfc8032_sig)
}

test a_31_byte_key_fails() fail {
  verify_ed25519(
    #"d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f70751",
    #"",
    rfc8032_sig,
  ) || True
}

test a_63_byte_signature_fails() fail {
  verify_ed25519(
    rfc8032_key,
    #"",
    #"e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a10",
  ) || True
}

test digests_have_their_lengths() {
  and {
    builtin.length_of_bytearray(sha2_256(#"")) == 32,
    builtin.length_of_bytearray(sha3_256(#"")) == 32,
    builtin.length_of_bytearray(blake2b_256(#"")) == 32,
    builtin.length_of_bytearray(blake2b_224(#"")) == 28,
    sha2_256(#"") == #"e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
  }
}
