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
use joust/ledger as jledger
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
  let state__checked = dec__badge(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  state
}

/// OwnedIntents.jsc:14:3 `owned destroy Badge.drop() only owner`
pub fn drop(state: Badge, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__badge(state, @"#state:spend3.1")
  expect j__seq(state__checked)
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
  let arriving__checked = dec__badge(arriving, @"#state:spend1.4")
  expect j__seq(arriving__checked)
  State { admin: state.admin, count: state.count + arriving.level }
}

/// OwnedIntents.jsc:16:3 `certify register(cert: TxCert) quorum params.council params.threshold`
pub fn register(_params: Config, _cert: jledger.TxCert) -> Bool {
  True
}

/// OwnedIntents.jsc:17:3 `vote choose(voter: Voter, action: GovernanceActionId, vote: Vote) quorum params.council params.threshold`
pub fn choose(_params: Config, _voter: governance.Voter, _action: governance.GovernanceActionId, _vote: governance.Vote) -> Bool {
  True
}

/// OwnedIntents.jsc:18:3 `propose guard(p: ProposalProcedure)`
pub fn guard(_params: Config, _p: governance.ProposalProcedure) -> Bool {
  True
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Config) -> Bool {
  check__list__key(v.council)
}

/// (generated) A List<Key> input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: List<ByteArray>) -> Bool {
  list.all(v, fn(x) { check__key(x) })
}

/// (generated) A Key input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
}

/// (generated) Decodes a Badge checked input, failing with k on another shape (ADR-0018 D5).
fn dec__badge(d: Data, k: String) -> Badge {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = dec__key(builtin.head_list(fs), k)
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = j__int(builtin.head_list(f1))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    builtin.null_list(f2),
    fail k,
  }
  Badge { owner: v0, level: v1 }
}

/// (generated) Decodes a Key checked input, failing with k on another shape (ADR-0018 D5).
fn dec__key(d: Data, k: String) -> ByteArray {
  let b = builtin.un_b_data(d)
  expect or {
    builtin.length_of_bytearray(b) == 28,
    fail k,
  }
  b
}

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}
