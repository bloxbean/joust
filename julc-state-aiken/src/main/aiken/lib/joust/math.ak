//// `.jsc`'s integer operators and `std/math` rows with JOUST's meaning (ADR-0026 D4; jsc-2-semantics.md §3.2,
//// §3.10): `/` and `%` truncate (`quotientInteger`, `remainderInteger`), never Aiken's flooring `/`; `div` and `mod`
//// floor; `pow` and `expMod` have julc-state-api's `MathAdapter` domains, failures and messages. Aiken v1.1.23 has no
//// `ExpModInteger` builtin (F10), so `exp_mod` is a square-and-multiply.

use aiken/builtin

/// `.jsc` `a / b`: the quotient rounded toward zero. Fails when `b` is 0 (the builtin's failure, no message, as JuLC's).
///
/// JuLC twin: `BigInteger.divide` (on-chain `quotientInteger`).
pub fn quot(a: Int, b: Int) -> Int {
  builtin.quotient_integer(a, b)
}

/// `.jsc` `a % b`: `a - b * (a / b)`, with the sign of `a` or 0. Fails when `b` is 0.
///
/// JuLC twin: `BigInteger.remainder` (on-chain `remainderInteger`).
pub fn rem(a: Int, b: Int) -> Int {
  builtin.remainder_integer(a, b)
}

/// `std/math` `div(a, b)`: the quotient rounded toward negative infinity. Fails when `b` is 0.
///
/// JuLC twin: `MathAdapter.div(a, b)`.
pub fn div(a: Int, b: Int) -> Int {
  if b == 0 {
    fail @"div: division by zero"
  } else {
    builtin.divide_integer(a, b)
  }
}

/// `std/math` `mod(a, b)`: `a - b * div(a, b)`, with the sign of `b` or 0. Fails when `b` is 0.
///
/// JuLC twin: `MathAdapter.mod(a, b)`.
pub fn mod(a: Int, b: Int) -> Int {
  if b == 0 {
    fail @"mod: division by zero"
  } else {
    builtin.mod_integer(a, b)
  }
}

/// `std/math` `pow(base, e)`: `base^e`, `pow(0, 0) = 1`. Fails when `e` is outside `[0, 1024]`.
///
/// JuLC twin: `MathAdapter.pow(base, exp)`.
pub fn pow(base: Int, e: Int) -> Int {
  if e < 0 || e > 1024 {
    fail @"pow: the exponent must be in [0, 1024]"
  } else {
    do_pow(base, e, 1)
  }
}

fn do_pow(base: Int, e: Int, acc: Int) -> Int {
  if e == 0 {
    acc
  } else if builtin.remainder_integer(e, 2) == 1 {
    do_pow(base * base, builtin.quotient_integer(e, 2), acc * base)
  } else {
    do_pow(base * base, builtin.quotient_integer(e, 2), acc)
  }
}

/// `std/math` `expMod(base, e, m)`: `base^e mod m`, in `[0, m)`; `base` may be negative. Fails when `e < 0` (checked
/// first), or when `m <= 0`.
///
/// JuLC twin: `MathAdapter.expMod(base, exp, m)` (the ExpModInteger builtin under JuLC's PV11 target).
pub fn exp_mod(base: Int, e: Int, m: Int) -> Int {
  if e < 0 {
    fail @"expMod: the exponent must not be negative"
  } else if m <= 0 {
    fail @"expMod: the modulus must be positive"
  } else {
    do_exp_mod(builtin.mod_integer(base, m), e, m, builtin.mod_integer(1, m))
  }
}

fn do_exp_mod(base: Int, e: Int, m: Int, acc: Int) -> Int {
  if e == 0 {
    acc
  } else if builtin.remainder_integer(e, 2) == 1 {
    do_exp_mod(
      builtin.mod_integer(base * base, m),
      builtin.quotient_integer(e, 2),
      m,
      builtin.mod_integer(acc * base, m),
    )
  } else {
    do_exp_mod(
      builtin.mod_integer(base * base, m),
      builtin.quotient_integer(e, 2),
      m,
      acc,
    )
  }
}

/// `std/math` `sign(a)`: -1, 0 or 1.
///
/// JuLC twin: `MathLib.sign(a)`.
pub fn sign(a: Int) -> Int {
  if a > 0 {
    1
  } else if a < 0 {
    -1
  } else {
    0
  }
}

/// The prelude's `min(a, b)`.
///
/// JuLC twin: the Java lowering's generated `min__Int(a, b)`.
pub fn min(a: Int, b: Int) -> Int {
  if a <= b {
    a
  } else {
    b
  }
}

/// The prelude's `max(a, b)`.
///
/// JuLC twin: the Java lowering's generated `max__Int(a, b)`.
pub fn max(a: Int, b: Int) -> Int {
  if a >= b {
    a
  } else {
    b
  }
}

/// The prelude's `abs(a)`.
///
/// JuLC twin: the Java lowering's generated `abs__Int(a)`.
pub fn abs(a: Int) -> Int {
  if a < 0 {
    0 - a
  } else {
    a
  }
}

// ---- tests (vectors from jsc-2-semantics.md §3.2, §3.10) -------------------------------------------------------------

test quot_and_rem_truncate() {
  and {
    quot(7, 3) == 2,
    rem(7, 3) == 1,
    quot(-7, 3) == -2,
    rem(-7, 3) == -1,
    quot(7, -3) == -2,
    rem(7, -3) == 1,
    quot(-7, -3) == 2,
    rem(-7, -3) == -1,
    quot(0, 5) == 0,
    rem(0, 5) == 0,
    quot(-1, 2) == 0,
    rem(-1, 2) == -1,
  }
}

test quot_by_zero_fails() fail {
  quot(7, 0) == 0
}

test rem_by_zero_fails() fail {
  rem(7, 0) == 0
}

test div_and_mod_floor() {
  and {
    div(7, 3) == 2,
    mod(7, 3) == 1,
    div(-7, 3) == -3,
    mod(-7, 3) == 2,
    div(7, -3) == -3,
    mod(7, -3) == -2,
    div(-7, -3) == 2,
    mod(-7, -3) == -1,
  }
}

test div_by_zero_fails() fail {
  div(1, 0) == 0
}

test mod_by_zero_fails() fail {
  mod(1, 0) == 0
}

test pow_vectors() {
  and {
    pow(0, 0) == 1,
    pow(2, 10) == 1024,
    pow(-3, 3) == -27,
    pow(-1, 1024) == 1,
    pow(7, 1) == 7,
  }
}

test pow_past_1024_fails() fail {
  pow(1, 1025) == 1
}

test pow_with_a_negative_exponent_fails() fail {
  pow(2, -1) == 0
}

test exp_mod_vectors() {
  and {
    exp_mod(4, 13, 497) == 445,
    exp_mod(-2, 3, 5) == 2,
    exp_mod(5, 0, 7) == 1,
    exp_mod(5, 0, 1) == 0,
    exp_mod(0, 0, 3) == 1,
    exp_mod(123456789, 65537, 1000000007) == 560583526,
  }
}

test exp_mod_with_a_negative_exponent_fails() fail {
  exp_mod(2, -1, 5) == 0
}

test exp_mod_with_a_zero_modulus_fails() fail {
  exp_mod(2, 1, 0) == 0
}

test sign_min_max_abs() {
  and {
    sign(-5) == -1,
    sign(0) == 0,
    sign(9) == 1,
    min(3, -2) == -2,
    max(3, -2) == 3,
    abs(-4) == 4,
    abs(4) == 4,
  }
}
