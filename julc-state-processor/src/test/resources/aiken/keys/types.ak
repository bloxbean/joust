//// Test fixture: Keys' types module (the state, the events, the keyed handle, the plain note, the touch result).

use cardano/address.{Credential}

pub type State {
  admin: ByteArray,
  open: Bool,
}

pub type Event {
  Used { handle: ByteArray, uses: Int }
  Renamed { from: ByteArray, to: ByteArray }
}

pub type Handle {
  owner: ByteArray,
  handle: ByteArray,
  keeper: Credential,
  uses: Int,
}

pub type Note {
  owner: ByteArray,
  n: Int,
}

pub type Touched {
  state: Handle,
  events: List<Event>,
}
