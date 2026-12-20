//// GENERATED from Crowdfund.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Crowdfund's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/payout.{Payout}

/// Crowdfund.jsc:8:1 The state.
pub type State {
  creator: ByteArray,
  goal: Int,
  deadline: Int,
  min_contribution: Int,
  raised: Int,
  backers: Pairs<ByteArray, Int>,
}

/// (generated) What an action that pays returns: the next state and its payouts in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  payouts: List<Payout>,
}
