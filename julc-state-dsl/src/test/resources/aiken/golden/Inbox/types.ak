//// GENERATED from Inbox.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Inbox's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use cardano/address.{Address}
use joust/value.{Value}

/// Inbox.jsc:14:1 The state.
pub type State {
  owner: ByteArray,
  urgent: Int,
  refs: Int,
  bonus: Int,
  tags: Int,
  shares: Int,
  extra: Int,
  reply: Option<Address>,
  keys: Int,
  names: Int,
  flag: Bool,
  pick: Option<Int>,
  kind: Kind,
}

/// Inbox.jsc:12:1
pub type Slip {
  urgent: Bool,
  ref: Option<Int>,
  kind: Kind,
  tags: List<ByteArray>,
  shares: Pairs<ByteArray, Int>,
  extra: Value,
  reply: Address,
}

/// Inbox.jsc:10:1 Constructors in declaration order (their tags).
pub type Kind {
  Plain
  Bonus { factor: Int }
}

/// (generated) A deposit a receiving action reads: its value and its memo, decoded (ADR-0011 D3).
pub type Deposit_Bytes {
  value: Value,
  memo: ByteArray,
}

/// (generated) A deposit a receiving action reads: its value and its memo, decoded (ADR-0011 D3).
pub type Deposit_Slip {
  value: Value,
  memo: Slip,
}

/// (generated) A deposit a receiving action reads: its value and its memo, decoded (ADR-0011 D3).
pub type Deposit_Value {
  value: Value,
  memo: Value,
}
