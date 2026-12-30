//// GENERATED from StakedVault.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StakedVault's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// StakedVault.jsc:10:1 The state.
pub type State {
  deposits: Int,
}

/// StakedVault.jsc:11:3 The params (ADR-0009 D1).
pub type Config {
  council: List<ByteArray>,
  quorum: Int,
  pool: ByteArray,
  payee: ByteArray,
  cap: Int,
}
