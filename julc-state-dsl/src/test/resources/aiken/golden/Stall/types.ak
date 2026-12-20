//// GENERATED from Stall.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Stall's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/funds.{Deposit, ForeignInstance}

/// Stall.jsc:9:1 The state.
pub type State {
  owner: ByteArray,
  sales: Int,
}

/// Stall.jsc:10:3 The params (ADR-0009 D1).
pub type Config {
  pot: ForeignInstance,
  fee_bps: Int,
}

/// (generated) Pot's state, as its datum holds it (import contract, ADR-0011 D2).
pub type Pot_State {
  owner: ByteArray,
  collected: Int,
  deposits: Int,
}

/// (generated) What an action with effects returns: the next state, then each kind of effect in source order (the Java lowering's Outcome).
pub type Outcome {
  state: State,
  deposits: List<Deposit>,
}
