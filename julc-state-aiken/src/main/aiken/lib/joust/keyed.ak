//// Keyed objects (ADR-0016; ADR-0026 M3): the untraced helpers of ValidatorGenerator's keyedHelpers. A keyed object is a
//// UTxO at the contract's address holding one token `0x4B ++ blake2b_224(instance ++ typeId ++ key)` (29 bytes), with the
//// datum Head_T(instance, next, linkedAt), Keyed_T(instance, next, linkedAt, value) or Retired_T(instance, next,
//// linkedAt, key): a sorted list per instance and type, whose head (key "") is created with the instance.
////
//// The traced helpers (`inserted`, `keyedContinues`, `retires`) are emitted into the validator module, where the trace
//// level is known. Every helper here fails exactly where its JuLC twin fails (an `expect`, evaluated where it stands)
//// and answers False where its twin answers false.

use aiken/builtin
use aiken/collection/list
use aiken/collection/pairs
use aiken/crypto
use aiken/interval.{Finite, Interval}
use cardano/assets.{PolicyId, Value}
use cardano/transaction.{
  InlineDatum, Mint, Output, OutputReference, Spend, Transaction,
}
use joust/instance

/// A keyed token (heads included): `0x4B ++ blake2b_224(instance ++ typeId ++ key)`, 29 bytes (I44).
///
/// JuLC twin: ValidatorGenerator's `keyId(instance, typeId, key)`.
pub fn key_id(
  instance: ByteArray,
  type_id: ByteArray,
  key: ByteArray,
) -> ByteArray {
  builtin.cons_bytearray(
    75,
    crypto.blake2b_224(
      builtin.append_bytearray(instance, builtin.append_bytearray(type_id, key)),
    ),
  )
}

/// A keyed token's name: 29 bytes, `0x4B` first.
///
/// JuLC twin: ValidatorGenerator's `isKeyToken(id)`.
pub fn is_key_token(id: ByteArray) -> Bool {
  builtin.length_of_bytearray(id) == 29 && builtin.index_bytearray(id, 0) == 75
}

/// Field `i` of a constructor; fails if `d` is not one or has fewer fields.
///
/// JuLC twin: ValidatorGenerator's `fieldAt(d, i)`.
pub fn field_at(d: Data, i: Int) -> Data {
  nth(builtin.snd_pair(builtin.un_constr_data(d)), i)
}

fn nth(fs: List<Data>, i: Int) -> Data {
  if i <= 0 {
    builtin.head_list(fs)
  } else {
    nth(builtin.tail_list(fs), i - 1)
  }
}

/// key(X) (ADR-0016 D2) of a datum of the type whose node tag is `node`: "" for its head (node - 1), value.<key> for a
/// node, the kept key for a retired node (node + 1); fails for any other constructor.
///
/// JuLC twin: ValidatorGenerator's `keyOf(d, node, keyIndex)`.
pub fn key_of(d: Data, node: Int, key_index: Int) -> ByteArray {
  let tag = builtin.fst_pair(builtin.un_constr_data(d))
  if tag == node - 1 {
    #""
  } else if tag == node {
    builtin.un_b_data(field_at(field_at(d, 3), key_index))
  } else if tag == node + 1 {
    builtin.un_b_data(field_at(d, 3))
  } else {
    fail
  }
}

/// The policy's mint redeemer; fails if the transaction runs no mint of `policy` (as JuLC's `JulcMap.get`).
pub fn mint_redeemer(self: Transaction, policy: PolicyId) -> Data {
  expect Some(rd) = pairs.get_first(self.redeemers, Mint(policy))
  rd
}

