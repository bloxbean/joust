//// The script purposes besides mint and spend (ADR-0010; ADR-0026 M3): what the JuLC validator's purpose entrypoints
//// decide before they run a handler. The owner of a certificate or a voter (a script credential), and the claimant of
//// a withdrawal's sends. Also migration (ADR-0011 D4): the previous version's seed, its spent output, its successor.

use aiken/builtin
use aiken/collection/list
use aiken/crypto
use cardano/address.{Address, Credential, Script, VerificationKey}
use cardano/assets
use cardano/governance.{
  ConstitutionalCommitteeMember, DelegateRepresentative, StakePool, Voter,
}
use cardano/transaction.{Input, NoDatum, Output, OutputReference, Transaction}
use joust/instance
use joust/ledger

/// A script credential's hash; a key fails. Decided on the data as JuLC's switch decides (`ledger.credential_is_script`).
///
/// JuLC twin: ValidatorGenerator's `scriptHashOf(c)`.
pub fn script_hash(c: Data) -> ByteArray {
  if ledger.credential_is_script(c) {
    ledger.credential_hash(c)
  } else {
    fail
  }
}

/// The script of a certificate the handler may judge: registration, delegation, registration with delegation, and
/// DRep registration and update. Any other certificate (unregistration, committee, pool) fails before the handler runs
/// (ADR-0010 r2). Read from the certificate's data (its constructor, then its credential), never decoded as the stdlib's
/// `Certificate`, whose `Never` deposit and refund would refuse a Conway certificate carrying them (F19 on #226).
///
/// JuLC twin: ValidatorGenerator's `certOwner(c)`.
pub fn cert_owner(raw: Data) -> ByteArray {
  let tag = ledger.cert_tag(raw)
  if tag == 0 || tag == 2 || tag == 3 || tag == 4 || tag == 5 {
    script_hash(ledger.cert_credential(raw))
  } else {
    fail
  }
}

/// The script of a voter: a DRep or a committee member; a stake pool fails.
///
/// JuLC twin: ValidatorGenerator's `voterOwner(v)`.
pub fn voter_owner(v: Voter) -> ByteArray {
  when v is {
    ConstitutionalCommitteeMember(c) -> script_hash(c)
    DelegateRepresentative(c) -> script_hash(c)
    StakePool(_) -> fail
  }
}

/// The claimant of a withdrawal's sends in the output registry: a reference no real input can have (index -1).
///
/// JuLC twin: ValidatorGenerator's `rewardRef(h)`.
pub fn reward_ref(h: ByteArray) -> OutputReference {
  OutputReference { transaction_id: crypto.blake2b_256(h), output_index: -1 }
}

// ------------------------------------------------------------------------------------------------ migration (I41)

/// The output spent at `ref` (the last input there, as the JuLC loop keeps it); fails when no input is at `ref`.
///
/// JuLC twin: ValidatorGenerator's `spentOutput(inputs, ref)` (and `keyedInput`). JuLC starts from
/// `TxOut hit = inputs.head().resolved()`, a strict local: the first input's output is read before the loop, so an empty
/// list or a first input without its output fails there, whatever the input at `ref` (review r3 C14).
pub fn spent_output(inputs: List<Input>, ref: OutputReference) -> Output {
  expect [first, ..] = inputs
  let head: Data = first.output
  expect builtin.choose_data(head, True, True, True, True, True)
  expect Some(output) = list.foldl(
    inputs,
    None,
    fn(i, hit) {
      if i.output_reference == ref {
        Some(i.output)
      } else {
        hit
      }
    },
  )
  output
}

/// Whether the input at `seed` is the previous version's: at its script address, or holding a token of it (the last
/// input at `seed`, as the JuLC loop decides; False when there is none).
///
/// JuLC twin: ValidatorGenerator's `seedOfPrevious(inputs, seed, previous)`.
pub fn seed_of_previous(
  inputs: List<Input>,
  seed: OutputReference,
  previous: ByteArray,
) -> Bool {
  list.foldl(
    inputs,
    False,
    fn(i, hit) {
      if i.output_reference == seed {
        // Both read, as JuLC's locals are (atPrevious, holdsPrevious), then the disjunction.
        // AddressLib.isScriptAddress && credentialHash == previous: decided on the credential's data (JuLC's switch).
        let credential: Data = i.output.address.payment_credential
        let at_previous = ledger.credential_is_script(credential) && ledger.credential_hash(
          credential,
        ) == previous
        // `!nullList(unMapData(ledgerTokensOf(...)))`: the token map not decoded.
        let holds_previous = !builtin.null_list(
          builtin.un_map_data(
            instance.ledger_tokens_data(i.output.value, previous),
          ),
        )
        expect builtin.choose_data(at_previous, True, True, True, True, True)
        expect builtin.choose_data(holds_previous, True, True, True, True, True)
        at_previous || holds_previous
      } else {
        hit
      }
    },
  )
}

