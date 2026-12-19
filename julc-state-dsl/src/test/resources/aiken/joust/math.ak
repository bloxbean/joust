//// Stand-in for julc-state-aiken's joust/math (ADR-0026 D4): std/math with MathAdapter's domains and messages.

use aiken/builtin

pub fn div(a: Int, b: Int) -> Int {
  expect or {
      b != 0,
      fail @"div: division by zero",
    }
  builtin.divide_integer(a, b)
}

pub fn mod(a: Int, b: Int) -> Int {
  expect or {
      b != 0,
      fail @"mod: division by zero",
    }
  builtin.mod_integer(a, b)
}

pub fn pow(base: Int, e: Int) -> Int {
  expect or {
      e >= 0 && e <= 1024,
      fail @"pow: the exponent must be in [0, 1024]",
    }
  do_pow(base, e)
}

fn do_pow(base: Int, e: Int) -> Int {
  if e == 0 {
    1
  } else {
    let half = do_pow(base, builtin.quotient_integer(e, 2))
    if builtin.remainder_integer(e, 2) == 0 {
      half * half
    } else {
      half * half * base
    }
  }
}

pub fn exp_mod(base: Int, e: Int, m: Int) -> Int {
  expect or {
      e >= 0,
      fail @"expMod: the exponent must not be negative",
    }
  expect or {
      m > 0,
      fail @"expMod: the modulus must be positive",
    }
  do_exp_mod(builtin.mod_integer(base, m), e, m)
}

fn do_exp_mod(b: Int, e: Int, m: Int) -> Int {
  if e == 0 {
    builtin.mod_integer(1, m)
  } else {
    let half = do_exp_mod(b, builtin.quotient_integer(e, 2), m)
    let sq = builtin.mod_integer(half * half, m)
    if builtin.remainder_integer(e, 2) == 0 {
      sq
    } else {
      builtin.mod_integer(sq * b, m)
    }
  }
}

pub fn sign(a: Int) -> Int {
  if a > 0 {
    1
  } else if a < 0 {
    -1
  } else {
    0
  }
}

pub fn min(a: Int, b: Int) -> Int {
  if a <= b {
    a
  } else {
    b
  }
}

pub fn max(a: Int, b: Int) -> Int {
  if a >= b {
    a
  } else {
    b
  }
}

pub fn abs(a: Int) -> Int {
  if a < 0 {
    -a
  } else {
    a
  }
}
