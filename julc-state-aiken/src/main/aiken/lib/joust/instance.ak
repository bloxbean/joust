//// Instances and their thread tokens: the checks every generated JOUST validator makes on the state UTxO
//// (ValidatorGenerator's helpers; invariants I1-I4, I9, I10, I12-I14 of ADR-0001).
////
//// One script per contract type: policy id == script hash == address credential. An instance is identified by its
//// thread-token name, `blake2b_256(seed.transaction_id ++ I2OSP(seed.output_index, 2))`.
////
//// Ledger values (an input's or output's value, the mint) are read by key here, as JuLC reads them (`ValuesLib.assetOf`,
//// `_tokensOf`, `Value.lovelaceOf`): a linear search that takes the first entry of a key wherever it is. Never through
//// the stdlib's `assets.tokens`, `quantity_of` or `lovelace_of`, whose lookups assume the canonical order and stop at the
//// first key above the one they look for: on a value out of order (a hand-built context; the ledger never makes one)
//// they miss an entry that JuLC finds, and a validator that counts carriers or reads "no mint" would accept what JuLC
//// refuses (#238, the author follow-up on Fable's F20). Read by key, both validators see the same quantities on any value.
//// Keys are compared as data (`EqualsData`, never decoded), and only what JuLC decodes is decoded.
////
//// Lists of the transaction (inputs, outputs, a token map) are read as JuLC's loops read them: every element where JuLC
//// reads every element (a fold, never `list.any` or `list.find`, which stop at the first match: an element after it that
//// JuLC cannot read would make JuLC fail and Aiken accept), and up to the first match only where JuLC stops there too
//// (the by-key searches above, `ValuesLib._tokensOf` / `_assetOf`).

use aiken/builtin
use aiken/cbor
use aiken/collection/list
use aiken/crypto.{blake2b_256}
use aiken/primitive/bytearray
use cardano/address.{Address, Inline, Script, VerificationKey}
use cardano/assets.{PolicyId, Value}
use cardano/transaction.{
  Datum, DatumHash, InlineDatum, Input, NoDatum, Output, OutputReference,
  Transaction,
}
use joust/ledger

// ------------------------------------------------------------------------------------------------ ledger values, by key

/// The token map of `policy` in the ledger value `v` (an input's or output's value, or the mint), as data: the second
/// component of the first entry whose key equals `B policy` as data, wherever it is, else the empty map. Keys are
/// compared as data, never decoded (a key that is not a byte string is passed over, as `EqualsData` passes it), and the
/// map found is returned as it is. Any order.
///
/// JuLC twin: ValidatorGenerator's `ledgerTokensOf(v, policy)` (`ValuesLib._tokensOf(unMapData(v), bData(policy))`).
pub fn ledger_tokens_data(v: Value, policy: ByteArray) -> Data {
  let d: Data = v
  tokens_data_in(builtin.un_map_data(d), builtin.b_data(policy))
}

fn tokens_data_in(ps: Pairs<Data, Data>, policy: Data) -> Data {
  when ps is {
    [] -> builtin.map_data([])
    [Pair(p, ts), ..rest] ->
      if p == policy {
        ts
      } else {
        tokens_data_in(rest, policy)
      }
  }
}

/// The token map of `policy` in the ledger value `v`, decoded: `ledger_tokens_data`, then every name checked to be a byte
/// string and every quantity an integer (fails otherwise). Any order. No M1 check reads a token map whole: they use
/// `ledger_tokens_data` and `ledger_quantity`, which read the data as their JuLC twins read it.
pub fn ledger_tokens(v: Value, policy: ByteArray) -> Pairs<ByteArray, Int> {
  expect ts: Pairs<ByteArray, Int> = ledger_tokens_data(v, policy)
  ts
}

/// The quantity of `(policy, name)` in the ledger value `v`: in the first entry of `policy`, the first entry of `name`
/// (keys compared as data), only that quantity decoded, else 0. Any order.
///
/// JuLC twin: `ValuesLib.assetOf(v, policy, name)` (and `_assetOf`, `Value.assetOf`: `EqualsData` on each key until one
/// matches, `UnIData` on the matching quantity only).
pub fn ledger_quantity(v: Value, policy: ByteArray, name: ByteArray) -> Int {
  quantity_in(
    builtin.un_map_data(ledger_tokens_data(v, policy)),
    builtin.b_data(name),
  )
}

