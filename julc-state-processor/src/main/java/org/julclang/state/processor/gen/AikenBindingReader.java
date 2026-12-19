package org.julclang.state.processor.gen;

import org.julclang.state.aiken.AikenResources;
import org.julclang.state.aiken.Json;
import org.julclang.state.processor.ir.ContractIR;
import org.julclang.state.processor.ir.ParamIR;
import org.julclang.state.processor.ir.TransitionIR;
import org.julclang.state.processor.ir.ViewIR;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads the binding file of a contract built with the Aiken backend (ADR-0026 D3a), {@code bindings/<fqcn>.aiken.json},
 * written by julc-state-dsl's {@code generateJsc} beside the Aiken modules it emits. {@link AikenValidatorGenerator} takes
 * the contract's <i>shape</i> from its State IR and every <i>Aiken type and function name</i> from here, so the processor
 * never parses Java type text.
 * <p>
 * Schema {@value #SCHEMA} (the dsl's {@code AikenBinding}; this reader is the processor's side of it):
 * <pre>
 * {"schema": "joust.aiken.binding/1", "contract": fqcn, "source": "X.jsc", "module": "org/…/x",
 *  "modules": {"types": "org/…/x/types", "transitions": "org/…/x/transitions"},
 *  "files": {"types.ak": sha256, "transitions.ak": sha256},
 *  "types": {javaTypeText: aikenTypeExpression, …},
 *  "variants": [{"java", "type", "constructor", "tag"}, …],
 *  "variants": [{"java", "type", "constructor", "tag"}, …],
 *  "fields": {aikenTypeOrConstructor: [{"name", "aiken", "type"}, …], …},   (declaration order = field index)
 *  "methods": [{"method", "kind", "function",
 *               "params": [{"java", "javaType", "aiken", "type"}, …],   (state "s__" first, "ctx" last)
 *               "hasCtx", "returns": {"kind": state|outcome|payouts|value, "javaType", "type"}}, …]}
 * </pre>
 * {@code fields} names, for {@code State}, each record and each enum variant, the {@code .jsc} (Java component) name, the
 * Aiken field and its type in declaration order. It is checked to be a bijection, against the Java record components by
 * position ({@link #verifyFields}) and, after the build, against the blueprint's field titles by position
 * ({@code AikenWireCheck}, walking both type graphs), so a remapped or swapped field is refused.
 */
public final class AikenBindingReader {
    private AikenBindingReader() {}

    /** The binding schema this reader takes. */
    public static final String SCHEMA = "joust.aiken.binding/1";

    /** The Java parameter name a binding gives the state ({@code s__}) and the transaction facts ({@code ctx}). */
    public static final String STATE_PARAM = "s__";
    public static final String CTX_PARAM = "ctx";

    /** The module files whose hashes a binding records. */
    public static final List<String> MODULE_FILES = List.of("types.ak", "transitions.ak");

    /** A parameter of a generated transition, by position. */
    public record Param(String java, String javaType, String aiken, String type) {}

    /** A transition's result: {@code state}, {@code outcome}, {@code payouts} or {@code value}. */
    public record Returns(String kind, String javaType, String type) {}

    /** A generated transition: the {@code .jsc} method, its kind, the Aiken function, its parameters, its result. */
    public record Method(String method, String kind, String function, List<Param> params, boolean hasCtx, Returns returns) {}

    /** An enum variant: its Java record, its Aiken type, constructor and tag. */
    public record Variant(String java, String type, String constructor, int tag) {}

    /** A field of a record or variant: its {@code .jsc}/Java name, its Aiken name and Aiken type. */
    public record Field(String name, String aiken, String type) {}

    /** A binding file. */
    public record Binding(String contract, String source, String module, String typesModule, String transitionsModule,
                          Map<String, String> files, Map<String, String> types, List<Variant> variants, List<Method> methods,
                          Map<String, List<Field>> fields) {

        /** The method {@code name}, or null. */
        public Method method(String name) {
            for (Method m : methods) if (m.method().equals(name)) return m;
            return null;
        }

        /** The project path of {@code types.ak} ({@code lib/<module>/types.ak}). */
        public String typesPath() {
            return "lib/" + typesModule + ".ak";
        }

        /** The project path of {@code transitions.ak}. */
        public String transitionsPath() {
            return "lib/" + transitionsModule + ".ak";
        }

        /** The validator's module and name: the module path's last segment ({@code counter2}). */
        public String validatorName() {
            return module.substring(module.lastIndexOf('/') + 1);
        }

        /** The Aiken type the binding gives the Java type text {@code javaType} ({@code Counter2.State}), or null. */
        public String aikenType(String javaType) {
            return types.get(javaType);
        }

        /**
         * The Aiken name of field {@code javaField} of the Aiken record or constructor {@code aikenType} ({@code State}), from
         * the binding's {@code fields}; a field it does not name is a JOUST bug (IllegalStateException).
         */
        public String field(String aikenType, String javaField) {
            List<Field> fs = fields.get(aikenType);
            if (fs != null) for (Field f : fs) if (f.name().equals(javaField)) return f.aiken();
            throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + contract + " names no field "
                    + javaField + " of " + aikenType);
        }
    }

    /** The resource path of the binding of {@code fqcn}, relative to the emitted directory. */
    public static String path(String fqcn) {
        return "bindings/" + fqcn + ".aiken.json";
    }

    /** The lower-case hex SHA-256 of a binding file's bytes (what the marker carries). */
    public static String sha256(byte[] bytes) {
        return AikenResources.sha256Hex(bytes);
    }

    /** Parses a binding file; refuses another schema or a malformed or mistyped one (IllegalArgumentException). */
    public static Binding parse(byte[] bytes) {
        Map<String, Object> m;
        try {
            m = Json.object(new String(bytes, StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not JSON: " + e.getMessage(), e);
        }
        if (!SCHEMA.equals(m.get("schema"))) {
            throw new IllegalArgumentException("schema " + m.get("schema") + ", not " + SCHEMA + " (rebuild with the same JOUST version)");
        }
        var modules = obj(m, "modules");
        var files = new LinkedHashMap<String, String>();
        obj(m, "files").forEach((k, v) -> files.put(k, string(v, "files." + k)));
        for (String f : MODULE_FILES) {
            String h = files.get(f);
            if (h == null || !SHA256.matcher(h).matches()) {
                throw new IllegalArgumentException("files has no SHA-256 of " + f + " (" + h + ")");
            }
        }
        if (files.size() != MODULE_FILES.size()) throw new IllegalArgumentException("files names " + files.keySet() + ", not " + MODULE_FILES);
        var types = new LinkedHashMap<String, String>();
        obj(m, "types").forEach((k, v) -> types.put(k, string(v, "types." + k)));
        var variants = new ArrayList<Variant>();
        for (Object o : list(m, "variants")) {
            var v = obj(o, "a variant");
            // Review C18: an explicit JSON integer, non-negative and within int, checked before any narrowing.
            Object tag = v.get("tag");
            if (!(tag instanceof java.math.BigInteger || tag instanceof Integer || tag instanceof Long)) {
                throw new IllegalArgumentException("variant tag " + tag + " is not an integer");
            }
            var t = new java.math.BigInteger(tag.toString());
            if (t.signum() < 0 || t.compareTo(java.math.BigInteger.valueOf(Integer.MAX_VALUE)) > 0) {
                throw new IllegalArgumentException("variant tag " + tag + " is not a natural number in range");
            }
            variants.add(new Variant(str(v, "java"), str(v, "type"), str(v, "constructor"), t.intValueExact()));
        }
        var methods = new ArrayList<Method>();
        for (Object o : list(m, "methods")) {
            var mm = obj(o, "a method");
            var params = new ArrayList<Param>();
            for (Object p : list(mm, "params")) {
                var pm = obj(p, "a parameter");
                params.add(new Param(str(pm, "java"), str(pm, "javaType"), str(pm, "aiken"), str(pm, "type")));
            }
            var r = obj(mm, "returns");
            Object hasCtx = mm.get("hasCtx");
            if (!(hasCtx instanceof Boolean hc)) throw new IllegalArgumentException("hasCtx of " + mm.get("method") + " is not a boolean");
            methods.add(new Method(str(mm, "method"), str(mm, "kind"), str(mm, "function"), List.copyOf(params), hc,
                    new Returns(str(r, "kind"), str(r, "javaType"), str(r, "type"))));
        }
        var fields = new LinkedHashMap<String, List<Field>>();
        obj(m, "fields").forEach((type, fs) -> {
            if (!UPNAME.matcher(type).matches()) throw new IllegalArgumentException("fields: " + type + " is not an Aiken type name");
            var f = new ArrayList<Field>();
            var aiken = new java.util.HashSet<String>();
            var names = new java.util.HashSet<String>();
            if (!(fs instanceof List<?> l)) throw new IllegalArgumentException("fields." + type + " is not a list");
            for (Object o : l) {
                var fm = obj(o, "a field of " + type);
                var field = new Field(str(fm, "name"), str(fm, "aiken"), str(fm, "type"));
                if (!LOWNAME.matcher(field.aiken()).matches()) {
                    throw new IllegalArgumentException("fields." + type + ": " + field.aiken() + " is not an Aiken field name");
                }
                // A bijection: no two Java fields share an Aiken field, and no Java field is named twice.
                if (!aiken.add(field.aiken())) throw new IllegalArgumentException("fields." + type + " maps two fields to " + field.aiken());
                if (!names.add(field.name())) throw new IllegalArgumentException("fields." + type + " names " + field.name() + " twice");
                f.add(field);
            }
            fields.put(type, List.copyOf(f));
        });
        if (!fields.containsKey("State")) throw new IllegalArgumentException("fields has no State");
        String module = str(m, "module");
        if (!MODULE.matcher(module).matches()) throw new IllegalArgumentException("not an Aiken module path: " + module);
        return new Binding(str(m, "contract"), str(m, "source"), module, str(modules, "types"), str(modules, "transitions"),
                Collections.unmodifiableMap(files), Collections.unmodifiableMap(types), List.copyOf(variants), List.copyOf(methods),
                Collections.unmodifiableMap(fields));
    }

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern UPNAME = Pattern.compile("[A-Z][A-Za-z0-9]*");
    private static final Pattern LOWNAME = Pattern.compile("[a-z][a-z0-9_]*");

    @SuppressWarnings("unchecked")
    private static Map<String, Object> obj(Object v, String what) {
        if (!(v instanceof Map<?, ?> mm)) throw new IllegalArgumentException(what + " is not an object");
        return (Map<String, Object>) mm;
    }

    private static Map<String, Object> obj(Map<String, Object> m, String key) {
        if (!m.containsKey(key)) throw new IllegalArgumentException("no " + key);
        return obj(m.get(key), key);
    }

    private static List<?> list(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof List<?> l)) throw new IllegalArgumentException("no " + key + " (a list)");
        return l;
    }

    private static String string(Object v, String what) {
        if (!(v instanceof String s)) throw new IllegalArgumentException(what + " is not a string");
        return s;
    }

    private static final Pattern MODULE = Pattern.compile("[a-z][a-z0-9_]*(/[a-z][a-z0-9_]*)*");

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (!(v instanceof String s)) throw new IllegalArgumentException("no " + key + " (a string)");
        return s;
    }

    /**
     * Checks the binding against the State IR (ADR-0026 D3a): the contract, and for every init, action, destroy and view
     * its kind, its parameters' names and order (the state first for a method that takes it, {@code ctx} last when it
     * has one), {@code hasCtx} and its result's kind. A mismatch is a JOUST bug (the dsl wrote both): IllegalStateException.
     */
    public static void verify(Binding b, ContractIR c) {
        String fqcn = c.packageName().isEmpty() ? c.name() : c.packageName() + "." + c.name();
        if (!b.contract().equals(fqcn)) fail(b, "names the contract " + b.contract() + ", not " + fqcn);
        if (!b.typesModule().equals(b.module() + "/types") || !b.transitionsModule().equals(b.module() + "/transitions")) {
            fail(b, "has modules " + b.typesModule() + " and " + b.transitionsModule() + " outside " + b.module());
        }
        var seen = new java.util.HashSet<String>();
        check(b, c.init(), "init", false, seen);
        for (TransitionIR t : c.actions()) check(b, t, "action", true, seen);
        for (TransitionIR t : c.destroys()) check(b, t, "destroy", true, seen);
        for (ViewIR v : c.views()) {
            Method m = b.method(v.method());
            if (m == null || !m.kind().equals("view")) fail(b, "has no view " + v.method());
            var names = new ArrayList<String>(List.of(STATE_PARAM));
            for (ParamIR p : v.params()) names.add(p.name());
            if (!javaNames(m).equals(names)) fail(b, "gives view " + v.method() + " the parameters " + javaNames(m) + ", not " + names);
            if (!m.returns().kind().equals("value")) fail(b, "gives view " + v.method() + " the result " + m.returns().kind());
            seen.add(v.method());
        }
        for (Method m : b.methods()) {
            if (!seen.contains(m.method())) fail(b, "has a method " + m.method() + " the contract does not have");
        }
    }

    /**
     * Checks the binding's {@code fields} against the Java records (review C1): {@code State} is the state record's Aiken
     * type, and each entry is the Java record it stands for ({@code State}: the state; a record: the type the binding maps
     * to it; a variant: its Java record), field by field in position. {@code components} answers a Java type text
     * ({@code Pledges.Share}) with its record components in order, or null. A mismatch is a JOUST bug (IllegalStateException).
     */
    public static void verifyFields(Binding b, ContractIR c, java.util.function.Function<String, List<String>> components) {
        if (!"State".equals(b.aikenType(c.stateType()))) fail(b, "maps the state " + c.stateType() + " to " + b.aikenType(c.stateType()));
        var state = c.stateComponents().stream().map(ParamIR::name).toList();
        for (var e : b.fields().entrySet()) {
            String key = e.getKey();
            String java;
            if (key.equals("State")) {
                java = c.stateType();
            } else {
                java = null;
                for (Variant v : b.variants()) if (v.constructor().equals(key)) java = v.java();
                if (java == null) for (var t : b.types().entrySet()) if (t.getValue().equals(key)) java = t.getKey();
                if (java == null) fail(b, "has fields for " + key + ", which no Java record maps to");
            }
            var names = e.getValue().stream().map(Field::name).toList();
            List<String> want = key.equals("State") ? state : components.apply(java);
            if (want == null) fail(b, "has fields for " + key + " (" + java + "), which is not a record of the contract");
            if (!names.equals(want)) fail(b, "gives " + key + " (" + java + ") the fields " + names + ", not " + want + " in that order");
        }
    }

    private static void check(Binding b, TransitionIR t, String kind, boolean takesState, Set<String> seen) {
        Method m = b.method(t.method());
        if (m == null) fail(b, "has no " + kind + " " + t.method());
        if (!m.kind().equals(kind)) fail(b, "gives " + t.method() + " the kind " + m.kind() + ", not " + kind);
        var names = new ArrayList<String>();
        if (takesState) names.add(STATE_PARAM);
        for (ParamIR p : t.params()) names.add(p.name());
        if (t.hasCtx()) names.add(CTX_PARAM);
        if (!javaNames(m).equals(names)) fail(b, "gives " + t.method() + " the parameters " + javaNames(m) + ", not " + names);
        if (m.hasCtx() != t.hasCtx()) fail(b, "gives " + t.method() + " hasCtx " + m.hasCtx() + ", not " + t.hasCtx());
        String returns = switch (t.returns()) {
            case STATE -> "state";
            case RESULT -> "outcome";
            case PAYOUTS -> "payouts";
            case SETTLE -> "settle";
        };
        if (!m.returns().kind().equals(returns)) fail(b, "gives " + t.method() + " the result " + m.returns().kind() + ", not " + returns);
        if (!seen.add(t.method())) fail(b, "names " + t.method() + " twice");
    }

    private static List<String> javaNames(Method m) {
        return m.params().stream().map(Param::java).toList();
    }

    private static void fail(Binding b, String what) {
        throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + b.contract() + " " + what
                + "; generateJsc wrote both the binding and the Java, so this is a bug, please report it");
    }
}
