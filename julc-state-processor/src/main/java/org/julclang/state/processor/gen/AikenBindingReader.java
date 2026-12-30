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
 * {"schema": "joust.aiken.binding/2", "contract": fqcn, "source": "X.jsc", "module": "org/…/x",
 *  "modules": {"types": "org/…/x/types", "transitions": "org/…/x/transitions"},
 *  "files": {"types.ak": sha256, "transitions.ak": sha256},
 *  "types": {javaTypeText: aikenTypeExpression, …},
 *  "typeModules": {aikenType: module, …},          (the Aiken types not in the contract's own types module)
 *  "variants": [{"java", "type", "constructor", "tag"}, …],
 *  "fields": {aikenTypeOrConstructor: [{"name", "aiken", "type"}, …], …},   (declaration order = field index)
 *  "params": null | {"java", "type"},              (the @Params record)
 *  "events": null | {"java", "type"},              (the event sum type)
 *  "results": {record: [{"name", "type"}, …], …},  (each result record's components, in order)
 *  "invariants": [{"name", "function", "params": [param, …]}, …],
 *  "foreign": [{"contract", "fqcn", "state"}, …],  (one per import contract)
 *  "libraries": [{"fqcn", "source", "sha256"}, …], (M4, optional: the .jsc libraries, dependency-first)
 *  "methods": [{"method", "kind", "function",
 *               "params": [{"java", "javaType", "aiken", "type", "role"[, "reads", "contract"]}, …],
 *               "hasCtx", "returns": {"kind": state|payouts|value|record, "javaType", "type"[, "record"]}}, …]}
 * </pre>
 * A parameter's {@code role} is {@code state} ({@code s__}), {@code params} ({@code params__}), {@code reads} (the read
 * state, with the params field it reads and the imported contract), {@code arg}, {@code ctx} or {@code funds}, in the
 * Java method's order: state, params, reads, args, ctx, funds (an init has no state).
 * {@code fields} names, for {@code State}, each record and each enum variant, the {@code .jsc} (Java component) name, the
 * Aiken field and its type in declaration order. It is checked to be a bijection, against the Java record components by
 * position ({@link #verifyFields}) and, after the build, against the blueprint's field titles by position
 * ({@code AikenWireCheck}, walking both type graphs), so a remapped or swapped field is refused.
 */
public final class AikenBindingReader {
    private AikenBindingReader() {}

    /** The binding schema this reader takes. */
    public static final String SCHEMA = "joust.aiken.binding/2";
    /** ADR-0026 M3: /2 plus purposes, owned objects, batched intents and keyed objects (the M3 interface note). */
    public static final String SCHEMA3 = "joust.aiken.binding/3";

    /** The Java parameter name a binding gives the state ({@code s__}) and the transaction facts ({@code ctx}). */
    public static final String STATE_PARAM = "s__";
    public static final String CTX_PARAM = "ctx";
    public static final String PARAMS_PARAM = "params__";
    public static final String FUNDS_PARAM = "funds";

    /** The roles of a transition's parameters, and the components a result record may have. */
    public static final Set<String> ROLES = Set.of("state", "params", "reads", "arg", "ctx", "funds",
            // M3 (/3): the purpose handlers' arguments (ADR-0010); an owned method's instance state (ADR-0003).
            "amount", "cert", "voter", "action", "vote", "proposal", "shared",
            // M3 (/3): a move's destination state (@Into) and an admit's arriving object (ADR-0012).
            "into", "arriving",
            // M3 (/3): a migrate's previous state (ADR-0011 D4), the spent seed's datum; carries reads and contract like a read.
            "prior");
    public static final Set<String> RESULT_COMPONENTS = Set.of("state", "payouts", "sends", "mint", "accepted", "deposits", "events");

    /** The module files whose hashes a binding records. */
    public static final List<String> MODULE_FILES = List.of("types.ak", "transitions.ak");

    /**
     * A parameter of a generated transition, by position: its role, and for a read state the params (or state) field it
     * reads and the imported contract (otherwise null).
     */
    public record Param(String java, String javaType, String aiken, String type, String role, String reads, String contract) {}

    /** A transition's result: {@code state}, {@code payouts}, {@code value} or {@code record} (then its record's name). */
    public record Returns(String kind, String javaType, String type, String record) {}

    /** A Java type and its Aiken type ({@code params}, {@code events}). */
    public record TypeRef(String java, String type) {}

    /** A component of a result record: its name ({@link #RESULT_COMPONENTS}) and Aiken type. */
    public record Component(String name, String type) {}

    /** An invariant: its {@code .jsc} name, its Aiken function, its parameters (the state, then the params if it reads them). */
    public record Invariant(String name, String function, List<Param> params, String owned) {}

    /** An imported contract: its name, its class, and the Aiken type of its state in this contract's types module. */
    public record Foreign(String contract, String fqcn, String state) {}

    /**
     * M4: a {@code .jsc} library the contract imports (transitively): its class, its file and the SHA-256 of the file as
     * written. Its types and fns are in the contract's own modules; the hash makes an edit of the library change the
     * binding, so the contract's mark, the build record and the manifest that names the contract's Java as written.
     */
    public record Library(String fqcn, String source, String sha256) {}

    /** A generated transition: the {@code .jsc} method, its kind, the Aiken function, its parameters, its result. */
    public record Method(String method, String kind, String function, List<Param> params, boolean hasCtx, Returns returns) {}

    /** An enum variant: its Java record, its Aiken type, constructor and tag. */
    public record Variant(String java, String type, String constructor, int tag) {}

    /** A field of a record or variant: its {@code .jsc}/Java name, its Aiken name and Aiken type. */
    public record Field(String name, String aiken, String type) {}

    /** A binding file. */
    public record Binding(String contract, String source, String module, String typesModule, String transitionsModule,
                          Map<String, String> files, Map<String, String> types, List<Variant> variants, List<Method> methods,
                          Map<String, List<Field>> fields, Map<String, String> typeModules, TypeRef params, TypeRef events,
                          Map<String, List<Component>> results, List<Invariant> invariants, List<Foreign> foreign,
                          List<TypeRef> owned, List<Library> libraries) {

        /** A binding without .jsc libraries (M1 to M3's shape). */
        public Binding(String contract, String source, String module, String typesModule, String transitionsModule,
                       Map<String, String> files, Map<String, String> types, List<Variant> variants, List<Method> methods,
                       Map<String, List<Field>> fields, Map<String, String> typeModules, TypeRef params, TypeRef events,
                       Map<String, List<Component>> results, List<Invariant> invariants, List<Foreign> foreign, List<TypeRef> owned) {
            this(contract, source, module, typesModule, transitionsModule, files, types, variants, methods, fields, typeModules, params,
                    events, results, invariants, foreign, owned, List.of());
        }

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

        /** The validator's name in its module: the module path's last segment ({@code counter2}). */
        public String validatorName() {
            return module.substring(module.lastIndexOf('/') + 1);
        }

        /**
         * The validator's module ({@code org/example/counter2/script}): below the contract's module path, beside its
         * {@code types} and {@code transitions}, so derived from the qualified name as they are. Two contracts of one name in
         * two packages have two validator modules (r28; before, {@code validators/<name>.ak} refused the second). Every
         * module of a contract is a child of its path, so no contract's module is another's. Not {@code validator}: Aiken
         * v1.1.23 fails, without a message, on a module of that name (a keyword).
         */
        public String validatorModule() {
            return module + "/script";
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
        // /2 (M1, M2) and /3 (M3) are both read; a /3 feature in a /2 binding is refused where the IR is compared (purposes
        // are /3 only).
        if (!SCHEMA.equals(m.get("schema")) && !SCHEMA3.equals(m.get("schema"))) {
            throw new IllegalArgumentException("schema " + m.get("schema") + ", not " + SCHEMA + " or " + SCHEMA3
                    + " (rebuild with the same JOUST version)");
        }
        boolean v3 = SCHEMA3.equals(m.get("schema"));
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
            var params = params(list(mm, "params"), "the parameters of " + mm.get("method"));
            var r = obj(mm, "returns");
            Object hasCtx = mm.get("hasCtx");
            if (!(hasCtx instanceof Boolean hc)) throw new IllegalArgumentException("hasCtx of " + mm.get("method") + " is not a boolean");
            String kind = str(r, "kind");
            if (!Set.of("state", "payouts", "value", "record").contains(kind) && !(v3 && Set.of("sends", "bool").contains(kind))) {
                throw new IllegalArgumentException("the result kind " + kind + " of " + mm.get("method"));
            }
            String record = kind.equals("record") ? str(r, "record") : null;
            if (!kind.equals("record") && r.containsKey("record")) {
                throw new IllegalArgumentException("a record named for the " + kind + " result of " + mm.get("method"));
            }
            methods.add(new Method(str(mm, "method"), str(mm, "kind"), str(mm, "function"), params, hc,
                    new Returns(kind, str(r, "javaType"), str(r, "type"), record)));
        }
        // One entry per method (review C3 on #238): a lookup by name must never pick one of two.
        var methodNames = new java.util.HashSet<String>();
        for (Method mm : methods) {
            if (!methodNames.add(mm.method())) throw new IllegalArgumentException("methods names " + mm.method() + " twice");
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
        var typeModules = new LinkedHashMap<String, String>();
        obj(m, "typeModules").forEach((k, v) -> {
            String mod = string(v, "typeModules." + k);
            if (!UPNAME.matcher(k).matches() || !MODULE.matcher(mod).matches()) {
                throw new IllegalArgumentException("typeModules: " + k + " -> " + mod + " is not an Aiken type and module");
            }
            typeModules.put(k, mod);
        });
        var results = new LinkedHashMap<String, List<Component>>();
        obj(m, "results").forEach((record, cs) -> {
            if (!UPNAME.matcher(record).matches()) throw new IllegalArgumentException("results: " + record + " is not an Aiken type name");
            if (!(cs instanceof List<?> l)) throw new IllegalArgumentException("results." + record + " is not a list");
            var out = new ArrayList<Component>();
            var names = new java.util.HashSet<String>();
            for (Object o : l) {
                var cm = obj(o, "a component of " + record);
                var comp = new Component(str(cm, "name"), str(cm, "type"));
                if (!RESULT_COMPONENTS.contains(comp.name())) throw new IllegalArgumentException("results." + record + ": " + comp.name());
                if (!names.add(comp.name())) throw new IllegalArgumentException("results." + record + " names " + comp.name() + " twice");
                out.add(comp);
            }
            if (out.isEmpty()) throw new IllegalArgumentException("results." + record + " is empty");
            results.put(record, List.copyOf(out));
        });
        for (Method mm : methods) {
            if (mm.returns().record() != null && !results.containsKey(mm.returns().record())) {
                throw new IllegalArgumentException("results has no " + mm.returns().record() + " (the result of " + mm.method() + ")");
            }
        }
        var invariants = new ArrayList<Invariant>();
        for (Object o : list(m, "invariants")) {
            var im = obj(o, "an invariant");
            var ps = params(list(im, "params"), "the parameters of invariant " + im.get("name"));
            var roles = ps.stream().map(Param::role).toList();
            if (!roles.equals(List.of("state")) && !roles.equals(List.of("state", "params"))) {
                throw new IllegalArgumentException("invariant " + im.get("name") + " takes " + roles + ", not [state] or [state, params]");
            }
            // /3: "owned" names the owned record's Aiken type of an owned invariant (null: the state's).
            Object ow = im.get("owned");
            if (ow != null && !(v3 && ow instanceof String)) throw new IllegalArgumentException("invariant " + im.get("name") + ": owned " + ow);
            invariants.add(new Invariant(str(im, "name"), str(im, "function"), ps, (String) ow));
        }
        var foreign = new ArrayList<Foreign>();
        var foreignNames = new java.util.HashSet<String>();
        for (Object o : list(m, "foreign")) {
            var fm = obj(o, "an imported contract");
            var f = new Foreign(str(fm, "contract"), str(fm, "fqcn"), str(fm, "state"));
            // Review C4 on #238: one declaration per imported contract, with its state's fields.
            if (!foreignNames.add(f.contract())) throw new IllegalArgumentException("foreign declares " + f.contract() + " twice");
            if (!fields.containsKey(f.state())) throw new IllegalArgumentException("fields has no " + f.state() + " (the state of " + f.contract() + ")");
            foreign.add(f);
        }
        // /3: the owned records (ADR-0003), in @Owned declaration order (the Holding tags); /2 has none.
        var owned = new ArrayList<TypeRef>();
        if (v3) {
            for (Object o : list(m, "owned")) {
                var om = obj(o, "an owned record");
                var t = new TypeRef(str(om, "java"), str(om, "type"));
                if (!fields.containsKey(t.type())) throw new IllegalArgumentException("fields has no " + t.type() + " (the owned record " + t.java() + ")");
                owned.add(t);
            }
        } else if (m.containsKey("owned")) {
            throw new IllegalArgumentException("owned records in a " + SCHEMA + " binding");
        }
        // M4: the .jsc libraries (absent: none), each once, with the SHA-256 of its file.
        var libraries = new ArrayList<Library>();
        if (m.containsKey("libraries")) {
            var seen = new java.util.HashSet<String>();
            for (Object o : list(m, "libraries")) {
                var lm = obj(o, "a .jsc library");
                var l = new Library(str(lm, "fqcn"), str(lm, "source"), str(lm, "sha256"));
                if (!l.sha256().matches("[0-9a-f]{64}")) throw new IllegalArgumentException("library " + l.fqcn() + ": sha256 " + l.sha256());
                if (!l.fqcn().matches("([A-Za-z_][A-Za-z0-9_]*\\.)*[A-Za-z_][A-Za-z0-9_]*")) throw new IllegalArgumentException("library " + l.fqcn());
                if (!seen.add(l.fqcn())) throw new IllegalArgumentException("libraries names " + l.fqcn() + " twice");
                libraries.add(l);
            }
        }
        return new Binding(str(m, "contract"), str(m, "source"), module, str(modules, "types"), str(modules, "transitions"),
                Collections.unmodifiableMap(files), Collections.unmodifiableMap(types), List.copyOf(variants), List.copyOf(methods),
                Collections.unmodifiableMap(fields), Collections.unmodifiableMap(typeModules), typeRef(m, "params"),
                typeRef(m, "events"), Collections.unmodifiableMap(results), List.copyOf(invariants), List.copyOf(foreign),
                List.copyOf(owned), List.copyOf(libraries));
    }

    private static List<Param> params(List<?> raw, String what) {
        var out = new ArrayList<Param>();
        for (Object p : raw) {
            var pm = obj(p, "a parameter in " + what);
            String role = str(pm, "role");
            if (!ROLES.contains(role)) throw new IllegalArgumentException(what + ": the role " + role);
            boolean reads = role.equals("reads") || role.equals("prior");
            if (reads != pm.containsKey("reads") || reads != pm.containsKey("contract")) {
                throw new IllegalArgumentException(what + ": reads and contract go with the roles reads and prior exactly (" + pm.get("java") + ")");
            }
            out.add(new Param(str(pm, "java"), str(pm, "javaType"), str(pm, "aiken"), str(pm, "type"), role,
                    reads ? str(pm, "reads") : null, reads ? str(pm, "contract") : null));
        }
        return List.copyOf(out);
    }

    private static TypeRef typeRef(Map<String, Object> m, String key) {
        if (!m.containsKey(key)) throw new IllegalArgumentException("no " + key + " (null or an object)");
        Object v = m.get(key);
        if (v == null) return null;
        var o = obj(v, key);
        return new TypeRef(str(o, "java"), str(o, "type"));
    }

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern UPNAME = Pattern.compile("[A-Z][A-Za-z0-9_]*");   // foreign types: <Contract>_<Name>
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
        if (c.hasParams() != (b.params() != null)
                || (b.params() != null && (!b.params().java().equals(c.paramsType()) || !b.params().type().equals(b.aikenType(c.paramsType()))))) {
            fail(b, "gives the params " + b.params() + ", not " + c.paramsType());
        }
        // The event sum type: the element of a method's events list (JulcList<X.Event>).
        String events = c.allTransitions().stream().map(TransitionIR::eventsType).filter(java.util.Objects::nonNull)
                .map(e -> e.startsWith("JulcList<") && e.endsWith(">") ? e.substring("JulcList<".length(), e.length() - 1) : e)
                .findFirst().orElse(null);
        if ((events == null) != (b.events() == null)
                || (events != null && (!b.events().java().equals(events) || !b.events().type().equals(b.aikenType(events))))) {
            fail(b, "gives the events " + b.events() + ", not " + events);
        }
        var invariants = c.invariants();
        if (invariants.size() != b.invariants().size()) fail(b, "has " + b.invariants().size() + " invariants, not " + invariants.size());
        for (int i = 0; i < invariants.size(); i++) {
            var inv = invariants.get(i);
            var bi = b.invariants().get(i);
            var want = inv.takesParams() ? List.of(STATE_PARAM, PARAMS_PARAM) : List.of(STATE_PARAM);
            if (!bi.name().equals(inv.method()) || !bi.params().stream().map(Param::java).toList().equals(want)) {
                fail(b, "gives invariant " + i + " as " + bi.name() + bi.params().stream().map(Param::java).toList() + ", not "
                        + inv.method() + want);
            }
            if (!symbols("invariant__", inv.method()).contains(bi.function())) {
                fail(b, "gives invariant " + inv.method() + " the function " + bi.function() + ", not " + symbols("invariant__", inv.method()));
            }
            if (inv.ownedType() == null) {
                if (bi.owned() != null) fail(b, "gives the invariant " + inv.method() + " of the state the owned record " + bi.owned());
                stateType(b, c, bi.params().get(0), "invariant " + inv.method());
            } else {
                if (!b.aikenType(inv.ownedType()).equals(bi.owned())) {
                    fail(b, "gives the invariant " + inv.method() + " of " + inv.ownedType() + " the owned record " + bi.owned());
                }
                argType(b, bi.params().get(0), inv.ownedType(), "invariant " + inv.method());
            }
            if (inv.takesParams()) paramsType(b, c, bi.params().get(1), "invariant " + inv.method());
        }
        // The owned records (ADR-0003): the IR's, in its order (which fixes the Holding tags), each mapped by the types map.
        if (b.owned().size() != c.owned().size()) fail(b, "has the owned records " + b.owned() + ", not " + c.owned().stream().map(o -> o.type()).toList());
        for (int i = 0; i < c.owned().size(); i++) {
            var o = c.owned().get(i);
            var bo = b.owned().get(i);
            if (!bo.java().equals(o.type()) || !bo.type().equals(b.aikenType(o.type())) || bo.type().equals("State")) {
                fail(b, "gives the owned record " + i + " as " + bo.java() + " -> " + bo.type() + ", not " + o.type() + " -> " + b.aikenType(o.type()));
            }
        }
        var seen = new java.util.HashSet<String>();
        check(b, c, c.init(), "init", false, seen);
        for (TransitionIR t : c.actions()) check(b, c, t, "action", true, seen);
        for (TransitionIR t : c.destroys()) check(b, c, t, "destroy", true, seen);
        for (TransitionIR t : c.ownedInits()) check(b, c, t, "ownedInit", false, seen);
        for (TransitionIR t : c.ownedActions()) check(b, c, t, "ownedAction", true, seen);
        for (TransitionIR t : c.ownedDestroys()) check(b, c, t, "ownedDestroy", true, seen);
        for (ContractIR.PurposeIR pr : c.purposes()) checkPurpose(b, c, pr, seen);
        if (c.migrate() != null) check(b, c, c.migrate(), "migrate", false, seen);
        for (ViewIR v : c.views()) {
            Method m = b.method(v.method());
            if (m == null || !m.kind().equals("view")) fail(b, "has no view " + v.method());
            var names = new ArrayList<String>(List.of(STATE_PARAM));
            var roles = new ArrayList<String>(List.of("state"));
            // A view that reads the params takes them after the state, as the .jsc lowering writes it (M2c five-way leg).
            if (v.takesParams()) {
                names.add(PARAMS_PARAM);
                roles.add("params");
            }
            for (ParamIR p : v.params()) {
                names.add(p.name());
                roles.add("arg");
            }
            if (!javaNames(m).equals(names) || !roles(m).equals(roles)) {
                fail(b, "gives view " + v.method() + " the parameters " + javaNames(m) + roles(m) + ", not " + names + roles);
            }
            if (m.hasCtx()) fail(b, "gives view " + v.method() + " a ctx");
            if (!m.returns().kind().equals("value")) fail(b, "gives view " + v.method() + " the result " + m.returns().kind());
            returnsType(b, m, v.returnType(), "view " + v.method());
            int a = 0;
            for (Param p : m.params()) {
                switch (p.role()) {
                    case "state" -> stateType(b, c, p, "view " + v.method());
                    case "params" -> paramsType(b, c, p, "view " + v.method());
                    default -> argType(b, p, v.params().get(a++).type(), "view " + v.method());
                }
            }
            function(b, m);
            seen.add(v.method());
        }
        for (Method m : b.methods()) {
            if (!seen.contains(m.method())) fail(b, "has a method " + m.method() + " the contract does not have");
        }
    }

    /**
     * A purpose handler (ADR-0010, ADR-0026 M3): its kind, function, roles and result. {@code withdraw}: params, amount,
     * the arguments, then ctx when it has one, returning sends; {@code certify}: params, cert; {@code vote}: params, voter,
     * action, vote; {@code propose}: params, proposal; each of the last three returning a Bool.
     */
    private static void checkPurpose(Binding b, ContractIR c, ContractIR.PurposeIR pr, Set<String> seen) {
        String kind = pr.kind().toLowerCase(java.util.Locale.ROOT);
        Method m = b.method(pr.method());
        if (m == null || !m.kind().equals(kind)) fail(b, "has no " + kind + " handler " + pr.method());
        var roles = new ArrayList<String>(List.of("params"));
        switch (kind) {
            case "withdraw" -> {
                roles.add("amount");
                for (int i = 0; i < pr.args().size(); i++) roles.add("arg");
                if (pr.hasCtx()) roles.add("ctx");
            }
            case "certify" -> roles.add("cert");
            case "vote" -> roles.addAll(List.of("voter", "action", "vote"));
            case "propose" -> roles.add("proposal");
            default -> fail(b, "has the purpose " + pr.kind() + ", which the Aiken backend does not know");
        }
        if (!roles(m).equals(roles)) fail(b, "gives the " + kind + " handler " + pr.method() + " the roles " + roles(m) + ", not " + roles);
        if (m.hasCtx() != pr.hasCtx()) fail(b, "gives " + pr.method() + " hasCtx " + m.hasCtx() + ", not " + pr.hasCtx());
        String returns = kind.equals("withdraw") ? "sends" : "bool";
        String type = kind.equals("withdraw") ? "List<Send>" : "Bool";
        if (!m.returns().kind().equals(returns) || !m.returns().type().equals(type)) {
            fail(b, "gives " + pr.method() + " the result " + m.returns().kind() + " " + m.returns().type() + ", not " + returns + " " + type);
        }
        int a = 0;
        for (Param p : m.params()) {
            switch (p.role()) {
                case "params" -> {
                    if (!p.java().equals(PARAMS_PARAM)) fail(b, "names the params of " + pr.method() + " " + p.java() + ", not " + PARAMS_PARAM);
                    paramsType(b, c, p, kind + " " + pr.method());
                }
                case "arg" -> {
                    ParamIR want = pr.args().get(a++);
                    if (!p.java().equals(want.name())) fail(b, "names an argument of " + pr.method() + " " + p.java() + ", not " + want.name());
                    argType(b, p, want.type(), kind + " " + pr.method());
                }
                case "ctx" -> fixedType(b, p, "Ctx", "Ctx", kind + " " + pr.method());
                case "amount" -> fixedType(b, p, "BigInteger", "Int", kind + " " + pr.method());
                case "cert" -> fixedType(b, p, "TxCert", "TxCert", kind + " " + pr.method());
                case "voter" -> fixedType(b, p, "Voter", "Voter", kind + " " + pr.method());
                case "action" -> fixedType(b, p, "GovernanceActionId", "GovernanceActionId", kind + " " + pr.method());
                case "vote" -> fixedType(b, p, "Vote", "Vote", kind + " " + pr.method());
                case "proposal" -> fixedType(b, p, "ProposalProcedure", "ProposalProcedure", kind + " " + pr.method());
                default -> fail(b, "gives " + pr.method() + " a parameter of role " + p.role());
            }
        }
        function(b, m);
        if (!seen.add(pr.method())) fail(b, "names " + pr.method() + " twice");
    }

    /**
     * A Java record component: its name, its type as ContractReader renders type text ({@code JulcList<byte[]>}) and the
     * Aiken type derived from javac's resolved type ({@code List<ByteArray>}; null: not derived).
     */
    public record JavaComponent(String name, String type, String aiken) {
        public JavaComponent(String name, String type) {
            this(name, type, null);
        }
    }

    /**
     * The JOUST and JuLC library classes a contract's types may name (review N3 on #238 r3), by fully qualified name: the
     * Aiken type each one is and the module that defines it (the dsl's {@code AikenEmitter.LIB_TYPES}). Only these are
     * library types; every other class a contract reaches is its own or an imported contract's, whatever its package.
     */
    public record LibraryType(String aiken, String module) {}

    public static final Map<String, LibraryType> LIBRARY_TYPES = libraryTypes();

    /**
     * The one library-type table (#243 C8/R7): julc-state-aiken's {@code LibraryTypes}, which the dsl writes from its emitter's
     * tables (AikenEmitter.LIB_TYPES and AikenGov.TYPES) and checks against them. The ledger types of the purposes include
     * JOUST's own certificate and proposal ({@code joust/ledger}, review F19 on #226 and C3 on #243).
     */
    private static Map<String, LibraryType> libraryTypes() {
        var out = new java.util.LinkedHashMap<String, LibraryType>();
        for (var t : org.julclang.state.aiken.LibraryTypes.all()) out.put(t.java(), new LibraryType(t.aiken(), t.module()));
        return java.util.Collections.unmodifiableMap(out);
    }

    /**
     * The Aiken name the dsl gives a type, enum or variant {@code simple} declared in the contract itself (AikenNames: its
     * own name; a decoded deposit {@code Deposit__M} is {@code Deposit_M}).
     */
    public static String ownTypeName(String simple, java.util.Set<String> generatedCtors) {
        if (simple.startsWith("Deposit__")) return "Deposit_" + simple.substring("Deposit__".length());
        // r27: a declared name the generated Aiken keeps for itself, or gives one of the contract's redeemer constructors,
        // is written with "__" (the dsl's AikenNames.own).
        return AIKEN_RESERVED_TYPES.contains(simple) || generatedCtors.contains(simple) ? simple + "__" : simple;
    }

    /**
     * The Aiken name the dsl gives a .jsc library's type, enum or variant {@code simple} (#262 C303, AikenNames.ownLibrary):
     * the same in every importer, a reserved name or one of the generated constructors' shape ({@code Call<V>},
     * {@code Init<V>}) written with {@code __}.
     */
    public static String ownLibraryTypeName(String simple) {
        return AIKEN_RESERVED_TYPES.contains(simple) || simple.matches("(Call|Init)[A-Z][A-Za-z0-9]*") ? simple + "__" : simple;
    }

    /**
     * The names AikenValidatorGenerator gives {@code c}'s redeemer constructors ({@code Call<Variant>} for an action or
     * destroy, owned or not, and the migrating init; {@code Init<Variant>} for an owned init), less those with an
     * underscore, which no declared name has. A declared type of one of these names is written with {@code __}
     * ({@link #ownTypeName}); the dsl derives the same set from its IR ({@code AikenNames.generatedCtors}).
     */
    public static java.util.Set<String> generatedCtors(org.julclang.state.processor.ir.ContractIR c) {
        var out = new java.util.TreeSet<String>();
        var all = new ArrayList<>(c.allTransitions());
        if (c.migrate() != null) all.add(c.migrate());
        for (var t : all) {
            String ctor = switch (t.kind()) {
                case INIT -> null;
                case OWNED_INIT -> "Init" + t.variant();
                default -> "Call" + t.variant();
            };
            if (ctor != null && ctor.indexOf('_') < 0) out.add(ctor);
        }
        return java.util.Set.copyOf(out);
    }

    /**
     * The type and constructor names the generated Aiken keeps for itself, which the dsl writes with {@code __} when a
     * contract or library declares one: those no types module may declare ({@link AikenDeclarations#RESERVED}). The dsl's
     * {@code AikenNames.RESERVED_TYPES}, exactly (AikenReservedTypesTest). The generated result records ({@code Received}, …)
     * keep their names: a declared type cannot share one with them (the Java lowering's records of those names would clash).
     */
    public static final java.util.Set<String> AIKEN_RESERVED_TYPES = AikenDeclarations.RESERVED;

    /** The Aiken name the dsl gives a type, enum or variant {@code simple} of the imported contract {@code contract} ({@code Src_Inner}). */
    public static String foreignTypeName(String contract, String simple) {
        return contract + "_" + simple;
    }

    /**
     * {@link #verifyFields(Binding, ContractIR, java.util.function.Function)} by names only: for tests whose records are not
     * compiled (the processor always passes the types).
     */
    public static void verifyFieldNames(Binding b, ContractIR c, java.util.function.Function<String, List<String>> names) {
        verifyFields(b, c, java -> {
            List<String> ns = names.apply(java);
            return ns == null ? null : ns.stream().map(n -> new JavaComponent(n, null)).toList();
        });
    }

    /**
     * Checks the binding's {@code fields} against the Java records (review C1): {@code State} is the state record's Aiken
     * type, and each entry is the Java record it stands for ({@code State}: the state; a record: the type the binding maps
     * to it; a variant: its Java record), field by field in position, each field's Aiken type the one the binding's types
     * map gives the component's Java type (review C5 on #238). The same for each result record's components.
     * {@code components} answers a Java type text ({@code Pledges.Share}) with its record components in order, or null
     * (a component's type null: not compared). A mismatch is a JOUST bug (IllegalStateException).
     */
    /**
     * The binding's {@code fields} are what {@code types.ak} declares (review V2 on #238): each record or constructor with its
     * fields' Aiken names and types, in the declared order. The wire check compares the blueprint with the Java types, but
     * a read state is decoded from a reference input and is in no blueprint.
     */
    public static void verifyDeclarations(Binding b, String typesAk) {
        Map<String, List<AikenDeclarations.Decl>> declared;
        try {
            declared = AikenDeclarations.parse(typesAk);
        } catch (IllegalArgumentException e) {
            fail(b, "has a types module that cannot be read: " + e.getMessage());
            return;
        }
        for (var e : b.fields().entrySet()) {
            var d = declared.get(e.getKey());
            if (d == null) fail(b, "has fields for " + e.getKey() + ", which its types module does not declare");
            var want = e.getValue().stream().map(f -> new AikenDeclarations.Decl(f.aiken(), f.type().replaceAll("\\s+", ""))).toList();
            if (!want.equals(d)) fail(b, "gives " + e.getKey() + " the fields " + want + ", but its types module declares " + d);
        }
    }

    /**
     * A Java record or sealed interface the contract's methods reach (their parameters and results, through record
     * components, type arguments and permitted records): its type text as ContractReader renders it, its fully qualified
     * name, and its components (a record) or the texts of its permitted records in order (a sealed interface).
     */
    public record JavaType(String text, String fqcn, String aiken, List<JavaComponent> components, List<String> permits) {
        public boolean sealed() {
            return permits != null;
        }
    }

    /**
     * What the contract reaches, as javac resolved it: its records and sealed interfaces, and every type text met on the way
     * (containers and library types included) with the Aiken type derived from javac's type.
     */
    public record Reached(List<JavaType> types, Map<String, String> texts) {}

    /**
     * The structure of the types module, checked from the Java side (review F1-F5 on #238 r2, N1-N3 on r3): every record and
     * sealed interface the contract reaches ({@code reached}, the State IR's state among them) is declared, and declared as
     * the Java has it. Every Aiken name is derived from javac's types by the dsl's rules, never taken from the binding: a
     * type, enum or variant of the contract keeps its name, an imported contract's is {@code C_T}, a container is the
     * container of its argument's type, a library type is the one {@link #LIBRARY_TYPES} names for its class; the binding's
     * types map, variants and {@code fields} must say the same. A record: a record type of its derived name, or (a
     * permitted record) its enum's constructor of its derived name at its tag. A sealed interface: an enum whose
     * constructors are its permitted records', in permitted order, each variant's tag its position. Each field: the Aiken
     * name the dsl derives from the Java name (snake case, or {@code u_<hex>}), in the Java order, of the Aiken type derived
     * from the component's type; the binding's {@code fields} entry says the same. Classes are told apart by fully qualified
     * name: two that render to the same text are refused, since the binding names types by their text. Nothing the Java
     * reaches may be missing.
     */
    public static void verifyStructure(Binding b, ContractIR c, Reached r, String typesAk) {
        List<JavaType> reached = r.types();
        // A type the types module declares for the binding (a fields or results entry, an enum of variants) is never taken from
        // another module (review V6 on #238 r2): the declaration check reads only types.ak, the validator's imports would not.
        if (b.typeModules() != null) {
            var own = new java.util.HashSet<String>(b.fields().keySet());
            own.addAll(b.results().keySet());
            for (Variant v : b.variants()) own.add(v.type());
            var library = new LinkedHashMap<String, String>();
            for (LibraryType l : LIBRARY_TYPES.values()) library.put(l.aiken(), l.module());
            for (var e : b.typeModules().entrySet()) {
                if (own.contains(e.getKey()) && !e.getValue().equals(b.typesModule())) {
                    fail(b, "places " + e.getKey() + " in " + e.getValue() + ", but its types module declares it");
                }
                // Only the library types are placed in other modules, each in its own (review N3 on #238 r3).
                if (!e.getValue().equals(library.get(e.getKey()))) {
                    fail(b, "places " + e.getKey() + " in " + e.getValue() + ", but " + (library.containsKey(e.getKey())
                            ? "the library type " + e.getKey() + " is in " + library.get(e.getKey()) : e.getKey() + " is no library type"));
                }
            }
        }
        Map<String, AikenDeclarations.TypeDecl> declared;
        try {
            declared = AikenDeclarations.types(typesAk);
        } catch (IllegalArgumentException e) {
            fail(b, "has a types module that cannot be read: " + e.getMessage());
            return;
        }
        var byText = new LinkedHashMap<String, JavaType>();
        for (JavaType t : reached) {
            JavaType other = byText.putIfAbsent(t.text(), t);
            if (other != null && !other.fqcn().equals(t.fqcn())) {
                fail(b, "names two classes " + other.fqcn() + " and " + t.fqcn() + " by the one text " + t.text());
            }
        }
        JavaType state = byText.get(c.stateType());
        if (state == null || state.sealed()) fail(b, "reaches no state record " + c.stateType());
        var irNames = c.stateComponents().stream().map(ParamIR::name).toList();
        var javaNames = state.components().stream().map(JavaComponent::name).toList();
        if (!irNames.equals(javaNames)) fail(b, "has the state " + c.stateType() + " with the fields " + javaNames + ", not the IR's " + irNames);
        // The sealed interfaces first: each permitted record's constructor and tag.
        var ctorOf = new LinkedHashMap<String, AikenDeclarations.Ctor>();
        // The Aiken names are derived from javac's types by the dsl's rules (review N1, N2 on #238 r3), never taken from the
        // binding's aliases; the binding must agree with them.
        for (JavaType t : byText.values()) {
            if (t.sealed()) continue;
            boolean variant = false;
            for (JavaType s : byText.values()) if (s.sealed() && s.permits().contains(t.text())) variant = true;
            if (!variant) sameType(b, t.text(), t.aiken(), true);
        }
        for (JavaType t : byText.values()) {
            if (!t.sealed()) continue;
            String aiken = t.aiken();
            sameType(b, t.text(), aiken, true);
            var d = declared.get(aiken);
            if (d == null || d.record()) fail(b, "maps " + t.text() + " to " + aiken + ", which its types module does not declare as an enum");
            var want = new ArrayList<String>();
            for (int k = 0; k < t.permits().size(); k++) {
                String permit = t.permits().get(k);
                JavaType pt = byText.get(permit);
                if (pt == null || pt.sealed()) fail(b, "reaches no record " + permit + " that " + t.text() + " permits");
                String ctor = pt.aiken();
                Variant v = null;
                for (Variant x : b.variants()) if (x.java().equals(permit)) v = x;
                if (v == null || !v.type().equals(aiken) || !v.constructor().equals(ctor) || v.tag() != k) {
                    fail(b, "gives the variant " + permit + " of " + t.text() + " " + (v == null ? "no constructor" : v.type() + "." + v.constructor()
                            + " at tag " + v.tag()) + ", not " + aiken + "." + ctor + " at tag " + k);
                }
                want.add(ctor);
            }
            var got = d.ctors().stream().map(AikenDeclarations.Ctor::name).toList();
            if (!got.equals(want)) fail(b, "has the enum " + aiken + " with the constructors " + got + ", but " + t.text() + " permits " + want);
            for (int k = 0; k < want.size(); k++) ctorOf.put(t.permits().get(k), d.ctors().get(k));
        }
        for (JavaType t : byText.values()) {
            if (t.sealed()) continue;
            AikenDeclarations.Ctor ctor = ctorOf.get(t.text());
            if (ctor == null) {
                String aiken = t.aiken();
                var d = declared.get(aiken);
                if (d == null || !d.record()) fail(b, "maps " + t.text() + " to " + aiken + ", which its types module does not declare as a record");
                ctor = d.ctors().get(0);
            }
            var fs = ctor.fields();
            if (fs.size() != t.components().size()) {
                fail(b, "has " + ctor.name() + " declared with " + fs + ", but " + t.text() + " has " + t.components().size() + " fields");
            }
            var entry = new ArrayList<Field>();
            for (int i = 0; i < fs.size(); i++) {
                JavaComponent jc = t.components().get(i);
                var decl = fs.get(i);
                if (!symbols("", jc.name()).contains(decl.name())) {
                    fail(b, "has " + ctor.name() + " declare " + decl + " where " + t.text() + " has " + jc.name() + " (one of "
                            + symbols("", jc.name()) + ")");
                }
                // The component's Aiken type from javac's resolved type, containers and their arguments included (review N2).
                String at = jc.aiken();
                if (at == null || !at.replaceAll("\\s+", "").equals(decl.type())) {
                    fail(b, "has " + ctor.name() + " declare " + decl + " where " + t.text() + "." + jc.name() + " is " + jc.type() + " -> " + at);
                }
                entry.add(new Field(jc.name(), decl.name(), decl.type()));
            }
            // A result record is described by its results entry (component names and Aiken types), any other by its fields entry.
            var result = ctorOf.containsKey(t.text()) ? null : b.results().get(ctor.name());
            if (result != null) {
                var want = entry.stream().map(f -> new Component(f.name(), f.type())).toList();
                var normal = result.stream().map(x -> new Component(x.name(), x.type().replaceAll("\\s+", ""))).toList();
                if (!want.equals(normal)) fail(b, "gives the result " + ctor.name() + " (" + t.text() + ") the components " + result + ", not " + want);
                if (!b.fields().containsKey(ctor.name())) continue;   // its fields entry, when written, says the same
            }
            var given = b.fields().get(ctor.name());
            var normal = given == null ? null : given.stream().map(f -> new Field(f.name(), f.aiken(), f.type().replaceAll("\\s+", ""))).toList();
            if (!entry.equals(normal)) fail(b, "gives " + ctor.name() + " (" + t.text() + ") the fields " + given + ", not " + entry);
        }
        // Every type text the contract reaches that the binding maps (parameters, results, components, containers): the Aiken
        // type derived from javac's (review N2 on #238 r3), so no composite mapping redirects a read.
        for (var e : r.texts().entrySet()) sameType(b, e.getKey(), e.getValue(), false);
    }

    /**
     * The types module as a whole (review R1 on #238 r4): only {@code use} lines of the library types' modules (each with
     * names that module offers, {@link #LIBRARY_TYPES}) and record or enum declarations, none of them an alias or a name
     * the generated Aiken takes from the prelude, the stdlib or the support library ({@link AikenDeclarations#RESERVED}).
     * A shadowed {@code List} would otherwise redirect a derived {@code List<Feed_Inner>}.
     */
    public static void verifyModule(Binding b, String typesAk) {
        var uses = new LinkedHashMap<String, Set<String>>();
        for (LibraryType l : LIBRARY_TYPES.values()) uses.computeIfAbsent(l.module(), k -> new java.util.TreeSet<>()).add(l.aiken());
        try {
            AikenDeclarations.verifyModule(typesAk, uses);
        } catch (IllegalArgumentException e) {
            fail(b, "has a types module the dsl does not write: " + e.getMessage());
        }
    }

    /**
     * The binding maps the Java type text {@code java} to {@code derived}, the Aiken type javac's type gives ({@code required}:
     * it must map it; otherwise only when it does).
     */
    private static void sameType(Binding b, String java, String derived, boolean required) {
        String given = b.aikenType(java);
        if (given == null && required) fail(b, "maps no Aiken type for " + java + ", which the contract uses (" + derived + ")");
        if (given != null && !given.replaceAll("\\s+", "").equals(derived.replaceAll("\\s+", ""))) {
            fail(b, "maps " + java + " to " + given + ", but javac's type gives " + derived);
        }
    }

    public static void verifyFields(Binding b, ContractIR c, java.util.function.Function<String, List<JavaComponent>> components) {
        if (!"State".equals(b.aikenType(c.stateType()))) fail(b, "maps the state " + c.stateType() + " to " + b.aikenType(c.stateType()));
        var state = c.stateComponents().stream().map(p -> new JavaComponent(p.name(), p.type())).toList();
        for (var e : b.fields().entrySet()) {
            String key = e.getKey();
            String java;
            if (key.equals("State")) {
                java = c.stateType();
            } else {
                java = null;
                for (Variant v : b.variants()) if (v.constructor().equals(key)) java = v.java();
                if (java == null) {
                    // #262 C301: exactly one Java record maps to the Aiken type; two would make the reverse mapping ambiguous.
                    var javas = new ArrayList<String>();
                    for (var t : b.types().entrySet()) if (t.getValue().equals(key)) javas.add(t.getKey());
                    if (javas.size() > 1) fail(b, "maps both " + String.join(" and ", javas) + " to " + key + ", so the fields of " + key
                            + " name no single Java record");
                    if (!javas.isEmpty()) java = javas.get(0);
                }
                if (java == null) fail(b, "has fields for " + key + ", which no Java record maps to");
            }
            var names = e.getValue().stream().map(Field::name).toList();
            List<JavaComponent> want = key.equals("State") ? state : components.apply(java);
            if (want == null) fail(b, "has fields for " + key + " (" + java + "), which is not a record of the contract");
            var wantNames = want.stream().map(JavaComponent::name).toList();
            if (!names.equals(wantNames)) fail(b, "gives " + key + " (" + java + ") the fields " + names + ", not " + wantNames + " in that order");
            for (int i = 0; i < want.size(); i++) {
                String jt = want.get(i).type();
                String at = e.getValue().get(i).type();
                if (jt != null && !at.equals(b.aikenType(jt))) {
                    fail(b, "gives the field " + names.get(i) + " of " + key + " (" + java + ") the type " + at + ", not " + b.aikenType(jt)
                            + " (" + jt + ")");
                }
            }
        }
        // Each result record's components, in the Java record's order, with their types.
        for (var e : b.results().entrySet()) {
            String java = null;
            for (var t : b.types().entrySet()) if (t.getValue().equals(e.getKey())) java = t.getKey();
            if (java == null) fail(b, "has results for " + e.getKey() + ", which no Java record maps to");
            var names = e.getValue().stream().map(Component::name).toList();
            List<JavaComponent> want = components.apply(java);
            if (want == null) fail(b, "has results for " + e.getKey() + " (" + java + "), which is not a record of the contract");
            var wantNames = want.stream().map(JavaComponent::name).toList();
            if (!names.equals(wantNames)) fail(b, "gives the result " + e.getKey() + " (" + java + ") the components " + names + ", not " + wantNames);
            for (int i = 0; i < want.size(); i++) {
                String jt = want.get(i).type();
                String at = e.getValue().get(i).type();
                if (jt != null && !at.equals(b.aikenType(jt))) {
                    fail(b, "gives the component " + names.get(i) + " of the result " + e.getKey() + " the type " + at + ", not "
                            + b.aikenType(jt) + " (" + jt + ")");
                }
            }
        }
    }

    private static void check(Binding b, ContractIR c, TransitionIR t, String kind, boolean takesState, Set<String> seen) {
        Method m = b.method(t.method());
        if (m == null) fail(b, "has no " + kind + " " + t.method());
        if (!m.kind().equals(kind)) fail(b, "gives " + t.method() + " the kind " + m.kind() + ", not " + kind);
        // The Java method's order: state, shared (an owned method's @Shared instance state), params, reads, args, ctx, funds.
        var names = new ArrayList<String>();
        var roles = new ArrayList<String>();
        if (takesState) {
            names.add(STATE_PARAM);
            roles.add("state");
        }
        if (t.shared()) {
            // Its Java name is the declared one, which the IR does not keep: the binding's, at this position.
            int at = names.size();
            names.add(at < m.params().size() ? m.params().get(at).java() : "?");
            roles.add("shared");
        }
        if (t.moves()) {
            names.add(t.into());
            roles.add("into");
        }
        if (t.takesParams()) {
            names.add(PARAMS_PARAM);
            roles.add("params");
        }
        // A migrate's read is its previous state (role prior, ADR-0011 D4): params, prior, args, ctx.
        String readRole = t.kind() == TransitionIR.Kind.MIGRATE ? "prior" : "reads";
        for (var rd : t.reads()) {
            names.add(rd.name());
            roles.add(readRole);
        }
        for (ParamIR p : t.params()) {
            names.add(p.name());
            roles.add("arg");
            // An @Admits action's arriving object comes right after its first argument, the object id (ADR-0012 r4).
            if (t.arriving() != null && names.size() > 0 && p == t.params().get(0)) {
                names.add(t.arriving());
                roles.add("arriving");
            }
        }
        if (t.hasCtx()) {
            names.add(CTX_PARAM);
            roles.add("ctx");
        }
        if (t.hasFunds()) {
            names.add(FUNDS_PARAM);
            roles.add("funds");
        }
        if (!javaNames(m).equals(names) || !roles(m).equals(roles)) {
            fail(b, "gives " + t.method() + " the parameters " + javaNames(m) + roles(m) + ", not " + names + roles);
        }
        int r = 0;
        for (Param p : m.params()) {
            if (!p.role().equals(readRole)) continue;
            var rd = t.reads().get(r++);
            // The binding names the params field (the interface note: "reads": "<params field>"); the IR's path is params.<field>.
            String field = rd.path().startsWith("params.") ? rd.path().substring("params.".length()) : null;
            if (!p.reads().equals(field)) fail(b, "gives the read " + p.java() + " of " + t.method() + " the field " + p.reads() + ", not " + rd.path());
            var f = b.foreign().stream().filter(x -> x.contract().equals(p.contract())).findFirst().orElse(null);
            if (f == null || !f.state().equals(p.type())) {
                fail(b, "gives the read " + p.java() + " of " + t.method() + " the contract " + p.contract() + " and type " + p.type()
                        + ", which foreign does not declare");
            }
            // The foreign state has the IR's field count (review V2 on #238); names, order and types are compared with the
            // Java record (verifyFields) and with the types module's declaration (verifyDeclarations).
            var declaredFields = f == null ? null : b.fields().get(f.state());
            if (declaredFields == null || declaredFields.size() != rd.fields()) {
                fail(b, "gives the read " + p.java() + " of " + t.method() + " the type " + p.type() + " with "
                        + (declaredFields == null ? "no" : String.valueOf(declaredFields.size())) + " fields, not " + rd.fields());
            }
            // The read's record is the IR's (review C4 on #238): Feed.State, of contract Feed, mapped to the foreign state.
            if (!rd.type().equals(p.javaType()) || !rd.type().equals(p.contract() + ".State") || !f.state().equals(b.aikenType(rd.type()))) {
                fail(b, "gives the read " + p.java() + " of " + t.method() + " the type " + p.javaType() + " -> " + p.type() + " (contract "
                        + p.contract() + "), not " + rd.type() + " -> " + f.state());
            }
        }
        if (m.hasCtx() != t.hasCtx()) fail(b, "gives " + t.method() + " hasCtx " + m.hasCtx() + ", not " + t.hasCtx());
        // The types, not only the names and roles (review C5 on #238): every parameter's Java type is the IR's, and its Aiken
        // type is the one the binding's types map gives that Java type.
        int a = 0;
        for (Param p : m.params()) {
            switch (p.role()) {
                case "state" -> {
                    if (t.owned()) {
                        argType(b, p, t.ownedType(), t.method());
                    } else {
                        stateType(b, c, p, t.method());
                    }
                }
                case "shared", "into" -> stateType(b, c, p, t.method());
                case "arriving" -> argType(b, p, t.admitsType(), t.method());
                case "params" -> paramsType(b, c, p, t.method());
                case "reads", "prior" -> { }
                case "arg" -> argType(b, p, t.params().get(a++).type(), t.method());
                case "ctx" -> fixedType(b, p, "Ctx", "Ctx", t.method());
                case "funds" -> fixedType(b, p, "Funds", "Funds", t.method());
                default -> fail(b, "gives " + t.method() + " the role " + p.role());
            }
        }
        function(b, m);
        String returns = switch (t.returns()) {
            case STATE -> "state";
            case RESULT, SETTLE -> "record";
            case PAYOUTS -> "payouts";
        };
        returnsType(b, m, switch (t.returns()) {
            case STATE -> t.owned() ? t.ownedType() : c.stateType();
            case RESULT, SETTLE -> t.resultType();
            case PAYOUTS -> "JulcList<Payout>";
        }, t.method());
        if (!m.returns().kind().equals(returns)) fail(b, "gives " + t.method() + " the result " + m.returns().kind() + ", not " + returns);
        if (returns.equals("record") && !m.returns().record().equals(b.aikenType(t.resultType()))) {
            fail(b, "gives " + t.method() + " the result record " + m.returns().record() + ", not " + b.aikenType(t.resultType())
                    + " (" + t.resultType() + ")");
        }
        if (!seen.add(t.method())) fail(b, "names " + t.method() + " twice");
    }

    /**
     * The Aiken names a {@code .jsc} method or invariant may have in the transitions module (review C3 on #238; the dsl's
     * AikenNames): {@code prefix} with the snake_case of a camelCase name, or with {@code u_} and its UTF-8 hex. Both forms
     * are injective, so a function of another method or invariant is never accepted.
     */
    static Set<String> symbols(String prefix, String name) {
        var out = new java.util.LinkedHashSet<String>();
        if (name.matches("[a-z][a-z0-9]*([A-Z][a-z0-9]*)*")) {
            var sb = new StringBuilder();
            for (char ch : name.toCharArray()) {
                if (Character.isUpperCase(ch)) sb.append('_').append(Character.toLowerCase(ch));
                else sb.append(ch);
            }
            out.add(prefix + sb);
        }
        var hex = new StringBuilder("u_");
        for (byte x : name.getBytes(StandardCharsets.UTF_8)) hex.append(String.format(java.util.Locale.ROOT, "%02x", x & 0xff));
        out.add(prefix + hex);
        return out;
    }

    private static void function(Binding b, Method m) {
        if (!symbols("", m.method()).contains(m.function())) {
            fail(b, "gives " + m.method() + " the function " + m.function() + ", not one of " + symbols("", m.method()));
        }
    }

    /** {@code p}'s Java type is {@code java}, and its Aiken type the one the binding's types map gives it. */
    private static void argType(Binding b, Param p, String java, String where) {
        if (!java.equals(p.javaType()) || p.type() == null || !p.type().equals(b.aikenType(java))) {
            fail(b, "gives " + p.java() + " of " + where + " the types " + p.javaType() + " -> " + p.type() + ", not " + java + " -> "
                    + b.aikenType(java));
        }
    }

    private static void stateType(Binding b, ContractIR c, Param p, String where) {
        argType(b, p, c.stateType(), where);
        if (!"State".equals(p.type())) fail(b, "gives the state of " + where + " the Aiken type " + p.type());
    }

    private static void paramsType(Binding b, ContractIR c, Param p, String where) {
        if (b.params() == null) fail(b, "gives " + where + " params, but has no params type");
        argType(b, p, c.paramsType(), where);
        if (!b.params().type().equals(p.type())) fail(b, "gives the params of " + where + " the Aiken type " + p.type());
    }

    private static void fixedType(Binding b, Param p, String java, String aiken, String where) {
        if (!java.equals(p.javaType()) || !aiken.equals(p.type())) {
            fail(b, "gives " + p.java() + " of " + where + " the types " + p.javaType() + " -> " + p.type() + ", not " + java + " -> " + aiken);
        }
    }

    /** The result's Java type is {@code java}, and its Aiken type the one the types map gives it. */
    private static void returnsType(Binding b, Method m, String java, String where) {
        if (!java.equals(m.returns().javaType()) || !m.returns().type().equals(b.aikenType(java))) {
            fail(b, "gives the result of " + where + " the types " + m.returns().javaType() + " -> " + m.returns().type() + ", not " + java
                    + " -> " + b.aikenType(java));
        }
    }

    private static List<String> javaNames(Method m) {
        return m.params().stream().map(Param::java).toList();
    }

    private static List<String> roles(Method m) {
        return m.params().stream().map(Param::role).toList();
    }

    private static void fail(Binding b, String what) {
        throw bug(b, what);
    }

    /** A disagreement between the binding of {@code b} and the Java the dsl wrote with it: a JOUST bug. */
    public static IllegalStateException bug(Binding b, String what) {
        return new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + b.contract() + " " + what
                + "; generateJsc wrote both the binding and the Java, so this is a bug, please report it");
    }
}
