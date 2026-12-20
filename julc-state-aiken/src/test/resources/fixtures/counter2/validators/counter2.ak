//// Test fixture: Counter2.jsc as the Aiken emitter would write it (hand-written in the spike, spike/aiken-counter),
//// built against the shipped JOUST support library.
////
//// Counter2's validator: one script per contract type, so policy id == script hash == address credential. `mint`
//// creates (CreateInstance) or burns (BurnInstance) instances; `spend` applies the contract's actions and destroys
//// (ADR-0001 §4). The check list is ValidatorGenerator's, invariant for invariant; the transitions it re-runs are
//// `counter2/transitions`.

use aiken/collection/list
use cardano/assets.{PolicyId}
use cardano/transaction.{OutputReference, Transaction}
use counter2/transitions
use counter2/types.{
  BurnInstance, Calls, Close, CreateInstance, Increment, Lifecycle, Reset, State,
  max_datum_bytes, max_validity_ms, min_ada,
}
use joust/context.{Ctx}
use joust/instance
use joust/payout

validator counter2 {
  mint(redeemer: Lifecycle, policy: PolicyId, self: Transaction) {
    when redeemer is {
      CreateInstance { seed, ctx } -> create(seed, ctx, policy, self)
      BurnInstance -> instance.only_burns(self.mint, policy)
    }
  }

  spend(
    datum: Option<State>,
    redeemer: Calls,
    own_ref: OutputReference,
    self: Transaction,
  ) {
    // As JuLC's boundary: the datum argument has an Option's shape (its field unread, never cast to the state), first.
    let datum_argument: Data = datum
    expect instance.datum_option_ok(datum_argument)
    expect Some(own) = list.foldl(self.inputs, None, fn(i, r) { if i.output_reference == own_ref { Some(i) } else { r } })
    let policy = instance.credential_hash(own.output.address)
    // Only a UTxO holding an instance token can be spent; anything else is junk (I10).
    let id = instance.id_of(own.output.value, policy)
    expect instance.is_instance_token(id)
    // The state is the own output's inline datum, as JuLC reads it (`OutputLib.getInlineDatum(ownOut)`): the datum
    // argument is ignored, so a witnessed datum hash never stands in for the state, and no inline datum fails.
    expect current: State = instance.inline_datum(own.output)
    let in_lovelace = instance.ledger_lovelace(own.output.value)
    when redeemer is {
      Increment { by } -> {
        let next = transitions.increment(current, by)
        instance.continues(
          self,
          own,
          policy,
          id,
          next,
          in_lovelace,
          min_ada,
          max_datum_bytes,
        )
      }
      Reset -> {
        let next = transitions.reset(current)
        and {
          context.signed_by(self, current.owner),
          instance.continues(
            self,
            own,
            policy,
            id,
            next,
            in_lovelace,
            min_ada,
            max_datum_bytes,
          ),
        }
      }
      Close { ctx } -> {
        let payouts = transitions.close(current, ctx)
        and {
          context.signed_by(self, current.owner),
          context.verify(ctx, self, in_lovelace, False, max_validity_ms),
          // The instance ends: everything it holds, deposit included, is allocated (I8).
          payout.total(payouts) == in_lovelace + ctx.received,
          instance.ledger_quantity(self.mint, policy, id) == -1,
          payout.paid(self.outputs, own_ref, payouts),
        }
      }
    }
  }

  else(_) {
    fail
  }
}

/// CreateInstance: the seed is spent, exactly one thread token is minted, and it sits in the single state output at
/// the script's address with `init`'s state inline and exactly the deposit plus what the call received.
fn create(
  seed: OutputReference,
  ctx: Ctx,
  policy: PolicyId,
  self: Transaction,
) -> Bool {
  let id = instance.token_name(seed)
  let output = instance.unique_output_with(self.outputs, policy, id)
  let initial = transitions.init(ctx)
  let initial_data: Data = initial
  and {
    instance.seed_consumed(self.inputs, seed),
    instance.mints_exactly_one(self.mint, policy, id),
    instance.is_state_address(output.address, policy),
    instance.has_no_reference_script(output),
    context.verify(ctx, self, 0, False, max_validity_ms),
    instance.inline_datum(output) == initial_data,
    instance.datum_fits(initial, max_datum_bytes),
    instance.exact_value(output.value, policy, id, min_ada + ctx.received),
  }
}
