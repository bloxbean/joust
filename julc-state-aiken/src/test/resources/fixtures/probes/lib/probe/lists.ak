//// Test probes: monomorphic wrappers of the support library's generic list functions, so that `aiken export` can
//// export them (an exported function takes Data arguments of concrete types).

use joust/list

pub fn last_int(xs: List<Int>) -> Option<Int> {
  list.last(xs)
}

pub fn nth_int(xs: List<Int>, i: Int) -> Option<Int> {
  list.nth(xs, i)
}

pub fn index_of_int(xs: List<Int>, v: Int) -> Option<Int> {
  list.index_of(xs, v)
}

pub fn index_of_bytes(xs: List<ByteArray>, v: ByteArray) -> Option<Int> {
  list.index_of(xs, v)
}

pub fn take_int(xs: List<Int>, n: Int) -> List<Int> {
  list.take(xs, n)
}

pub fn drop_int(xs: List<Int>, n: Int) -> List<Int> {
  list.drop(xs, n)
}
