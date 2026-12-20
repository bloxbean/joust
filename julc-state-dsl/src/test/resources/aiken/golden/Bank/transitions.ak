//// GENERATED from Bank.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Bank's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with the
//// same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/bank/types.{Account, AccountOutcome, State}

/// Bank.jsc:13:3 `init(withdrawLimit: Int)`
pub fn init(withdraw_limit: Int, ctx: Ctx) -> State {
  State { admin: ctx.caller, paused: False, withdraw_limit: withdraw_limit }
}

/// Bank.jsc:17:3 `action setPaused(pause: Bool) only admin`
pub fn set_paused(state: State, pause: Bool) -> State {
  State { admin: state.admin, paused: pause, withdraw_limit: state.withdraw_limit }
}

/// Bank.jsc:21:3 `action setLimit(limit: Int) only admin`
pub fn set_limit(state: State, limit: Int) -> State {
  // Bank.jsc:22:5
  expect or {
      limit > 0,
      fail @"limit must be positive",
    }
  State { admin: state.admin, paused: state.paused, withdraw_limit: limit }
}

/// Bank.jsc:27:3 `owned init Account.open(bank: shared) payable`
pub fn open(bank: State, ctx: Ctx) -> Account {
  let bank__checked = dec__state(bank, @"#state:mint2.2")
  expect j__seq(bank__checked)
  // Bank.jsc:28:5
  expect or {
      !bank.paused,
      fail @"the bank is paused",
    }
  Account { owner: ctx.caller, saved: ctx.received }
}

/// Bank.jsc:32:3 `owned action Account.deposit() payable only owner`
pub fn deposit(state: Account, ctx: Ctx) -> Account {
  let state__checked = dec__account(state, @"#state:spend2.1")
  expect j__seq(state__checked)
  // Bank.jsc:33:5
  expect or {
      ctx.received > 0,
      fail @"deposit must be positive",
    }
  Account { owner: state.owner, saved: state.saved + ctx.received }
}

/// Bank.jsc:38:3 `owned action Account.withdraw(bank: shared, amount: Int) only owner`
pub fn withdraw(state: Account, bank: State, amount: Int, _ctx: Ctx) -> AccountOutcome {
  let state__checked = dec__account(state, @"#state:spend3.1")
  expect j__seq(state__checked)
  let bank__checked = dec__state(bank, @"#state:spend3.2")
  expect j__seq(bank__checked)
  // Bank.jsc:39:5
  expect or {
      !bank.paused,
      fail @"the bank is paused",
    }
  // Bank.jsc:40:5
  expect or {
      (amount > 0) && (amount <= bank.withdraw_limit),
      fail @"amount outside the withdrawal limit",
    }
  // Bank.jsc:41:5
  expect or {
      amount <= state.saved,
      fail @"insufficient balance",
    }
  // Bank.jsc:42:5
  expect or {
      amount >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts1 = if amount == 0 {
      []
    } else {
      payout.add([], state.owner, amount)
    }
  AccountOutcome { state: Account { owner: state.owner, saved: state.saved - amount }, payouts: j__payouts1 }
}

/// Bank.jsc:47:3 `owned destroy Account.close() only owner`
pub fn close(state: Account, ctx: Ctx) -> List<Payout> {
  let state__checked = dec__account(state, @"#state:spend4.1")
  expect j__seq(state__checked)
  // Bank.jsc:48:5
  let j__amount2 = ctx.balance
  expect or {
      j__amount2 >= 0,
      fail @"#pay:spend4.1",
    }
  let j__payouts3 = if j__amount2 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount2)
    }
  j__payouts3
}

/// Bank.jsc:51:3 `view paused(): Bool`
pub fn paused(state: State) -> Bool {
  state.paused
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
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
  let v1 = dec__bool(builtin.head_list(f1), k)
  expect j__seq(v1)
  let f2 = builtin.tail_list(f1)
  expect or {
    !builtin.null_list(f2),
    fail k,
  }
  let v2 = j__int(builtin.head_list(f2))
  expect j__seq(v2)
  let f3 = builtin.tail_list(f2)
  expect or {
    builtin.null_list(f3),
    fail k,
  }
  State { admin: v0, paused: v1, withdraw_limit: v2 }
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

/// (generated) Decodes a Bool checked input, failing with k on another shape (ADR-0018 D5).
fn dec__bool(d: Data, k: String) -> Bool {
  let Pair(t, fs) = builtin.un_constr_data(d)
  expect or {
    t <= 1 && builtin.null_list(fs),
    fail k,
  }
  t == 1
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

/// (generated) Decodes a Account checked input, failing with k on another shape (ADR-0018 D5).
fn dec__account(d: Data, k: String) -> Account {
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
    builtin.null_list(f2),
    fail k,
  }
  Account { owner: v0, saved: v1 }
}
