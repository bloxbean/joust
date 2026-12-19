//// Instances and their thread tokens: the checks every generated JOUST validator makes on the state UTxO
//// (ValidatorGenerator's helpers; invariants I1-I4, I9, I10, I12-I14 of ADR-0001).
////
//// One script per contract type: policy id == script hash == address credential. An instance is identified by its
//// thread-token name, `blake2b_256(seed.transaction_id ++ I2OSP(seed.output_index, 2))`.

use aiken/cbor
use aiken/collection/dict
use aiken/collection/list
use aiken/collection/pairs
use aiken/crypto.{blake2b_256}
use aiken/primitive/bytearray
use cardano/address.{Address, Script}
use cardano/assets.{PolicyId, Value}
use cardano/transaction.{
  InlineDatum, Input, Output, OutputReference, Transaction,
}

/// The thread-token name of the instance created by spending `seed` (`ValuesLib.uniqueTokenName`).
///
/// JuLC twin: `ValuesLib.uniqueTokenName(seed)`.
pub fn token_name(seed: OutputReference) -> ByteArray {
  blake2b_256(
    bytearray.concat(
      seed.transaction_id,
      bytearray.from_int_big_endian(seed.output_index, 2),
    ),
  )
}

/// Instance tokens are 32 bytes; owned objects', intents' and keyed objects' are 29 (CLAUDE.md, token kinds).
///
/// JuLC twin: ValidatorGenerator's `isInstanceToken(id)`.
pub fn is_instance_token(id: ByteArray) -> Bool {
  bytearray.length(id) == 32
}

/// The seed UTxO is spent by this transaction (one-shot minting).
///
/// JuLC twin: ValidatorGenerator's `seedConsumed(inputs, seed)`.
pub fn seed_consumed(inputs: List<Input>, seed: OutputReference) -> Bool {
  list.any(inputs, fn(input) { input.output_reference == seed })
}

/// Under `policy` the transaction mints exactly (`id`, 1) and nothing else (I1).
///
/// JuLC twin: ValidatorGenerator's `mintsExactlyOne(mint, policy, id)`.
pub fn mints_exactly_one(mint: Value, policy: PolicyId, id: ByteArray) -> Bool {
  dict.to_pairs(assets.tokens(mint, policy)) == [Pair(id, 1)]
}

/// Under `policy` the transaction only burns, one token per name (I9).
///
/// JuLC twin: ValidatorGenerator's `onlyBurns(mint, policy)` (M1: no reserved or keyed tokens).
pub fn only_burns(mint: Value, policy: PolicyId) -> Bool {
  let quantities = pairs.values(dict.to_pairs(assets.tokens(mint, policy)))
  quantities != [] && list.all(quantities, fn(q) { q == -1 })
}

/// The name of the single thread token (quantity 1) under `policy` in a state UTxO; fails otherwise. Only a UTxO
/// holding one can be spent: anything else at the address is junk (I10).
///
/// JuLC twin: ValidatorGenerator's `instanceIdOf(value, policy)`.
pub fn id_of(value: Value, policy: PolicyId) -> ByteArray {
  expect [Pair(id, quantity)] = dict.to_pairs(assets.tokens(value, policy))
  expect quantity == 1
  id
}

/// The single output carrying the thread token; fails unless there is exactly one.
///
/// JuLC twin: ValidatorGenerator's `uniqueOutputWith(outputs, policy, id)`.
pub fn unique_output_with(
  outputs: List<Output>,
  policy: PolicyId,
  id: ByteArray,
) -> Output {
  expect [output] = list.filter(
    outputs,
    fn(o) { assets.quantity_of(o.value, policy, id) > 0 },
  )
  output
}

/// This script's payment credential and no stake credential: one address for all instances (I12).
///
/// JuLC twin: ValidatorGenerator's `isStateAddress(address, policy)` (without `stakeSelf`).
pub fn is_state_address(address: Address, policy: PolicyId) -> Bool {
  address == Address {
    payment_credential: Script(policy),
    stake_credential: None,
  }
}

/// The value is exactly `{lovelace, policy.id: 1}`: no token dust, no skim (I3).
///
/// JuLC twin: ValidatorGenerator's `exactValue(value, policy, id, lovelace)`.
pub fn exact_value(
  value: Value,
  policy: PolicyId,
  id: ByteArray,
  lovelace: Int,
) -> Bool {
  value == (
    assets.from_lovelace(lovelace)
      |> assets.add(policy, id, 1)
  )
}

/// The serialised state is at most `max_datum_bytes` (I13).
///
/// JuLC twin: ValidatorGenerator's `datumFits(d)` (with `MAX_DATUM_BYTES`).
pub fn datum_fits(state: Data, max_datum_bytes: Int) -> Bool {
  bytearray.length(cbor.serialise(state)) <= max_datum_bytes
}

/// The unique continuing output of an action: same address as `own`, inline datum == `next`, no reference script,
/// and exactly `lovelace` plus the thread token (I3, I4). The deposit is never spent by an action (I14).
///
/// JuLC twin: ValidatorGenerator's `continues(tx, own, policy, id, next, lovelace)` (with `MIN_ADA`).
pub fn continues(
  self: Transaction,
  own: Input,
  policy: PolicyId,
  id: ByteArray,
  next: Data,
  lovelace: Int,
  min_ada: Int,
  max_datum_bytes: Int,
) -> Bool {
  let output = unique_output_with(self.outputs, policy, id)
  and {
    output.address == own.output.address,
    output.datum == InlineDatum(next),
    output.reference_script == None,
    datum_fits(next, max_datum_bytes),
    lovelace >= min_ada,
    exact_value(output.value, policy, id, lovelace),
  }
}
