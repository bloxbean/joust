//// Test fixture: Closing's transitions, as the Aiken emitter writes them.

use joust/context.{Ctx}
use joust/payout.{Payout}
use t/aiken/closing/types.{State}

pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller }
}

pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), state.owner, ctx.balance)
}
