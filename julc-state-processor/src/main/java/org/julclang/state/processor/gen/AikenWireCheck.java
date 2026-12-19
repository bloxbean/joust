package org.julclang.state.processor.gen;

import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The static wire check of the Aiken backend (ADR-0026 I1, D10; reviews C1, C11, C12). From the three roots (the mint
 * redeemer, the spend redeemer, the state), it walks the JOUST description's schema (the Java types, as the off-chain
 * code encodes them) and Aiken's blueprint ({@code plutus.json}) <b>together</b>, through records, enums, {@code Option},
 * {@code Bool}, lists and maps, and at every node requires:
 * <ul>
 *   <li>the same kind (integer, bytes, list, map, constructors, data);</li>
 *   <li>for a contract record: the Aiken type the binding maps its Java type to, at the blueprint key of that type in the
 *       contract's types module; a complete {@code fields} entry; the same arity; and at every position the Java component
 *       (the description's field title), the binding's Aiken field and the blueprint's field title in agreement, the
 *       binding's declared field type equal to the blueprint's, and the two field schemas checked in turn;</li>
 *   <li>for a contract enum: for every variant, Java's permits order (the description's index) = the binding's tag = the
 *       blueprint's constructor index, with the binding's constructor name there, no tag missing, duplicated or out of
 *       range, and each variant's fields checked as a record's;</li>
 *   <li>for the validator's own types ({@code Lifecycle}, {@code Calls}) and the library types ({@code Ctx},
 *       {@code TxOutRef}, {@code Payout}): their fixed Java-to-Aiken names, field by field.</li>
 * </ul>
 * A missing or incomplete mapping in the binding is refused as JSC1405; a disagreement between the binding, the
 * description and the blueprint is a JOUST bug (IllegalStateException, "ADR-0026 I1"). Nothing is skipped.
 */
public final class AikenWireCheck {

    /** A field of a validator-owned constructor: its Java name, Aiken label and declared Aiken type. */
    public record OwnedField(String java, String aiken, String type) {}

    /** A constructor of a validator-owned type ({@code Lifecycle}, {@code Calls}): Java and Aiken names, fields in order. */
    public record OwnedCtor(String java, String aiken, List<OwnedField> fields) {}

    /** A binding problem (JSC1405). */
    static final String BINDING = "JSC1405";

    /** A library type: its blueprint key, constructor names, and fields (Java, Aiken). */
    private record Library(String key, String java, String aiken, List<OwnedField> fields) {}

    private static final Map<String, Library> LIBRARY = Map.of(
            "org.julclang.state.api.Ctx", new Library("joust/context/Ctx", "Ctx", "Ctx", List.of(
                    new OwnedField("caller", "caller", "ByteArray"), new OwnedField("received", "received", "Int"),
                    new OwnedField("balance", "balance", "Int"), new OwnedField("validFrom", "valid_from", "Int"),
                    new OwnedField("validTo", "valid_to", "Int"))),
            "org.julclang.ledger.TxOutRef", new Library("cardano/transaction/OutputReference", "TxOutRef", "OutputReference", List.of(
                    new OwnedField("txId", "transaction_id", null), new OwnedField("index", "output_index", "Int"))),
            "org.julclang.state.api.Payout", new Library("joust/payout/Payout", "Payout", "Payout", List.of(
                    new OwnedField("to", "to", "ByteArray"), new OwnedField("lovelace", "lovelace", "Int"))));

    private final AikenBindingReader.Binding binding;
    private final String validatorModule;
    private final Map<String, Object> descDefs;
    private final Map<String, Object> bpDefs;
    private final String javaPackage;
    private final Map<String, List<OwnedCtor>> owned = new LinkedHashMap<>();
    private final Set<String> visited = new HashSet<>();

    private AikenWireCheck(AikenBindingReader.Binding binding, String validatorModule, Map<String, Object> descDefs,
                           Map<String, Object> bpDefs) {
        this.binding = binding;
        this.validatorModule = validatorModule;
        this.descDefs = descDefs;
        this.bpDefs = bpDefs;
        String fqcn = binding.contract();
        this.javaPackage = fqcn.contains(".") ? fqcn.substring(0, fqcn.lastIndexOf('.') + 1) : "";
    }

