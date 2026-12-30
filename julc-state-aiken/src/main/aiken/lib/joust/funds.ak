//// The records a JOUST call with native assets, sends and deposits exchanges with its validator (julc-state-api's
//// `Funds`, `Send`, `Deposit`, `DepositClaim`, `ForeignInstance`), with the same constructors, field order and
//// encoding, and the accumulators the generated transitions build them with (`Sends`, `Deposits`, `Datum`).
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use cardano/address.{Address} as cardano_address
use cardano/transaction.{Datum, InlineDatum, NoDatum, OutputReference}
use joust/value.{Value}

/// `org.julclang.state.api.Funds`: what a call sees of the native assets. On the wire:
/// `Constr 0 [B policy, B self, received, held, List deposits]`.
pub type Funds {
  /// The contract's policy id (its script hash).
  policy: ByteArray,
  /// The instance's id (its thread token's name).
  self: ByteArray,
  /// What the caller offers to this call (canonical).
  received: Value,
  /// What the instance holds (canonical).
  held: Value,
  /// The deposits claimed on this call's output (a receiving action's).
  deposits: List<DepositClaim>,
}

/// `org.julclang.state.api.Send`: an output the call makes. `Constr 0 [address, value, datum]`.
pub type Send {
  to: Address,
  value: Value,
  datum: Datum,
}

/// `org.julclang.state.api.Deposit`: a deposit into another contract's instance. `Constr 0 [B, B, value, memo]`.
pub type Deposit {
  policy: ByteArray,
  instance: ByteArray,
  value: Value,
  memo: Data,
}

/// `org.julclang.state.api.DepositClaim`: a deposit a receiving call takes. `Constr 0 [I output, by, value, memo]`.
pub type DepositClaim {
  output: Int,
  by: OutputReference,
  value: Value,
  memo: Data,
}

/// `org.julclang.state.api.ForeignInstance`: another contract's instance (ADR-0011 D2). `Constr 0 [B policy, B instance]`.
pub type ForeignInstance {
  policy: ByteArray,
  instance: ByteArray,
}

/// `Sends.add(sends, to, value, datum)`: the send prepended (the transitions reverse at the end, as Java does).
pub fn add_send(
  sends: List<Send>,
  to: Address,
  value: Value,
  datum: Datum,
) -> List<Send> {
  [Send { to, value, datum }, ..sends]
}

/// `Deposits.add(deposits, target, value, memo)`: the deposit prepended.
pub fn add_deposit(
  deposits: List<Deposit>,
  target: ForeignInstance,
  value: Value,
  memo: Data,
) -> List<Deposit> {
  [
    Deposit { policy: target.policy, instance: target.instance, value, memo },
    ..deposits
  ]
}

/// `Datum.none()`.
pub fn no_datum() -> Datum {
  NoDatum
}

/// `Datum.inline(d)`.
pub fn inline(d: Data) -> Datum {
  InlineDatum(d)
}

// ------------------------------------------------------------------------------------------------ tests

test sends_and_deposits_prepend() {
  let a = cardano_address.from_verification_key(#"01")
  let s = add_send(add_send([], a, [], no_datum()), a, [], inline(1))
  let t = ForeignInstance { policy: #"02", instance: #"03" }
  let d = add_deposit([], t, [], 7)
  when s is {
    [first, ..] ->
      first.datum == InlineDatum(1) && d == [
        Deposit { policy: #"02", instance: #"03", value: [], memo: 7 },
      ]
    _ -> False
  }
}
