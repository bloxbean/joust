//// GENERATED from Guardrail.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Guardrail's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use aiken/collection/pairs
use aiken/math/rational as j__rat
use cardano/address.{Credential}
use joust/address as jaddr
use joust/context.{Ctx}
use joust/ledger as j__ledger
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/guardrail/types.{Config, State}

/// Guardrail.jsc:11:3 `init()`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { owner: ctx.caller }
}

/// Guardrail.jsc:15:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx) -> List<Payout> {
  // Guardrail.jsc:16:5
  let j__amount1 = ctx.balance
  expect or {
      j__amount1 >= 0,
      fail @"#pay:spend0.1",
    }
  let j__payouts2 = if j__amount1 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount1)
    }
  j__payouts2
}

/// Guardrail.jsc:19:3 `propose rail(p: ProposalProcedure)`
pub fn rail(params: Config, p: j__ledger.ProposalProcedure) -> Bool {
  let params__payee = dec__key(params.payee, @"#params:propose0.0")
  expect j__seq(params__payee)
  let params__cap = j__int(params.cap)
  expect j__seq(params__cap)
  if p.deposit > 0 {
    let j__v9 = when p.governance_action is {
      j__ledger.ProtocolParameters { ancestor: id, guardrails: constitution_script, .. } -> {
        let j__v3 = !eq__opt__key(constitution_script, None)
        expect j__seq(j__v3)
        j__v3 && (when id is {
            None -> True
            Some(_) -> False
          })
      }
      j__ledger.HardFork { new_version: protocol_version, .. } -> (protocol_version.major <= 11) && (protocol_version.minor >= 0)
      j__ledger.TreasuryWithdrawal { beneficiaries: withdrawals, .. } -> {
        let j__v4 = total(withdrawals)
        expect j__seq(j__v4)
        ((((j__v4 <= params.cap) && list.all(withdrawals, fn(j__entry5) {
            let Pair(_c, v) = j__entry5
            v > 0
          })) && (!pairs.has_key(withdrawals, jaddr.key_cred(params.payee)))) && (list.length(withdrawals) <= 3)) && (!list.is_empty(withdrawals))
      }
      j__ledger.NoConfidence { .. } -> False
      j__ledger.ConstitutionalCommittee { evicted_members: removed_members, added_members, quorum: new_quorum, .. } -> (((list.length(removed_members) <= 1) && (list.length(pairs.keys(added_members)) <= 2) && (list.any(added_members, fn(j__entry6) {
            let Pair(_c, e) = j__entry6
            e > 100
          }) == False)) && (j__rat.denominator(new_quorum) > 0)) && ((j__rat.numerator(new_quorum) * 3) >= (j__rat.denominator(new_quorum) * 2))
      j__ledger.NewConstitution { constitution, .. } -> !eq__opt__key(constitution.guardrails, None)
      j__ledger.NicePoll -> {
        let j__v8 = jaddr.same_credential(p.return_address, jaddr.key_cred(params.payee))
        expect j__seq(j__v8)
        j__v8 == False
      }
    }
    expect j__seq(j__v9)
    j__v9
  } else {
    False
  }
}

/// Guardrail.jsc:32:3 `fn total`
pub fn total(m: Pairs<Credential, Int>) -> Int {
  list.foldl(m, 0, fn(j__entry11, acc) {
    let Pair(_c, v) = j__entry11
    acc + v
  })
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) A Key input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}

/// (generated) Decodes a Key checked input, failing with k on another shape (ADR-0018 D5).
fn dec__key(d: Data, k: String) -> ByteArray {
  let b = builtin.un_b_data(d)
  expect or {
    builtin.length_of_bytearray(b) == 28,
    fail k,
  }
  b
}

/// (generated) An Int leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}

/// (generated) Equality of Option<Hash> values (ADR-0018 D6): a credential or an option read as JuLC reads it (review C9 on #243).
fn eq__opt__key(a: Option<ByteArray>, b: Option<ByteArray>) -> Bool {
  if j__ledger.is_present(a) {
    if j__ledger.is_present(b) {
      expect Some(x) = a
      expect Some(y) = b
      x == y
    } else {
      False
    }
  } else {
    j__ledger.is_empty(b)
  }
}