    /**
     * Checks the validator {@code validator} ({@code <module>.<name>}) of {@code blueprint} against the description
     * {@code descriptionJson} (validators titled {@code <Name>Validator.mint} and {@code .spend}), the binding, and the
     * validator-owned constructors the generator declared ({@link AikenValidatorGenerator.Output}).
     */
    @SuppressWarnings("unchecked")
    public static void check(Blueprint blueprint, String validator, String descriptionJson, AikenBindingReader.Binding binding,
                             List<OwnedCtor> lifecycle, List<OwnedCtor> calls) {
        Map<String, Object> desc = Json.object(descriptionJson);
        var w = new AikenWireCheck(binding, validator.substring(0, validator.indexOf('.')),
                (Map<String, Object>) desc.getOrDefault("definitions", Map.of()), blueprint.definitions());
        w.owned.put("Lifecycle", lifecycle);
        w.owned.put("Calls", calls);
        var descHandlers = new LinkedHashMap<String, Map<String, Object>>();
        for (Object o : (List<Object>) desc.get("validators")) {
            var v = (Map<String, Object>) o;
            String title = (String) v.get("title");
            descHandlers.put(title.substring(title.lastIndexOf('.') + 1), v);
        }
        var bpHandlers = new LinkedHashMap<String, Map<String, Object>>();
        for (Blueprint.Handler h : blueprint.handlers()) {
            if (h.title().startsWith(validator + ".")) bpHandlers.put(h.title().substring(validator.length() + 1), h.entry());
        }
        for (String handler : List.of("mint", "spend")) {
            var d = descHandlers.get(handler);
            var a = bpHandlers.get(handler);
            if (d == null || a == null) {
                throw mismatch(handler, "is " + (d == null ? "not in the description" : "not in the Aiken blueprint"));
            }
            w.walk(handler + " redeemer", schema(d, "redeemer"), schema(a, "redeemer"));
            if (handler.equals("spend")) w.walk("state", schema(d, "datum"), w.unwrapOption(schema(a, "datum")));
        }
    }

    // ------------------------------------------------------------------ the walk

    private void walk(String path, Object d, Object a) {
        String dKey = refKey(d);
        String aKey = refKey(a);
        if (dKey != null && aKey != null && !visited.add(dKey + "|" + aKey)) return;
        Map<String, Object> ds = resolve(d, descDefs);
        Map<String, Object> as = resolve(a, bpDefs);
        String dk = kind(ds);
        String ak = kind(as);
        if (!dk.equals(ak)) throw mismatch(path, "is " + dk + " in the description but " + ak + " in the Aiken blueprint");
        switch (dk) {
            case "list" -> walk(path + "[]", ds.get("items"), as.get("items"));
            case "map" -> {
                walk(path + "{key}", ds.get("keys"), as.get("keys"));
                walk(path + "{value}", ds.get("values"), as.get("values"));
            }
            case "constructors" -> constructors(path, dKey, ds, aKey, as);
            default -> { }
        }
    }

