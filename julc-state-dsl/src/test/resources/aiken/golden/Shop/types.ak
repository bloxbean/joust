//// GENERATED from Shop.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Shop's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

/// Shop.jsc:8:1 The state.
pub type State {
  owner: ByteArray,
  price: Int,
  lines: List<Line>,
  tier: Tier,
  sold: Int,
  label: ByteArray,
}

// ---- begin .jsc library org.julclang.state.examples.dsl.Fees (fees.jsc, sha256 b343066278df19eb54d67ccbebc93dd245f0a4c6f5d998d389cae37aeac2c007): its records and enums ----

/// fees.jsc:11:1 (the .jsc library fees.jsc)
pub type Line {
  to: ByteArray,
  bps: Int,
}

/// fees.jsc:13:1 (the .jsc library fees.jsc) Constructors in declaration order (their tags).
pub type Tier {
  Basic
  Gold { since: Int }
}

// ---- end .jsc library org.julclang.state.examples.dsl.Fees ----
