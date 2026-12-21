//// GENERATED from Bank.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Bank's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/payout.{Payout}

/// Bank.jsc:7:1 The state.
pub type State {
  admin: ByteArray,
  paused: Bool,
  withdraw_limit: Int,
}

/// Bank.jsc:11:9
pub type Account {
  owner: ByteArray,
  saved: Int,
}

/// (generated) What an owned action with effects returns: the next object, then each kind of effect in source order (the Java lowering's AccountOutcome).
pub type AccountOutcome {
  state: Account,
  payouts: List<Payout>,
}
