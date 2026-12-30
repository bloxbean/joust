//// Payouts: lovelace a call pays to public-key credentials (julc-state-api's `Payout`/`Payouts`), and the check that
//// the transaction pays them (ValidatorGenerator's `payoutsPaid`, invariant I7).

use aiken/builtin
use aiken/collection/list
use aiken/primitive/bytearray
use cardano/address.{Address, Script, VerificationKey}
use cardano/assets
use cardano/transaction.{Datum, DatumHash, InlineDatum, NoDatum, Output}
use joust/instance

/// `org.julclang.state.api.Payout`. On the wire: `Constr 0 [B to, I lovelace]`.
pub type Payout {
  /// Payment key hash of the recipient (28 bytes).
  to: ByteArray,
  /// Amount, greater than zero.
  lovelace: Int,
}

/// `Payouts.none()`.
///
/// JuLC twin: `Payouts.none()`.
pub fn none() -> List<Payout> {
  []
}

/// `Payouts.add(payouts, to, lovelace)`: prepends, as the JVM side does, so both build the same list.
///
/// JuLC twin: `Payouts.add(payouts, to, lovelace)`.
pub fn add(payouts: List<Payout>, to: ByteArray, lovelace: Int) -> List<Payout> {
  [Payout { to, lovelace }, ..payouts]
}

/// `Payouts.total(payouts)`.
///
/// JuLC twin: `Payouts.total(payouts)`.
pub fn total(payouts: List<Payout>) -> Int {
  list.foldl(payouts, 0, fn(p, sum) { sum + p.lovelace })
}

/// Each recipient receives at least what `payouts` owe it, in outputs to its key whose inline datum is `tag` (the
/// instance's input reference). The tag stops one output from satisfying two instances (I7).
///
/// JuLC twin: ValidatorGenerator's `payoutsTagged(outputs, tag, payouts)` (`payoutsPaid` with the own input's reference).
pub fn paid(outputs: List<Output>, tag: Data, payouts: List<Payout>) -> Bool {
  // Every payout is checked, as JuLC's loop checks it: no early exit at the first one short (a fold, not `list.all`).
  list.foldl(
    payouts,
    True,
    fn(p, ok) {
      let owed = list.foldl(
        payouts,
        0,
        fn(q, sum) {
          if q.to == p.to {
            sum + q.lovelace
          } else {
            sum
          }
        },
      )
      let received = list.foldl(
        outputs,
        0,
        fn(o, sum) {
          if pays_key(o, p.to) && tagged_with(o, tag) {
            sum + instance.ledger_lovelace(o.value)
          } else {
            sum
          }
        },
      )
      // `received` first: JuLC computes it (every output read) before its condition.
      and {
        received >= owed,
        p.lovelace > 0,
        bytearray.length(p.to) == 28,
      } && ok
    },
  )
}

/// The output pays the key `key`, read as JuLC's compiled `paysKey` switch reads it: a key credential (tag 0) has its hash
/// compared, a script credential (1) has its hash decoded and pays no key, and any other constructor fails; a hash that
/// is not a byte string fails in either case (`instance.credential_is`). Never compared as data.
fn pays_key(output: Output, key: ByteArray) -> Bool {
  instance.credential_is(output.address.payment_credential, 0, key)
}

/// The output's datum is the inline datum `tag`, read as JuLC's compiled `taggedWith` switch reads it: the datum's
/// constructor tag decides; an inline datum (2) has its field compared as data, no datum (0) is not tagged, a datum hash
/// (1) has its hash decoded and is not tagged, and any other constructor fails. Never compared as a whole.
fn tagged_with(output: Output, tag: Data) -> Bool {
  datum_tagged(output.datum, tag)
}

