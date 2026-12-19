//// Stand-in for julc-state-aiken's joust/payout (ADR-0026 D4).

/// `org.julclang.state.api.Payout`. On the wire: `Constr 0 [B to, I lovelace]`.
pub type Payout {
  to: ByteArray,
  lovelace: Int,
}

/// `Payouts.none()`.
pub fn none() -> List<Payout> {
  []
}

/// `Payouts.add(payouts, to, lovelace)`: prepends, as the JVM side does.
pub fn add(payouts: List<Payout>, to: ByteArray, lovelace: Int) -> List<Payout> {
  [Payout { to, lovelace }, ..payouts]
}
