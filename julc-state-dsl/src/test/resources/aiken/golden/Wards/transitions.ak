//// GENERATED from Wards.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Wards's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use cardano/address.{Address, Credential, Script, VerificationKey}
use joust/address as jaddr
use joust/bytes
use joust/context.{Ctx}
use joust/funds.{Funds} as jfunds
use joust/payout
use joust/value as jvalue
use org/julclang/state/examples/dsl/wards/types.{Outcome, Received, Settled, Share, State}

/// Wards.jsc:16:3 `init(beneficiary: Address, guard: Credential)`
pub fn init(beneficiary: Address, guard: Credential, ctx: Ctx) -> State {
  expect or {
      jaddr.address_ok(beneficiary),
      fail @"#input:mint0.1",
    }
  expect or {
      jaddr.credential_ok(guard),
      fail @"#input:mint0.2",
    }
  State { owner: ctx.caller, beneficiary: beneficiary, guard: guard }
}

/// Wards.jsc:21:3 `action tip(amount: Int) only owner`
pub fn tip(state: State, amount: Int, funds: Funds) -> Outcome {
  // Wards.jsc:22:5
  let j__fx5 = when jaddr.credential_cases(state.guard) is {
    VerificationKey(key) -> {
      // Wards.jsc:23:26
      expect or {
          amount >= 0,
          fail @"#pay:spend0.1",
        }
      let j__payouts1 = if amount == 0 {
          []
        } else {
          payout.add([], key, amount)
        }
      (j__payouts1, [])
    }
    Script(hash) -> {
      // Wards.jsc:24:30
      let j__to2 = jaddr.script(hash)
      let j__v3 = jvalue.lovelace(amount)
      expect j__seq(j__v3)
      expect or {
          jvalue.sendable(j__v3, funds.policy) && jaddr.not_own_script(j__to2, funds.policy),
          fail @"#send:spend0.1",
        }
      let j__sends4 = jfunds.add_send([], j__to2, j__v3, jfunds.no_datum())
      ([], j__sends4)
    }
  }
  expect j__seq(j__fx5)
  let (j__payouts6, j__sends7) = j__fx5
  Outcome { state: state, payouts: j__payouts6, sends: j__sends7 }
}

/// Wards.jsc:31:3 `action spread(shares: List<Share>, policy: Hash, name: Bytes) only owner`
pub fn spread(state: State, shares: List<Share>, policy: ByteArray, name: ByteArray, funds: Funds) -> Outcome {
  expect or {
      check__list__share(shares),
      fail @"#input:spend1.0",
    }
  expect or {
      check__key(policy),
      fail @"#input:spend1.1",
    }
  // Wards.jsc:32:5
  let j__sends13 = list.foldl(shares, [], fn(s, j__sends8) {
    // Wards.jsc:33:7
    let j__sends12 = if s.weight > 0 {
      // Wards.jsc:34:9
      let j__to9 = s.to
      let j__v10 = jvalue.asset(policy, name, s.weight)
      expect j__seq(j__v10)
      expect or {
          jvalue.sendable(j__v10, funds.policy) && jaddr.not_own_script(j__to9, funds.policy),
          fail @"#send:spend1.1",
        }
      let j__sends11 = jfunds.add_send(j__sends8, j__to9, j__v10, jfunds.no_datum())
      j__sends11
    } else {
      j__sends8
    }
    expect j__seq(j__sends12)
    j__sends12
  })
  expect j__seq(j__sends13)
  // Wards.jsc:37:5
  let j__payouts16 = if list.any(shares, fn(s) { jaddr.same_address(s.to, state.beneficiary) }) {
    // Wards.jsc:38:7
    let j__amount14 = 1000000
    expect or {
        j__amount14 >= 0,
        fail @"#pay:spend1.1",
      }
    let j__payouts15 = if j__amount14 == 0 {
        []
      } else {
        payout.add([], state.owner, j__amount14)
      }
    j__payouts15
  } else {
    []
  }
  expect j__seq(j__payouts16)
  Outcome { state: state, payouts: j__payouts16, sends: list.reverse(j__sends13) }
}

/// Wards.jsc:44:3 `action rotate(to: Address, g: Credential) only owner`
pub fn rotate(state: State, to: Address, g: Credential) -> State {
  expect or {
      jaddr.address_ok(to),
      fail @"#input:spend2.0",
    }
  expect or {
      jaddr.credential_ok(g),
      fail @"#input:spend2.1",
    }
  // Wards.jsc:45:5
  expect or {
      (!jaddr.same_address(to, state.beneficiary)) || (!jaddr.same_credential(g, state.guard)),
      fail @"nothing changes",
    }
  // Wards.jsc:46:5
  let j__v19 = if jaddr.payment_script(to) == None {
    True
  } else {
    let j__v18 = bytes.as_hash(when jaddr.payment_script(to) is {
      Some(j__some17) -> j__some17
      None -> #"00"
    })
    expect j__seq(j__v18)
    jaddr.same_credential(g, jaddr.script_cred(j__v18))
  }
  expect j__seq(j__v19)
  expect or {
      j__v19,
      fail @"a script beneficiary is its own guard",
    }
  State { owner: state.owner, beneficiary: to, guard: g }
}

