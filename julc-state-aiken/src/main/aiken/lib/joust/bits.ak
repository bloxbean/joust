//// `.jsc`'s `std/bits` rows with JOUST's meaning (ADR-0026 D4; `docs/reference/jsc-2-semantics.md`): `readBit`,
//// `shift` and `rotate` have julc-state-api's `BitsAdapter` domains, failures and messages; the others are the bitwise
//// builtins, as JuLC's `BitwiseLib` calls them. A failure message is the JVM adapter's `Require` message, word for word.
////
//// Part of the JOUST Aiken support library (ADR-0026 D4): shared by every generated contract, never contract-specific.

use aiken/builtin

/// 2^31: the adapters' index domain.
const two_31 = 2147483648

/// `andBytes(pad, a, b)`. JuLC twin: `BitwiseLib.andByteString`.
pub fn and_bytes(pad: Bool, a: ByteArray, b: ByteArray) -> ByteArray {
  builtin.and_bytearray(pad, a, b)
}

/// `orBytes(pad, a, b)`. JuLC twin: `BitwiseLib.orByteString`.
pub fn or_bytes(pad: Bool, a: ByteArray, b: ByteArray) -> ByteArray {
  builtin.or_bytearray(pad, a, b)
}

/// `xorBytes(pad, a, b)`. JuLC twin: `BitwiseLib.xorByteString`.
pub fn xor_bytes(pad: Bool, a: ByteArray, b: ByteArray) -> ByteArray {
  builtin.xor_bytearray(pad, a, b)
}

/// `complement(b)`. JuLC twin: `BitwiseLib.complementByteString`.
pub fn complement(b: ByteArray) -> ByteArray {
  builtin.complement_bytearray(b)
}

/// `countSetBits(b)`. JuLC twin: `BitwiseLib.countSetBits`.
pub fn count_set_bits(b: ByteArray) -> Int {
  builtin.count_set_bits(b)
}

/// `findFirstSetBit(b)`: -1 when no bit is set. JuLC twin: `BitwiseLib.findFirstSetBit`.
pub fn find_first_set_bit(b: ByteArray) -> Int {
  builtin.find_first_set_bit(b)
}

/// `readBit(b, i)`: bit `i` (bit 0 is the last byte's lowest). Fails when `i` is outside `[0, 2^31)`, then when it is
/// not below `8 * length(b)`. JuLC twin: `BitsAdapter.readBit`.
pub fn read_bit(b: ByteArray, i: Int) -> Bool {
  if i < 0 || i >= two_31 {
    fail @"readBit: index must be in [0, 2^31)"
  } else if i >= builtin.length_of_bytearray(b) * 8 {
    fail @"readBit: index past the end"
  } else {
    builtin.read_bit(b, i)
  }
}

/// `shift(b, n)`: shifted by `n` bits (positive: left), zero bits filling. Fails when `n` is outside `(-2^31, 2^31)`.
/// JuLC twin: `BitsAdapter.shift`.
pub fn shift(b: ByteArray, n: Int) -> ByteArray {
  if n <= -two_31 || n >= two_31 {
    fail @"shift: n must be in (-2^31, 2^31)"
  } else {
    builtin.shift_bytearray(b, n)
  }
}

/// `rotate(b, n)`: rotated by `n` bits (positive: left). Fails when `n` is outside `(-2^31, 2^31)`. JuLC twin:
/// `BitsAdapter.rotate`.
pub fn rotate(b: ByteArray, n: Int) -> ByteArray {
  if n <= -two_31 || n >= two_31 {
    fail @"rotate: n must be in (-2^31, 2^31)"
  } else {
    builtin.rotate_bytearray(b, n)
  }
}

// ------------------------------------------------------------------------------------------------ tests

test the_builtins() {
  and {
    and_bytes(False, #"ff0f", #"0f") == #"0f",
    or_bytes(True, #"f0", #"0f00") == #"ff00",
    xor_bytes(False, #"ff", #"0f") == #"f0",
    complement(#"0f") == #"f0",
    count_set_bits(#"ff01") == 9,
    find_first_set_bit(#"0000") == -1,
    read_bit(#"01", 0),
    !read_bit(#"01", 1),
    shift(#"01", 1) == #"02",
    rotate(#"80", 1) == #"01",
  }
}

test read_bit_past_the_end_fails() fail {
  read_bit(#"01", 8) || True
}

test read_bit_with_a_negative_index_fails() fail {
  read_bit(#"01", -1) || True
}

test shift_by_2_31_fails() fail {
  shift(#"01", 2147483648) == #"" || True
}

test rotate_by_minus_2_31_fails() fail {
  rotate(#"01", -2147483648) == #"" || True
}
