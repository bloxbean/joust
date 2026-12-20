//// GENERATED from Coins.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Coins's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use cardano/address.{Address}
use joust/address as jaddr
use joust/bytes
use joust/context.{Ctx}
use joust/crypto
use joust/funds.{Funds} as jfunds
use joust/math
use joust/payout
use joust/value.{Value} as jvalue
use org/julclang/state/examples/dsl/coins/types.{Outcome, Received, Settled, State}

/// Coins.jsc:17:3 `init(beneficiary: Address)`
pub fn init(beneficiary: Address, ctx: Ctx, funds: Funds) -> State {
  expect or {
      jaddr.address_ok(beneficiary),
      fail @"#input:mint0.1",
    }
  // Coins.jsc:18:5
  let j__v3 = if jaddr.payment_script(beneficiary) == None {
    True
  } else {
    let j__v2 = bytes.as_hash(when jaddr.payment_script(beneficiary) is {
      Some(j__some1) -> j__some1
      None -> #"00"
    })
    expect j__seq(j__v2)
    j__v2 != funds.policy
  }
  expect j__seq(j__v3)
  expect or {
      j__v3,
      fail @"the beneficiary cannot be this contract's own script",
    }
  State { owner: ctx.caller, beneficiary: beneficiary, minted: 0, label: crypto.blake2b_224(funds.self) }
}

/// Coins.jsc:28:3 `action lodge(policy: Hash, name: Bytes, n: Int) payable open`
pub fn lodge(state: State, policy: ByteArray, name: ByteArray, n: Int, ctx: Ctx, funds: Funds) -> Received {
  expect or {
      check__key(policy),
      fail @"#input:spend0.0",
    }
  // Coins.jsc:29:5
  expect or {
      n > 0,
      fail @"lodge something",
    }
  // Coins.jsc:30:5
  let j__v4 = tokens(policy, name, math.quot(n, 2))
  expect j__seq(j__v4)
  expect or {
      jvalue.acceptable(j__v4, funds.policy),
      fail @"#accept:spend0.1",
    }
  // Coins.jsc:31:5
  let j__v5 = tokens(policy, name, n - math.quot(n, 2))
  expect j__seq(j__v5)
  expect or {
      jvalue.acceptable(j__v5, funds.policy),
      fail @"#accept:spend0.2",
    }
  let j__accepted6 = jvalue.add(j__v4, j__v5)
  expect j__seq(j__accepted6)
  // Coins.jsc:32:5
  let j__name7 = state.label
  expect or {
      n > 0 && jvalue.mintable(j__name7),
      fail @"#mint:spend0.1",
    }
  let j__mint8 = jvalue.mint_add([], funds.policy, j__name7, n)
  expect j__seq(j__mint8)
  // Coins.jsc:33:5
  let j__to9 = jaddr.wallet(ctx.caller)
  let j__v10 = jvalue.asset(funds.policy, state.label, n)
  expect j__seq(j__v10)
  expect or {
      jvalue.sendable(j__v10, funds.policy),
      fail @"#send:spend0.1",
    }
  let j__sends11 = jfunds.add_send([], j__to9, j__v10, jfunds.no_datum())
  expect or {
      jvalue.same(j__accepted6, funds.received),
      fail @"#funds:spend0.1",
    }
  Received { state: State { owner: state.owner, beneficiary: state.beneficiary, minted: state.minted + n, label: state.label }, sends: j__sends11, mint: j__mint8, accepted: j__accepted6 }
}

