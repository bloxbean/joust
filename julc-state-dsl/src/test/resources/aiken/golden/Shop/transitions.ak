//// GENERATED from Shop.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Shop's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/bytes
use joust/context.{Ctx}
use joust/crypto
use joust/math
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/shop/types.{Basic, Gold, Line, State, Tier}

/// Shop.jsc:11:3 `init(price: Int, lines: List<Line>, label: Bytes)`
pub fn init(price: Int, lines: List<Line>, label: ByteArray, ctx: Ctx) -> State {
  expect or {
      check__list__line(lines),
      fail @"#input:mint0.2",
    }
  // Shop.jsc:12:5
  let j__v1 = lib__org_julclang_state_examples_dsl__fees__total(lines)
  expect j__seq(j__v1)
  expect or {
      j__v1 <= 10000,
      fail @"the lines exceed 100%",
    }
  let j__v2 = lib__org_julclang_state_examples_dsl__fees__non_negative(price)
  expect j__seq(j__v2)
  let j__v3 = lib__org_julclang_state_examples_dsl__fees__tag(label)
  expect j__seq(j__v3)
  State { owner: ctx.caller, price: j__v2, lines: lines, tier: Basic, sold: 0, label: j__v3 }
}

/// Shop.jsc:17:3 `action setTier(next: Tier) only owner`
pub fn set_tier(state: State, next: Tier) -> State {
  State { owner: state.owner, price: state.price, lines: state.lines, tier: next, sold: state.sold, label: state.label }
}

/// Shop.jsc:22:3 `action buy() payable`
pub fn buy(state: State, ctx: Ctx) -> State {
  // Shop.jsc:23:5
  let j__v4 = lib__org_julclang_state_examples_dsl__fees__rate(state.tier)
  expect j__seq(j__v4)
  let j__v5 = lib__org_julclang_state_examples_dsl__fees__fee(state.price, j__v4)
  expect j__seq(j__v5)
  expect or {
      ctx.received >= (state.price + j__v5),
      fail @"pay the price and the fee",
    }
  State { owner: state.owner, price: state.price, lines: state.lines, tier: when state.tier is {
    Basic -> Basic
    Gold { since: n } -> Gold { since: n + 1 }
  }, sold: state.sold + 1, label: state.label }
}

/// Shop.jsc:28:3 `action addLine(line: Line) only owner`
pub fn add_line(state: State, line: Line) -> State {
  expect or {
      check__line(line),
      fail @"#input:spend2.0",
    }
  // Shop.jsc:29:5
  let j__v6 = lib__org_julclang_state_examples_dsl__fees__total(state.lines)
  expect j__seq(j__v6)
  expect or {
      (j__v6 + line.bps) <= 10000,
      fail @"the lines exceed 100%",
    }
  State { owner: state.owner, price: state.price, lines: [line, ..state.lines], tier: state.tier, sold: state.sold, label: state.label }
}

/// Shop.jsc:34:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Shop.jsc:35:5
  let j__payouts10 = list.foldl(state.lines, [], fn(l, j__payouts7) {
    // Shop.jsc:36:7
    let j__v8 = lib__org_julclang_state_examples_dsl__fees__fee(ctx.balance, l.bps)
    expect j__seq(j__v8)
    expect or {
        j__v8 >= 0,
        fail @"#pay:spend3.1",
      }
    let j__payouts9 = if j__v8 == 0 {
        j__payouts7
      } else {
        payout.add(j__payouts7, l.to, j__v8)
      }
    j__payouts9
  })
  expect j__seq(j__payouts10)
  // Shop.jsc:38:5
  let j__v11 = lib__org_julclang_state_examples_dsl__fees__cuts(ctx.balance, state.lines)
  expect j__seq(j__v11)
  let j__amount12 = ctx.balance - list.foldl(j__v11, 0, fn(c, acc) { acc + c })
  expect or {
      j__amount12 >= 0,
      fail @"#pay:spend3.2",
    }
  let j__payouts13 = if j__amount12 == 0 {
      j__payouts10
    } else {
      payout.add(j__payouts10, state.owner, j__amount12)
    }
  list.reverse(j__payouts13)
}

/// Shop.jsc:41:3 `view feeOn(price2: Int): Int`
pub fn fee_on(state: State, price2: Int) -> Int {
  let j__v14 = lib__org_julclang_state_examples_dsl__fees__rate(state.tier)
  expect j__seq(j__v14)
  lib__org_julclang_state_examples_dsl__fees__fee(price2, j__v14)
}

/// Shop.jsc:43:3 `view soldDigits(): Int`
pub fn sold_digits(state: State) -> Int {
  lib__org_julclang_state_examples_dsl__fees__digits(state.sold)
}

// ---- begin .jsc library org.julclang.state.examples.dsl.Fees (fees.jsc, sha256 b343066278df19eb54d67ccbebc93dd245f0a4c6f5d998d389cae37aeac2c007): its fns ----

/// fees.jsc:16:1 `fn fee`
pub fn lib__org_julclang_state_examples_dsl__fees__fee(amount: Int, bps: Int) -> Int {
  math.quot(amount * bps, 10000)
}

/// fees.jsc:19:1 `fn total`
pub fn lib__org_julclang_state_examples_dsl__fees__total(lines: List<Line>) -> Int {
  list.foldl(lines, 0, fn(l, acc) { acc + l.bps })
}

/// fees.jsc:22:1 `fn rate`
pub fn lib__org_julclang_state_examples_dsl__fees__rate(t: Tier) -> Int {
  when t is {
    Basic -> 100
    Gold { since } -> if since >= 10 {
        25
      } else {
        50
      }
  }
}

/// fees.jsc:28:1 `fn cuts`
pub fn lib__org_julclang_state_examples_dsl__fees__cuts(amount: Int, lines: List<Line>) -> List<Int> {
  list.map(lines, fn(l) { lib__org_julclang_state_examples_dsl__fees__fee(amount, l.bps) })
}

/// fees.jsc:31:1 `fn nonNegative`
pub fn lib__org_julclang_state_examples_dsl__fees__non_negative(n: Int) -> Int {
  // fees.jsc:32:3
  expect or {
      n >= 0,
      fail @"an amount is never negative",
    }
  n
}

/// fees.jsc:37:1 `fn tag`
pub fn lib__org_julclang_state_examples_dsl__fees__tag(label: ByteArray) -> ByteArray {
  bytes.slice(crypto.blake2b_224(label), 0, 8)
}

/// fees.jsc:40:1 `fn digits`
pub fn lib__org_julclang_state_examples_dsl__fees__digits(n: Int) -> Int {
  if n < 10 {
    1
  } else {
    let j__v4 = lib__org_julclang_state_examples_dsl__fees__digits(math.quot(n, 10))
    expect j__seq(j__v4)
    1 + j__v4
  }
}

// ---- end .jsc library org.julclang.state.examples.dsl.Fees ----

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A List<Line> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__line(v: Data) -> Bool {
  list.all(builtin.un_list_data(v), fn(x) { check__line(x) })
}

/// (generated) A Line input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__line(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}
