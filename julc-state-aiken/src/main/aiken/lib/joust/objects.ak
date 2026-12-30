//// Owned objects (ADR-0003, ADR-0012; ADR-0026 M3): what the JuLC validator checks of an object beside its instance.
//// An object is a UTxO at the contract's address holding one token named `0x4F ++ blake2b_224(seed)` (29 bytes, never
//// an instance's 32), with the datum `Holding { instance, value }`.

use aiken/builtin
use aiken/collection/list
use aiken/collection/pairs
use aiken/crypto
use aiken/primitive/bytearray
use cardano/address.{Address, Script}
use cardano/assets.{Value}
use cardano/transaction.{
  Datum, InlineDatum, Input, NoDatum, Output, OutputReference, Spend,
  Transaction,
}
use joust/instance

/// An object's token name: `0x4F ++ blake2b_224(seed.transaction_id ++ I2OSP(seed.output_index, 2))`, 29 bytes.
///
/// JuLC twin: ValidatorGenerator's `objectId(seed)` (with `ValuesLib.refBytes`).
pub fn object_id(seed: OutputReference) -> ByteArray {
  builtin.cons_bytearray(
    79,
    crypto.blake2b_224(
      bytearray.concat(
        seed.transaction_id,
        bytearray.from_int_big_endian(seed.output_index, 2),
      ),
    ),
  )
}

/// An object's token: 29 bytes, the first 0x4F (I21).
///
/// JuLC twin: ValidatorGenerator's `isObjectToken(id)`.
pub fn is_object_token(id: ByteArray) -> Bool {
  bytearray.length(id) == 29 && bytearray.at(id, 0) == 79
}

/// The inline datum of the reference input holding exactly one token `instance` of `policy` at the state address (the
/// first such input); fails when `instance` is not 32 bytes, when no reference input holds it, or when that input has
/// no inline datum (I20).
///
/// JuLC twin: ValidatorGenerator's `sharedState(tx, policy, instance)` (its cast to the state reads no field; the
/// caller's `expect` decodes it). As there, the transaction's first output is read before the reference inputs.
pub fn shared_state(
  self: Transaction,
  policy: ByteArray,
  of: ByteArray,
  staked: Bool,
) -> Data {
  expect instance.is_instance_token(of)
  // JuLC's `TxOut hit = tx.outputs().head()`, a strict local before the loop: a transaction without outputs fails
  // there (review r3 C14).
  expect [_, ..] = self.outputs
  expect Some(hit) = first_holding(self.reference_inputs, policy, of, staked)
  instance.inline_datum(hit.output)
}

fn first_holding(
  inputs: List<Input>,
  policy: ByteArray,
  of: ByteArray,
  staked: Bool,
) -> Option<Input> {
  list.foldl(
    inputs,
    None,
    fn(i, hit) {
      expect read(i.output)
      when hit is {
        None ->
          if holds_one(i, policy, of, staked) {
            Some(i)
          } else {
            None
          }
        _ -> hit
      }
    },
  )
}

