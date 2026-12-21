//// GENERATED from Shelf.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Shelf's types: the state, records and enums, each with the encoding of the Java type the .jsc lowering generates
//// (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script unchanged.

use joust/bigmap.{MerkleMap}

/// Shelf.jsc:14:1 The state.
pub type State {
  owner: ByteArray,
  items: Pairs<ByteArray, Item>,
  notes: MerkleMap,
  last: Option<Kind>,
}

/// Shelf.jsc:12:1
pub type Item {
  title: ByteArray,
  kind: Kind,
  tags: List<ByteArray>,
}

/// Shelf.jsc:10:1 Constructors in declaration order (their tags).
pub type Kind {
  Book
  Disc { minutes: Int }
  Other
}
