//// Test fixture: Reader's types module (the state, the params, and the imported contract's state).

use joust/funds.{ForeignInstance}

pub type State {
  last: Int,
  source: ForeignInstance,
}

pub type Config {
  feed: ForeignInstance,
}

/// Feed's state, as Feed declares it (an imported contract's type: `<Contract>_<Name>`).
pub type Feed_State {
  publisher: ByteArray,
  price: Int,
}
