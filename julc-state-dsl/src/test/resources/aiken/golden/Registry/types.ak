//// GENERATED from Registry.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Registry's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/payout.{Payout}

/// Registry.jsc:11:1 The state.
pub type State {
  admin: ByteArray,
  is_open: Bool,
}

/// Registry.jsc:15:9
pub type Ballot {
  voter: ByteArray,
  choice: Int,
}

/// Registry.jsc:19:9
pub type Entry {
  name: ByteArray,
  owner: ByteArray,
  stake: Int,
  tier: Int,
  guardians: List<ByteArray>,
  needed: Int,
}

/// (generated) What an owned action with effects returns: the next object, then each kind of effect in source order (the Java lowering's EntryOutcome).
pub type EntryOutcome {
  state: Entry,
  payouts: List<Payout>,
}