/// `x` evaluated, at a constant cost: JuLC's loops read `in.resolved()` of every element, the ones after a match too
/// (review of #238: a malformed later element fails there, so it must fail here).
fn read(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// Field 0 of a redeemer, as bytes: an @Admits action's object, or a move's destination (ADR-0012 D3).
///
/// JuLC twin: ValidatorGenerator's `firstBytes(rd)`.
fn first_bytes(rd: Data) -> ByteArray {
  builtin.un_b_data(
    builtin.head_list(builtin.snd_pair(builtin.un_constr_data(rd))),
  )
}

/// The redeemer `input` is spent with; fails when the transaction has none for it. Stops at the first entry of the key,
/// as JuLC's `tx.redeemers().get(...)` does (julc-compiler TypeMethodRegistry, MapType.get: a search that returns at
/// the first equal key).
fn spent_with(self: Transaction, input: Input) -> Data {
  expect Some(rd) = pairs.get_first(
    self.redeemers,
    Spend(input.output_reference),
  )
  rd
}

/// A move (I43): the inline datum of the input of instance `into` spent in this transaction with an @Admits action
/// (constructor in `tags`) naming `object`; the method sees that state as it was before the move. The first state input
/// of `into` whose redeemer qualifies; fails if there is none.
///
/// JuLC twin: ValidatorGenerator's `admittedBy_<T>(tx, policy, into, object)`.
pub fn admitted_by(
  self: Transaction,
  policy: ByteArray,
  into: ByteArray,
  object: ByteArray,
  tags: List<Int>,
  staked: Bool,
) -> Data {
  // JuLC's `TxOut hit = tx.outputs().head()` before the loop: no outputs fails there (review r3 C14).
  expect [_, ..] = self.outputs
  expect Some(hit) = list.foldl(
    self.inputs,
    None,
    fn(i, hit) {
      expect read(i.output)
      when hit is {
        None ->
          if holds_one(i, policy, into, staked) && {
            let rd = spent_with(self, i)
            list.has(tags, builtin.fst_pair(builtin.un_constr_data(rd))) && first_bytes(
              rd,
            ) == object
          } {
            Some(i)
          } else {
            None
          }
        _ -> hit
      }
    },
  )
  instance.inline_datum(hit.output)
}

/// An admit (I43): object `object` is spent in this transaction with a move (constructor in `tags`) whose destination is
/// `of` (the first input holding it at the state address whose redeemer qualifies). False for a token that is no object's.
///
/// JuLC twin: ValidatorGenerator's `arrivesHere_<T>(tx, policy, object, instance)`.
pub fn arrives_here(
  self: Transaction,
  policy: ByteArray,
  object: ByteArray,
  of: ByteArray,
  tags: List<Int>,
  staked: Bool,
) -> Bool {
  let found = list.foldl(
    self.inputs,
    False,
    fn(i, found) {
      expect read(i.output)
      if !found && holds_one(i, policy, object, staked) {
        let rd = spent_with(self, i)
        list.has(tags, builtin.fst_pair(builtin.un_constr_data(rd))) && first_bytes(
          rd,
        ) == of
      } else {
        found
      }
    },
  )
  // The loop first, then the kind (JuLC: `return isObjectToken(object) && found;` after the loop).
  found && is_object_token(object)
}

/// The arriving object's value as it was before the move: field 1 of the Holding of the first input holding `object` at
/// the state address; fails if there is none.
///
/// JuLC twin: ValidatorGenerator's `arrivingValue_<T>(tx, policy, object)` (its cast reads no tag).
pub fn arriving_value(
  self: Transaction,
  policy: ByteArray,
  object: ByteArray,
  staked: Bool,
) -> Data {
  // JuLC's `TxOut hit = tx.outputs().head()` before the loop: no outputs fails there (review r3 C14).
  expect [_, ..] = self.outputs
  expect Some(hit) = first_holding(self.inputs, policy, object, staked)
  builtin.head_list(
    builtin.tail_list(
      builtin.snd_pair(
        builtin.un_constr_data(instance.inline_datum(hit.output)),
      ),
    ),
  )
}

fn holds_one(
  i: Input,
  policy: ByteArray,
  token: ByteArray,
  staked: Bool,
) -> Bool {
  instance.ledger_quantity(i.output.value, policy, token) == 1 && instance.is_state_address_of(
    i.output.address,
    policy,
    staked,
  )
}

// ---- tests ---------------------------------------------------------------------------------------------------------

const policy = #"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

const thread =
  #"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

const seed =
  OutputReference {
    transaction_id: #"0000000000000000000000000000000000000000000000000000000000000000",
    output_index: 258,
  }

fn at_state(value: Value, datum: Datum) -> Input {
  Input {
    output_reference: seed,
    output: Output {
      address: Address {
        payment_credential: Script(policy),
        stake_credential: None,
      },
      value,
      datum,
      reference_script: None,
    },
  }
}

fn with_refs(refs: List<Input>) -> Transaction {
  Transaction {
    ..transaction.placeholder,
    reference_inputs: refs,
    outputs: [at_state(assets.from_lovelace(2), NoDatum).output],
  }
}

test object_id_is_29_bytes_tagged_0x4f() {
  let id = object_id(seed)
  is_object_token(id) && id == builtin.cons_bytearray(
    79,
    crypto.blake2b_224(bytearray.concat(seed.transaction_id, #"0102")),
  )
}

test an_instance_token_is_no_object() {
  !is_object_token(thread) && !is_object_token(
    bytearray.concat(#"4e", bytearray.drop(object_id(seed), 1)),
  )
}

test shared_state_reads_the_reference_input_of_the_instance() {
  let tx = with_refs(
    [
      at_state(assets.from_lovelace(2), InlineDatum(7)),
      at_state(
        assets.from_lovelace(2) |> assets.add(policy, thread, 1),
        InlineDatum(1),
      ),
    ],
  )
  shared_state(tx, policy, thread, False) == builtin.i_data(1)
}

// JuLC reads `tx.outputs().head()` before the reference inputs (review r3 C14): no outputs fails, the instance found or not.
test shared_state_fails_without_outputs() fail {
  let tx = Transaction {
    ..with_refs(
      [
        at_state(
          assets.from_lovelace(2) |> assets.add(policy, thread, 1),
          InlineDatum(1),
        ),
      ],
    ),
    outputs: [],
  }
  shared_state(tx, policy, thread, False) == builtin.i_data(1) || True
}

test shared_state_fails_without_the_instance() fail {
  let tx = with_refs([at_state(assets.from_lovelace(2), InlineDatum(7))])
  shared_state(tx, policy, thread, False) == builtin.i_data(7) || True
}

test shared_state_fails_for_an_object_id() fail {
  let tx = with_refs(
    [
      at_state(
        assets.from_lovelace(2) |> assets.add(policy, object_id(seed), 1),
        InlineDatum(1),
      ),
    ],
  )
  shared_state(tx, policy, object_id(seed), False) == builtin.i_data(1) || True
}
