//// GENERATED from MapVotes.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// MapVotes's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use cardano/governance
use joust/bigmap as j__bigmap
use joust/context.{Ctx}
use joust/ledger as j__ledger
use org/julclang/state/examples/dsl/map_votes/types.{Config, State}

/// MapVotes.jsc:11:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { admin: ctx.caller, book: j__bigmap.empty() }
}

/// MapVotes.jsc:15:3 `action note(v: Int)`
pub fn note(state: State, v: Int, ctx: Ctx) -> State {
  // MapVotes.jsc:16:5
  expect or {
      v > 0,
      fail @"note a positive value",
    }
  let j__v1 = j__bigmap.set_int(state.book, ctx.caller, v)
  expect j__seq(j__v1)
  State { admin: state.admin, book: j__v1 }
}

/// MapVotes.jsc:20:3 `certify register(cert: TxCert) quorum params.council params.quorum`
pub fn register(_params: Config, _cert: j__ledger.TxCert) -> Bool {
  True
}

/// MapVotes.jsc:22:3 `vote decide(voter: Voter, action: GovernanceActionId, choice: Vote) quorum params.council params.quorum`
pub fn decide(_params: Config, _voter: governance.Voter, _action: governance.GovernanceActionId, _choice: governance.Vote) -> Bool {
  True
}

/// MapVotes.jsc:24:3 `propose guard(p: ProposalProcedure)`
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
