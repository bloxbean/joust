//// `.jsc`'s `std/bytes` rows, the byte-string comparisons and the `asKey`/`asHash` prelude, with JOUST's meaning
//// (ADR-0026 D4; `docs/reference/jsc-2-semantics.md` §3.3, §3.9, §3.10): the adapters have julc-state-api's
//// `BytesAdapter` domains, failures and messages, never Aiken's `bytearray` defaults (whose `slice` takes an inclusive
//// end index, F16). A failure message is the JVM adapter's `Require` message, word for word.

use aiken/builtin

/// 2^31: the adapters' index and length domain is `[0, 2^31)`.
const two_31 = 2147483648

/// `std/bytes` `length(b)`: the number of bytes.
///
/// JuLC twin: `ByteStringLib.length(b)` (a `LONG_RESULT` row).
pub fn length(b: ByteArray) -> Int {
  builtin.length_of_bytearray(b)
}

/// `std/bytes` `concat(a, b)`: `a`'s bytes, then `b`'s.
///
/// JuLC twin: `ByteStringLib.append(a, b)`.
pub fn concat(a: ByteArray, b: ByteArray) -> ByteArray {
  builtin.append_bytearray(a, b)
}

/// `std/bytes` `slice(b, start, n)`: the bytes from `min(start, len)` to `min(start + n, len)`. Fails when `start` or
/// `n` is outside `[0, 2^31)` (start checked first).
///
/// JuLC twin: `BytesAdapter.slice(bs, start, length)`.
pub fn slice(b: ByteArray, start: Int, n: Int) -> ByteArray {
  if start < 0 || start >= two_31 {
    fail @"slice: start must be in [0, 2^31)"
  } else if n < 0 || n >= two_31 {
    fail @"slice: length must be in [0, 2^31)"
  } else {
    builtin.slice_bytearray(start, n, b)
  }
}

/// `std/bytes` `take(b, n)`: the first `min(n, len)` bytes. Fails when `n` is outside `[0, 2^31)`.
///
/// JuLC twin: `BytesAdapter.take(bs, n)`.
pub fn take(b: ByteArray, n: Int) -> ByteArray {
  if n < 0 || n >= two_31 {
    fail @"take: n must be in [0, 2^31)"
  } else {
    builtin.slice_bytearray(0, n, b)
  }
}

/// `std/bytes` `drop(b, n)`: `b` without its first `min(n, len)` bytes. Fails when `n` is outside `[0, 2^31)`.
///
/// JuLC twin: `BytesAdapter.drop(bs, n)`.
pub fn drop(b: ByteArray, n: Int) -> ByteArray {
  if n < 0 || n >= two_31 {
    fail @"drop: n must be in [0, 2^31)"
  } else {
    builtin.slice_bytearray(n, builtin.length_of_bytearray(b), b)
  }
}

/// `std/bytes` `byteAt(b, i)`: the byte at `i`, 0 to 255. Fails when `i` is outside `[0, 2^31)`, then when `i` is not
/// below the length.
///
/// JuLC twin: `BytesAdapter.at(bs, index)`.
pub fn byte_at(b: ByteArray, i: Int) -> Int {
  if i < 0 || i >= two_31 {
    fail @"at: index must be in [0, 2^31)"
  } else if i >= builtin.length_of_bytearray(b) {
    fail @"at: index past the end"
  } else {
    builtin.index_bytearray(b, i)
  }
}

/// `std/bytes` `toInt(b)`: `b` read as an unsigned big-endian integer; `#""` is 0.
///
/// JuLC twin: `ByteStringLib.byteStringToInteger(true, b)`.
pub fn to_int(b: ByteArray) -> Int {
  builtin.bytearray_to_integer(True, b)
}

