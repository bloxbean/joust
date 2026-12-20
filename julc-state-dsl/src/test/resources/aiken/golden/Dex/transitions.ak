//// GENERATED from Dex.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Dex's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/address as jaddr
use joust/context.{Ctx}
use joust/crypto
use joust/funds.{Funds} as jfunds
use joust/math
use joust/payout
use joust/value as jvalue
use org/julclang/state/examples/dsl/dex/types.{Received, Settled, State}

/// Dex.jsc:15:3 `init(tokenPolicy: Hash, tokenName: Bytes)`
pub fn init(token_policy: ByteArray, token_name: ByteArray, ctx: Ctx, funds: Funds) -> State {
  expect or {
      check__key(token_policy),
      fail @"#input:mint0.1",
    }
  State { admin: ctx.caller, token_policy: token_policy, token_name: token_name, lp_name: crypto.blake2b_224(funds.self), lp_supply: 0 }
}

/// Dex.jsc:26:3 `action addLiquidity(tokenIn: Int) payable open`
pub fn add_liquidity(state: State, token_in: Int, ctx: Ctx, funds: Funds) -> Received {
  // Dex.jsc:27:5
  expect or {
      (ctx.received > 0) && (token_in > 0),
      fail @"add both ADA and tokens",
    }
  // Dex.jsc:28:5
  let reserve_token = jvalue.quantity(funds.held, state.token_policy, state.token_name)
  expect j__seq(reserve_token)
  // Dex.jsc:29:5
  let minted = if state.lp_supply == 0 {
    ctx.received
  } else {
    let j__v1 = math.quot(ctx.received * state.lp_supply, ctx.balance)
    expect j__seq(j__v1)
    let j__v2 = math.quot(token_in * state.lp_supply, reserve_token)
    expect j__seq(j__v2)
    math.min(j__v1, j__v2)
  }
  expect j__seq(minted)
  // Dex.jsc:30:5
  expect or {
      minted > 0,
      fail @"deposit too small",
    }
  // Dex.jsc:31:5
  let j__name3 = state.lp_name
  expect or {
      minted > 0 && jvalue.mintable(j__name3),
      fail @"#mint:spend0.1",
    }
  let j__mint4 = jvalue.mint_add([], funds.policy, j__name3, minted)
  expect j__seq(j__mint4)
  // Dex.jsc:32:5
  let j__to5 = jaddr.wallet(ctx.caller)
  let j__v6 = jvalue.asset(funds.policy, state.lp_name, minted)
  expect j__seq(j__v6)
  expect or {
      jvalue.sendable(j__v6, funds.policy),
      fail @"#send:spend0.1",
    }
  let j__sends7 = jfunds.add_send([], j__to5, j__v6, jfunds.no_datum())
  // Dex.jsc:33:5
  let j__part8 = state.token_policy
  let j__part9 = state.token_name
  let j__value10 = jvalue.asset(j__part8, j__part9, token_in)
  expect j__seq(j__value10)
  expect or {
      jvalue.acceptable_asset(j__part8, j__part9, token_in, funds.policy),
      fail @"#accept:spend0.1",
    }
  expect or {
      jvalue.same(j__value10, funds.received),
      fail @"#funds:spend0.1",
    }
  Received { state: State { admin: state.admin, token_policy: state.token_policy, token_name: state.token_name, lp_name: state.lp_name, lp_supply: state.lp_supply + minted }, payouts: [], sends: j__sends7, mint: j__mint4, accepted: j__value10 }
}

/// Dex.jsc:38:3 `action removeLiquidity(lp: Int) payable open`
pub fn remove_liquidity(state: State, lp: Int, ctx: Ctx, funds: Funds) -> Received {
  // Dex.jsc:39:5
  expect or {
      (lp > 0) && (lp <= state.lp_supply),
      fail @"bad LP amount",
    }
  // Dex.jsc:40:5
  let ada_out = math.quot(ctx.balance * lp, state.lp_supply)
  expect j__seq(ada_out)
  // Dex.jsc:41:5
  let j__v11 = jvalue.quantity(funds.held, state.token_policy, state.token_name)
  expect j__seq(j__v11)
  let token_out = math.quot(j__v11 * lp, state.lp_supply)
  expect j__seq(token_out)
  // Dex.jsc:42:5
  let j__name12 = state.lp_name
  expect or {
      lp > 0 && jvalue.mintable(j__name12),
      fail @"#mint:spend1.1",
    }
  let j__mint13 = jvalue.mint_add([], funds.policy, j__name12, -lp)
  expect j__seq(j__mint13)
  // Dex.jsc:43:5
  let j__part14 = funds.policy
  let j__part15 = state.lp_name
  let j__value16 = jvalue.asset(j__part14, j__part15, lp)
  expect j__seq(j__value16)
  expect or {
      jvalue.acceptable_asset(j__part14, j__part15, lp, funds.policy),
      fail @"#accept:spend1.1",
    }
  // Dex.jsc:44:5
  expect or {
      ada_out >= 0,
      fail @"#pay:spend1.1",
    }
  let j__payouts17 = if ada_out == 0 {
      []
    } else {
      payout.add([], ctx.caller, ada_out)
    }
  // Dex.jsc:45:5
  let j__to18 = jaddr.wallet(ctx.caller)
  let j__v19 = jvalue.asset(state.token_policy, state.token_name, token_out)
  expect j__seq(j__v19)
  expect or {
      jvalue.sendable(j__v19, funds.policy),
      fail @"#send:spend1.1",
    }
  let j__sends20 = jfunds.add_send([], j__to18, j__v19, jfunds.no_datum())
  expect or {
      jvalue.same(j__value16, funds.received),
      fail @"#funds:spend1.1",
    }
  Received { state: State { admin: state.admin, token_policy: state.token_policy, token_name: state.token_name, lp_name: state.lp_name, lp_supply: state.lp_supply - lp }, payouts: j__payouts17, sends: j__sends20, mint: j__mint13, accepted: j__value16 }
}

