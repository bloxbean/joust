//// Stand-in for julc-state-aiken's joust/context (ADR-0026 D4): the transaction facts a call may read.

/// `org.julclang.state.api.Ctx`. On the wire: `Constr 0 [B caller, I received, I balance, I validFrom, I validTo]`.
pub type Ctx {
  caller: ByteArray,
  received: Int,
  balance: Int,
  valid_from: Int,
  valid_to: Int,
}
