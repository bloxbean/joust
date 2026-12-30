//// Who may run a call beyond its signers: `@Quorum` (k of n keys sign) and `@AuthorizedBy` (a key signs, or a script
//// approves through a zero withdrawal). The twins of ValidatorGenerator's `quorumOf`, `quorumWellFormed`, `authorized`,
//// `scriptApproves` and `approves` (invariants I32 and I33 of ADR-0009).
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin
use aiken/collection/list
use aiken/collection/pairs
use aiken/primitive/bytearray
use cardano/address.{Credential, Script, VerificationKey}
use cardano/transaction.{Transaction, Withdraw}
use joust/context

/// `org.julclang.state.api.Approval`. On the wire: `Constr 0 [B policy, B target, I action]`.
pub type Approval {
  /// The policy (script hash) of the contract whose call is approved.
  policy: ByteArray,
  /// The instance (or object) the call acts on.
  target: ByteArray,
  /// The call's redeemer constructor tag.
  action: Int,
}

/// `org.julclang.state.api.Approvals`: a governor's Rewarding redeemer. On the wire: `Constr 0 [List approvals]`.
pub type Approvals {
  approvals: List<Approval>,
}

/// At least `threshold >= 1` of the transaction's signatories are in `keys` (I32).
///
/// JuLC twin: ValidatorGenerator's `quorumOf(tx, keys, threshold)`.
pub fn quorum_of(
  self: Transaction,
  keys: List<ByteArray>,
  threshold: Int,
) -> Bool {
  // Every key compared with every signatory, as JuLC's inner loop compares them (a `list.has` would stop at the match
  // and skip a malformed key after it, which JuLC's `ByteStringLib.equals` fails on: #238 r6, C17).
  let count = list.count(
    self.extra_signatories,
    fn(signer) {
      list.foldl(keys, False, fn(key, found) { key == signer || found })
    },
  )
  // JuLC computes the whole count before it tests the threshold (review r8 on #238, C24): forced here, so a malformed
  // signatory fails even under a threshold below 1, which the `&&` would otherwise never reach the count for.
  let enough = count >= threshold
  expect builtin.if_then_else(enough, True, True)
  threshold >= 1 && enough
}