fn quantity_in(ts: Pairs<Data, Data>, name: Data) -> Int {
  when ts is {
    [] -> 0
    [Pair(n, q), ..rest] ->
      if n == name {
        builtin.un_i_data(q)
      } else {
        quantity_in(rest, name)
      }
  }
}

/// The lovelace of the ledger value `v`: the quantity under the empty policy and name, by key. Any order.
///
/// JuLC twin: `ValuesLib.lovelaceOf(v)` (`Value.lovelaceOf`: `assetOf` under the empty keys).
pub fn ledger_lovelace(v: Value) -> Int {
  ledger_quantity(v, #"", #"")
}

// ------------------------------------------------------------------------------------------------ instances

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
  // Every input is read, as JuLC's loop reads it: no early exit, so an input after the seed that cannot be read fails.
  let s: Data = seed
  list.foldl(
    inputs,
    False,
    fn(input, found) {
      let o: Data = input.output_reference
      o == s || found
    },
  )
}

/// Under `policy` the transaction mints exactly (`id`, 1) and nothing else (I1).
///
/// JuLC twin: ValidatorGenerator's `mintsExactlyOne(mint, policy, id)`.
pub fn mints_exactly_one(mint: Value, policy: PolicyId, id: ByteArray) -> Bool {
  // Compared as data, the token map not decoded (`EqualsData`, as JuLC compares it).
  let one = [Pair(builtin.b_data(id), builtin.i_data(1))]
  ledger_tokens_data(mint, policy) == builtin.map_data(one)
}

/// Under `policy` the transaction only burns, one token per name (I9).
///
/// JuLC twin: ValidatorGenerator's `onlyBurns(mint, policy)` (M1: no reserved or keyed tokens).
pub fn only_burns(mint: Value, policy: PolicyId) -> Bool {
  // Every quantity is decoded, as JuLC's loop decodes it: no early exit on the first one that is not -1.
  let tokens = builtin.un_map_data(ledger_tokens_data(mint, policy))
  let all_burn = list.foldl(
    tokens,
    True,
    fn(t, ok) {
      if burns_one(t) {
        ok
      } else {
        False
      }
    },
  )
  tokens != [] && all_burn
}

/// One token of a mint burned once: its quantity decoded and -1.
fn burns_one(t: Pair<Data, Data>) -> Bool {
  builtin.un_i_data(builtin.snd_pair(t)) == -1
}

/// The name of the single thread token (quantity 1) under `policy` in a state UTxO; fails otherwise. Only a UTxO
/// holding one can be spent: anything else at the address is junk (I10).
///
/// JuLC twin: ValidatorGenerator's `instanceIdOf(value, policy)`.
pub fn id_of(value: Value, policy: PolicyId) -> ByteArray {
  // As JuLC reads it: exactly one entry, its quantity decoded and 1, then its name decoded.
  expect [t] = builtin.un_map_data(ledger_tokens_data(value, policy))
  expect builtin.un_i_data(builtin.snd_pair(t)) == 1
  builtin.un_b_data(builtin.fst_pair(t))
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
    fn(o) { ledger_quantity(o.value, policy, id) > 0 },
  )
  output
}

// ---- credentials, read as JuLC's compiled switch reads them -------------------------------------------------------
//
// JuLC's `switch` over a Credential (AddressLib.credentialHash, AddressLib.isScriptAddress, a contract's own switch) takes
// the constructor tag: 0 (PubKeyCredential) and 1 (ScriptCredential) decode the hash, the field at the head, as a byte
// string, and any other tag fails (the switch has no case for it). Fields after the hash are never read. These helpers
// read a credential so, for M1 and the later milestones alike; a credential is never compared as a whole.

/// The tag of `credential`, 0 (key) or 1 (script), its hash decoded as a byte string; any other constructor fails.
///
/// JuLC twin: the dispatch of a compiled `switch` over a Credential (each case decodes its hash).
pub fn credential_tag(credential: Data) -> Int {
  let c = builtin.un_constr_data(credential)
  let tag = builtin.fst_pair(c)
  if tag == 0 || tag == 1 {
    expect _h: ByteArray = builtin.head_list(builtin.snd_pair(c))
    tag
  } else {
    fail
  }
}

