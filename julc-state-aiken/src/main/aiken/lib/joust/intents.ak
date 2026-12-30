//// Batched intents (ADR-0004; ADR-0026 M3): what the JuLC validator checks of an intent beside its instance. An intent
//// is a UTxO at the contract's address holding one token named `0x49 ++ blake2b_224(seed)` (29 bytes), with the datum
//// `Intent { instance, owner, refund, deadline, received, call }`; its instance's Batch applies it, in ledger input order.

use aiken/builtin
use aiken/collection/list
use aiken/collection/pairs
use aiken/crypto
use aiken/primitive/bytearray
use cardano/address.{Address}
use cardano/assets.{PolicyId, Value}
use cardano/transaction.{
  InlineDatum, Input, Output, OutputReference, Spend, Transaction,
}
use joust/instance
use joust/payout

/// The datum of an intent's refund output: names the intent, distinct from payout tags (ADR-0004 r2).
///
/// JuLC twin: the validator's `IntentRefund(TxOutRef intent)`.
pub type IntentRefund {
  intent: OutputReference,
}

/// Lovelace an intent must carry beyond its payment (ADR-0004 r2: a tagged refund output needs about 1.2 ADA).
///
/// JuLC twin: ValidatorGenerator's `INTENT_DEPOSIT`.
pub const intent_deposit = 2000000

/// An intent's token name: `0x49 ++ blake2b_224(seed.transaction_id ++ I2OSP(seed.output_index, 2))`, 29 bytes.
///
/// JuLC twin: ValidatorGenerator's `intentId(seed)` (with `ValuesLib.refBytes`).
pub fn intent_id(seed: OutputReference) -> ByteArray {
  builtin.cons_bytearray(
    73,
    crypto.blake2b_224(
      bytearray.concat(
        seed.transaction_id,
        bytearray.from_int_big_endian(seed.output_index, 2),
      ),
    ),
  )
}

/// An intent's token: 29 bytes, the first 0x49.
///
/// JuLC twin: ValidatorGenerator's `isIntentToken(id)`.
pub fn is_intent_token(id: ByteArray) -> Bool {
  bytearray.length(id) == 29 && bytearray.at(id, 0) == 73
}

/// The intent token under `policy` in `v` (the last one, as the JuLC loop keeps it), or the empty name.
///
/// Read as JuLC reads it (`ValuesLib.flattenTyped`, then a loop over every entry): every policy's token map is read as a
/// map, every entry's policy is decoded (`e.policyId()`), and a token name only for an entry of `policy` (`&&`); no
/// quantity is decoded.
///
/// JuLC twin: ValidatorGenerator's `intentTokenOf(v, policy)`.
pub fn intent_token_of(v: Value, policy: PolicyId) -> ByteArray {
  let d: Data = v
  // flattenStep first reads every policy's map (unMapData), before the loop reads an entry.
  let maps = list.map(
    builtin.un_map_data(d),
    fn(e) {
      Pair(builtin.fst_pair(e), builtin.un_map_data(builtin.snd_pair(e)))
    },
  )
  list.foldl(
    maps,
    #"",
    fn(e, found) {
      let Pair(p, ts) = e
      list.foldl(
        ts,
        found,
        fn(t, f) {
          if builtin.un_b_data(p) == policy && is_intent_token(
            builtin.un_b_data(builtin.fst_pair(t)),
          ) {
            builtin.un_b_data(builtin.fst_pair(t))
          } else {
            f
          }
        },
      )
    },
  )
}

/// Field 0 of an intent's datum (its instance), as bytes; fails on data of another shape, as the JuLC field access does.
///
/// JuLC twin: `((Intent) (Object) d).instance()`.
pub fn instance_of(d: Data) -> ByteArray {
  builtin.un_b_data(
    builtin.head_list(builtin.snd_pair(builtin.un_constr_data(d))),
  )
}

/// Field 1 of an intent's datum (its owner), as bytes; fails on data of another shape.
///
/// JuLC twin: `((Intent) (Object) d).owner()`.
pub fn owner_of(d: Data) -> ByteArray {
  builtin.un_b_data(
    builtin.head_list(
      builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(d))),
    ),
  )
}

/// Lovelace paid to exactly `to` in outputs whose inline datum is `tag`.
///
/// JuLC twin: ValidatorGenerator's `paidTo(outputs, to, tag)`: `equalsData(o.address(), to) && taggedWith(o, tag)`. The
/// datum is read only at an output to `to`, as JuLC's `&&` reads it, and there by its constructor (`payout.datum_tagged`): a
/// constructor no ledger writes fails, as JuLC's switch fails, rather than being passed over (D10 rule 8, m2d's
/// RawContexts: an output to `to` copied with datum `Constr 3`).
pub fn paid_to(outputs: List<Output>, to: Address, tag: Data) -> Int {
  list.foldl(
    outputs,
    0,
    fn(o, paid) {
      if o.address == to && payout.datum_tagged(o.datum, tag) {
        paid + instance.ledger_lovelace(o.value)
      } else {
        paid
      }
    },
  )
}

