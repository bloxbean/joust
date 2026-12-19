//// Stand-in for julc-state-aiken's joust/crypto (ADR-0026 D4): std/crypto with CryptoAdapter's domain and messages.

use aiken/builtin

pub fn sha2_256(b: ByteArray) -> ByteArray {
  builtin.sha2_256(b)
}

pub fn sha3_256(b: ByteArray) -> ByteArray {
  builtin.sha3_256(b)
}

pub fn blake2b_256(b: ByteArray) -> ByteArray {
  builtin.blake2b_256(b)
}

pub fn blake2b_224(b: ByteArray) -> ByteArray {
  builtin.blake2b_224(b)
}

pub fn verify_ed25519(key: ByteArray, msg: ByteArray, sig: ByteArray) -> Bool {
  expect or {
      builtin.length_of_bytearray(key) == 32,
      fail @"verifyEd25519: the key must be 32 bytes",
    }
  expect or {
      builtin.length_of_bytearray(sig) == 64,
      fail @"verifyEd25519: the signature must be 64 bytes",
    }
  builtin.verify_ed25519_signature(key, msg, sig)
}
