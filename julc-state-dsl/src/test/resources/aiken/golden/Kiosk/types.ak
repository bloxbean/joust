//// GENERATED from Kiosk.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Kiosk's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/funds.{ForeignInstance}

/// Kiosk.jsc:10:1 The state.
pub type State {
  owner: ByteArray,
  sold: Int,
}

/// Kiosk.jsc:11:3 The params (ADR-0009 D1).
pub type Config {
  oracle: ForeignInstance,
  max_age_ms: Int,
}

/// (generated) Oracle's state, as its datum holds it (import contract, ADR-0011 D2).
pub type Oracle_State {
  publisher: ByteArray,
  price: Int,
  updated_at: Int,
}
