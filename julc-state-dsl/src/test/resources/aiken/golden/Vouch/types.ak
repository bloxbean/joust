//// GENERATED from Vouch.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Vouch's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// Vouch.jsc:6:1 The state.
pub type State {
  host: ByteArray,
  vouches: Int,
}

/// Vouch.jsc:10:9
pub type Card {
  owner: ByteArray,
  vouched: Int,
}

/// Vouch.jsc:7:3 The params (ADR-0009 D1).
pub type Config {
  keys: List<ByteArray>,
  threshold: Int,
}
