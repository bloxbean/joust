//// GENERATED from Market.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Market's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering
//// generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use cardano/address.{Address}
use joust/funds.{Send}
use joust/payout.{Payout}
use joust/value.{Value}

/// Market.jsc:8:1 The state.
pub type State {
  admin: ByteArray,
  fee_bps: Int,
  royalty_vault: Address,
  royalty_bps: Int,
  paused: Bool,
}

/// Market.jsc:15:3
pub type Royalty {
  nft_policy: ByteArray,
  nft_name: ByteArray,
  price: Int,
}

/// Market.jsc:12:9
pub type Listing {
  seller: ByteArray,
  nft_policy: ByteArray,
  nft_name: ByteArray,
  price: Int,
}

/// (generated) What a destroy returns when a destroy of the contract sends, mints, emits or deposits: its effects (the Java lowering's Settled).
pub type Settled {
  payouts: List<Payout>,
  sends: List<Send>,
}

/// (generated) What an owned destroy that takes native assets returns: its effects and what it accepted (the Java lowering's Exchanged).
pub type Exchanged {
  payouts: List<Payout>,
  sends: List<Send>,
  accepted: Value,
}

/// (generated) What an owned init that accepts returns: the new object and what it accepted (the Java lowering's ListingCreated).
pub type ListingCreated {
  state: Listing,
  accepted: Value,
}
