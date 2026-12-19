package org.julclang.state.processor.gen;

import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * The static wire check of the Aiken backend (ADR-0026 I1, D10): for the state and the two redeemers of a contract, the
 * types in Aiken's blueprint ({@code plutus.json}) and in the JOUST description agree on constructor indices, field order
 * and data types (titles and descriptions ignored). Both sides are reduced to one canonical form
 * ({@link #shape}); a difference is a JOUST bug (the generators disagree), reported with both forms.
 */
public final class AikenWireCheck {
    private AikenWireCheck() {}

    /**
     * Checks the validator {@code validator} ({@code <module>.<name>}) of {@code blueprint} against the description
     * {@code descriptionJson} (whose validators are titled {@code <Name>Validator.mint} and {@code .spend}): the mint
     * redeemer, and when the contract has a spend handler its redeemer and datum. Throws IllegalStateException.
     */
    @SuppressWarnings("unchecked")
    public static void check(Blueprint blueprint, String validator, String descriptionJson) {
        Map<String, Object> desc = Json.object(descriptionJson);
        Map<String, Object> descDefs = (Map<String, Object>) desc.getOrDefault("definitions", Map.of());
        Map<String, Object> bpDefs = blueprint.definitions();
        var descHandlers = new java.util.LinkedHashMap<String, Map<String, Object>>();
        for (Object o : (List<Object>) desc.get("validators")) {
            var v = (Map<String, Object>) o;
            String title = (String) v.get("title");
            descHandlers.put(title.substring(title.lastIndexOf('.') + 1), v);
        }
        var bpHandlers = new java.util.LinkedHashMap<String, Map<String, Object>>();
        for (Blueprint.Handler h : blueprint.handlers()) {
            if (h.title().startsWith(validator + ".")) bpHandlers.put(h.title().substring(validator.length() + 1), h.entry());
        }
        for (String handler : List.of("mint", "spend")) {
            var d = descHandlers.get(handler);
            var a = bpHandlers.get(handler);
            if (d == null && a == null) continue;
            if (d == null || a == null) {
                throw new IllegalStateException("JOUST internal error (ADR-0026 I1): the " + handler + " handler is "
                        + (d == null ? "in the Aiken blueprint but not in the description" : "in the description but not in the Aiken blueprint"));
            }
            compare(handler + " redeemer", schema(d, "redeemer"), descDefs, schema(a, "redeemer"), bpDefs);
            if (handler.equals("spend")) compare("spend datum (the state)", schema(d, "datum"), descDefs, schema(a, "datum"), bpDefs);
        }
    }

    /**
     * Checks the binding's {@code fields} against the blueprint (ADR-0026 I1, review C1): for each record and constructor
     * the binding names that the blueprint defines (in the contract's types module), the blueprint's field titles in order
     * are the binding's Aiken fields in order, so the field a generated check reads ({@code current.<field>}) sits at the
     * position of the Java component it stands for. {@code State} must be defined. Throws IllegalStateException.
     */
    @SuppressWarnings("unchecked")
    public static void checkFields(Blueprint blueprint, AikenBindingReader.Binding binding) {
        String prefix = binding.typesModule() + "/";
        var constructors = new java.util.LinkedHashMap<String, List<String>>();
        for (var e : blueprint.definitions().entrySet()) {
            if (!e.getKey().startsWith(prefix) || !(e.getValue() instanceof Map<?, ?> def)) continue;
            if (!(def.get("anyOf") instanceof List<?> alts)) continue;
            for (Object alt : alts) {
                if (!(alt instanceof Map<?, ?> a) || !"constructor".equals(a.get("dataType"))) continue;
                var titles = new ArrayList<String>();
                List<?> fs = a.get("fields") instanceof List<?> l ? l : List.of();
                for (Object f : fs) {
                    titles.add(f instanceof Map<?, ?> fm && fm.get("title") instanceof String t ? t : null);
                }
                List<String> before = constructors.put((String) a.get("title"), titles);
                if (before != null && !before.equals(titles)) {
                    throw new IllegalStateException("JOUST internal error (ADR-0026 I1): the blueprint defines two constructors "
                            + a.get("title") + " in " + binding.typesModule());
                }
            }
        }
        if (!constructors.containsKey("State")) {
            throw new IllegalStateException("JOUST internal error (ADR-0026 I1): the Aiken blueprint defines no " + prefix + "State");
        }
        for (var e : binding.fields().entrySet()) {
            List<String> titles = constructors.get(e.getKey());
            if (titles == null) continue;   // not part of the validator's wire types
            var want = e.getValue().stream().map(AikenBindingReader.Field::aiken).toList();
            if (!titles.equals(want)) {
                throw new IllegalStateException("JOUST internal error (ADR-0026 I1): the Aiken type " + e.getKey() + " of " + binding.contract()
                        + " has the fields " + titles + " in the blueprint, but the binding maps the Java components to " + want
                        + " in that order");
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Object schema(Map<String, Object> handler, String which) {
        Object w = handler.get(which);
        if (!(w instanceof Map<?, ?> m) || !m.containsKey("schema")) {
            throw new IllegalStateException("JOUST internal error (ADR-0026 I1): no " + which + " schema in " + handler.get("title"));
        }
        return ((Map<String, Object>) m).get("schema");
    }

    private static void compare(String what, Object desc, Map<String, Object> descDefs, Object aiken, Map<String, Object> aikenDefs) {
        String d = shape(desc, descDefs);
        String a = shape(unwrapOption(aiken, aikenDefs), aikenDefs);
        if (!d.equals(a)) {
            throw new IllegalStateException("JOUST internal error (ADR-0026 I1): the " + what + " differs on the wire between the"
                    + " description and the Aiken blueprint:\n  description: " + d + "\n  aiken:       " + a);
        }
    }

    /** A spend datum typed {@code Option<State>} (review F11): the blueprint may describe the option or its value. */
    @SuppressWarnings("unchecked")
    private static Object unwrapOption(Object schema, Map<String, Object> defs) {
        Map<String, Object> s = resolve(schema, defs);
        if (s.get("anyOf") instanceof List<?> alts && alts.size() == 2) {
            var some = (Map<String, Object>) alts.get(0);
            var none = (Map<String, Object>) alts.get(1);
            if ("Some".equals(some.get("title")) && "None".equals(none.get("title")) && some.get("fields") instanceof List<?> f
                    && f.size() == 1 && "Option".equals(s.get("title"))) {
                return f.get(0);
            }
        }
        return schema;
    }

    /**
     * The canonical wire form of a CIP-57 schema: {@code int}, {@code bytes}, {@code data}, {@code list<…>},
     * {@code map<…,…>}, and for constructors {@code {index(fields…)|…}} by index. A recursive reference is
     * {@code rec<depth>}.
     */
    public static String shape(Object schema, Map<String, Object> defs) {
        return shape(schema, defs, new ArrayList<>());
    }

    @SuppressWarnings("unchecked")
    private static String shape(Object schema, Map<String, Object> defs, List<String> stack) {
        if (!(schema instanceof Map<?, ?>)) return "data";
        var s = (Map<String, Object>) schema;
        if (s.get("$ref") instanceof String ref) {
            String key = key(ref);
            int at = stack.indexOf(key);
            if (at >= 0) return "rec" + at;
            Object def = defs.get(key);
            if (def == null) throw new IllegalStateException("JOUST internal error (ADR-0026 I1): no definition " + key);
            stack.add(key);
            String out = shape(def, defs, stack);
            stack.remove(stack.size() - 1);
            return out;
        }
        if (s.get("anyOf") instanceof List<?> alts) {
            var cs = new ArrayList<Map<String, Object>>();
            for (Object o : alts) cs.add((Map<String, Object>) o);
            cs.sort(Comparator.comparingInt(m -> ((Number) m.getOrDefault("index", 0)).intValue()));
            var parts = new ArrayList<String>();
            for (var cn : cs) parts.add(constructor(cn, defs, stack));
            return "{" + String.join("|", parts) + "}";
        }
        Object dt = s.get("dataType");
        if (dt == null) return "data";
        return switch ((String) dt) {
            case "integer" -> "int";
            case "bytes" -> "bytes";
            case "list" -> "list<" + shape(s.get("items"), defs, stack) + ">";
            case "map" -> "map<" + shape(s.get("keys"), defs, stack) + "," + shape(s.get("values"), defs, stack) + ">";
            case "constructor" -> "{" + constructor(s, defs, stack) + "}";
            default -> "?" + dt;
        };
    }

    @SuppressWarnings("unchecked")
    private static String constructor(Map<String, Object> c, Map<String, Object> defs, List<String> stack) {
        var fields = new ArrayList<String>();
        for (Object f : (List<Object>) c.getOrDefault("fields", List.of())) fields.add(shape(f, defs, stack));
        return ((Number) c.getOrDefault("index", 0)).intValue() + "(" + String.join(",", fields) + ")";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> resolve(Object schema, Map<String, Object> defs) {
        var s = (Map<String, Object>) schema;
        int guard = 0;
        while (s.get("$ref") instanceof String ref && guard++ < 64) {
            Object d = defs.get(key(ref));
            if (!(d instanceof Map<?, ?>)) break;
            s = (Map<String, Object>) d;
        }
        return s;
    }

    private static String key(String ref) {
        String k = ref.startsWith("#/definitions/") ? ref.substring("#/definitions/".length()) : ref;
        return k.replace("~1", "/").replace("~0", "~");
    }
}
