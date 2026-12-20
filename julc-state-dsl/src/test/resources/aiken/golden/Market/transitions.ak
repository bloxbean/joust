//// GENERATED from Market.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Market's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use aiken/collection/list
use cardano/address.{Address}
use joust/address as jaddr
use joust/context.{Ctx}
use joust/funds.{Funds} as jfunds
use joust/math
use joust/payout
use joust/value as jvalue
use org/julclang/state/examples/dsl/market/types.{Exchanged, Listing, ListingCreated, Royalty, Settled, State}

/// Market.jsc:17:3 `init(feeBps: Int, royaltyVault: Address, royaltyBps: Int)`
pub fn init(fee_bps: Int, royalty_vault: Address, royalty_bps: Int, ctx: Ctx) -> State {
  expect or {
      jaddr.address_ok(royalty_vault),
      fail @"#input:mint0.2",
    }
  // Market.jsc:18:5
  expect or {
      (fee_bps >= 0) && (royalty_bps >= 0) && ((fee_bps + royalty_bps) < 10000),
      fail @"fees must leave the seller something",
    }
  State { admin: ctx.caller, fee_bps: fee_bps, royalty_vault: royalty_vault, royalty_bps: royalty_bps, paused: False }
}

/// Market.jsc:22:3 `action setPaused(pause: Bool) only admin`
pub fn set_paused(state: State, pause: Bool) -> State {
  State { admin: state.admin, fee_bps: state.fee_bps, royalty_vault: state.royalty_vault, royalty_bps: state.royalty_bps, paused: pause }
}

/// Market.jsc:27:3 `owned init Listing.offer(market: shared, nftPolicy: Hash, nftName: Bytes, price: Int) payable`
pub fn offer(market: State, nft_policy: ByteArray, nft_name: ByteArray, price: Int, ctx: Ctx, funds: Funds) -> ListingCreated {
  expect or {
      check__key(nft_policy),
      fail @"#input:mint2.2",
    }
  let market__checked = dec__state(market, @"#state:mint2.2")
  expect j__seq(market__checked)
  // Market.jsc:28:5
  expect or {
      !market.paused,
      fail @"the market is paused",
    }
  // Market.jsc:29:5
  expect or {
      price >= 2000000,
      fail @"price below 2 ADA",
    }
  // Market.jsc:30:5
  expect or {
      ctx.received == 0,
      fail @"a listing takes the NFT, not ADA",
    }
  // Market.jsc:31:5
  let j__part1 = 1
  let j__value2 = jvalue.asset(nft_policy, nft_name, j__part1)
  expect j__seq(j__value2)
  expect or {
      jvalue.acceptable_asset(nft_policy, nft_name, j__part1, funds.policy),
      fail @"#accept:mint2.1",
    }
  expect or {
      jvalue.same(j__value2, funds.received),
      fail @"#funds:mint2.1",
    }
  ListingCreated { state: Listing { seller: ctx.caller, nft_policy: nft_policy, nft_name: nft_name, price: price }, accepted: j__value2 }
}

