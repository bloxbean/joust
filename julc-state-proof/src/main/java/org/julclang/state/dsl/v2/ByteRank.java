package org.julclang.state.dsl.v2;

import java.math.BigInteger;

/** A bijection from finite byte strings to natural numbers, ordered by length then unsigned value.
 * Fixed-width Key and Hash keep their unsigned encoding until widened to Bytes. */
final class ByteRank {
    private ByteRank() {}

    static final BigInteger FIRST_28 = first(28);
    static final BigInteger AFTER_28 = first(29);

    private static BigInteger first(int length) {
        // 1 + 256 + ... + 256^(length - 1)
        return BigInteger.ONE.shiftLeft(Math.multiplyExact(8, length)).subtract(BigInteger.ONE)
                .divide(BigInteger.valueOf(255));
    }

    static BigInteger encode(byte[] bytes) {
        return first(bytes.length).add(new BigInteger(1, bytes));
    }

    static byte[] decode(BigInteger rank) {
        if (rank.signum() < 0) throw new IllegalStateException("Negative byte rank");
        int length = (rank.multiply(BigInteger.valueOf(255)).add(BigInteger.ONE).bitLength() - 1) / 8;
        byte[] raw = rank.subtract(first(length)).toByteArray();
        byte[] bytes = new byte[length];
        int count = Math.min(raw.length, length);
        System.arraycopy(raw, raw.length - count, bytes, length - count, count);
        return bytes;
    }
}