/// The hash of `credential`, either kind's (tag 0 or 1), decoded as a byte string; any other constructor fails.
///
/// JuLC twin: `AddressLib.credentialHash`'s switch, on the credential.
pub fn credential_hash_of(credential: Data) -> ByteArray {
  let c = builtin.un_constr_data(credential)
  let tag = builtin.fst_pair(c)
  if tag == 0 || tag == 1 {
    builtin.un_b_data(builtin.head_list(builtin.snd_pair(c)))
  } else {
    fail
  }
}

/// `credential` is of kind `tag` (0 key, 1 script) with the hash `hash`, read in one dispatch: a key or a script
/// credential has its hash decoded as a byte string whichever kind is asked for; any other constructor fails. The state
/// address and a payout's key are checked this way (`isScriptAddress && credentialHash == policy`, and `paysKey`: no
/// trace lies between JuLC's reads, and each fails where this fails).
pub fn credential_is(credential: Data, tag: Int, hash: ByteArray) -> Bool {
  let c = builtin.un_constr_data(credential)
  let t = builtin.fst_pair(c)
  if t == 0 || t == 1 {
    let h = builtin.un_b_data(builtin.head_list(builtin.snd_pair(c)))
    if h == hash {
      t == tag
    } else {
      False
    }
  } else {
    fail
  }
}

/// The credential is a key credential (tag 0), its hash decoded; a script credential (1) is not; any other tag fails.
pub fn is_key_credential(credential: Data) -> Bool {
  credential_tag(credential) == 0
}

/// The credential is a script credential (tag 1), its hash decoded; a key credential (0) is not; any other tag fails.
pub fn is_script_credential(credential: Data) -> Bool {
  credential_tag(credential) == 1
}

/// The hash of `address`'s payment credential, whichever its kind. The spend handler takes the contract's policy from
/// its own input this way.
///
/// JuLC twin: `AddressLib.credentialHash(address)`.
pub fn credential_hash(address: Address) -> ByteArray {
  let a: Data = address
  credential_hash_of(
    builtin.head_list(builtin.snd_pair(builtin.un_constr_data(a))),
  )
}

/// `address`'s payment credential is a script credential.
///
/// JuLC twin: `AddressLib.isScriptAddress(address)`.
pub fn is_script_address(address: Address) -> Bool {
  is_script_credential(address.payment_credential)
}

/// `address` has no stake credential: the optional's constructor is 1 (None), its fields unread; any other constructor
/// is not None, and a stake credential that is not a constructor fails.
///
/// JuLC twin: `address.stakingCredential().isEmpty()` (FstPair(UnConstrData(x)) == 1).
pub fn has_no_stake_credential(address: Address) -> Bool {
  is_none_data(address.stake_credential)
}

/// An optional on data is None: its constructor is 1, its fields unread; any other constructor is not None, and data that
/// is not a constructor fails. The stake credential and the reference script are read so.
///
/// JuLC twin: `Optional.isEmpty()` (FstPair(UnConstrData(x)) == 1).
pub fn is_none_data(optional: Data) -> Bool {
  builtin.fst_pair(builtin.un_constr_data(optional)) == 1
}

/// This script's payment credential and no stake credential: one address for all instances (I12). Read as JuLC reads
/// it: the credential's kind and hash (decoded whichever its kind; another constructor fails), then, if they are this
/// script's, the stake credential's constructor; never compared as a whole.
///
/// JuLC twin: ValidatorGenerator's `isStateAddress(address, policy)` (without `stakeSelf`): `isScriptAddress(address)
/// && ByteStringLib.equals(credentialHash(address), policy) && address.stakingCredential().isEmpty()`.
pub fn is_state_address(address: Address, policy: PolicyId) -> Bool {
  is_state_address_data(address, policy)
}

/// `is_state_address` on the address as data: its fields by position (the credential, then the stake credential), its
/// constructor tag unread and fields after the second unread, as JuLC's accessors read them; the stake credential is
/// read only if the credential is this script's.
pub fn is_state_address_data(address: Data, policy: ByteArray) -> Bool {
  let fields = builtin.snd_pair(builtin.un_constr_data(address))
  and {
    credential_is(builtin.head_list(fields), 1, policy),
    is_none_data(builtin.head_list(builtin.tail_list(fields))),
  }
}

