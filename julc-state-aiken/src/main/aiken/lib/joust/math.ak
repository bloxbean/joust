//// `.jsc`'s integer operators and `std/math` rows with JOUST's meaning (ADR-0026 D4; jsc-2-semantics.md §3.2,
//// §3.10): `/` and `%` truncate (`quotientInteger`, `remainderInteger`), never Aiken's flooring `/`; `div` and `mod`
//// floor; `pow` has julc-state-api's `MathAdapter` domain, failure and message; `expMod` refuses what the JuLC validator
//// refuses on-chain (the adapter, then the PV11 `ExpModInteger` builtin's bounds). Aiken v1.1.23 has no `ExpModInteger`
//// builtin (F10), so `exp_mod` is a square-and-multiply.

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
  } else if e == 1 {
    acc * base
  } else if builtin.remainder_integer(e, 2) == 1 {
    do_pow(base * base, builtin.quotient_integer(e, 2), acc * base)
  } else {
    do_pow(base * base, builtin.quotient_integer(e, 2), acc)
  }
}

/// `std/math` `expMod(base, e, m)`: `base^e mod m`, in `[0, m)`; `base` may be negative.
///
/// The JuLC validator runs `MathAdapter.expMod` on-chain: its two `require`s, then the PV11 `ExpModInteger` builtin
/// (JuLC's `ExpModIntegerSemantics`). This function refuses exactly what that refuses, in the same order:
/// 1. `e < 0`, with the adapter's message; then `m <= 0`, with the adapter's message;
/// 2. `m > 2^8191 - 1` (the builtin's "invalid modulus", which traces nothing);
/// 3. `m == 1` answers 0 whatever `base` and `e` are (the builtin's shortcut, before its operand bounds);
/// 4. `base` or `e` outside `[-2^8191, 2^8191 - 1]` (the builtin's "out of bounds", which traces nothing).
///
/// JuLC twin: `MathAdapter.expMod(base, exp, m)` on-chain (`MathLib.expMod` = the `ExpModInteger` builtin).
pub fn exp_mod(base: Int, e: Int, m: Int) -> Int {
  if e < 0 {
    fail @"expMod: the exponent must not be negative"
  } else if m <= 0 {
    fail @"expMod: the modulus must be positive"
  } else {
    if !within_operand_bounds(m) {
      fail
    } else if m == 1 {
      0
    } else if !within_operand_bounds(base) || !within_operand_bounds(e) {
      fail
    } else {
      do_exp_mod(builtin.mod_integer(base, m), e, m, 1)
    }
  }
}

/// 2^256: below it (in magnitude) an operand is within the builtin's bounds without further work.
const small_operand =
  115792089237316195423570985008687907853269984665640564039457584007913129639936

/// `x` is in `[-2^8191, 2^8191 - 1]`, the builtin's operand bounds (`ExpModIntegerSemantics.MAX_OPERAND_BITS`).
/// Fails (as the builtin does) when `|x|` needs more than 1024 bytes; answers False for the top bit of 1024 bytes.
fn within_operand_bounds(x: Int) -> Bool {
  if x < small_operand && x >= 0 - small_operand {
    True
  } else {
    let magnitude = if x >= 0 {
      x
    } else {
      -1 - x
    }
    builtin.index_bytearray(
      builtin.integer_to_bytearray(True, 1024, magnitude),
      0,
    ) < 128
  }
}

/// 2^8191, for the tests.
fn two_to_8191() -> Int {
  do_pow(2, 8191, 1)
}

fn do_exp_mod(base: Int, e: Int, m: Int, acc: Int) -> Int {
  if e == 0 {
    acc
  } else if e == 1 {
    builtin.mod_integer(acc * base, m)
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
    pow(2, 1024) == 2 * pow(2, 1023),
    pow(3, 2) == 9,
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

test exp_mod_takes_the_largest_operands() {
  let max = two_to_8191() - 1
  and {
    exp_mod(max, 1, 7) == builtin.mod_integer(max, 7),
    exp_mod(0 - two_to_8191(), 1, 7) == builtin.mod_integer(
      0 - two_to_8191(),
      7,
    ),
    exp_mod(3, 1, max) == 3,
  }
}

test exp_mod_with_a_modulus_of_2_8191_fails() fail {
  exp_mod(3, 1, two_to_8191()) == 3
}

test exp_mod_with_a_base_of_2_8191_fails() fail {
  exp_mod(two_to_8191(), 1, 3) == 2
}

test exp_mod_with_a_base_below_minus_2_8191_fails() fail {
  exp_mod(0 - two_to_8191() - 1, 1, 3) == 1
}

test exp_mod_with_an_exponent_of_2_8191_fails() fail {
  exp_mod(2, two_to_8191(), 3) == 1
}

test exp_mod_with_a_base_past_1024_bytes_fails() fail {
  exp_mod(pow(2, 1000) * pow(2, 1000) * pow(2, 7000), 1, 3) == 1
}

test exp_mod_takes_a_large_base_within_bounds() {
  exp_mod(pow(2, 300) + 5, 1, 1000) == builtin.mod_integer(
    pow(2, 300) + 5,
    1000,
  )
}

test exp_mod_modulus_one_is_zero_before_the_operand_bounds() {
  exp_mod(two_to_8191(), two_to_8191(), 1) == 0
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
