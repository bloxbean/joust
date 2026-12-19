//// GENERATED from Vault.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Vault's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use joust/context.{Ctx}
use joust/payout.{Payout}
use joust/time
use org/julclang/state/examples/dsl/vault/types.{Outcome, State}

/// Vault.jsc:10:3 `init(unlockAt: Int) payable`
pub fn init(u_756e6c6f636b4174: Int, ctx: Ctx) -> State {
  // Vault.jsc:11:5
  expect or {
      time.before(ctx, u_756e6c6f636b4174),
      fail @"unlockAt must be in the future",
    }
  State { owner: ctx.caller, unlock_at: u_756e6c6f636b4174, total: ctx.received }
}

/// Vault.jsc:16:3 `action deposit() payable`
pub fn deposit(state: State, ctx: Ctx) -> State {
  // Vault.jsc:17:5
  expect or {
      ctx.received > 0,
      fail @"deposit must be positive",
    }
  State { owner: state.owner, unlock_at: state.unlock_at, total: state.total + ctx.received }
}

/// Vault.jsc:22:3 `action withdraw(amount: Int) only owner after unlockAt`
pub fn withdraw(state: State, amount: Int, _ctx: Ctx) -> Outcome {
  // Vault.jsc:23:5
  expect or {
      amount > 0,
      fail @"amount must be positive",
    }
  // Vault.jsc:24:5
  expect or {
      amount <= state.total,
      fail @"insufficient funds",
    }
  // Vault.jsc:25:5
  let j__amount1 = amount
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  Outcome { state: State { owner: state.owner, unlock_at: state.unlock_at, total: state.total - amount }, payouts: j__payouts2 }
}

/// Vault.jsc:30:3 `destroy close() only owner after unlockAt`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Vault.jsc:31:5
  let j__amount3 = ctx.balance
  expect or {
      j__amount3 >= 0,
      fail @"#pay:spend2.1",
    }
  let j__payouts4 = if j__amount3 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount3)
    }
  j__payouts4
}

/// Vault.jsc:34:3 `view total(): Int`
pub fn total(state: State) -> Int {
  state.total
}

/// Vault.jsc:35:3 `view unlockAt(): Int`
pub fn unlock_at(state: State) -> Int {
  state.unlock_at
}
