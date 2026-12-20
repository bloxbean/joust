//// The transaction facts a JOUST call may read (julc-state-api's `Ctx`), and the checks that tie them to the
//// transaction: ValidatorGenerator's `ctxValid`, `startsAt`, `endsAt`, `startsAtOrAfter`, `endsAtOrBefore` and
//// `ContextsLib.signedBy` (invariants I5 and I6 of ADR-0001 D3).
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin
use aiken/collection/list
use aiken/interval.{
  Finite, Interval, IntervalBound, IntervalBoundType, NegativeInfinity,
  PositiveInfinity,
}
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
/// payable (then not negative), `balance` is the one the validator computed, and `valid_from`/`valid_to` are the
/// transaction's finite bounds, at most `max_validity_ms` apart.
///
/// JuLC twin: ValidatorGenerator's `ctxValid(tx, cx, balance, payable)` (with `MAX_VALIDITY_MS`).
pub fn verify(
  ctx: Ctx,
  self: Transaction,
  balance: Int,
  payable: Bool,
  max_validity_ms: Int,
) -> Bool {
  // JuLC computes each conjunct as a local, strictly and in this order, then joins them (#230 review round 4, Codex
  // D10). Three of them can fail rather than answer False on malformed data: the signatory loop and the two bound
  // reads. Each is bound and forced here, so that it fails whatever an earlier conjunct answered; the others only
  // compare the redeemer's integers (checked at the boundary), so the lazy `and` may order them as it likes.
  let signed = signed_by(self, ctx.caller)
  expect forced(signed)
  let from_ok = starts_at(self.validity_range, ctx.valid_from)
  expect forced(from_ok)
  let to_ok = ends_at(self.validity_range, ctx.valid_to)
  expect forced(to_ok)
  and {
    signed,
    if payable {
      ctx.received >= 0
    } else {
      ctx.received == 0
    },
    ctx.balance == balance,
    from_ok,
    to_ok,
    ctx.valid_to - ctx.valid_from <= max_validity_ms,
  }
}