/// The number of fields of a constructor's data; fails on other data.
///
/// JuLC twin: ValidatorGenerator's `fieldCount(d)` (`Builtins.constrFields`).
pub fn field_count(d: Data) -> Int {
  list.length(builtin.snd_pair(builtin.un_constr_data(d)))
}

/// A migrating destroy's allocation (I41): the successor policy mints `blake2b_256(own input)` (one token), whose single
/// output is at the successor's script and holds at least `kept` lovelace. Fails, rather than answering False, unless
/// exactly one output carries the successor's token, as the JuLC locals do.
///
/// JuLC twin: ValidatorGenerator's `migrationAllocated(t)` (its `allocated`).
pub fn migrated(
  self: Transaction,
  own_ref: OutputReference,
  successor: ByteArray,
  kept: Int,
) -> Bool {
  let successor_id = instance.token_name(own_ref)
  // JuLC's locals, computed in its order before the conjunction: successorMinted, next, successorAt (whose
  // credential is decided on its data, as AddressLib's switch decides).
  let minted = instance.ledger_quantity(self.mint, successor, successor_id) == 1
  expect builtin.choose_data(minted, True, True, True, True, True)
  let next = instance.unique_output_with(self.outputs, successor, successor_id)
  let credential: Data = next.address.payment_credential
  let successor_at = ledger.credential_is_script(credential) && ledger.credential_hash(
    credential,
  ) == successor
  expect builtin.choose_data(successor_at, True, True, True, True, True)
  minted && successor_at && instance.ledger_lovelace(next.value) >= kept
}

// ------------------------------------------------------------------------------------------------ tests

const s = #"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

test owners_of_script_credentials() {
  and {
    script_hash(Script(s)) == s,
    voter_owner(DelegateRepresentative(Script(s))) == s,
    voter_owner(ConstitutionalCommitteeMember(Script(s))) == s,
    cert_owner(ledger.UpdateDRep(Script(s))) == s,
    cert_owner(ledger.RegStaking(Script(s), Some(2000000))) == s,
  }
}

test unregistration_has_no_owner() fail {
  cert_owner(ledger.UnRegStaking(Script(s), Some(2000000))) == s || True
}

test a_key_has_no_owner() fail {
  script_hash(VerificationKey(s)) == s || True
}

test a_stake_pool_voter_has_no_owner() fail {
  voter_owner(StakePool(s)) == s || True
}

test reward_ref_has_index_minus_one() {
  reward_ref(s).output_index == -1
}

const prev = #"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

const seed_ref =
  OutputReference {
    transaction_id: #"0000000000000000000000000000000000000000000000000000000000000000",
    output_index: 1,
  }

fn at(credential: Credential, value: assets.Value) -> Input {
  Input {
    output_reference: seed_ref,
    output: Output {
      address: Address {
        payment_credential: credential,
        stake_credential: None,
      },
      value,
      datum: NoDatum,
      reference_script: None,
    },
  }
}

test spent_output_finds_the_input() {
  let i = at(Script(prev), assets.from_lovelace(5))
  spent_output([i], seed_ref) == i.output
}

// JuLC's loop keeps the last input at `ref`, after reading the first input's output (review r3 C14).
test spent_output_keeps_the_last_match() {
  let first = at(Script(prev), assets.from_lovelace(5))
  let last = at(Script(prev), assets.from_lovelace(6))
  spent_output([at(Script(s), assets.zero), first, last], seed_ref) == last.output
}

test spent_output_fails_without_it() fail {
  spent_output([], seed_ref) == at(Script(prev), assets.zero).output || True
}

test seed_of_previous_by_address_or_token() {
  and {
    seed_of_previous([at(Script(prev), assets.zero)], seed_ref, prev),
    seed_of_previous(
      [at(VerificationKey(s), assets.from_asset(prev, "x", 1))],
      seed_ref,
      prev,
    ),
    !seed_of_previous([at(VerificationKey(s), assets.zero)], seed_ref, prev),
    !seed_of_previous([], seed_ref, prev),
  }
}

test field_count_counts_fields() {
  field_count(builtin.constr_data(0, [builtin.i_data(1), builtin.i_data(2)])) == 2
}

test migrated_needs_the_successor_output() fail {
  migrated(transaction.placeholder, seed_ref, prev, 0) || True
}
