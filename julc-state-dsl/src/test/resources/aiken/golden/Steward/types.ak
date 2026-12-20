//// GENERATED from Steward.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Steward's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use cardano/address.{Credential}

/// Steward.jsc:14:1 The state.
pub type State {
  owner: ByteArray,
}

/// Steward.jsc:15:3 The params (ADR-0009 D1).
pub type Config {
  gov: Credential,
  council: List<ByteArray>,
  quorum: Int,
  pool: ByteArray,
  payee: ByteArray,
  deadline: Int,
  banned: ByteArray,
}
