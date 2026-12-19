//// Payouts: lovelace a call pays to public-key credentials (julc-state-api's `Payout`/`Payouts`), and the check that
//// the transaction pays them (ValidatorGenerator's `payoutsPaid`, invariant I7).

use aiken/collection/list
use aiken/primitive/bytearray
use cardano/address.{VerificationKey}
use cardano/assets
use cardano/transaction.{InlineDatum, Output}

/// `org.julclang.state.api.Payout`. On the wire: `Constr 0 [B to, I lovelace]`.
pub type Payout {
  /// Payment key hash of the recipient (28 bytes).
  to: ByteArray,
  /// Amount, greater than zero.
  lovelace: Int,
}

/// `Payouts.none()`.
///
/// JuLC twin: `Payouts.none()`.
pub fn none() -> List<Payout> {
  []
}

/// `Payouts.add(payouts, to, lovelace)`: prepends, as the JVM side does, so both build the same list.
///
/// JuLC twin: `Payouts.add(payouts, to, lovelace)`.
pub fn add(payouts: List<Payout>, to: ByteArray, lovelace: Int) -> List<Payout> {
  [Payout { to, lovelace }, ..payouts]
}

/// `Payouts.total(payouts)`.
///
/// JuLC twin: `Payouts.total(payouts)`.
pub fn total(payouts: List<Payout>) -> Int {
  list.foldl(payouts, 0, fn(p, sum) { sum + p.lovelace })
}

/// Each recipient receives at least what `payouts` owe it, in outputs to its key whose inline datum is `tag` (the
/// instance's input reference). The tag stops one output from satisfying two instances (I7).
///
/// JuLC twin: ValidatorGenerator's `payoutsTagged(outputs, tag, payouts)` (`payoutsPaid` with the own input's reference).
pub fn paid(outputs: List<Output>, tag: Data, payouts: List<Payout>) -> Bool {
  list.all(
    payouts,
    fn(p) {
      let owed = list.foldl(
        payouts,
        0,
        fn(q, sum) {
          if q.to == p.to {
            sum + q.lovelace
          } else {
            sum
          }
        },
      )
      let received = list.foldl(
        outputs,
        0,
        fn(o, sum) {
          if pays_key(o, p.to) && o.datum == InlineDatum(tag) {
            sum + assets.lovelace_of(o.value)
          } else {
            sum
          }
        },
      )
      and {
        p.lovelace > 0,
        bytearray.length(p.to) == 28,
        received >= owed,
      }
    },
  )
}

fn pays_key(output: Output, key: ByteArray) -> Bool {
  output.address.payment_credential == VerificationKey(key)
}