/// A structural operation's neighbour (D4a.1, D5): output `x` spent at `ref`, at the state address, spent with Link
/// (constructor `link_tag`, I48), under `instance`, holding exactly one token of this policy, keyId(instance, typeId,
/// key) (I51). Returns that token; fails otherwise.
///
/// JuLC twin: ValidatorGenerator's `neighbour(tx, policy, ref, x, xd, instance, typeId, key)`.
pub fn neighbour(
  self: Transaction,
  policy: PolicyId,
  ref: OutputReference,
  x: Output,
  xd: Data,
  of: ByteArray,
  type_id: ByteArray,
  key: ByteArray,
  link_tag: Int,
  staked: Bool,
) -> ByteArray {
  let tok = instance.id_of(x.value, policy)
  expect Some(rd) = pairs.get_first(self.redeemers, Spend(ref))
  expect and {
      instance.is_state_address_of(x.address, policy, staked),
      builtin.fst_pair(builtin.un_constr_data(rd)) == link_tag,
      builtin.un_b_data(field_at(xd, 0)) == of,
      tok == key_id(of, type_id, key),
    }
  tok
}

/// A new key's place (I46): before < key, key < after unless after is "" (the end), 1 <= |key| <= max.
///
/// JuLC twin: ValidatorGenerator's `placed(before, key, after, max)`.
pub fn placed(
  before: ByteArray,
  key: ByteArray,
  after: ByteArray,
  max: Int,
) -> Bool {
  let n = builtin.length_of_bytearray(key)
  and {
    n >= 1,
    n <= max,
    builtin.less_than_bytearray(before, key),
    builtin.length_of_bytearray(after) == 0 || builtin.less_than_bytearray(
      key,
      after,
    ),
  }
}

/// A linkedAt placeholder of the widest encoding, 2^63: 9 CBOR bytes, as every time in [2^32, 2^64) (D2).
pub const time_placeholder = 9223372036854775808

/// I54: finite bounds [lower, upper) with upper - lower <= window and upper in [2^32, 2^64); with a cooldown, also
/// lower >= the node's linkedAt + cooldown. Returns upper, the relinked node's new linkedAt; fails otherwise.
///
/// JuLC twin: ValidatorGenerator's `linkUpper(range, xd, cooldown, window)`.
pub fn link_upper(range: Interval, xd: Data, cooldown: Int, window: Int) -> Int {
  expect Finite(lower) = range.lower_bound.bound_type
  expect Finite(upper) = range.upper_bound.bound_type
  let low = 4294967296
  expect and {
      range.lower_bound.is_inclusive && !range.upper_bound.is_inclusive,
      upper >= low && upper < low * low,
      upper - lower <= window,
      cooldown == 0 || lower >= builtin.un_i_data(field_at(xd, 2)) + cooldown,
    }
  upper
}

/// relinked(X, next := n) (I48): exactly one output holds X's token, at X's address, without a reference script, with
/// X's datum but next := n and linkedAt := upper, at least X's lovelace and nothing else but the token. Fails where its
/// twin fails: no such unique output, a datum of fewer than three fields, an output without an inline datum.
///
/// JuLC twin: ValidatorGenerator's `relinked(tx, policy, x, xd, tok, next, upper)`.
pub fn relinked(
  self: Transaction,
  policy: PolicyId,
  x: Output,
  xd: Data,
  tok: ByteArray,
  next: ByteArray,
  upper: Int,
) -> Bool {
  let out = instance.unique_output_with(self.outputs, policy, tok)
  let parts = builtin.un_constr_data(xd)
  expect [first, _, _, ..rest] = builtin.snd_pair(parts)
  let expected = builtin.constr_data(
    builtin.fst_pair(parts),
    [first, builtin.b_data(next), builtin.i_data(upper), ..rest],
  )
  let lovelace = instance.ledger_lovelace(out.value)
  expect builtin.choose_data(lovelace, True, True, True, True, True)
  // JuLC computes each conjunct as a local, strictly and in order (sameAddress, datumOk, noRefScript, valueOk), then
  // their conjunction (review r3 C18). datumOk reads the inline datum's field strictly (getInlineDatum), whatever the
  // address (review V20 on #238); noRefScript reads the reference script's constructor; valueOk reads X's lovelace
  // (its `&&` short-circuits inside, as JuLC's does).
  expect InlineDatum(actual) = out.datum
  expect builtin.choose_data(actual, True, True, True, True, True)
  let no_ref_script = instance.has_no_reference_script(out)
  expect builtin.if_then_else(no_ref_script, True, True)
  let value_ok = lovelace >= instance.ledger_lovelace(x.value) && instance.exact_value(
    out.value,
    policy,
    tok,
    lovelace,
  )
  expect builtin.if_then_else(value_ok, True, True)
  and {
    out.address == x.address,
    actual == expected,
    no_ref_script,
    value_ok,
  }
}

