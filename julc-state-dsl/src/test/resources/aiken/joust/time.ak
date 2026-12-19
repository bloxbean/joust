//// Stand-in for julc-state-aiken's joust/time (ADR-0026 D4): Clock and std/time (ADR-0018 D11).

use joust/context.{Ctx}

/// `Clock.after(ctx, t)`: the whole window is at or after t.
pub fn after(ctx: Ctx, t: Int) -> Bool {
  ctx.valid_from >= t
}

/// `Clock.before(ctx, t)`: the whole window is at or before t.
pub fn before(ctx: Ctx, t: Int) -> Bool {
  ctx.valid_to <= t
}

pub fn elapsed_since(ctx: Ctx, t: Int) -> Int {
  let d = ctx.valid_from - t
  if d >= 0 {
    d
  } else {
    0
  }
}

pub fn elapsed_since_at_most(ctx: Ctx, t: Int) -> Int {
  let d = ctx.valid_to - t
  if d >= 0 {
    d
  } else {
    0
  }
}

pub fn window_start(ctx: Ctx) -> Int {
  ctx.valid_from
}

pub fn window_end(ctx: Ctx) -> Int {
  ctx.valid_to
}
