//// GENERATED from Ferry.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Ferry's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/ferry/types.{Pass, State}

/// Ferry.jsc:20:3 `init(minLevel: Int)`
pub fn init(min_level: Int, ctx: Ctx) -> State {
  // Ferry.jsc:21:5
  expect or {
      min_level > 0,
      fail @"a level of at least 1",
    }
  State { keeper: ctx.caller, min_level: min_level, arrivals: 0 }
}

/// Ferry.jsc:25:3 `owned init Pass.issue(f: shared)`
pub fn issue(_f: State, ctx: Ctx) -> Pass {
  Pass { owner: ctx.caller, level: 1 }
}

/// Ferry.jsc:29:3 `owned init Pass.issueAt(f: shared, lv: Int)`
pub fn issue_at(_f: State, lv: Int, ctx: Ctx) -> Pass {
  Pass { owner: ctx.caller, level: lv }
}

/// Ferry.jsc:33:3 `owned action Pass.lift(to: into) only owner`
pub fn lift(state: Pass, to: State, _ctx: Ctx) -> Pass {
  // Ferry.jsc:34:5
  expect or {
      to.arrivals < 2,
      fail @"the ferry is full",
    }
  Pass { owner: state.owner, level: state.level + 2 }
}

/// Ferry.jsc:38:3 `owned action Pass.lower(to: into) only owner`
pub fn lower(state: Pass, to: State, _ctx: Ctx) -> Pass {
  // Ferry.jsc:39:5
  expect or {
      state.level > 2,
      fail @"too low to lower",
    }
  // Ferry.jsc:40:5
  expect or {
      to.arrivals > 0,
      fail @"the ferry has not sailed yet",
    }
  Pass { owner: state.owner, level: state.level - 2 }
}

/// Ferry.jsc:44:3 `action board(passId: Bytes) admits Pass`
pub fn board(state: State, _pass_id: ByteArray, pass: Pass, _ctx: Ctx) -> State {
  // Ferry.jsc:45:5
  expect or {
      pass.level >= state.min_level,
      fail @"below the ferry's level",
    }
  State { keeper: state.keeper, min_level: state.min_level, arrivals: state.arrivals + 1 }
}

/// Ferry.jsc:49:3 `owned destroy Pass.scrap() only owner`
pub fn scrap(state: Pass, ctx: Ctx) -> List<Payout> {
  // Ferry.jsc:50:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// Ferry.jsc:53:3 `invariant Pass.cap`
pub fn invariant__cap(state: Pass) -> Bool {
  state.level <= 5
}
