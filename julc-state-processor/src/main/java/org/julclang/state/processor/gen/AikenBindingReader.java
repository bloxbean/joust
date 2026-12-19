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
 *  "methods": [{"method", "kind", "function",
 *               "params": [{"java", "javaType", "aiken", "type"}, …],   (state "s__" first, "ctx" last)
 *               "hasCtx", "returns": {"kind": state|outcome|payouts|value, "javaType", "type"}}, …],
 *  "fields": {javaTypeText: {javaField: aikenField}}                  (optional; see {@link Binding#field})}
 * </pre>
 */
public final class AikenBindingReader {
    private AikenBindingReader() {}

    /** The binding schema this reader takes. */
    public static final String SCHEMA = "joust.aiken.binding/1";

    /** The Java parameter name a binding gives the state ({@code s__}) and the transaction facts ({@code ctx}). */
    public static final String STATE_PARAM = "s__";
    public static final String CTX_PARAM = "ctx";

    /** A parameter of a generated transition, by position. */
    public record Param(String java, String javaType, String aiken, String type) {}

    /** A transition's result: {@code state}, {@code outcome}, {@code payouts} or {@code value}. */
    public record Returns(String kind, String javaType, String type) {}

    /** A generated transition: the {@code .jsc} method, its kind, the Aiken function, its parameters, its result. */
    public record Method(String method, String kind, String function, List<Param> params, boolean hasCtx, Returns returns) {}

    /** An enum variant: its Java record, its Aiken type, constructor and tag. */
    public record Variant(String java, String type, String constructor, int tag) {}

    /** A binding file. */
    public record Binding(String contract, String source, String module, String typesModule, String transitionsModule,
                          Map<String, String> files, Map<String, String> types, List<Variant> variants, List<Method> methods,
                          Map<String, Map<String, String>> fields) {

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

        /**
         * The Aiken name of field {@code javaField} of the record {@code javaType} ({@code Counter2.State}): the binding's
         * {@code fields} entry when it has one, else the dsl's naming rule ({@link #aikenValue}).
         */
        public String field(String javaType, String javaField) {
            Map<String, String> fs = fields.get(javaType);
            if (fs != null && fs.containsKey(javaField)) return fs.get(javaField);
            return aikenValue(javaField);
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

    /** Parses a binding file; refuses another schema or a malformed one (IllegalArgumentException). */
    @SuppressWarnings("unchecked")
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
        var modules = (Map<String, Object>) need(m, "modules", Map.class);
        var files = new LinkedHashMap<String, String>();
        ((Map<String, Object>) need(m, "files", Map.class)).forEach((k, v) -> files.put(k, (String) v));
        var types = new LinkedHashMap<String, String>();
        ((Map<String, Object>) need(m, "types", Map.class)).forEach((k, v) -> types.put(k, (String) v));
        var variants = new ArrayList<Variant>();
        for (Object o : (List<Object>) m.getOrDefault("variants", List.of())) {
            var v = (Map<String, Object>) o;
            variants.add(new Variant(str(v, "java"), str(v, "type"), str(v, "constructor"), ((Number) need(v, "tag", Number.class)).intValue()));
        }
        var methods = new ArrayList<Method>();
        for (Object o : (List<Object>) need(m, "methods", List.class)) {
            var mm = (Map<String, Object>) o;
            var params = new ArrayList<Param>();
            for (Object p : (List<Object>) need(mm, "params", List.class)) {
                var pm = (Map<String, Object>) p;
                params.add(new Param(str(pm, "java"), str(pm, "javaType"), str(pm, "aiken"), str(pm, "type")));
            }
            var r = (Map<String, Object>) need(mm, "returns", Map.class);
            methods.add(new Method(str(mm, "method"), str(mm, "kind"), str(mm, "function"), List.copyOf(params),
                    Boolean.TRUE.equals(need(mm, "hasCtx", Boolean.class)), new Returns(str(r, "kind"), str(r, "javaType"), str(r, "type"))));
        }
        var fields = new LinkedHashMap<String, Map<String, String>>();
        ((Map<String, Object>) m.getOrDefault("fields", Map.of())).forEach((type, fs) -> {
            var f = new LinkedHashMap<String, String>();
            ((Map<String, Object>) fs).forEach((k, v) -> f.put(k, (String) v));
            fields.put(type, Collections.unmodifiableMap(f));
        });
        String module = str(m, "module");
        if (!MODULE.matcher(module).matches()) throw new IllegalArgumentException("not an Aiken module path: " + module);
        return new Binding(str(m, "contract"), str(m, "source"), module, str(modules, "types"), str(modules, "transitions"),
                Collections.unmodifiableMap(files), Collections.unmodifiableMap(types), List.copyOf(variants), List.copyOf(methods),
                Collections.unmodifiableMap(fields));
    }

    private static final Pattern MODULE = Pattern.compile("[a-z][a-z0-9_]*(/[a-z][a-z0-9_]*)*");

    private static Object need(Map<String, Object> m, String key, Class<?> type) {
        Object v = m.get(key);
        if (!type.isInstance(v)) throw new IllegalArgumentException("no " + key + " (" + type.getSimpleName() + ")");
        return v;
    }

    private static String str(Map<String, Object> m, String key) {
        return (String) need(m, key, String.class);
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

    // ------------------------------------------------------------------ the dsl's naming rule (AikenNames.value)

    /*
     * Mirror of julc-state-dsl's AikenNames.value, used only when a binding has no "fields" entry for a record: a plain
     * camelCase name in snake_case; anything else (a_b, a keyword, a module alias, a fixed name) u_<hex of its UTF-8>.
     * AikenBindingTest keeps the sets equal to the dsl's.
     */
    static final Set<String> KEYWORDS = Set.of("as", "and", "bench", "const", "else", "expect", "fail", "fn", "if", "is", "let",
            "once", "opaque", "or", "pub", "test", "todo", "trace", "type", "use", "validator", "via", "when");
    static final Set<String> MODULE_ALIASES = Set.of("builtin", "list", "jlist", "payout", "context", "bytes", "math", "crypto",
            "time", "debug", "instance", "checks", "types", "transitions", "option", "interval", "assets", "address", "transaction",
            "cbor", "dict", "pairs", "bytearray", "int", "string", "collection", "primitive", "aiken", "cardano", "joust", "certificate",
            "governance");
    static final Set<String> FIXED_VALUES = Set.of("always", "flip", "identity", "not", "fst", "snd", "state", "ctx", "self");
    private static final Pattern CAMEL = Pattern.compile("[a-z][a-z0-9]*([A-Z][a-z0-9]*)*");

    /** The Aiken value name the dsl gives a {@code .jsc} name. */
    static String aikenValue(String name) {
        String s = null;
        if (CAMEL.matcher(name).matches()) {
            var out = new StringBuilder();
            for (char ch : name.toCharArray()) {
                if (Character.isUpperCase(ch)) out.append('_').append(Character.toLowerCase(ch));
                else out.append(ch);
            }
            s = out.toString();
        }
        if (s == null || KEYWORDS.contains(s) || MODULE_ALIASES.contains(s) || FIXED_VALUES.contains(s)) {
            var out = new StringBuilder("u_");
            for (byte by : name.getBytes(StandardCharsets.UTF_8)) out.append(String.format("%02x", by & 0xff));
            return out.toString();
        }
        return s;
    }
}
