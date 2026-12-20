//// GENERATED from OwnedIntents.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// OwnedIntents's transitions: one function per init, action, destroy and view of the .jsc, in source order, each
//// with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The
//// validator re-runs them; authorisation and every transaction check live in the validator, as in the Java
//// lowering.

use aiken/builtin
use aiken/collection/list
use cardano/governance
use joust/context.{Ctx}
use joust/ledger as j__ledger
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/owned_intents/types.{Badge, Config, State}

/// OwnedIntents.jsc:10:3 `action tick() batched`
pub fn tick(state: State, _ctx: Ctx) -> State {
  State { admin: state.admin, count: state.count + 1 }
}

/// OwnedIntents.jsc:11:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { admin: ctx.caller, count: 0 }
}

/// OwnedIntents.jsc:12:3 `owned init Badge.award()`
pub fn award(ctx: Ctx) -> Badge {
  Badge { owner: ctx.caller, level: 1 }
}

/// OwnedIntents.jsc:13:3 `owned action Badge.go(to: into) only owner`
pub fn go(state: Badge, _to: State, _ctx: Ctx) -> Badge {
  state
}

/// OwnedIntents.jsc:14:3 `owned destroy Badge.drop() only owner`
pub fn drop(state: Badge, ctx: Ctx) -> List<Payout> {
  // OwnedIntents.jsc:14:43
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

/// OwnedIntents.jsc:15:3 `action admit(id: Bytes) admits Badge`
pub fn admit(state: State, _id: ByteArray, arriving: Badge, _ctx: Ctx) -> State {
  State { admin: state.admin, count: state.count + arriving.level }
}

/// OwnedIntents.jsc:16:3 `certify register(cert: TxCert) quorum params.council params.threshold`
pub fn register(_params: Config, _cert: j__ledger.TxCert) -> Bool {
  True
}

/// OwnedIntents.jsc:17:3 `vote choose(voter: Voter, action: GovernanceActionId, vote: Vote) quorum params.council params.threshold`
pub fn choose(_params: Config, _voter: governance.Voter, _action: governance.GovernanceActionId, _vote: governance.Vote) -> Bool {
  True
}

/// OwnedIntents.jsc:18:3 `propose guard(p: ProposalProcedure)`
pub fn guard(_params: Config, _p: j__ledger.ProposalProcedure) -> Bool {
  True
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__list__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) A List<Key> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: Data) -> Bool {
  list.all(builtin.un_list_data(v), fn(x) { check__key(x) })
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}
