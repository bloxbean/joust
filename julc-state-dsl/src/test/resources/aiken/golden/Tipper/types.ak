//// GENERATED from Tipper.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Tipper's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/funds.{Deposit, ForeignInstance, Send}
use joust/value.{Value}

/// Tipper.jsc:14:1 The state.
pub type State {
  owner: ByteArray,
  tipped: Int,
  last_tag: ByteArray,
}

/// Tipper.jsc:10:1
pub type Note {
  to: ByteArray,
  tag: ByteArray,
}

/// Tipper.jsc:11:1
pub type Receipt {
  to: ByteArray,
  amount: Int,
}

/// Tipper.jsc:12:1 Constructors in declaration order (their tags).
pub type Kind {
  Plain
  Bonus { factor: Int }
}

/// Tipper.jsc:15:3 The params (ADR-0009 D1).
pub type Config {
  jar: ForeignInstance,
  cap: Int,
}

/// (generated) Tips's state, as its datum holds it (import contract, ADR-0011 D2).
pub type Tips_State {
  owner: ByteArray,
  credits: Pairs<ByteArray, Int>,
  taken: Value,
  last: Option<Tips_Last>,
}

/// (generated) Tips's type Tips.Note.
pub type Tips_Note {
  to: ByteArray,
  tag: ByteArray,
}

/// (generated) Tips's type Tips.Last.
pub type Tips_Last {
  by: ByteArray,
  value: Value,
}

/// (generated) What an action with effects returns: the next state, then each kind of effect in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  sends: List<Send>,
}

/// (generated) What an action that takes native assets returns: the next state, what it accepted, its other effects (the Java lowering's Received).
pub type Received {
  state: State,
  accepted: Value,
  deposits: List<Deposit>,
}