/// Coins.jsc:39:3 `action redeem(policy: Hash, name: Bytes, n: Int) payable open`
pub fn redeem(state: State, policy: ByteArray, name: ByteArray, n: Int, _ctx: Ctx, funds: Funds) -> Received {
  expect or {
      check__key(policy),
      fail @"#input:spend1.0",
    }
  // Coins.jsc:40:5
  expect or {
      (n > 0) && (n <= state.minted),
      fail @"bad amount",
    }
  // Coins.jsc:41:5
  let j__v12 = tokens(policy, name, n)
  expect j__seq(j__v12)
  let j__v13 = jvalue.covers(funds.held, j__v12)
  expect j__seq(j__v13)
  expect or {
      j__v13,
      fail @"not enough held",
    }
  // Coins.jsc:42:5
  let j__part14 = funds.policy
  let j__part15 = state.label
  let j__value16 = jvalue.asset(j__part14, j__part15, n)
  expect j__seq(j__value16)
  expect or {
      jvalue.acceptable_asset(j__part14, j__part15, n, funds.policy),
      fail @"#accept:spend1.1",
    }
  // Coins.jsc:43:5
  let j__name17 = state.label
  let j__qty18 = n + 1
  expect or {
      j__qty18 > 0 && jvalue.mintable(j__name17),
      fail @"#mint:spend1.1",
    }
  let j__mint19 = jvalue.mint_add([], funds.policy, j__name17, -j__qty18)
  expect j__seq(j__mint19)
  // Coins.jsc:44:5
  let j__name20 = state.label
  let j__qty21 = 1
  expect or {
      j__qty21 > 0 && jvalue.mintable(j__name20),
      fail @"#mint:spend1.2",
    }
  let j__mint22 = jvalue.mint_add(j__mint19, funds.policy, j__name20, j__qty21)
  expect j__seq(j__mint22)
  // Coins.jsc:45:5
  let j__to23 = state.beneficiary
  let j__v24 = tokens(policy, name, n)
  expect j__seq(j__v24)
  expect or {
      jvalue.sendable(j__v24, funds.policy) && jaddr.not_own_script(j__to23, funds.policy),
      fail @"#send:spend1.1",
    }
  let j__sends25 = jfunds.add_send([], j__to23, j__v24, jfunds.no_datum())
  expect or {
      jvalue.same(j__value16, funds.received),
      fail @"#funds:spend1.1",
    }
  Received { state: State { owner: state.owner, beneficiary: state.beneficiary, minted: state.minted - n, label: state.label }, sends: j__sends25, mint: j__mint22, accepted: j__value16 }
}

/// Coins.jsc:50:3 `action probe(policy: Hash, name: Bytes, n: Int, k: Int) payable open`
pub fn probe(state: State, policy: ByteArray, name: ByteArray, n: Int, k: Int, _ctx: Ctx, funds: Funds) -> Received {
  expect or {
      check__key(policy),
      fail @"#input:spend2.0",
    }
  // Coins.jsc:51:5
  let j__v26 = tokens(policy, name, n)
  expect j__seq(j__v26)
  let j__v27 = jvalue.lovelace(n)
  expect j__seq(j__v27)
  let v = jvalue.add(j__v26, j__v27)
  expect j__seq(v)
  // Coins.jsc:52:5
  let j__v28 = jvalue.scale(k, v)
  expect j__seq(j__v28)
  let w = jvalue.subtract(j__v28, v)
  expect j__seq(w)
  // Coins.jsc:53:5
  let j__v29 = jvalue.quantity(w, policy, name)
  expect j__seq(j__v29)
  let j__v31 = if j__v29 == ((k - 1) * n) {
    let j__v30 = jvalue.lovelace_of(w)
    expect j__seq(j__v30)
    j__v30 == ((k - 1) * n)
  } else {
    False
  }
  expect j__seq(j__v31)
  expect or {
      j__v31,
      fail @"scale",
    }
  // Coins.jsc:54:5
  let j__v32 = jvalue.without_lovelace(v)
  expect j__seq(j__v32)
  let j__v33 = tokens(policy, name, n)
  expect j__seq(j__v33)
  expect or {
      ((j__v32 == j__v33) && (v != jvalue.none())) || (n == 0),
      fail @"withoutLovelace",
    }
  // Coins.jsc:55:5
  let j__v34 = jvalue.subtract(v, v)
  expect j__seq(j__v34)
  expect or {
      jvalue.is_empty(j__v34) && (jvalue.is_empty(v) == (n == 0)),
      fail @"isEmpty",
    }
  // Coins.jsc:56:5
  let j__v35 = jvalue.covers(v, jvalue.none())
  expect j__seq(j__v35)
  expect or {
      j__v35,
      fail @"covers",
    }
  // Coins.jsc:57:5
  let j__value36 = funds.received
  expect or {
      jvalue.acceptable(j__value36, funds.policy),
      fail @"#accept:spend2.1",
    }
  let j__v37 = total(funds.received, policy, name)
  expect j__seq(j__v37)
  expect or {
      jvalue.same(j__value36, funds.received),
      fail @"#funds:spend2.1",
    }
  Received { state: State { owner: state.owner, beneficiary: state.beneficiary, minted: state.minted + j__v37, label: state.label }, sends: [], mint: [], accepted: j__value36 }
}

