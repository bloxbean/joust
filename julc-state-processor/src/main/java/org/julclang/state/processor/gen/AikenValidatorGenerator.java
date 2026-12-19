package org.julclang.state.processor.gen;

import org.julclang.state.aiken.AikenException;
import org.julclang.state.processor.ir.ContractIR;
import org.julclang.state.processor.ir.ParamIR;
import org.julclang.state.processor.ir.Strategies;
import org.julclang.state.processor.ir.TransitionIR;
import org.julclang.state.processor.ir.ViewIR;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates a contract's Aiken validator (ADR-0026 D3), {@code validators/<name>.ak}, the sibling of
 * {@link ValidatorGenerator} over the same State IR: one multi-handler {@code validator} with {@code mint}, {@code spend}
 * and {@code else(_) { fail }} (so policy id = script hash = address credential, as under JuLC), the validator-owned wire
 * types ({@code Lifecycle}, {@code Calls}) in {@link ValidatorGenerator}'s constructor and field order, and the constants
 * of the {@link ContractIR}.
 * <p>
 * {@link ValidatorGenerator} is the specification. This generator <b>consumes its recorded check list as a set</b>
 * (D3a): for every identifier recorded for an arm it emits the Aiken twin (a support-library call or an inline conjunct)
 * and reports it; an identifier with no twin is JSC1400, naming it. I3 is then the set equality of {@link Output#emitted()}
 * and {@link ValidatorGenerator#checks}. Every component of the State IR is classified as supported or refused
 * ({@link #COMPONENTS}): a refused component with a value other than its default is JSC1400 (a {@code java:} library
 * JSC1402).
 * <p>
 * The state is read from the own input's <b>inline datum</b>, explicitly, as JuLC's validator does (F4): the {@code spend}
 * handler's datum argument is typed {@code Option<State>} (so the state type appears in the blueprint for the static wire
 * check, review F11) and ignored. Aiken names (module paths, types, functions, fields) come from the binding file, never
 * from Java type text.
 */
public final class AikenValidatorGenerator {

    /** A feature the Aiken backend does not support yet (ADR-0026 D9). */
    public static final String UNSUPPORTED = "JSC1400";
    /** A {@code java:} library (ADR-0026 D8). */
    public static final String JAVA_LIBRARY = "JSC1402";

    /**
     * A generated validator.
     *
     * @param name      the validator's module and name ({@code counter2}): blueprint name {@code <name>.<name>}
     * @param path      its project path ({@code validators/counter2.ak})
     * @param source    the Aiken source
     * @param emitted   per arm, the identifiers of the checks it emitted (the recorded ones, as a set, I3)
     */
    public record Output(String name, String path, String source, Map<String, List<String>> emitted) {
        /** The blueprint name of the validator ({@code counter2.counter2}). */
        public String blueprintName() {
            return name + "." + name;
        }
    }

    private final ContractIR c;
    private final AikenBindingReader.Binding b;
    private final Map<String, List<ValidatorGenerator.Check>> recorded;
    private final boolean traces;
    private final StringBuilder out = new StringBuilder();
    private final Map<String, List<String>> emitted = new LinkedHashMap<>();
    /** Names the body uses from the contract's types module ({@code State}, record and enum types). */
    private final Set<String> typeNames = new TreeSet<>();

    private AikenValidatorGenerator(ContractIR c, AikenBindingReader.Binding b, Map<String, List<ValidatorGenerator.Check>> recorded,
                                    boolean traces) {
        this.c = c;
        this.b = b;
        this.recorded = recorded;
        this.traces = traces;
    }

    /**
     * Generates the validator of {@code c} (classified first, {@link #classify}), with the Aiken names of {@code binding},
     * emitting exactly the checks of {@code recorded} ({@link ValidatorGenerator#recorded}); {@code traces}: each traced
     * check goes through {@code debug.check(ok, @"<JuLC's name>")}. Refusals are {@link AikenException}s (JSC1400, JSC1402).
     */
    public static Output generate(ContractIR c, AikenBindingReader.Binding binding, Map<String, List<ValidatorGenerator.Check>> recorded,
                                  boolean traces) {
        classify(c);
        return new AikenValidatorGenerator(c, binding, recorded, traces).render();
    }

    /** {@link #generate} with the check list {@link ValidatorGenerator} records for {@code c}. */
    public static Output generate(ContractIR c, AikenBindingReader.Binding binding, boolean traces) {
        return generate(c, binding, ValidatorGenerator.recorded(c), traces);
    }

    // ------------------------------------------------------------------ the component classification (D3a, D9)

    /** How a record component of the State IR is treated. */
    public sealed interface Rule permits Supported, Nested, Refused {}

    /** Supported with any value (the value is data the generator reads, or off-chain only). */
    public record Supported(String why) implements Rule {}

    /** Supported; its value is a State IR record (or a list of them), classified in turn. */
    public record Nested() implements Rule {}

    /**
     * Refused unless {@code allowed} holds of its value (its default, or a supported subset): the feature named, with
     * the code (JSC1400, or JSC1402 for {@code java:} libraries). {@code underRefused}: a component of a record that only
     * occurs under a refused component, so never reached in M1.
     */
    public record Refused(String feature, Predicate<Object> allowed, String code, boolean underRefused) implements Rule {}

    private static Rule ok(String why) {
        return new Supported(why);
    }

    private static Rule nested() {
        return new Nested();
    }

    private static Rule refused(String feature, Predicate<Object> allowed) {
        return new Refused(feature, allowed, UNSUPPORTED, false);
    }

    private static Rule under(String parent) {
        return new Refused("(under " + parent + ")", v -> false, UNSUPPORTED, true);
    }

    private static final Predicate<Object> FALSE = v -> Boolean.FALSE.equals(v);
    private static final Predicate<Object> NULL = Objects::isNull;
    private static final Predicate<Object> EMPTY = v -> v instanceof Collection<?> col && col.isEmpty();

    /**
     * Every component of {@link ContractIR}, {@link TransitionIR} and their nested records, named as supported or refused
     * (ADR-0026 D3a). {@code AikenClassificationTest} reflects over the records and fails on a component not named here.
     */
    public static final Map<Class<?>, Map<String, Rule>> COMPONENTS;

    static {
        var m = new LinkedHashMap<Class<?>, Map<String, Rule>>();
        var ci = new LinkedHashMap<String, Rule>();
        ci.put("packageName", ok("the holder's package"));
        ci.put("name", ok("the contract's name"));
        ci.put("stateType", ok("the state, whose Aiken type is the binding's State"));
        ci.put("stateComponents", nested());
        ci.put("minAda", ok("min_ada"));
        ci.put("maxDatumBytes", ok("max_datum_bytes"));
        ci.put("maxValidityMs", ok("max_validity_ms"));
        ci.put("init", nested());
        ci.put("actions", nested());
        ci.put("destroys", nested());
        ci.put("views", nested());
        ci.put("imports", ok("Java imports of the JuLC validator"));
        ci.put("strategies", nested());
        ci.put("owned", refused("owned objects (@Owned)", EMPTY));
        ci.put("ownedInits", refused("owned objects (@OwnedInit)", EMPTY));
        ci.put("ownedActions", refused("owned objects (@OwnedAction)", EMPTY));
        ci.put("ownedDestroys", refused("owned objects (@OwnedDestroy)", EMPTY));
        ci.put("paramsType", refused("contract params (@Params)", NULL));
        ci.put("invariants", refused("invariants (@Invariant)", EMPTY));
        ci.put("purposes", refused("purpose handlers (withdraw, certify, vote, propose)", EMPTY));
        ci.put("stakeSelf", refused("stakeSelf", FALSE));
        ci.put("migrate", refused("migration (@Migrate)", NULL));
        ci.put("javaLibraries", new Refused("java: libraries", EMPTY, JAVA_LIBRARY, false));
        m.put(ContractIR.class, ci);

        var ti = new LinkedHashMap<String, Rule>();
        ti.put("kind", refused("this method kind", v -> v == TransitionIR.Kind.INIT || v == TransitionIR.Kind.ACTION
                || v == TransitionIR.Kind.DESTROY));
        ti.put("method", ok("the binding's function"));
        ti.put("variant", ok("the redeemer constructor"));
        ti.put("params", nested());
        ti.put("hasCtx", ok("the ctx field and ctxValid"));
        ti.put("payable", ok("ctxValid's payable flag, received"));
        ti.put("returns", refused("a destroy that returns a record (sends, mints)", v -> v != TransitionIR.Returns.SETTLE));
        ti.put("resultType", ok("Outcome, from the binding"));
        ti.put("signedBy", ok("signed:<field>"));
        ti.put("validAfter", ok("after:<field>"));
        ti.put("validBefore", ok("before:<field>"));
        ti.put("shared", refused("@Shared", FALSE));
        ti.put("batched", refused("batched intents (@Batched)", FALSE));
        ti.put("batchOnly", refused("batched intents (@Batched(only))", FALSE));
        ti.put("hasFunds", refused("native assets (Funds)", FALSE));
        ti.put("resultPayouts", ok("payouts:result"));
        ti.put("resultSends", refused("sends", FALSE));
        ti.put("resultMint", refused("mints", FALSE));
        ti.put("resultAccepted", refused("accepted assets", FALSE));
        ti.put("takesParams", refused("contract params (@Params)", FALSE));
        ti.put("quorumKeys", refused("quorum (@Quorum)", NULL));
        ti.put("quorumThreshold", refused("quorum (@Quorum)", NULL));
        ti.put("authorizedBy", refused("authorized (@AuthorizedBy)", EMPTY));
        ti.put("resultEvents", refused("events", FALSE));
        ti.put("eventsType", refused("events", NULL));
        ti.put("reads", refused("reads (@Reads)", EMPTY));
        ti.put("migrateTo", refused("migration (@MigrateTo)", NULL));
        ti.put("ownedType", refused("owned objects", NULL));
        ti.put("into", refused("moves (@Into)", NULL));
        ti.put("admitsType", refused("admits (@Admits)", NULL));
        ti.put("arriving", refused("admits (@Admits)", NULL));
        ti.put("resultDeposits", refused("deposits", FALSE));
        ti.put("receives", refused("deposits (@Receives)", FALSE));
        ti.put("keyed", refused("keyed objects", FALSE));
        ti.put("retire", refused("keyed objects (retire)", FALSE));
        m.put(TransitionIR.class, ti);

        var pi = new LinkedHashMap<String, Rule>();
        pi.put("name", ok("the redeemer field"));
        pi.put("type", ok("Java type text, never read: the Aiken type is the binding's"));
        pi.put("kind", refused("MerkleMap (BigMap) state", v -> v != ParamIR.TypeKind.MERKLE_MAP));
        m.put(ParamIR.class, pi);

        var vi = new LinkedHashMap<String, Rule>();
        vi.put("method", ok("views run off-chain"));
        vi.put("params", ok("views run off-chain"));
        vi.put("returnType", ok("views run off-chain"));
        vi.put("takesParams", ok("views run off-chain"));
        m.put(ViewIR.class, vi);

        var si = new LinkedHashMap<String, Rule>();
        si.put("storage", ok("INLINE only"));
        si.put("execution", ok("DIRECT only"));
        si.put("txLevel", ok("SPEND only"));
        m.put(Strategies.class, si);

        var oi = new LinkedHashMap<String, Rule>();
        for (String k : List.of("type", "simple", "components", "holding", "tag", "keyed")) oi.put(k, under("ContractIR.owned"));
        m.put(ContractIR.OwnedIR.class, oi);
        var ki = new LinkedHashMap<String, Rule>();
        for (String k : List.of("keyField", "keyIndex", "maxKeyBytes", "signedKey", "cooldownMs", "windowMs", "typeId", "headTag",
                "nodeTag", "retiredTag")) ki.put(k, under("ContractIR.owned"));
        m.put(ContractIR.KeyedIR.class, ki);
        var pu = new LinkedHashMap<String, Rule>();
        for (String k : List.of("kind", "method", "args", "hasCtx", "quorumKeys", "quorumThreshold", "authorizedBy")) {
            pu.put(k, under("ContractIR.purposes"));
        }
        m.put(ContractIR.PurposeIR.class, pu);
        var iv = new LinkedHashMap<String, Rule>();
        for (String k : List.of("method", "ownedType", "takesParams")) iv.put(k, under("ContractIR.invariants"));
        m.put(ContractIR.InvariantIR.class, iv);
        var ri = new LinkedHashMap<String, Rule>();
        for (String k : List.of("name", "path", "type", "fields")) ri.put(k, under("TransitionIR.reads"));
        m.put(TransitionIR.ReadIR.class, ri);

        var frozen = new LinkedHashMap<Class<?>, Map<String, Rule>>();
        m.forEach((k, v) -> frozen.put(k, Collections.unmodifiableMap(v)));
        COMPONENTS = Collections.unmodifiableMap(frozen);
    }

    /**
     * Classifies every component of {@code c} (recursively): a refused component whose value is not allowed is an
     * {@link AikenException} (JSC1400, JSC1402) naming the feature, the component and the method.
     */
    public static void classify(ContractIR c) {
        walk(c, c.name());
    }

    private static void walk(Object record, String site) {
        Map<String, Rule> rules = COMPONENTS.get(record.getClass());
        if (rules == null) throw new IllegalStateException("JOUST internal error: no classification for " + record.getClass().getName());
        for (RecordComponent rc : record.getClass().getRecordComponents()) {
            Rule rule = rules.get(rc.getName());
            if (rule == null) {
                throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): " + record.getClass().getSimpleName() + "."
                        + rc.getName() + " is not classified for the Aiken backend");
            }
            Object v;
            try {
                v = rc.getAccessor().invoke(record);
            } catch (IllegalAccessException | InvocationTargetException e) {
                throw new IllegalStateException(e);
            }
            String here = site + (record instanceof TransitionIR t ? "." + t.method() : "");
            switch (rule) {
                case Supported s -> { }
                case Nested n -> {
                    if (v instanceof Collection<?> col) {
                        for (Object o : col) walk(o, here);
                    } else if (v != null) {
                        walk(v, here);
                    }
                }
                case Refused r -> {
                    if (!r.allowed().test(v)) {
                        throw new AikenException(r.code(), r.feature() + " (" + record.getClass().getSimpleName() + "." + rc.getName()
                                + " of " + here + ") " + (r.code().equals(JAVA_LIBRARY) ? "cannot be lowered to Aiken (ADR-0026 D8)"
                                : "is not supported by the Aiken backend yet") + "; build with onchain = julc");
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ the validator

    private Output render() {
        String name = b.validatorName();
        var body = new StringBuilder();

        // ---- wire types: Lifecycle and Calls, in ValidatorGenerator's constructor and field order
        TransitionIR init = c.init();
        var types = new StringBuilder();
        types.append("/// The mint redeemer (").append(c.validatorName()).append(".Lifecycle): create an instance (spending `seed`) or burn\n")
                .append("/// instances. Constructors and fields in the JuLC validator's order.\n");
        types.append("pub type Lifecycle {\n");
        var createFields = new ArrayList<String>(List.of("seed: OutputReference"));
        createFields.addAll(fieldDecls(init));
        types.append("  CreateInstance { ").append(String.join(", ", createFields)).append(" }\n");
        types.append("  BurnInstance\n}\n\n");
        List<TransitionIR> spend = c.spendTransitions();
        if (!spend.isEmpty()) {
            types.append("/// The spend redeemer (").append(c.validatorName())
                    .append(".Calls): one constructor per action and destroy, in declaration order.\n");
            types.append("pub type Calls {\n");
            for (TransitionIR t : spend) {
                var fs = fieldDecls(t);
                types.append("  ").append(t.variant());
                if (!fs.isEmpty()) types.append(" { ").append(String.join(", ", fs)).append(" }");
                types.append("\n");
            }
            types.append("}\n\n");
        }

        // ---- arms
        for (String arm : recorded.keySet()) {
            if (!arm.equals("mint:CreateInstance") && !arm.equals("mint:BurnInstance") && !arm.startsWith("spend:")) {
                var cs = recorded.get(arm);
                throw new AikenException(UNSUPPORTED, "the validator arm " + arm + " (check " + (cs.isEmpty() ? "?" : cs.get(0).id())
                        + ") is not supported by the Aiken backend yet; build with onchain = julc");
            }
        }
        body.append("validator ").append(name).append(" {\n");
        body.append("  mint(redeemer: Lifecycle, policy: PolicyId, self: Transaction) {\n");
        body.append("    when redeemer is {\n");
        body.append(indent(createArm(init), 6));
        body.append("      BurnInstance -> ").append(burnArm()).append("\n");
        body.append("    }\n  }\n");
        if (!spend.isEmpty()) {
            body.append("\n");
            body.append(indent(spendHandler(spend), 2));
        }
        body.append("\n  else(_) {\n    fail\n  }\n}\n");

        // ---- constants, only those used (aiken build -D denies an unused one)
        var consts = new StringBuilder();
        String scan = types.toString() + body;
        if (uses(scan, "min_ada")) {
            consts.append("/// The min-ADA deposit the state UTxO holds (").append(c.validatorName()).append(".MIN_ADA).\nconst min_ada = ")
                    .append(c.minAda()).append("\n\n");
        }
        if (uses(scan, "max_datum_bytes")) {
            consts.append("/// The largest serialised state the validator accepts (MAX_DATUM_BYTES).\nconst max_datum_bytes = ")
                    .append(c.maxDatumBytes()).append("\n\n");
        }
        if (uses(scan, "max_validity_ms")) {
            consts.append("/// The widest validity interval a Ctx-reading call may use (MAX_VALIDITY_MS).\nconst max_validity_ms = ")
                    .append(c.maxValidityMs()).append("\n\n");
        }

        out.append("//// GENERATED by the JOUST processor (ADR-0026, the Aiken backend) from ").append(b.contract())
                .append(" (").append(b.source()).append(").\n");
        out.append("//// Do not edit: change the .jsc file.\n////\n");
        out.append("//// ").append(c.name()).append("'s validator: one script per contract type, so policy id == script hash ==\n");
        out.append("//// address credential. `mint` creates (CreateInstance) or burns (BurnInstance) instances; `spend` applies the\n");
        out.append("//// contract's actions and destroys (ADR-0001 §4). Each arm is the conjunction of the JuLC validator's checks\n");
        out.append("//// for it (ValidatorGenerator's recorded check list), through the JOUST support library (lib/joust). The\n");
        out.append("//// state is read from the own input's inline datum.\n\n");
        out.append(imports(code(types.toString() + consts + body)));
        out.append("\n").append(types).append(consts).append(body);

        // I3: the emitted checks equal the recorded ones, as a set, per arm.
        for (var e : recorded.entrySet()) {
            var want = new TreeSet<String>();
            for (var ch : e.getValue()) want.add(ch.id());
            var got = new TreeSet<>(emitted.getOrDefault(e.getKey(), List.of()));
            if (!want.equals(got)) {
                throw new IllegalStateException("JOUST internal error (ADR-0026 I3): the Aiken arm " + e.getKey() + " emitted " + got
                        + ", the JuLC validator records " + want);
            }
        }
        var em = new LinkedHashMap<String, List<String>>();
        emitted.forEach((k, v) -> em.put(k, List.copyOf(v)));
        return new Output(name, "validators/" + name + ".ak", out.toString(), Collections.unmodifiableMap(em));
    }

    /** A redeemer's field declarations: the method's arguments (binding types), then {@code ctx: Ctx}. */
    private List<String> fieldDecls(TransitionIR t) {
        var fs = new ArrayList<String>();
        for (ParamIR p : t.params()) {
            AikenBindingReader.Param bp = param(t, p.name());
            fs.add(label(bp) + ": " + type(bp.type()));
        }
        if (t.hasCtx()) fs.add("ctx: " + type("Ctx"));
        return fs;
    }

    /** The binding's parameter {@code javaName} of {@code t}. */
    private AikenBindingReader.Param param(TransitionIR t, String javaName) {
        AikenBindingReader.Method m = method(t);
        for (var p : m.params()) if (p.java().equals(javaName)) return p;
        throw new IllegalStateException("JOUST internal error: the binding of " + b.contract() + " has no parameter " + javaName
                + " of " + t.method());
    }

    private AikenBindingReader.Method method(TransitionIR t) {
        AikenBindingReader.Method m = b.method(t.method());
        if (m == null) throw new IllegalStateException("JOUST internal error: the binding of " + b.contract() + " has no " + t.method());
        return m;
    }

    /** A redeemer field's label: the Aiken parameter's name without the "unused" underscore. */
    private static String label(AikenBindingReader.Param p) {
        String a = p.aiken();
        while (a.startsWith("_")) a = a.substring(1);
        return a;
    }

    /** The local a redeemer field is bound to: {@code r__<label>} (no .jsc name contains {@code __}). */
    private static String local(AikenBindingReader.Param p) {
        return "r__" + label(p);
    }

    private static final Pattern TYPE_NAME = Pattern.compile("\\b[A-Z][A-Za-z0-9_]*\\b");
    private static final Set<String> PRELUDE_TYPES = Set.of("Int", "ByteArray", "Bool", "List", "Option", "Data", "String", "Pair",
            "Pairs", "Void");
    private static final Set<String> IMPORTED_TYPES = Set.of("Ctx", "Payout", "OutputReference", "Outcome");

    /** An Aiken type expression of the binding; notes the contract types it names (imported from the types module). */
    private String type(String expr) {
        Matcher m = TYPE_NAME.matcher(expr);
        while (m.find()) {
            String n = m.group();
            if (!PRELUDE_TYPES.contains(n) && !IMPORTED_TYPES.contains(n)) typeNames.add(n);
        }
        return expr;
    }

    // ---- an arm: statements (lets and expects, in recorded order), then the conjunction of the checks

    private final class Arm {
        final String name;
        final List<String> stmts = new ArrayList<>();
        final List<String> conjs = new ArrayList<>();
        final List<String> done = new ArrayList<>();

        Arm(String name) {
            this.name = name;
        }

        void stmt(String id, String s) {
            stmts.add(s);
            done.add(id);
        }

        void conj(ValidatorGenerator.Check ch, String expr) {
            conjs.add(traces && ch.trace() != null ? "debug.check(" + expr + ", @\"" + ch.trace().replace("\"", "\\\"") + "\")" : expr);
            done.add(ch.id());
        }

        /** A recorded check whose twin is emitted elsewhere (hoisted) or is the empty conjunct. */
        void covered(String id) {
            done.add(id);
        }

        String body() {
            emitted.put(name, done);
            var sb = new StringBuilder();
            for (String s : stmts) sb.append(s).append("\n");
            if (conjs.isEmpty()) {
                sb.append("True\n");
            } else if (conjs.size() == 1) {
                sb.append(conjs.get(0)).append("\n");
            } else {
                sb.append("and {\n");
                for (String k : conjs) sb.append("  ").append(k).append(",\n");
                sb.append("}\n");
            }
            return sb.toString();
        }
    }

    private List<ValidatorGenerator.Check> recordedFor(String arm) {
        return recorded.getOrDefault(arm, List.of());
    }

    private static AikenException noTwin(String arm, String id) {
        return new AikenException(UNSUPPORTED, "the check " + id + " (validator arm " + arm + ") is not supported by the Aiken backend"
                + " yet; build with onchain = julc");
    }

    /** {@code CreateInstance { … } -> { … }}. */
    private String createArm(TransitionIR init) {
        String armName = "mint:CreateInstance";
        Arm a = new Arm(armName);
        var pattern = new ArrayList<String>(List.of("seed"));
        for (ParamIR p : init.params()) {
            var bp = param(init, p.name());
            pattern.add(label(bp) + ": " + local(bp));
        }
        if (init.hasCtx()) pattern.add("ctx");
        a.stmts.add("let id = instance.token_name(seed)");
        String received = init.hasCtx() ? " + ctx.received" : "";
        for (var ch : recordedFor(armName)) {
            String id = ch.id();
            switch (id) {
                case "seedSpent" -> a.conj(ch, "instance.seed_consumed(self.inputs, seed)");
                case "mintsExactlyOne" -> a.conj(ch, "instance.mints_exactly_one(self.mint, policy, id)");
                case "uniqueOutput" -> a.stmt(id, "let output = instance.unique_output_with(self.outputs, policy, id)");
                case "stateAddress" -> a.conj(ch, "instance.is_state_address(output.address, policy)");
                case "noRefScript" -> a.conj(ch, "output.reference_script == None");
                case "ctxValid" -> a.conj(ch, "context.verify(ctx, self, 0, " + bool(init.payable()) + ", max_validity_ms)");
                case "true" -> a.covered(id);
                // As JuLC's OutputLib.getInlineDatum: an output without an inline datum fails rather than answering False.
                case "datum" -> a.conj(ch, "instance.inline_datum(output) == initial_data");
                case "datumFits" -> a.conj(ch, "instance.datum_fits(initial, max_datum_bytes)");
                case "exactValue" -> a.conj(ch, "instance.exact_value(output.value, policy, id, min_ada" + received + ")");
                default -> {
                    if (id.equals("run:" + init.method())) {
                        a.stmt(id, "let initial = " + call(init, null) + "\nlet initial_data: Data = initial");
                    } else {
                        throw noTwin(armName, id);
                    }
                }
            }
        }
        return "CreateInstance { " + String.join(", ", pattern) + " } -> {\n" + indent(a.body(), 2) + "}\n";
    }

    private String burnArm() {
        String armName = "mint:BurnInstance";
        Arm a = new Arm(armName);
        for (var ch : recordedFor(armName)) {
            if (ch.id().equals("onlyBurns")) a.conj(ch, "instance.only_burns(self.mint, policy)");
            else throw noTwin(armName, ch.id());
        }
        String body = a.body().strip();
        return body;
    }

    /** The prelude identifiers every spend arm starts with, emitted once before the dispatch (hoisted). */
    private static final List<String> PRELUDE = List.of("ownInput", "instanceId", "inlineDatum");

    private String spendHandler(List<TransitionIR> spend) {
        typeNames.add("State");
        for (TransitionIR t : spend) {
            var ids = recordedFor("spend:" + t.variant()).stream().map(ValidatorGenerator.Check::id).toList();
            for (String p : PRELUDE) {
                if (!ids.contains(p)) throw noTwin("spend:" + t.variant(), "(no " + p + ")");
            }
        }
        var arms = new StringBuilder();
        for (TransitionIR t : spend) arms.append(spendArm(t));
        var sb = new StringBuilder();
        sb.append("spend(\n  _datum: Option<State>,\n  redeemer: Calls,\n  own_ref: OutputReference,\n  self: Transaction,\n) {\n");
        sb.append("  // The state is the own input's inline datum, read explicitly (F4): the datum argument is ignored.\n");
        sb.append("  expect Some(own) = transaction.find_input(self.inputs, own_ref)\n");
        sb.append("  expect Script(policy) = own.output.address.payment_credential\n");
        sb.append("  // Only a UTxO holding an instance token can be spent; anything else is junk (I10).\n");
        sb.append("  let id = instance.id_of(own.output.value, policy)\n");
        // As JuLC's OutputLib.getInlineDatum(ownOut): no inline datum (none, or a hash) fails.
        sb.append("  expect current: State = instance.inline_datum(own.output)\n");
        if (uses(arms.toString(), "in_lovelace")) sb.append("  let in_lovelace = assets.lovelace_of(own.output.value)\n");
        sb.append("  when redeemer is {\n");
        sb.append(indent(arms.toString(), 4));
        sb.append("  }\n}\n");
        return sb.toString();
    }

    private String spendArm(TransitionIR t) {
        String armName = "spend:" + t.variant();
        Arm a = new Arm(armName);
        var pattern = new ArrayList<String>();
        for (ParamIR p : t.params()) {
            var bp = param(t, p.name());
            pattern.add(label(bp) + ": " + local(bp));
        }
        if (t.hasCtx()) pattern.add("ctx");
        String received = t.hasCtx() ? " + ctx.received" : "";
        for (var ch : recordedFor(armName)) {
            String id = ch.id();
            if (PRELUDE.contains(id)) {
                a.covered(id);
                continue;
            }
            switch (id) {
                case "kind:instance" -> a.conj(ch, "instance.is_instance_token(id)");
                case "ctxValid" -> a.conj(ch, "context.verify(ctx, self, " + (t.destroys() ? "in_lovelace" : "in_lovelace - min_ada")
                        + ", " + bool(t.payable()) + ", max_validity_ms)");
                case "continues" -> a.conj(ch, "instance.continues(self, own, policy, id, next, in_lovelace" + received
                        + ", min_ada, max_datum_bytes)");
                case "continues:paying" -> a.conj(ch, "instance.continues(self, own, policy, id, next, in_lovelace" + received
                        + " - payout.total(payouts), min_ada, max_datum_bytes)");
                case "payouts:result" -> a.stmt(id, "let payouts = result.payouts");
                case "allocated" -> a.conj(ch, "payout.total(payouts) == in_lovelace" + received);
                case "burned" -> a.conj(ch, "assets.quantity_of(self.mint, policy, id) == -1");
                case "paid" -> a.conj(ch, "payout.paid(self.outputs, own_ref, payouts)");
                default -> {
                    if (id.equals("run:" + t.method())) {
                        String call = call(t, "current");
                        switch (t.returns()) {
                            case STATE -> a.stmt(id, "let next = " + call);
                            case PAYOUTS -> a.stmt(id, "let payouts = " + call);
                            case RESULT -> {
                                a.stmt(id, "let result = " + call);
                                a.stmts.add("let next = result.state");
                            }
                            case SETTLE -> throw noTwin(armName, id);
                        }
                    } else if (id.startsWith("signed:") && t.signedBy().contains(id.substring(7))) {
                        a.conj(ch, "context.signed_by(self, current." + stateField(id.substring(7)) + ")");
                    } else if (id.startsWith("after:") && t.validAfter().contains(id.substring(6))) {
                        a.conj(ch, "context.starts_at_or_after(self.validity_range, current." + stateField(id.substring(6)) + ")");
                    } else if (id.startsWith("before:") && t.validBefore().contains(id.substring(7))) {
                        a.conj(ch, "context.ends_at_or_before(self.validity_range, current." + stateField(id.substring(7)) + ")");
                    } else {
                        throw noTwin(armName, id);
                    }
                }
            }
        }
        String head = t.variant() + (pattern.isEmpty() ? "" : " { " + String.join(", ", pattern) + " }");
        return head + " -> {\n" + indent(a.body(), 2) + "}\n";
    }

    /** The Aiken name of state field {@code javaField}. */
    private String stateField(String javaField) {
        return b.field(c.stateType(), javaField);
    }

    /** {@code transitions.<fn>(args)}: by the binding's parameter positions. */
    private String call(TransitionIR t, String state) {
        AikenBindingReader.Method m = method(t);
        var args = new ArrayList<String>();
        for (var p : m.params()) {
            if (p.java().equals(AikenBindingReader.STATE_PARAM)) {
                if (state == null) throw new IllegalStateException("JOUST internal error: " + t.method() + " takes no state");
                args.add(state);
            } else if (p.java().equals(AikenBindingReader.CTX_PARAM) && t.hasCtx()) {
                args.add("ctx");
            } else {
                args.add(local(param(t, p.java())));
            }
        }
        return "transitions." + m.function() + "(" + String.join(", ", args) + ")";
    }

    private static String bool(boolean v) {
        return v ? "True" : "False";
    }

    // ---- imports: exactly what the code uses (aiken build -D denies an unused import)

    private String imports(String code) {
        var lines = new ArrayList<String>();
        lines.add(use("cardano/address", code, List.of("Script")));
        lines.add(use("cardano/assets", code, List.of("PolicyId")));
        lines.add(use("cardano/transaction", code, List.of("InlineDatum", "OutputReference", "Transaction")));
        lines.add(use("joust/context", code, List.of("Ctx")));
        lines.add(use("joust/debug", code, List.of()));
        lines.add(use("joust/instance", code, List.of()));
        lines.add(use("joust/payout", code, List.of("Payout")));
        lines.add(use(b.transitionsModule(), code, List.of()));
        var names = new ArrayList<String>();
        for (String n : typeNames) if (Pattern.compile("\\b" + n + "\\b").matcher(code).find()) names.add(n);
        String alias = b.typesModule().substring(b.typesModule().lastIndexOf('/') + 1);
        boolean aliasUsed = Pattern.compile("\\b" + alias + "\\.").matcher(code).find();
        if (!names.isEmpty() || aliasUsed) {
            lines.add("use " + b.typesModule() + (names.isEmpty() ? "" : ".{" + String.join(", ", names) + "}"));
        }
        var sb = new StringBuilder();
        for (String l : lines) if (l != null) sb.append(l).append("\n");
        return sb.toString();
    }

    /** {@code use module.{names it uses}}, or null when the code uses neither the module's alias nor any of the names. */
    private static String use(String module, String code, List<String> candidates) {
        String alias = module.substring(module.lastIndexOf('/') + 1);
        boolean aliasUsed = Pattern.compile("(?<![A-Za-z0-9_.])" + Pattern.quote(alias) + "\\.[a-z]").matcher(code).find();
        var names = new ArrayList<String>();
        for (String n : candidates) if (Pattern.compile("\\b" + n + "\\b").matcher(code).find()) names.add(n);
        if (!aliasUsed && names.isEmpty()) return null;
        return "use " + module + (names.isEmpty() ? "" : ".{" + String.join(", ", names) + "}");
    }

    /** The code without comments and string literals (for the usage scans). */
    private static String code(String text) {
        var sb = new StringBuilder();
        for (String line : text.split("\n")) {
            int k = line.indexOf("//");
            sb.append(k >= 0 ? line.substring(0, k) : line).append("\n");
        }
        return sb.toString().replaceAll("@\"(?:[^\"\\\\]|\\\\.)*\"", "@\"\"");
    }

    private static boolean uses(String text, String name) {
        return Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(code(text)).find();
    }

    private static String indent(String text, int n) {
        String pad = " ".repeat(n);
        var sb = new StringBuilder();
        for (String line : text.split("\n")) sb.append(line.isEmpty() ? "" : pad + line).append("\n");
        return sb.toString();
    }
}
