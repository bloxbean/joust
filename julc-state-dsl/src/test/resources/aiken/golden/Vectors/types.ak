//// GENERATED from Vectors.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Vectors's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/payout.{Payout}

/// Vectors.jsc:8:1 The state.
pub type State {
  owner: ByteArray,
  cut: ByteArray,
  octet: Int,
  size: Int,
  q: Int,
  r: Int,
  flags: List<Bool>,
  seen: Option<Bool>,
}

/// (generated) What an action that pays returns: the next state and its payouts in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  payouts: List<Payout>,
}
