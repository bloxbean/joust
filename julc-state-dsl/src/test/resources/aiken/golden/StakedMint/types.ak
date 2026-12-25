//// GENERATED from StakedMint.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StakedMint's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/value.{Value}

/// StakedMint.jsc:11:1 The state.
pub type State {
  admin: ByteArray,
  minted: Int,
}

/// StakedMint.jsc:12:3 The params (ADR-0009 D1).
pub type Config {
  council: List<ByteArray>,
  quorum: Int,
  pool: ByteArray,
  payee: ByteArray,
}

/// (generated) What an action with effects returns: the next state, then each kind of effect in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  mint: Value,
}