    private void constructors(String path, String dKey, Map<String, Object> ds, String aKey, Map<String, Object> as) {
        List<Map<String, Object>> dc = ctors(path, ds, "description");
        List<Map<String, Object>> ac = ctors(path, as, "Aiken blueprint");
        if (dc.size() != ac.size()) {
            throw mismatch(path, "has " + dc.size() + " constructors in the description but " + ac.size() + " in the Aiken blueprint");
        }
        if (titles(dc).equals(List.of("False", "True"))) {
            requireTitles(path, ac, List.of("False", "True"));
            requireNullary(path, dc, ac);
            return;
        }
        if (titles(dc).equals(List.of("Some", "None"))) {
            requireTitles(path, ac, List.of("Some", "None"));
            if (fields(dc.get(0)).size() != 1 || fields(ac.get(0)).size() != 1 || !fields(dc.get(1)).isEmpty() || !fields(ac.get(1)).isEmpty()) {
                throw mismatch(path, "is an Option of another shape");
            }
            walk(path + "?", fields(dc.get(0)).get(0), fields(ac.get(0)).get(0));
            return;
        }
        if (dKey == null) throw mismatch(path, "is an anonymous sum type in the description");
        // The validator's own types.
        for (var e : owned.entrySet()) {
            if (dKey.equals(javaPackage + simpleContract() + "Validator." + e.getKey())) {
                requireKey(path, aKey, validatorModule + "/" + e.getKey());
                var cs = e.getValue();
                if (cs.size() != dc.size()) throw mismatch(path, "has " + dc.size() + " constructors, the generator declared " + cs.size());
                for (int i = 0; i < cs.size(); i++) {
                    record(path, dc.get(i), ac.get(i), cs.get(i).java(), cs.get(i).aiken(), cs.get(i).fields());
                }
                return;
            }
        }
        // The library types.
        Library lib = LIBRARY.get(dKey);
        if (lib != null) {
            requireKey(path, aKey, lib.key());
            if (dc.size() != 1) throw mismatch(path, "is the library type " + lib.java() + " with " + dc.size() + " constructors");
            record(path, dc.get(0), ac.get(0), lib.java(), lib.aiken(), lib.fields());
            return;
        }
        // The contract's records and enums.
        if (!dKey.startsWith(javaPackage + simpleContract() + ".")) {
            throw mismatch(path, "has the type " + dKey + ", which is neither the contract's, the validator's nor a library type");
        }
        String java = dKey.substring(javaPackage.length());
        String aikenType = binding.aikenType(java);
        if (aikenType == null) throw binding(path, "maps no Aiken type to " + java);
        requireKey(path, aKey, binding.typesModule() + "/" + aikenType);
        var variants = new ArrayList<AikenBindingReader.Variant>();
        for (var v : binding.variants()) if (v.type().equals(aikenType)) variants.add(v);
        if (variants.isEmpty()) {
            if (dc.size() != 1) throw binding(path, "has no variants for the enum " + java + " (" + aikenType + ")");
            record(path, dc.get(0), ac.get(0), simpleName(java), aikenType, recordFields(path, aikenType));
            return;
        }
        // An enum: permits order = tag = blueprint index, for every variant.
        if (variants.size() != dc.size()) {
            throw binding(path, "has " + variants.size() + " variants of " + aikenType + ", but " + java + " has " + dc.size());
        }
        var byTag = new LinkedHashMap<Integer, AikenBindingReader.Variant>();
        for (var v : variants) {
            if (v.tag() < 0 || v.tag() >= dc.size()) throw binding(path, "gives the variant " + v.java() + " the tag " + v.tag() + ", out of range");
            if (byTag.put(v.tag(), v) != null) throw binding(path, "gives two variants of " + aikenType + " the tag " + v.tag());
        }
        String owner = java.substring(0, java.indexOf('.') + 1);
        for (int i = 0; i < dc.size(); i++) {
            var v = byTag.get(i);
            String javaVariant = owner + title(dc.get(i));
            if (!v.java().equals(javaVariant)) {
                throw binding(path, "gives the tag " + i + " to " + v.java() + ", but Java's variant " + i + " of " + java + " is " + javaVariant);
            }
            record(path, dc.get(i), ac.get(i), title(dc.get(i)), v.constructor(), recordFields(path, v.constructor()));
        }
    }

    private List<OwnedField> recordFields(String path, String aikenCtor) {
        var fs = binding.fields().get(aikenCtor);
        if (fs == null) throw binding(path, "has no fields entry for " + aikenCtor);
        var out = new ArrayList<OwnedField>();
        for (var f : fs) out.add(new OwnedField(f.name(), f.aiken(), f.type()));
        return out;
    }

