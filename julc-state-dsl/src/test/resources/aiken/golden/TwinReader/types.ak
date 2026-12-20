//// GENERATED from TwinReader.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// TwinReader's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/funds.{ForeignInstance}

/// TwinReader.jsc:8:1 The state.
pub type State {
  host: ByteArray,
  seen: Int,
}

/// TwinReader.jsc:9:3 The params (ADR-0009 D1).
pub type Config {
  twin: ForeignInstance,
}

/// (generated) Twin's state, as its datum holds it (import contract, ADR-0011 D2).
pub type Twin_State {
  tag: ByteArray,
  inner: Twin_Inner,
}

/// (generated) Twin's type Twin.Inner.
pub type Twin_Inner {
  owner: ByteArray,
  n: Int,
}

/// (generated) Twin's type Twin.O.
pub type Twin_O {
  owner: ByteArray,
  n: Int,
}