/// Wards.jsc:50:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx, funds: Funds) -> Settled {
  // Wards.jsc:51:5
  let j__amount20 = ctx.balance
  expect or {
      j__amount20 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts21 = if j__amount20 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount20)
    }
  // Wards.jsc:52:5
  let j__sends25 = if !jvalue.is_empty(funds.held) {
    // Wards.jsc:53:7
    let j__to22 = state.beneficiary
    let j__value23 = funds.held
    expect or {
        jaddr.not_own_script(j__to22, funds.policy),
        fail @"#send:spend5.1",
      }
    let j__sends24 = jfunds.add_send([], j__to22, j__value23, jfunds.no_datum())
    j__sends24
  } else {
    []
  }
  expect j__seq(j__sends25)
  Settled { payouts: j__payouts21, sends: j__sends25 }
}

/// Wards.jsc:59:3 `destroy retire() only owner`
pub fn retire(state: State, ctx: Ctx) -> Settled {
  // Wards.jsc:60:5
  let j__amount26 = ctx.balance
  expect or {
      j__amount26 >= 0,
      fail @"#pay:spend6.1",
    }
  let j__payouts27 = if j__amount26 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount26)
    }
  Settled { payouts: j__payouts27, sends: [] }
}

/// Wards.jsc:63:3 `view beneficiaryKey(): Option<Key>`
pub fn beneficiary_key(state: State) -> Option<ByteArray> {
  jaddr.payment_key(state.beneficiary)
}

/// Wards.jsc:64:3 `view guardHash(): Bytes`
pub fn guard_hash(state: State) -> ByteArray {
  when jaddr.credential_cases(state.guard) is {
    VerificationKey(key) -> key
    Script(hash) -> hash
  }
}

/// Wards.jsc:68:3 `view walletOf(k: Key): Address`
pub fn wallet_of(_state: State, k: ByteArray) -> Address {
  jaddr.wallet_staked(k, k)
}

/// Wards.jsc:71:3 `action pair(policy: Hash, a: Bytes, b: Bytes) payable`
pub fn pair(state: State, policy: ByteArray, a: ByteArray, b: ByteArray, _ctx: Ctx, funds: Funds) -> Received {
  expect or {
      check__key(policy),
      fail @"#input:spend3.0",
    }
  // Wards.jsc:72:5
  let j__v28 = jvalue.asset(policy, a, 1)
  expect j__seq(j__v28)
  let j__v29 = jvalue.asset(policy, b, 1)
  expect j__seq(j__v29)
  let j__v30 = jvalue.add(j__v28, j__v29)
  expect j__seq(j__v30)
  expect or {
      jvalue.acceptable(j__v30, funds.policy),
      fail @"#accept:spend3.1",
    }
  expect or {
      jvalue.same(j__v30, funds.received),
      fail @"#funds:spend3.1",
    }
  Received { state: state, accepted: j__v30 }
}

/// Wards.jsc:77:3 `action edges(add: Bool, n: Int, m: Int)`
pub fn edges(state: State, add: Bool, n: Int, m: Int) -> State {
  // Wards.jsc:78:5
  let r = if add {
    let j__v31 = jvalue.lovelace(n)
    expect j__seq(j__v31)
    let j__v32 = jvalue.lovelace(m)
    expect j__seq(j__v32)
    jvalue.add(j__v31, j__v32)
  } else {
    let j__v34 = jvalue.lovelace(n)
    expect j__seq(j__v34)
    let j__v35 = jvalue.lovelace(m)
    expect j__seq(j__v35)
    jvalue.subtract(j__v34, j__v35)
  }
  expect j__seq(r)
  // Wards.jsc:79:5
  let j__v37 = jvalue.lovelace_of(r)
  expect j__seq(j__v37)
  expect or {
      j__v37 == (if add {
    n + m
  } else {
    n - m
  }),
      fail @"the sum or difference",
    }
  state
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A List<Share> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__share(v: Data) -> Bool {
  list.all(builtin.un_list_data(v), fn(x) { check__share(x) })
}

/// (generated) A Share input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__share(v: Data) -> Bool {
  jaddr.address_ok(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v))))
}

/// (generated) A Hash input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}
