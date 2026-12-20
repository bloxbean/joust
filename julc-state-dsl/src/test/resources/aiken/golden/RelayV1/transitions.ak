//// GENERATED from RelayV1.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// RelayV1's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use cardano/governance
use joust/context.{Ctx}
use joust/ledger as j__ledger
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/relay_v1/types.{Config, Oracle_State, State}

/// RelayV1.jsc:12:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { admin: ctx.caller, successor: #"", count: 0 }
}

/// RelayV1.jsc:16:3 `action tick() batched`
pub fn tick(state: State, _ctx: Ctx) -> State {
  State { admin: state.admin, successor: state.successor, count: state.count + 1 }
}

/// RelayV1.jsc:20:3 `action quote() open`
pub fn quote(state: State, _params: Config, p: Oracle_State) -> State {
  expect or {
      check__oracle__state(p),
      fail @"#read:spend1.1",
    }
  let p__checked = dec__oracle__state(p, @"#read:spend1.1")
  expect j__seq(p__checked)
  State { admin: state.admin, successor: state.successor, count: p.price }
}

/// RelayV1.jsc:24:3 `action setSuccessor(next: Bytes) only admin`
pub fn set_successor(state: State, next: ByteArray) -> State {
  // RelayV1.jsc:25:5
  expect or {
      state.successor == #"",
      fail @"the successor is set once",
    }
  State { admin: state.admin, successor: next, count: state.count }
}

/// RelayV1.jsc:29:3 `destroy upgrade() only admin migrates successor`
pub fn upgrade(_state: State, _ctx: Ctx) -> List<Payout> {
  []
}

/// RelayV1.jsc:31:3 `vote decide(voter: Voter, action: GovernanceActionId, choice: Vote) quorum params.council params.quorum`
pub fn decide(_params: Config, _voter: governance.Voter, _action: governance.GovernanceActionId, _choice: governance.Vote) -> Bool {
  True
}

/// RelayV1.jsc:33:3 `propose guard(p: ProposalProcedure)`
pub fn guard(_params: Config, _p: j__ledger.ProposalProcedure) -> Bool {
  True
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__list__key(builtin.head_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))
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

/// (generated) A Oracle.State input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__oracle__state(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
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
