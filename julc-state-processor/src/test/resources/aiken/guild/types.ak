//// Test fixture: Guild's types module (the state and the two owned types).

pub type State {
  master: ByteArray,
  open: Bool,
  arrivals: Int,
  min_level: Int,
}

pub type Hero {
  owner: ByteArray,
  level: Int,
}

pub type Item {
  owner: ByteArray,
  power: Int,
}
