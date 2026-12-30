//// Test fixture: Stall's transitions (the Java twin's lowering, by hand). Each function checks the params fields it
//// reads on entry as the emitter does for the corpus Stall (#238 final pass, Fable's V301): an Int leaf by kind, and
//// the pot's instance decoded in full, failing with its key (#params:spend0.0).

use aiken/builtin
use joust/context.{Ctx}
use joust/funds.{Deposit, ForeignInstance}
use joust/payout.{Payout}
use joust/value
use t/aiken/stall/types.{Config, Sale, State}

pub fn init(params__: Config, ctx: Ctx) -> State {
  let params__fee_bps = j__int(params__.fee_bps)
  expect j__seq(params__fee_bps)
  expect or {
      params__.fee_bps > 0 && params__.fee_bps < 10000,
      fail @"fee in (0, 100%)",
    }
  State { owner: ctx.caller, sales: 0 }
}

pub fn sell(s__: State, params__: Config, price: Int, ctx: Ctx) -> Sale {
  let params__pot = dec__instance(params__.pot, @"#params:spend0.0")
  expect j__seq(params__pot)
  let params__fee_bps = j__int(params__.fee_bps)
  expect j__seq(params__fee_bps)
  expect or {
      ctx.received == price && price >= 2000000,
      fail @"pay exactly the price, at least 2 ADA",
    }
  let fee = price * params__.fee_bps / 10000
  expect or {
      fee >= 1,
      fail @"the fee rounds to zero",
    }
  let memo: Data = ctx.caller
  Sale {
    state: State { owner: s__.owner, sales: s__.sales + price - fee },
    deposits: [
      Deposit {
        policy: params__.pot.policy,
        instance: params__.pot.instance,
        value: value.lovelace(fee),
        memo,
      },
    ],
  }
}

pub fn close(s__: State, ctx: Ctx) -> List<Payout> {
  payout.add(payout.none(), s__.owner, ctx.balance)
}

/// True, after `x` is evaluated (as the emitter's j__seq).
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}

/// An Int leaf decoded from data, its kind checked on the data (as the emitter's j__int).
fn j__int(d: Data) -> Int {
  if builtin.choose_data(d, False, False, False, True, False) {
    builtin.un_i_data(d)
  } else {
    fail
  }
}

/// A ByteArray leaf decoded from data, its kind checked on the data (as the emitter's j__bytes).
fn j__bytes(d: Data) -> ByteArray {
  if builtin.choose_data(d, False, False, False, False, True) {
    builtin.un_b_data(d)
  } else {
    fail
  }
}

/// Decodes the pot's instance, failing with k on another shape (as the emitter's dec__instance).
fn dec__instance(d: Data, k: String) -> ForeignInstance {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t == 0 && !builtin.null_list(fs),
    fail k,
  }
  let v0 = j__bytes(builtin.head_list(fs))
  expect j__seq(v0)
  let f1 = builtin.tail_list(fs)
  expect or {
    !builtin.null_list(f1),
    fail k,
  }
  let v1 = j__bytes(builtin.head_list(f1))
  expect j__seq(v1)
  expect or {
    builtin.null_list(builtin.tail_list(f1)),
    fail k,
  }
  ForeignInstance { policy: v0, instance: v1 }
}
