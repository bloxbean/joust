//// GENERATED from Branches.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Branches's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/context.{Ctx}
use joust/math
use joust/payout
use org/julclang/state/examples/dsl/branches/types.{Outcome, State}

/// Branches.jsc:17:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, n: 0 }
}

/// Branches.jsc:22:3 `action settle(to: Key, x: Int) only owner`
pub fn settle(state: State, to: ByteArray, x: Int) -> Outcome {
  expect or {
      check__key(to),
      fail @"#input:spend0.0",
    }
  // Branches.jsc:23:5
  let j__payouts11 = if x == 0 {
    // Branches.jsc:24:7
    let j__amount1 = 1000000
    expect or {
        j__amount1 >= 0,
        fail @"#pay:spend0.1",
      }
    let j__payouts2 = if j__amount1 == 0 {
        []
      } else {
        payout.add([], to, j__amount1)
      }
    j__payouts2
  } else if x == 1 {
    // Branches.jsc:26:7
    let j__amount3 = 2000000
    expect or {
        j__amount3 >= 0,
        fail @"#pay:spend0.2",
      }
    let j__payouts4 = if j__amount3 == 0 {
        []
      } else {
        payout.add([], to, j__amount3)
      }
    // Branches.jsc:27:7
    let j__amount5 = 1000000
    expect or {
        j__amount5 >= 0,
        fail @"#pay:spend0.3",
      }
    let j__payouts6 = if j__amount5 == 0 {
        j__payouts4
      } else {
        payout.add(j__payouts4, state.owner, j__amount5)
      }
    j__payouts6
  } else if x < 10 {
    // Branches.jsc:29:7
    expect or {
        x != 5,
        fail @"five is refused",
      }
    // Branches.jsc:30:7
    let j__amount7 = x * 1000000
    expect or {
        j__amount7 >= 0,
        fail @"#pay:spend0.4",
      }
    let j__payouts8 = if j__amount7 == 0 {
        []
      } else {
        payout.add([], to, j__amount7)
      }
    j__payouts8
  } else {
    // Branches.jsc:32:7
    let j__amount9 = 3000000
    expect or {
        j__amount9 >= 0,
        fail @"#pay:spend0.5",
      }
    let j__payouts10 = if j__amount9 == 0 {
        []
      } else {
        payout.add([], state.owner, j__amount9)
      }
    j__payouts10
  }
  expect j__seq(j__payouts11)
  Outcome { state: State { owner: state.owner, n: state.n + 1 }, payouts: list.reverse(j__payouts11) }
}

/// Branches.jsc:38:3 `action grade(x: Int)`
pub fn grade(state: State, x: Int) -> State {
  // Branches.jsc:39:5
  let g = if x < 10 {
    0
  } else if x < 20 {
    1
  } else if x < 30 {
    2
  } else if x < 40 {
    3
  } else if x < 50 {
    4
  } else if x < 60 {
    5
  } else if x < 70 {
    // Branches.jsc:40:7
    let y = x * 2
    y - x
  } else if x < 80 {
    7
  } else if x < 90 {
    8
  } else if x < 100 {
    9
  } else if x < 110 {
    10
  } else if x < 120 {
    11
  } else {
    12
  }
  State { owner: state.owner, n: g }
}

/// Branches.jsc:46:3 `action walk(x: Int)`
pub fn walk(state: State, x: Int) -> State {
  let j__v12 = steps(x)
  expect j__seq(j__v12)
  State { owner: state.owner, n: j__v12 }
}

/// Branches.jsc:50:3 `action power(e: Int)`
pub fn power(state: State, e: Int) -> State {
  let j__v13 = math.pow(2, e)
  expect j__seq(j__v13)
  State { owner: state.owner, n: j__v13 }
}

/// Branches.jsc:11:1 `fn steps`
pub fn steps(x: Int) -> Int {
  let j__v23 = if x == 0 {
    0
  } else {
    let j__v22 = if x == 1 {
      1
    } else {
      let j__v21 = if x == 2 {
        2
      } else {
        let j__v20 = if x == 3 {
          3
        } else {
          let j__v19 = if x == 4 {
            4
          } else {
            let j__v18 = if x == 5 {
              5
            } else {
              let j__v17 = if x == 6 {
                6
              } else {
                let j__v16 = if x == 7 {
                  7
                } else {
                  let j__v15 = if x == 8 {
                    8
                  } else {
                    let j__v14 = steps(x - 1)
                    expect j__seq(j__v14)
                    j__v14
                  }
                  expect j__seq(j__v15)
                  j__v15
                }
                expect j__seq(j__v16)
                j__v16
              }
              expect j__seq(j__v17)
              j__v17
            }
            expect j__seq(j__v18)
            j__v18
          }
          expect j__seq(j__v19)
          j__v19
        }
        expect j__seq(j__v20)
        j__v20
      }
      expect j__seq(j__v21)
      j__v21
    }
    expect j__seq(j__v22)
    j__v22
  }
  expect j__seq(j__v23)
  j__v23
}

/// (generated) A Key input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}
