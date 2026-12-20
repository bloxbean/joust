//// Reading another JOUST contract's instance (`@Reads`, `.jsc` `reads`): its state, authenticated through the reference
//// input that holds its thread token. The twin of ValidatorGenerator's `foreignState` (invariant I39 of ADR-0011).
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin
use aiken/collection/list
use aiken/primitive/bytearray
use cardano/address.{Address, Script, VerificationKey}
use cardano/assets
use cardano/transaction.{InlineDatum, Output, Transaction}
use joust/instance as joust_instance

/// The state of the instance `instance` (32 bytes) of the contract `policy`, as data: the first reference input at that
/// script's address (any stake credential) whose tokens under `policy` are exactly `instance` once, read from its
/// inline datum, which must be constructor 0 with `fields` fields. Fails otherwise.
///
/// JuLC twin: ValidatorGenerator's `foreignState(tx, fi, fields)` (with `fi.policy()`, `fi.instance()`).
pub fn foreign_state(
  self: Transaction,
  policy: ByteArray,
  instance: ByteArray,
  fields: Int,
) -> Data {
  // JuLC's loop reads `ref.resolved()` (field 1) of every reference input before its `!found &&` (VG:1211): the field
  // is read on each, the condition only until the first match, which is kept (#238 r6, C16 / V11).
  let found = list.foldl(
    self.reference_inputs,
    None,
    fn(i, r) {
      let o = i.output
      let d: Data = o
      expect seq(d)
      when r is {
        Some(_) -> r
        None ->
          if holds_instance(o, policy, instance) {
            Some(o)
          } else {
            None
          }
      }
    },
  )
  expect Some(output) = found
  // As JuLC's getInlineDatum: a datum hash or no datum fails.
  expect InlineDatum(datum) = output.datum
  let shape = builtin.un_constr_data(datum)
  expect and {
      bytearray.length(instance) == 32,
      builtin.fst_pair(shape) == 0,
      list.length(builtin.snd_pair(shape)) == fields,
    }
  datum
}

/// True, after `x` is evaluated (a constant cost: the value is wrapped as data, never walked).
fn seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// The output is at `policy`'s script (any stake credential) and its tokens under `policy` are exactly `instance` once.
/// Read as JuLC's condition reads it, on every reference input before the instance's (#238 r5): the credential's
/// constructor decided on the data (a tag other than 0 and 1 fails, as JuLC's `isScriptAddress` switch fails), and the
/// hash read as bytes, a key's as well (that switch decodes the fields of the case it binds; `credentialHash`). A
/// comparison as data would skip such an input, where JuLC refuses.
///
/// JuLC twin: the condition of ValidatorGenerator's `foreignState` loop (after `!found`).
fn holds_instance(
  output: Output,
  policy: ByteArray,
  instance: ByteArray,
) -> Bool {
  let d: Data = output.address.payment_credential
  let tag = builtin.fst_pair(builtin.un_constr_data(d))
  expect tag == 0 || tag == 1
  when output.address.payment_credential is {
    Script(hash) ->
      // The token map compared as data, as JuLC compares it (`equalsData(ledgerTokensOf(..), one)`), never decoded.
      hash == policy && joust_instance.ledger_tokens_data(output.value, policy) == builtin.map_data(
        [Pair(builtin.b_data(instance), builtin.i_data(1))],
      )
    // False, after the hash is read as bytes (JuLC's isScriptAddress switch decodes the case it binds).
    VerificationKey(hash) -> builtin.length_of_bytearray(hash) < 0
  }
}

// ---- tests -----------------------------------------------------------------------------------------------------------

const foreign = #"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

const instance_id =
  #"0202020202020202020202020202020202020202020202020202020202020202"

const other_id =
  #"0303030303030303030303030303030303030303030303030303030303030303"

type Probe {
  Probe(Int, ByteArray)
  Other
}

fn at(
  credential: ByteArray,
  tokens: List<(ByteArray, Int)>,
  datum: transaction.Datum,
) -> transaction.Input {
  transaction.Input {
    output_reference: transaction.OutputReference {
      transaction_id: #"00",
      output_index: 0,
    },
    output: Output {
      address: Address {
        payment_credential: Script(credential),
        stake_credential: None,
      },
      value: list.foldl(
        tokens,
        assets.from_lovelace(2_000_000),
        fn(t, v) { assets.add(v, foreign, t.1st, t.2nd) },
      ),
      datum,
      reference_script: None,
    },
  }
}

fn reading(refs: List<transaction.Input>) -> Transaction {
  Transaction { ..transaction.placeholder, reference_inputs: refs }
}

fn state() -> Data {
  let d: Data = Probe(7, #"ab")
  d
}

test foreign_state_reads_the_instance_reference_input() {
  let tx = reading(
    [
      at(foreign, [(other_id, 1)], InlineDatum(Probe(1, #""))),
      at(foreign, [(instance_id, 1)], InlineDatum(state())),
    ],
  )
  foreign_state(tx, foreign, instance_id, 2) == state()
}

test foreign_state_takes_the_first_match() {
  let tx = reading(
    [
      at(foreign, [(instance_id, 1)], InlineDatum(state())),
      at(foreign, [(instance_id, 1)], InlineDatum(Probe(9, #""))),
    ],
  )
  foreign_state(tx, foreign, instance_id, 2) == state()
}

test foreign_state_fails_without_the_instance() fail {
  foreign_state(
    reading([at(foreign, [(other_id, 1)], InlineDatum(state()))]),
    foreign,
    instance_id,
    2,
  ) == state() || True
}

test foreign_state_fails_on_extra_tokens_of_the_policy() fail {
  foreign_state(
    reading(
      [at(foreign, [(instance_id, 1), (other_id, 1)], InlineDatum(state()))],
    ),
    foreign,
    instance_id,
    2,
  ) == state() || True
}

test foreign_state_fails_on_a_quantity_of_two() fail {
  foreign_state(
    reading([at(foreign, [(instance_id, 2)], InlineDatum(state()))]),
    foreign,
    instance_id,
    2,
  ) == state() || True
}

test foreign_state_fails_at_another_script() fail {
  foreign_state(
    reading([at(#"01", [(instance_id, 1)], InlineDatum(state()))]),
    foreign,
    instance_id,
    2,
  ) == state() || True
}

test foreign_state_fails_on_a_datum_hash() fail {
  foreign_state(
    reading([at(foreign, [(instance_id, 1)], transaction.DatumHash(#"00"))]),
    foreign,
    instance_id,
    2,
  ) == state() || True
}

test foreign_state_fails_on_another_arity() fail {
  foreign_state(
    reading([at(foreign, [(instance_id, 1)], InlineDatum(state()))]),
    foreign,
    instance_id,
    3,
  ) == state() || True
}

test foreign_state_fails_on_another_constructor() fail {
  foreign_state(
    reading([at(foreign, [(instance_id, 1)], InlineDatum(Other))]),
    foreign,
    instance_id,
    0,
  ) == state() || True
}

test foreign_state_fails_on_a_short_instance() fail {
  foreign_state(
    reading([at(foreign, [(#"02", 1)], InlineDatum(state()))]),
    foreign,
    #"02",
    2,
  ) == state() || True
}
