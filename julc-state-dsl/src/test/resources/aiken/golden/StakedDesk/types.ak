//// GENERATED from StakedDesk.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StakedDesk's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/funds.{ForeignInstance}
use joust/value.{Value}

/// StakedDesk.jsc:10:1 The state.
pub type State {
  clerk: ByteArray,
  credits: Int,
  price: Int,
}

/// StakedDesk.jsc:11:3 The params (ADR-0009 D1).
pub type Config {
  feed: ForeignInstance,
  council: List<ByteArray>,
  quorum: Int,
  pool: ByteArray,
  payee: ByteArray,
}

/// (generated) Oracle's state, as its datum holds it (import contract, ADR-0011 D2).
pub type Oracle_State {
  publisher: ByteArray,
  price: Int,
  updated_at: Int,
}

/// (generated) A deposit a receiving action reads: its value and its memo, decoded (ADR-0011 D3).
pub type Deposit_Bytes {
  value: Value,
  memo: ByteArray,
}

/// (generated) What an action that takes native assets returns: the next state, what it accepted, its other effects (the Java lowering's Received).
pub type Received {
  state: State,
  accepted: Value,
}