/// Keyed_T(instance, next, linkedAt, value) (or any keyed constructor `tag` of four fields), as data.
///
/// JuLC twin: ValidatorGenerator's `keyedDatum(tag, instance, next, linkedAt, value)`.
pub fn keyed_datum(
  tag: Int,
  of: ByteArray,
  next: ByteArray,
  linked_at: Int,
  value: Data,
) -> Data {
  builtin.constr_data(
    tag,
    [builtin.b_data(of), builtin.b_data(next), builtin.i_data(linked_at), value],
  )
}

/// I51: `id` is the token of keyed datum `held`: keyId(instance, typeId, value.<key>).
///
/// JuLC twin: ValidatorGenerator's `keyBound(id, typeId, held, keyIndex)`.
pub fn key_bound(
  id: ByteArray,
  type_id: ByteArray,
  held: Data,
  key_index: Int,
) -> Bool {
  id == key_id(
    builtin.un_b_data(field_at(held, 0)),
    type_id,
    builtin.un_b_data(field_at(field_at(held, 3), key_index)),
  )
}

/// I49: the policy's mint redeemer is constructor `tag` (a Remove_T) whose field 1 (`removed`) is `own_ref`; fails if
/// the transaction runs no mint of `policy`.
///
/// JuLC twin: ValidatorGenerator's `removedBy(tx, policy, tag, self)`.
pub fn removed_by(
  self: Transaction,
  policy: PolicyId,
  tag: Int,
  own_ref: OutputReference,
) -> Bool {
  let rd = mint_redeemer(self, policy)
  let me: Data = own_ref
  builtin.fst_pair(builtin.un_constr_data(rd)) == tag && field_at(rd, 1) == me
}

/// Under this policy the transaction mints exactly (`id`, `qty`) and nothing else.
///
/// JuLC twin: ValidatorGenerator's `mintsExactly(mint, policy, id, qty)`.
pub fn mints_exactly(
  mint: Value,
  policy: PolicyId,
  id: ByteArray,
  qty: Int,
) -> Bool {
  // Compared as data, the token map not decoded (`EqualsData`, as JuLC compares it).
  let one = [Pair(builtin.b_data(id), builtin.i_data(qty))]
  instance.ledger_tokens_data(mint, policy) == builtin.map_data(one)
}

/// No output holds `id` of this policy.
///
/// JuLC twin: ValidatorGenerator's `noOutputWith(outputs, policy, id)`.
pub fn no_output_with(
  outputs: List<Output>,
  policy: PolicyId,
  id: ByteArray,
) -> Bool {
  // Every output read, as JuLC's loop does (never stopping at the first holder: #238 review).
  list.foldl(
    outputs,
    True,
    fn(o, none) {
      if instance.ledger_quantity(o.value, policy, id) != 0 {
        False
      } else {
        none
      }
    },
  )
}

