//// GENERATED from Shelf.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Shelf's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use joust/bigmap as j__bigmap
use joust/bytes
use joust/context.{Ctx}
use joust/list as jlist
use joust/map as jmap
use joust/math
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/shelf/types.{Disc, Item, State}

/// Shelf.jsc:17:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { owner: ctx.caller, items: j__empty__map__bytes__item(), notes: j__bigmap.empty(), last: None }
}

/// Shelf.jsc:22:3 `action put(id: Bytes, item: Item) only owner`
pub fn put(state: State, id: ByteArray, item: Item) -> State {
  // Shelf.jsc:23:5
  expect or {
      bytes.length(item.title) > 0,
      fail @"a title",
    }
  let j__v1 = jmap.set(state.items, id, item)
  expect j__seq(j__v1)
  State { owner: state.owner, items: j__v1, notes: state.notes, last: Some(item.kind) }
}

/// Shelf.jsc:27:3 `action remove(id: Bytes) only owner`
pub fn remove(state: State, id: ByteArray) -> State {
  when jmap.get(state.items, id) is {
    Some(it) -> State { owner: state.owner, items: jmap.delete(state.items, id), notes: state.notes, last: Some(it.kind) }
    None -> state
  }
}

/// Shelf.jsc:35:3 `action note(k: Bytes, v: Bytes) open`
pub fn note(state: State, k: ByteArray, v: ByteArray) -> State {
  // Shelf.jsc:36:5
  let j__v2 = j__bigmap.get_option(state.notes, k)
  expect j__seq(j__v2)
  let prior = when j__v2 is {
    Some(j__some3) -> j__some3
    None -> #""
  }
  let j__v4 = j__bigmap.put_key(state.notes, k, bytes.concat(prior, v))
  expect j__seq(j__v4)
  State { owner: state.owner, items: state.items, notes: j__v4, last: state.last }
}

/// Shelf.jsc:40:3 `action forget(k: Bytes) only owner`
pub fn forget(state: State, k: ByteArray) -> State {
  // Shelf.jsc:41:5
  let j__v5 = j__bigmap.contains(state.notes, k)
  expect j__seq(j__v5)
  expect or {
      j__v5,
      fail @"no such note",
    }
  let j__v6 = j__bigmap.remove_key(state.notes, k)
  expect j__seq(j__v6)
  State { owner: state.owner, items: state.items, notes: j__v6, last: state.last }
}

/// Shelf.jsc:45:3 `view minutes(): Int`
pub fn minutes(state: State) -> Int {
  list.foldl(state.items, 0, fn(j__entry7, acc) {
    let Pair(_id, it) = j__entry7
    acc + (when it.kind is {
      Disc { minutes: u_6d696e75746573 } -> u_6d696e75746573
      _ -> 0
    })
  })
}

/// Shelf.jsc:50:3 `view titles(n: Int): List<Bytes>`
pub fn titles(state: State, n: Int) -> List<ByteArray> {
  let j__v8 = jlist.drop(list.map(jmap.values(state.items), fn(it) { it.title }), n)
  expect j__seq(j__v8)
  jlist.take(j__v8, 2)
}

/// Shelf.jsc:52:3 `view lastTag(id: Bytes): Option<Bytes>`
pub fn last_tag(state: State, id: ByteArray) -> Option<ByteArray> {
  when jmap.get(state.items, id) is {
    Some(it) -> jlist.last(it.tags)
    None -> None
  }
}

/// Shelf.jsc:57:3 `view position(id: Bytes): Option<Int>`
pub fn position(state: State, id: ByteArray) -> Option<Int> {
  jlist.index_of(jmap.keys(state.items), id)
}

/// Shelf.jsc:59:3 `view squares(n: Int): Int`
pub fn squares(_state: State, n: Int) -> Int {
  jlist.range_fold(0, n, 0, fn(acc, i) { acc + (i * i) })
}

/// Shelf.jsc:61:3 `view evens(n: Int): List<Int>`
pub fn evens(_state: State, n: Int) -> List<Int> {
  jlist.range_filter(0, n, fn(i) { math.rem(i, 2) == 0 })
}

/// Shelf.jsc:63:3 `view noteOf(k: Bytes): Option<Bytes>`
pub fn note_of(state: State, k: ByteArray) -> Option<ByteArray> {
  j__bigmap.get_option(state.notes, k)
}

/// Shelf.jsc:65:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Shelf.jsc:66:5
  expect or {
      j__bigmap.is_empty(state.notes),
      fail @"notes remain",
    }
  // Shelf.jsc:67:5
  let j__amount11 = ctx.balance
  expect or {
      j__amount11 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts12 = if j__amount11 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount11)
    }
  j__payouts12
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) An empty Map<Bytes, Item>, typed as a map (as data: map data, ADR-0018 D5).
fn j__empty__map__bytes__item() -> Pairs<ByteArray, Item> {
  []
}
