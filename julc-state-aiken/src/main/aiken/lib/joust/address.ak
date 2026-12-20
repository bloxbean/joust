//// `.jsc`'s `Address` and `Credential` (ADR-0018 D5, M2) and `std/address`, with julc-state-api's `AddressAdapter`
//// meaning: the ledger's types (the stdlib's `cardano/address`, the same encoding as JuLC's ledger records), the
//// constructors the language offers, the checked-input rules (every hash 28 bytes, no staking pointer) and the decoders
//// a memo's address or credential goes through, failing with the call's key.
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin
use cardano/address.{
  Address, Credential, Inline, Pointer, Script, VerificationKey,
}
use joust/instance

/// `keyCred(key)`. JuLC twin: `AddressAdapter.keyCred`.
pub fn key_cred(key: ByteArray) -> Credential {
  VerificationKey(key)
}

/// `scriptCred(hash)`. JuLC twin: `AddressAdapter.scriptCred`.
pub fn script_cred(hash: ByteArray) -> Credential {
  Script(hash)
}

/// `wallet(key)`: a key's enterprise address. JuLC twin: `AddressAdapter.wallet`.
pub fn wallet(key: ByteArray) -> Address {
  Address { payment_credential: VerificationKey(key), stake_credential: None }
}

/// `wallet(key, stakeKey)`. JuLC twin: `AddressAdapter.walletStaked`.
pub fn wallet_staked(key: ByteArray, stake_key: ByteArray) -> Address {
  Address {
    payment_credential: VerificationKey(key),
    stake_credential: Some(Inline(VerificationKey(stake_key))),
  }
}

/// `script(hash)`. JuLC twin: `AddressAdapter.script`.
pub fn script(hash: ByteArray) -> Address {
  Address { payment_credential: Script(hash), stake_credential: None }
}

/// `script(hash, stakeKey)`. JuLC twin: `AddressAdapter.scriptStaked`.
pub fn script_staked(hash: ByteArray, stake_key: ByteArray) -> Address {
  Address {
    payment_credential: Script(hash),
    stake_credential: Some(Inline(VerificationKey(stake_key))),
  }
}

/// `a.payment`. JuLC twin: `AddressAdapter.payment`.
pub fn payment(a: Address) -> Credential {
  a.payment_credential
}

// ---- reads, as JuLC's compiled `switch` reads them (#236, the author's address helpers)
//
// AddressAdapter's reads switch over a Credential (and sameAddress over a StakingCredential). JuLC compiles such a switch
// to one dispatch on the constructor tag: each constructor's fields are bound, and decoded by their types, when its
// branch is taken, whether the arm uses them or not (a credential's hash is decoded as a byte string, a pointer's three
// integers as integers); any other tag fails (the switch has no branch for it); fields after the declared ones are never
// read. An address's or an optional's own constructor is never checked: the accessors take the fields where they are,
// and `isPresent` / `isEmpty` read only "tag 0" / "tag 1". So these helpers dispatch on the data, never with a two-way
// `when` on the typed value (which takes its last clause for any other tag and decodes only what a clause binds), and
// never compare a credential or an address as data. AddressParityTest compares each with AddressAdapter compiled by
// JuLC, on raw data.

/// `std/address` `paymentKey(a)`: the key hash `a` is paid to, or None for a script's; the payment credential read as
/// JuLC's switch reads it (its hash decoded whichever its kind; any other constructor fails). JuLC twin:
/// `AddressAdapter.paymentKey`.
pub fn payment_key(a: Address) -> Option<ByteArray> {
  paid_to(a, 0)
}

/// `std/address` `paymentScript(a)`: the script hash `a` is paid to, or None for a key's; read as `payment_key`. JuLC
/// twin: `AddressAdapter.paymentScript`.
pub fn payment_script(a: Address) -> Option<ByteArray> {
  paid_to(a, 1)
}

