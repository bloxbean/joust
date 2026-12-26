//// BigMap state: a `MerkleMap` (ADR-0002, ADR-0014; `.jsc`'s `BigMap<K, V>`, ADR-0018 D7) and the validator's side of
//// its claims (ADR-0002 D9). The twins of julc-state-api's on-chain `MerkleMaps` (what a transition reads and writes)
//// and of `MapWitnesses`' contract side (`claimFor`, `open`, `commit`). The MPF proofs themselves are checked by the
//// shared map verifier, which stays JuLC-compiled and is referred to by its hash (ADR-0026 D8), as JuLC's validator
//// refers to it.
////
//// Lazy where JuLC is lazy (ADR-0026 D12). The map verifier's redeemer (`MapClaims`) and every entry a transition sees
//// (`MapEntry`) are read as raw data, field by field, exactly as the JuLC twins read them: a claim's policy, owner and
//// field only while no claim matched; a read proof's entry taken whole and undecoded; an entry's key only while a lookup
//// has not matched, its `present` and value only for the entry it returns. Booleans are JuLC's
//// `fstPair(unConstrData(d)) == 1` (julc-compiler PirHelpers.wrapDecode, BoolType), never Aiken's typed `Bool`. So a
//// `MerkleMap`'s `reads` and `writes` are `List<Data>`: Aiken has no unchecked cast from `Data` to a record, and a typed
//// `List<MapEntry>` would decode every proven entry where JuLC decodes the ones it reaches (it would refuse more than
//// JuLC outside D12's classes). The datum holds `MerkleMap(root, [], [])` on both backends (I17), byte for byte; the
//// wire check knows this one library type's lists as data (AikenWireCheck, `MerkleMap`).
////
//// Every failure carries no message, as JuLC's `Builtins.error()` and failing builtins carry none, except the two the
//// Java lowering raises with `Require.that` (`set_int`'s negative value, `put_int`'s), which fail with the same key.
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin
use aiken/collection/pairs
use cardano/address.{Script}
use cardano/transaction.{OutputReference, Transaction, Withdraw}

/// `org.julclang.state.api.MapEntry`: one key, present with a value or absent. `Constr 0 [B key, Bool, B value]`.
/// Built by the transitions (writes) and by `absent`; never decoded with this type (entries are read as data).
pub type MapEntry {
  key: ByteArray,
  present: Bool,
  value: ByteArray,
}

/// `org.julclang.state.api.MerkleMap`: the map's MPF root before this call, the entries this call may read (proven by
/// the map verifier) and this call's writes, latest first. `Constr 0 [B root, List reads, List writes]`; both lists are
/// empty in a datum. The lists hold `MapEntry`s as data (see the module's note).
pub type MerkleMap {
  root: ByteArray,
  reads: List<Data>,
  writes: List<Data>,
}

/// The empty trie's root: 32 zero bytes (`Mpf.emptyRoot()`, `integerToByteString(true, 32, 0)`).
pub const empty_root: ByteArray =
  #"0000000000000000000000000000000000000000000000000000000000000000"

/// True, after `x` is evaluated (a constant cost: the value is wrapped as data, never walked).
fn seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// The fields of a constructor, as JuLC's record accessors read them (`sndPair(unConstrData(d))`, no tag or arity check).
fn fields(d: Data) -> List<Data> {
  builtin.snd_pair(builtin.un_constr_data(d))
}

/// Field `i` of a constructor (`headList` of `i` tails), as JuLC's accessor of the `i`-th component.
fn field(d: Data, i: Int) -> Data {
  builtin.head_list(drop(fields(d), i))
}

fn drop(xs: List<Data>, i: Int) -> List<Data> {
  if i == 0 {
    xs
  } else {
    drop(builtin.tail_list(xs), i - 1)
  }
}

/// A Bool as JuLC decodes one: the constructor's tag is 1 (fields not read; any other tag is False).
fn bool_of(d: Data) -> Bool {
  builtin.fst_pair(builtin.un_constr_data(d)) == 1
}

