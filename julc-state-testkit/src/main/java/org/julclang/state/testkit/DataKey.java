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

    /** #253 r7 C334: {@code d}'s exact encoding ({@link #encode}), to carry a datum of any depth between JVMs. */
    public static byte[] bytes(PlutusData d) {
        return encode(d);
    }

    /**
     * #253 r7 C334: the data {@link #bytes} encoded, decoded with an explicit stack (any depth); malformed or trailing bytes
     * are refused.
     */
    public static PlutusData decode(byte[] b) {
        record Frame(char kind, BigInteger tag, int n, java.util.List<PlutusData> items) {}
        var stack = new ArrayDeque<Frame>();
        int[] at = {0};
        while (true) {
            if (at[0] >= b.length) throw new IllegalArgumentException("truncated data encoding at " + at[0]);
            char kind = (char) (b[at[0]++] & 0xff);
            PlutusData done;
            switch (kind) {
                case 'C', 'L', 'M' -> {
                    BigInteger tag = kind == 'C' ? readInteger(b, at) : null;
                    int n = readLength(b, at);
                    int children = kind == 'M' ? Math.multiplyExact(n, 2) : n;
                    if (children > 0) {
                        stack.push(new Frame(kind, tag, children, new java.util.ArrayList<>(Math.min(children, 1 << 16))));
                        continue;
                    }
                    done = node(kind, tag, java.util.List.of());
                }
                case 'I' -> done = new PlutusData.IntData(readInteger(b, at));
                case 'B' -> done = new PlutusData.BytesData(readBytes(b, at, readLength(b, at)));
                default -> throw new IllegalArgumentException("not a data encoding: kind " + (int) kind + " at " + (at[0] - 1));
            }
            while (true) {
                if (stack.isEmpty()) {
                    if (at[0] != b.length) throw new IllegalArgumentException("trailing bytes after the data at " + at[0]);
                    return done;
                }
                Frame f = stack.peek();
                f.items().add(done);
                if (f.items().size() < f.n()) break;
                stack.pop();
                done = node(f.kind(), f.tag(), f.items());
            }
        }
    }

    private static PlutusData node(char kind, BigInteger tag, java.util.List<PlutusData> items) {
        return switch (kind) {
            case 'C' -> new PlutusData.ConstrData(tag, java.util.List.copyOf(items));
            case 'L' -> new PlutusData.ListData(java.util.List.copyOf(items));
            default -> {
                var pairs = new java.util.ArrayList<PlutusData.Pair>(items.size() / 2);
                for (int i = 0; i < items.size(); i += 2) pairs.add(new PlutusData.Pair(items.get(i), items.get(i + 1)));
                yield new PlutusData.MapData(pairs);
            }
        };
    }

    private static int readLength(byte[] b, int[] at) {
        if (at[0] + 4 > b.length) throw new IllegalArgumentException("truncated length at " + at[0]);
        int n = ((b[at[0]] & 0xff) << 24) | ((b[at[0] + 1] & 0xff) << 16) | ((b[at[0] + 2] & 0xff) << 8) | (b[at[0] + 3] & 0xff);
        at[0] += 4;
        if (n < 0) throw new IllegalArgumentException("negative length at " + (at[0] - 4));
        return n;
    }

    private static BigInteger readInteger(byte[] b, int[] at) {
        int n = readLength(b, at);
        if (n == 0) throw new IllegalArgumentException("an empty integer at " + at[0]);
        return new BigInteger(readBytes(b, at, n));
    }

    private static byte[] readBytes(byte[] b, int[] at, int n) {
        if (at[0] + n > b.length || at[0] + n < at[0]) throw new IllegalArgumentException("truncated bytes at " + at[0]);
        byte[] out = Arrays.copyOfRange(b, at[0], at[0] + n);
        at[0] += n;
        return out;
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
