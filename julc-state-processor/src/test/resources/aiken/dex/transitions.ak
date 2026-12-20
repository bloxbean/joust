//// Test fixture: Dex's transitions (the Java twin's lowering, by hand).

use aiken/crypto
use aiken/primitive/bytearray
use cardano/address.{Address, VerificationKey}
use cardano/transaction.{NoDatum}
use joust/context.{Ctx}
use joust/funds.{Funds, Send}
use joust/payout
use joust/value
use t/aiken/dex/types.{Closed, Moved, State}

fn wallet(key: ByteArray) -> Address {
  Address { payment_credential: VerificationKey(key), stake_credential: None }
}

pub fn amount_out(input: Int, reserve_in: Int, reserve_out: Int) -> Int {
  let with_fee = input * 997
  reserve_out * with_fee / ( reserve_in * 1000 + with_fee )
}

pub fn open(token_policy: ByteArray, token_name: ByteArray, ctx: Ctx, funds: Funds) -> State {
  expect or {
      bytearray.length(token_policy) == 28,
      fail @"token policy must be 28 bytes",
    }
  State {
    admin: ctx.caller,
    token_policy,
    token_name,
    lp_name: crypto.blake2b_224(funds.self),
    lp_supply: 0,
  }
}

pub fn add_liquidity(p: State, token_in: Int, ctx: Ctx, funds: Funds) -> Moved {
  let ada_in = ctx.received
  expect or {
      ada_in > 0 && token_in > 0,
      fail @"add both ADA and tokens",
    }
  let reserve_ada = ctx.balance
  let reserve_token = value.quantity(funds.held, p.token_policy, p.token_name)
  let minted =
    if p.lp_supply == 0 {
      ada_in
    } else {
      let a = ada_in * p.lp_supply / reserve_ada
      let b = token_in * p.lp_supply / reserve_token
      if a < b {
        a
      } else {
        b
      }
    }
  expect or {
      minted > 0,
      fail @"deposit too small",
    }
  let lp = value.asset(funds.policy, p.lp_name, minted)
  Moved {
    state: State { ..p, lp_supply: p.lp_supply + minted },
    payouts: payout.none(),
    sends: [Send { to: wallet(ctx.caller), value: lp, datum: NoDatum }],
    mint: lp,
    accepted: value.asset(p.token_policy, p.token_name, token_in),
  }
}

pub fn remove_liquidity(p: State, lp: Int, ctx: Ctx, funds: Funds) -> Moved {
  expect or {
      lp > 0 && lp <= p.lp_supply,
      fail @"bad LP amount",
    }
  let ada_out = ctx.balance * lp / p.lp_supply
  let token_out =
    value.quantity(funds.held, p.token_policy, p.token_name) * lp / p.lp_supply
  let lp_tokens = value.asset(funds.policy, p.lp_name, lp)
  Moved {
    state: State { ..p, lp_supply: p.lp_supply - lp },
    payouts: payout.add(payout.none(), ctx.caller, ada_out),
    sends: [
      Send {
        to: wallet(ctx.caller),
        value: value.asset(p.token_policy, p.token_name, token_out),
        datum: NoDatum,
      },
    ],
    mint: value.subtract(value.none(), lp_tokens),
    accepted: lp_tokens,
  }
}

pub fn swap_token_for_ada(
  p: State,
  token_in: Int,
  min_out: Int,
  ctx: Ctx,
  funds: Funds,
) -> Moved {
  expect or {
      ctx.received == 0,
      fail @"pay tokens, not ADA",
    }
  let out =
    amount_out(
      token_in,
      value.quantity(funds.held, p.token_policy, p.token_name),
      ctx.balance,
    )
  expect or {
      out > 0 && out >= min_out,
      fail @"slippage: output below minOut",
    }
  Moved {
    state: p,
    payouts: payout.add(payout.none(), ctx.caller, out),
    sends: [],
    mint: value.none(),
    accepted: value.asset(p.token_policy, p.token_name, token_in),
  }
}

pub fn close(p: State, ctx: Ctx, funds: Funds) -> Closed {
  expect or {
      p.lp_supply == 0,
      fail @"liquidity is still in the pool",
    }
  let dust =
    if value.is_empty(funds.held) {
      []
    } else {
      [Send { to: wallet(p.admin), value: funds.held, datum: NoDatum }]
    }
  Closed { payouts: payout.add(payout.none(), p.admin, ctx.balance), sends: dust }
}