/// The refund an intent spent at `ref` owes: at least `owed` lovelace to `to`, tagged `IntentRefund(ref)`.
pub fn refunded(
  outputs: List<Output>,
  to: Address,
  ref: OutputReference,
  owed: Int,
) -> Bool {
  let tag: Data = IntentRefund { intent: ref }
  paid_to(outputs, to, tag) >= owed
}

/// The redeemer `input` is spent with; fails when the transaction has none for it.
pub fn redeemer_of(self: Transaction, input: Input) -> Data {
  expect Some(rd) = pairs.get_first(
    self.redeemers,
    Spend(input.output_reference),
  )
  rd
}

/// SPEND InBatch on an intent (I23): its instance (the intent's field 0) is spent in this transaction with Batch
/// (constructor `batch_tag`): the first input holding it at the state address whose redeemer is Batch. Fails when such an
/// input has no redeemer in the transaction.
///
/// JuLC twin: ValidatorGenerator's `inBatch(it, tx, policy)`.
pub fn in_batch(
  self: Transaction,
  policy: PolicyId,
  of: ByteArray,
  batch_tag: Int,
  staked: Bool,
) -> Bool {
  list.foldl(
    self.inputs,
    False,
    fn(i, found) {
      // JuLC reads `in.resolved()` of every input, after the match too (#238 review).
      expect builtin.choose_data(i.output, True, True, True, True, True)
      if !found && instance.ledger_quantity(i.output.value, policy, of) == 1 && instance.is_state_address_of(
        i.output.address,
        policy,
        staked,
      ) {
        builtin.fst_pair(builtin.un_constr_data(redeemer_of(self, i))) == batch_tag
      } else {
        found
      }
    },
  )
}

// ---- tests ---------------------------------------------------------------------------------------------------------

const seed =
  OutputReference {
    transaction_id: #"0000000000000000000000000000000000000000000000000000000000000000",
    output_index: 258,
  }

const policy = #"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

test intent_id_is_29_bytes_tagged_0x49() {
  let id = intent_id(seed)
  is_intent_token(id) && id == builtin.cons_bytearray(
    73,
    crypto.blake2b_224(bytearray.concat(seed.transaction_id, #"0102")),
  )
}

test intent_token_of_finds_the_intent_token() {
  let v = assets.from_lovelace(2)
    |> assets.add(policy, intent_id(seed), 1)
    |> assets.add(policy, #"00", 1)
  and {
    intent_token_of(v, policy) == intent_id(seed),
    intent_token_of(assets.from_lovelace(2), policy) == #"",
  }
}

test fields_of_an_intent_datum() {
  let d = builtin.constr_data(0, [builtin.b_data(#"01"), builtin.b_data(#"02")])
  instance_of(d) == #"01" && owner_of(d) == #"02"
}

test instance_of_fails_on_other_data() fail {
  instance_of(builtin.i_data(1)) == #"" || True
}

// D10 rule 8 (m2d's RawContexts): paid_to reads the datum of an output to `to` as JuLC's taggedWith switch does.
fn refund_to() -> Address {
  Address {
    payment_credential: address.VerificationKey(
      #"0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a0a",
    ),
    stake_credential: None,
  }
}

fn refund_out(datum: transaction.Datum) -> Output {
  Output {
    address: refund_to(),
    value: assets.from_lovelace(5),
    datum,
    reference_script: None,
  }
}

test paid_to_reads_the_ledger_datums() {
  let tag = builtin.i_data(7)
  and {
    paid_to([refund_out(InlineDatum(tag))], refund_to(), tag) == 5,
    paid_to([refund_out(InlineDatum(builtin.i_data(8)))], refund_to(), tag) == 0,
    paid_to([refund_out(transaction.NoDatum)], refund_to(), tag) == 0,
    paid_to([refund_out(transaction.DatumHash(#"00"))], refund_to(), tag) == 0,
  }
}

test paid_to_passes_over_other_ledger_datums_around_the_refund() {
  let tag = builtin.i_data(7)
  paid_to(
    [
      refund_out(transaction.DatumHash(#"00")),
      refund_out(InlineDatum(tag)),
      refund_out(transaction.NoDatum),
    ],
    refund_to(),
    tag,
  ) == 5
}
