package org.julclang.state.testkit;

import org.julclang.core.PlutusData;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * A Plutus data value as a map key, stack-safe by construction (#234 r16 C204): its exact, prefix-free byte encoding,
 * computed with an explicit stack, compared with {@link Arrays#equals} and hashed once. Two keys are equal exactly when the
 * data are (equal hashes of distinct data never make them equal); no data is too deep to key, and no recursive
 * {@code equals} or {@code hashCode} of the data ever runs.
 */
public final class DataKey {
    private final byte[] bytes;
    private final int hash;

    private DataKey(byte[] bytes) {
        this.bytes = bytes;
        this.hash = Arrays.hashCode(bytes);
    }

    /** The key of {@code d}. */
    public static DataKey of(PlutusData d) {
        return new DataKey(encode(d));
    }

    /**
     * {@code d}'s encoding, depth-first: a constructor {@code 'C'}, its tag and its field count, then its fields; a list
     * {@code 'L'} and its length, then its items; a map {@code 'M'} and its size, then each key and value; an integer
     * {@code 'I'} and its two's-complement bytes; bytes {@code 'B'} and their bytes. Every variable part is length-prefixed,
     * so the encoding is injective.
     */
    static byte[] encode(PlutusData d) {
        var out = new ByteArrayOutputStream();
        var stack = new ArrayDeque<PlutusData>();
        stack.push(d);
        while (!stack.isEmpty()) {
            switch (stack.pop()) {
                case PlutusData.ConstrData c -> {
                    out.write('C');
                    integer(out, c.constructorTag());
                    length(out, c.fields().size());
                    for (int i = c.fields().size() - 1; i >= 0; i--) stack.push(c.fields().get(i));
                }
                case PlutusData.ListData l -> {
                    out.write('L');
                    length(out, l.items().size());
                    for (int i = l.items().size() - 1; i >= 0; i--) stack.push(l.items().get(i));
                }
                case PlutusData.MapData m -> {
                    out.write('M');
                    length(out, m.entries().size());
                    for (int i = m.entries().size() - 1; i >= 0; i--) {
                        stack.push(m.entries().get(i).value());
                        stack.push(m.entries().get(i).key());
                    }
                }
                case PlutusData.IntData n -> {
                    out.write('I');
                    integer(out, n.value());
                }
                case PlutusData.BytesData b -> {
                    out.write('B');
                    length(out, b.value().length);
                    out.writeBytes(b.value());
                }
            }
        }
        return out.toByteArray();
    }

    private static void integer(ByteArrayOutputStream out, BigInteger v) {
        byte[] b = v.toByteArray();
        length(out, b.length);
        out.writeBytes(b);
    }

    private static void length(ByteArrayOutputStream out, int n) {
        out.write(n >>> 24);
        out.write(n >>> 16);
        out.write(n >>> 8);
        out.write(n);
    }

    /**
     * #253 r6 C213: the full SHA-256 of {@code d}'s exact encoding ({@link #encode}: stack-safe, injective), as hex. No
     * truncation and no fallback: any depth has one.
     */
    public static String digest(PlutusData d) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(encode(d)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The encoding's length in bytes. */
    public int size() {
        return bytes.length;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof DataKey k && k.hash == hash && Arrays.equals(k.bytes, bytes);
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public String toString() {
        return "DataKey[" + bytes.length + " bytes, hash " + Integer.toHexString(hash) + "]";
    }
}
