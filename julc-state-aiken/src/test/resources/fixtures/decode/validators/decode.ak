//// Test probes (ADR-0026 D10, #245 r2), each evaluated by AikenDecodeBoundaryTest on a script context it builds.

use aiken/builtin
use aiken/collection/pairs
use cardano/address.{Credential}
use cardano/assets.{PolicyId}
use cardano/transaction.{Transaction}
use decode/probe.{Holder}
use joust/auth
use joust/reads

/// A params credential and a typed redeemer, as the generated validators have them (`validator c(params: Config)`,
/// `mint(redeemer: Lifecycle, ..)`, `spend(.., redeemer: Calls, ..)`). The handler reads the redeemer's integer only:
/// whatever refuses a malformed address or credential in it is Aiken's decode of the typed redeemer.
validator decode(_p: Credential) {
  mint(redeemer: Holder, _policy: PolicyId, _self: Transaction) {
    redeemer.n * 0 == 0
  }

  else(_) {
    fail
  }
}

/// `auth.authorized` of a params credential (Aiken does not decode params, so it reaches the function as data).
validator authorized(c: Credential) {
  mint(_redeemer: Data, _policy: PolicyId, self: Transaction) {
    auth.authorized(
      self,
      c,
      #"01010101010101010101010101010101010101010101010101010101",
      #"0202020202020202020202020202020202020202020202020202020202020202",
      3,
      [],
    )
  }

  else(_) {
    fail
  }
}

/// Whether the transaction withdraws from a params credential, compared as data: what `auth.authorized` reads of the
/// withdrawals when it takes the credential for a script's.
validator withdrawn(c: Credential) {
  mint(_redeemer: Data, _policy: PolicyId, self: Transaction) {
    pairs.has_key(self.withdrawals, c)
  }

  else(_) {
    fail
  }
}

/// `reads.foreign_state` of the instance named by the redeemer under the minting policy: accepted when it reads one.
validator read(instance: ByteArray) {
  mint(_redeemer: Data, policy: PolicyId, self: Transaction) {
    let d = reads.foreign_state(self, policy, instance, 2)
    d != builtin.i_data(0)
  }

  else(_) {
    fail
  }
}
