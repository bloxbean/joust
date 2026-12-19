//// GENERATED from Vectors.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Vectors's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/bytes
use joust/context.{Ctx}
use joust/math
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/vectors/types.{Outcome, State}

/// Vectors.jsc:11:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, cut: #"", octet: 0, size: 0, q: 0, r: 0, flags: [], seen: None }
}

/// Vectors.jsc:16:3 `action cut(b: Bytes, start: Int, n: Int)`
pub fn cut(state: State, b: ByteArray, start: Int, n: Int) -> State {
  let j__v1 = bytes.slice(b, j__opaque(start), j__opaque(n))
  expect j__seq(j__v1)
  State { owner: state.owner, cut: j__v1, octet: state.octet, size: bytes.length(b), q: state.q, r: state.r, flags: state.flags, seen: state.seen }
}

/// Vectors.jsc:21:3 `action pick(b: Bytes, i: Int)`
pub fn pick(state: State, b: ByteArray, i: Int) -> State {
  let j__v2 = bytes.byte_at(b, i)
  expect j__seq(j__v2)
  State { owner: state.owner, cut: state.cut, octet: j__v2, size: state.size, q: state.q, r: state.r, flags: state.flags, seen: state.seen }
}

/// Vectors.jsc:26:3 `action divide(a: Int, d: Int)`
pub fn divide(state: State, a: Int, d: Int) -> State {
  let j__v3 = math.quot(a, d)
  expect j__seq(j__v3)
  let j__v4 = math.rem(a, d)
  expect j__seq(j__v4)
  State { owner: state.owner, cut: state.cut, octet: state.octet, size: state.size, q: j__v3, r: j__v4, flags: state.flags, seen: state.seen }
}

/// Vectors.jsc:31:3 `action flag(fs: List<Bool>, f: Bool)`
pub fn flag(state: State, fs: List<Bool>, f: Bool) -> State {
  State { owner: state.owner, cut: state.cut, octet: state.octet, size: state.size, q: state.q, r: state.r, flags: fs, seen: Some((list.has(fs, f) && (fs == state.flags)) && (Some(f) != state.seen)) }
}

/// Vectors.jsc:36:3 `action give(b: Bytes, amount: Int) open`
pub fn give(state: State, b: ByteArray, amount: Int) -> Outcome {
  // Vectors.jsc:37:5
  let j__v5 = bytes.as_key(b)
  expect j__seq(j__v5)
  expect or {
      amount >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts6 = if amount == 0 {
      []
    } else {
      payout.add([], j__v5, amount)
    }
  Outcome { state: state, payouts: j__payouts6 }
}

/// Vectors.jsc:41:3 `destroy close() open`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Vectors.jsc:42:5
  let j__amount7 = ctx.balance
  expect or {
      j__amount7 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts8 = if j__amount7 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount7)
    }
  j__payouts8
}

/// (generated) `n` itself, hidden from Aiken's constant folding: Aiken v1.1.23 panics when it folds a sliceByteString
/// whose arguments are all constants and an integer one exceeds 64 bits, even on a branch its domain check never takes.
fn j__opaque(n: Int) -> Int {
  if n == n {
    n
  } else {
    j__opaque(n)
  }
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}
