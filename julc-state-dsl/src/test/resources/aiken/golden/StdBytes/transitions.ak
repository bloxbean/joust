//// GENERATED from StdBytes.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StdBytes's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/bits as jbits
use joust/bytes
use joust/context.{Ctx}
use joust/crypto
use org/julclang/state/examples/dsl/std_bytes/types.{State}

/// StdBytes.jsc:12:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, b: #"", n: 0, r: 0, flag: False }
}

/// StdBytes.jsc:16:3 `action cat(x: Bytes, y: Bytes)`
pub fn cat(state: State, x: ByteArray, y: ByteArray) -> State {
  // StdBytes.jsc:17:5
  let c = bytes.concat(x, y)
  State { owner: state.owner, b: c, n: bytes.length(c), r: state.r, flag: state.flag }
}

/// StdBytes.jsc:21:3 `action cut(x: Bytes, k: Int, front: Bool)`
pub fn cut(state: State, x: ByteArray, k: Int, front: Bool) -> State {
  let j__v3 = if front {
    bytes.take(x, j__opaque(k))
  } else {
    bytes.drop(x, j__opaque(k))
  }
  expect j__seq(j__v3)
  State { owner: state.owner, b: j__v3, n: state.n, r: state.r, flag: state.flag }
}

/// StdBytes.jsc:25:3 `action num(x: Bytes)`
pub fn num(state: State, x: ByteArray) -> State {
  State { owner: state.owner, b: bytes.to_hex(x), n: bytes.to_int(x), r: state.r, flag: state.flag }
}

/// StdBytes.jsc:29:3 `action hash(x: Bytes)`
pub fn hash(state: State, x: ByteArray) -> State {
  State { owner: state.owner, b: bytes.concat(crypto.sha2_256(x), bytes.concat(crypto.sha3_256(x), crypto.blake2b_256(x))), n: state.n, r: state.r, flag: state.flag }
}

/// StdBytes.jsc:33:3 `action sig(key: Bytes, msg: Bytes, signature: Bytes)`
pub fn sig(state: State, key: ByteArray, msg: ByteArray, signature: ByteArray) -> State {
  let j__v4 = crypto.verify_ed25519(key, msg, signature)
  expect j__seq(j__v4)
  State { owner: state.owner, b: state.b, n: state.n, r: state.r, flag: j__v4 }
}

/// StdBytes.jsc:37:3 `action logic(pad: Bool, x: Bytes, y: Bytes, op: Int)`
pub fn logic(state: State, pad: Bool, x: ByteArray, y: ByteArray, op: Int) -> State {
  State { owner: state.owner, b: if op == 0 {
    jbits.and_bytes(pad, x, y)
  } else {
    if op == 1 {
      jbits.or_bytes(pad, x, y)
    } else {
      jbits.xor_bytes(pad, x, y)
    }
  }, n: state.n, r: state.r, flag: state.flag }
}

/// StdBytes.jsc:41:3 `action count(x: Bytes)`
pub fn count(state: State, x: ByteArray) -> State {
  State { owner: state.owner, b: jbits.complement(x), n: jbits.count_set_bits(x), r: jbits.find_first_set_bit(x), flag: state.flag }
}

/// StdBytes.jsc:45:3 `action bit(x: Bytes, i: Int)`
pub fn bit(state: State, x: ByteArray, i: Int) -> State {
  let j__v5 = jbits.read_bit(x, j__opaque(i))
  expect j__seq(j__v5)
  State { owner: state.owner, b: state.b, n: state.n, r: state.r, flag: j__v5 }
}

/// StdBytes.jsc:49:3 `action move(x: Bytes, k: Int, rot: Bool)`
pub fn move(state: State, x: ByteArray, k: Int, rot: Bool) -> State {
  let j__v8 = if rot {
    jbits.rotate(x, j__opaque(k))
  } else {
    jbits.shift(x, j__opaque(k))
  }
  expect j__seq(j__v8)
  State { owner: state.owner, b: j__v8, n: state.n, r: state.r, flag: state.flag }
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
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