/// `std/bytes` `toHex(b)`: lower-case ASCII hex, two characters a byte, as bytes. (Aiken's `bytearray.to_hex` writes
/// upper case and returns a `String`.)
///
/// JuLC twin: `ByteStringLib.toHex(b)`.
pub fn to_hex(b: ByteArray) -> ByteArray {
  do_to_hex(b, builtin.length_of_bytearray(b) - 1, #"")
}

fn do_to_hex(b: ByteArray, i: Int, acc: ByteArray) -> ByteArray {
  if i < 0 {
    acc
  } else {
    let byte = builtin.index_bytearray(b, i)
    do_to_hex(
      b,
      i - 1,
      builtin.cons_bytearray(
        hex_digit(builtin.quotient_integer(byte, 16)),
        builtin.cons_bytearray(
          hex_digit(builtin.remainder_integer(byte, 16)),
          acc,
        ),
      ),
    )
  }
}

/// The ASCII code of the lower-case hex digit `n` (0 to 15).
fn hex_digit(n: Int) -> Int {
  if n < 10 {
    n + 48
  } else {
    n + 87
  }
}

/// `a < b` on `Bytes`, `Key` and `Hash`: lexicographic by unsigned byte, a proper prefix being smaller (§3.3).
///
/// JuLC twin: `ByteStringLib.lessThan(a, b)` (the `lessThanByteString` builtin).
pub fn less_than(a: ByteArray, b: ByteArray) -> Bool {
  builtin.less_than_bytearray(a, b)
}

/// `a <= b` on byte strings (§3.3).
///
/// JuLC twin: `ByteStringLib.lessThanEquals(a, b)` (the `lessThanEqualsByteString` builtin).
pub fn less_or_equal(a: ByteArray, b: ByteArray) -> Bool {
  builtin.less_than_equals_bytearray(a, b)
}

/// The prelude's `asKey(b)`: `b` when it has 28 bytes, else a failure.
///
/// JuLC twin: the Java lowering's generated `asKey__(b)`.
pub fn as_key(b: ByteArray) -> ByteArray {
  if builtin.length_of_bytearray(b) == 28 {
    b
  } else {
    fail @"asKey: not a 28-byte key hash"
  }
}

/// The prelude's `asHash(b)`: `b` when it has 28 bytes, else a failure.
///
/// JuLC twin: the Java lowering's generated `asHash__(b)`.
pub fn as_hash(b: ByteArray) -> ByteArray {
  if builtin.length_of_bytearray(b) == 28 {
    b
  } else {
    fail @"asHash: not a 28-byte script hash"
  }
}

// ---- tests (vectors from jsc-2-semantics.md §3.3, §3.10) -------------------------------------------------------------

test slice_clamps_to_the_length() {
  and {
    slice(#"0102030405", 1, 3) == #"020304",
    slice(#"0102030405", 3, 10) == #"0405",
    slice(#"0102030405", 7, 2) == #"",
    slice(#"", 0, 0) == #"",
  }
}

test slice_with_a_negative_start_fails() fail {
  slice(#"01", -1, 1) == #"" || True
}

test slice_with_a_start_of_2_31_fails() fail {
  slice(#"01", 2147483648, 1) == #"" || True
}

test slice_with_a_negative_length_fails() fail {
  slice(#"01", 0, -1) == #"" || True
}

test take_and_drop_split() {
  and {
    take(#"010203", 2) == #"0102",
    drop(#"010203", 2) == #"03",
    take(#"010203", 9) == #"010203",
    drop(#"010203", 9) == #"",
    take(#"010203", 0) == #"",
    drop(#"010203", 0) == #"010203",
    take(#"01", 2147483647) == #"01",
    drop(#"01", 2147483647) == #"",
  }
}

test take_with_a_negative_count_fails() fail {
  take(#"01", -1) == #"" || True
}

test drop_past_2_31_fails() fail {
  drop(#"01", 2147483648) == #"" || True
}

test byte_at_reads_unsigned_bytes() {
  byte_at(#"00ff7f", 1) == 255 && byte_at(#"00ff7f", 2) == 127
}

test byte_at_past_the_end_fails() fail {
  byte_at(#"00ff", 2) == 0 || True
}

test byte_at_a_negative_index_fails() fail {
  byte_at(#"00ff", -1) == 0 || True
}

test to_int_is_unsigned_big_endian() {
  to_int(#"") == 0 && to_int(#"0f4240") == 1000000 && to_int(#"ff") == 255
}

test to_hex_is_lower_case_ascii() {
  to_hex(#"00ab") == "00ab" && to_hex(#"") == "" && to_hex(#"ff10") == "ff10"
}

test bytes_compare_lexicographically() {
  and {
    less_than(#"01", #"0100"),
    less_than(#"0100", #"02"),
    less_than(#"7f", #"80"),
    !less_than(#"02", #"02"),
    less_or_equal(#"02", #"02"),
  }
}

test as_key_takes_28_bytes() {
  as_key(#"00000000000000000000000000000000000000000000000000000000") == #"00000000000000000000000000000000000000000000000000000000"
}

test as_key_refuses_27_bytes() fail {
  as_key(#"000000000000000000000000000000000000000000000000000000") == #"" || True
}

test as_hash_refuses_29_bytes() fail {
  as_hash(#"0000000000000000000000000000000000000000000000000000000000") == #"" || True
}

test concat_and_length() {
  concat(#"01", #"0203") == #"010203" && length(#"010203") == 3 && length(#"") == 0
}
