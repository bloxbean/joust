//// Test probes: the support library's `joust/value`, `joust/map`, `joust/address` and `joust/bits` behind Data
//// arguments and results, so that `aiken export` can export them and the tests can hand them any data (well formed or
//// not) and compare the outcome with JuLC's builtins.

use aiken/builtin
use cardano/address.{Address, Credential, Script, VerificationKey}
use joust/address as addr
use joust/map
use joust/value.{Value}

fn v(d: Data) -> Value {
  expect x: Value = d
  x
}

fn out(x: Value) -> Data {
  let d: Data = x
  d
}

pub fn checked(a: Data) -> Data {
  out(value.checked(v(a)))
}

pub fn lovelace(q: Int) -> Data {
  out(value.lovelace(q))
}

pub fn asset(p: ByteArray, n: ByteArray, q: Int) -> Data {
  out(value.asset(p, n, q))
}

pub fn add(a: Data, b: Data) -> Data {
  out(value.add(v(a), v(b)))
}

pub fn subtract(a: Data, b: Data) -> Data {
  out(value.subtract(v(a), v(b)))
}

pub fn scale(k: Int, a: Data) -> Data {
  out(value.scale(k, v(a)))
}

pub fn quantity(a: Data, p: ByteArray, n: ByteArray) -> Int {
  value.quantity(v(a), p, n)
}

pub fn lovelace_of(a: Data) -> Int {
  value.lovelace_of(v(a))
}

pub fn covers(a: Data, b: Data) -> Bool {
  value.covers(v(a), v(b))
}

pub fn same(a: Data, b: Data) -> Bool {
  value.same(v(a), v(b))
}

pub fn is_empty(a: Data) -> Bool {
  value.is_empty(v(a))
}

pub fn without_lovelace(a: Data) -> Data {
  out(value.without_lovelace(v(a)))
}

pub fn mint_add(a: Data, p: ByteArray, n: ByteArray, q: Int) -> Data {
  out(value.mint_add(v(a), p, n, q))
}

pub fn sendable(a: Data, p: ByteArray) -> Bool {
  value.sendable(v(a), p)
}

pub fn acceptable(a: Data, p: ByteArray) -> Bool {
  value.acceptable(v(a), p)
}

pub fn acceptable_asset(
  p: ByteArray,
  n: ByteArray,
  q: Int,
  own: ByteArray,
) -> Bool {
  value.acceptable_asset(p, n, q, own)
}

pub fn mintable(n: ByteArray) -> Bool {
  value.mintable(n)
}

pub fn depositable(a: Data) -> Bool {
  value.depositable(v(a))
}

pub fn from_wire(a: Data) -> Data {
  out(value.from_wire(v(a)))
}

pub fn to_wire(a: Data) -> Data {
  out(value.to_wire(v(a)))
}

pub fn from_data(a: Data) -> Data {
  out(value.from_data(a))
}

pub fn insert_coin(p: ByteArray, n: ByteArray, q: Int, a: Data) -> Data {
  out(value.insert_coin(p, n, q, v(a)))
}

pub fn union_value(a: Data, b: Data) -> Data {
  out(value.union_value(v(a), v(b)))
}

pub fn insert_coin_unchecked(
  p: ByteArray,
  n: ByteArray,
  q: Int,
  a: Data,
) -> Data {
  out(value.insert_coin_unchecked(p, n, q, v(a)))
}

pub fn union_value_unchecked(a: Data, b: Data) -> Data {
  out(value.union_value_unchecked(v(a), v(b)))
}

pub fn lookup_coin_unchecked(p: ByteArray, n: ByteArray, a: Data) -> Int {
  value.lookup_coin_unchecked(p, n, v(a))
}

pub fn value_contains(a: Data, b: Data) -> Bool {
  value.value_contains(v(a), v(b))
}

pub fn scale_value(k: Int, a: Data) -> Data {
  out(value.scale_value(k, v(a)))
}

pub fn lookup_coin(p: ByteArray, n: ByteArray, a: Data) -> Int {
  value.lookup_coin(p, n, v(a))
}

fn m(d: Data) -> Pairs<ByteArray, Int> {
  expect x: Pairs<ByteArray, Int> = d
  x
}

fn mout(x: Pairs<ByteArray, Int>) -> Data {
  let d: Data = x
  d
}

pub fn map_get(a: Data, k: ByteArray) -> Option<Int> {
  map.get(m(a), k)
}

pub fn map_has(a: Data, k: ByteArray) -> Bool {
  map.has(m(a), k)
}

pub fn map_delete(a: Data, k: ByteArray) -> Data {
  mout(map.delete(m(a), k))
}

pub fn map_set(a: Data, k: ByteArray, x: Int) -> Data {
  mout(map.set(m(a), k, x))
}

pub fn map_size(a: Data) -> Int {
  map.size(m(a))
}

pub fn map_keys(a: Data) -> List<ByteArray> {
  map.keys(m(a))
}

pub fn map_values(a: Data) -> List<Int> {
  map.values(m(a))
}

pub fn map_keys_ok(a: Data, keyed: Bool) -> Bool {
  map.keys_ok(
    m(a),
    fn(k) {
      if keyed {
        builtin.length_of_bytearray(k) == 28
      } else {
        builtin.length_of_bytearray(k) <= 64
      }
    },
  )
}

pub fn address_from_data(d: Data) -> Data {
  let a: Address = addr.address_from_data(d, @"k")
  let r: Data = a
  r
}

pub fn credential_from_data(d: Data) -> Data {
  let c: Credential = addr.credential_from_data(d, @"k")
  let r: Data = c
  r
}

// Typed parameters, applied as raw data (aiken export checks no argument), as a params value or a read state reaches a
// transition: whatever constructor it holds (review r1 on #236, M1).
pub fn address_ok(a: Address) -> Bool {
  addr.address_ok(a)
}

pub fn credential_ok(c: Credential) -> Bool {
  addr.credential_ok(c)
}

// #236 (the author's address helpers): the reads, typed parameters applied as raw data, compared with AddressAdapter
// compiled by JuLC (AddressParityTest).
pub fn payment_key(a: Address) -> Data {
  let r: Data = addr.payment_key(a)
  r
}

pub fn payment_script(a: Address) -> Data {
  let r: Data = addr.payment_script(a)
  r
}

pub fn hash_of(c: Credential) -> ByteArray {
  addr.hash_of(c)
}

pub fn not_own_script(a: Address, policy: ByteArray) -> Bool {
  addr.not_own_script(a, policy)
}

pub fn same_credential(a: Credential, b: Credential) -> Bool {
  addr.same_credential(a, b)
}

pub fn same_address(a: Address, b: Address) -> Bool {
  addr.same_address(a, b)
}

/// A match on a credential, as the emitter writes it: a two-way `when` on `credential_cases`.
pub fn credential_match(c: Credential) -> Int {
  when addr.credential_cases(c) is {
    VerificationKey(_) -> 0
    Script(_) -> 1
  }
}

/// A one-arm match on a credential, as the emitter writes it: `expect _ = credential_cases(c)`, then the arm.
pub fn credential_any(c: Credential) -> Int {
  expect _ = addr.credential_cases(c)
  0
}