/// Coins.jsc:62:3 `destroy close() only owner`
pub fn close(state: State, ctx: Ctx, funds: Funds) -> Settled {
  // Coins.jsc:63:5
  expect or {
      state.minted == 0,
      fail @"receipts are outstanding",
    }
  // Coins.jsc:64:5
  let j__amount38 = ctx.balance
  expect or {
      j__amount38 >= 0,
      fail @"#pay:spend5.1",
    }
  let j__payouts39 = if j__amount38 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount38)
    }
  // Coins.jsc:65:5
  let j__sends43 = if !jvalue.is_empty(funds.held) {
    // Coins.jsc:66:7
    let j__to40 = state.beneficiary
    let j__value41 = funds.held
    expect or {
        jaddr.not_own_script(j__to40, funds.policy),
        fail @"#send:spend5.1",
      }
    let j__sends42 = jfunds.add_send([], j__to40, j__value41, jfunds.no_datum())
    j__sends42
  } else {
    []
  }
  expect j__seq(j__sends43)
  Settled { payouts: j__payouts39, sends: j__sends43 }
}

/// Coins.jsc:72:3 `action forge(name: Bytes, n: Int, m: Int) open`
pub fn forge(state: State, name: ByteArray, n: Int, m: Int, funds: Funds) -> Outcome {
  // Coins.jsc:73:5
  expect or {
      n > 0 && jvalue.mintable(name),
      fail @"#mint:spend3.1",
    }
  let j__mint44 = jvalue.mint_add([], funds.policy, name, n)
  expect j__seq(j__mint44)
  // Coins.jsc:74:5
  expect or {
      m > 0 && jvalue.mintable(name),
      fail @"#mint:spend3.2",
    }
  let j__mint45 = jvalue.mint_add(j__mint44, funds.policy, name, -m)
  expect j__seq(j__mint45)
  Outcome { state: state, sends: [], mint: j__mint45 }
}

/// Coins.jsc:79:3 `action give(name: Bytes, k: Int) open`
pub fn give(state: State, name: ByteArray, k: Int, ctx: Ctx, funds: Funds) -> Outcome {
  // Coins.jsc:80:5
  let j__to46 = jaddr.wallet(ctx.caller)
  let j__v47 = jvalue.asset(funds.policy, name, k)
  expect j__seq(j__v47)
  expect or {
      jvalue.sendable(j__v47, funds.policy),
      fail @"#send:spend4.1",
    }
  let j__sends48 = jfunds.add_send([], j__to46, j__v47, jfunds.no_datum())
  Outcome { state: state, sends: j__sends48, mint: [] }
}

/// Coins.jsc:23:3 `fn tokens`
pub fn tokens(policy: ByteArray, name: ByteArray, n: Int) -> Value {
  jvalue.asset(policy, name, n)
}

/// Coins.jsc:25:3 `fn total`
pub fn total(v: Value, policy: ByteArray, name: ByteArray) -> Int {
  let j__v50 = jvalue.lovelace_of(v)
  expect j__seq(j__v50)
  let j__v51 = jvalue.quantity(v, policy, name)
  expect j__seq(j__v51)
  j__v50 + j__v51
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Hash input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: Data) -> Bool {
  builtin.length_of_bytearray(builtin.un_b_data(v)) == 28
}
