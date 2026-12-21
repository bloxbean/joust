//// `.jsc`'s inline `Map<K, V>` (ADR-0018 D5, D7) as JuLC lowers it: a `JulcMap` is an association list of
//// `Pair(key, value)` (Plutus map data, keys byte strings), not Aiken's sorted `Dict`. Reads are the list's: `get` and
//// `has` take the first entry of an equal key, `delete` drops every entry of an equal key, `size` counts entries.
//// `set` rebuilds the map in canonical key order (`before`: a shorter key first, then bytewise, the order
//// cardano-client-lib writes map keys in), replacing an entry of an equal key, exactly as the Java lowering's generated
//// `mapSet`/`mapIns`/`mapOf` helpers do.
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin

/// `SortedMaps.before(a, b)`: `a` sorts before `b` in canonical key order (shorter first, then bytewise).
pub fn before(a: ByteArray, b: ByteArray) -> Bool {
  let la = builtin.length_of_bytearray(a)
  let lb = builtin.length_of_bytearray(b)
  la < lb || la == lb && builtin.less_than_bytearray(a, b)
}

/// `m.get(k)`: the value of the first entry whose key is `k`. JuLC twin: `JulcMap.lookup`.
pub fn get(m: Pairs<ByteArray, v>, k: ByteArray) -> Option<v> {
  when m is {
    [] -> None
    [Pair(h, x), ..rest] ->
      if h == k {
        Some(x)
      } else {
        get(rest, k)
      }
  }
}

/// `m.has(k)`. JuLC twin: `JulcMap.containsKey`.
pub fn has(m: Pairs<ByteArray, v>, k: ByteArray) -> Bool {
  when m is {
    [] -> False
    [Pair(h, _), ..rest] -> h == k || has(rest, k)
  }
}

/// `m.delete(k)`: every entry whose key is `k` dropped. JuLC twin: `JulcMap.delete`.
pub fn delete(m: Pairs<ByteArray, v>, k: ByteArray) -> Pairs<ByteArray, v> {
  when m is {
    [] -> []
    [Pair(h, x), ..rest] ->
      if h == k {
        delete(rest, k)
      } else {
        [Pair(h, x), ..delete(rest, k)]
      }
  }
}

/// `m.size`: the number of entries. JuLC twin: `JulcMap.size`.
pub fn size(m: Pairs<ByteArray, v>) -> Int {
  when m is {
    [] -> 0
    [_, ..rest] -> 1 + size(rest)
  }
}

/// `m.isEmpty`. JuLC twin: `JulcMap.isEmpty`.
pub fn is_empty(m: Pairs<ByteArray, v>) -> Bool {
  when m is {
    [] -> True
    _ -> False
  }
}

/// `m.keys`, in the entries' order. JuLC twin: `JulcMap.keys`.
pub fn keys(m: Pairs<ByteArray, v>) -> List<ByteArray> {
  when m is {
    [] -> []
    [Pair(k, _), ..rest] -> [k, ..keys(rest)]
  }
}

/// `m.values`, in the entries' order. JuLC twin: `JulcMap.values`.
pub fn values(m: Pairs<ByteArray, v>) -> List<v> {
  when m is {
    [] -> []
    [Pair(_, x), ..rest] -> [x, ..values(rest)]
  }
}

/// `m.set(k, v)`: fails when `k` has more than 64 bytes; else the map rebuilt in canonical order from its keys and
/// values with `k` set. JuLC twin: the generated `mapSet__V(m, k, v)` (`mapIns__V(m.keys(), m.values(), k, v)`).
pub fn set(m: Pairs<ByteArray, v>, k: ByteArray, x: v) -> Pairs<ByteArray, v> {
  if builtin.length_of_bytearray(k) <= 64 {
    ins(keys(m), values(m), k, x)
  } else {
    fail @"Map.set: a key has at most 64 bytes"
  }
}

/// The generated `mapIns__V(ks, vs, k, v)`.
fn ins(
  ks: List<ByteArray>,
  vs: List<v>,
  k: ByteArray,
  x: v,
) -> Pairs<ByteArray, v> {
  when ks is {
    [] -> [Pair(k, x)]
    [h, ..kt] -> {
      expect [hv, ..vt] = vs
      if h == k {
        [Pair(k, x), ..of(kt, vt)]
      } else if before(k, h) {
        [Pair(k, x), ..of(ks, vs)]
      } else {
        [Pair(h, hv), ..ins(kt, vt, k, x)]
      }
    }
  }
}

/// The generated `mapOf__V(ks, vs)`: the entries zipped back, in order (each `insert` prepends onto the rest).
fn of(ks: List<ByteArray>, vs: List<v>) -> Pairs<ByteArray, v> {
  when ks is {
    [] -> []
    [k, ..kt] -> {
      expect [x, ..vt] = vs
      [Pair(k, x), ..of(kt, vt)]
    }
  }
}

