//// Test fixture: Counter2.jsc as the Aiken emitter would write it (hand-written in the spike, spike/aiken-counter),
//// built against the shipped JOUST support library.
////
//// Counter2's state, redeemers and limits. Every type has the encoding of the Java types the `.jsc` lowering
//// generates (`Counter2.State`, `Counter2Validator.Lifecycle`, `Counter2Validator.Calls`), so the off-chain code
//// generated from the same `.jsc` (JVM client, descriptions, transition programs) talks to this script unchanged.

use cardano/transaction.{OutputReference}
use joust/context.{Ctx}

/// Counter2.jsc:6:3 `state { count: Int, owner: Key }`. On the wire: `Constr 0 [I count, B owner]`.
pub type State {
  count: Int,
  owner: ByteArray,
}

/// The mint redeemer: create an instance (spending `seed`) or burn instances.
/// On the wire: `Constr 0 [TxOutRef seed, Ctx ctx]` | `Constr 1 []`.
pub type Lifecycle {
  CreateInstance { seed: OutputReference, ctx: Ctx }
  BurnInstance
}

/// The spend redeemer: one constructor per action and destroy, in declaration order.
/// On the wire: `Constr 0 [I by]` | `Constr 1 []` | `Constr 2 [Ctx ctx]`.
pub type Calls {
  /// Counter2.jsc:12:3 `action increment(by: Int)`
  Increment { by: Int }
  /// Counter2.jsc:17:3 `action reset() only owner`
  Reset
  /// Counter2.jsc:21:3 `destroy close() only owner`
  Close { ctx: Ctx }
}

/// The min-ADA deposit the state UTxO holds (the processor's estimate for this state).
pub const min_ada = 2200000

/// `contract Counter2(maxDatumBytes = 128)`.
pub const max_datum_bytes = 128

/// The widest validity interval a Ctx-reading call may use (the default `maxValidityMs`).
pub const max_validity_ms = 3600000