/// `MapEntry.key()`.
fn entry_key(e: Data) -> ByteArray {
  builtin.un_b_data(builtin.head_list(fields(e)))
}

/// `MapEntry.present()`.
fn entry_present(e: Data) -> Bool {
  bool_of(builtin.head_list(builtin.tail_list(fields(e))))
}

/// `MapEntry.value()`.
fn entry_value(e: Data) -> ByteArray {
  builtin.un_b_data(field(e, 2))
}

/// An entry as data (the encoding of `new MapEntry(key, present, value)`).
fn entry(key: ByteArray, present: Bool, value: ByteArray) -> Data {
  let e: Data = MapEntry { key, present, value }
  e
}

// ------------------------------------------------------------------------------------------------ the transitions' side

/// `MerkleMaps.empty()`: no root, reads or writes (an init's `BigMap.empty()`).
pub fn empty() -> MerkleMap {
  MerkleMap { root: empty_root, reads: [], writes: [] }
}

/// `MerkleMaps.isEmpty(m)`: empty before this call, and no write in it (`equals(root, emptyRoot) && writes.isEmpty()`).
pub fn is_empty(m: MerkleMap) -> Bool {
  m.root == empty_root && builtin.null_list(m.writes)
}

/// `MerkleMaps.lookup(m, key)`: this call's latest write of `key`, else its proven read, else (the empty root holds no
/// key) the absent entry; a key outside the read set of a non-empty map fails (`missing`, ADR-0002 D3). The entry as
/// data. JuLC's loops read every element's key until one matches and nothing after (`!found && …`), so stopping at the
/// match decodes exactly what JuLC decodes.
pub fn lookup(m: MerkleMap, key: ByteArray) -> Data {
  when find(m.writes, key) is {
    Some(e) -> e
    None ->
      when find(m.reads, key) is {
        Some(e) -> e
        None ->
          if m.root == empty_root {
            entry(key, False, #"")
          } else {
            fail
          }
      }
  }
}

fn find(es: List<Data>, key: ByteArray) -> Option<Data> {
  when es is {
    [] -> None
    [e, ..rest] ->
      if entry_key(e) == key {
        Some(e)
      } else {
        find(rest, key)
      }
  }
}

/// `MerkleMaps.contains(m, key)`.
pub fn contains(m: MerkleMap, key: ByteArray) -> Bool {
  entry_present(lookup(m, key))
}

/// `MerkleMaps.get(m, key, otherwise)`: the value, or `otherwise` when absent.
pub fn get(m: MerkleMap, key: ByteArray, otherwise: ByteArray) -> ByteArray {
  let e = lookup(m, key)
  if entry_present(e) {
    entry_value(e)
  } else {
    otherwise
  }
}

/// `MerkleMaps.getInt(m, key, otherwise)`: the value read as a big-endian integer (`byteStringToInteger(true, …)`), or
/// `otherwise` when absent.
pub fn get_int(m: MerkleMap, key: ByteArray, otherwise: Int) -> Int {
  let e = lookup(m, key)
  if entry_present(e) {
    builtin.bytearray_to_integer(True, entry_value(e))
  } else {
    otherwise
  }
}

/// The Java lowering's `bigGet__Bytes(m, k)`: `Some(value)` when present, else `None`.
pub fn get_option(m: MerkleMap, key: ByteArray) -> Option<ByteArray> {
  let e = lookup(m, key)
  if entry_present(e) {
    Some(entry_value(e))
  } else {
    None
  }
}

/// The Java lowering's `bigGet__Int(m, k)`: `Some(value as an integer)` when present, else `None`.
pub fn get_option_int(m: MerkleMap, key: ByteArray) -> Option<Int> {
  let e = lookup(m, key)
  if entry_present(e) {
    Some(builtin.bytearray_to_integer(True, entry_value(e)))
  } else {
    None
  }
}

/// `MerkleMaps.put(m, key, value)`: the write `(key, present, value)` prepended.
pub fn put(m: MerkleMap, key: ByteArray, value: ByteArray) -> MerkleMap {
  MerkleMap { ..m, writes: [entry(key, True, value), ..m.writes] }
}

/// `MerkleMaps.setInt(m, key, value)` (a `BigMap<K, Int>`'s `set`): a non-negative integer, stored as its minimal
/// big-endian bytes (`integerToByteString(true, 0, value)`, which fails beyond 8,192 bytes), where 0 removes the key; one
/// write. A negative value fails with the Java lowering's key.
pub fn set_int(m: MerkleMap, key: ByteArray, value: Int) -> MerkleMap {
  expect or {
      value >= 0,
      fail @"BigMap.set: a value cannot be negative",
    }
  let bytes = builtin.integer_to_bytearray(True, 0, value)
  expect seq(builtin.b_data(bytes))
  MerkleMap { ..m, writes: [entry(key, value > 0, bytes), ..m.writes] }
}

/// `MerkleMaps.remove(m, key)`: the absent entry `(key, false, "")` prepended.
pub fn remove(m: MerkleMap, key: ByteArray) -> MerkleMap {
  MerkleMap { ..m, writes: [entry(key, False, #""), ..m.writes] }
}

/// The Java lowering's `bigSet__Int(m, key, value)` (a key that is not a Key or Hash): the key is at most 64 bytes, then
/// `set_int`.
pub fn set_int_key(m: MerkleMap, key: ByteArray, value: Int) -> MerkleMap {
  expect or {
      builtin.length_of_bytearray(key) <= 64,
      fail @"BigMap.set: a key has at most 64 bytes",
    }
  set_int(m, key, value)
}

/// The Java lowering's `bigSet__Bytes(m, key, value)`: the key is at most 64 bytes, then `put`.
pub fn put_key(m: MerkleMap, key: ByteArray, value: ByteArray) -> MerkleMap {
  expect or {
      builtin.length_of_bytearray(key) <= 64,
      fail @"BigMap.set: a key has at most 64 bytes",
    }
  put(m, key, value)
}

/// The Java lowering's `bigDelete__(m, key)`: the key is at most 64 bytes, then `remove`.
pub fn remove_key(m: MerkleMap, key: ByteArray) -> MerkleMap {
  expect or {
      builtin.length_of_bytearray(key) <= 64,
      fail @"BigMap.delete: a key has at most 64 bytes",
    }
  remove(m, key)
}

/// `MerkleMaps.netWrites(m)`: the latest write of each key, latest first.
pub fn net_writes(m: MerkleMap) -> List<Data> {
  reverse(net_from(m.writes, []), [])
}

fn net_from(ws: List<Data>, firsts: List<Data>) -> List<Data> {
  when ws is {
    [] -> firsts
    [w, ..rest] -> {
      let k = entry_key(w)
      if seen(firsts, k) {
        net_from(rest, firsts)
      } else {
        net_from(rest, [w, ..firsts])
      }
    }
  }
}

fn seen(firsts: List<Data>, k: ByteArray) -> Bool {
  when firsts is {
    [] -> False
    [f, ..rest] -> entry_key(f) == k || seen(rest, k)
  }
}

fn reverse(xs: List<Data>, acc: List<Data>) -> List<Data> {
  when xs is {
    [] -> acc
    [x, ..rest] -> reverse(rest, [x, ..acc])
  }
}

// ------------------------------------------------------------------------------------------------ the validator's side

/// Every MerkleMap claim of the transaction: the map verifier's Rewarding redeemer (`MapClaims`, as data). Fails when
/// the transaction has none. Stops at the first entry of the key, as JuLC's `tx.redeemers().get(purpose)` does
/// (julc-compiler TypeMethodRegistry, MapType.get: a search that returns at the first equal key and crashes on a miss).
///
/// JuLC twin: ValidatorGenerator's `claims(tx)`.
pub fn claims(self: Transaction, verifier: ByteArray) -> Data {
  expect Some(mc) = pairs.get_first(self.redeemers, Withdraw(Script(verifier)))
  mc
}

/// `MapWitnesses.claimFor(claims, policy, owner, field)`: the first claim for map `field` of the instance or object
/// whose state input (or seed) is `owner`; fails if none. Reads `claims.claims()` (its head first: no claim fails), then
/// each claim's policy, owner and field, in that order and short-circuited, until one matches.
pub fn claim_for(
  mc: Data,
  policy: ByteArray,
  owner: OutputReference,
  index: Int,
) -> Data {
  let cs = builtin.un_list_data(builtin.head_list(fields(mc)))
  expect seq(builtin.head_list(cs))
  let o: Data = owner
  expect Some(c) = first_claim(cs, policy, o, index)
  c
}

fn first_claim(
  cs: List<Data>,
  policy: ByteArray,
  owner: Data,
  index: Int,
) -> Option<Data> {
  when cs is {
    [] -> None
    [c, ..rest] ->
      if builtin.un_b_data(builtin.head_list(fields(c))) == policy && field(
        c,
        1,
      ) == owner && builtin.un_i_data(field(c, 2)) == index {
        Some(c)
      } else {
        first_claim(rest, policy, owner, index)
      }
  }
}

/// `MapWitnesses.open(root, c)`: the map a method sees, `MerkleMap(root, reads, [])`, where `reads` are the claim's read
/// proofs' entries (each proof's field 0, undecoded), in reverse order; fails unless the claim's old root is `root`.
pub fn open(root: ByteArray, c: Data) -> MerkleMap {
  expect builtin.un_b_data(field(c, 3)) == root
  let reads = entries(builtin.un_list_data(field(c, 4)), [])
  expect seq(builtin.list_data(reads))
  MerkleMap { root, reads, writes: [] }
}

fn entries(proofs: List<Data>, acc: List<Data>) -> List<Data> {
  when proofs is {
    [] -> acc
    [p, ..rest] -> entries(rest, [builtin.head_list(fields(p)), ..acc])
  }
}

/// `MapWitnesses.commit(root, after, c)`: the claim's new root, once the map still carries the opened root, the claim's
/// old root is `root`, and the claim's writes are exactly the method's net writes in order (key, `present` as JuLC
/// decodes it, value of each write's `after` entry, field 1). Every other case fails, as the twin's `Builtins.error()`.
pub fn commit(root: ByteArray, after: MerkleMap, c: Data) -> ByteArray {
  let net = net_writes(after)
  expect after.root == root
  expect builtin.un_b_data(field(c, 3)) == root
  let ws = builtin.un_list_data(field(c, 5))
  expect same_writes(ws, net)
  builtin.un_b_data(field(c, 6))
}

fn same_writes(ws: List<Data>, net: List<Data>) -> Bool {
  when net is {
    [] -> builtin.null_list(ws)
    [n, ..more] -> {
      expect [w, ..rest] = ws
      let a = builtin.head_list(builtin.tail_list(fields(w)))
      entry_key(a) == entry_key(n) && entry_present(a) == entry_present(n) && entry_value(
        a,
      ) == entry_value(n) && same_writes(rest, more)
    }
  }
}

/// `stored(root)`: a MerkleMap as the datum stores it, the root only (I17).
pub fn stored(root: ByteArray) -> MerkleMap {
  MerkleMap { root, reads: [], writes: [] }
}

// ------------------------------------------------------------------------------------------------ tests

const k1: ByteArray = #"6b31"

const k2: ByteArray = #"6b32"

const root1: ByteArray =
  #"1111111111111111111111111111111111111111111111111111111111111111"

const verifier: ByteArray =
  #"77777777777777777777777777777777777777777777777777777777"

const policy: ByteArray =
  #"99999999999999999999999999999999999999999999999999999999"

fn owner() -> OutputReference {
  OutputReference { transaction_id: #"aa", output_index: 0 }
}

fn read_proof(e: Data) -> Data {
  builtin.constr_data(0, [e, builtin.list_data([])])
}

fn write_proof(before: Data, after: Data) -> Data {
  builtin.constr_data(0, [before, after, builtin.list_data([])])
}

fn claim(
  p: ByteArray,
  o: OutputReference,
  i: Int,
  old: ByteArray,
  reads: List<Data>,
  writes: List<Data>,
  new: ByteArray,
) -> Data {
  let od: Data = o
  builtin.constr_data(
    0,
    [
      builtin.b_data(p),
      od,
      builtin.i_data(i),
      builtin.b_data(old),
      builtin.list_data(reads),
      builtin.list_data(writes),
      builtin.b_data(new),
    ],
  )
}

fn claims_of(cs: List<Data>) -> Data {
  builtin.constr_data(0, [builtin.list_data(cs)])
}

fn int_bytes(n: Int) -> ByteArray {
  builtin.integer_to_bytearray(True, 0, n)
}

test empty_is_empty_and_reads_absent() {
  let m = empty()
  is_empty(m) && !contains(m, k1) && get_int(m, k1, 7) == 7 && get_option(m, k1) == None
}

test set_int_then_get_int_and_zero_removes() {
  let m = set_int(empty(), k1, 300)
  let z = set_int(m, k1, 0)
  get_int(m, k1, 0) == 300 && contains(m, k1) && !contains(z, k1) && get_int(
    z,
    k1,
    9,
  ) == 9 && !is_empty(m)
}

test set_int_refuses_a_negative_value() fail {
  is_empty(set_int(empty(), k1, -1)) || True
}

/// 256^n, by recursion (a constant would be folded by the optimizer, which panics on an oversized byte string).
fn pow256(n: Int) -> Int {
  if n == 0 {
    1
  } else {
    256 * pow256(n - 1)
  }
}

test set_int_stores_a_value_of_8192_bytes() {
  get_int(set_int(empty(), k1, pow256(8192) - 1), k1, 0) == pow256(8192) - 1
}

test set_int_refuses_a_value_over_8192_bytes() fail {
  is_empty(set_int(empty(), k1, pow256(8192))) || True
}

test key_checked_writes_take_64_bytes() {
  let k = builtin.replicate_byte(64, 7)
  let m = remove_key(put_key(set_int_key(empty(), k, 1), k, #"01"), k)
  !contains(m, k)
}

test set_int_key_refuses_65_bytes() fail {
  is_empty(set_int_key(empty(), builtin.replicate_byte(65, 7), 1)) || True
}

test put_key_refuses_65_bytes() fail {
  is_empty(put_key(empty(), builtin.replicate_byte(65, 7), #"")) || True
}

test remove_key_refuses_65_bytes() fail {
  is_empty(remove_key(empty(), builtin.replicate_byte(65, 7))) || True
}

test lookup_sees_the_latest_write_first() {
  let m = put(put(empty(), k1, #"01"), k1, #"02")
  get(m, k1, #"") == #"02" && net_writes(m) == [entry(k1, True, #"02")]
}

test lookup_falls_back_to_the_reads_then_fails_outside_them() fail {
  let m = MerkleMap { root: root1, reads: [entry(k1, True, #"05")], writes: [] }
  get_int(m, k1, 0) == 5 && get_int(m, k2, 0) == 0 || True
}

test entry_is_the_jvm_map_entrys_encoding() {
  // F43 on ADR r26: the shape Aiken writes for an entry, pinned against raw data and its CBOR, never against `entry`
  // itself: `Constr 0 [B key, Bool, B value]`, True as `Constr 1 []`, False as `Constr 0 []`. The CBOR is the JVM's
  // encoding of `new MapEntry(key, present, value)` (julc-state-aiken's BigMapEntryEncodingTest reads these two hex
  // strings from this test and compares them with it), so a swap of key and value, or another field order, fails here.
  let key = #"6b6579"
  let value = #"76616c7565"
  and {
    entry(key, True, value) == builtin.constr_data(
      0,
      [builtin.b_data(key), builtin.constr_data(1, []), builtin.b_data(value)],
    ),
    entry(key, False, #"") == builtin.constr_data(
      0,
      [builtin.b_data(key), builtin.constr_data(0, []), builtin.b_data(#"")],
    ),
    builtin.serialise_data(entry(key, True, value)) == #"d8799f436b6579d87a804576616c7565ff",
    builtin.serialise_data(entry(key, False, #"")) == #"d8799f436b6579d8798040ff",
  }
}

test lookup_does_not_decode_entries_after_the_match() {
  // A malformed entry after the match is never decoded (JuLC: `!found && …`).
  let m = MerkleMap {
    root: root1,
    reads: [entry(k1, True, #"05"), builtin.i_data(3)],
    writes: [],
  }
  get_int(m, k1, 0) == 5
}

test lookup_decodes_present_as_julc_does() {
  // Tag 1 with fields is True; tag 2 is False (fstPair(unConstrData(d)) == 1).
  let t = builtin.constr_data(1, [builtin.i_data(0)])
  let f = builtin.constr_data(2, [])
  let e1 = builtin.constr_data(0, [builtin.b_data(k1), t, builtin.b_data(#"")])
  let e2 = builtin.constr_data(0, [builtin.b_data(k2), f, builtin.b_data(#"")])
  let m = MerkleMap { root: root1, reads: [e1, e2], writes: [] }
  contains(m, k1) && !contains(m, k2)
}

test net_writes_keeps_the_latest_per_key_in_order() {
  let m = remove(put(put(empty(), k1, #"01"), k2, #"02"), k1)
  net_writes(m) == [entry(k1, False, #""), entry(k2, True, #"02")]
}

test claims_reads_the_verifiers_redeemer() {
  let mc = claims_of([])
  let tx = Transaction {
    ..transaction.placeholder,
    redeemers: [Pair(Withdraw(Script(verifier)), mc)],
  }
  claims(tx, verifier) == mc
}

test claims_fails_without_the_verifier() fail {
  let tx = transaction.placeholder
  claims(tx, verifier) == builtin.i_data(0) || True
}

test claim_for_takes_the_first_match() {
  let a = claim(policy, owner(), 0, root1, [], [], #"01")
  let b = claim(policy, owner(), 0, root1, [], [], #"02")
  claim_for(claims_of([a, b]), policy, owner(), 0) == a
}

test claim_for_skips_other_policies_owners_and_fields() {
  let other = claim(verifier, owner(), 0, root1, [], [], #"")
  let field1 = claim(policy, owner(), 1, root1, [], [], #"")
  let hit = claim(policy, owner(), 0, root1, [], [], #"")
  claim_for(claims_of([other, field1, hit]), policy, owner(), 0) == hit
}

test claim_for_does_not_decode_claims_after_the_match() {
  let hit = claim(policy, owner(), 0, root1, [], [], #"")
  claim_for(claims_of([hit, builtin.i_data(1)]), policy, owner(), 0) == hit
}

test claim_for_fails_without_a_match() fail {
  let other = claim(policy, owner(), 1, root1, [], [], #"")
  claim_for(claims_of([other]), policy, owner(), 0) == other || True
}

test claim_for_fails_on_no_claims() fail {
  claim_for(claims_of([]), policy, owner(), 0) == builtin.i_data(0) || True
}

test open_reverses_the_reads_and_checks_the_root() {
  let e1 = entry(k1, True, #"01")
  let e2 = entry(k2, False, #"")
  let c = claim(
    policy,
    owner(),
    0,
    root1,
    [read_proof(e1), read_proof(e2)],
    [],
    #"",
  )
  open(root1, c) == MerkleMap { root: root1, reads: [e2, e1], writes: [] }
}

test open_keeps_a_malformed_entry_undecoded() {
  let c = claim(
    policy,
    owner(),
    0,
    root1,
    [read_proof(builtin.i_data(5))],
    [],
    #"",
  )
  open(root1, c).reads == [builtin.i_data(5)]
}

test open_fails_on_another_root() fail {
  let c = claim(policy, owner(), 0, root1, [], [], #"")
  open(empty_root, c).root == root1 || True
}

test open_fails_on_a_read_proof_that_is_not_a_constructor() fail {
  let c = claim(policy, owner(), 0, root1, [builtin.i_data(5)], [], #"")
  open(root1, c).root == root1 || True
}

// #262 r13 (C407, V720): bigmap's own seq, as effects.ak's twin test checks effects.seq (the BUILTIN exemption of
// bigmap.seq names this test as its boundary): a forced value that fails refuses where seq stands, whether or not seq
// inspects it, since Aiken applies the argument before the body. The value carries its own constructor test (a bare cast
// round trip is removed by Aiken's optimiser and checks nothing).
test seq_keeps_a_failing_value_evaluated() fail {
  let must_int = fn(d: Data) -> Int {
    if builtin.choose_data(d, False, False, False, True, False) {
      builtin.un_i_data(d)
    } else {
      fail
    }
  }
  expect seq(builtin.i_data(must_int(builtin.b_data(#"01"))))
  True
}

test commit_returns_the_new_root_for_the_net_writes() {
  let m = set_int(
    set_int(open(root1, claim(policy, owner(), 0, root1, [], [], #"")), k1, 1),
    k1,
    2,
  )
  let w = write_proof(entry(k1, False, #""), entry(k1, True, int_bytes(2)))
  commit(root1, m, claim(policy, owner(), 0, root1, [], [w], #"22")) == #"22"
}

test commit_with_no_writes_needs_no_claimed_writes() {
  let m = MerkleMap { root: root1, reads: [], writes: [] }
  commit(root1, m, claim(policy, owner(), 0, root1, [], [], #"33")) == #"33"
}

test commit_fails_on_a_missing_write() fail {
  let m = set_int(MerkleMap { root: root1, reads: [], writes: [] }, k1, 1)
  commit(root1, m, claim(policy, owner(), 0, root1, [], [], #"22")) == #"22" || True
}

test commit_fails_on_an_extra_write() fail {
  let m = MerkleMap { root: root1, reads: [], writes: [] }
  let w = write_proof(entry(k1, False, #""), entry(k1, True, #"01"))
  commit(root1, m, claim(policy, owner(), 0, root1, [], [w], #"22")) == #"22" || True
}

test commit_fails_on_another_value() fail {
  let m = set_int(MerkleMap { root: root1, reads: [], writes: [] }, k1, 1)
  let w = write_proof(entry(k1, False, #""), entry(k1, True, #"02"))
  commit(root1, m, claim(policy, owner(), 0, root1, [], [w], #"22")) == #"22" || True
}

test commit_fails_on_another_old_root() fail {
  let m = MerkleMap { root: root1, reads: [], writes: [] }
  commit(root1, m, claim(policy, owner(), 0, empty_root, [], [], #"22")) == #"22" || True
}

test commit_fails_on_a_new_root_that_is_not_bytes() fail {
  let m = MerkleMap { root: root1, reads: [], writes: [] }
  let od: Data = owner()
  let c = builtin.constr_data(
    0,
    [
      builtin.b_data(policy),
      od,
      builtin.i_data(0),
      builtin.b_data(root1),
      builtin.list_data([]),
      builtin.list_data([]),
      builtin.i_data(0),
    ],
  )
  commit(root1, m, c) == #"" || True
}

test stored_is_the_root_only() {
  let d: Data = stored(root1)
  d == builtin.constr_data(
    0,
    [builtin.b_data(root1), builtin.list_data([]), builtin.list_data([])],
  )
}

// #262 r12 (ADR-0026 D10 on M4): the boundary vectors of the conjuncts no M4 validator reaches (D10's M4 exemptions).

test get_answers_otherwise_on_a_miss() {
  let m = put(empty(), k1, #"01")
  get(m, k2, #"ff") == #"ff" && get(m, k1, #"ff") == #"01"
}

test get_option_int_answers_none_on_a_miss() {
  let m = set_int(empty(), k1, 5)
  get_option_int(m, k2) == None && get_option_int(m, k1) == Some(5)
}

test is_empty_is_false_after_a_write() {
  !is_empty(put(empty(), k1, #"01")) && !is_empty(remove(empty(), k1))
}

test commit_refuses_a_map_of_another_root() fail {
  let c = claim(policy, owner(), 0, root1, [], [], #"02")
  commit(root1, MerkleMap { root: #"03", reads: [], writes: [] }, c) == #"02" || True
}
