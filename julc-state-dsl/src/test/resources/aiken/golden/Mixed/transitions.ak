//// GENERATED from Mixed.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Mixed's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use cardano/governance
use joust/context.{Ctx}
use joust/ledger as jledger
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/mixed/types.{Badge, Config, Oracle_State, Slot, State}

/// Mixed.jsc:15:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { admin: ctx.caller, count: 0 }
}

/// Mixed.jsc:16:3 `action quote() open`
pub fn quote(state: State, _params: Config, p: Oracle_State) -> State {
  expect or {
      check__oracle__state(p),
      fail @"#read:spend0.1",
    }
  let p__checked = dec__oracle__state(p, @"#read:spend0.1")
  expect j__seq(p__checked)
  State { admin: state.admin, count: p.price }
}

/// Mixed.jsc:17:3 `owned init Slot.claim()`
pub fn claim(ctx: Ctx) -> Slot {
  Slot { key: ctx.caller, count: 0 }
}

/// Mixed.jsc:18:3 `owned action Slot.bump() only key`
pub fn bump(state: Slot) -> Slot {
  let state__checked = dec__slot(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  Slot { key: state.key, count: state.count + 1 }
}

/// Mixed.jsc:19:3 `owned destroy Slot.leave() only key retire`
pub fn leave(state: Slot, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__slot(state, @"#state:spend4.1")
  expect j__seq(state__checked)
  // Mixed.jsc:19:48
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.key, j__amount1)
    }
  j__payouts2
}

/// Mixed.jsc:20:3 `owned init Badge.award()`
pub fn award(ctx: Ctx) -> Badge {
  Badge { owner: ctx.caller, level: 1 }
}

/// Mixed.jsc:21:3 `owned action Badge.go(to: into) only owner`
pub fn go(state: Badge, to: State, _ctx: Ctx) -> Badge {
  let state__checked = dec__badge(state, @"#state:spend3.1")
  expect j__seq(state__checked)
  let to__checked = dec__state(to, @"#state:spend3.3")
  expect j__seq(to__checked)
  Badge { owner: state.owner, level: state.level + to.count }
}

/// Mixed.jsc:22:3 `owned destroy Badge.drop() only owner`
pub fn drop(state: Badge, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__badge(state, @"#state:spend5.1")
  expect j__seq(state__checked)
  // Mixed.jsc:22:43
  let j__amount3 = ctx.balance
  expect or {
      j__amount3 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts4 = if j__amount3 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount3)
    }
  j__payouts4
}

/// Mixed.jsc:23:3 `action admit(id: Bytes) only admin admits Badge`
pub fn admit(state: State, _id: ByteArray, arriving: Badge, _ctx: Ctx) -> State {
  let arriving__checked = dec__badge(arriving, @"#state:spend1.4")
  expect j__seq(arriving__checked)
  State { admin: state.admin, count: state.count + arriving.level }
}

/// Mixed.jsc:26:3 `certify register(cert: TxCert) quorum params.council params.threshold`
pub fn register(_params: Config, _cert: jledger.TxCert) -> Bool {
  True
}

/// Mixed.jsc:27:3 `vote choose(voter: Voter, action: GovernanceActionId, vote: Vote) quorum params.council params.threshold`
pub fn choose(_params: Config, _voter: governance.Voter, _action: governance.GovernanceActionId, _vote: governance.Vote) -> Bool {
  True
}

/// Mixed.jsc:28:3 `propose guard(p: ProposalProcedure)`
pub fn guard(_params: Config, _p: governance.ProposalProcedure) -> Bool {
  True
}

/// Mixed.jsc:24:3 `invariant Slot.positive`
pub fn invariant__positive(state: Slot) -> Bool {
  state.count >= 0
}

/// Mixed.jsc:25:3 `invariant Badge.leveled`
pub fn invariant__leveled(state: Badge) -> Bool {
  state.level >= 1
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

/// (generated) A Oracle.State input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__oracle__state(v: Oracle_State) -> Bool {
  check__key(v.publisher)
}

/// (generated) Decodes a Oracle.State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__oracle__state(d: Data, k: String) -> Oracle_State {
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
    !builtin.null_list(f2),
    fail k,
  }
  let v2 = j__int(builtin.head_list(f2))
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    builtin.null_list(f3),
    fail k,
  }
  Oracle_State { publisher: v0, price: v1, updated_at: v2 }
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

/// (generated) Decodes a Slot checked input, failing with k on another shape (ADR-0018 D5).
fn dec__slot(d: Data, k: String) -> Slot {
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
  Slot { key: v0, count: v1 }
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

/// (generated) Decodes a State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__state(d: Data, k: String) -> State {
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
  State { admin: v0, count: v1 }
}
