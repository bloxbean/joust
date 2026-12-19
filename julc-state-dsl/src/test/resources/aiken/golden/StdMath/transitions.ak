//// GENERATED from StdMath.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StdMath's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/collection/list
use joust/context.{Ctx}
use joust/list as jlist
use joust/math
use joust/time
use org/julclang/state/examples/dsl/std_math/types.{State}

/// StdMath.jsc:12:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, n: 0, r: 0, o: None, xs: [], since: 0, up_to: 0 }
}

/// StdMath.jsc:16:3 `action floor(a: Int, b: Int)`
pub fn floor(state: State, a: Int, b: Int) -> State {
  State { owner: state.owner, n: math.div(a, b), r: math.mod(a, b), o: state.o, xs: state.xs, since: state.since, up_to: state.up_to }
}

/// StdMath.jsc:20:3 `action power(a: Int, e: Int)`
pub fn power(state: State, a: Int, e: Int) -> State {
  State { owner: state.owner, n: math.pow(a, e), r: math.sign(a), o: state.o, xs: state.xs, since: state.since, up_to: state.up_to }
}

/// StdMath.jsc:24:3 `action modPow(a: Int, e: Int, m: Int)`
pub fn mod_pow(state: State, a: Int, e: Int, m: Int) -> State {
  State { owner: state.owner, n: math.exp_mod(a, e, m), r: state.r, o: state.o, xs: state.xs, since: state.since, up_to: state.up_to }
}

/// StdMath.jsc:28:3 `action pick(ys: List<Int>, i: Int, which: Int)`
pub fn pick(state: State, ys: List<Int>, i: Int, which: Int) -> State {
  State { owner: state.owner, n: state.n, r: state.r, o: if which == 0 {
    jlist.last(ys)
  } else {
    if which == 1 {
      jlist.nth(ys, i)
    } else {
      jlist.index_of(ys, i)
    }
  }, xs: state.xs, since: state.since, up_to: state.up_to }
}

/// StdMath.jsc:32:3 `action slices(ys: List<Int>, k: Int)`
pub fn slices(state: State, ys: List<Int>, k: Int) -> State {
  State { owner: state.owner, n: state.n, r: state.r, o: state.o, xs: {
    let j__arg1 = jlist.take(ys, k)
    expect j__arg1 == j__arg1
    let j__arg2 = list.reverse(jlist.drop(ys, k))
    expect j__arg2 == j__arg2
    list.concat(j__arg1, j__arg2)
  }, since: state.since, up_to: state.up_to }
}

/// StdMath.jsc:36:3 `action ranged(a: Int, b: Int)`
pub fn ranged(state: State, a: Int, b: Int) -> State {
  State { owner: state.owner, n: j__range_fold(a, b, 0, fn(acc, i) { acc + i }), r: state.r, o: if j__range_any(a, b, fn(i) { i == 7 }) {
    Some(7)
  } else {
    None
  }, xs: list.map(j__range_filter(a, b, fn(i) { math.rem(i, 3) == 0 }), fn(i) { i * 2 }), since: state.since, up_to: state.up_to }
}

/// StdMath.jsc:42:3 `action stamp(t: Int)`
pub fn stamp(state: State, t: Int, ctx: Ctx) -> State {
  State { owner: state.owner, n: state.n, r: state.r, o: state.o, xs: state.xs, since: time.elapsed_since(ctx, t) + (time.window_start(ctx) * 0), up_to: time.elapsed_since_at_most(ctx, t) + (time.window_end(ctx) * 0) }
}

/// (generated) `range(a, b).fold(…)`: the integers a, a + 1, …, b - 1 in order, never built as a list (§3.6).
fn j__range_fold(a: Int, b: Int, acc: x, f: fn(x, Int) -> x) -> x {
  if a >= b {
    acc
  } else {
    j__range_fold(a + 1, b, f(acc, a), f)
  }
}

/// (generated) `range(a, b).any(…)`: the integers a, a + 1, …, b - 1 in order, never built as a list (§3.6).
fn j__range_any(a: Int, b: Int, f: fn(Int) -> Bool) -> Bool {
  if a >= b {
    False
  } else if f(a) {
    True
  } else {
    j__range_any(a + 1, b, f)
  }
}

/// (generated) `range(a, b).filter(…)`: the integers a, a + 1, …, b - 1 in order, never built as a list (§3.6).
fn j__range_filter(a: Int, b: Int, f: fn(Int) -> Bool) -> List<Int> {
  if a >= b {
    []
  } else if f(a) {
    [a, ..j__range_filter(a + 1, b, f)]
  } else {
    j__range_filter(a + 1, b, f)
  }
}