/// The hash of `a`'s payment credential if it is of kind `kind` (0 key, 1 script), else None: the credential (the
/// address's first field; the address's constructor is not checked) read as JuLC's switch reads it, its hash decoded
/// whichever its kind, any other constructor failing.
fn paid_to(a: Data, kind: Int) -> Option<ByteArray> {
  let Pair(tag, fields) = builtin.un_constr_data(
    builtin.head_list(builtin.snd_pair(builtin.un_constr_data(a))),
  )
  if tag == 0 || tag == 1 {
    // Decoded whichever the kind: read in a condition, so the optimiser neither drops it nor moves it into the branch
    // that returns it (a `let` or an `expect` used once is inlined where it is used, and dropped where it is not).
    let h = builtin.un_b_data(builtin.head_list(fields))
    if builtin.length_of_bytearray(h) < 0 {
      fail
    } else if tag == kind {
      Some(h)
    } else {
      None
    }
  } else {
    fail
  }
}

/// The bytes of a credential of either kind (tag 0 or 1), decoded as a byte string; any other constructor fails. JuLC
/// twin: `AddressAdapter.hashOf`.
pub fn hash_of(c: Credential) -> ByteArray {
  instance.credential_hash_of(c)
}

/// The credential as a `when` over it may read it: of either kind (tag 0 or 1) with its hash decoded; any other
/// constructor fails. A `match` on a credential dispatches on this (the Java lowering's switch over the credential:
/// every arm's hash is decoded, any other tag fails), so a two-way `when` on the result reads as JuLC reads.
pub fn credential_cases(c: Credential) -> Credential {
  expect _ = instance.credential_tag(c)
  c
}

/// `a == b` for credentials (D6: structural, as JuLC compares them): both read as JuLC's switches read them (each hash
/// decoded, any other constructor fails), then the same kind and the same hash. JuLC twin:
/// `AddressAdapter.sameCredential`.
pub fn same_credential(a: Credential, b: Credential) -> Bool {
  same_credential_data(a, b)
}

/// `same_credential` over the credentials' data: also the reading of a purpose handler's ledger values (review C9 on
/// #243), which the validator binds without a decode.
pub fn same_credential_data(a: Data, b: Data) -> Bool {
  let Pair(ta, fa) = builtin.un_constr_data(a)
  if ta == 0 || ta == 1 {
    let ha = builtin.un_b_data(builtin.head_list(fa))
    let Pair(tb, fb) = builtin.un_constr_data(b)
    if tb == 0 || tb == 1 {
      let hb = builtin.un_b_data(builtin.head_list(fb))
      // Both hashes read in the first condition (decoded whatever the kinds); then the kinds.
      if ha == hb {
        ta == tb
      } else {
        False
      }
    } else {
      fail
    }
  } else {
    fail
  }
}

/// `a == b` for addresses (D6: structural, every part), as JuLC reads them: both staking parts taken first (each
/// address's second field, as data: an address with fewer fails), then the payment credentials (`same_credential`), and
/// only when they are the same the staking parts (`same_stake`). The addresses' own constructors are never checked.
/// JuLC twin: `AddressAdapter.sameAddress`.
pub fn same_address(a: Address, b: Address) -> Bool {
  same_address_data(a, b)
}

fn same_address_data(da: Data, db: Data) -> Bool {
  when builtin.snd_pair(builtin.un_constr_data(da)) is {
    [pa, sa, ..] ->
      when builtin.snd_pair(builtin.un_constr_data(db)) is {
        [pb, sb, ..] ->
          if same_credential_data(pa, pb) {
            same_stake(sa, sb)
          } else {
            False
          }
        _ -> fail
      }
    _ -> fail
  }
}

/// `AddressAdapter.sameStake`: `a.isPresent()` (tag 0) then `b.isPresent() && sameStaking(a.get(), b.get())`, else
/// `b.isEmpty()` (tag 1); an optional's other fields are never read.
fn same_stake(a: Data, b: Data) -> Bool {
  let Pair(ta, fa) = builtin.un_constr_data(a)
  let Pair(tb, fb) = builtin.un_constr_data(b)
  if ta == 0 {
    if tb == 0 {
      same_staking(builtin.head_list(fa), builtin.head_list(fb))
    } else {
      False
    }
  } else {
    tb == 1
  }
}

