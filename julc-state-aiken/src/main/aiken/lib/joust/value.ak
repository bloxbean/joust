//// `.jsc`'s `Value` (ADR-0018 D5, M2) with JOUST's meaning (ADR-0026 D4): the twins of julc-state-api's on-chain
//// `ValueAdapter` and `Assets`, which call the protocol-version-11 native Value builtins (CIP-153: insertCoin,
//// lookupCoin, unionValue, valueContains, scaleValue, valueData, unValueData). Aiken v1.1.23 has none of those builtins,
//// so this module implements them over the value's data, `Pairs<ByteArray, Pairs<ByteArray, Int>>`, with the pinned
//// semantics of JuLC's `NativeValueSemantics` (julc-core): entries in ledger order (unsigned bytewise, policies then
//// token names), no zero quantity, no empty token map, quantities in [-2^127, 2^127 - 1], keys of at most 32 bytes.
////
//// Each public function decodes its value arguments exactly where its JuLC twin calls `unValueData` (`checked`, which
//// fails on any value that builtin refuses: keys out of order or repeated, an empty token map, a zero quantity, a key
//// over 32 bytes, a quantity out of range), and reads raw data exactly where its twin does (`is_empty`, `same`,
//// `sendable`, `acceptable`, `depositable`, `to_wire`, `from_wire`), so it succeeds or fails on the same inputs, canonical
//// or not. A builtin's failure carries no message on-chain, so these failures carry none either.
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin
use cardano/assets

/// A multi-asset value as data: policy id -> token name -> quantity, lovelace under the empty policy and name. The
/// encoding of JuLC's `org.julclang.ledger.Value` (a Plutus map of maps).
pub type Value =
  Pairs<ByteArray, Pairs<ByteArray, Int>>

/// The largest quantity: 2^127 - 1.
const max_quantity = 170141183460469231731687303715884105727

/// The smallest quantity: -2^127.
const min_quantity = -170141183460469231731687303715884105728

// ------------------------------------------------------------------------------------------------ the builtins' model

/// A quantity in the 128-bit range, else a failure (`checkQuantityRange`).
fn in_range(q: Int) -> Int {
  if q > max_quantity || q < min_quantity {
    fail
  } else {
    q
  }
}

/// `UnValueData`: `v` itself when it is a canonical value, else a failure. Policies and token names strictly ascending
/// (so unique), token maps non-empty, keys at most 32 bytes, quantities non-zero and in range. Nothing is normalised.
pub fn checked(v: Value) -> Value {
  expect valid(v)
  v
}

