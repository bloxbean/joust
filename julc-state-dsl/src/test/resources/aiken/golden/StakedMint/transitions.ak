//// GENERATED from StakedMint.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// StakedMint's transitions: one function per init, action, destroy and view of the .jsc, in source order, each
//// with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The
//// validator re-runs them; authorisation and every transaction check live in the validator, as in the Java
//// lowering.

use aiken/builtin
use aiken/collection/list
use joust/address as jaddr
use joust/certs as j__certs
use joust/context.{Ctx}
use joust/funds.{Funds, Send} as jfunds
use joust/ledger as j__ledger
use joust/value as jvalue
use org/julclang/state/examples/dsl/staked_mint/types.{Config, Outcome, State}

/// StakedMint.jsc:15:3 `init() payable`
pub fn init(params: Config, ctx: Ctx) -> State {
  expect or {
      check__config(params),
      fail @"#params:mint0.0",
    }
  State { admin: ctx.caller, minted: 0 }
}

/// StakedMint.jsc:20:3 `action forge(name: Bytes, n: Int) only admin`
pub fn forge(state: State, name: ByteArray, n: Int, funds: Funds) -> Outcome {
  // StakedMint.jsc:21:5
  expect or {
      n > 0,
      fail @"forge something",
    }
  // StakedMint.jsc:22:5
  expect or {
      n > 0 && jvalue.mintable(name),
      fail @"#mint:spend0.1",
    }
  let j__mint1 = jvalue.mint_add([], funds.policy, name, n)
  expect j__seq(j__mint1)
  Outcome { state: State { admin: state.admin, minted: state.minted + n }, mint: j__mint1 }
}

/// StakedMint.jsc:27:3 `action melt(name: Bytes, n: Int) only admin`
pub fn melt(state: State, name: ByteArray, n: Int, funds: Funds) -> Outcome {
  // StakedMint.jsc:28:5
  expect or {
      (n > 0) && (n <= state.minted),
      fail @"bad amount",
    }
  // StakedMint.jsc:29:5
  expect or {
      n > 0 && jvalue.mintable(name),
      fail @"#mint:spend1.1",
    }
  let j__mint2 = jvalue.mint_add([], funds.policy, name, -n)
  expect j__seq(j__mint2)
  Outcome { state: State { admin: state.admin, minted: state.minted - n }, mint: j__mint2 }
}

/// StakedMint.jsc:33:3 `withdraw collect(amount: Int) quorum params.council params.quorum`
pub fn collect(params: Config, amount: Int) -> List<Send> {
  let params__payee = dec__key(params.payee, @"#params:withdraw0.0")
  expect j__seq(params__payee)
  // StakedMint.jsc:34:5
  let j__sends6 = if amount > 0 {
    // StakedMint.jsc:35:7
    let j__to3 = jaddr.wallet(params.payee)
    let j__v4 = jvalue.lovelace(amount)
    expect j__seq(j__v4)
    let j__sends5 = jfunds.add_send([], j__to3, j__v4, jfunds.no_datum())
    j__sends5
  } else {
    []
  }
  expect j__seq(j__sends6)
  j__sends6
}

/// StakedMint.jsc:39:3 `certify certificate(cert: TxCert) quorum params.council params.quorum`
pub fn u_6365727469666963617465(params: Config, cert: j__ledger.TxCert) -> Bool {
  let params__pool = j__bytes(params.pool)
  expect j__seq(params__pool)
  j__certs.is_registration(cert) || j__certs.delegates_only_to(cert, params.pool)
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Config input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__config(v: Data) -> Bool {
  check__list__key(builtin.head_list(builtin.snd_pair(builtin.un_constr_data(v)))) && check__key(builtin.head_list(builtin.tail_list(builtin.tail_list(builtin.tail_list(builtin.snd_pair(builtin.un_constr_data(v)))))))
}

/// (generated) A List<Key> input is well formed, read on the data as the JuLC twin reads it: every Key
/// and Hash in it has 28 bytes (ADR-0018 D5).
fn check__list__key(v: Data) -> Bool {
  list.all(builtin.un_list_data(v), fn(x) { check__key(x) })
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

/// (generated) An ByteArray leaf decoded from data: its kind checked on the data, so that the check survives
/// the optimiser (ADR-0018 D5; review r1 on #236, I7).
fn j__bytes(d: Data) -> ByteArray {
  if builtin.choose_data(d, False, False, False, False, True) {
    builtin.un_b_data(d)
  } else {
    fail
  }
}
