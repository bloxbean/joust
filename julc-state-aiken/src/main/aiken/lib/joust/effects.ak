//// The validator's side of a call's effects on native assets (ADR-0007, ADR-0008, ADR-0011 D3): the lifecycle token of
//// an asset-aware state UTxO, the values a method computed folded into canonical ones, the continuing output's exact
//// value, sends delivered through the output registry, the user mint, and deposits made and received. The twins of
//// ValidatorGenerator's asset helpers (`lifecycleTokenOf`, `methodValue`, `continuesValue`, `sendsClaimed`,
//// `mintMatches`, `byAction`, `indexWith`, `depositsInto`, `noDepositsAt`, `depositsMade`, …), over `joust/value`'s
//// model of the native Value builtins.
////
//// The output registry (the OutputVerifier's Rewarding redeemer) is read as raw data, field by field, as JuLC's
//// validator reads it (no constructor or shape check beyond what each access needs); a deposit claim a method sees is
//// decoded into `DepositClaim` (Aiken checks its whole shape: it refuses more than JuLC, never less, I2). Every failure
//// carries no message, as the JuLC twins' builtin failures carry none. Each function computes what its twin computes
//// strictly before any lazy conjunction (I8 order): a binding that can fail is forced where its twin binds it.
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin
use aiken/collection/list
use aiken/collection/pairs
use cardano/address.{Script}
use cardano/assets.{PolicyId}
use cardano/transaction.{
  InlineDatum, Input, Mint, Output, OutputReference, Spend, Transaction,
  Withdraw,
}
use joust/funds.{Deposit, DepositClaim, Funds, Send}
use joust/instance
use joust/value.{Value}

/// True, after `x` is evaluated (a constant cost: the value is wrapped as data, never walked).
fn seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// True, after the Bool `b` is evaluated.
fn seq_bool(b: Bool) -> Bool {
  builtin.if_then_else(b, True, True)
}

// ------------------------------------------------------------------------------------------------ the state UTxO's value

