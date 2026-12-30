//// GENERATED from Keys.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Keys's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use cardano/address.{Credential}

/// Keys.jsc:10:1 The state.
pub type State {
  admin: ByteArray,
  is_open: Bool,
}

/// Keys.jsc:15:9
pub type Badge {
  owner: ByteArray,
  level: Int,
}

/// Keys.jsc:16:9
pub type Seat {
  holder: ByteArray,
  code: ByteArray,
  note: ByteArray,
  guard: Credential,
}

/// Keys.jsc:17:9
pub type Pass {
  holder: ByteArray,
  owner: ByteArray,
  uses: Int,
}

/// Keys.jsc:13:9 The events (ADR-0009 D5): constructors in declaration order (their tags).
pub type Event {
  Noted { by: ByteArray }
}

/// (generated) What an owned action with effects returns: the next object, then each kind of effect in source order (the Java lowering's SeatOutcome).
pub type SeatOutcome {
  state: Seat,
  events: List<Event>,
}
