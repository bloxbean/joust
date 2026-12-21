//// GENERATED from Armory.jsc by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.
////
//// Armory's transitions: one function per init, action, destroy and view of the .jsc, in source order, each with
//// the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The validator
//// re-runs them; authorisation and every transaction check live in the validator, as in the Java lowering.

use aiken/builtin
use joust/bigmap as j__bigmap
use joust/context.{Ctx}
use joust/payout.{Payout}
use org/julclang/state/examples/dsl/armory/types.{State, Vault}

/// Armory.jsc:13:3 `init()`
pub fn init(ctx: Ctx) -> State {
  State { keeper: ctx.caller, is_open: True }
}

/// Armory.jsc:17:3 `action setOpen(nowOpen: Bool) only keeper`
pub fn set_open(state: State, now_open: Bool) -> State {
  State { keeper: state.keeper, is_open: now_open }
}

/// Armory.jsc:21:3 `owned init Vault.openVault(armory: shared)`
pub fn open_vault(armory: State, ctx: Ctx) -> Vault {
  // Armory.jsc:22:5
  expect or {
      armory.is_open,
      fail @"the armory is closed",
    }
  Vault { owner: ctx.caller, kinds: 0, inventory: j__bigmap.empty() }
}

/// Armory.jsc:26:3 `owned action Vault.stash(item: Bytes, count: Int) only owner`
pub fn stash(state: Vault, item: ByteArray, count: Int) -> Vault {
  // Armory.jsc:27:5
  expect or {
      count > 0,
      fail @"stash a positive count",
    }
  // Armory.jsc:28:5
  let have = j__bigmap.get_int(state.inventory, item, 0)
  expect j__seq(have)
  let j__v1 = j__bigmap.set_int_key(state.inventory, item, have + count)
  expect j__seq(j__v1)
  Vault { owner: state.owner, kinds: if have == 0 {
    state.kinds + 1
  } else {
    state.kinds
  }, inventory: j__v1 }
}

/// Armory.jsc:32:3 `owned action Vault.take(item: Bytes, count: Int) only owner`
pub fn take(state: Vault, item: ByteArray, count: Int) -> Vault {
  // Armory.jsc:33:5
  let have = j__bigmap.get_int(state.inventory, item, 0)
  expect j__seq(have)
  // Armory.jsc:34:5
  expect or {
      (count > 0) && (count <= have),
      fail @"not that many in the vault",
    }
  // Armory.jsc:35:5
  let left = have - count
  let j__v2 = j__bigmap.set_int_key(state.inventory, item, left)
  expect j__seq(j__v2)
  Vault { owner: state.owner, kinds: if left == 0 {
    state.kinds - 1
  } else {
    state.kinds
  }, inventory: j__v2 }
}

/// Armory.jsc:40:3 `owned destroy Vault.closeVault() only owner`
pub fn close_vault(state: Vault, ctx: Ctx) -> List<Payout> {
  // Armory.jsc:41:5
  expect or {
      state.kinds == 0,
      fail @"empty the vault first",
    }
  // Armory.jsc:42:5
  let j__amount3 = ctx.balance
  expect or {
      j__amount3 >= 0,
      fail @"#pay:spend3.1",
    }
  let j__payouts4 = if j__amount3 == 0 {
      []
    } else {
      payout.add([], state.owner, j__amount3)
    }
  j__payouts4
}

/// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
/// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
fn j__seq(x: Data) -> Bool {
  builtin.choose_data(x, True, True, True, True, True)
}