/// This script's payment credential, staked to this script (`stakeSelf`, ADR-0010 I36): one address for all instances.
/// As JuLC: the payment credential decided on its data (AddressLib's switch: `isScriptAddress && credentialHash ==
/// policy`), then the stake credential compared as data (`Builtins.equalsData`).
///
/// JuLC twin: ValidatorGenerator's `isStateAddress(address, policy)` with `stakeSelf`.
pub fn is_staked_state_address(address: Address, policy: PolicyId) -> Bool {
  let credential: Data = address.payment_credential
  let stake: Data = address.stake_credential
  let self_stake: Data = Some(Inline(Script(policy)))
  ledger.credential_is_script(credential) && ledger.credential_hash(credential) == policy && stake == self_stake
}

/// The state address: staked to this script when `staked` (`stakeSelf`), else without a stake credential.
pub fn is_state_address_of(
  address: Address,
  policy: PolicyId,
  staked: Bool,
) -> Bool {
  if staked {
    is_staked_state_address(address, policy)
  } else {
    is_state_address(address, policy)
  }
}

/// The value is exactly `{lovelace, policy.id: 1}`: no token dust, no skim (I3). Compared as Plutus data with the
/// lovelace entry written out even when `lovelace` is 0, as JuLC builds it (a token-only value is not exact for 0).
///
/// JuLC twin: ValidatorGenerator's `exactValue(value, policy, id, lovelace)`.
pub fn exact_value(
  value: Value,
  policy: PolicyId,
  id: ByteArray,
  lovelace: Int,
) -> Bool {
  let expected: Pairs<ByteArray, Pairs<ByteArray, Int>> = [
    Pair(#"", [Pair(#"", lovelace)]), Pair(policy, [Pair(id, 1)]),
  ]
  let actual: Data = value
  let wanted: Data = expected
  actual == wanted
}

/// `output` carries no reference script: the optional's constructor is 1 (None), its fields unread; any other constructor
/// is not None, and a reference script that is not a constructor fails.
///
/// JuLC twin: `out.referenceScript().isEmpty()` (FstPair(UnConstrData(x)) == 1).
pub fn has_no_reference_script(output: Output) -> Bool {
  is_none_data(output.reference_script)
}

/// The spend handler's datum argument has an Option's shape: Some (constructor 0) with exactly one field, or None (1)
/// with none. The field is never read or cast (an object's, a keyed node's or an intent's datum passes as the state's
/// does); a datum argument that is not a constructor fails.
///
/// JuLC twin: the compiler's strict boundary for the spend entrypoint's `Optional<PlutusData>` datum
/// (StrictBoundaryGenerator.checkOptional with a Data element, checked before the handler runs; untraced).
pub fn datum_option_ok(datum: Data) -> Bool {
  let c = builtin.un_constr_data(datum)
  let tag = builtin.fst_pair(c)
  let fields = builtin.snd_pair(c)
  if tag == 0 {
    if builtin.null_list(fields) {
      False
    } else {
      builtin.null_list(builtin.tail_list(fields))
    }
  } else if tag == 1 {
    builtin.null_list(fields)
  } else {
    False
  }
}

/// The inline datum of `output`; fails when the output has no datum or a datum hash.
///
/// JuLC twin: `OutputLib.getInlineDatum(out)` (its `NoOutputDatum` and `OutputDatumHash` arms call `Builtins.error()`).
pub fn inline_datum(output: Output) -> Data {
  expect InlineDatum(datum) = output.datum
  datum
}

/// The serialised state is at most `max_datum_bytes` (I13).
///
/// JuLC twin: ValidatorGenerator's `datumFits(d)` (with `MAX_DATUM_BYTES`).
pub fn datum_fits(state: Data, max_datum_bytes: Int) -> Bool {
  bytearray.length(cbor.serialise(state)) <= max_datum_bytes
}

/// The unique continuing output of an action: same address as `own`, inline datum == `next`, no reference script,
/// and exactly `lovelace` plus the thread token (I3, I4). The deposit is never spent by an action (I14). Fails (rather
/// than answering False) when no output or several carry the token, or when the carrier has no inline datum, as JuLC.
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
  // Fails (as JuLC's getInlineDatum does) when the continuing output has no inline datum, whatever else is wrong with it:
  // an `expect` is evaluated where it stands, before any check below.
  expect InlineDatum(actual) = output.datum
  // JuLC's strict datumOk reads the inline datum's field (getInlineDatum) whatever the address: forced here, so an
  // InlineDatum without its field fails as there (review V20 on #238; M1 round 5 and #238 r10 carry the same fix).
  expect builtin.choose_data(actual, True, True, True, True, True)
  // JuLC's continues computes each conjunct as a local, strictly, then joins them: the reference script's constructor is
  // read (and fails when it is not one) whatever the address. No other conjunct can fail or trace, so reading it first,
  // ahead of the lazy `and`, gives JuLC's verdict on every context.
  and {
    has_no_reference_script(output),
    output.address == own.output.address,
    actual == next,
    datum_fits(next, max_datum_bytes),
    lovelace >= min_ada,
    exact_value(output.value, policy, id, lovelace),
  }
}

