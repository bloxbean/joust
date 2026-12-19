//// Time in a `.jsc` call (ADR-0026 D4; jsc-2-semantics.md §3.9, §3.10, §6): the prelude's `after`/`before` and the
//// `std/time` rows, all read from the call's `Ctx` (whose window the validator ties to the transaction's validity
//// interval with `context.verify`).

use joust/context.{Ctx}
use joust/math

/// `after(t)`: the whole window is at or after `t` (`validFrom >= t`).
///
/// JuLC twin: `Clock.after(ctx, t)`.
pub fn after(ctx: Ctx, t: Int) -> Bool {
  ctx.valid_from >= t
}

/// `before(t)`: the whole window ends by `t` (`validTo <= t`).
///
/// JuLC twin: `Clock.before(ctx, t)`.
pub fn before(ctx: Ctx, t: Int) -> Bool {
  ctx.valid_to <= t
}

/// `std/time` `elapsedSince(t)`: `max(0, validFrom - t)`, a lower bound of the time elapsed since `t`.
///
/// JuLC twin: the Java lowering's `max__Int(ctx.validFrom().subtract(t), BigInteger.ZERO)`.
pub fn elapsed_since(ctx: Ctx, t: Int) -> Int {
  math.max(ctx.valid_from - t, 0)
}

/// `std/time` `elapsedSinceAtMost(t)`: `max(0, validTo - t)`, an upper bound of the time elapsed since `t`.
///
/// JuLC twin: the Java lowering's `max__Int(ctx.validTo().subtract(t), BigInteger.ZERO)`.
pub fn elapsed_since_at_most(ctx: Ctx, t: Int) -> Int {
  math.max(ctx.valid_to - t, 0)
}

/// `std/time` `windowStart()`: `validFrom`, the window's start, to store.
///
/// JuLC twin: the Java lowering's `ctx.validFrom()`.
pub fn window_start(ctx: Ctx) -> Int {
  ctx.valid_from
}

/// `std/time` `windowEnd()`: `validTo`, the window's end, to store.
///
/// JuLC twin: the Java lowering's `ctx.validTo()`.
pub fn window_end(ctx: Ctx) -> Int {
  ctx.valid_to
}

// ---- tests -------------------------------------------------------------------------------------------------------------

fn window(from: Int, to: Int) -> Ctx {
  Ctx { caller: #"", received: 0, balance: 0, valid_from: from, valid_to: to }
}

test after_and_before_hold_for_the_whole_window() {
  and {
    after(window(100, 200), 100),
    !after(window(100, 200), 101),
    before(window(100, 200), 200),
    !before(window(100, 200), 199),
  }
}

test elapsed_is_clamped_at_zero() {
  and {
    elapsed_since(window(100, 200), 40) == 60,
    elapsed_since(window(100, 200), 150) == 0,
    elapsed_since_at_most(window(100, 200), 150) == 50,
    elapsed_since_at_most(window(100, 200), 250) == 0,
    window_start(window(100, 200)) == 100,
    window_end(window(100, 200)) == 200,
  }
}
