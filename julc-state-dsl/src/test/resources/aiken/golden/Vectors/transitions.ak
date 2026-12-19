//// GENERATED from Vectors.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Vectors's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/bytes
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/vectors/types.{Outcome, State}

/// Vectors.jsc:11:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, cut: #"", octet: 0, size: 0, q: 0, r: 0, flags: [], seen: None }
}

/// Vectors.jsc:16:3 `action cut(b: Bytes, start: Int, n: Int)`
pub fn cut(state: State, b: ByteArray, start: Int, n: Int) -> State {
  State { owner: state.owner, cut: bytes.slice(b, start, n), octet: state.octet, size: bytes.length(b), q: state.q, r: state.r, flags: state.flags, seen: state.seen }
}

/// Vectors.jsc:21:3 `action pick(b: Bytes, i: Int)`
pub fn pick(state: State, b: ByteArray, i: Int) -> State {
  State { owner: state.owner, cut: state.cut, octet: bytes.byte_at(b, i), size: state.size, q: state.q, r: state.r, flags: state.flags, seen: state.seen }
}

/// Vectors.jsc:26:3 `action divide(a: Int, d: Int)`
pub fn divide(state: State, a: Int, d: Int) -> State {
  State { owner: state.owner, cut: state.cut, octet: state.octet, size: state.size, q: builtin.quotient_integer(a, d), r: builtin.remainder_integer(a, d), flags: state.flags, seen: state.seen }
}

/// Vectors.jsc:31:3 `action flag(fs: List<Bool>, f: Bool)`
pub fn flag(state: State, fs: List<Bool>, f: Bool) -> State {
  State { owner: state.owner, cut: state.cut, octet: state.octet, size: state.size, q: state.q, r: state.r, flags: fs, seen: Some((list.has(fs, f) && (fs == state.flags)) && (Some(f) != state.seen)) }
}

/// Vectors.jsc:36:3 `action give(b: Bytes, amount: Int) open`
pub fn give(state: State, b: ByteArray, amount: Int) -> Outcome {
  // Vectors.jsc:37:5
  let j__to1 = bytes.as_key(b)
  expect j__to1 == j__to1
  let j__amount2 = amount
  expect or {
      j__amount2 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts3 = if j__amount2 == 0 {
      []
    } else {
      payout.add([], j__to1, j__amount2)
    }
  Outcome { state: state, payouts: j__payouts3 }
}

/// Vectors.jsc:41:3 `destroy close() open`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Vectors.jsc:42:5
  let j__amount4 = ctx.balance
  expect or {
      j__amount4 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts5 = if j__amount4 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount4)
    }
  j__payouts5
}