/// Whether `v` is a canonical value (`UnValueData` succeeds); fails where that builtin fails. Callers write
/// `expect valid(v)`, a statement Aiken's optimizer keeps where it is written (a check bound to an unused name may be
/// dropped).
pub fn valid(v: Value) -> Bool {
  check_policies(v, #"", True)
}

fn check_policies(ps: Value, prev: ByteArray, first: Bool) -> Bool {
  when ps is {
    [] -> True
    [Pair(p, ts), ..rest] ->
      if builtin.length_of_bytearray(p) > 32 {
        fail
      } else if !first && !builtin.less_than_bytearray(prev, p) {
        fail
      } else {
        when ts is {
          [] -> fail
          _ -> check_tokens(ts, #"", True) && check_policies(rest, p, False)
        }
      }
  }
}

fn check_tokens(ts: Pairs<ByteArray, Int>, prev: ByteArray, first: Bool) -> Bool {
  when ts is {
    [] -> True
    [Pair(n, q), ..rest] ->
      if builtin.length_of_bytearray(n) > 32 {
        fail
      } else if !first && !builtin.less_than_bytearray(prev, n) {
        fail
      } else if q == 0 {
        fail
      } else {
        in_range(q) == q && check_tokens(rest, n, False)
      }
  }
}

/// `InsertCoin` on a canonical value, unchecked (`insert_coin` checks): the entry `(p, n)` set to `q`; a zero `q` removes
/// it and skips the key-length and
/// range checks.
fn insert_raw(p: ByteArray, n: ByteArray, q: Int, v: Value) -> Value {
  if q == 0 {
    remove_policy_token(v, p, n)
  } else if builtin.length_of_bytearray(p) > 32 || builtin.length_of_bytearray(
    n,
  ) > 32 {
    fail
  } else {
    put_policy(v, p, n, in_range(q))
  }
}

fn put_policy(ps: Value, p: ByteArray, n: ByteArray, q: Int) -> Value {
  when ps is {
    [] -> [Pair(p, [Pair(n, q)])]
    [Pair(h, ts), ..rest] ->
      if h == p {
        [Pair(h, put_token(ts, n, q)), ..rest]
      } else if builtin.less_than_bytearray(p, h) {
        [Pair(p, [Pair(n, q)]), ..ps]
      } else {
        [Pair(h, ts), ..put_policy(rest, p, n, q)]
      }
  }
}

fn put_token(
  ts: Pairs<ByteArray, Int>,
  n: ByteArray,
  q: Int,
) -> Pairs<ByteArray, Int> {
  when ts is {
    [] -> [Pair(n, q)]
    [Pair(h, x), ..rest] ->
      if h == n {
        [Pair(n, q), ..rest]
      } else if builtin.less_than_bytearray(n, h) {
        [Pair(n, q), ..ts]
      } else {
        [Pair(h, x), ..put_token(rest, n, q)]
      }
  }
}

fn remove_policy_token(ps: Value, p: ByteArray, n: ByteArray) -> Value {
  when ps is {
    [] -> []
    [Pair(h, ts), ..rest] ->
      if h == p {
        when remove_token(ts, n) is {
          [] -> rest
          left -> [Pair(h, left), ..rest]
        }
      } else {
        [Pair(h, ts), ..remove_policy_token(rest, p, n)]
      }
  }
}

fn remove_token(
  ts: Pairs<ByteArray, Int>,
  n: ByteArray,
) -> Pairs<ByteArray, Int> {
  when ts is {
    [] -> []
    [Pair(h, x), ..rest] ->
      if h == n {
        rest
      } else {
        [Pair(h, x), ..remove_token(rest, n)]
      }
  }
}

/// `LookupCoin` on a canonical value, unchecked (`lookup_coin` checks): the quantity of `(p, n)`, zero when absent.
/// Total.
fn lookup_raw(p: ByteArray, n: ByteArray, v: Value) -> Int {
  when v is {
    [] -> 0
    [Pair(h, ts), ..rest] ->
      if h == p {
        lookup_token(ts, n)
      } else {
        lookup_raw(p, n, rest)
      }
  }
}

fn lookup_token(ts: Pairs<ByteArray, Int>, n: ByteArray) -> Int {
  when ts is {
    [] -> 0
    [Pair(h, q), ..rest] ->
      if h == n {
        q
      } else {
        lookup_token(rest, n)
      }
  }
}

/// `UnionValue` on canonical values, unchecked (`union_value` checks): quantities added entry by entry; a zero sum
/// vanishes; a non-zero sum out of range
/// fails.
fn union_raw(a: Value, b: Value) -> Value {
  when a is {
    [] -> b
    [Pair(pa, ta), ..ra] ->
      when b is {
        [] -> a
        [Pair(pb, tb), ..rb] ->
          if pa == pb {
            when union_tokens(ta, tb) is {
              [] -> union_raw(ra, rb)
              ts -> [Pair(pa, ts), ..union_raw(ra, rb)]
            }
          } else if builtin.less_than_bytearray(pa, pb) {
            [Pair(pa, ta), ..union_raw(ra, b)]
          } else {
            [Pair(pb, tb), ..union_raw(a, rb)]
          }
      }
  }
}

fn union_tokens(
  a: Pairs<ByteArray, Int>,
  b: Pairs<ByteArray, Int>,
) -> Pairs<ByteArray, Int> {
  when a is {
    [] -> b
    [Pair(na, qa), ..ra] ->
      when b is {
        [] -> a
        [Pair(nb, qb), ..rb] ->
          if na == nb {
            let s = qa + qb
            if s == 0 {
              union_tokens(ra, rb)
            } else {
              [Pair(na, in_range(s)), ..union_tokens(ra, rb)]
            }
          } else if builtin.less_than_bytearray(na, nb) {
            [Pair(na, qa), ..union_tokens(ra, b)]
          } else {
            [Pair(nb, qb), ..union_tokens(a, rb)]
          }
      }
  }
}

/// `ScaleValue` on a canonical value, unchecked (`scale_value` checks): every quantity times `k`; `k == 0` is the empty
/// value before any check; a product
/// out of range fails.
fn scale_raw(k: Int, v: Value) -> Value {
  if k == 0 {
    []
  } else {
    scale_policies(k, v)
  }
}

fn scale_policies(k: Int, ps: Value) -> Value {
  when ps is {
    [] -> []
    [Pair(p, ts), ..rest] ->
      [Pair(p, scale_tokens(k, ts)), ..scale_policies(k, rest)]
  }
}

fn scale_tokens(k: Int, ts: Pairs<ByteArray, Int>) -> Pairs<ByteArray, Int> {
  when ts is {
    [] -> []
    [Pair(n, q), ..rest] -> [Pair(n, in_range(q * k)), ..scale_tokens(k, rest)]
  }
}

/// `ValueContains` on canonical values, unchecked (`value_contains` checks): whether `a` holds at least `b`, entry by
/// entry. Fails when either holds a
/// negative quantity (`a` checked first).
fn contains_raw(a: Value, b: Value) -> Bool {
  expect non_negative(a)
  expect non_negative(b)
  contains_policies(a, b)
}

fn non_negative(ps: Value) -> Bool {
  when ps is {
    [] -> True
    [Pair(_, ts), ..rest] ->
      if non_negative_tokens(ts) {
        non_negative(rest)
      } else {
        fail
      }
  }
}

fn non_negative_tokens(ts: Pairs<ByteArray, Int>) -> Bool {
  when ts is {
    [] -> True
    [Pair(_, q), ..rest] -> q >= 0 && non_negative_tokens(rest)
  }
}

fn contains_policies(a: Value, b: Value) -> Bool {
  when b is {
    [] -> True
    [Pair(p, ts), ..rest] ->
      contains_tokens(a, p, ts) && contains_policies(a, rest)
  }
}

fn contains_tokens(a: Value, p: ByteArray, ts: Pairs<ByteArray, Int>) -> Bool {
  when ts is {
    [] -> True
    [Pair(n, q), ..rest] ->
      lookup_raw(p, n, a) >= q && contains_tokens(a, p, rest)
  }
}

// ------------------------------------------------------------------------------------------------ the builtins, checked

// The native builtins take a decoded value (a `ValueConst`, which only `UnValueData` or a literal makes, so canonical);
// over data, each public twin below is the builtin applied to `UnValueData` of its value arguments: it fails on any
// value that builtin refuses (a zero quantity, an empty token map, keys out of order or repeated, a key over 32 bytes, a
// quantity out of range), then runs the unchecked walk (review r1 on #236, C6). Each argument is decoded once.

/// `InsertCoin(p, n, q, UnValueData(v))`.
pub fn insert_coin(p: ByteArray, n: ByteArray, q: Int, v: Value) -> Value {
  expect valid(v)
  insert_raw(p, n, q, v)
}

/// `LookupCoin(p, n, UnValueData(v))`.
pub fn lookup_coin(p: ByteArray, n: ByteArray, v: Value) -> Int {
  expect valid(v)
  lookup_raw(p, n, v)
}

/// `UnionValue(UnValueData(a), UnValueData(b))`.
pub fn union_value(a: Value, b: Value) -> Value {
  expect valid(a)
  expect valid(b)
  union_raw(a, b)
}

/// `ScaleValue(k, UnValueData(v))`.
pub fn scale_value(k: Int, v: Value) -> Value {
  expect valid(v)
  scale_raw(k, v)
}

/// `ValueContains(UnValueData(a), UnValueData(b))`.
pub fn value_contains(a: Value, b: Value) -> Bool {
  expect valid(a)
  expect valid(b)
  contains_raw(a, b)
}

// ------------------------------------------------------------------------------------------------ the builtins, unchecked

// For callers that already hold canonical values, the checked twins' `valid` walk is pure cost (a fold over
// `insert_coin` would repeat it at every step). These run the walk alone. They relax C6 deliberately (review r2 on
// #236): the precondition moves to the caller, and nothing here detects a non-canonical value.

/// `insert_coin` without the validity check.
///
/// Precondition: `v` is canonical, either a ledger value from the script context (the ledger's own, so canonical) or the
/// result of a checked function of this module that returns a canonical value (not `to_wire`, whose result is in wire
/// order). On such a value it equals `insert_coin`. On any other value the result is unspecified: never pass it a value
/// decoded from a datum, a redeemer, a memo or a parameter, a stored Value field not yet through `from_wire`, or a
/// `to_wire` result.
pub fn insert_coin_unchecked(
  p: ByteArray,
  n: ByteArray,
  q: Int,
  v: Value,
) -> Value {
  insert_raw(p, n, q, v)
}

/// `lookup_coin` without the validity check.
///
/// Precondition: as `insert_coin_unchecked`'s: `v` is a ledger value from the script context or a canonical result of
/// a checked function (not `to_wire`'s, and not a stored Value field before `from_wire`). On such a value it equals
/// `lookup_coin`. On any other value the result is unspecified.
pub fn lookup_coin_unchecked(p: ByteArray, n: ByteArray, v: Value) -> Int {
  lookup_raw(p, n, v)
}

/// `union_value` without the validity checks.
///
/// Precondition: as `insert_coin_unchecked`'s, for both: ledger values from the script context or canonical results of
/// checked functions (not `to_wire`'s, and not stored Value fields before `from_wire`). On such values it equals
/// `union_value`. On any other value the result is unspecified.
pub fn union_value_unchecked(a: Value, b: Value) -> Value {
  union_raw(a, b)
}

/// `value_contains` without the validity checks. The builtin's own sign checks stay: a negative quantity in either
/// operand fails (`a` checked first), as `ValueContains` fails on one.
///
/// Precondition: `a` and `b` are canonical (ledger values decoded with `from_ledger`, or results of checked functions).
/// On such values it equals `value_contains`. On any other value the result is unspecified.
pub fn value_contains_unchecked(a: Value, b: Value) -> Bool {
  contains_raw(a, b)
}

// ------------------------------------------------------------------------------------------------ ValueAdapter's twins

/// `Value.none()`. JuLC twin: `Assets.none()` (an empty map, no builtin).
pub fn none() -> Value {
  []
}

/// `Value.lovelace(q)`. JuLC twin: `insertCoin("", "", q, empty)`.
pub fn lovelace(q: Int) -> Value {
  insert_raw(#"", #"", q, [])
}

/// `Value.asset(policy, name, q)`. JuLC twin: `insertCoin(policy, name, q, empty)`.
pub fn asset(policy: ByteArray, name: ByteArray, q: Int) -> Value {
  insert_raw(policy, name, q, [])
}

/// `a + b`. JuLC twin: `unionValue(unValueData(a), unValueData(b))`.
pub fn add(a: Value, b: Value) -> Value {
  expect valid(a)
  expect valid(b)
  union_raw(a, b)
}

/// `a - b`. JuLC twin: `unionValue(unValueData(a), scaleValue(-1, unValueData(b)))`.
pub fn subtract(a: Value, b: Value) -> Value {
  expect valid(b)
  expect valid(a)
  union_raw(a, scale_raw(-1, b))
}

/// `std/value` `scale(k, v)`. JuLC twin: `scaleValue(k, unValueData(v))`.
pub fn scale(k: Int, v: Value) -> Value {
  expect valid(v)
  scale_raw(k, v)
}

/// `v.of(policy, name)`. JuLC twin: `lookupCoin(policy, name, unValueData(v))`.
pub fn quantity(v: Value, policy: ByteArray, name: ByteArray) -> Int {
  expect valid(v)
  lookup_raw(policy, name, v)
}

/// `v.lovelace`. JuLC twin: `lookupCoin("", "", unValueData(v))`.
pub fn lovelace_of(v: Value) -> Int {
  expect valid(v)
  lookup_raw(#"", #"", v)
}

/// `a.covers(b)`. JuLC twin: `valueContains(unValueData(a), unValueData(b))`.
pub fn covers(a: Value, b: Value) -> Bool {
  expect valid(a)
  expect valid(b)
  contains_raw(a, b)
}

/// `a == b` on values. JuLC twin: `equalsData(a, b)` (the data, as it is).
pub fn same(a: Value, b: Value) -> Bool {
  let da: Data = a
  let db: Data = b
  da == db
}

/// `std/value` `isEmpty(v)`. JuLC twin: `nullList(unMapData(v))` (no decoding).
pub fn is_empty(v: Value) -> Bool {
  when v is {
    [] -> True
    _ -> False
  }
}

/// `std/value` `withoutLovelace(v)`. JuLC twin: `insertCoin("", "", 0, unValueData(v))`.
pub fn without_lovelace(v: Value) -> Value {
  expect valid(v)
  insert_raw(#"", #"", 0, v)
}

/// The value as data. JuLC twin: `ValueAdapter.data(v)` (the identity on-chain).
pub fn data(v: Value) -> Data {
  let d: Data = v
  d
}

/// Reserved token kinds under a contract's policy: an instance (32 bytes), an owned object (29 bytes, `0x4F`…) or an
/// intent (29 bytes, `0x49`…) (ADR-0007 D3). JuLC twin: `ValueAdapter.reserved(n)`.
pub fn reserved(n: ByteArray) -> Bool {
  let len = builtin.length_of_bytearray(n)
  len == 32 || len == 29 && (
    builtin.index_bytearray(n, 0) == 79 || builtin.index_bytearray(n, 0) == 73
  )
}

/// Whether the own policy may mint `name`: at most 32 bytes, not a reserved kind. JuLC twin: `ValueAdapter.mintable`.
pub fn mintable(name: ByteArray) -> Bool {
  builtin.length_of_bytearray(name) <= 32 && !reserved(name)
}

/// `acc` with `q` more of `(policy, name)`. JuLC twin: `insertCoin(policy, name, lookupCoin(policy, name, a) + q, a)`
/// with `a = unValueData(acc)`.
pub fn mint_add(acc: Value, policy: ByteArray, name: ByteArray, q: Int) -> Value {
  expect valid(acc)
  insert_raw(policy, name, lookup_raw(policy, name, acc) + q, acc)
}

/// Whether `v` may be sent: no non-positive quantity, no reserved name under the own `policy`. JuLC twin:
/// `ValueAdapter.sendable` (a walk over the data, no decoding).
pub fn sendable(v: Value, policy: ByteArray) -> Bool {
  policies_ok(v, policy, False)
}

/// Whether `v` may be accepted: no lovelace, every quantity positive, no reserved name under the own `policy`. JuLC
/// twin: `ValueAdapter.acceptable`.
pub fn acceptable(v: Value, policy: ByteArray) -> Bool {
  policies_ok(v, policy, True)
}

fn policies_ok(ps: Value, policy: ByteArray, accepting: Bool) -> Bool {
  when ps is {
    [] -> True
    [Pair(p, ts), ..rest] -> {
      let own = p == policy
      let ada = builtin.length_of_bytearray(p) == 0
      !(accepting && ada) && tokens_ok(ts, own) && policies_ok(
        rest,
        policy,
        accepting,
      )
    }
  }
}

fn tokens_ok(ts: Pairs<ByteArray, Int>, own: Bool) -> Bool {
  when ts is {
    [] -> True
    [Pair(n, q), ..rest] ->
      q > 0 && !(own && reserved(n)) && tokens_ok(rest, own)
  }
}

/// `acceptable(asset(policy, name, q), own)` from its parts. JuLC twin: `ValueAdapter.acceptableAsset`.
pub fn acceptable_asset(
  policy: ByteArray,
  name: ByteArray,
  q: Int,
  own: ByteArray,
) -> Bool {
  q == 0 || q > 0 && builtin.length_of_bytearray(policy) != 0 && !(policy == own && reserved(
    name,
  ))
}

/// Whether `v` may be deposited: not empty, every quantity positive, no reserved name under any policy but lovelace's.
/// JuLC twin: `ValueAdapter.depositable`.
pub fn depositable(v: Value) -> Bool {
  when v is {
    [] -> False
    _ -> deposit_policies(v)
  }
}

fn deposit_policies(ps: Value) -> Bool {
  when ps is {
    [] -> True
    [Pair(p, ts), ..rest] ->
      deposit_tokens(ts, builtin.length_of_bytearray(p) == 0) && deposit_policies(
        rest,
      )
  }
}

fn deposit_tokens(ts: Pairs<ByteArray, Int>, ada: Bool) -> Bool {
  when ts is {
    [] -> True
    [Pair(n, q), ..rest] ->
      q > 0 && ( ada || !reserved(n) ) && deposit_tokens(rest, ada)
  }
}

// ------------------------------------------------------------------------------------------------ the wire form

/// A value as stored or sent (cardano-client-lib's canonical CBOR order: token names of a policy may come in any order)
/// as a canonical one. Fails (no message, as JuLC's fold) on policies not strictly ascending, an empty token map, a zero
/// quantity, a repeated token name of a policy, a key over 32 bytes, a quantity out of range. JuLC twin:
/// `ValueAdapter.fromWire` (on-chain: a fold that inserts every entry with insertCoin).
pub fn from_wire(v: Value) -> Value {
  wire_policies(v, #"", True, [])
}

fn wire_policies(ps: Value, prev: ByteArray, first: Bool, acc: Value) -> Value {
  when ps is {
    [] -> acc
    [Pair(p, ts), ..rest] ->
      if ( first || builtin.less_than_bytearray(prev, p) ) && ts != [] {
        wire_policies(rest, p, False, wire_tokens(ts, p, acc))
      } else {
        fail
      }
  }
}

fn wire_tokens(ts: Pairs<ByteArray, Int>, p: ByteArray, acc: Value) -> Value {
  when ts is {
    [] -> acc
    [Pair(n, q), ..rest] ->
      if q != 0 && lookup_raw(p, n, acc) == 0 {
        wire_tokens(rest, p, insert_raw(p, n, q, acc))
      } else {
        fail
      }
  }
}

/// A canonical value in its wire form: each policy's token names by length, then bytewise (policies keep their order).
/// JuLC twin: `ValueAdapter.toWire` (an insertion sort over the data).
pub fn to_wire(v: Value) -> Value {
  when v is {
    [] -> []
    [Pair(p, ts), ..rest] -> [Pair(p, sort_tokens(ts)), ..to_wire(rest)]
  }
}

fn sort_tokens(ts: Pairs<ByteArray, Int>) -> Pairs<ByteArray, Int> {
  when ts is {
    [] -> []
    [t, ..rest] -> insert_token(t, sort_tokens(rest))
  }
}

fn insert_token(
  t: Pair<ByteArray, Int>,
  sorted: Pairs<ByteArray, Int>,
) -> Pairs<ByteArray, Int> {
  when sorted is {
    [] -> [t]
    [h, ..rest] -> {
      let Pair(tn, _) = t
      let Pair(hn, _) = h
      if wire_before(tn, hn) {
        [t, ..sorted]
      } else {
        [h, ..insert_token(t, rest)]
      }
    }
  }
}

fn wire_before(a: ByteArray, b: ByteArray) -> Bool {
  let la = builtin.length_of_bytearray(a)
  let lb = builtin.length_of_bytearray(b)
  la < lb || la == lb && builtin.less_than_bytearray(a, b)
}

/// A value decoded from data (a memo's): every policy lovelace's (empty) or 28 bytes, then `from_wire`. JuLC twin:
/// `ValueAdapter.fromData`.
pub fn from_data(d: Data) -> Value {
  let ps = builtin.un_map_data(d)
  if ledger_policies(ps) {
    expect v: Value = d
    from_wire(v)
  } else {
    fail
  }
}

fn ledger_policies(ps: Pairs<Data, Data>) -> Bool {
  when ps is {
    [] -> True
    [Pair(p, _), ..rest] -> {
      let n = builtin.length_of_bytearray(builtin.un_b_data(p))
      ( n == 0 || n == 28 ) && ledger_policies(rest)
    }
  }
}

/// The stdlib's `Value` (a transaction's, the ledger's canonical one) as this module's, checked as `UnValueData`
/// checks (fails on a value it refuses). For the validator.
pub fn from_ledger(v: assets.Value) -> Value {
  let d: Data = v
  expect r: Value = d
  // The cast checks the shape only: a value made with the stdlib's functions may hold a quantity out of the 128-bit
  // range, a zero or an empty token map (review r1 on #236, C6), which UnValueData refuses.
  expect valid(r)
  r
}

// ------------------------------------------------------------------------------------------------ tests

const p1 = #"01010101010101010101010101010101010101010101010101010101"

const p2 = #"a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0"

test lovelace_and_assets_build_canonical_values() {
  and {
    lovelace(0) == [],
    lovelace(5) == [Pair(#"", [Pair(#"", 5)])],
    add(asset(p2, #"01", 1), asset(p1, #"02", 2)) == [
      Pair(p1, [Pair(#"02", 2)]), Pair(p2, [Pair(#"01", 1)]),
    ],
    add(asset(p1, #"01", 1), asset(p1, #"00ff", 2)) == [
      Pair(p1, [Pair(#"00ff", 2), Pair(#"01", 1)]),
    ],
  }
}

test zero_sums_vanish() {
  let v = add(lovelace(3), asset(p1, #"01", 4))
  subtract(v, v) == [] && is_empty(subtract(v, v)) && without_lovelace(v) == asset(
    p1,
    #"01",
    4,
  )
}

test quantities_and_covers() {
  let v = add(lovelace(3), asset(p1, #"01", 4))
  and {
    quantity(v, p1, #"01") == 4,
    quantity(v, p2, #"01") == 0,
    lovelace_of(v) == 3,
    covers(v, asset(p1, #"01", 4)),
    !covers(v, asset(p1, #"01", 5)),
    scale(0, v) == [],
    scale(2, v) == add(v, v),
  }
}

test a_sum_out_of_range_fails() fail {
  add(lovelace(170141183460469231731687303715884105727), lovelace(1)) == [] || True
}

test covers_fails_on_a_negative_quantity() fail {
  covers(lovelace(1), lovelace(-1)) || True
}

test a_value_out_of_order_fails_decoding() fail {
  quantity([Pair(p2, [Pair(#"01", 1)]), Pair(p1, [Pair(#"01", 1)])], p1, #"01") == 0 || True
}

test a_zero_quantity_fails_decoding() fail {
  lovelace_of([Pair(#"", [Pair(#"", 0)])]) == 0 || True
}

test scale_by_zero_still_decodes() fail {
  scale(0, [Pair(p1, [])]) == [] || True
}

test a_long_token_name_fails() fail {
  asset(
    p1,
    #"000000000000000000000000000000000000000000000000000000000000000000",
    1,
  ) == [] || True
}

// ADR-0026 D10 (#245): what makes mintable's length conjunct masked on every #mint path: mint_add refuses a name over
// 32 bytes at once (insert_raw's key-length check, run for every non-zero quantity), as JuLC's insertCoin does.
test mint_add_refuses_a_name_over_32_bytes() fail {
  mint_add(
    [],
    p1,
    #"000000000000000000000000000000000000000000000000000000000000000000",
    1,
  ) == [] || True
}

test wire_order_round_trips() {
  let ledger = add(asset(p1, #"01", 1), asset(p1, #"00ff", 2))
  let wire = [Pair(p1, [Pair(#"01", 1), Pair(#"00ff", 2)])]
  to_wire(ledger) == wire && from_wire(wire) == ledger
}

test from_wire_refuses_a_repeated_name() fail {
  from_wire([Pair(p1, [Pair(#"01", 1), Pair(#"01", 2)])]) == [] || True
}

test from_data_refuses_a_short_policy() fail {
  let d: Data = [Pair(#"01", [Pair(#"01", 1)])]
  from_data(d) == [] || True
}

test effects_checks() {
  let own = p1
  and {
    sendable(asset(p2, #"01", 1), own),
    !sendable(
      asset(
        own,
        #"4f11111111111111111111111111111111111111111111111111111111",
        1,
      ),
      own,
    ),
    !sendable(lovelace(-1), own),
    acceptable(asset(p2, #"01", 1), own),
    !acceptable(lovelace(1), own),
    acceptable_asset(p2, #"01", 0, own),
    !acceptable_asset(#"", #"", 1, own),
    mintable(#"01"),
    !mintable(#"4911111111111111111111111111111111111111111111111111111111"),
    depositable(lovelace(1)),
    !depositable(none()),
    mint_add(asset(own, #"01", 2), own, #"01", -2) == [],
  }
}

// Review r1 on #236 (C6): the builtin twins decode their data as UnValueData does, so a zero quantity, an empty token map
// or a quantity out of range fails, as the native builtin applied to UnValueData fails.
test union_value_refuses_a_zero_quantity() fail {
  union_value([], [Pair(p1, [Pair(#"aa", 0)])]) == [] || True
}

test scale_value_refuses_a_zero_quantity() fail {
  scale_value(1, [Pair(p1, [Pair(#"aa", 0)])]) == [] || True
}

test insert_coin_refuses_an_empty_token_map() fail {
  insert_coin(p1, #"01", 1, [Pair(p2, [])]) == [] || True
}

test from_ledger_refuses_a_quantity_out_of_range() fail {
  from_ledger(
    assets.from_asset(p1, #"01", 170141183460469231731687303715884105728),
  ) == [] || True
}

test from_ledger_keeps_a_canonical_value() {
  from_ledger(assets.from_asset(p1, #"01", 5)) == [Pair(p1, [Pair(#"01", 5)])]
}

// Issue #237: on-chain JuLC (julc-state-api's on-chain Assets, InsertCoin("", "", 0, v)) removes only the lovelace entry
// of the empty policy, so a value with another token name under the empty policy (memo data only: no ledger value has
// one) keeps it; the JVM adapter and the interpreter remove the whole empty policy. This twin follows on-chain JuLC, the
// validator whose verdict the Aiken validator must equal (review r1 on #236, C2).
test without_lovelace_keeps_another_name_under_the_empty_policy() {
  without_lovelace([Pair(#"", [Pair(#"", 7), Pair(#"01", 1)])]) == [
    Pair(#"", [Pair(#"01", 1)]),
  ]
}
