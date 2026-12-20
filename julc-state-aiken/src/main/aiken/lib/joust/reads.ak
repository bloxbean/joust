//// Reading another JOUST contract's instance (`@Reads`, `.jsc` `reads`): its state, authenticated through the reference
//// input that holds its thread token. The twin of ValidatorGenerator's `foreignState` (invariant I39 of ADR-0011).
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin
use aiken/collection/list
use aiken/primitive/bytearray
use cardano/address.{Address, Script}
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
  expect Some(input) = list.find(
    self.reference_inputs,
    fn(i) { holds_instance(i.output, policy, instance) },
  )
  // As JuLC's getInlineDatum: a datum hash or no datum fails.
  expect InlineDatum(datum) = input.output.datum
  let shape = builtin.un_constr_data(datum)
  expect and {
      bytearray.length(instance) == 32,
      builtin.fst_pair(shape) == 0,
      list.length(builtin.snd_pair(shape)) == fields,
    }
  datum
}

fn holds_instance(
  output: Output,
  policy: ByteArray,
  instance: ByteArray,
) -> Bool {
  and {
    output.address.payment_credential == Script(policy),
    joust_instance.ledger_tokens(output.value, policy) == [Pair(instance, 1)],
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
