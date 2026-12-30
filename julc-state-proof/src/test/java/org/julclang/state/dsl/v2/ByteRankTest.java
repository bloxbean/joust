package org.julclang.state.dsl.v2;

import java.math.BigInteger;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ByteRankTest {
    @Test void everyLengthHasADistinctFirstAndLastValue() {
        BigInteger first = BigInteger.ZERO;
        for (int length = 0; length <= 64; length++) {
            byte[] value = new byte[length];
            assertEquals(first, ByteRank.encode(value));
            assertArrayEquals(value, ByteRank.decode(first));
            if (length == 28) assertEquals(ByteRank.FIRST_28, first);
            if (length == 29) assertEquals(ByteRank.AFTER_28, first);
            Arrays.fill(value, (byte) 0xff);
            first = first.add(BigInteger.ONE.shiftLeft(8 * length));
            assertEquals(first.subtract(BigInteger.ONE), ByteRank.encode(value));
            assertArrayEquals(value, ByteRank.decode(first.subtract(BigInteger.ONE)));
        }
        assertThrows(IllegalStateException.class, () -> ByteRank.decode(BigInteger.ONE.negate()));
    }
}
