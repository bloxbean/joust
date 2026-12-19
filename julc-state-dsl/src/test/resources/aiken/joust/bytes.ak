//// Stand-in for julc-state-aiken's joust/bytes (ADR-0026 D4): std/bytes with BytesAdapter's domains and messages.

use aiken/builtin
use aiken/primitive/bytearray

const two_31 = 2147483648

pub fn length(b: ByteArray) -> Int {
  builtin.length_of_bytearray(b)
}

pub fn concat(a: ByteArray, b: ByteArray) -> ByteArray {
  builtin.append_bytearray(a, b)
}

pub fn slice(b: ByteArray, start: Int, n: Int) -> ByteArray {
  expect or {
      start >= 0 && start < two_31,
      fail @"slice: start must be in [0, 2^31)",
    }
  expect or {
      n >= 0 && n < two_31,
      fail @"slice: length must be in [0, 2^31)",
    }
  builtin.slice_bytearray(start, n, b)
}

pub fn take(b: ByteArray, n: Int) -> ByteArray {
  expect or {
      n >= 0 && n < two_31,
      fail @"take: n must be in [0, 2^31)",
    }
  builtin.slice_bytearray(0, n, b)
}

pub fn drop(b: ByteArray, n: Int) -> ByteArray {
  expect or {
      n >= 0 && n < two_31,
      fail @"drop: n must be in [0, 2^31)",
    }
  builtin.slice_bytearray(n, builtin.length_of_bytearray(b), b)
}

pub fn byte_at(b: ByteArray, i: Int) -> Int {
  expect or {
      i >= 0 && i < two_31,
      fail @"at: index must be in [0, 2^31)",
    }
  expect or {
      i < builtin.length_of_bytearray(b),
      fail @"at: index past the end",
    }
  builtin.index_bytearray(b, i)
}

pub fn to_int(b: ByteArray) -> Int {
  bytearray.to_int_big_endian(b)
}

pub fn to_hex(b: ByteArray) -> ByteArray {
  bytearray.from_string(bytearray.to_hex(b))
}

pub fn as_key(b: ByteArray) -> ByteArray {
  expect or {
      builtin.length_of_bytearray(b) == 28,
      fail @"asKey: not a 28-byte key hash",
    }
  b
}

pub fn as_hash(b: ByteArray) -> ByteArray {
  expect or {
      builtin.length_of_bytearray(b) == 28,
      fail @"asHash: not a 28-byte script hash",
    }
  b
}
