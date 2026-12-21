//// GENERATED from Mixed.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Mixed's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/funds.{ForeignInstance}

/// Mixed.jsc:10:1 The state.
pub type State {
  admin: ByteArray,
  count: Int,
}

/// Mixed.jsc:13:9
pub type Slot {
  key: ByteArray,
  count: Int,
}

/// Mixed.jsc:14:9
pub type Badge {
  owner: ByteArray,
  level: Int,
}

/// Mixed.jsc:11:3 The params (ADR-0009 D1).
pub type Config {
  council: List<ByteArray>,
  threshold: Int,
  feed: ForeignInstance,
}

/// (generated) Oracle's state, as its datum holds it (import contract, ADR-0011 D2).
pub type Oracle_State {
  publisher: ByteArray,
  price: Int,
  updated_at: Int,
}
