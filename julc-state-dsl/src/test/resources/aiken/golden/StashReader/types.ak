//// GENERATED from StashReader.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StashReader's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/funds.{ForeignInstance}
use joust/value.{Value}

/// StashReader.jsc:7:1 The state.
pub type State {
  n: Int,
}

/// StashReader.jsc:8:3 The params (ADR-0009 D1).
pub type Config {
  stash: ForeignInstance,
}

/// (generated) Stash's state, as its datum holds it (import contract, ADR-0011 D2).
pub type Stash_State {
  n: Int,
  held: Value,
}