// ---- tests: one per check, accepted and refused (the JuLC twins' behaviour) ------------------------------------------

const policy = #"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

const thread =
  #"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

const other_policy = #"dddddddddddddddddddddddddddddddddddddddddddddddddddddddd"

const key = #"cccccccccccccccccccccccccccccccccccccccccccccccccccccccc"

const seed =
  OutputReference {
    transaction_id: #"0000000000000000000000000000000000000000000000000000000000000000",
    output_index: 258,
  }

fn state_address() -> Address {
  Address { payment_credential: Script(policy), stake_credential: None }
}

fn holding(lovelace: Int) -> Value {
  assets.from_lovelace(lovelace) |> assets.add(policy, thread, 1)
}

fn carrier(datum: Datum, lovelace: Int) -> Output {
  Output {
    address: state_address(),
    value: holding(lovelace),
    datum,
    reference_script: None,
  }
}

fn own() -> Input {
  Input { output_reference: seed, output: carrier(InlineDatum(1), 2000000) }
}

fn spending(outputs: List<Output>) -> Transaction {
  Transaction { ..transaction.placeholder, inputs: [own()], outputs }
}

fn continues_with(outputs: List<Output>, next: Data, lovelace: Int) -> Bool {
  continues(
    spending(outputs),
    own(),
    policy,
    thread,
    next,
    lovelace,
    2000000,
    64,
  )
}