/// `AddressAdapter.sameStaking`: a switch over each staking credential, a hash (tag 0, its credential bound as data) or
/// a pointer (tag 1, its three integers decoded), any other tag failing; two hashes compare their credentials
/// (`same_credential`), two pointers their integers. Every binding is read where JuLC binds it (in a `when` on the
/// fields, or in a condition), never in a `let` the optimiser could move or drop.
fn same_staking(a: Data, b: Data) -> Bool {
  let Pair(ta, fa) = builtin.un_constr_data(a)
  if ta == 0 {
    when fa is {
      [ca, ..] -> {
        let Pair(tb, fb) = builtin.un_constr_data(b)
        if tb == 0 {
          same_credential_data(ca, builtin.head_list(fb))
        } else if tb == 1 {
          decoded(pointer(fb), False)
        } else {
          fail
        }
      }
      _ -> fail
    }
  } else if ta == 1 {
    let x = pointer(fa)
    let Pair(tb, fb) = builtin.un_constr_data(b)
    if tb == 0 {
      decoded(
        x,
        when fb is {
          [_, ..] -> False
          _ -> fail
        },
      )
    } else if tb == 1 {
      same_pointer(x, pointer(fb))
    } else {
      fail
    }
  } else {
    fail
  }
}

/// A pointer's three fields (slot, transaction index, certificate index); fewer fail, more are not read.
fn pointer(fields: List<Data>) -> Pair<Data, Pair<Data, Data>> {
  when fields is {
    [s, t, c, ..] -> Pair(s, Pair(t, c))
    _ -> fail
  }
}

/// `r`, after the pointer's three integers are decoded: they are read in a condition, so the optimiser can neither drop
/// the decoding nor fold it into a re-encoding (`i_data(un_i_data(x))` is `x` to it).
fn decoded(p: Pair<Data, Pair<Data, Data>>, r: Bool) -> Bool {
  let Pair(s, Pair(t, c)) = p
  if ( builtin.un_i_data(s) + builtin.un_i_data(t) + builtin.un_i_data(c) ) * 0 == 0 {
    r
  } else {
    fail
  }
}

/// Two pointers' integers equal, all six decoded first (JuLC binds and decodes them all before it compares): one
/// condition reads them all (a sum of squares is 0 exactly when every difference is).
fn same_pointer(
  x: Pair<Data, Pair<Data, Data>>,
  y: Pair<Data, Pair<Data, Data>>,
) -> Bool {
  let Pair(xs, Pair(xt, xc)) = x
  let Pair(ys, Pair(yt, yc)) = y
  let ds = builtin.un_i_data(xs) - builtin.un_i_data(ys)
  let dt = builtin.un_i_data(xt) - builtin.un_i_data(yt)
  let dc = builtin.un_i_data(xc) - builtin.un_i_data(yc)
  ds * ds + dt * dt + dc * dc == 0
}

/// Whether a send to `a` can be delivered: never to the contract's own script. The payment credential read as JuLC's
/// switch reads it (its hash decoded whichever its kind; any other constructor fails): a script credential with the
/// policy's hash is the only one refused. JuLC twin: `AddressAdapter.notOwnScript`.
pub fn not_own_script(a: Address, policy: ByteArray) -> Bool {
  not_own_script_data(a, policy)
}

fn not_own_script_data(a: Data, policy: ByteArray) -> Bool {
  !instance.credential_is(
    builtin.head_list(builtin.snd_pair(builtin.un_constr_data(a))),
    1,
    policy,
  )
}

// ---- checked inputs, decided on the data (review r1 on #236, M1)
//
// As the JuLC twin, on the data itself, not by matching the typed value: a params value (the validator's parameter,
// which Aiken does not validate) or a read state may hold any constructor, and a `when` on the typed value takes its
// last clause for any other tag and never counts fields. So every tag and every field count is checked here.

/// A checked input: the ledger's encoding of a credential (`Constr 0` or `1` with one field), holding a 28-byte hash.
/// JuLC twin: `AddressAdapter.credentialOk`.
pub fn credential_ok(c: Data) -> Bool {
  credential_data(builtin.un_constr_data(c))
}

/// A checked input: the ledger's encoding of an address (`Constr 0 [payment, staking]`), a checked payment credential,
/// and a staking part that is none (`Constr 1 []`) or a staking hash (`Constr 0 [Constr 0 [credential]]`) with a
/// checked credential; a pointer is refused. JuLC twin: `AddressAdapter.addressOk`. Taken as data: a check's input is
/// data nothing decoded (a typed address is upcast).
pub fn address_ok(a: Data) -> Bool {
  let Pair(tag, fields) = builtin.un_constr_data(a)
  if tag == 0 {
    when fields is {
      [p, s] ->
        credential_data(builtin.un_constr_data(p)) && stake_data(
          builtin.un_constr_data(s),
        )
      _ -> False
    }
  } else {
    False
  }
}

