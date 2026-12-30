//// The transaction facts a JOUST call may read (julc-state-api's `Ctx`), and the checks that tie them to the
//// transaction: ValidatorGenerator's `ctxValid`, `startsAt`, `endsAt`, `startsAtOrAfter`, `endsAtOrBefore` and
//// `ContextsLib.signedBy` (invariants I5 and I6 of ADR-0001 D3).
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin
use aiken/collection/list
use aiken/interval.{Finite, Interval, IntervalBound, NegativeInfinity}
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
  // reads. The bound reads are bound and forced here, so that each fails whatever an earlier conjunct answered, and the
  // signatory loop is the `and`'s first conjunct, which is always evaluated; the others only compare the redeemer's
  // integers (checked at the boundary), so the lazy `and` may order them as it likes. A refusal that fails is untraced
  // whichever read fails first.
  let signed = signed_by(self, ctx.caller)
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

/// The constructor of a bound's type, `(tag, fields)`: NegativeInfinity is 0, Finite 1 (its time the one field),
/// PositiveInfinity 2. Fails on data that is not a constructor, as JuLC's switch does.
fn bound_type(bound: IntervalBound) -> Pair<Int, List<Data>> {
  let b: Data = bound.bound_type
  builtin.un_constr_data(b)
}

/// Whether a bound type's constructor is Finite. JuLC's `switch` over `IntervalBoundType` fails on any constructor other
/// than the three the ledger defines, where Aiken's `when` with a default arm answered it (#230 review round 4, Codex
/// D10: a lower bound type `Constr 9 []` traced `ctxOk` on Aiken, nothing on JuLC). The fields are not read here.
fn is_finite(c: Pair<Int, List<Data>>) -> Bool {
  let tag = builtin.fst_pair(c)
  if tag == 1 {
    True
  } else if tag == 0 || tag == 2 {
    False
  } else {
    fail
  }
}

/// A Finite bound type's time: its first field, an integer (read only after `is_finite`, as JuLC's `case Finite f`).
fn finite_time(c: Pair<Int, List<Data>>) -> Int {
  builtin.un_i_data(builtin.head_list(builtin.snd_pair(c)))
}

/// A finite, inclusive lower bound equal to `t` (Conway: lower bounds are closed).
///
/// JuLC twin: ValidatorGenerator's `startsAt(range, t)`.
pub fn starts_at(range: Interval, t: Int) -> Bool {
  let c = bound_type(range.lower_bound)
  is_finite(c) && finite_time(c) == t && range.lower_bound.is_inclusive
}

/// A finite, exclusive upper bound equal to `t` (Conway: `invalidHereafter` is open).
///
/// JuLC twin: ValidatorGenerator's `endsAt(range, t)`.
pub fn ends_at(range: Interval, t: Int) -> Bool {
  let c = bound_type(range.upper_bound)
  is_finite(c) && finite_time(c) == t && !range.upper_bound.is_inclusive
}

/// The validity interval has a finite lower bound at or after `t` (`@ValidAfter`, `after <field>` in `.jsc`). An
/// unbounded start never passes. The bound's inclusiveness is not read, as in JuLC.
///
/// JuLC twin: ValidatorGenerator's `startsAtOrAfter(range, t)`.
pub fn starts_at_or_after(range: Interval, t: Int) -> Bool {
  let c = bound_type(range.lower_bound)
  is_finite(c) && finite_time(c) >= t
}

/// The validity interval has a finite upper bound at or before `t` (`@ValidBefore`, `before <field>` in `.jsc`). An
/// unbounded end never passes. The bound's inclusiveness is not read, as in JuLC.
///
/// JuLC twin: ValidatorGenerator's `endsAtOrBefore(range, t)`.
pub fn ends_at_or_before(range: Interval, t: Int) -> Bool {
  let c = bound_type(range.upper_bound)
  is_finite(c) && finite_time(c) <= t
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

test is_finite_reads_the_three_ledger_tags() {
  and {
    !is_finite(builtin.un_constr_data(builtin.constr_data(0, []))),
    is_finite(
      builtin.un_constr_data(builtin.constr_data(1, [builtin.i_data(5)])),
    ),
    !is_finite(builtin.un_constr_data(builtin.constr_data(2, []))),
    // Only the tag is read: fields a constructor does not have, or without the one it has.
    !is_finite(
      builtin.un_constr_data(builtin.constr_data(0, [builtin.i_data(7)])),
    ),
    is_finite(builtin.un_constr_data(builtin.constr_data(1, []))),
  }
}

test is_finite_fails_on_another_tag() fail {
  is_finite(builtin.un_constr_data(builtin.constr_data(3, []))) || True
}

test is_finite_fails_on_tag_nine() fail {
  is_finite(builtin.un_constr_data(builtin.constr_data(9, []))) || True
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
