//// GENERATED from Twin.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Twin's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// Twin.jsc:7:1 The state.
pub type State {
  tag: ByteArray,
  inner: Inner,
}

/// Twin.jsc:8:3
pub type Inner {
  owner: ByteArray,
  n: Int,
}

/// Twin.jsc:11:9
pub type O {
  owner: ByteArray,
  n: Int,
}