/// Market.jsc:36:3 `owned destroy Listing.buy(market: shared) payable open`
pub fn buy(state: Listing, market: State, ctx: Ctx, funds: Funds) -> Exchanged {
  let state__checked = dec__listing(state, @"#state:spend3.1")
  expect j__seq(state__checked)
  let market__checked = dec__state(market, @"#state:spend3.2")
  expect j__seq(market__checked)
  // Market.jsc:37:5
  expect or {
      !market.paused,
      fail @"the market is paused",
    }
  // Market.jsc:38:5
  expect or {
      ctx.received == state.price,
      fail @"pay exactly the price",
    }
  // Market.jsc:39:5
  expect or {
      ctx.caller != state.seller,
      fail @"the seller cannot buy their own listing",
    }
  // Market.jsc:40:5
  let fee = math.quot(state.price * market.fee_bps, 10000)
  // Market.jsc:41:5
  let royalty = math.quot(state.price * market.royalty_bps, 10000)
  // Market.jsc:43:5
  let j__amount3 = state.price - fee - royalty + ctx.balance
  expect or {
      j__amount3 >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts4 = if j__amount3 == 0 {
      []
    } else {
      payout.add([], state.seller, j__amount3)
    }
  // Market.jsc:45:5
  expect or {
      fee >= 0,
      fail @"#pay:spend3.2",
    }
  let j__payouts5 = if fee == 0 {
      j__payouts4
    } else {
      payout.add(j__payouts4, market.admin, fee)
    }
  // Market.jsc:46:5
  let j__to6 = jaddr.wallet(ctx.caller)
  let j__value7 = funds.held
  let j__sends8 = jfunds.add_send([], j__to6, j__value7, jfunds.no_datum())
  // Market.jsc:47:5
  let j__sends12 = if royalty > 0 {
    // Market.jsc:47:22
    let j__to9 = market.royalty_vault
    let j__v10 = jvalue.lovelace(royalty)
    expect j__seq(j__v10)
    expect or {
        jvalue.sendable(j__v10, funds.policy) && jaddr.not_own_script(j__to9, funds.policy),
        fail @"#send:spend3.2",
      }
    let j__sends11 = jfunds.add_send(j__sends8, j__to9, j__v10, jfunds.inline(Royalty { nft_policy: state.nft_policy, nft_name: state.nft_name, price: state.price }))
    j__sends11
  } else {
    j__sends8
  }
  expect j__seq(j__sends12)
  // Market.jsc:48:5
  let j__value13 = jvalue.none()
  expect or {
      jvalue.same(j__value13, funds.received),
      fail @"#funds:spend3.1",
    }
  Exchanged { payouts: list.reverse(j__payouts5), sends: list.reverse(j__sends12), accepted: j__value13 }
}

/// Market.jsc:52:3 `owned action Listing.relist(to: into, newPrice: Int) only seller`
pub fn relist(state: Listing, _to: State, new_price: Int, _ctx: Ctx) -> Listing {
  let state__checked = dec__listing(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  // Market.jsc:53:5
  expect or {
      new_price >= 2000000,
      fail @"price below 2 ADA",
    }
  Listing { seller: state.seller, nft_policy: state.nft_policy, nft_name: state.nft_name, price: new_price }
}

/// Market.jsc:58:3 `action enlist(listingId: Bytes) admits Listing`
pub fn enlist(state: State, _listing_id: ByteArray, _ctx: Ctx) -> State {
  // Market.jsc:59:5
  expect or {
      !state.paused,
      fail @"the market is paused",
    }
  state
}

/// Market.jsc:64:3 `owned destroy Listing.cancel() only seller`
pub fn cancel(state: Listing, ctx: Ctx, funds: Funds) -> Settled {
  let state__checked = dec__listing(state, @"#state:spend4.1")
  expect j__seq(state__checked)
  // Market.jsc:65:5
  let j__amount14 = ctx.balance
  expect or {
      j__amount14 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts15 = if j__amount14 == 0 {
      []
    } else {
      payout.add([], state.seller, j__amount14)
    }
  // Market.jsc:66:5
  let j__to16 = jaddr.wallet(state.seller)
  let j__value17 = funds.held
  let j__sends18 = jfunds.add_send([], j__to16, j__value17, jfunds.no_datum())
  Settled { payouts: j__payouts15, sends: j__sends18 }
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// (generated) A Hash input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).
fn check__key(v: ByteArray) -> Bool {
  builtin.length_of_bytearray(v) == 28
}

/// (generated) Decodes a State checked input, failing with k on another shape (ADR-0018 D5).
fn dec__state(d: Data, k: String) -> State {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = dec__key(builtin.head_list(fs), k)
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = j__int(builtin.head_list(f1))
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    !builtin.null_list(f2),
    fail k,
  }
  let v2 = jaddr.address_from_data(builtin.head_list(f2), k)
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    !builtin.null_list(f3),
    fail k,
  }
  let v3 = j__int(builtin.head_list(f3))
  expect j__seq(v3)
  let f4 = builtin.tail_list(f3)
  expect or {
    !builtin.null_list(f4),
    fail k,
  }
  let v4 = dec__bool(builtin.head_list(f4), k)
  expect j__seq(v4)
  let f5 = builtin.tail_list(f4)
  expect or {
    builtin.null_list(f5),
    fail k,
  }
  State { admin: v0, fee_bps: v1, royalty_vault: v2, royalty_bps: v3, paused: v4 }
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

/// (generated) Decodes a Bool checked input, failing with k on another shape (ADR-0018 D5).
fn dec__bool(d: Data, k: String) -> Bool {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t <= 1 && builtin.null_list(fs),
    fail k,
  }
  t == 1
}

/// (generated) Decodes a Listing checked input, failing with k on another shape (ADR-0018 D5).
fn dec__listing(d: Data, k: String) -> Listing {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0,
    fail k,
  }
  expect or {
    !builtin.null_list(fs),
    fail k,
  }
  let v0 = dec__key(builtin.head_list(fs), k)
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = dec__key(builtin.head_list(f1), k)
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    !builtin.null_list(f2),
    fail k,
  }
  let v2 = j__bytes(builtin.head_list(f2))
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    !builtin.null_list(f3),
    fail k,
  }
  let v3 = j__int(builtin.head_list(f3))
  expect j__seq(v3)
  let f4 = builtin.tail_list(f3)
  expect or {
    builtin.null_list(f4),
    fail k,
  }
  Listing { seller: v0, nft_policy: v1, nft_name: v2, price: v3 }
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
