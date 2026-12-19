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

// ---- tests (vectors from jsc-2-semantics.md §3.6, §3.10) -------------------------------------------------------------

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
  nth([1], -1) == None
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
  take([1], -1) == []
}

test drop_with_a_negative_count_fails() fail {
  drop([1], -1) == []
}

test range_vectors() {
  and {
    range(0, 4) == [0, 1, 2, 3],
    range(3, 1) == [],
    range(2, 2) == [],
    range(-2, 1) == [-2, -1, 0],
  }
}