/// `AddressAdapter.credentialData`.
fn credential_data(c: Pair<Int, List<Data>>) -> Bool {
  let Pair(tag, fields) = c
  if tag == 0 || tag == 1 {
    when fields is {
      [h] -> builtin.length_of_bytearray(builtin.un_b_data(h)) == 28
      _ -> False
    }
  } else {
    False
  }
}

/// `AddressAdapter.stakeData`: none (`Constr 1 []`) or a staking hash (`Constr 0 [Constr 0 [credential]]`).
fn stake_data(s: Pair<Int, List<Data>>) -> Bool {
  let Pair(tag, fields) = s
  if tag == 1 {
    fields == []
  } else if tag == 0 {
    when fields is {
      [h] -> {
        let Pair(ht, hf) = builtin.un_constr_data(h)
        if ht == 0 {
          when hf is {
            [c] -> credential_data(builtin.un_constr_data(c))
            _ -> False
          }
        } else {
          False
        }
      }
      _ -> False
    }
  } else {
    False
  }
}

/// A credential decoded from data: `Constr 0` or `1` with one field, a 28-byte hash, else a failure with `k`. JuLC
/// twin: `AddressAdapter.credentialFromData`.
pub fn credential_from_data(d: Data, k: String) -> Credential {
  let Pair(tag, fields) = builtin.un_constr_data(d)
  when fields is {
    [h] ->
      if tag == 0 || tag == 1 {
        let b = builtin.un_b_data(h)
        if builtin.length_of_bytearray(b) == 28 {
          if tag == 0 {
            VerificationKey(b)
          } else {
            Script(b)
          }
        } else {
          fail k
        }
      } else {
        fail k
      }
    _ -> fail k
  }
}

/// An address decoded from data: `Constr 0 [payment, staking]`, the payment a credential as `credential_from_data`'s,
/// the staking part `Constr 1 []` or `Constr 0 [Constr 0 [credential]]`, else a failure with `k`. JuLC twin:
/// `AddressAdapter.addressFromData`.
pub fn address_from_data(d: Data, k: String) -> Address {
  let Pair(tag, fields) = builtin.un_constr_data(d)
  when fields is {
    [p, s] ->
      if tag == 0 {
        let pay = credential_from_data(p, k)
        // Forced here: the payment part is checked before the staking part is unpacked, as the JuLC twin does, so a
        // memo wrong in both refuses with `k` (review r1 on #236, C4).
        expect credential_ok(pay)
        let Pair(st, sf) = builtin.un_constr_data(s)
        if st == 1 {
          when sf is {
            [] -> Address { payment_credential: pay, stake_credential: None }
            _ -> fail k
          }
        } else if st == 0 {
          when sf is {
            [h] -> {
              let Pair(ht, hf) = builtin.un_constr_data(h)
              when hf is {
                [c] ->
                  if ht == 0 {
                    Address {
                      payment_credential: pay,
                      stake_credential: Some(Inline(credential_from_data(c, k))),
                    }
                  } else {
                    fail k
                  }
                _ -> fail k
              }
            }
            _ -> fail k
          }
        } else {
          fail k
        }
      } else {
        fail k
      }
    _ -> fail k
  }
}

// ------------------------------------------------------------------------------------------------ tests

// Review r1 on #236 (M1): tags and field counts are checked on the data; AddressVectorsTest applies malformed data
// (which typed literals cannot hold) and compares with the JuLC twin.

const k28 = #"00000000000000000000000000000000000000000000000000000001"

