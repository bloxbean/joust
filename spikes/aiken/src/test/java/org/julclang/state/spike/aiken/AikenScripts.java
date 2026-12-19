package org.julclang.state.spike.aiken;

import org.julclang.core.Program;
import org.julclang.core.flat.UplcFlatDecoder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads what {@code aiken build} and {@code aiken export} write, in the forms the JOUST runtime takes.
 * <p>
 * Aiken's {@code compiledCode} is the script as the ledger hashes it: flat bytes wrapped in ONE CBOR byte string.
 * cardano-client-lib's {@code PlutusV3Script.cborHex} (and JuLC's {@code META-INF/plutus/*.plutus.json}) is the text
 * envelope form: that byte string wrapped in a SECOND one. So the runtime's {@code scriptCborHex} is Aiken's
 * {@code compiledCode} wrapped once more.
 */
final class AikenScripts {
    private AikenScripts() {}

    private static final Pattern CODE = Pattern.compile("\"compiledCode\"\\s*:\\s*\"([0-9a-f]+)\"");
    private static final Pattern HASH = Pattern.compile("\"hash\"\\s*:\\s*\"([0-9a-f]+)\"");

    static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The first validator's compiledCode in a plutus.json (a multi-handler validator: all handlers share it). */
    static String compiledCode(Path plutusJson) {
        return first(CODE, read(plutusJson));
    }

    /** The first validator's hash in a plutus.json. */
    static String hash(Path plutusJson) {
        return first(HASH, read(plutusJson));
    }

    /** The compiledCode of an {@code aiken export} file. */
    static String exportedCode(Path exportJson) {
        return first(CODE, read(exportJson));
    }

    private static String first(Pattern p, String s) {
        Matcher m = p.matcher(s);
        if (!m.find()) throw new IllegalStateException("no " + p.pattern() + " in the Aiken output");
        return m.group(1);
    }

    /** Aiken's compiledCode (one CBOR wrap) as cardano-client-lib's cborHex (two). */
    static String toCclCborHex(String compiledCode) {
        byte[] inner = HexFormat.of().parseHex(compiledCode);
        return HexFormat.of().formatHex(cborBytes(inner));
    }

    static byte[] cborBytes(byte[] b) {
        int n = b.length;
        byte[] head;
        if (n < 24) head = new byte[]{(byte) (0x40 | n)};
        else if (n < 0x100) head = new byte[]{0x58, (byte) n};
        else if (n < 0x10000) head = new byte[]{0x59, (byte) (n >> 8), (byte) n};
        else head = new byte[]{0x5A, (byte) (n >> 24), (byte) (n >> 16), (byte) (n >> 8), (byte) n};
        byte[] out = new byte[head.length + n];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(b, 0, out, head.length, n);
        return out;
    }

    /** Strips CBOR byte-string wrappers (any number) down to the flat bytes. */
    static byte[] flat(byte[] b) {
        byte[] cur = b;
        while (((cur[0] & 0xFF) >> 5) == 2) {
            int info = cur[0] & 0x1F;
            int header;
            long len;
            if (info < 24) { header = 1; len = info; }
            else if (info == 24) { header = 2; len = cur[1] & 0xFF; }
            else if (info == 25) { header = 3; len = ((cur[1] & 0xFF) << 8) | (cur[2] & 0xFF); }
            else if (info == 26) { header = 5; len = ((long) (cur[1] & 0xFF) << 24) | ((cur[2] & 0xFF) << 16) | ((cur[3] & 0xFF) << 8) | (cur[4] & 0xFF); }
            else break;
            if (header + len != cur.length) break;
            cur = java.util.Arrays.copyOfRange(cur, header, cur.length);
        }
        return cur;
    }

    static Program program(String cborHex) {
        return UplcFlatDecoder.decodeProgram(flat(HexFormat.of().parseHex(cborHex)));
    }
}