    /** One constructor: names, then every field by position (Java name, Aiken name, declared type, schema). */
    private void record(String path, Map<String, Object> d, Map<String, Object> a, String javaCtor, String aikenCtor, List<OwnedField> fs) {
        if (!title(d).equals(javaCtor)) throw mismatch(path, "has the Java constructor " + title(d) + " where " + javaCtor + " was expected");
        if (!title(a).equals(aikenCtor)) {
            throw mismatch(path, "has the Aiken constructor " + title(a) + " at index " + index(a) + " where the binding puts " + aikenCtor);
        }
        if (index(d) != index(a)) throw mismatch(path, aikenCtor + " has the index " + index(d) + " in Java but " + index(a) + " in Aiken");
        List<Object> df = fields(d);
        List<Object> af = fields(a);
        if (fs.size() != df.size()) {
            throw binding(path, "maps " + fs.size() + " fields of " + aikenCtor + ", but " + javaCtor + " has " + df.size());
        }
        if (af.size() != df.size()) throw mismatch(path, aikenCtor + " has " + af.size() + " fields in Aiken but " + df.size() + " in Java");
        var javaNames = new ArrayList<String>();
        var aikenNames = new ArrayList<String>();
        for (int j = 0; j < df.size(); j++) {
            javaNames.add(fieldTitle(df.get(j)));
            aikenNames.add(fieldTitle(af.get(j)));
        }
        for (int j = 0; j < df.size(); j++) {
            OwnedField f = fs.get(j);
            String here = path + "." + aikenCtor + "." + f.aiken();
            if (!f.java().equals(javaNames.get(j))) {
                throw binding(here, "maps the Java field " + f.java() + " at position " + j + " of " + javaCtor + ", whose fields are " + javaNames);
            }
            if (!f.aiken().equals(aikenNames.get(j))) {
                throw mismatch(here, "is wrong: " + aikenCtor + " has the fields " + aikenNames + " in the blueprint, but the binding maps"
                        + " the Java components " + javaNames + " to " + fs.stream().map(OwnedField::aiken).toList() + " in that order");
            }
            if (f.type() != null) {
                String declared = f.type().replaceAll("\\s+", "");
                String actual = render(af.get(j));
                if (!declared.equals(actual)) throw mismatch(here, "is declared " + declared + " in the binding but is " + actual + " in the blueprint");
            }
            walk(here, df.get(j), af.get(j));
        }
    }

    // ------------------------------------------------------------------ schema helpers

    private String simpleContract() {
        String fqcn = binding.contract();
        return fqcn.substring(fqcn.lastIndexOf('.') + 1);
    }

    private static String simpleName(String java) {
        return java.substring(java.lastIndexOf('.') + 1);
    }

    /** The Aiken type of a blueprint field: its definition key without module paths ({@code List<Share>}). */
    private String render(Object field) {
        String key = refKey(field);
        if (key != null) return key.replaceAll("[a-z][a-z0-9_]*(/[a-z][a-z0-9_]*)*/(?=[A-Z])", "");
        Map<String, Object> s = asMap(field);
        Object dt = s.get("dataType");
        if ("integer".equals(dt)) return "Int";
        if ("bytes".equals(dt)) return "ByteArray";
        if ("list".equals(dt)) return "List<" + render(s.get("items")) + ">";
        return "Data";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        if (!(o instanceof Map<?, ?> m)) throw mismatch("?", "a schema is not an object");
        return (Map<String, Object>) m;
    }

    private static String refKey(Object schema) {
        if (schema instanceof Map<?, ?> m && m.get("$ref") instanceof String ref) {
            String k = ref.startsWith("#/definitions/") ? ref.substring("#/definitions/".length()) : ref;
            return k.replace("~1", "/").replace("~0", "~");
        }
        return null;
    }

    private static Map<String, Object> resolve(Object schema, Map<String, Object> defs) {
        Map<String, Object> s = asMap(schema);
        int guard = 0;
        while (refKey(s) != null) {
            Object d = defs.get(refKey(s));
            if (d == null) throw mismatch("?", "no definition " + refKey(s));
            if (guard++ > 64) throw mismatch("?", "a reference cycle at " + refKey(s));
            s = asMap(d);
        }
        return s;
    }

