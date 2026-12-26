package org.julclang.state.aiken;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What {@code aiken build} writes to {@code plutus.json} (CIP-57), as far as JOUST reads it: the validators, each handler
 * with its {@code compiledCode} and {@code hash}, and the type definitions (for the static wire check against the JOUST
 * description, ADR-0026 D10/I1).
 * <p>
 * A handler's title is {@code <module>.<validator>.<handler>} ({@code counter2.counter2.spend}). All handlers of one
 * validator are one script; {@link #validator(String)} checks that they share the hash and the code.
 */
public final class Blueprint {

    /** One handler entry of {@code validators}. */
    public record Handler(String title, String compiledCode, String hash, Map<String, Object> entry) {}

    /**
     * One validator: its handlers' shared {@code compiledCode} (the flat program in ONE CBOR byte string, the form the
     * ledger hashes) and {@code hash}, the handler names ({@code mint}, {@code spend}, {@code else}, …) and whether it
     * takes parameters.
     */
    public record Validator(String name, String compiledCode, String hash, List<String> handlers, List<Object> parameters) {
        /** Whether the validator takes parameters (its unapplied hash is neither a policy id nor an address). */
        public boolean parameterized() {
            return !parameters.isEmpty();
        }
    }

    private final Map<String, Object> json;
    private final List<Handler> handlers;
    private final Map<String, Object> definitions;

    private Blueprint(Map<String, Object> json, List<Handler> handlers, Map<String, Object> definitions) {
        this.json = json;
        this.handlers = handlers;
        this.definitions = definitions;
    }

    /**
     * Parses a {@code plutus.json}. Anything malformed is an {@link IllegalArgumentException} (the compiler wraps it as
     * JSC1404): JSON that is not strict JSON, an entry of {@code validators} that is not an object or lacks a string
     * {@code title}, {@code compiledCode} or {@code hash}, a {@code compiledCode} that is not one CBOR byte string, a
     * {@code hash} that is not that code's Plutus V3 hash, {@code parameters} that are not an array of objects, or
     * {@code definitions} that are not an object.
     */
    @SuppressWarnings("unchecked")
    public static Blueprint parse(String plutusJson) {
        Map<String, Object> json = Json.object(plutusJson);
        var handlers = new ArrayList<Handler>();
        Object vs = json.get("validators");
        if (!(vs instanceof List<?> list)) throw new IllegalArgumentException("plutus.json: no validators array");
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> entry)) throw new IllegalArgumentException("plutus.json: a validator entry that is not an object");
            var v = (Map<String, Object>) entry;
            String title = string(v, "title"), code = string(v, "compiledCode"), hash = string(v, "hash");
            try {
                ScriptHandOff.flatSize(code);
                ScriptHandOff.checkHash(code, hash);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("plutus.json: " + title + ": " + e.getMessage(), e);
            }
            if (v.containsKey("parameters") && !(v.get("parameters") instanceof List<?> ps
                    && ps.stream().allMatch(p -> p instanceof Map<?, ?>))) {
                throw new IllegalArgumentException("plutus.json: " + title + ": parameters is not an array of objects");
            }
            handlers.add(new Handler(title, code, hash, Collections.unmodifiableMap(v)));
        }
        Object defs = json.getOrDefault("definitions", Map.of());
        if (!(defs instanceof Map<?, ?>)) throw new IllegalArgumentException("plutus.json: definitions is not an object");
        return new Blueprint(json, List.copyOf(handlers), Collections.unmodifiableMap((Map<String, Object>) defs));
    }

    private static String string(Map<String, Object> m, String key) {
        if (!(m.get(key) instanceof String s)) throw new IllegalArgumentException("plutus.json: a validator without " + key);
        return s;
    }

    /** Every handler entry, in file order. */
    public List<Handler> handlers() {
        return handlers;
    }

    /** The validators by name ({@code <module>.<validator>}), in file order. */
    public Map<String, Validator> validators() {
        var names = new LinkedHashMap<String, Boolean>();
        for (Handler h : handlers) names.put(validatorName(h.title()), true);
        var out = new LinkedHashMap<String, Validator>();
        for (String n : names.keySet()) out.put(n, validator(n));
        return out;
    }

    /**
     * The validator {@code name} ({@code <module>.<validator>}, such as {@code counter2.counter2}). Refuses when it is
     * absent, or when its handlers disagree on the hash, the code or the parameters.
     */
    public Validator validator(String name) {
        String hash = null, code = null;
        List<Object> params = null;
        var names = new ArrayList<String>();
        for (Handler h : handlers) {
            if (!validatorName(h.title()).equals(name)) continue;
            List<Object> ps = List.copyOf((List<?>) h.entry().getOrDefault("parameters", List.of()));
            if (hash == null) {
                hash = h.hash();
                code = h.compiledCode();
                params = ps;
            } else if (!hash.equals(h.hash()) || !code.equals(h.compiledCode()) || !params.equals(ps)) {
                throw new IllegalArgumentException("plutus.json: the handlers of " + name + " are not one script (" + h.title()
                        + " has hash " + h.hash() + ", another " + hash + ")");
            }
            // One handler per name (review C8 on #238): a second entry could hide the first one's schema from a check that
            // indexes handlers by name.
            if (names.contains(handlerName(h.title()))) {
                throw new IllegalArgumentException("plutus.json: the validator " + name + " has two handlers " + h.title());
            }
            names.add(handlerName(h.title()));
        }
        if (hash == null) throw new IllegalArgumentException("plutus.json: no validator " + name + " (validators: " + validatorNames() + ")");
        return new Validator(name, code, hash, List.copyOf(names), params);
    }

    private List<String> validatorNames() {
        return handlers.stream().map(h -> validatorName(h.title())).distinct().toList();
    }

    static String validatorName(String title) {
        int dot = title.lastIndexOf('.');
        return dot < 0 ? title : title.substring(0, dot);
    }

    static String handlerName(String title) {
        int dot = title.lastIndexOf('.');
        return dot < 0 ? "" : title.substring(dot + 1);
    }

    /** The type definitions ({@code definitions}), keyed as the blueprint keys them ({@code counter2/types/State}). */
    public Map<String, Object> definitions() {
        return definitions;
    }

    /** The project's version ({@code preamble.version}, from its {@code aiken.toml}); null if absent. */
    public String projectVersion() {
        if (json.get("preamble") instanceof Map<?, ?> pre && pre.get("version") instanceof String v) return v;
        return null;
    }

    /** The project's name ({@code preamble.title}, from its {@code aiken.toml}'s {@code name}); null if absent. */
    public String projectTitle() {
        if (json.get("preamble") instanceof Map<?, ?> pre && pre.get("title") instanceof String t) return t;
        return null;
    }

    /** The compiler that wrote it ({@code preamble.compiler.version}, such as {@code v1.1.23+8949565}); null if absent. */
    @SuppressWarnings("unchecked")
    public String compilerVersion() {
        if (json.get("preamble") instanceof Map<?, ?> pre && pre.get("compiler") instanceof Map<?, ?> c
                && c.get("version") instanceof String v) return v;
        return null;
    }

    /** The whole parsed file. */
    public Map<String, Object> json() {
        return json;
    }
}
