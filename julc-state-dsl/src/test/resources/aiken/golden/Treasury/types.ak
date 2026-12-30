//// GENERATED from Treasury.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Treasury's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use cardano/address.{Credential}
use joust/payout.{Payout}

/// Treasury.jsc:8:1 The state.
pub type State {
  council: List<ByteArray>,
  quorum: Int,
  frozen: Bool,
}

/// Treasury.jsc:12:9 The events (ADR-0009 D5): constructors in declaration order (their tags).
pub type Event {
  Paid { to: ByteArray, amount: Int }
  CouncilChanged { members: Int, quorum: Int }
  Frozen { frozen: Bool }
}

/// Treasury.jsc:9:3 The params (ADR-0009 D1).
pub type Config {
  guardian: Credential,
  max_payout: Int,
}

/// (generated) What an action with effects returns: the next state, then each kind of effect in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  payouts: List<Payout>,
  events: List<Event>,
}
