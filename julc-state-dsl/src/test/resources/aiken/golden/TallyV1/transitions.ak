//// GENERATED from TallyV1.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// TallyV1's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/context.{Ctx}
use joust/map as jmap
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/tally_v1/types.{Plain, State, Weighted}

/// TallyV1.jsc:13:3 `init(voters: List<Key>, needed: Int) payable`
pub fn init(voters: List<ByteArray>, needed: Int, ctx: Ctx) -> State {
  expect or {
      check__list__key(voters),
      fail @"#input:mint0.1",
    }
  State { admin: ctx.caller, successor: #"", voters: voters, needed: needed, tags: j__empty__map__bytes__int(), note: None, live: True, mode: Plain }
}

/// TallyV1.jsc:17:3 `action weigh(factor: Int) only admin`
pub fn weigh(state: State, factor: Int) -> State {
  State { admin: state.admin, successor: state.successor, voters: state.voters, needed: state.needed, tags: state.tags, note: state.note, live: False, mode: Weighted { factor: factor } }
}

/// TallyV1.jsc:21:3 `action tag(name: Bytes, n: Int) only admin`
pub fn tag(state: State, name: ByteArray, n: Int) -> State {
  let j__v1 = jmap.set(state.tags, name, n)
  expect j__seq(j__v1)
  State { admin: state.admin, successor: state.successor, voters: state.voters, needed: state.needed, tags: j__v1, note: Some(name), live: state.live, mode: state.mode }
}

/// TallyV1.jsc:26:3 `action setSuccessor(next: Bytes) only admin`
pub fn set_successor(state: State, next: ByteArray) -> State {
  // TallyV1.jsc:27:5
  expect or {
      state.successor == #"",
      fail @"the successor is set once",
    }
  State { admin: state.admin, successor: next, voters: state.voters, needed: state.needed, tags: state.tags, note: state.note, live: state.live, mode: state.mode }
}

/// TallyV1.jsc:31:3 `destroy move() quorum voters needed migrates successor`
pub fn move(_state: State, _ctx: Ctx) -> List<Payout> {
  []
}

/// TallyV1.jsc:33:3 `invariant reachable`
pub fn invariant__reachable(state: State) -> Bool {
  (state.needed > 0) && (state.needed <= list.length(state.voters))
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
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

/// (generated) An empty Map<Bytes, Int>, typed as a map (as data: map data, ADR-0018 D5).
fn j__empty__map__bytes__int() -> Pairs<ByteArray, Int> {
  []
}
