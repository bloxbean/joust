//// Test probes (ADR-0026 D10, #245 r2): what Aiken decodes before a generated check runs, and what the support library
//// reads of ledger data (validators/decode.ak). AikenDecodeBoundaryTest hands `state` raw data (`aiken export` applies
//// an argument as data, undecoded, as a validator's params are applied).

use cardano/address.{Address, Credential}

/// A record holding an address, a credential and an integer, as a generated state or redeemer type holds them.
pub type Holder {
  Holder { a: Address, c: Credential, n: Int }
}

/// `expect s: T = d`: how a generated validator reads its own state (`expect current: State = instance.inline_datum(..)`)
/// and a read state (`expect rd: T = reads.foreign_state(..)`).
pub fn state(d: Data) -> Bool {
  expect s: Holder = d
  s.n * 0 == 0
}