test token_name_hashes_the_seed_with_a_two_byte_index() {
  token_name(seed) == blake2b_256(
    bytearray.concat(seed.transaction_id, #"0102"),
  )
}

test token_name_fails_past_a_two_byte_index() fail {
  bytearray.length(token_name(OutputReference { ..seed, output_index: 65536 })) == 32 || True
}

test is_instance_token_is_32_bytes() {
  is_instance_token(thread) && !is_instance_token(policy)
}

test seed_consumed_looks_at_the_inputs() {
  and {
    seed_consumed([own()], seed),
    !seed_consumed([own()], OutputReference { ..seed, output_index: 1 }),
    !seed_consumed([], seed),
  }
}

test mints_exactly_one_token() {
  let other = assets.from_asset(other_policy, #"01", 5)
  and {
    mints_exactly_one(assets.from_asset(policy, thread, 1), policy, thread),
    mints_exactly_one(
      assets.merge(other, assets.from_asset(policy, thread, 1)),
      policy,
      thread,
    ),
    !mints_exactly_one(assets.from_asset(policy, thread, 2), policy, thread),
    !mints_exactly_one(
      assets.from_asset(policy, thread, 1) |> assets.add(policy, #"01", 1),
      policy,
      thread,
    ),
    !mints_exactly_one(
      assets.from_asset(policy, thread, 1) |> assets.add(policy, #"01", -1),
      policy,
      thread,
    ),
    !mints_exactly_one(assets.zero, policy, thread),
    !mints_exactly_one(assets.from_asset(policy, #"01", 1), policy, thread),
  }
}

test only_burns_one_per_name() {
  and {
    only_burns(assets.from_asset(policy, thread, -1), policy),
    only_burns(
      assets.from_asset(policy, thread, -1) |> assets.add(policy, #"01", -1),
      policy,
    ),
    only_burns(
      assets.from_asset(policy, thread, -1)
        |> assets.add(other_policy, #"01", 3),
      policy,
    ),
    !only_burns(assets.from_asset(policy, thread, -2), policy),
    !only_burns(
      assets.from_asset(policy, thread, -1) |> assets.add(policy, #"01", 1),
      policy,
    ),
    !only_burns(assets.from_asset(other_policy, thread, -1), policy),
    !only_burns(assets.zero, policy),
  }
}

test id_of_reads_the_single_thread_token() {
  id_of(holding(5) |> assets.add(other_policy, #"01", 9), policy) == thread
}

test id_of_fails_on_two_names() fail {
  id_of(holding(5) |> assets.add(policy, #"01", 1), policy) == thread || True
}

test id_of_fails_on_a_quantity_of_two() fail {
  id_of(assets.from_lovelace(5) |> assets.add(policy, thread, 2), policy) == thread || True
}

test id_of_fails_without_a_token() fail {
  id_of(assets.from_lovelace(5), policy) == thread || True
}

test unique_output_with_finds_the_carrier() {
  let plain = Output { ..carrier(NoDatum, 5), value: assets.from_lovelace(5) }
  unique_output_with([plain, carrier(NoDatum, 7), plain], policy, thread).value == holding(
    7,
  )
}

test unique_output_with_fails_without_a_carrier() fail {
  unique_output_with([], policy, thread).value == holding(7) || True
}

test unique_output_with_fails_on_two_carriers() fail {
  unique_output_with([carrier(NoDatum, 7), carrier(NoDatum, 7)], policy, thread).value == holding(
    7,
  ) || True
}

test is_state_address_has_no_stake_credential_and_a_script() {
  and {
    is_state_address(state_address(), policy),
    !is_state_address(
      Address {
        ..state_address(),
        stake_credential: Some(Inline(VerificationKey(key))),
      },
      policy,
    ),
    !is_state_address(
      Address { ..state_address(), payment_credential: VerificationKey(policy) },
      policy,
    ),
    !is_state_address(state_address(), other_policy),
  }
}

test exact_value_is_exact() {
  and {
    exact_value(holding(5), policy, thread, 5),
    !exact_value(holding(6), policy, thread, 5),
    !exact_value(
      holding(5) |> assets.add(other_policy, #"01", 1),
      policy,
      thread,
      5,
    ),
    !exact_value(holding(5) |> assets.add(policy, #"01", 1), policy, thread, 5),
    !exact_value(
      assets.from_lovelace(5) |> assets.add(policy, thread, 2),
      policy,
      thread,
      5,
    ),
    !exact_value(assets.from_lovelace(5), policy, thread, 5),
    // JuLC writes the lovelace entry even for 0: a token-only value is not exact.
    !exact_value(assets.from_asset(policy, thread, 1), policy, thread, 0),
  }
}

test datum_fits_measures_the_serialised_datum() {
  and {
    datum_fits(1, 1),
    !datum_fits(#"0000", 2),
    datum_fits(#"0000", 3),
  }
}

test inline_datum_reads_an_inline_datum() {
  let expected: Data = 42
  inline_datum(carrier(InlineDatum(42), 5)) == expected
}

test inline_datum_fails_on_no_datum() fail {
  inline_datum(carrier(NoDatum, 5)) == inline_datum(carrier(InlineDatum(1), 5)) || True
}

test inline_datum_fails_on_a_datum_hash() fail {
  inline_datum(carrier(DatumHash(policy), 5)) == inline_datum(
    carrier(InlineDatum(1), 5),
  ) || True
}

test continues_accepts_the_exact_continuing_output() {
  continues_with([carrier(InlineDatum(2), 2000000)], 2, 2000000)
}

test continues_refuses_each_broken_part() {
  and {
    !continues_with([carrier(InlineDatum(3), 2000000)], 2, 2000000),
    !continues_with(
      [
        Output {
          ..carrier(InlineDatum(2), 2000000),
          reference_script: Some(policy),
        },
      ],
      2,
      2000000,
    ),
    !continues_with(
      [
        Output {
          ..carrier(InlineDatum(2), 2000000),
          address: Address {
            ..state_address(),
            stake_credential: Some(Inline(VerificationKey(key))),
          },
        },
      ],
      2,
      2000000,
    ),
    // Less than the deposit, and a value that is not the one the call computed.
    !continues_with([carrier(InlineDatum(2), 1999999)], 2, 1999999),
    !continues_with([carrier(InlineDatum(2), 2000001)], 2, 2000000),
    // A datum over max_datum_bytes (64).
    !continues_with(
      [carrier(InlineDatum(bytearray.from_int_big_endian(0, 70)), 2000000)],
      bytearray.from_int_big_endian(0, 70),
      2000000,
    ),
  }
}

test continues_fails_on_a_datum_hash() fail {
  continues_with([carrier(DatumHash(policy), 2000000)], 2, 2000000) || True
}

test continues_fails_on_a_datum_hash_at_another_address() fail {
  continues_with(
    [
      Output {
        ..carrier(DatumHash(policy), 2000000),
        address: Address {
          ..state_address(),
          stake_credential: Some(Inline(VerificationKey(key))),
        },
      },
    ],
    2,
    2000000,
  ) || True
}

test continues_fails_on_no_datum_at_another_address() fail {
  continues_with(
    [
      Output {
        ..carrier(NoDatum, 2000000),
        address: Address {
          ..state_address(),
          stake_credential: Some(Inline(VerificationKey(key))),
        },
      },
    ],
    2,
    2000000,
  ) || True
}

test continues_fails_on_no_datum() fail {
  continues_with([carrier(NoDatum, 2000000)], 2, 2000000) || True
}

test continues_fails_on_two_carriers() fail {
  continues_with(
    [carrier(InlineDatum(2), 2000000), carrier(InlineDatum(2), 2000000)],
    2,
    2000000,
  ) || True
}

// The by-key lookups on values the stdlib can build (canonical). A value out of order exists only as data in a hand-built
// context (an opaque Value cannot be cast to): AikenLedgerValueParityTest (julc-state-processor) runs those against JuLC.
test ledger_reads_by_key() {
  let v = holding(7)
    |> assets.add(other_policy, #"01", 5)
    |> assets.add(policy, #"01", -2)
  and {
    ledger_lovelace(v) == 7,
    ledger_quantity(v, policy, thread) == 1,
    ledger_quantity(v, policy, #"01") == -2,
    ledger_quantity(v, other_policy, #"01") == 5,
    ledger_quantity(v, other_policy, #"02") == 0,
    ledger_quantity(v, key, #"01") == 0,
    ledger_tokens(v, policy) == [Pair(#"01", -2), Pair(thread, 1)],
    ledger_tokens(v, key) == [],
    ledger_lovelace(assets.from_asset(policy, thread, 1)) == 0,
  }
}

// The by-key searches on raw data (a value out of the ledger's form exists only as data): keys compared as data, a key
// that is not a byte string passed over (as EqualsData passes it), the search stopping at the first match (as JuLC's
// _tokensOf and _assetOf stop), and only the matching quantity decoded.
test by_key_searches_compare_keys_as_data() {
  let ts = builtin.map_data([Pair(builtin.b_data(thread), builtin.i_data(1))])
  let ps = [
    Pair(builtin.i_data(5), builtin.i_data(0)),
    Pair(builtin.b_data(policy), ts),
    Pair(builtin.b_data(policy), builtin.i_data(0)),
  ]
  and {
    tokens_data_in(ps, builtin.b_data(policy)) == ts,
    tokens_data_in(ps, builtin.b_data(key)) == builtin.map_data([]),
    quantity_in(builtin.un_map_data(ts), builtin.b_data(thread)) == 1,
    quantity_in(
      [
        Pair(builtin.i_data(7), builtin.b_data(#"00")),
        Pair(builtin.b_data(#"01"), builtin.i_data(3)),
        Pair(builtin.b_data(#"01"), builtin.b_data(#"00")),
      ],
      builtin.b_data(#"01"),
    ) == 3,
    quantity_in([], builtin.b_data(#"01")) == 0,
  }
}

test by_key_quantity_decodes_the_matching_quantity() fail {
  quantity_in(
    [Pair(builtin.b_data(#"01"), builtin.b_data(#"00"))],
    builtin.b_data(#"01"),
  ) == 0 || True
}

test credential_hash_takes_either_kind() {
  and {
    credential_hash(
      Address { payment_credential: Script(policy), stake_credential: None },
    ) == policy,
    credential_hash(
      Address {
        payment_credential: VerificationKey(key),
        stake_credential: None,
      },
    ) == key,
  }
}

test credentials_dispatch_on_the_tag() {
  let key_c: Data = VerificationKey(key)
  let script_c: Data = Script(policy)
  let longer: Data = builtin.constr_data(
    1,
    [builtin.b_data(policy), builtin.i_data(5)],
  )
  and {
    credential_tag(key_c) == 0,
    credential_tag(script_c) == 1,
    is_key_credential(key_c),
    !is_key_credential(script_c),
    is_script_credential(script_c),
    credential_hash_of(script_c) == policy,
    // Fields after the hash are never read.
    is_script_credential(longer),
    credential_hash_of(longer) == policy,
  }
}

test credential_tag_fails_on_another_constructor() fail {
  credential_tag(builtin.constr_data(2, [builtin.b_data(policy)])) == 2 || True
}

test credential_tag_fails_on_a_hash_that_is_not_bytes() fail {
  credential_tag(builtin.constr_data(1, [builtin.i_data(7)])) == 1 || True
}

test credential_is_reads_kind_and_hash() {
  let key_c: Data = VerificationKey(key)
  let script_c: Data = Script(policy)
  let longer: Data = builtin.constr_data(
    1,
    [builtin.b_data(policy), builtin.i_data(5)],
  )
  and {
    credential_is(script_c, 1, policy),
    !credential_is(script_c, 0, policy),
    !credential_is(script_c, 1, other_policy),
    credential_is(key_c, 0, key),
    !credential_is(key_c, 1, key),
    credential_is(longer, 1, policy),
  }
}

test credential_is_decodes_the_hash_whichever_kind_is_asked() fail {
  credential_is(builtin.constr_data(1, [builtin.i_data(7)]), 0, key) || True
}

test has_no_reference_script_reads_the_tag() {
  and {
    has_no_reference_script(carrier(NoDatum, 7)),
    !has_no_reference_script(
      Output { ..carrier(NoDatum, 7), reference_script: Some(policy) },
    ),
  }
}

test datum_option_ok_takes_the_option_shape_only() {
  let i7 = builtin.i_data(7)
  and {
    datum_option_ok(builtin.constr_data(0, [i7])),
    datum_option_ok(builtin.constr_data(1, [])),
    // The field is never read: any data is a Some.
    datum_option_ok(builtin.constr_data(0, [builtin.b_data(#"00")])),
    !datum_option_ok(builtin.constr_data(0, [])),
    !datum_option_ok(builtin.constr_data(0, [i7, i7])),
    !datum_option_ok(builtin.constr_data(1, [i7])),
    !datum_option_ok(builtin.constr_data(2, [])),
  }
}

test datum_option_ok_fails_on_a_non_constructor() fail {
  datum_option_ok(builtin.i_data(7)) || True
}

test is_none_data_reads_the_tag_only() {
  and {
    is_none_data(builtin.constr_data(1, [])),
    is_none_data(builtin.constr_data(1, [builtin.i_data(9)])),
    !is_none_data(builtin.constr_data(0, [builtin.b_data(policy)])),
    !is_none_data(builtin.constr_data(2, [])),
  }
}

test is_none_data_fails_on_a_non_constructor() fail {
  is_none_data(builtin.i_data(3)) || True
}

test has_no_stake_credential_on_typed_addresses() {
  and {
    has_no_stake_credential(state_address()),
    !has_no_stake_credential(
      Address {
        ..state_address(),
        stake_credential: Some(Inline(VerificationKey(key))),
      },
    ),
  }
}

test is_state_address_data_reads_fields_by_position() {
  let script = builtin.constr_data(1, [builtin.b_data(policy)])
  let none = builtin.constr_data(1, [])
  and {
    is_state_address_data(builtin.constr_data(0, [script, none]), policy),
    // An extra field on the credential, on None, or on the address, and another address tag: unread.
    is_state_address_data(
      builtin.constr_data(
        0,
        [
          builtin.constr_data(1, [builtin.b_data(policy), builtin.i_data(5)]),
          builtin.constr_data(1, [builtin.i_data(9)]),
        ],
      ),
      policy,
    ),
    is_state_address_data(
      builtin.constr_data(0, [script, none, builtin.i_data(7)]),
      policy,
    ),
    is_state_address_data(builtin.constr_data(1, [script, none]), policy),
    is_state_address_data(builtin.constr_data(7, [script, none]), policy),
    // Another script: the stake credential is not read (a missing one does not fail).
    !is_state_address_data(
      builtin.constr_data(0, [builtin.constr_data(1, [builtin.b_data(key)])]),
      policy,
    ),
    !is_state_address_data(
      builtin.constr_data(
        0,
        [builtin.constr_data(0, [builtin.b_data(policy)]), none],
      ),
      policy,
    ),
  }
}

test is_state_address_data_fails_on_a_credential_tag_no_switch_names() fail {
  is_state_address_data(
    builtin.constr_data(
      0,
      [
        builtin.constr_data(2, [builtin.b_data(policy)]),
        builtin.constr_data(1, []),
      ],
    ),
    policy,
  ) || True
}
