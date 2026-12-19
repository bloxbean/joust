//// Stand-in for julc-state-aiken's joust/list (ADR-0026 D4): std/list and the list operations with a JOUST domain.

pub fn last(xs: List<a>) -> Option<a> {
  when xs is {
    [] -> None
    [x] -> Some(x)
    [_, ..rest] -> last(rest)
  }
}

pub fn nth(xs: List<a>, i: Int) -> Option<a> {
  expect or {
      i >= 0,
      fail @"nth: a negative index",
    }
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

pub fn take(xs: List<a>, n: Int) -> List<a> {
  expect or {
      n >= 0,
      fail @"take: a negative count",
    }
  if n == 0 {
    []
  } else {
    when xs is {
      [] -> []
      [x, ..rest] -> [x, ..take(rest, n - 1)]
    }
  }
}

pub fn drop(xs: List<a>, n: Int) -> List<a> {
  expect or {
      n >= 0,
      fail @"drop: a negative count",
    }
  if n == 0 {
    xs
  } else {
    when xs is {
      [] -> []
      [_, ..rest] -> drop(rest, n - 1)
    }
  }
}

pub fn sum(xs: List<Int>) -> Int {
  when xs is {
    [] -> 0
    [x, ..rest] -> x + sum(rest)
  }
}
