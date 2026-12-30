//// Test fixture: Desk's types module (the desk, the owned folder, the results that accept assets).

use joust/value.{Value}

pub type State {
  clerk: ByteArray,
  filed: Int,
}

pub type Folder {
  owner: ByteArray,
  token_policy: ByteArray,
  token_name: ByteArray,
  pages: Int,
}

pub type Opened {
  state: Folder,
  accepted: Value,
}

pub type Added {
  state: Folder,
  accepted: Value,
}
