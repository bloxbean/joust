package org.julclang.state.runtime;

import com.bloxbean.cardano.client.plutus.spec.PlutusV3Script;
import com.bloxbean.cardano.client.util.HexUtil;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * ADR-0026 D6 (r13; #230 D38, D48, D50): the one check of a description against a script resolved separately from it.
 * A description built by Aiken carries {@code x-joust.onchain = {"backend": "aiken", "scriptHash": "<56 hex>"}}, the hash
 * of the <b>unapplied</b> script (for a parameterized contract neither its policy id nor an address). Every consumer that
 * pairs a description with a script ({@code DescribedContract}, the prepare service's {@code ServedContract}, the dev
 * host's {@code Contracts}, the Wasm engine's catalogue) calls this before it serves, advertises or runs anything:
 * <ul>
 *   <li>the description's {@code x-joust.onchain}, when present, names a backend ({@code aiken}) and a well-formed hash;</li>
 *   <li>with a generated client's spec, the description's backend is the spec's ({@link ContractSpec#onchain});</li>
 *   <li>for an Aiken description, the hash is the hash of the unapplied script the handle uses (read through
 *       {@link StateContractHandle#unappliedScript}, which also checks a generated client's pin).</li>
 * </ul>
 * A JuLC description (no {@code x-joust.onchain}) with a JuLC spec is unchanged: nothing is read.
 */
public final class ScriptPairing {

    private ScriptPairing() {
    }

    /** What a description's {@code x-joust.onchain} says: the backend ({@code null}: JuLC) and the script hash (or null). */
    public record Onchain(String backend, String scriptHash) {
        static final Onchain JULC = new Onchain(null, null);
    }

    /**
     * The description's {@code x-joust.onchain} ({@code x}: its {@code x-joust}), checked for shape: an entry that names no
     * backend, an unknown backend, a hash that is not 56 lowercase hex digits, and an Aiken entry with no hash are refused
     * rather than read as JuLC. {@code name}: the contract, for messages.
     */
    public static Onchain onchain(String name, JsonNode x) {
        if (x == null || !x.has("onchain")) return Onchain.JULC;
        JsonNode onchain = x.get("onchain");
        JsonNode backend = onchain.path("backend"), hash = onchain.path("scriptHash");
        if (!onchain.isObject() || !backend.isTextual()) {
            throw new JoustException(name + ": the description's x-joust.onchain names no backend");
        }
        if (!ContractSpec.AIKEN.equals(backend.asText())) {
            throw new JoustException(name + ": the description names an unknown on-chain backend " + backend.asText());
        }
        if (hash.isMissingNode() || hash.isNull()) {
            throw new JoustException(name + " was built by the Aiken backend, but its description gives no script hash"
                    + " (x-joust.onchain.scriptHash): no script can be paired with it, and it is refused (ADR-0026 D6)");
        }
        if (!hash.isTextual() || !isScriptHash(hash.asText())) {
            throw new JoustException(name + ": the description's x-joust.onchain.scriptHash is not a script hash (56 lowercase"
                    + " hex digits)");
        }
        return new Onchain(backend.asText(), hash.asText());
    }

    /**
     * Checks a description ({@code x}: its {@code x-joust}) against the generated client's {@code spec} it is served with:
     * the backends agree, and an Aiken description's hash is the hash of the unapplied script the handle uses.
     */
    public static void check(String name, JsonNode x, ContractSpec<?> spec) {
        Onchain o = onchain(name, x);
        String specBackend = spec.onchain();
        if (o.backend() == null ? specBackend != null : !o.backend().equals(specBackend)) {
            throw new JoustException(name + ": the description says " + backend(o.backend()) + ", but the client's spec says "
                    + backend(specBackend) + ": they are not one build, and the contract is refused (ADR-0026 D6)");
        }
        if (o.backend() == null) return;
        compare(name, o.scriptHash(), StateContractHandle.unappliedScript(spec));
    }

    /**
     * Checks a description ({@code x}: its {@code x-joust}) against the unapplied script {@code scriptCborHex} it is
     * served with, when there is no generated client (the Wasm engine's catalogue): an Aiken description's hash is that
     * script's hash.
     */
    public static void check(String name, JsonNode x, String scriptCborHex) {
        Onchain o = onchain(name, x);
        if (o.backend() == null) return;
        compare(name, o.scriptHash(), PlutusV3Script.builder().cborHex(scriptCborHex).build());
    }

    private static void compare(String name, String expected, PlutusV3Script script) {
        String actual;
        try {
            actual = HexUtil.encodeHexString(script.getScriptHash());
        } catch (Exception e) {
            throw new JoustException(name + ": the script cannot be read: " + e.getMessage(), e);
        }
        if (!expected.equals(actual)) {
            throw new JoustException(name + ": the script has the hash " + actual + ", but the description's build gave "
                    + expected + " (x-joust.onchain.scriptHash): they are not one build, and the contract is refused (ADR-0026 D6)");
        }
    }

    private static String backend(String b) {
        return b == null ? "JuLC" : "the backend " + b;
    }

    static boolean isScriptHash(String s) {
        if (s.length() != 56) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(c >= '0' && c <= '9') && !(c >= 'a' && c <= 'f')) return false;
        }
        return true;
    }
}