test constructors_and_reads() {
  and {
    payment_key(wallet(k28)) == Some(k28),
    payment_script(wallet(k28)) == None,
    payment_script(script(k28)) == Some(k28),
    payment(wallet_staked(k28, k28)) == key_cred(k28),
    !not_own_script(script(k28), k28),
    not_own_script(wallet(k28), k28),
    address_ok(script_staked(k28, k28)),
    !address_ok(wallet(#"01")),
    !address_ok(
      Address {
        payment_credential: script_cred(k28),
        stake_credential: Some(Pointer(1, 2, 3)),
      },
    ),
    credential_ok(script_cred(k28)),
  }
}

test decoding_from_data() {
  let a = wallet_staked(k28, k28)
  let d: Data = a
  let c: Data = script_cred(k28)
  address_from_data(d, @"k") == a && credential_from_data(c, @"k") == script_cred(
    k28,
  )
}

test a_short_hash_fails_decoding() fail {
  let c: Data = key_cred(#"01")
  credential_from_data(c, @"k") == key_cred(#"01") || True
}

test a_pointer_fails_decoding() fail {
  let a: Data = Address {
    payment_credential: key_cred(k28),
    stake_credential: Some(Pointer(1, 2, 3)),
  }
  address_from_data(a, @"k") == wallet(k28) || True
}

test same_credential_reads_the_tag_and_the_first_field_only() {
  let key: Data = builtin.constr_data(0, [builtin.b_data(#"0a")])
  let extra: Data = builtin.constr_data(
    0,
    [builtin.b_data(#"0a"), builtin.i_data(0)],
  )
  let script: Data = builtin.constr_data(1, [builtin.b_data(#"0a")])
  and {
    same_credential(VerificationKey(#"0a"), VerificationKey(#"0a")),
    !same_credential(VerificationKey(#"0a"), Script(#"0a")),
    !same_credential(Script(#"0a"), Script(#"0b")),
    same_credential_data(extra, key),
    same_credential_data(key, extra),
    !same_credential_data(extra, script),
  }
}

test same_credential_fails_on_an_unknown_constructor() fail {
  same_credential_data(
    builtin.constr_data(2, [builtin.b_data(#"0a")]),
    builtin.constr_data(0, [builtin.b_data(#"0a")]),
  ) || True
}

// #236 (the author's address helpers): the reads on raw data, as JuLC's switches read it (AddressParityTest compares
// every helper with AddressAdapter compiled by JuLC). Before, a two-way `when` took any tag but 0 for a script and
// decoded only the hashes a clause bound, and equality compared the data.

fn cred(tag: Int, fields: List<Data>) -> Data {
  builtin.constr_data(tag, fields)
}

fn addr(c: Data, s: Data) -> Data {
  builtin.constr_data(0, [c, s])
}

const none_d: Data = builtin.constr_data(1, [])

fn hash_d() -> Data {
  builtin.b_data(k28)
}

fn staked(c: Data) -> Data {
  builtin.constr_data(0, [builtin.constr_data(0, [c])])
}

fn ptr(fields: List<Data>) -> Data {
  builtin.constr_data(0, [builtin.constr_data(1, fields)])
}

test reads_dispatch_on_the_tag() {
  let key = cred(0, [hash_d()])
  let script = cred(1, [hash_d()])
  // Fields after the hash are never read; the address's own constructor is not checked.
  let key_longer = cred(0, [hash_d(), builtin.i_data(1)])
  let odd_address = builtin.constr_data(5, [script, none_d])
  and {
    paid_to(addr(key, none_d), 0) == Some(k28),
    paid_to(addr(key, none_d), 1) == None,
    paid_to(odd_address, 1) == Some(k28),
    paid_to(addr(key_longer, builtin.i_data(9)), 0) == Some(k28),
    not_own_script_data(addr(key, none_d), k28),
    !not_own_script_data(addr(script, none_d), k28),
    not_own_script_data(addr(script, none_d), #"01"),
    same_credential_data(key_longer, key),
    !same_credential_data(key, script),
  }
}

test payment_script_fails_on_another_constructor() fail {
  paid_to(addr(cred(2, [hash_d()]), none_d), 1) == None || True
}

test payment_key_fails_on_another_constructor() fail {
  paid_to(addr(cred(7, [hash_d(), builtin.i_data(1)]), none_d), 0) == None || True
}

test payment_script_decodes_a_keys_hash() fail {
  paid_to(addr(cred(0, [builtin.i_data(7)]), none_d), 1) == None || True
}

test not_own_script_decodes_a_keys_hash() fail {
  not_own_script_data(addr(cred(0, [builtin.i_data(7)]), none_d), k28) || True
}

test not_own_script_fails_on_another_constructor() fail {
  not_own_script_data(addr(cred(3, [hash_d()]), none_d), k28) || True
}

test same_credential_fails_on_another_constructor() fail {
  same_credential_data(cred(7, [hash_d()]), cred(7, [hash_d()])) || True
}

test same_credential_decodes_both_hashes() fail {
  !same_credential_data(cred(0, [hash_d()]), cred(1, [builtin.i_data(7)])) || True
}

test same_address_reads_optionals_by_tag() {
  let key = cred(0, [hash_d()])
  let other = cred(1, [hash_d()])
  and {
    // isPresent is tag 0, isEmpty tag 1; an optional's fields are not read.
    same_address_data(addr(key, builtin.constr_data(2, [])), addr(key, none_d)),
    same_address_data(
      addr(key, builtin.constr_data(1, [builtin.i_data(3)])),
      addr(key, none_d),
    ),
    !same_address_data(addr(key, none_d), addr(key, builtin.constr_data(2, []))),
    // Different payment credentials: the staking parts are not read.
    !same_address_data(addr(key, builtin.i_data(1)), addr(other, none_d)),
    same_address_data(
      builtin.constr_data(5, [key, none_d]),
      builtin.constr_data(3, [key, none_d]),
    ),
    same_address_data(addr(key, staked(key)), addr(key, staked(key))),
    !same_address_data(addr(key, staked(key)), addr(key, staked(other))),
    // A hash against a pointer: false, the hash's credential not decoded.
    !same_address_data(
      addr(key, staked(cred(7, [hash_d()]))),
      addr(key, ptr([builtin.i_data(1), builtin.i_data(2), builtin.i_data(3)])),
    ),
    same_address_data(
      addr(key, ptr([builtin.i_data(1), builtin.i_data(2), builtin.i_data(3)])),
      addr(
        key,
        ptr(
          [
            builtin.i_data(1),
            builtin.i_data(2),
            builtin.i_data(3),
            builtin.i_data(4),
          ],
        ),
      ),
    ),
  }
}

test same_address_needs_both_staking_fields() fail {
  same_address_data(
    builtin.constr_data(0, [cred(0, [hash_d()])]),
    addr(cred(1, [hash_d()]), none_d),
  ) || True
}

test same_address_binds_a_hashs_credential() fail {
  same_address_data(
    addr(
      cred(0, [hash_d()]),
      builtin.constr_data(0, [builtin.constr_data(0, [])]),
    ),
    addr(
      cred(0, [hash_d()]),
      ptr([builtin.i_data(1), builtin.i_data(2), builtin.i_data(3)]),
    ),
  ) || True
}

test same_address_decodes_a_pointers_integers() fail {
  same_address_data(
    addr(
      cred(0, [hash_d()]),
      ptr([builtin.i_data(9), builtin.i_data(2), builtin.b_data(#"00")]),
    ),
    addr(cred(0, [hash_d()]), staked(cred(0, [hash_d()]))),
  ) || True
}

test same_address_decodes_a_pointer_against_a_hash() fail {
  same_address_data(
    addr(cred(0, [hash_d()]), staked(cred(0, [hash_d()]))),
    addr(
      cred(0, [hash_d()]),
      ptr([builtin.b_data(#"00"), builtin.i_data(2), builtin.i_data(3)]),
    ),
  ) || True
}

test same_address_binds_a_hash_against_a_pointer() fail {
  same_address_data(
    addr(
      cred(0, [hash_d()]),
      ptr([builtin.i_data(1), builtin.i_data(2), builtin.i_data(3)]),
    ),
    addr(
      cred(0, [hash_d()]),
      builtin.constr_data(0, [builtin.constr_data(0, [])]),
    ),
  ) || True
}

test payment_key_decodes_its_hash() fail {
  paid_to(addr(cred(0, [builtin.i_data(7)]), none_d), 0) == None || True
}

test payment_key_decodes_a_scripts_hash() fail {
  paid_to(addr(cred(1, [builtin.i_data(7)]), none_d), 0) == None || True
}

test same_address_binds_a_short_pointer() fail {
  same_address_data(
    addr(cred(0, [hash_d()]), staked(cred(0, [hash_d()]))),
    addr(cred(0, [hash_d()]), ptr([builtin.i_data(1)])),
  ) || True
}

test same_address_fails_on_another_staking_constructor() fail {
  same_address_data(
    addr(cred(0, [hash_d()]), staked(cred(0, [hash_d()]))),
    addr(
      cred(0, [hash_d()]),
      builtin.constr_data(0, [builtin.constr_data(2, [cred(0, [hash_d()])])]),
    ),
  ) || True
}
