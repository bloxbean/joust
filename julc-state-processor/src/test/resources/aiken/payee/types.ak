//// Test fixture: Payee's types module.

use cardano/address.{Address}

pub type Config {
  treasury: Address,
  cap: Int,
}

pub type State {
  owner: ByteArray,
  to: Address,
  credits: Pairs<ByteArray, Int>,
}
