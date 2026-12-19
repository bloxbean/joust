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

/// `range(a, b).any(i => i == k)` without the list.
pub fn range_any_equal(a: Int, b: Int, k: Int) -> Bool {
  list.range_any(a, b, fn(i) { i == k })
}

/// `range(a, b).all(i => i < k)` without the list.
pub fn range_all_below(a: Int, b: Int, k: Int) -> Bool {
  list.range_all(a, b, fn(i) { i < k })
}

/// `range(a, b).fold(0, (s, i) => s + i * i)` without the list.
pub fn range_sum_of_squares(a: Int, b: Int) -> Int {
  list.range_fold(a, b, 0, fn(s, i) { s + i * i })
}

/// `range(a, b).filter(i => i % k == 0)`.
pub fn range_multiples(a: Int, b: Int, k: Int) -> List<Int> {
  list.range_filter(a, b, fn(i) { i % k == 0 })
}

/// `range(a, b).map(i => i * k)`.
pub fn range_times(a: Int, b: Int, k: Int) -> List<Int> {
  list.range_map(a, b, fn(i) { i * k })
}