/// `tagged_with` on the output's datum as data: constructor 2 (inline) compares its field with `tag`; 0 (none) is not
/// tagged; 1 (hash) decodes its hash as a byte string and is not tagged; any other constructor fails. Shared with
/// `intents.paid_to` (JuLC's one `taggedWith`).
pub fn datum_tagged(datum: Data, tag: Data) -> Bool {
  let c = builtin.un_constr_data(datum)
  let t = builtin.fst_pair(c)
  if t == 2 {
    builtin.head_list(builtin.snd_pair(c)) == tag
  } else if t == 0 {
    False
  } else if t == 1 {
    expect _h: ByteArray = builtin.head_list(builtin.snd_pair(c))
    False
  } else {
    fail
  }
}

// ---- tests: one per check, accepted and refused (ValidatorGenerator's payoutsTagged) -------------------------------

const alice = #"a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1"

const bob = #"b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2"

fn paying(key: ByteArray, lovelace: Int, datum: Datum) -> Output {
  Output {
    address: Address {
      payment_credential: VerificationKey(key),
      stake_credential: None,
    },
    value: assets.from_lovelace(lovelace),
    datum,
    reference_script: None,
  }
}

test add_prepends_and_total_sums() {
  let ps = none() |> add(alice, 3) |> add(bob, 4)
  and {
    ps == [Payout { to: bob, lovelace: 4 }, Payout { to: alice, lovelace: 3 }],
    total(ps) == 7,
    total(none()) == 0,
  }
}

test paid_accepts_tagged_outputs_and_sums_duplicates() {
  let ps = none() |> add(alice, 3) |> add(alice, 4) |> add(bob, 1)
  and {
    paid(
      [paying(alice, 7, InlineDatum(9)), paying(bob, 1, InlineDatum(9))],
      9,
      ps,
    ),
    paid(
      [
        paying(alice, 3, InlineDatum(9)),
        paying(alice, 4, InlineDatum(9)),
        paying(bob, 2, InlineDatum(9)),
      ],
      9,
      ps,
    ),
    paid([], 9, none()),
  }
}

test paid_refuses_each_broken_part() {
  let ps = none() |> add(alice, 3) |> add(alice, 4)
  and {
    // Duplicates are owed in total.
    !paid([paying(alice, 6, InlineDatum(9))], 9, ps),
    // Untagged, wrongly tagged and hash-tagged outputs do not count.
    !paid([paying(alice, 7, NoDatum)], 9, ps),
    !paid([paying(alice, 7, InlineDatum(8))], 9, ps),
    !paid([paying(alice, 7, DatumHash(alice))], 9, ps),
    // A script credential does not count.
    !paid(
      [
        Output {
          ..paying(alice, 7, InlineDatum(9)),
          address: Address {
            payment_credential: Script(alice),
            stake_credential: None,
          },
        },
      ],
      9,
      ps,
    ),
    // A payout of zero or less, and a recipient that is not 28 bytes.
    !paid([paying(alice, 7, InlineDatum(9))], 9, none() |> add(alice, 0)),
    !paid([paying(alice, 7, InlineDatum(9))], 9, none() |> add(alice, -1)),
    !paid([paying(#"01", 7, InlineDatum(9))], 9, none() |> add(#"01", 1)),
  }
}

test datum_tagged_dispatches_on_the_tag() {
  let tag = builtin.i_data(42)
  and {
    datum_tagged(builtin.constr_data(2, [tag]), tag),
    // A field after the inline datum is unread.
    datum_tagged(builtin.constr_data(2, [tag, builtin.i_data(1)]), tag),
    !datum_tagged(builtin.constr_data(2, [builtin.i_data(41)]), tag),
    !datum_tagged(builtin.constr_data(0, []), tag),
    !datum_tagged(builtin.constr_data(1, [builtin.b_data(#"00")]), tag),
  }
}

test datum_tagged_fails_on_a_hash_that_is_not_bytes() fail {
  datum_tagged(builtin.constr_data(1, [builtin.i_data(7)]), builtin.i_data(42)) || True
}

test datum_tagged_fails_on_a_tag_no_switch_names() fail {
  datum_tagged(builtin.constr_data(3, [builtin.i_data(42)]), builtin.i_data(42)) || True
}

test datum_tagged_fails_on_an_inline_datum_without_its_field() fail {
  datum_tagged(builtin.constr_data(2, []), builtin.i_data(42)) || True
}
