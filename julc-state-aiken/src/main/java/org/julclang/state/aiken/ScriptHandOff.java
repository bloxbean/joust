package org.julclang.state.aiken;

import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * The script hand-off file (ADR-0026 D6): an Aiken-built validator in JuLC's {@code .plutus.json} schema, exactly, so
 * that the runtime ({@code ValidatorScripts}), the test kit and every other reader take it as they take a JuLC script.
 * <p>
 * Aiken's {@code compiledCode} is the program as the ledger hashes it: flat bytes in ONE CBOR byte string. JuLC's
 * {@code cborHex} (cardano-client-lib's {@code PlutusV3Script.cborHex}) is that byte string wrapped in a SECOND one
 * (F14): {@link #cborHex()} is {@code compiledCode} wrapped once more. {@code sizeBytes} is the flat program's size, as
 * JuLC writes it. A parameterized validator ({@code @Params}) takes exactly one parameter, written {@code PARAMS:PlutusData}
 * as JuLC writes it, and its {@code hash} field is empty (the unapplied hash is no script's on chain), as JuLC's is;
 * {@link #scriptHash()} still holds the unapplied hash, which the build record records.
 *
 * @param validatorClass the validator holder's binary name ({@code org.example.Counter2Validator})
 * @param compiledCode   Aiken's {@code compiledCode}
 * @param scriptHash     Aiken's {@code hash} of it (unapplied when parameterized)
 * @param parameterized  whether the validator takes the {@code PARAMS} parameter
 */
public record ScriptHandOff(String validatorClass, String compiledCode, String scriptHash, boolean parameterized) {

    /** The parameter list JuLC writes for a contract with {@code @Params}. */
    public static final String PARAMS = "PARAMS:PlutusData";

    /** Refuses a hash that is not {@code compiledCode}'s ({@code blake2b_224(0x03 ‖ compiledCode)}, lower-case hex). */
    public ScriptHandOff {
        if (validatorClass == null || validatorClass.isBlank()) throw new IllegalArgumentException("no validator class");
        flatSize(compiledCode);
        checkHash(compiledCode, scriptHash);
    }

    /**
     * Refuses unless {@code hash} is the Plutus V3 hash of {@code compiledCode}, written as 56 lower-case hex digits
     * (R7: the hash handed off, recorded and used as policy id and address is the code's, never taken on trust).
     */
    static void checkHash(String compiledCode, String hash) {
        if (hash == null || !hash.matches("[0-9a-f]{56}")) {
            throw new IllegalArgumentException("a script hash must be 56 lower-case hex digits: " + hash);
        }
        String actual = Blake2b.plutusV3ScriptHash(HexFormat.of().parseHex(compiledCode));
        if (!actual.equals(hash)) {
            throw new IllegalArgumentException("the hash " + hash + " is not the code's (blake2b_224(0x03 ‖ compiledCode) = " + actual + ")");
        }
    }

    /** The hand-off of {@code validator} (from the blueprint), for the holder class {@code validatorClass}. */
    public static ScriptHandOff of(String validatorClass, Blueprint.Validator validator) {
        if (validator.parameters().size() > 1) {
            throw new IllegalArgumentException(validator.name() + " takes " + validator.parameters().size()
                    + " parameters; a JOUST validator takes at most one (the @Params record)");
        }
        return new ScriptHandOff(validatorClass, validator.compiledCode(), validator.hash(), validator.parameterized());
    }

    /** The validator's simple name ({@code Counter2Validator}), the hand-off's {@code description}. */
    public String simpleName() {
        String s = validatorClass.substring(validatorClass.lastIndexOf('.') + 1);
        return s.substring(s.lastIndexOf('$') + 1);
    }

    /** {@code compiledCode} wrapped in a second CBOR byte string: cardano-client-lib's and JuLC's {@code cborHex}. */
    public String cborHex() {
        return HexFormat.of().formatHex(cborBytes(HexFormat.of().parseHex(compiledCode)));
    }

    /**
     * The runtime's reference-script bound (StateContractHandle: a reference script must fit a 16 KB transaction), in the
     * bytes of {@link #deployedBytes}.
     */
    public static final int DEPLOY_LIMIT = 15_000;

    /**
     * The script as deployed, in bytes (#262 C305): {@link #cborHex()}'s, the double CBOR byte string cardano-client-lib's
     * {@code PlutusV3Script.getCborHex()} holds, which StateContractHandle measures against {@link #DEPLOY_LIMIT}. The
     * ledger's reference-script envelope ({@code #6.24(bytes .cbor [3, script])}) adds a few bytes more.
     */
    public int deployedBytes() {
        return cborHex().length() / 2;
    }

    /** The flat program's size in bytes (JuLC's {@code sizeBytes}). */
    public int sizeBytes() {
        return flatSize(compiledCode);
    }

    /**
     * The resource paths JuLC writes a script to, both of which this hand-off is written to: under the binary name
     * ({@code META-INF/plutus/org/example/Counter2Validator.plutus.json}), then under the simple name
     * ({@code META-INF/plutus/Counter2Validator.plutus.json}, which {@code ValidatorScripts} reads), once when equal.
     */
    public List<String> resourcePaths() {
        String qualified = "META-INF/plutus/" + validatorClass.replace('.', '/') + ".plutus.json";
        String simple = "META-INF/plutus/" + simpleName() + ".plutus.json";
        return qualified.equals(simple) ? List.of(qualified) : List.of(qualified, simple);
    }

    /**
     * The hand-off file: JuLC's {@code ValidatorOutput.toJson()} text for this script, byte for byte as JuLC writes it
     * under the root locale (ASCII digits, whatever the default locale; JuLC's own writer follows the default locale).
     */
    public String json() {
        return String.format(Locale.ROOT, """
                {
                  "type": "PlutusScriptV3",
                  "purpose": "multi",
                  "description": "%s",
                  "validator": "%s",
                  "cborHex": "%s",
                  "hash": "%s",
                  "params": "%s",
                  "sizeBytes": %d
                }
                """, simpleName(), validatorClass, cborHex(), parameterized ? "" : scriptHash,
                parameterized ? PARAMS : "", sizeBytes());
    }

    /** A CBOR byte string holding {@code b}. */
    static byte[] cborBytes(byte[] b) {
        int n = b.length;
        byte[] head;
        if (n < 24) head = new byte[]{(byte) (0x40 | n)};
        else if (n < 0x100) head = new byte[]{0x58, (byte) n};
        else if (n < 0x10000) head = new byte[]{0x59, (byte) (n >> 8), (byte) n};
        else head = new byte[]{0x5A, (byte) (n >>> 24), (byte) (n >> 16), (byte) (n >> 8), (byte) n};
        byte[] out = new byte[head.length + n];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(b, 0, out, head.length, n);
        return out;
    }

    /** The length of the byte string {@code compiledCode} holds; refuses anything but one definite CBOR byte string. */
    static int flatSize(String compiledCode) {
        byte[] b = HexFormat.of().parseHex(compiledCode);
        if (b.length == 0 || (b[0] & 0xE0) != 0x40) throw new IllegalArgumentException("compiledCode is not a CBOR byte string");
        int info = b[0] & 0x1F;
        long len;
        int header;
        if (info < 24) {
            header = 1;
            len = info;
        } else if (info == 24 && b.length >= 2) {
            header = 2;
            len = b[1] & 0xFF;
        } else if (info == 25 && b.length >= 3) {
            header = 3;
            len = ((b[1] & 0xFF) << 8) | (b[2] & 0xFF);
        } else if (info == 26 && b.length >= 5) {
            header = 5;
            len = ((long) (b[1] & 0xFF) << 24) | ((b[2] & 0xFF) << 16) | ((b[3] & 0xFF) << 8) | (b[4] & 0xFF);
        } else {
            throw new IllegalArgumentException("compiledCode: unsupported CBOR length");
        }
        if (header + len != b.length) throw new IllegalArgumentException("compiledCode: the byte string's length is not the file's");
        return (int) len;
    }
}
