//// Test fixture: Rewarder's types module (the state and the params).

use cardano/address.{Credential}

pub type State {
  n: Int,
}

pub type Config {
  auditor: Credential,
  payee: ByteArray,
}