/// The single reserved token (quantity 1) under `policy` in a state UTxO's value; user tokens are ignored. Fails unless
/// exactly one reserved name is there, with quantity 1 (I27).
///
/// JuLC twin: ValidatorGenerator's `lifecycleTokenOf(v, policy)` (`isReserved`: no keyed kind, which the Aiken backend
/// does not support yet).
pub fn lifecycle_token_of(v: assets.Value, policy: PolicyId) -> ByteArray {
  // As JuLC reads it (keys as data in the search, `instance.ledger_tokens_data`): every name decoded, a quantity only
  // for a reserved name.
  let (entries, name, ok) = list.foldl(
    builtin.un_map_data(instance.ledger_tokens_data(v, policy)),
    (0, #"", True),
    fn(t, acc) {
      let (e, nm, good) = acc
      let n = builtin.un_b_data(builtin.fst_pair(t))
      if value.reserved(n) {
        (e + 1, n, good && builtin.un_i_data(builtin.snd_pair(t)) == 1)
      } else {
        (e, nm, good)
      }
    },
  )
  if ok && entries == 1 {
    name
  } else {
    fail
  }
}

/// Under `policy` the transaction only burns reserved names, one token each (I9).
///
/// JuLC twin: ValidatorGenerator's `onlyBurns(mint, policy)` of an asset-aware contract.
pub fn only_burns_reserved(mint: assets.Value, policy: PolicyId) -> Bool {
  // As JuLC's loop reads it: every quantity decoded (no early answer before a malformed one, I8; #238 r5), a name only
  // for a burn of one (`q != -1 || !isReserved(n)`).
  let tokens = builtin.un_map_data(instance.ledger_tokens_data(mint, policy))
  let all_burn = list.foldl(
    tokens,
    True,
    fn(t, ok) {
      if builtin.un_i_data(builtin.snd_pair(t)) != -1 || !value.reserved(
        builtin.un_b_data(builtin.fst_pair(t)),
      ) {
        False
      } else {
        ok
      }
    },
  )
  !builtin.null_list(tokens) && all_burn
}

/// A ledger value (an input's or output's, canonical) as `joust/value`'s.
///
/// JuLC twin: `Builtins.unValueData((PlutusData) (Object) v)`.
pub fn ledger(v: assets.Value) -> Value {
  value.from_ledger(v)
}

/// The native assets of a state UTxO's value: without lovelace and without its own token (`Funds.held`).
///
/// JuLC twin: ValidatorGenerator's `heldOf(v, policy, id)`.
///
/// `v` must be canonical: the generated code passes the own input's ledger value (`ledger(own.output.value)`).
pub fn held_of(v: Value, policy: ByteArray, id: ByteArray) -> Value {
  value.insert_coin_unchecked(
    policy,
    id,
    0,
    value.insert_coin_unchecked(#"", #"", 0, v),
  )
}

/// A transition's `Funds` in a spend: what it was offered, what the instance holds (`held_of` the own input's ledger
/// value `in_value`) and the deposits claimed on its output. One shared builder for every arm (a record literal in each
/// arm costs its fields' construction each time).
///
/// JuLC twin: ValidatorGenerator's `fundsLocal(..)` (`new Funds(policy, id, received, heldOf(inValue, policy, id), ..)`).
pub fn funds_of(
  policy: ByteArray,
  id: ByteArray,
  received: Value,
  in_value: Value,
  deposits: List<DepositClaim>,
) -> Funds {
  Funds {
    policy,
    self: id,
    received,
    held: held_of(in_value, policy, id),
    deposits,
  }
}

/// The ledger value `v` is exactly `expected`, compared as data (a ledger value is canonical).
///
/// JuLC twin: `Builtins.equalsData(Builtins.valueData(expected), (PlutusData) (Object) v)`.
pub fn holds_exactly(v: assets.Value, expected: Value) -> Bool {
  let d: Data = v
  value.data(expected) == d
}

/// A value a method computed, as a canonical value: folded entry by entry, so any order and repeated entries are
/// fine. Mode 0 (sends, deposits): no negative quantity. Mode 1 (accepted): no negative quantity, no lovelace. Mode 2
/// (mint): only `policy`, any sign. Never a reserved name of `policy` (I31). An empty token map adds nothing and is never
/// refused. Fails otherwise.
///
/// JuLC twin: ValidatorGenerator's `methodValue(v, policy, mode)` (`foldPolicies`, `foldTokens`).
pub fn method_value(v: Value, policy: ByteArray, mode: Int) -> Value {
  fold_policies(v, value.none(), policy, mode)
}

fn fold_policies(ps: Value, acc: Value, policy: ByteArray, mode: Int) -> Value {
  when ps is {
    [] -> acc
    [Pair(p, ts), ..rest] -> {
      let own = p == policy
      let ada = builtin.length_of_bytearray(p) == 0
      let empty = list.is_empty(ts)
      if !empty && ( mode == 1 && ada || mode == 2 && !own ) {
        fail
      } else {
        fold_policies(rest, fold_tokens(ts, p, own, acc, mode), policy, mode)
      }
    }
  }
}

fn fold_tokens(
  ts: Pairs<ByteArray, Int>,
  p: ByteArray,
  own: Bool,
  acc: Value,
  mode: Int,
) -> Value {
  when ts is {
    [] -> acc
    [Pair(n, q), ..rest] ->
      if own && value.reserved(n) || mode != 2 && q < 0 {
        fail
      } else {
        fold_tokens(
          rest,
          p,
          own,
          // The accumulator starts at `value.none()` and is only ever built here, so it is canonical; the entry (p, n, q)
          // comes from a redeemer, datum or result, and `insert_coin_unchecked` still refuses its keys over 32 bytes and
          // a quantity out of range (it skips only the accumulator's validity walk).
          value.insert_coin_unchecked(
            p,
            n,
            q + value.lookup_coin_unchecked(p, n, acc),
            acc,
          ),
          mode,
        )
      }
  }
}

/// The unique continuing output with `(policy, id)`: at the own input's address, inline datum `next`, no reference
/// script, the datum within `max_datum_bytes`, at least `min_ada` lovelace expected, and value exactly `expected` (I26).
/// Fails when there is no such single output, or it has no inline datum.
///
/// JuLC twin: ValidatorGenerator's `continuesValue(tx, own, policy, id, next, expected)`.
pub fn continues_value(
  self: Transaction,
  own: Input,
  policy: PolicyId,
  id: ByteArray,
  next: Data,
  expected: Value,
  min_ada: Int,
  max_datum_bytes: Int,
) -> Bool {
  let output = instance.unique_output_with(self.outputs, policy, id)
  expect InlineDatum(actual) = output.datum
  // The datum's field is read here, as JuLC's strict datumOk reads it (an `expect` checks only the tag; #238 r8 V20).
  expect builtin.choose_data(actual, True, True, True, True, True)
  // As instance.continues: JuLC's continuesValue computes each conjunct as a local, strictly, then joins them, so the
  // reference script's constructor is read (tag only, `isEmpty`; a non-constructor fails) whatever the address. Read
  // first, ahead of the lazy `and` (m1a 6b2fd4e0, review D5).
  and {
    instance.has_no_reference_script(output),
    output.address == own.output.address,
    actual == next,
    instance.datum_fits(next, max_datum_bytes),
    // `expected` is a sum of canonical values (the own ledger value, method values, lovelace).
    value.lookup_coin_unchecked(#"", #"", expected) >= min_ada,
    holds_exactly(output.value, expected),
  }
}

// ------------------------------------------------------------------------------------------------ the output registry

/// The output registry: the Rewarding redeemer of the OutputVerifier (`verifier`), if the transaction has one.
fn registry(self: Transaction, verifier: ByteArray) -> Option<Data> {
  pairs.get_first(self.redeemers, Withdraw(Script(verifier)))
}

fn fields(d: Data) -> List<Data> {
  builtin.snd_pair(builtin.un_constr_data(d))
}

/// `OutputClaims.claims()`: the registry's send claims, `OutputClaim { I output, by }`.
fn send_claims(oc: Data) -> List<Data> {
  builtin.un_list_data(builtin.head_list(fields(oc)))
}

/// `OutputClaims.deposits()`: the registry's deposit claims, `DepositClaim { I output, by, value, memo }`.
fn deposit_claims(oc: Data) -> List<Data> {
  builtin.un_list_data(builtin.head_list(builtin.tail_list(fields(oc))))
}

fn claim_output(cl: Data) -> Int {
  builtin.un_i_data(builtin.head_list(fields(cl)))
}

fn claim_by(cl: Data) -> Data {
  builtin.head_list(builtin.tail_list(fields(cl)))
}

fn claim_value(cl: Data) -> Value {
  expect v: Value = builtin.head_list(
    builtin.tail_list(builtin.tail_list(fields(cl))),
  )
  v
}

fn claim_memo(cl: Data) -> Data {
  builtin.head_list(
    builtin.tail_list(builtin.tail_list(builtin.tail_list(fields(cl)))),
  )
}

/// Output `index` of the transaction; fails if there is none.
///
/// JuLC twin: ValidatorGenerator's `outputAt(outputs, index)`.
fn output_at(outputs: List<Output>, index: Int) -> Output {
  expect [_, ..] = outputs
  expect Some(o) = list.at(outputs, index)
  o
}

// ------------------------------------------------------------------------------------------------ sends (I29, I30)

/// Each send's value, folded (mode 0), in order. Computed once: the total and each delivery check read these.
///
/// JuLC twin: the `methodValue(s.value(), policy, 0L)` of ValidatorGenerator's `sendsTotal(sends, policy)` (and of
/// `sendMatches`, which recomputes the same value: deterministic, so reading it here changes no verdict).
pub fn sends_folded(sends: List<Send>, policy: ByteArray) -> List<Value> {
  when sends is {
    [] -> []
    [s, ..rest] -> {
      let v = method_value(s.value, policy, 0)
      [v, ..sends_folded(rest, policy)]
    }
  }
}

/// The total of folded values, summed from the last (as `sendsTotal` adds each send to the total of the rest).
///
/// JuLC twin: ValidatorGenerator's `sendsTotal(sends, policy)`.
pub fn total(vs: List<Value>) -> Value {
  when vs is {
    [] -> value.none()
    // Each `v` is a method value (canonical by construction).
    [v, ..rest] -> value.union_value_unchecked(v, total(rest))
  }
}

/// The ledger value `o` covers the folded value `v`: `valueContains(unValueData(o), v)`. `o` is decoded as `unValueData`
/// decodes it (refused unless canonical: in order, no repeated key, no zero, no empty token map); then, as the builtin,
/// a negative quantity in either operand fails, and every quantity of `v` is at most `o`'s. `v` is a method value,
/// canonical by construction (what `unValueData` would return), so only `o` is decoded.
///
/// No trust in the context's provenance: on any TxInfo, hand-built or ledger-produced, Aiken refuses what JuLC refuses
/// here (a negative or misplaced entry anywhere in `o`, even beside a covered send; #238, Fable's F20, Codex r2 F9).
fn ledger_covers(o: assets.Value, v: Value) -> Bool {
  value.value_contains_unchecked(ledger(o), v)
}

/// A JOUST payout or refund tag: the reference `ref`, or a refund naming it, as an inline datum (I30). Read as JuLC's
/// `isTag` switch reads the datum (review r7 on #238, C21): constructor 2 (inline) compares its field; 0 (none) is not a
/// tag, its fields unread; 1 (hash) has its hash decoded as bytes (the switch binds it) and is not a tag; any other
/// constructor fails.
///
/// JuLC twin: ValidatorGenerator's `isTag(d, ref)`.
fn is_tag(d: Data, ref: Data) -> Bool {
  let Pair(t, fs) = builtin.un_constr_data(d)
  if t == 2 {
    let x = builtin.head_list(fs)
    x == ref || x == builtin.constr_data(0, [ref])
  } else if t == 0 {
    False
  } else if t == 1 {
    expect
      builtin.choose_data(
        builtin.head_list(fs),
        False,
        False,
        False,
        False,
        True,
      )
    False
  } else {
    fail
  }
}

/// Output `o` delivers send `s`: exact address and datum, no reference script, at least its value; never at a spent
/// script's credential (so never a continuing output) and never a JOUST tag (I30).
///
/// JuLC twin: ValidatorGenerator's `sendMatches(tx, o, s, policy)`.
///
/// Read as JuLC reads it (#238 r7, r8 C21): its four locals computed strictly, in its order (`shape`, `covers`,
/// `script`, `fresh`), before the conjunction; the reference script by its constructor only (`isEmpty`);
/// `isScriptAddress` dispatching on the credential's tag and decoding the hash (another constructor fails); and the
/// freshness loop visiting every input (a strict fold: an input after a disqualifying one is still read), each input's
/// condition short-circuiting as JuLC's `(script && sameCredential) || isTag(..)` does.
fn send_matches(self: Transaction, o: Output, s: Send, folded: Value) -> Bool {
  let shape = o.address == s.to && o.datum == s.datum && instance.has_no_reference_script(
    o,
  )
  expect seq_bool(shape)
  let covers = ledger_covers(o.value, folded)
  expect seq_bool(covers)
  let script = instance.credential_tag(o.address.payment_credential) == 1
  expect seq_bool(script)
  let datum: Data = o.datum
  let fresh = list.foldl(
    self.inputs,
    True,
    fn(i, acc) {
      let hit = script && i.output.address.payment_credential == o.address.payment_credential || is_tag(
        datum,
        i.output_reference,
      )
      if hit {
        False
      } else {
        acc
      }
    },
  )
  expect seq_bool(fresh)
  shape && covers && fresh
}

/// Every send is delivered by an output claimed for `by` in the output registry (of the OutputVerifier `verifier`), in
/// order, and no claim for `by` is left over (I29). Fails when sends are made without a registry.
///
/// `folded` is `sends_folded(sends, policy)`, already computed (and forced) by the caller.
///
/// JuLC twin: ValidatorGenerator's `sendsClaimed(tx, by, sends, policy)` (`claimedAll`).
pub fn sends_claimed(
  self: Transaction,
  by: OutputReference,
  sends: List<Send>,
  folded: List<Value>,
  verifier: ByteArray,
) -> Bool {
  when sends is {
    [] -> True
    _ -> {
      expect Some(oc) = registry(self, verifier)
      let b: Data = by
      claimed_all(self, send_claims(oc), b, sends, folded, True)
    }
  }
}

fn claimed_all(
  self: Transaction,
  claims: List<Data>,
  by: Data,
  rest: List<Send>,
  folded: List<Value>,
  ok: Bool,
) -> Bool {
  when claims is {
    [] -> ok && list.is_empty(rest)
    [cl, ..more] ->
      if claim_by(cl) == by {
        when rest is {
          [] -> claimed_all(self, more, by, rest, folded, False)
          [s, ..others] -> {
            expect [f, ..fs] = folded
            claimed_all(
              self,
              more,
              by,
              others,
              fs,
              ok && send_matches(
                self,
                output_at(self.outputs, claim_output(cl)),
                s,
                f,
              ),
            )
          }
        }
      } else {
        claimed_all(self, more, by, rest, folded, ok)
      }
  }
}

// ------------------------------------------------------------------------------------------------ the user mint (I28)

/// The user mint: if the mint redeemer of `policy` is `ByAction(own)` (constructor `by_action`), the policy's whole
/// mint equals `declared` (and the own burn for a destroy); otherwise `declared` is empty (I28).
///
/// JuLC twin: ValidatorGenerator's `mintMatches(tx, policy, own, declared, destroy, id)`.
pub fn mint_matches(
  self: Transaction,
  policy: PolicyId,
  own: OutputReference,
  declared: Value,
  destroy: Bool,
  id: ByteArray,
  by_action: Int,
) -> Bool {
  // The policy's mint as data, as JuLC reads it (`_tokensOf`, keys as data, the map not decoded).
  let minted = instance.ledger_tokens_data(self.mint, policy)
  // JuLC's form, `!nullList(unMapData(minted))` (VG:2121). A comparison `!= []` would be compiled as one of data, and
  // the optimiser drops the `un_map_data` round trip: a policy entry that is not a map would pass (#238 r6, V13).
  let any = !builtin.null_list(builtin.un_map_data(minted))
  let o: Data = own
  let by_own = any && when pairs.get_first(self.redeemers, Mint(policy)) is {
    Some(r) -> r == builtin.constr_data(by_action, [o])
    None -> fail
  }
  let expected = if destroy {
    // `declared` is a method value (canonical by construction).
    value.insert_coin_unchecked(policy, id, -1, declared)
  } else {
    declared
  }
  let single = builtin.map_data([Pair(builtin.b_data(policy), minted)])
  if by_own {
    value.data(expected) == single
  } else {
    list.is_empty(declared)
  }
}

/// MINT ByAction: input `by` is a state UTxO (its single lifecycle token) spent with a redeemer whose constructor is in
/// `tags` (a method that may mint), which checks the mint (I28). `staked`: the state address is staked to this script
/// (`stakeSelf`).
///
/// JuLC twin: ValidatorGenerator's `byAction(b, tx, policy)`.
pub fn by_action(
  self: Transaction,
  policy: PolicyId,
  by: OutputReference,
  tags: List<Int>,
  staked: Bool,
) -> Bool {
  list.foldl(
    self.inputs,
    False,
    fn(i, found) {
      if !found && i.output_reference == by && instance.is_state_address_of(
        i.output.address,
        policy,
        staked,
      ) {
        let tok = lifecycle_token_of(i.output.value, policy)
        expect seq(tok)
        expect Some(rd) = pairs.get_first(
          self.redeemers,
          Spend(i.output_reference),
        )
        let tag = builtin.fst_pair(builtin.un_constr_data(rd))
        builtin.length_of_bytearray(tok) > 0 && list.has(tags, tag)
      } else {
        found
      }
    },
  )
}

// ------------------------------------------------------------------------------------------------ deposits (ADR-0011 D3)

/// The index of the unique output holding `token` of `policy` at that script's address; fails otherwise (an output
/// holding it elsewhere counts as two).
///
/// JuLC twin: ValidatorGenerator's `indexWith(tx, policy, token)`.
pub fn index_with(self: Transaction, policy: ByteArray, token: ByteArray) -> Int {
  let (_, at, count) = list.foldl(
    self.outputs,
    (0, -1, 0),
    fn(o, acc) {
      let (k, at, count) = acc
      if instance.ledger_quantity(o.value, policy, token) > 0 {
        // As JuLC's `isScriptAddress(a) && equals(credentialHash(a), policy)`: one dispatch, the hash decoded (#238 r7).
        let home = instance.credential_is(
          o.address.payment_credential,
          1,
          policy,
        )
        (
          k + 1,
          k,
          count + if home {
            1
          } else {
            2
          },
        )
      } else {
        (k + 1, at, count)
      }
    },
  )
  if count == 1 {
    at
  } else {
    fail
  }
}

fn keep_at(ds: List<Data>, at: Int) -> List<Data> {
  list.filter(ds, fn(d) { claim_output(d) == at })
}

/// The deposits claimed on this call's continuing output (`(policy, id)`), in registry order, each value canonical (I40).
///
/// JuLC twin: ValidatorGenerator's `depositsInto(tx, policy, id)` (with `ValueAdapter.claimsFromWire`).
pub fn deposits_into(
  self: Transaction,
  policy: ByteArray,
  id: ByteArray,
  verifier: ByteArray,
) -> List<DepositClaim> {
  let at = index_with(self, policy, id)
  expect seq(at)
  when registry(self, verifier) is {
    Some(oc) ->
      list.map(
        keep_at(deposit_claims(oc), at),
        fn(d) {
          expect by: OutputReference = claim_by(d)
          DepositClaim {
            output: claim_output(d),
            by,
            value: value.from_wire(claim_value(d)),
            memo: claim_memo(d),
          }
        },
      )
    None -> []
  }
}

/// No deposit claim names the continuing output of `(policy, id)` (a transition that is not `@Receives`, I40).
///
/// JuLC twin: ValidatorGenerator's `noDepositsAt(tx, policy, id)`.
pub fn no_deposits_at(
  self: Transaction,
  policy: ByteArray,
  id: ByteArray,
  verifier: ByteArray,
) -> Bool {
  when registry(self, verifier) is {
    Some(oc) -> {
      let claims = deposit_claims(oc)
      list.is_empty(keep_at(claims, index_with(self, policy, id)))
    }
    None -> True
  }
}

/// The total value of received deposits, each folded (mode 0: never a reserved name of `policy`).
///
/// JuLC twin: ValidatorGenerator's `depositedTotal(ds, policy)`.
pub fn deposited_total(ds: List<DepositClaim>, policy: ByteArray) -> Value {
  when ds is {
    [] -> value.none()
    [d, ..rest] ->
      value.union_value_unchecked(
        method_value(d.value, policy, 0),
        deposited_total(rest, policy),
      )
  }
}

/// The total value of deposits made, each folded (mode 0).
///
/// JuLC twin: ValidatorGenerator's `depositsTotal(ds, policy)`.
pub fn deposits_total(ds: List<Deposit>, policy: ByteArray) -> Value {
  when ds is {
    [] -> value.none()
    [d, ..rest] ->
      value.union_value_unchecked(
        method_value(d.value, policy, 0),
        deposits_total(rest, policy),
      )
  }
}

/// I40: each deposit goes to a distinct instance (32 bytes) spent in this transaction, never the own one, and one
/// registry claim by `by` names that instance's continuing output with the same value and memo; no other claim names
/// `by`. Without a registry, only no deposits.
///
/// JuLC twin: ValidatorGenerator's `depositsMade(tx, by, deposits, policy, id)`.
pub fn deposits_made(
  self: Transaction,
  by: OutputReference,
  deposits: List<Deposit>,
  policy: ByteArray,
  id: ByteArray,
  verifier: ByteArray,
) -> Bool {
  when registry(self, verifier) is {
    None -> list.is_empty(deposits)
    Some(oc) -> {
      let claims = deposit_claims(oc)
      let b: Data = by
      let mine = list.foldl(
        claims,
        0,
        fn(cl, n) {
          if claim_by(cl) == b {
            n + 1
          } else {
            n
          }
        },
      )
      expect seq(mine)
      let (made, ok) = made_all(self, claims, b, deposits, policy, id, 0, True)
      ok && mine == made
    }
  }
}

fn made_all(
  self: Transaction,
  claims: List<Data>,
  by: Data,
  rest: List<Deposit>,
  policy: ByteArray,
  id: ByteArray,
  made: Int,
  ok: Bool,
) -> (Int, Bool) {
  when rest is {
    [] -> (made, ok)
    [d, ..more] -> {
      let distinct = !list.any(
        more,
        fn(e) { e.policy == d.policy && e.instance == d.instance },
      )
      // Every input is read, as JuLC's loop reads every one (a `list.any` would stop at the first holder and skip a
      // malformed input after it, which JuLC refuses: #238 r5, V8 / C14). The hit first, so it is always evaluated.
      let spent = list.foldl(
        self.inputs,
        False,
        fn(i, found) {
          instance.ledger_quantity(i.output.value, d.policy, d.instance) == 1 || found
        },
      )
      expect seq_bool(spent)
      let at = index_with(self, d.policy, d.instance)
      expect seq(at)
      let v = value.data(method_value(d.value, policy, 0))
      expect seq(v)
      let claimed = list.foldl(
        claims,
        False,
        fn(cl, found) {
          let hit = claim_by(cl) == by && claim_output(cl) == at && value.data(
            method_value(claim_value(cl), policy, 0),
          ) == v && claim_memo(cl) == d.memo
          hit || found
        },
      )
      // JuLC's `claimed` is a statement (its loop reads the registry) before `ok && distinct && spent && claimed`, so
      // a claim it cannot read fails even where an earlier condition is already False (#238 r10, C31).
      expect seq_bool(claimed)
      let not_self = !(d.policy == policy && d.instance == id)
      made_all(
        self,
        claims,
        by,
        more,
        policy,
        id,
        made + 1,
        ok && distinct && spent && claimed && not_self && builtin.length_of_bytearray(
          d.instance,
        ) == 32,
      )
    }
  }
}

// ------------------------------------------------------------------------------------------------ tests

const pol = #"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

const other = #"0101010101010101010101010101010101010101010101010101010101"

const thread =
  #"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

test lifecycle_token_ignores_user_tokens() {
  let v = assets.from_lovelace(5)
    |> assets.add(pol, thread, 1)
    |> assets.add(pol, #"01", 7)
  lifecycle_token_of(v, pol) == thread
}

test lifecycle_token_refuses_two_reserved_names() fail {
  let v = assets.from_lovelace(5)
    |> assets.add(pol, thread, 1)
    |> assets.add(
        pol,
        #"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
        1,
      )
  lifecycle_token_of(v, pol) == thread || True
}

test lifecycle_token_refuses_a_quantity_of_two() fail {
  let v = assets.from_lovelace(5) |> assets.add(pol, thread, 2)
  lifecycle_token_of(v, pol) == thread || True
}

test only_burns_reserved_names() {
  and {
    only_burns_reserved(assets.from_asset(pol, thread, -1), pol),
    !only_burns_reserved(assets.from_asset(pol, #"01", -1), pol),
    !only_burns_reserved(assets.zero, pol),
  }
}

test method_value_folds_any_order_and_repeats() {
  let v: Value = [
    Pair(other, [Pair(#"02", 1), Pair(#"01", 2), Pair(#"02", 3)]),
    Pair(#"", [Pair(#"", 5)]),
  ]
  method_value(v, pol, 0) == [
    Pair(#"", [Pair(#"", 5)]), Pair(other, [Pair(#"01", 2), Pair(#"02", 4)]),
  ]
}

test method_value_skips_an_empty_token_map() {
  let v: Value = [Pair(#"", []), Pair(other, [])]
  method_value(v, pol, 1) == []
}

test method_value_refuses_lovelace_when_accepted() fail {
  let v: Value = [Pair(#"", [Pair(#"", 5)])]
  method_value(v, pol, 1) == [] || True
}

test method_value_refuses_a_negative_send() fail {
  let v: Value = [Pair(other, [Pair(#"01", -1)])]
  method_value(v, pol, 0) == [] || True
}

test method_value_mints_only_the_own_policy() fail {
  let v: Value = [Pair(other, [Pair(#"01", 1)])]
  method_value(v, pol, 2) == [] || True
}

test method_value_mints_negative_quantities() {
  let v: Value = [Pair(pol, [Pair(#"01", -3)])]
  method_value(v, pol, 2) == [Pair(pol, [Pair(#"01", -3)])]
}

test method_value_never_a_reserved_name_of_the_policy() fail {
  let v: Value = [Pair(pol, [Pair(thread, 1)])]
  method_value(v, pol, 2) == [] || True
}

test method_value_refuses_an_out_of_range_quantity() fail {
  let v: Value = [
    Pair(other, [Pair(#"01", 170141183460469231731687303715884105728)]),
  ]
  method_value(v, pol, 0) == [] || True
}

test held_of_drops_lovelace_and_the_thread_token() {
  // A canonical value (policies ascending): m2a's insert_coin checks its input, as the builtin does.
  let v: Value = [
    Pair(#"", [Pair(#"", 5)]), Pair(other, [Pair(#"01", 2)]),
    Pair(pol, [Pair(thread, 1)]),
  ]
  held_of(v, pol, thread) == [Pair(other, [Pair(#"01", 2)])]
}

// ledger_covers is valueContains(unValueData(o), v): the sent quantity at most the output's, no negative quantity in
// either operand (#238, F20 / F9). The output's other entries are not ignored.
test ledger_covers_a_send_held_in_full() {
  let o = assets.from_lovelace(2) |> assets.add(pol, #"01", 5)
  and {
    ledger_covers(o, [Pair(pol, [Pair(#"01", 5)])]),
    ledger_covers(o, [Pair(pol, [Pair(#"01", 4)])]),
    ledger_covers(o, []),
    !ledger_covers(o, [Pair(pol, [Pair(#"01", 6)])]),
    !ledger_covers(o, [Pair(other, [Pair(#"01", 1)])]),
  }
}

test ledger_covers_refuses_an_unrelated_negative_quantity() fail {
  let o = assets.from_lovelace(2)
    |> assets.add(pol, #"01", 5)
    |> assets.add(other, #"02", -1)
  ledger_covers(o, [Pair(pol, [Pair(#"01", 5)])]) || True
}

test ledger_covers_refuses_a_negative_quantity_beside_the_send() fail {
  let o = assets.from_lovelace(2)
    |> assets.add(pol, #"01", 5)
    |> assets.add(pol, #"02", -1)
  ledger_covers(o, [Pair(pol, [Pair(#"01", 5)])]) || True
}

test ledger_covers_refuses_a_negative_send() fail {
  let o = assets.from_lovelace(2) |> assets.add(pol, #"01", 5)
  ledger_covers(o, [Pair(pol, [Pair(#"01", -1)])]) || True
}

// ADR-0026 D10 (#226 F21) boundary vectors: mint_matches' missing Mint redeemer (a context no ledger builds: the ledger
// runs a policy only with its redeemer), and lifecycle_token_of on a value with no reserved name, which makes by_action's
// non-empty token test dead by construction.
test mint_matches_fails_without_its_mint_redeemer() fail {
  let tx = Transaction {
    ..transaction.placeholder,
    mint: assets.from_asset(pol, thread, -1),
  }
  let own = OutputReference { transaction_id: #"00", output_index: 0 }
  mint_matches(tx, pol, own, value.none(), True, thread, 2) || True
}

test lifecycle_token_refuses_a_value_without_a_reserved_name() fail {
  let v = assets.from_lovelace(5) |> assets.add(pol, #"01", 1)
  builtin.length_of_bytearray(lifecycle_token_of(v, pol)) == 0 || True
}

// ADR-0026 D10 (#226 F21) boundary vectors for seq and seq_bool: Aiken applies an argument before the body, so a value
// that fails refuses where seq stands whether or not seq inspects it (their mutants are BUILTIN exemptions). The value
// carries its own constructor test, as the dsl's decoders do: a bare cast round trip (i_data(un_i_data(d))) is removed
// by Aiken's optimiser and checks nothing.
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

test seq_bool_keeps_a_failing_value_evaluated() fail {
  let must_int = fn(d: Data) -> Int {
    if builtin.choose_data(d, False, False, False, True, False) {
      builtin.un_i_data(d)
    } else {
      fail
    }
  }
  expect seq_bool(must_int(builtin.b_data(#"01")) == 0)
  True
}

// ADR-0026 D10 rule 4 boundary vectors for is_tag. Its guards decide only a datum no send carries (a send's datum is
// NoDatum or InlineDatum by construction: funds.no_datum, funds.inline), so in send_matches a datum where they decide
// never equals the send's: shape is False there, and send_matches answers False whether is_tag fails or not (the
// LEDGER exemptions). Here they are decided alone: a hash that is not bytes, and a constructor no ledger writes.
test is_tag_reads_the_three_ledger_datums() {
  let r = builtin.constr_data(0, [builtin.b_data(#"00"), builtin.i_data(0)])
  and {
    is_tag(builtin.constr_data(2, [r]), r),
    is_tag(builtin.constr_data(2, [builtin.constr_data(0, [r])]), r),
    !is_tag(builtin.constr_data(2, [builtin.i_data(1)]), r),
    !is_tag(builtin.constr_data(0, []), r),
    !is_tag(builtin.constr_data(1, [builtin.b_data(#"00")]), r),
  }
}

test is_tag_fails_on_another_datum_constructor() fail {
  is_tag(builtin.constr_data(3, [builtin.b_data(#"00")]), builtin.i_data(0)) || True
}

test is_tag_fails_on_a_datum_hash_that_is_not_bytes() fail {
  is_tag(builtin.constr_data(1, [builtin.i_data(0)]), builtin.i_data(0)) || True
}