/// The checked-input rule of a map's keys: strictly ascending in canonical order (so unique), each `key_ok`. JuLC twin:
/// the generated `mapKeys__K` / `mapKeysFrom__K` (`key_ok` is `length == 28` for Key and Hash keys, else `length <= 64`).
pub fn keys_ok(m: Pairs<ByteArray, v>, key_ok: fn(ByteArray) -> Bool) -> Bool {
  when m is {
    [] -> True
    [Pair(k, _), ..rest] -> key_ok(k) && keys_from(k, rest, key_ok)
  }
}

/// `keys_ok` on the map as data (review r7 on #238, C19): a params value or a read state reaches a check as data nothing
/// decoded, and JuLC's `mapKeys__K(v.keys())` decodes each key as bytes when it reaches it (a key that is not bytes fails
/// there, and not before a key that is already refused). JuLC twin: the generated `mapKeys__K` / `mapKeysFrom__K`.
pub fn keys_ok_data(m: Data, key_ok: fn(ByteArray) -> Bool) -> Bool {
  when builtin.un_map_data(m) is {
    [] -> True
    [p, ..rest] -> {
      let k = builtin.un_b_data(builtin.fst_pair(p))
      key_ok(k) && keys_data_from(k, rest, key_ok)
    }
  }
}

fn keys_data_from(
  prev: ByteArray,
  m: Pairs<Data, Data>,
  key_ok: fn(ByteArray) -> Bool,
) -> Bool {
  when m is {
    [] -> True
    [p, ..rest] -> {
      let k = builtin.un_b_data(builtin.fst_pair(p))
      key_ok(k) && before(prev, k) && keys_data_from(k, rest, key_ok)
    }
  }
}

fn keys_from(
  prev: ByteArray,
  m: Pairs<ByteArray, v>,
  key_ok: fn(ByteArray) -> Bool,
) -> Bool {
  when m is {
    [] -> True
    [Pair(k, _), ..rest] ->
      key_ok(k) && before(prev, k) && keys_from(k, rest, key_ok)
  }
}

// ------------------------------------------------------------------------------------------------ tests

test set_keeps_canonical_order() {
  let m = set(set(set([], #"02", 2), #"0100", 3), #"01", 1)
  m == [Pair(#"01", 1), Pair(#"02", 2), Pair(#"0100", 3)] && set(m, #"02", 9) == [
    Pair(#"01", 1), Pair(#"02", 9), Pair(#"0100", 3),
  ]
}

test reads_are_the_lists() {
  let m = [Pair(#"01", 1), Pair(#"02", 2), Pair(#"01", 3)]
  and {
    get(m, #"01") == Some(1),
    get(m, #"03") == None,
    has(m, #"02"),
    !has(m, #"03"),
    delete(m, #"01") == [Pair(#"02", 2)],
    size(m) == 3,
    keys(m) == [#"01", #"02", #"01"],
    values(m) == [1, 2, 3],
    !is_empty(m),
    is_empty([]),
  }
}

test keys_ok_needs_strictly_ascending_keys() {
  let any = fn(k) { k == k }
  keys_ok([Pair(#"01", 1), Pair(#"0100", 2)], any) && !keys_ok(
    [Pair(#"0100", 1), Pair(#"01", 2)],
    any,
  ) && !keys_ok([Pair(#"01", 1), Pair(#"01", 2)], any)
}

// ADR-0026 D10 (#226 F21) boundary vector: keys_ok checks the first key too (keys_from checks the rest). Its one generated
// caller, a read state's check, is followed by the decoder, which refuses such a key with the same refusal key.
test keys_ok_checks_the_first_key() {
  let is_key = fn(k) { builtin.length_of_bytearray(k) == 28 }
  !keys_ok([Pair(#"01", 1)], is_key) && !keys_ok(
    [
      Pair(#"01", 1),
      Pair(#"00000000000000000000000000000000000000000000000000000000", 2),
    ],
    is_key,
  )
}

test a_key_over_64_bytes_fails() fail {
  set(
    [],
    #"0000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000",
    1,
  ) == [] || True
}

test keys_ok_data_reads_keys_one_by_one() {
  let any = fn(_k) { True }
  let short = fn(k) { builtin.length_of_bytearray(k) <= 1 }
  let m = builtin.map_data(
    [
      Pair(builtin.b_data(#"01"), builtin.i_data(1)),
      Pair(builtin.b_data(#"0100"), builtin.i_data(2)),
    ],
  )
  // A key refused before a key that is not bytes: False, the second never decoded (JuLC's mapKeys__K).
  let refused_first = builtin.map_data(
    [
      Pair(builtin.b_data(#"0100"), builtin.i_data(1)),
      Pair(builtin.i_data(5), builtin.i_data(2)),
    ],
  )
  keys_ok_data(m, any) && !keys_ok_data(m, short) && !keys_ok_data(
    refused_first,
    short,
  ) && keys_ok_data(builtin.map_data([]), short)
}

test keys_ok_data_decodes_a_key_it_reaches() fail {
  let m = builtin.map_data([Pair(builtin.i_data(5), builtin.i_data(1))])
  keys_ok_data(m, fn(_k) { True }) || True
}

test keys_ok_data_needs_a_map() fail {
  keys_ok_data(builtin.list_data([]), fn(_k) { True }) || True
}