/// The number of token names this policy mints, each exactly once; fails on any other quantity (I45).
///
/// JuLC twin: ValidatorGenerator's `onesMinted(mint, policy)`.
pub fn ones_minted(mint: Value, policy: PolicyId) -> Int {
  // As JuLC's loop reads it: every entry counted, no name decoded, each quantity decoded until the first that is not 1
  // (`ok = ok && ...` reads no quantity after it); then a failure if one was not 1.
  let (n, ok) = list.foldl(
    builtin.un_map_data(instance.ledger_tokens_data(mint, policy)),
    (0, True),
    fn(t, acc) {
      let (n, ok) = acc
      (n + 1, ok && builtin.un_i_data(builtin.snd_pair(t)) == 1)
    },
  )
  expect ok
  n
}

/// Under this policy the transaction only burns, one token per name, and never a keyed token (I9; ADR-0016 I49: a
/// keyed token burns only through Remove_T).
///
/// JuLC twin: ValidatorGenerator's `onlyBurns(mint, policy)` in a keyed contract.
pub fn only_burns(mint: Value, policy: PolicyId) -> Bool {
  let tokens = builtin.un_map_data(instance.ledger_tokens_data(mint, policy))
  // Every token read, as JuLC's loop does (never stopping at the first offender: #238 review): its quantity decoded, its
  // name only for a burn of one (`q != -1 || isKeyToken(n)`).
  list.foldl(
    tokens,
    !builtin.null_list(tokens),
    fn(t, ok) {
      if builtin.un_i_data(builtin.snd_pair(t)) != -1 || is_key_token(
        builtin.un_b_data(builtin.fst_pair(t)),
      ) {
        False
      } else {
        ok
      }
    },
  )
}

/// D3/I45: exactly one output holds the head of a keyed type of `of`, minted once: at the state address, no reference
/// script, inline datum Head_T(instance, "", 0), at least the deposit and nothing but the token.
///
/// JuLC twin: ValidatorGenerator's `headCreated(tx, policy, instance, typeId, tag)`.
pub fn head_created(
  self: Transaction,
  policy: PolicyId,
  of: ByteArray,
  type_id: ByteArray,
  tag: Int,
  min_ada: Int,
  staked: Bool,
) -> Bool {
  let hid = key_id(of, type_id, #"")
  let out = instance.unique_output_with(self.outputs, policy, hid)
  let lovelace = instance.ledger_lovelace(out.value)
  let head = builtin.constr_data(
    tag,
    [builtin.b_data(of), builtin.b_data(#""), builtin.i_data(0)],
  )
  // JuLC computes minted, shapeOk, datumOk and valueOk as locals, in this order, strictly, then joins them: each is
  // evaluated here at its position (I8; review C20/V20 on #238). shapeOk reads the address's credential (a malformed one
  // fails) and the reference script's constructor (`isEmpty`: another tag is not None, a non-constructor fails);
  // datumOk reads the inline datum's field (an InlineDatum without its field fails, whatever came before).
  let minted = instance.ledger_quantity(self.mint, policy, hid) == 1
  expect builtin.if_then_else(minted, True, True)
  let shape_ok = instance.is_state_address_of(out.address, policy, staked) && instance.has_no_reference_script(
    out,
  )
  expect builtin.if_then_else(shape_ok, True, True)
  expect InlineDatum(actual) = out.datum
  expect builtin.choose_data(actual, True, True, True, True, True)
  let datum_ok = actual == head
  expect builtin.if_then_else(datum_ok, True, True)
  let value_ok = lovelace >= min_ada && instance.exact_value(
    out.value,
    policy,
    hid,
    lovelace,
  )
  expect builtin.if_then_else(value_ok, True, True)
  minted && shape_ok && datum_ok && value_ok
}

test key_id_is_29_bytes_starting_0x4b() {
  let id = key_id(#"00", #"01", #"")
  is_key_token(id) && !is_key_token(#"4b")
}

test placed_orders_keys() {
  and {
    placed(#"", #"61", #"", 4),
    placed(#"61", #"62", #"63", 4),
    !placed(#"62", #"62", #"", 4),
    !placed(#"", #"", #"", 4),
    !placed(#"", #"6161616161", #"", 4),
    !placed(#"61", #"63", #"62", 4),
  }
}
