//// The transaction facts a JOUST call may read (julc-state-api's `Ctx`), and the check that each of them matches the
//// transaction: ValidatorGenerator's `ctxValid`, invariants I5 and I6 (ADR-0001 D3).
////
//// Shared by every generated contract: this module is part of the JOUST support library, not of the contract.

use aiken/collection/list
use aiken/interval.{Finite, Interval}
use cardano/transaction.{Transaction}

/// `org.julclang.state.api.Ctx`. On the wire: `Constr 0 [B caller, I received, I balance, I validFrom, I validTo]`.
pub type Ctx {
  /// Key hash of the party calling; the transaction is signed by it.
  caller: ByteArray,
  /// Lovelace this call adds to the contract (zero unless the call is payable).
  received: Int,
  /// Funds the call may allocate (zero in an init, the instance's lovelace in a destroy).
  balance: Int,
  /// The validity interval's lower bound (POSIX ms, inclusive).
  valid_from: Int,
  /// The validity interval's upper bound (POSIX ms, exclusive).
  valid_to: Int,
}

/// Every field of `ctx` matches the transaction (I5, I6): the caller signed, `received` is zero unless the call is
/// payable, `balance` is the one the validator computed, and `valid_from`/`valid_to` are the transaction's finite
/// bounds, at most `max_validity_ms` apart.
pub fn verify(
  ctx: Ctx,
  self: Transaction,
  balance: Int,
  payable: Bool,
  max_validity_ms: Int,
) -> Bool {
  and {
    list.has(self.extra_signatories, ctx.caller),
    if payable {
      ctx.received >= 0
    } else {
      ctx.received == 0
    },
    ctx.balance == balance,
    starts_at(self.validity_range, ctx.valid_from),
    ends_at(self.validity_range, ctx.valid_to),
    ctx.valid_to - ctx.valid_from <= max_validity_ms,
  }
}

/// A finite, inclusive lower bound equal to `t` (Conway: lower bounds are closed).
pub fn starts_at(range: Interval, t: Int) -> Bool {
  when range.lower_bound.bound_type is {
    Finite(from) -> from == t && range.lower_bound.is_inclusive
    _ -> False
  }
}

/// A finite, exclusive upper bound equal to `t` (Conway: `invalidHereafter` is open).
pub fn ends_at(range: Interval, t: Int) -> Bool {
  when range.upper_bound.bound_type is {
    Finite(to) -> to == t && !range.upper_bound.is_inclusive
    _ -> False
  }
}

/// The transaction is signed by `key` (`@SignedBy`, `only <field>` in `.jsc`).
pub fn signed_by(self: Transaction, key: ByteArray) -> Bool {
  list.has(self.extra_signatories, key)
}