    private static String kind(Map<String, Object> s) {
        if (s.get("anyOf") instanceof List<?>) return "constructors";
        Object dt = s.get("dataType");
        if (dt == null) return "data";
        return switch (dt.toString()) {
            case "integer" -> "integer";
            case "bytes" -> "bytes";
            case "list" -> "list";
            case "map" -> "map";
            case "constructor" -> "constructors";
            default -> "?" + dt;
        };
    }

    /** The constructors of a sum (or a lone constructor), by index; indices must be 0..n-1, each once. */
    private static List<Map<String, Object>> ctors(String path, Map<String, Object> s, String side) {
        var out = new ArrayList<Map<String, Object>>();
        if (s.get("anyOf") instanceof List<?> alts) {
            for (Object o : alts) out.add(asMap(o));
        } else {
            out.add(s);
        }
        out.sort(Comparator.comparingInt(AikenWireCheck::index));
        for (int i = 0; i < out.size(); i++) {
            if (index(out.get(i)) != i) throw mismatch(path, "has constructor indices " + out.stream().map(AikenWireCheck::index).toList()
                    + " in the " + side + ", not 0.." + (out.size() - 1));
        }
        return out;
    }

    private static int index(Map<String, Object> c) {
        return c.get("index") instanceof Number n ? n.intValue() : 0;
    }

    private static String title(Map<String, Object> c) {
        return c.get("title") instanceof String t ? t : "";
    }

    private static List<String> titles(List<Map<String, Object>> cs) {
        return cs.stream().map(AikenWireCheck::title).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<Object> fields(Map<String, Object> c) {
        return c.get("fields") instanceof List<?> l ? (List<Object>) l : List.of();
    }

    private static String fieldTitle(Object f) {
        return f instanceof Map<?, ?> m && m.get("title") instanceof String t ? t : "";
    }

    private static void requireTitles(String path, List<Map<String, Object>> cs, List<String> want) {
        if (!titles(cs).equals(want)) throw mismatch(path, "has the constructors " + titles(cs) + " in the Aiken blueprint, not " + want);
    }

    private static void requireNullary(String path, List<Map<String, Object>> dc, List<Map<String, Object>> ac) {
        for (int i = 0; i < dc.size(); i++) {
            if (!fields(dc.get(i)).isEmpty() || !fields(ac.get(i)).isEmpty()) throw mismatch(path, "is a Bool with fields");
        }
    }

    private static void requireKey(String path, String actual, String want) {
        if (!want.equals(actual)) throw mismatch(path, "is the Aiken type " + actual + " where " + want + " was expected");
    }

    /** A spend datum typed {@code Option<State>} (review F11): the blueprint describes the option or its value. */
    private Object unwrapOption(Object schema) {
        Map<String, Object> s = resolve(schema, bpDefs);
        if ("Option".equals(s.get("title")) && s.get("anyOf") instanceof List<?> alts && alts.size() == 2) {
            var some = asMap(alts.get(0));
            if ("Some".equals(some.get("title")) && fields(some).size() == 1) return fields(some).get(0);
        }
        return schema;
    }

    @SuppressWarnings("unchecked")
    private static Object schema(Map<String, Object> handler, String which) {
        Object w = handler.get(which);
        if (!(w instanceof Map<?, ?> m) || !m.containsKey("schema")) throw mismatch(which, "has no schema in " + handler.get("title"));
        return ((Map<String, Object>) m).get("schema");
    }

    private static IllegalStateException mismatch(String path, String what) {
        return new IllegalStateException("JOUST internal error (ADR-0026 I1): on the wire, " + path + " " + what);
    }

    private AikenException binding(String path, String what) {
        return new AikenException(BINDING, "the binding of " + binding.contract() + " (at " + path + ") " + what
                + "; regenerate it with generateJsc");
    }
}
