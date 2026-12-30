//// `.jsc`'s list operations that need JOUST's meaning (ADR-0026 D4; jsc-2-semantics.md §3.6, §3.10): the `std/list`
//// rows (`last`, `nth`, `indexOf`), `take`/`drop` (which fail on a negative count, where Aiken's return a list) and
//// `range`. Equality is Aiken's `==`, which is structural on the Plutus data of the values: `.jsc`'s equality (§3.4)
//// for every M1 type.

/// `std/list` `last(xs)`: `Some(last element)`, or `None` when empty.
///
/// JuLC twin: the Java lowering's generated `last__<T>(xs)`.
pub fn last(xs: List<a>) -> Option<a> {
  when xs is {
    [] -> None
    [x] -> Some(x)
    [_, ..rest] -> last(rest)
  }
}

/// `std/list` `nth(xs, i)`: `Some(element i)` (from 0), or `None` when `i >= length`. Fails when `i < 0`.
///
/// JuLC twin: the Java lowering's generated `nth__<T>(xs, i)`.
pub fn nth(xs: List<a>, i: Int) -> Option<a> {
  if i < 0 {
    fail @"nth: a negative index"
  } else {
    when xs is {
      [] -> None
      [x, ..rest] ->
        if i == 0 {
          Some(x)
        } else {
          nth(rest, i - 1)
        }
    }
  }
}

/// `std/list` `indexOf(xs, v)`: `Some(first index whose element equals v)`, or `None`.
///
/// JuLC twin: the Java lowering's generated `indexOf__<T>(xs, v, 0)`.
pub fn index_of(xs: List<a>, v: a) -> Option<Int> {
  do_index_of(xs, v, 0)
}

fn do_index_of(xs: List<a>, v: a, i: Int) -> Option<Int> {
  when xs is {
    [] -> None
    [x, ..rest] ->
      if x == v {
        Some(i)
      } else {
        do_index_of(rest, v, i + 1)
      }
  }
}

/// `xs.take(n)`: the first `min(n, length)` elements. Fails when `n < 0`.
///
/// JuLC twin: the Java lowering's generated `take__<T>(xs, n)`.
pub fn take(xs: List<a>, n: Int) -> List<a> {
  if n < 0 {
    fail @"take: a negative count"
  } else if n == 0 {
    []
  } else {
    when xs is {
      [] -> []
      [x, ..rest] -> [x, ..take(rest, n - 1)]
    }
  }
}

/// `xs.drop(n)`: all but the first `min(n, length)` elements. Fails when `n < 0`.
///
/// JuLC twin: the Java lowering's generated `drop__<T>(xs, n)`.
pub fn drop(xs: List<a>, n: Int) -> List<a> {
  if n < 0 {
    fail @"drop: a negative count"
  } else if n == 0 {
    xs
  } else {
    when xs is {
      [] -> []
      [_, ..rest] -> drop(rest, n - 1)
    }
  }
}

/// `range(a, b)`: the integers `a, a + 1, …, b - 1`; empty when `b <= a`.
///
/// JuLC twin: the Java lowering's range loops (`for (i = a; i < b; i++)`).
pub fn range(a: Int, b: Int) -> List<Int> {
  if a >= b {
    []
  } else {
    [a, ..range(a + 1, b)]
  }
}

/// `range(a, b).any(f)`, walking the bounds without building the list: the first `i` in `[a, b)`, ascending, for
/// which `f` holds decides `True`; otherwise `False`. `f` is not called past the deciding element.
///
/// JuLC twin: the Java lowering's range loop with an early exit.
pub fn range_any(a: Int, b: Int, f: fn(Int) -> Bool) -> Bool {
  if a >= b {
    False
  } else if f(a) {
    True
  } else {
    range_any(a + 1, b, f)
  }
}

/// `range(a, b).all(f)`, walking the bounds: the first `i` for which `f` fails decides `False`; otherwise `True`.
///
/// JuLC twin: the Java lowering's range loop with an early exit.
pub fn range_all(a: Int, b: Int, f: fn(Int) -> Bool) -> Bool {
  if a >= b {
    True
  } else if f(a) {
    range_all(a + 1, b, f)
  } else {
    False
  }
}

/// `range(a, b).fold(init, (acc, i) => e)` (and a `for` over a range), walking the bounds: `init`, then `f(acc, i)`
/// for each `i` in `[a, b)`, ascending.
///
/// JuLC twin: the Java lowering's range loop with an accumulator.
pub fn range_fold(a: Int, b: Int, init: acc, f: fn(acc, Int) -> acc) -> acc {
  if a >= b {
    init
  } else {
    range_fold(a + 1, b, f(init, a), f)
  }
}

