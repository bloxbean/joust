use cardano/transaction.{OutputReference, Transaction}

pub type Params {
  admin: ByteArray,
  fee: Int,
}

validator param(params: Params) {
  spend(_d: Option<Data>, _r: Data, _o: OutputReference, self: Transaction) {
    list_has(self.extra_signatories, params.admin) && params.fee > 0
  }

  else(_) {
    fail
  }
}

fn list_has(xs: List<ByteArray>, x: ByteArray) -> Bool {
  when xs is {
    [] -> False
    [y, ..rest] -> y == x || list_has(rest, x)
  }
}
