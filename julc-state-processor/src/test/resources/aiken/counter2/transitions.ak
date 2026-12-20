//// Test fixture: Counter2.jsc's transitions as the Aiken emitter would write them (hand-written in the spike),
//// built against the shipped JOUST support library.
////
//// Counter2's transitions: one function per `init`, `action`, `destroy` and `view` of the `.jsc`, in source order,
//// each the lowering of the same typed IR the Java lowering (`Counter2.java`) comes from. The validator re-runs them;
//// the JVM runs the Java twin. Authorisation (`only owner`) and every transaction check live in the validator, not
//// here, exactly as in the Java lowering.

use t/aiken/counter2/types.{State}
use joust/context.{Ctx}
use joust/payout.{Payout}

/// Counter2.jsc:8:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { count: 0, owner: ctx.caller }
}

/// Counter2.jsc:12:3 `action increment(by: Int)`
pub fn increment(state: State, by: Int) -> State {
  // Counter2.jsc:13:5
  expect or {
      by > 0,
      fail @"increment must be positive",
    }
  State { ..state, count: state.count + by }
}

/// Counter2.jsc:17:3 `action reset() only owner`
pub fn reset(state: State) -> State {
  State { ..state, count: 0 }
}

/// Counter2.jsc:21:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Counter2.jsc:22:5 `pay(owner, balance)`
  let amount = ctx.balance
  expect or {
      amount >= 0,
      fail @"#pay:spend2.1",
    }
  if amount == 0 {
    payout.none()
  } else {
    payout.add(payout.none(), state.owner, amount)
  }
}

/// Counter2.jsc:25:3 `view current(): Int`
pub fn current(state: State) -> Int {
  state.count
}

// ---- tests ---------------------------------------------------------------------------------------------------------

const owner = #"0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a"

fn ctx(balance: Int) -> Ctx {
  Ctx {
    caller: owner,
    received: 0,
    balance,
    valid_from: 1800000000000,
    valid_to: 1800000120000,
  }
}

test init_starts_at_zero_owned_by_the_caller() {
  init(ctx(0)) == State { count: 0, owner }
}

test increment_adds() {
  increment(State { count: 4, owner }, 5) == State { count: 9, owner }
}

test increment_by_zero_is_refused() fail {
  increment(State { count: 4, owner }, 0).count == 4
}

test increment_by_a_negative_amount_is_refused() fail {
  increment(State { count: 4, owner }, -1).count == 3
}

test reset_keeps_the_owner() {
  reset(State { count: 9, owner }) == State { count: 0, owner }
}

test close_pays_the_owner_the_balance() {
  close(State { count: 9, owner }, ctx(2200000)) == [
    Payout { to: owner, lovelace: 2200000 },
  ]
}

test close_with_nothing_pays_nothing() {
  close(State { count: 9, owner }, ctx(0)) == []
}

test close_with_a_negative_balance_is_refused() fail {
  close(State { count: 9, owner }, ctx(-1)) == []
}

test current_is_the_count() {
  current(State { count: 4, owner }) == 4
}
