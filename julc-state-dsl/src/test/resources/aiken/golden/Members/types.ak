//// GENERATED from Members.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Members's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/payout.{Payout}

/// Members.jsc:7:1 The state.
pub type State {
  owner: ByteArray,
  is_open: Bool,
  joined: Int,
}

/// Members.jsc:15:3
pub type Note {
  by: ByteArray,
  text: ByteArray,
}

/// Members.jsc:17:9
pub type Member {
  owner: ByteArray,
  guardians: List<ByteArray>,
  needed: Int,
  notes: Pairs<ByteArray, Int>,
  tier: Tier,
  best: Option<Note>,
  until: Int,
}

/// Members.jsc:14:3 Constructors in declaration order (their tags).
pub type Tier {
  Basic
  Gold { since: Int }
}

/// Members.jsc:11:9 The events (ADR-0009 D5): constructors in declaration order (their tags).
pub type Event {
  Noted { by: ByteArray, score: Int }
  Left { who: ByteArray, notes: Int }
}

/// Members.jsc:8:3 The params (ADR-0009 D1).
pub type Config {
  fee: Int,
}

/// (generated) What a destroy returns when a destroy of the contract sends, mints, emits or deposits: its effects (the Java lowering's Settled).
pub type Settled {
  payouts: List<Payout>,
  events: List<Event>,
}

/// (generated) What an owned action with effects returns: the next object, then each kind of effect in source order (the Java lowering's MemberOutcome).
pub type MemberOutcome {
  state: Member,
  events: List<Event>,
}