/// `range(a, b).filter(f)`: the `i` in `[a, b)` for which `f` holds, ascending; `f` is called in ascending order. Builds
/// the list on the way back (direct recursion): measured, its memory peak is lower than accumulating then reversing
/// (3,000 elements: 11.8M against 16.1M memory units). Where no list is needed, use `range_fold`.
///
/// JuLC twin: the Java lowering's range loop that builds a list.
pub fn range_filter(a: Int, b: Int, f: fn(Int) -> Bool) -> List<Int> {
  if a >= b {
    []
  } else if f(a) {
    [a, ..range_filter(a + 1, b, f)]
  } else {
    range_filter(a + 1, b, f)
  }
}

/// `range(a, b).map(f)`: `f(i)` for each `i` in `[a, b)`; `f` is called in ascending order (`f(a)` before the rest).
/// Direct recursion, for the lower memory peak (3,000 elements: 9.5M against 17.4M memory units).
///
/// JuLC twin: the Java lowering's range loop that builds a list.
pub fn range_map(a: Int, b: Int, f: fn(Int) -> x) -> List<x> {
  if a >= b {
    []
  } else {
    [f(a), ..range_map(a + 1, b, f)]
  }
}

test last_vectors() {
  last([1, 2, 3]) == Some(3) && last([]) == None && last([7]) == Some(7)
}

test nth_vectors() {
  and {
    nth([10, 20, 30], 0) == Some(10),
    nth([10, 20, 30], 2) == Some(30),
    nth([10, 20, 30], 3) == None,
    nth([], 0) == None,
  }
}

test nth_with_a_negative_index_fails() fail {
  nth([1], -1) == None || True
}

test index_of_vectors() {
  and {
    index_of([5, 6, 5], 5) == Some(0),
    index_of([5, 6, 5], 6) == Some(1),
    index_of([5, 6, 5], 7) == None,
    index_of([#"01", #"0100"], #"0100") == Some(1),
  }
}

test take_and_drop_vectors() {
  and {
    take([1, 2, 3], 2) == [1, 2],
    take([1, 2, 3], 5) == [1, 2, 3],
    take([1, 2, 3], 0) == [],
    drop([1, 2, 3], 2) == [3],
    drop([1, 2, 3], 5) == [],
    drop([1, 2, 3], 0) == [1, 2, 3],
  }
}

test take_with_a_negative_count_fails() fail {
  take([1], -1) == [] || True
}

test drop_with_a_negative_count_fails() fail {
  drop([1], -1) == [] || True
}

test range_consumers_vectors() {
  and {
    range_fold(0, 4, 0, fn(s, i) { s + i * i }) == 14,
    range_filter(0, 7, fn(i) { i % 2 == 0 }) == [0, 2, 4, 6],
    range_map(1, 4, fn(i) { i * 10 }) == [10, 20, 30],
    range_any(3, 1, fn(_i) { True }) == False,
    range_all(3, 1, fn(_i) { False }) == True,
    range_any(0, 5, fn(i) { i == 4 }),
    !range_all(0, 5, fn(i) { i < 4 }),
    range_fold(3, 1, 7, fn(s, i) { s + i }) == 7,
    range_map(2, 2, fn(i) { i }) == [],
  }
}

test range_any_stops_at_the_deciding_element() {
  range_any(0, 1000000000000, fn(i) { i == 3 })
}

test range_all_stops_at_the_deciding_element() {
  !range_all(0, 1000000000000, fn(i) { i < 3 })
}

test range_map_calls_f_in_ascending_order() fail {
  // f fails at 2 (with the first message) before it could fail at 5: the trace is "first".
  range_map(
    0,
    10,
    fn(i) {
      if i == 2 {
        fail @"first"
      } else if i == 5 {
        fail @"second"
      } else {
        i
      }
    },
  ) == [] || True
}

test range_filter_calls_f_in_ascending_order() fail {
  // f fails at 2 (with the first message) before it could fail at 5: the trace is "first".
  range_filter(
    0,
    10,
    fn(i) {
      if i == 2 {
        fail @"first"
      } else if i == 5 {
        fail @"second"
      } else {
        True
      }
    },
  ) == [] || True
}

test range_any_calls_nothing_past_the_decision() {
  range_any(
    0,
    10,
    fn(i) {
      if i > 2 {
        fail @"called past the decision"
      } else {
        i == 2
      }
    },
  )
}

test range_vectors() {
  and {
    range(0, 4) == [0, 1, 2, 3],
    range(3, 1) == [],
    range(2, 2) == [],
    range(-2, 1) == [-2, -1, 0],
  }
}