/// Dex.jsc:50:3 `action swapAdaForToken(minOut: Int) payable open`
pub fn swap_ada_for_token(state: State, min_out: Int, ctx: Ctx, funds: Funds) -> Received {
  // Dex.jsc:51:5
  let j__v21 = jvalue.quantity(funds.held, state.token_policy, state.token_name)
  expect j__seq(j__v21)
  let out = amount_out(ctx.received, ctx.balance, j__v21)
  expect j__seq(out)
  // Dex.jsc:52:5
  expect or {
      (out > 0) && (out >= min_out),
      fail @"slippage: output below minOut",
    }
  // Dex.jsc:53:5
  let j__to22 = jaddr.wallet(ctx.caller)
  let j__v23 = jvalue.asset(state.token_policy, state.token_name, out)
  expect j__seq(j__v23)
  expect or {
      jvalue.sendable(j__v23, funds.policy),
      fail @"#send:spend2.1",
    }
  let j__sends24 = jfunds.add_send([], j__to22, j__v23, jfunds.no_datum())
  // Dex.jsc:54:5
  let j__value25 = jvalue.none()
  expect or {
      jvalue.same(j__value25, funds.received),
      fail @"#funds:spend2.1",
    }
  Received { state: state, payouts: [], sends: j__sends24, mint: [], accepted: j__value25 }
}

/// Dex.jsc:59:3 `action swapTokenForAda(tokenIn: Int, minOut: Int) payable open`
pub fn swap_token_for_ada(state: State, token_in: Int, min_out: Int, ctx: Ctx, funds: Funds) -> Received {
  // Dex.jsc:60:5
  expect or {
      ctx.received == 0,
      fail @"pay tokens, not ADA",
    }
  // Dex.jsc:61:5
  let j__v26 = jvalue.quantity(funds.held, state.token_policy, state.token_name)
  expect j__seq(j__v26)
  let out = amount_out(token_in, j__v26, ctx.balance)
  expect j__seq(out)
  // Dex.jsc:62:5
  expect or {
      (out > 0) && (out >= min_out),
      fail @"slippage: output below minOut",
    }
  // Dex.jsc:63:5
  expect or {
      out >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts27 = if out == 0 {
      []
    } else {
      payout.add([], ctx.caller, out)
    }
  // Dex.jsc:64:5
  let j__part28 = state.token_policy
  let j__part29 = state.token_name
  let j__value30 = jvalue.asset(j__part28, j__part29, token_in)
  expect j__seq(j__value30)
  expect or {
      jvalue.acceptable_asset(j__part28, j__part29, token_in, funds.policy),
      fail @"#accept:spend3.1",
    }
  expect or {
      jvalue.same(j__value30, funds.received),
      fail @"#funds:spend3.1",
    }
  Received { state: state, payouts: j__payouts27, sends: [], mint: [], accepted: j__value30 }
}

/// Dex.jsc:69:3 `destroy close() only admin`
pub fn close(state: State, ctx: Ctx, funds: Funds) -> Settled {
  // Dex.jsc:70:5
  expect or {
      state.lp_supply == 0,
      fail @"liquidity is still in the pool",
    }
  // Dex.jsc:71:5
  let j__amount31 = ctx.balance
  expect or {
      j__amount31 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts32 = if j__amount31 == 0 {
      []
    } else {
      payout.add([], state.admin, j__amount31)
    }
  // Dex.jsc:72:5
  let j__sends36 = if !jvalue.is_empty(funds.held) {
    // Dex.jsc:73:7
    let j__to33 = jaddr.wallet(state.admin)
    let j__value34 = funds.held
    let j__sends35 = jfunds.add_send([], j__to33, j__value34, jfunds.no_datum())
    j__sends35
  } else {
    []
  }
  expect j__seq(j__sends36)
  Settled { payouts: j__payouts32, sends: j__sends36 }
}

/// Dex.jsc:77:3 `view lpSupply(): Int`
pub fn lp_supply(state: State) -> Int {
  state.lp_supply
}

/// Dex.jsc:20:3 `fn amountOut`
pub fn amount_out(amount: Int, reserve_in: Int, reserve_out: Int) -> Int {
  // Dex.jsc:21:5
  let with_fee = amount * 997
  math.quot(reserve_out * with_fee, (reserve_in * 1000) + with_fee)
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