/// True, once `x` is evaluated: `let v = e` then `expect forced(v)` computes `e` where it is written, whatever reads `v`
/// later (Aiken's optimizer inlines a binding read once into the place it is read). A builtin's argument is evaluated
/// where it is, and Aiken cannot fold `choose_data`; the value is only wrapped as Data and its tag inspected (the
/// emitter's `j__seq`, review r2 on #229, E9).
fn forced(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// The bound type is one the ledger defines: NegativeInfinity (0), Finite (1) or PositiveInfinity (2). JuLC's `switch`
/// over `IntervalBoundType` fails on any other constructor (and on data that is not one), where Aiken's `when` with a
/// default arm would answer it; so each bound predicate expects this first (#230 review round 4, Codex D10). The
/// constructor's fields are not read here.
fn known_bound(bound_type: IntervalBoundType) -> Bool {
  known_bound_data(bound_type)
}

/// `known_bound` over the bound type as data.
fn known_bound_data(bound_type: Data) -> Bool {
  let tag = builtin.fst_pair(builtin.un_constr_data(bound_type))
  tag == 0 || tag == 1 || tag == 2
}

/// A finite, inclusive lower bound equal to `t` (Conway: lower bounds are closed).
///
/// JuLC twin: ValidatorGenerator's `startsAt(range, t)`.
pub fn starts_at(range: Interval, t: Int) -> Bool {
  expect known_bound(range.lower_bound.bound_type)
  when range.lower_bound.bound_type is {
    Finite(from) -> from == t && range.lower_bound.is_inclusive
    _ -> False
  }
}

/// A finite, exclusive upper bound equal to `t` (Conway: `invalidHereafter` is open).
///
/// JuLC twin: ValidatorGenerator's `endsAt(range, t)`.
pub fn ends_at(range: Interval, t: Int) -> Bool {
  expect known_bound(range.upper_bound.bound_type)
  when range.upper_bound.bound_type is {
    Finite(to) -> to == t && !range.upper_bound.is_inclusive
    _ -> False
  }
}

/// The validity interval has a finite lower bound at or after `t` (`@ValidAfter`, `after <field>` in `.jsc`). An
/// unbounded start never passes. The bound's inclusiveness is not read, as in JuLC.
///
/// JuLC twin: ValidatorGenerator's `startsAtOrAfter(range, t)`.
pub fn starts_at_or_after(range: Interval, t: Int) -> Bool {
  expect known_bound(range.lower_bound.bound_type)
  when range.lower_bound.bound_type is {
    Finite(from) -> from >= t
    _ -> False
  }
}

/// The validity interval has a finite upper bound at or before `t` (`@ValidBefore`, `before <field>` in `.jsc`). An
/// unbounded end never passes. The bound's inclusiveness is not read, as in JuLC.
///
/// JuLC twin: ValidatorGenerator's `endsAtOrBefore(range, t)`.
pub fn ends_at_or_before(range: Interval, t: Int) -> Bool {
  expect known_bound(range.upper_bound.bound_type)
  when range.upper_bound.bound_type is {
    Finite(to) -> to <= t
    _ -> False
  }
}

/// The transaction is signed by `key` (`@SignedBy`, `only <field>` in `.jsc`).
///
/// JuLC twin: `ContextsLib.signedBy(tx, key)`.
pub fn signed_by(self: Transaction, key: ByteArray) -> Bool {
  // Every signatory is read, as JuLC's loop reads it (`EqualsByteString` on each): no early exit at the first match, so a
  // signatory after it that is not a byte string fails here too.
  list.foldl(self.extra_signatories, False, fn(s, found) { s == key || found })
}

// ---- tests ---------------------------------------------------------------------------------------------------------

fn range(lower: IntervalBound, upper: IntervalBound) -> Interval {
  Interval { lower_bound: lower, upper_bound: upper }
}

fn closed(t: Int) -> IntervalBound {
  IntervalBound { bound_type: Finite(t), is_inclusive: True }
}

fn open(t: Int) -> IntervalBound {
  IntervalBound { bound_type: Finite(t), is_inclusive: False }
}

fn unbounded() -> IntervalBound {
  IntervalBound { bound_type: NegativeInfinity, is_inclusive: True }
}

test starts_at_needs_the_exact_closed_bound() {
  and {
    starts_at(range(closed(10), open(20)), 10),
    !starts_at(range(closed(11), open(20)), 10),
    !starts_at(range(open(10), open(20)), 10),
    !starts_at(range(unbounded(), open(20)), 10),
  }
}

test ends_at_needs_the_exact_open_bound() {
  and {
    ends_at(range(closed(10), open(20)), 20),
    !ends_at(range(closed(10), closed(20)), 20),
    !ends_at(range(closed(10), open(19)), 20),
    !ends_at(range(closed(10), interval.everything.upper_bound), 20),
  }
}

test starts_at_or_after_compares_a_finite_start() {
  and {
    starts_at_or_after(range(closed(10), open(20)), 10),
    starts_at_or_after(range(open(11), open(20)), 10),
    !starts_at_or_after(range(closed(9), open(20)), 10),
    !starts_at_or_after(range(unbounded(), open(20)), 10),
  }
}

test ends_at_or_before_compares_a_finite_end() {
  and {
    ends_at_or_before(range(closed(10), open(20)), 20),
    ends_at_or_before(range(closed(10), closed(19)), 20),
    !ends_at_or_before(range(closed(10), open(21)), 20),
    !ends_at_or_before(range(closed(10), interval.everything.upper_bound), 20),
  }
}

test known_bound_reads_the_three_ledger_tags() {
  and {
    known_bound(NegativeInfinity),
    known_bound(Finite(5)),
    known_bound(PositiveInfinity),
    // Only the tag is read: a constructor with fields it does not have, or without the one it has, passes here.
    known_bound_data(builtin.constr_data(0, [builtin.i_data(7)])),
    known_bound_data(builtin.constr_data(1, [])),
  }
}

test known_bound_refuses_another_tag() {
  and {
    !known_bound_data(builtin.constr_data(3, [])),
    !known_bound_data(builtin.constr_data(9, [])),
  }
}

test known_bound_fails_on_data_that_is_not_a_constructor() fail {
  known_bound_data(builtin.i_data(7)) || True
}

const caller = #"a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1"

fn signed(range: Interval) -> Transaction {
  Transaction {
    ..transaction.placeholder,
    extra_signatories: [#"00", caller],
    validity_range: range,
  }
}

fn ctx(received: Int, balance: Int, from: Int, to: Int) -> Ctx {
  Ctx { caller, received, balance, valid_from: from, valid_to: to }
}

test signed_by_reads_the_signatories() {
  and {
    signed_by(signed(interval.everything), caller),
    !signed_by(signed(interval.everything), #"02"),
  }
}

test verify_accepts_a_matching_ctx() {
  let tx = signed(range(closed(10), open(20)))
  and {
    verify(ctx(0, 5, 10, 20), tx, 5, False, 10),
    verify(ctx(0, 5, 10, 20), tx, 5, True, 10),
    verify(ctx(3, 5, 10, 20), tx, 5, True, 10),
  }
}

test verify_refuses_each_broken_part() {
  let tx = signed(range(closed(10), open(20)))
  and {
    // The balance the validator computed.
    !verify(ctx(0, 6, 10, 20), tx, 5, False, 10),
    // received: zero unless payable, never negative.
    !verify(ctx(1, 5, 10, 20), tx, 5, False, 10),
    !verify(ctx(-1, 5, 10, 20), tx, 5, True, 10),
    // A caller who has not signed.
    !verify(Ctx { ..ctx(0, 5, 10, 20), caller: #"02" }, tx, 5, False, 10),
    // The bounds must be the transaction's.
    !verify(ctx(0, 5, 11, 20), tx, 5, False, 10),
    !verify(ctx(0, 5, 10, 19), tx, 5, False, 10),
    // An unbounded range, and a window wider than the maximum.
    !verify(
      ctx(0, 5, 10, 20),
      signed(range(unbounded(), open(20))),
      5,
      False,
      10,
    ),
    !verify(
      ctx(0, 5, 10, 20),
      signed(range(closed(10), interval.everything.upper_bound)),
      5,
      False,
      10,
    ),
    !verify(ctx(0, 5, 10, 20), tx, 5, False, 9),
  }
}
