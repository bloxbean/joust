package org.julclang.state.aiken;

/**
 * BLAKE2b (RFC 7693), unkeyed, for script hashes: this module needs no crypto library on the processor path. A Plutus
 * script's hash is {@code blake2b_224(0x03 ‖ script)} for Plutus V3, where the script is the blueprint's
 * {@code compiledCode} bytes.
 */
final class Blake2b {
    private Blake2b() {}

    private static final long[] IV = {
            0x6a09e667f3bcc908L, 0xbb67ae8584caa73bL, 0x3c6ef372fe94f82bL, 0xa54ff53a5f1d36f1L,
            0x510e527fade682d1L, 0x9b05688c2b3e6c1fL, 0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L};

    private static final byte[][] SIGMA = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15},
            {14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3},
            {11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4},
            {7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8},
            {9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13},
            {2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9},
            {12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11},
            {13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10},
            {6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5},
            {10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0}};

    /** The {@code outLen}-byte BLAKE2b digest of {@code data} ({@code 1 <= outLen <= 64}). */
    static byte[] hash(int outLen, byte[] data) {
        if (outLen < 1 || outLen > 64) throw new IllegalArgumentException("BLAKE2b output length " + outLen);
        long[] h = IV.clone();
        h[0] ^= 0x01010000L ^ outLen;
        long[] m = new long[16];
        int blocks = Math.max(1, (data.length + 127) / 128);
        for (int b = 0; b < blocks; b++) {
            int off = b * 128;
            boolean last = b == blocks - 1;
            for (int w = 0; w < 16; w++) {
                long v = 0;
                for (int k = 7; k >= 0; k--) {
                    int idx = off + w * 8 + k;
                    v = (v << 8) | (idx < data.length ? data[idx] & 0xFF : 0);
                }
                m[w] = v;
            }
            long counter = last ? data.length : (long) off + 128;
            compress(h, m, counter, last);
        }
        byte[] out = new byte[outLen];
        for (int k = 0; k < outLen; k++) out[k] = (byte) (h[k / 8] >>> (8 * (k % 8)));
        return out;
    }

    /** {@code blake2b_224(0x03 ‖ script)}: a Plutus V3 script's hash, as lower-case hex. */
    static String plutusV3ScriptHash(byte[] script) {
        byte[] tagged = new byte[script.length + 1];
        tagged[0] = 0x03;
        System.arraycopy(script, 0, tagged, 1, script.length);
        return java.util.HexFormat.of().formatHex(hash(28, tagged));
    }

    private static void compress(long[] h, long[] m, long counter, boolean last) {
        long[] v = new long[16];
        System.arraycopy(h, 0, v, 0, 8);
        System.arraycopy(IV, 0, v, 8, 8);
        v[12] ^= counter;   // messages here are far below 2^64 bytes: the high counter word stays 0
        if (last) v[14] = ~v[14];
        for (int r = 0; r < 12; r++) {
            byte[] s = SIGMA[r % 10];
            g(v, 0, 4, 8, 12, m[s[0]], m[s[1]]);
            g(v, 1, 5, 9, 13, m[s[2]], m[s[3]]);
            g(v, 2, 6, 10, 14, m[s[4]], m[s[5]]);
            g(v, 3, 7, 11, 15, m[s[6]], m[s[7]]);
            g(v, 0, 5, 10, 15, m[s[8]], m[s[9]]);
            g(v, 1, 6, 11, 12, m[s[10]], m[s[11]]);
            g(v, 2, 7, 8, 13, m[s[12]], m[s[13]]);
            g(v, 3, 4, 9, 14, m[s[14]], m[s[15]]);
        }
        for (int k = 0; k < 8; k++) h[k] ^= v[k] ^ v[k + 8];
    }

    private static void g(long[] v, int a, int b, int c, int d, long x, long y) {
        v[a] = v[a] + v[b] + x;
        v[d] = Long.rotateRight(v[d] ^ v[a], 32);
        v[c] = v[c] + v[d];
        v[b] = Long.rotateRight(v[b] ^ v[c], 24);
        v[a] = v[a] + v[b] + y;
        v[d] = Long.rotateRight(v[d] ^ v[a], 16);
        v[c] = v[c] + v[d];
        v[b] = Long.rotateRight(v[b] ^ v[c], 63);
    }
}