/// The keys are strictly ascending (so distinct), each 28 bytes, and `1 <= threshold <= ` their number (I32).
///
/// JuLC twin: ValidatorGenerator's `quorumWellFormed(keys, threshold)`. Every key is read, as JuLC's loop reads them
/// all while it accumulates `ok` (#244 r4 C41: stopping at the first short key skipped an ill-typed key after it, which
/// JuLC fails on, untraced).
pub fn quorum_well_formed(keys: List<ByteArray>, threshold: Int) -> Bool {
  let (ok, n, _) = list.foldl(
    keys,
    (True, 0, #""),
    fn(key, acc) {
      let (ok, n, previous) = acc
      let bad = bytearray.length(key) != 28 || n > 0 && bytearray.compare(
        previous,
        key,
      ) != Less
      (ok && !bad, n + 1, key)
    },
  )
  and {
    ok,
    threshold >= 1,
    threshold <= n,
  }
}

/// `credential` approves the call `action` on `target` of the contract `policy` (I33): a key signed; a script was
/// withdrawn from in this transaction and, when it has a redeemer (a Plutus script), that redeemer's `Approvals` lists
/// `Approval(policy, target, action)`. Never the contract's own script or one of `verifiers` (JOUST's shared verifiers),
/// which approve anything.
///
/// JuLC twin: ValidatorGenerator's `authorized(tx, c, policy, target, action)` (with `scriptApproves`, `approves` and
/// the verifiers' hash constants).
pub fn authorized(
  self: Transaction,
  credential: Credential,
  policy: ByteArray,
  target: ByteArray,
  action: Int,
  verifiers: List<ByteArray>,
) -> Bool {
  // The constructor is decided on the data, as JuLC's switch decides it: a tag other than 0 and 1 fails (a `when` alone
  // would take it for the last constructor). A credential from the params or a state is not checked before (#236 M1).
  let d: Data = credential
  let tag = builtin.fst_pair(builtin.un_constr_data(d))
  expect tag == 0 || tag == 1
  when credential is {
    // `ContextsLib.signedBy`: every signatory read, as there (#238 r5).
    VerificationKey(key) -> context.signed_by(self, key)
    Script(hash) -> {
      // JuLC's scriptApproves computes the three as statements, in this order, before its `&&`: each can fail (the
      // hash read as bytes, the withdrawals read as a map, a malformed redeemer), so each is forced where JuLC computes
      // it and a failure wins over an earlier answer of False (I8 order; #238 r10, C32).
      let forbidden = hash == policy || list.has(verifiers, hash)
      expect builtin.if_then_else(forbidden, True, True)
      let withdrawn = pairs.has_key(self.withdrawals, credential)
      expect builtin.if_then_else(withdrawn, True, True)
      let bound = when
        pairs.get_first(self.redeemers, Withdraw(credential))
      is {
        None -> True
        Some(redeemer) -> approves(redeemer, policy, target, action)
      }
      expect builtin.if_then_else(bound, True, True)
      !forbidden && withdrawn && bound
    }
  }
}

/// A governor's redeemer lists `Approval(policy, target, action)`, read exactly as JuLC reads it: JuLC's cast checks
/// nothing, so no constructor tag or field count is checked here either (a typed `expect` would refuse redeemers JuLC
/// accepts, and the keeper may be any script, so such a transaction is reachable). Field 0 is read as a list; every
/// element is read (no early exit, as JuLC's loop): its policy, then its target only if the policy matches, then its
/// action only if both match (JuLC's `&&` inside one element).
///
/// JuLC twin: ValidatorGenerator's `approves(rd, policy, target, action)`.
pub fn approves(
  redeemer: Data,
  policy: ByteArray,
  target: ByteArray,
  action: Int,
) -> Bool {
  let approvals = builtin.un_list_data(
    builtin.head_list(builtin.snd_pair(builtin.un_constr_data(redeemer))),
  )
  list.foldl(
    approvals,
    False,
    fn(a, found) {
      let fields = builtin.snd_pair(builtin.un_constr_data(a))
      let hit = builtin.un_b_data(builtin.head_list(fields)) == policy && builtin.un_b_data(
        builtin.head_list(builtin.tail_list(fields)),
      ) == target && builtin.un_i_data(
        builtin.head_list(builtin.tail_list(builtin.tail_list(fields))),
      ) == action
      hit || found
    },
  )
}

// ---- tests: one per check, accepted and refused -------------------------------------------------------------------

const k1 = #"11111111111111111111111111111111111111111111111111111111"

const k2 = #"22222222222222222222222222222222222222222222222222222222"

const k3 = #"33333333333333333333333333333333333333333333333333333333"

const own_policy = #"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

const governor = #"9999999999999999999999999999999999999999999999999999999999"

const verifier = #"7777777777777777777777777777777777777777777777777777777777"

const thread =
  #"0101010101010101010101010101010101010101010101010101010101010101"

fn signed_by(keys: List<ByteArray>) -> Transaction {
  Transaction { ..transaction.placeholder, extra_signatories: keys }
}

test quorum_of_counts_member_signers() {
  and {
    quorum_of(signed_by([k1, k2]), [k1, k2, k3], 2),
    quorum_of(signed_by([k1, k2, k3]), [k1, k2, k3], 3),
    quorum_of(signed_by([k1, #"00"]), [k1, k2], 1),
    !quorum_of(signed_by([k1]), [k1, k2, k3], 2),
    !quorum_of(signed_by([#"00", k3]), [k1, k2], 1),
    // A threshold below one never passes, even with every key signing.
    !quorum_of(signed_by([k1, k2]), [k1, k2], 0),
    !quorum_of(signed_by([k1, k2]), [k1, k2], -1),
  }
}

test quorum_well_formed_wants_ascending_28_byte_keys() {
  and {
    quorum_well_formed([k1, k2, k3], 1),
    quorum_well_formed([k1, k2, k3], 3),
    quorum_well_formed([k2], 1),
    // Out of order, duplicated, or a key of another length.
    !quorum_well_formed([k2, k1], 1),
    !quorum_well_formed([k1, k1], 1),
    !quorum_well_formed([k1, #"22"], 1),
    !quorum_well_formed([#"11", k2], 1),
    // The threshold within 1..n.
    !quorum_well_formed([k1, k2], 0),
    !quorum_well_formed([k1, k2], 3),
    !quorum_well_formed([], 0),
    !quorum_well_formed([], 1),
  }
}

fn withdrawing(hash: ByteArray, redeemer: Option<Approvals>) -> Transaction {
  let credential = Script(hash)
  Transaction {
    ..transaction.placeholder,
    withdrawals: [Pair(credential, 0)],
    redeemers: when redeemer is {
      None -> []
      Some(r) -> {
        let d: Data = r
        [Pair(Withdraw(credential), d)]
      }
    },
  }
}

fn approving(policy: ByteArray, target: ByteArray, action: Int) -> Approvals {
  Approvals { approvals: [Approval { policy, target, action }] }
}

fn as_data(a: Approvals) -> Data {
  let d: Data = a
  d
}

test authorized_accepts_a_signing_key() {
  and {
    authorized(signed_by([k1]), VerificationKey(k1), own_policy, thread, 0, []),
    !authorized(signed_by([k2]), VerificationKey(k1), own_policy, thread, 0, []),
  }
}

test authorized_accepts_an_approving_withdrawal() {
  and {
    // A Plutus script naming this approval, among others.
    authorized(
      withdrawing(
        governor,
        Some(
          Approvals {
            approvals: [
              Approval { policy: own_policy, target: thread, action: 9 },
              Approval { policy: own_policy, target: thread, action: 2 },
            ],
          },
        ),
      ),
      Script(governor),
      own_policy,
      thread,
      2,
      [verifier],
    ),
    // A native script (no redeemer) approves everything it is withdrawn for.
    authorized(
      withdrawing(governor, None),
      Script(governor),
      own_policy,
      thread,
      2,
      [verifier],
    ),
  }
}

test authorized_refuses_each_broken_part() {
  and {
    // Not withdrawn from.
    !authorized(
      Transaction {
        ..transaction.placeholder,
        redeemers: [
          Pair(
            Withdraw(Script(governor)),
            as_data(approving(own_policy, thread, 2)),
          ),
        ],
      },
      Script(governor),
      own_policy,
      thread,
      2,
      [verifier],
    ),
    // An approval of another policy, target or action.
    !authorized(
      withdrawing(governor, Some(approving(#"01", thread, 2))),
      Script(governor),
      own_policy,
      thread,
      2,
      [verifier],
    ),
    !authorized(
      withdrawing(governor, Some(approving(own_policy, #"01", 2))),
      Script(governor),
      own_policy,
      thread,
      2,
      [verifier],
    ),
    !authorized(
      withdrawing(governor, Some(approving(own_policy, thread, 3))),
      Script(governor),
      own_policy,
      thread,
      2,
      [verifier],
    ),
    // The contract's own script and a JOUST verifier approve nothing, however they are withdrawn.
    !authorized(
      withdrawing(own_policy, None),
      Script(own_policy),
      own_policy,
      thread,
      2,
      [verifier],
    ),
    !authorized(
      withdrawing(verifier, None),
      Script(verifier),
      own_policy,
      thread,
      2,
      [verifier],
    ),
  }
}

test approves_fails_on_a_redeemer_that_is_not_approvals() fail {
  approves(42, own_policy, thread, 2) || True
}

test approves_reads_only_what_julc_reads() {
  // JuLC accepts: another constructor, extra fields, and an approval whose policy differs (its target never read).
  let m: Data = Approval { policy: own_policy, target: thread, action: 2 }
  let odd: Data = builtin.constr_data(
    0,
    [builtin.b_data(k1), builtin.i_data(1)],
  )
  and {
    approves(
      builtin.constr_data(1, [builtin.list_data([odd, m]), builtin.i_data(0)]),
      own_policy,
      thread,
      2,
    ),
    approves(
      builtin.constr_data(0, [builtin.list_data([m, odd])]),
      own_policy,
      thread,
      2,
    ),
    !approves(
      builtin.constr_data(0, [builtin.list_data([odd])]),
      own_policy,
      thread,
      2,
    ),
  }
}

test approves_reads_every_element() fail {
  // a malformed element after the match fails, as JuLC's loop reads it
  let m: Data = Approval { policy: own_policy, target: thread, action: 2 }
  approves(
    builtin.constr_data(0, [builtin.list_data([m, builtin.i_data(0)])]),
    own_policy,
    thread,
    2,
  ) || True
}

test authorized_fails_on_a_malformed_redeemer_even_of_a_forbidden_script() fail {
  // JuLC computes `bound` before its `&&`: a malformed redeemer fails the call, never answers False (I8 order).
  let credential = Script(own_policy)
  let malformed: Data = 42
  let self = Transaction {
    ..transaction.placeholder,
    withdrawals: [Pair(credential, 0)],
    redeemers: [Pair(Withdraw(credential), malformed)],
  }
  authorized(self, credential, own_policy, thread, 2, [verifier]) || True
}
