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
 * and reports it; an identifier with no twin is JSC1400, naming it. Identifiers carry their operands
 * ({@code ctxValid:in-minAda:payable}, {@code continues:in+received}), and the twin is built from them. Before emitting, the
 * recorded arms must be exactly the contract's and each must hold the core checks {@link #core} derives from the State IR
 * alone, so a recorder that drops a check is refused (review V1); an arm without a conjunct is never emitted. I3 is then
 * the set equality of {@link Output#emitted()} and {@link ValidatorGenerator#checks} over every arm. Transition results
 * are annotated with their types (a function returning another type fails to compile), spend constructors are
 * {@code Call<Variant>}, and a single spend call is destructured with {@code let}. Every component of the State IR is classified as supported or refused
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
     * @param name      the validator's module ({@code org/example/counter2/script}, {@link AikenBindingReader.Binding#validatorModule}):
     *                  blueprint name {@code <module>.<validator>}
     * @param path      its project path ({@code validators/org/example/counter2/script.ak})
     * @param source    the Aiken source
     * @param emitted   per arm, the identifiers of the checks it emitted (the recorded ones, as a set, I3)
     * @param lifecycle the constructors of {@code Lifecycle} it declared, by index (for the wire check, I1)
     * @param calls     the constructors of {@code Calls} it declared, by index
     * @param types     the other validator-owned types it declared (ADR-0004: {@code Intent}, {@code IntentCall}), by name
     * @param generatedCtors its redeemer constructors' names, which a declared type of the same name gives way to
     *                  ({@link AikenBindingReader#generatedCtors}; the wire check derives the Aiken names with them)
     */
    public record Output(String name, String path, String source, Map<String, List<String>> emitted,
                         List<AikenWireCheck.OwnedCtor> lifecycle, List<AikenWireCheck.OwnedCtor> calls, String validator,
                         Map<String, List<AikenWireCheck.OwnedCtor>> types, Set<String> generatedCtors) {
        /**
         * The blueprint name of the validator ({@code org/example/counter2/script.counter2}; {@code …/effects/script.effects_validator},
         * see {@link #validatorId}).
         */
        public String blueprintName() {
            return name + "." + validator;
        }
    }

    /**
     * Top-level names a validator module may bind besides its validator: the aliases of the modules it imports and the
     * constants and helpers it declares. Aiken has one namespace for them, so a validator named like one of them (a
     * contract {@code Effects}, module {@code effects}, beside {@code use joust/effects}) is renamed (found by the
     * differential tests of review C9 on #238).
     */
    static final Set<String> MODULE_NAMES = Set.of("builtin", "list", "address", "assets", "transaction", "auth", "context", "debug", "effects", "ledger",
            "funds", "instance", "payout", "reads", "value", "types", "transitions", "min_ada", "max_datum_bytes", "max_validity_ms",
            "joust_verifiers", "output_verifier", "params", "self", "policy", "redeemer", "own_ref", "objects", "purposes", "intents", "keyed",
            "bigmap", "map_verifier");

    /** The validator's identifier in its module: the module's name, unless it is one of {@link #MODULE_NAMES} ({@code <name>_validator}). */
    static String validatorId(String name) {
        return MODULE_NAMES.contains(name) ? name + "_validator" : name;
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

    /**
     * A mutant of the validator (ADR-0026 D10, "no surviving mutant"): the generated conjunct number {@code index} (in
     * generation order; -1 for none) replaced by {@code True}, with every mutation point named (its arm and expression).
     * Only for tests: they build each mutant and look for a vector it accepts where the validator refuses.
     */
    public static Mutant mutant(ContractIR c, AikenBindingReader.Binding binding, boolean traces, int index) {
        return mutant(c, binding, traces, index < 0 ? Set.of() : Set.of(index));
    }

    /**
     * A group mutant (ADR-0026 D10, review F21/F22): every conjunct in {@code indices} replaced by {@code True} together,
     * for checks that mask each other (an equivalence reason may only lean on checks whose group mutant is killed).
     */
    public static Mutant mutant(ContractIR c, AikenBindingReader.Binding binding, boolean traces, Set<Integer> indices) {
        classify(c);
        var g = new AikenValidatorGenerator(c, binding, ValidatorGenerator.recorded(c), traces);
        g.mutant = Set.copyOf(indices);
        Output o = g.render();
        return new Mutant(o, List.copyOf(g.points), List.copyOf(g.ids));
    }

    /**
     * A mutant's source ({@link #mutant}) and every mutation point of the validator, in order; {@code ids}, beside each point,
     * its stable semantic id ("arm: check id" for a recorded check, else the point itself; review r3 C20: a strict check's
     * point is its forced local, ok__N, which says nothing of the check).
     */
    public record Mutant(Output output, List<String> points, List<String> ids) {}

    /** The conjuncts to drop (D10 mutants); empty for none. */
    private Set<Integer> mutant = Set.of();
    /** Every generated conjunct, as "arm: expression", in generation order (D10 mutants). */
    private final List<String> points = new ArrayList<>();
    /** Each point's stable semantic id (see {@link Mutant}). */
    private final List<String> ids = new ArrayList<>();

    /** A generated conjunct: {@code expr}, or {@code True} when it is the mutant's (D10). */
    private String mutable(String arm, String expr) {
        return mutable(arm, expr, expr);
    }

    /** {@link #mutable(String, String)}, its semantic id {@code arm: id}. */
    private String mutable(String arm, String expr, String id) {
        points.add(arm + ": " + expr);
        ids.add(arm + ": " + id);
        return mutant.contains(points.size() - 1) ? "True" : expr;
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
        ci.put("owned", nested());
        ci.put("ownedInits", nested());
        ci.put("ownedActions", nested());
        ci.put("ownedDestroys", nested());
        ci.put("paramsType", ok("the validator parameter `params` (the binding's params type)"));
        ci.put("invariants", nested());
        ci.put("purposes", nested());
        ci.put("stakeSelf", ok("the state address staked to the script (instance.is_staked_state_address)"));
        ci.put("migrate", nested());
        ci.put("javaLibraries", new Refused("java: libraries", EMPTY, JAVA_LIBRARY, false));
        m.put(ContractIR.class, ci);

        var ti = new LinkedHashMap<String, Rule>();
        ti.put("kind", refused("this method kind", v -> v == TransitionIR.Kind.INIT || v == TransitionIR.Kind.ACTION
                || v == TransitionIR.Kind.DESTROY || v == TransitionIR.Kind.OWNED_INIT || v == TransitionIR.Kind.OWNED_ACTION
                || v == TransitionIR.Kind.OWNED_DESTROY || v == TransitionIR.Kind.MIGRATE));
        ti.put("method", ok("the binding's function"));
        ti.put("variant", ok("the redeemer constructor"));
        ti.put("params", nested());
        ti.put("hasCtx", ok("the ctx field and ctxValid"));
        ti.put("payable", ok("ctxValid's payable flag, received"));
        // SETTLE: a destroy returning a record (payouts, events); its sends, mints and deposits are refused by their own rules.
        ti.put("returns", ok("the result: the state, a record with it, payouts, or a destroy's record"));
        ti.put("resultType", ok("Outcome, from the binding"));
        ti.put("signedBy", ok("signed:<field>"));
        ti.put("validAfter", ok("after:<field>"));
        ti.put("validBefore", ok("before:<field>"));
        ti.put("shared", ok("sharedState (objects.shared_state), the transition's argument of role shared"));
        ti.put("batched", ok("the intent call (IntentCall), j__step and the batch fold (j__batch)"));
        ti.put("batchOnly", ok("no direct-call constructor in Calls (ContractIR.spendTransitions)"));
        ti.put("hasFunds", ok("funds (ADR-0007): the Funds argument, the asset-aware arm (lifecycle token, settlement)"));
        ti.put("resultPayouts", ok("payouts:result"));
        ti.put("resultSends", ok("sends:result (the output registry's claims, effects.sends_claimed)"));
        ti.put("resultMint", ok("mint:result (effects.mint_matches, the ByAction arm)"));
        ti.put("resultAccepted", ok("accepted, accepted:result (the redeemer's assets_in)"));
        ti.put("takesParams", ok("the transition's params argument (role params)"));
        ti.put("quorumKeys", ok("quorum:<keys>, quorumShape:<keys>,<threshold>, paramsQuorum:<keys>,<threshold>"));
        ti.put("quorumThreshold", ok("the threshold of the quorum checks"));
        ti.put("authorizedBy", ok("authorized:<field>"));
        ti.put("resultEvents", ok("events (the redeemer's events field)"));
        ti.put("eventsType", ok("the events field's type, from the binding"));
        ti.put("reads", nested());
        ti.put("migrateTo", ok("migrated (purposes.migrated): the successor's token and output (I41)"));
        ti.put("ownedType", ok("the owned record an owned method acts on (its Holding constructor)"));
        ti.put("into", ok("into, admittedBy (objects.admitted_by), the redeemer's into field and the call's destination"));
        ti.put("admitsType", ok("arrives (objects.arrives_here)"));
        ti.put("arriving", ok("arrivingValue (objects.arriving_value), the call's arriving object"));
        ti.put("resultDeposits", ok("deposits:result (effects.deposits_made)"));
        ti.put("receives", ok("funds:depositsIn, receives:in|refuse (effects.deposits_into, no_deposits_at)"));
        ti.put("keyed", ok("keyed objects (ADR-0016): the Insert_* arm (j__inserted), kind:node, j__keyed_continues"));
        ti.put("retire", ok("a retiring keyed destroy (ADR-0016 I55): j__retires"));
        m.put(TransitionIR.class, ti);

        var pi = new LinkedHashMap<String, Rule>();
        pi.put("name", ok("the redeemer field"));
        pi.put("type", ok("Java type text, never read: the Aiken type is the binding's"));
        // M4: a MerkleMap component (BigMap state): mapsOpened/mapsCommitted (joust/bigmap, the map verifier by hash, D8).
        pi.put("kind", refused("this type kind", v -> v == ParamIR.TypeKind.INTEGER || v == ParamIR.TypeKind.BYTES
                || v == ParamIR.TypeKind.BOOLEAN || v == ParamIR.TypeKind.STRING || v == ParamIR.TypeKind.OTHER
                || v == ParamIR.TypeKind.MERKLE_MAP));
        m.put(ParamIR.class, pi);

        var vi = new LinkedHashMap<String, Rule>();
        vi.put("method", ok("views run off-chain"));
        vi.put("params", ok("views run off-chain"));
        vi.put("returnType", ok("views run off-chain"));
        vi.put("takesParams", ok("views run off-chain"));
        m.put(ViewIR.class, vi);

        var si = new LinkedHashMap<String, Rule>();
        si.put("storage", refused("a storage strategy other than INLINE", v -> v == Strategies.OPTION_A.storage()));
        si.put("execution", refused("an execution strategy other than DIRECT", v -> v == Strategies.OPTION_A.execution()));
        si.put("txLevel", refused("a transaction level other than SPEND", v -> v == Strategies.OPTION_A.txLevel()));
        m.put(Strategies.class, si);

        var oi = new LinkedHashMap<String, Rule>();
        oi.put("type", ok("the owned record, whose Aiken type is the binding's (owned)"));
        oi.put("simple", ok("the record's simple name (tag:<simple>)"));
        oi.put("components", nested());
        oi.put("holding", ok("its Holding constructor (Holding, or Holding_<simple> in a sealed Holding)"));
        oi.put("tag", ok("its Holding constructor's index"));
        oi.put("keyed", nested());
        m.put(ContractIR.OwnedIR.class, oi);
        var ki = new LinkedHashMap<String, Rule>();
        ki.put("keyField", ok("the key's field (check:keySigned)"));
        ki.put("keyIndex", ok("the key's field index (keyed.key_of, keyed.key_bound)"));
        ki.put("maxKeyBytes", ok("placed's bound and the envelope's fit (zeros of maxKeyBytes)"));
        ki.put("signedKey", ok("check:keySigned"));
        ki.put("cooldownMs", ok("keyed.link_upper's cooldown"));
        ki.put("windowMs", ok("keyed.link_upper's window"));
        ki.put("typeId", ok("the key tokens' typeId (keyed.key_id)"));
        ki.put("headTag", ok("Head_<T>'s constructor tag"));
        ki.put("nodeTag", ok("Keyed_<T>'s constructor tag"));
        ki.put("retiredTag", ok("Retired_<T>'s constructor tag"));
        m.put(ContractIR.KeyedIR.class, ki);
        var pu = new LinkedHashMap<String, Rule>();
        pu.put("kind", refused("this purpose", v -> List.of("WITHDRAW", "CERTIFY", "VOTE", "PROPOSE").contains(v)));
        pu.put("method", ok("the binding's handler function"));
        pu.put("args", nested());
        pu.put("hasCtx", ok("a withdrawal's ctx field and ctxOk"));
        pu.put("quorumKeys", ok("the purpose's quorum, paramsQuorum at create"));
        pu.put("quorumThreshold", ok("the threshold of the quorum checks"));
        pu.put("authorizedBy", ok("authorized_<i>, bound to the script info"));
        m.put(ContractIR.PurposeIR.class, pu);
        var iv = new LinkedHashMap<String, Rule>();
        iv.put("method", ok("invariant:<method>, the binding's invariant function"));
        iv.put("ownedType", ok("an owned invariant, on each new or continuing object of its type"));
        iv.put("takesParams", ok("the invariant's params argument"));
        m.put(ContractIR.InvariantIR.class, iv);
        var ri = new LinkedHashMap<String, Rule>();
        ri.put("name", ok("reads:<name>, the transition's argument of role reads"));
        ri.put("path", ok("the ForeignInstance field (state or params)"));
        ri.put("type", ok("the foreign state, whose Aiken type is the binding's (foreign)"));
        ri.put("fields", ok("foreign_state's field count"));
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

    // ------------------------------------------------------------------ the core check list (review V1, C8)

    /** The arms of an M1 contract's validator, from its State IR: create, burn, one per action and destroy. */
    static List<String> arms(ContractIR c) {
        var out = new ArrayList<String>(List.of(CREATE, BURN));
        if (c.hasMints()) out.add(BY_ACTION);
        if (c.migrate() != null) out.add(ADOPT);
        if (c.hasBatched()) out.addAll(List.of(CREATE_INTENT, BATCH, IN_BATCH, CANCEL_INTENT));
        for (TransitionIR t : c.ownedInits()) out.add("mint:" + t.variant());
        for (var o : c.keyedTypes()) if (!c.removals(o).isEmpty()) out.add("mint:Remove_" + o.simple());
        for (TransitionIR t : c.spendTransitions()) out.add("spend:" + t.variant());
        for (TransitionIR t : c.ownedSpendTransitions()) out.add("spend:" + t.variant());
        if (c.hasKeyed()) out.add(LINK);
        for (var pr : c.purposes()) out.add("purpose:" + pr.kind());
        return out;
    }

    /**
     * The checks every M1 arm must have, derived from the State IR independently of {@link ValidatorGenerator}'s recorder
     * (review V1): a recorded list that lacks one is a recorder bug, refused before anything is emitted. With operands
     * (V5): the lovelace and payable flag each check uses.
     */
    static List<String> core(ContractIR c, String arm) {
        var out = new ArrayList<String>(coreChecks(c, arm));
        out.addAll(mapsCore(c, arm));
        return out;
    }

    /**
     * M4: the MerkleMap checks of an arm (ValidatorGenerator's openAll/commitAll and the creations' commits): mapsCommitted
     * where a state or object with maps is made or continues, mapsOpened where one is spent. Keyed objects with maps have no
     * twin (not listed: their arm refuses the recorded check).
     */
    static List<String> mapsCore(ContractIR c, String arm) {
        if (arm.equals(CREATE)) return c.hasMaps() ? List.of("mapsCommitted") : List.of();
        for (TransitionIR t : c.ownedInits()) {
            if (arm.equals("mint:" + t.variant())) return !t.keyed() && c.ownedOf(t).hasMaps() ? List.of("mapsCommitted") : List.of();
        }
        var spendAll = new ArrayList<TransitionIR>(c.spendTransitions());
        spendAll.addAll(c.ownedSpendTransitions());
        for (TransitionIR t : spendAll) {
            if (!arm.equals("spend:" + t.variant()) || t.keyed()) continue;
            boolean maps = t.owned() ? c.ownedOf(t).hasMaps() : c.hasMaps();
            if (!maps) return List.of();
            return continuing(t) ? List.of("mapsOpened", "mapsCommitted") : List.of("mapsOpened");
        }
        return List.of();
    }

    private static List<String> coreChecks(ContractIR c, String arm) {
        if (arm.equals(BURN)) return List.of("onlyBurns");
        if (arm.equals(BY_ACTION)) return List.of("byAction");
        if (arm.equals(ADOPT)) return adoptCore(c);
        // ADR-0004: each batch arm is one JuLC function, recorded as one check (its conjuncts are untraced).
        if (arm.equals(CREATE_INTENT)) return List.of("createIntent");
        if (arm.equals(BATCH)) return List.of("batch");
        if (arm.equals(IN_BATCH)) return List.of("inBatch");
        if (arm.equals(CANCEL_INTENT)) return List.of("cancelIntent");
        if (arm.startsWith("purpose:")) return purposeCore(c, arm.substring(8));
        if (arm.equals(LINK)) return List.of("link");
        if (arm.startsWith("mint:Remove_")) {
            return List.of("remove", "check:distinct", "check:removedOk", "check:adjacent", "check:burnOk", "check:relinkOk", "check:burned");
        }
        for (TransitionIR t : c.ownedInits()) {
            if (arm.equals("mint:" + t.variant()) && t.keyed()) {
                // ADR-0016 D4a (ValidatorGenerator's insertObject): one helper conjunct, the ctx, the signed key, the outputs.
                var out = new ArrayList<String>(List.of("keyedInit", "check:insertOk"));
                if (t.hasCtx()) out.add("check:ctxOk");
                if (c.ownedOf(t).keyed().signedKey()) out.add("check:keySigned");
                out.addAll(ownedOutputCore(c, t.ownedType()));
                return out;
            }
            if (arm.equals("mint:" + t.variant()) && c.assetAware()) {
                // ValidatorGenerator's createObjectAssets: the plain checks (ctxOk only with a ctx), the funds offered, what
                // the method accepted, the output checks, then the datum and the exact value (with the accepted assets).
                var out = new ArrayList<String>(List.of("ownedInit", "check:seedSpent", "check:mintOk", "check:underInstance",
                        "check:shapeOk"));
                if (t.hasCtx()) out.add("check:ctxOk");
                if (ValidatorGenerator.takesAssets(t)) out.add("funds:offered");
                if (t.resultAccepted()) out.add("accepted");
                out.addAll(ownedOutputCore(c, t.ownedType()));
                out.addAll(List.of("check:datumOk", "check:valueOk"));
                return out;
            }
            if (arm.equals("mint:" + t.variant())) {
                var out = new ArrayList<String>(List.of("ownedInit", "check:seedSpent", "check:mintOk", "check:underInstance",
                        "check:shapeOk", "check:ctxOk", "check:datumOk", "check:valueOk"));
                out.addAll(ownedOutputCore(c, t.ownedType()));
                return out;
            }
        }
        if (c.assetAware()) return assetCore(c, arm);
        if (arm.equals(CREATE)) {
            TransitionIR i = c.init();
            var out = new ArrayList<String>(List.of("seedSpent", c.hasKeyed() ? "onesMinted" : "mintsExactlyOne", "uniqueOutput",
                    "stateAddress", "noRefScript", i.hasCtx() ? "ctxValid:0:" + pay(i) : "true", "run:" + i.method(), "datum", "datumFits",
                    "exactValue:" + (i.hasCtx() ? "minAda+received" : "minAda")));
            for (var o : c.keyedTypes()) out.add("head:" + o.simple());   // ADR-0016 D3: the list heads, minted with the instance
            out.addAll(outputCore(c));
            for (String pair : paramsQuorums(c)) out.add("paramsQuorum:" + pair);
            if (c.migrate() != null) out.add("seedNotPrior");
            return out;
        }
        var spendAll = new ArrayList<TransitionIR>(c.spendTransitions());
        spendAll.addAll(c.ownedSpendTransitions());
        for (TransitionIR t : spendAll) {
            if (!arm.equals("spend:" + t.variant())) continue;
            var out = new ArrayList<String>(List.of("ownInput", "instanceId"));
            if (t.keyed()) return keyedCore(c, t);
            if (t.owned()) {
                out.add("kind:object");
                if (c.sealedHolding()) out.add("tag:" + c.ownedOf(t).simple());
            } else {
                out.add("kind:instance");
            }
            out.add("inlineDatum");
            for (var rd : t.reads()) out.add("reads:" + rd.name());
            if (t.quorumKeys() != null) out.add("quorum:" + t.quorumKeys());
            for (String f : t.authorizedBy()) out.add("authorized:" + f);
            if (t.shared()) out.add("sharedState");
            if (t.moves()) out.addAll(List.of("into", "admittedBy"));
            if (t.admits()) {
                if (t.arriving() != null) out.add("arrivingValue");
                out.add("arrives");
            }
            boolean keeps = t.returns() == TransitionIR.Returns.STATE || t.returns() == TransitionIR.Returns.RESULT;
            if (keeps && t.owned()) out.add(t.moves() ? "datum:into" : "datum:holding");
            if (keeps && t.owned()) out.addAll(ownedOutputCore(c, t.ownedType()));
            if (keeps && !t.owned()) out.addAll(outputCore(c));
            if ((t.returns() == TransitionIR.Returns.RESULT || t.returns() == TransitionIR.Returns.SETTLE) && t.resultEvents()) out.add("events");
            for (String f : t.signedBy()) out.add("signed:" + f);
            for (String f : t.validAfter()) out.add("after:" + f);
            for (String f : t.validBefore()) out.add("before:" + f);
            String in = t.hasCtx() ? "in+received" : "in";
            if (t.hasCtx()) out.add("ctxValid:" + (t.destroys() ? "in" : "in-minAda") + ":" + pay(t));
            out.add("run:" + t.method());
            switch (t.returns()) {
                case STATE -> out.add("continues:" + in);
                case RESULT -> out.addAll(List.of(t.resultPayouts() ? "payouts:result" : "payouts:none", "continues:" + in + "-payouts", "paid"));
                case PAYOUTS -> out.addAll(List.of(t.migrateTo() != null ? "migrated" : "allocated:" + in, "burned", "paid"));
                case SETTLE -> out.addAll(List.of(t.resultPayouts() ? "payouts:result" : "payouts:none", "allocated:" + in, "burned", "paid"));
            }
            return out;
        }
        throw new IllegalStateException("JOUST internal error: no arm " + arm);
    }

    /**
     * The checks of an asset-aware contract's arms (ADR-0007, ADR-0026 M2; ValidatorGenerator's createAssets and
     * transitionAssets): the lifecycle token, the method's funds, and the settlement as its parts, each with its operands.
     */
    static List<String> assetCore(ContractIR c, String arm) {
        if (arm.equals(CREATE)) {
            TransitionIR i = c.init();
            var out = new ArrayList<String>(List.of("assets", "seedSpent", "mintsExactlyOne", "uniqueOutput", "stateAddress", "noRefScript"));
            if (c.migrate() != null) out.add("seedNotPrior");
            if (i.hasCtx()) out.add("ctxValid:0:" + pay(i));
            if (ValidatorGenerator.takesAssets(i)) out.add("funds:offered");
            out.add("run:" + i.method());
            if (i.resultAccepted()) out.add("accepted");
            out.addAll(List.of("datum", "datumFits"));
            out.addAll(outputCore(c));
            for (String pair : paramsQuorums(c)) out.add("paramsQuorum:" + pair);
            out.add("valueExact:" + (i.hasCtx() ? "minAda+received" : "minAda") + (i.resultAccepted() ? "+accepted" : ""));
            return out;
        }
        var spendAll = new ArrayList<TransitionIR>(c.spendTransitions());
        spendAll.addAll(c.ownedSpendTransitions());
        for (TransitionIR t : spendAll) {
            if (!arm.equals("spend:" + t.variant())) continue;
            var out = new ArrayList<String>(List.of("ownInput", "lifecycleToken"));
            if (t.owned()) {
                // ADR-0012 in an asset-aware contract (ValidatorGenerator's transitionAssets on an owned method): the object's
                // kind and Holding tag (the dispatch), its @Shared state and its move checks, as in the lovelace arm.
                out.add("kind:object");
                if (c.sealedHolding()) out.add("tag:" + c.ownedOf(t).simple());
            } else {
                out.add("kind:instance");
            }
            out.addAll(List.of("inlineDatum", "assets"));
            for (var rd : t.reads()) out.add("reads:" + rd.name());
            for (String f : t.signedBy()) out.add("signed:" + f);
            for (String f : t.validAfter()) out.add("after:" + f);
            for (String f : t.validBefore()) out.add("before:" + f);
            if (t.hasCtx()) out.add("ctxValid:" + (t.destroys() ? "in" : "in-minAda") + ":" + pay(t));
            if (t.quorumKeys() != null) out.add("quorum:" + t.quorumKeys());
            for (String f : t.authorizedBy()) out.add("authorized:" + f);
            if (t.shared()) out.add("sharedState");
            if (t.moves()) out.addAll(List.of("into", "admittedBy"));
            if (t.admits()) {
                if (t.arriving() != null) out.add("arrivingValue");
                out.add("arrives");
            }
            if (ValidatorGenerator.takesAssets(t)) out.add("funds:offered");
            if (t.hasFunds() && t.receives()) out.add("funds:depositsIn");
            out.add("run:" + t.method());
            if (t.migrateTo() != null) {
                // I41: a migrating destroy moves the instance into its successor, without a settlement (MS1).
                out.addAll(List.of("migrated", "burned", "paid"));
                return out;
            }
            if (continuing(t)) out.addAll(t.owned() ? ownedOutputCore(c, t.ownedType()) : outputCore(c));
            if (settles(t) && t.resultEvents()) out.add("events");
            out.add("settle:" + (t.destroys() ? "destroy" : "continue") + ":" + (t.hasCtx() ? "received" : "0"));
            out.add("payouts:" + (t.returns() == TransitionIR.Returns.PAYOUTS || t.resultPayouts() ? "result" : "none"));
            if (c.hasSends()) out.add("sends:" + (t.resultSends() ? "result" : "none"));
            if (c.hasMints()) out.add("mint:" + (t.resultMint() ? "result" : "none"));
            if (anyAccepts(c)) out.add("accepted:" + (t.resultAccepted() ? "result" : "none"));
            if (c.hasDeposits()) out.add("deposits:" + (t.resultDeposits() ? "result" : "none"));
            if (c.hasReceives()) out.add("receives:" + (t.receives() ? "in" : "refuse"));
            return out;
        }
        throw new IllegalStateException("JOUST internal error: no arm " + arm);
    }

    /**
     * The checks of MINT Adopt (ADR-0011 D4, I41; ValidatorGenerator's adoptMethod): the prior instance (its token, address,
     * shape and burn), the new token and output, the ctx, the adopted state's datum and value, its output checks and the
     * params' quorums.
     */
    static List<String> adoptCore(ContractIR c) {
        TransitionIR t = c.migrate();
        var out = new ArrayList<String>(List.of("adopt", "check:priorOk", "check:shapeOk", "check:priorBurned", "check:mintOk",
                "check:addressOk"));
        if (t.hasCtx()) out.add("check:ctxOk");
        out.addAll(List.of("check:datumOk", "check:valueOk"));
        out.addAll(outputCore(c));
        for (String pair : paramsQuorums(c)) out.add("paramsQuorum:" + pair);
        return out;
    }

    /**
     * The checks of a purpose handler (ADR-0010; ValidatorGenerator's purposeEntrypoints): the purpose's marker and amount
     * (a withdrawal), its ctx, quorum and governors, then what the handler answers.
     */
    static List<String> purposeCore(ContractIR c, String kind) {
        var pr = c.purpose(kind).orElseThrow(() -> new IllegalStateException("JOUST internal error: no purpose " + kind));
        var out = new ArrayList<String>(List.of("purpose:" + kind.toLowerCase(java.util.Locale.ROOT)));
        if (kind.equals("PROPOSE")) return out;
        if (kind.equals("WITHDRAW")) {
            out.addAll(List.of("check:marked", "check:amountOk"));
            if (pr.hasCtx()) out.add("check:ctxOk");
        }
        if (pr.quorumKeys() != null) out.add("check:quorum");
        for (int i = 0; i < pr.authorizedBy().size(); i++) out.add("check:authorized_" + i);
        switch (kind) {
            case "WITHDRAW" -> out.addAll(List.of("check:allocated", "check:sent"));
            case "CERTIFY" -> out.add("check:allowed");
            case "VOTE" -> out.addAll(List.of("check:any", "check:all"));
            default -> throw new IllegalStateException("JOUST internal error: the purpose " + kind);
        }
        return out;
    }

    /** Some transition returns {@code accepted} (ValidatorGenerator's anyAccepts). */
    static boolean anyAccepts(ContractIR c) {
        return c.allTransitions().stream().anyMatch(TransitionIR::resultAccepted);
    }

    /**
     * Whether any transition returns sends. JuLC's settle takes sends whenever the contract has sends, deposits or receives
     * ({@code hasSends}); where no transition returns any, every arm passes none, and the sends part of the settlement
     * (the total, its subtraction, {@code sendsClaimed}) is the identity and true: the Aiken settle leaves it out, and
     * the arms' {@code sends:none} checks hold as they stand.
     */
    static boolean anySends(ContractIR c) {
        return c.allTransitions().stream().anyMatch(TransitionIR::resultSends);
    }

    /**
     * The checks of a state the validator accepts as an output (ADR-0009 I32, I34; ValidatorGenerator's outputChecks):
     * each invariant of the state, and each quorum shape kept in the state.
     */
    static List<String> outputCore(ContractIR c) {
        var out = new ArrayList<String>();
        for (var inv : c.invariants()) if (inv.ownedType() == null) out.add("invariant:" + inv.method());
        for (String pair : stateQuorums(c)) out.add("quorumShape:" + pair);
        return out;
    }

    /**
     * The checks of owned type {@code type} on each new or continuing object of it (ADR-0012 D4; ValidatorGenerator's
     * outputChecks): its invariants, then the quorum shapes its methods keep in it.
     */
    static List<String> ownedOutputCore(ContractIR c, String type) {
        var out = new ArrayList<String>();
        for (var inv : c.invariants()) if (type.equals(inv.ownedType())) out.add("invariant:" + inv.method());
        for (String pair : ownedQuorums(c, type)) out.add("quorumShape:" + pair);
        return out;
    }

    /** The quorums owned type {@code type}'s methods keep in it, as {@code <keys>,<threshold>} pairs, each once (outputChecks). */
    static List<String> ownedQuorums(ContractIR c, String type) {
        var out = new LinkedHashSet<String>();
        for (var t : c.allTransitions()) {
            if (t.quorumKeys() != null && type.equals(t.ownedType()) && !t.quorumKeys().startsWith("params.")) {
                out.add(t.quorumKeys() + "," + t.quorumThreshold());
            }
        }
        return List.copyOf(out);
    }

    /**
     * The checks of a keyed node's action or destroy (ADR-0016 D5, D6, D10; ValidatorGenerator's transition and
     * keyedTransition): the dispatch's (kind:node), the shared ones, then per result the helper conjuncts. No run:
     * identifier: the keyed arm records none.
     */
    static List<String> keyedCore(ContractIR c, TransitionIR t) {
        var o = c.ownedOf(t);
        var out = new ArrayList<String>(List.of("ownInput", "instanceId", "kind:node:" + o.simple(), "inlineDatum"));
        for (var rd : t.reads()) out.add("reads:" + rd.name());
        for (String f : t.signedBy()) out.add("signed:" + f);
        for (String f : t.validAfter()) out.add("after:" + f);
        for (String f : t.validBefore()) out.add("before:" + f);
        if (t.hasCtx()) out.add("ctxValid:" + (t.destroys() && !t.retire() ? "in" : "in-minAda") + ":" + pay(t));
        if (t.quorumKeys() != null) out.add("quorum:" + t.quorumKeys());
        for (String f : t.authorizedBy()) out.add("authorized:" + f);
        if (t.shared()) out.add("sharedState");
        switch (t.returns()) {
            case STATE -> out.add("check:continues");
            case RESULT -> out.addAll(List.of("check:continues", "check:paid"));
            default -> out.addAll(t.retire() ? List.of("check:allocated", "check:paid", "check:continues")
                    : List.of("check:bound", "check:allocated", "check:burned", "check:paid", "check:viaRemove"));
        }
        if (continuing(t)) out.addAll(ownedOutputCore(c, t.ownedType()));
        if (t.resultEvents()) out.add("events");
        return out;
    }

    /**
     * The quorums kept in the state, as {@code <keys>,<threshold>} pairs, each once, in first-use order (ValidatorGenerator's
     * outputChecks): two thresholds over the same keys are two shape checks (review C1 on #238).
     */
    static List<String> stateQuorums(ContractIR c) {
        var out = new LinkedHashSet<String>();
        for (var t : c.allTransitions()) {
            if (t.quorumKeys() != null && t.ownedType() == null && !t.quorumKeys().startsWith("params.")) {
                out.add(t.quorumKeys() + "," + t.quorumThreshold());
            }
        }
        return List.copyOf(out);
    }

    /** The quorums of the params (checked at create), as {@code <keys>,<threshold>} pairs (paramsQuorumChecks). */
    static List<String> paramsQuorums(ContractIR c) {
        var out = new LinkedHashSet<String>();
        for (var t : c.allTransitions()) {
            if (t.quorumKeys() != null && t.quorumKeys().startsWith("params.")) out.add(t.quorumKeys() + "," + t.quorumThreshold());
        }
        for (var pr : c.purposes()) {
            if (pr.quorumKeys() != null) out.add(pr.quorumKeys() + "," + pr.quorumThreshold());
        }
        return List.copyOf(out);
    }

    /** The roles the twins cover: an identifier of one of them is checked against the core exactly. */
    private static final List<String> ROLES = List.of("seedSpent", "mintsExactlyOne", "uniqueOutput", "stateAddress", "noRefScript",
            "true", "datum", "datumFits", "onlyBurns", "ownInput", "instanceId", "kind:instance", "inlineDatum", "burned", "paid",
            "payouts:result", "payouts:none", "events", "assets", "mapsOpened", "mapsCommitted", "lifecycleToken", "accepted", "byAction", "funds:offered",
            "funds:depositsIn", "purpose:withdraw", "purpose:certify", "purpose:vote", "purpose:propose", "check:marked",
            "check:amountOk", "check:ctxOk", "check:quorum", "check:allocated", "check:sent", "check:allowed", "check:any", "check:all",
            "ownedInit", "check:seedSpent", "check:mintOk", "check:underInstance", "check:shapeOk", "check:datumOk", "check:valueOk",
            "kind:object", "sharedState", "datum:holding", "datum:into", "into", "admittedBy", "arrivingValue", "arrives",
            "adopt", "check:priorOk", "check:priorBurned", "check:addressOk", "seedNotPrior", "migrated",
            "createIntent", "batch", "inBatch", "cancelIntent", "onesMinted", "keyedInit", "remove", "link", "check:insertOk",
            "check:keySigned", "check:distinct", "check:removedOk", "check:adjacent", "check:burnOk", "check:relinkOk", "check:burned",
            "check:continues", "check:paid", "check:allocated", "check:bound", "check:viaRemove");
    private static final List<String> ROLE_PREFIXES = List.of("ctxValid:", "exactValue:", "continues:", "allocated:", "run:", "signed:",
            "after:", "before:", "reads:", "quorum:", "authorized:", "invariant:", "quorumShape:", "paramsQuorum:", "valueExact:",
            "settle:", "sends:", "mint:", "accepted:", "deposits:", "receives:", "check:authorized_", "tag:", "head:", "kind:node:");

    private static boolean knownRole(String id) {
        if (ROLES.contains(id)) return true;
        for (String p : ROLE_PREFIXES) if (id.startsWith(p)) return true;
        return false;
    }

    private static String pay(TransitionIR t) {
        return t.payable() ? "payable" : "fixed";
    }

    static final String CREATE = "mint:CreateInstance";
    static final String BURN = "mint:BurnInstance";
    static final String BY_ACTION = "mint:ByAction";
    static final String ADOPT = "mint:Adopt";
    static final String CREATE_INTENT = "mint:CreateIntent";
    static final String BATCH = "spend:Batch";
    static final String IN_BATCH = "spend:InBatch";
    static final String CANCEL_INTENT = "spend:CancelIntent";
    static final String LINK = "spend:Link";

    /** Refuses a recorded list whose arms are not exactly the contract's, or that lacks a core check (internal errors). */
    private void checkRecorded() {
        var arms = arms(c);
        for (var e : recorded.entrySet()) {
            if (!arms.contains(e.getKey())) {
                var cs = e.getValue();
                throw new AikenException(UNSUPPORTED, "the validator arm " + e.getKey() + " (check " + (cs.isEmpty() ? "?" : cs.get(0).id())
                        + ") is not supported by the Aiken backend yet; build with onchain = julc");
            }
        }
        for (String arm : arms) {
            var cs = recorded.get(arm);
            if (cs == null || cs.isEmpty()) {
                throw new IllegalStateException("JOUST internal error (ADR-0026 I3): the JuLC validator records no checks for " + arm);
            }
            var ids = new LinkedHashSet<String>();
            for (var ch : cs) ids.add(ch.id());
            var core = core(c, arm);
            var missing = new ArrayList<String>();
            for (String k : core) if (!ids.contains(k)) missing.add(k);
            if (!missing.isEmpty()) {
                throw new IllegalStateException("JOUST internal error (ADR-0026 I3): the JuLC validator's check list for " + arm + " lacks "
                        + missing + " (recorded: " + ids + ")");
            }
            // Exactly the core: a check of a known role beyond it (another operand, a second ctxValid) conflicts with the IR
            // (review C14). An identifier of no known role is left to the emission, which refuses it (JSC1400).
            for (String id : ids) {
                if (!core.contains(id) && knownRole(id)) {
                    throw new IllegalStateException("JOUST internal error (ADR-0026 I3): the JuLC validator's check list for " + arm
                            + " has " + id + ", which the State IR does not call for (it calls for " + core + ")");
                }
            }
        }
    }

    // ------------------------------------------------------------------ the validator

    /** The Aiken constructor of a spend call: {@code Call<Variant>} (review C7: never a prelude or library constructor). */
    private String ctor(TransitionIR t) {
        if (t.kind() == TransitionIR.Kind.OWNED_INIT) return initCtor(t);
        return "Call" + t.variant();
    }

    /** The Aiken constructor of an object's creation in Lifecycle: {@code Init<Variant>}. */
    private static String initCtor(TransitionIR t) {
        return "Init" + t.variant();
    }

    /**
     * The Aiken constructor of a batched action's intent: {@code Intent_<Variant>} (JuLC's record is {@code <Variant>Intent}).
     * #262 C304: the generated constructors come from mutually disjoint namespaces, {@code Call<V>}, {@code Init<V>} and
     * {@code Intent_<V>} (a variant is capitalised and has no underscore), none of them a fixed name (CreateIntent,
     * IntentCall, Head_T, …) nor a declared one (no declared name has an underscore, JSC0206). {@code <V>Intent} was not:
     * an action {@code fooIntent} (CallFooIntent) beside a batched {@code callFoo} (CallFooIntent).
     */
    private static String intentCtor(TransitionIR t) {
        return "Intent_" + t.variant();
    }

    /** The Aiken type of an owned record (the binding's owned entry). */
    private String ownedType(ContractIR.OwnedIR o) {
        for (var bo : b.owned()) if (bo.java().equals(o.type())) return bo.type();
        throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + b.contract() + " has no owned record " + o.type());
    }

    /** {@code Holding { instance: <instance>, value: <value> }} (or the owned type's sealed constructor) as an expression. */
    private String holdingOf(TransitionIR t, String instance, String value) {
        var o = c.ownedOf(t);
        return (c.sealedHolding() ? o.holding() : "Holding") + " { instance: " + instance + ", value: " + value + " }";
    }

    /** Names the contract's types module may define, which a generated name must not shadow. */
    private Set<String> contractNames() {
        var names = new LinkedHashSet<String>(b.fields().keySet());
        for (var v : b.variants()) {
            names.add(v.type());
            names.add(v.constructor());
        }
        for (String expr : b.types().values()) {
            Matcher m = TYPE_NAME.matcher(expr);
            while (m.find()) names.add(m.group());
        }
        return names;
    }

    private Output render() {
        String name = b.validatorName();
        var spend = callsOrder();
        if (c.hasKeyed() && c.assetAware()) {
            // JuLC's isReserved counts 0x4B (keyed) tokens in a keyed contract; joust/value's reserved does not, so its
            // mintable, onlyBurns and lifecycle-token twins would differ (ADR-0016 with ADR-0007). Not built yet.
            throw new AikenException(UNSUPPORTED, "keyed objects in an asset-aware contract (" + c.name() + "; ADR-0026 M3) are not"
                    + " supported by the Aiken backend yet; build with onchain = julc");
        }
        // ADR-0026 r28 (M4b, item 7): a contract without actions or destroys (an init and views) has no Calls, and JuLC's
        // validator no SPEND entrypoint: its dispatch fails every spend at the purpose tag (spendless()).
        boolean spendless = spend.isEmpty() && !c.hasBatched() && !c.hasKeyed();
        checkRecorded();
        var taken = contractNames();
        for (TransitionIR t : spend) {
            if (taken.contains(ctor(t))) {
                throw new AikenException(UNSUPPORTED, "the Aiken redeemer constructor " + ctor(t) + " of " + t.method() + " collides with"
                        + " a type of " + c.name() + "; rename one, or build with onchain = julc");
            }
        }
        for (TransitionIR t : c.ownedInits()) {
            if (taken.contains(initCtor(t))) {
                throw new AikenException(UNSUPPORTED, "the Aiken redeemer constructor " + initCtor(t) + " of " + t.method() + " collides"
                        + " with a type of " + c.name() + "; rename one, or build with onchain = julc");
            }
        }
        if (c.hasBatched()) {
            var names = new ArrayList<String>(List.of("CreateIntent", "Intent", "IntentCall", "Batch", "InBatch", "CancelIntent"));
            for (String n : names) {
                if (taken.contains(n)) {
                    throw new AikenException(UNSUPPORTED, "the Aiken intent type or constructor " + n + " collides with a type of " + c.name()
                            + "; rename it, or build with onchain = julc");
                }
            }
        }
        if (c.migrate() != null && taken.contains("Adopt")) {
            throw new AikenException(UNSUPPORTED, "the Aiken redeemer constructor Adopt of " + c.migrate().method() + " collides with a"
                    + " type of " + c.name() + "; rename it, or build with onchain = julc");
        }
        if (c.hasKeyed()) {
            var names = new ArrayList<String>(List.of("Link"));
            for (var o : c.keyedTypes()) names.addAll(List.of("Head_" + o.simple(), "Retired_" + o.simple(), "Remove_" + o.simple()));
            for (String n : names) {
                if (taken.contains(n)) {
                    throw new AikenException(UNSUPPORTED, "the Aiken keyed type or constructor " + n + " collides with a type of " + c.name()
                            + "; rename it, or build with onchain = julc");
                }
            }
        }
        for (var o : c.owned()) {
            if (taken.contains("Holding") || taken.contains(o.holding())) {
                throw new AikenException(UNSUPPORTED, "the Aiken datum type " + o.holding() + " collides with a type of " + c.name()
                        + "; rename it, or build with onchain = julc");
            }
        }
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
        types.append("  BurnInstance\n");
        for (TransitionIR t : c.ownedInits()) {
            // ADR-0003: an object's creation spends `seed` under an existing instance (Lifecycle.<Variant>); a keyed one
            // (ADR-0016 D4) is inserted after its anchor, which is spent with Link.
            var fs = new ArrayList<String>(t.keyed() ? List.of("instance: ByteArray", "anchor: OutputReference")
                    : List.of("seed: OutputReference", "instance: ByteArray"));
            fs.addAll(fieldDecls(t));
            types.append("  ").append(initCtor(t)).append(" { ").append(String.join(", ", fs)).append(" }\n");
        }
        for (var o : c.keyedTypes()) {
            // ADR-0016 D5: removes node `removed`; its predecessor `anchor`, spent with Link, is relinked.
            if (!c.removals(o).isEmpty()) types.append("  Remove_").append(o.simple()).append(" { anchor: OutputReference, removed: OutputReference }\n");
        }
        if (c.hasBatched()) types.append("  CreateIntent { seed: OutputReference, intent: Intent }\n");
        if (c.hasMints()) types.append("  ByAction { by: OutputReference }\n");
        if (c.migrate() != null) {
            // ADR-0011 D4: adopts an instance of the previous version; the seed is its state UTxO, whose token burns.
            var fs = new ArrayList<String>(List.of("seed: OutputReference"));
            fs.addAll(fieldDecls(c.migrate()));
            types.append("  Adopt { ").append(String.join(", ", fs)).append(" }\n");
        }
        types.append("}\n\n");
        if (!c.owned().isEmpty()) {
            types.append("/// An owned object's datum (").append(c.validatorName()).append(".Holding): its instance and its value (ADR-0003 D2)")
                    .append(c.sealedHolding() ? ", one constructor per\n/// owned type, in @Owned order (ADR-0012).\n" : ".\n");
            if (c.sealedHolding()) {
                types.append("pub type Holding {\n");
                int tag = 0;
                for (var o : c.owned()) {
                    if (o.isKeyed()) {
                        // ADR-0016 D2: the list head (key ""), the live node and the retired node, at consecutive tags.
                        var kd = o.keyed();
                        if (kd.headTag() != tag || kd.nodeTag() != tag + 1 || kd.retiredTag() != tag + 2 || o.tag() != tag + 1) {
                            throw new IllegalStateException("JOUST internal error: the Holding tags of " + o.type() + " are not " + tag + "-" + (tag + 2));
                        }
                        types.append("  Head_").append(o.simple()).append(" { instance: ByteArray, next: ByteArray, linked_at: Int }\n");
                        types.append("  ").append(o.holding()).append(" { instance: ByteArray, next: ByteArray, linked_at: Int, value: ")
                                .append(type(ownedType(o))).append(" }\n");
                        types.append("  Retired_").append(o.simple()).append(" { instance: ByteArray, next: ByteArray, linked_at: Int, key: ByteArray }\n");
                        tag += 3;
                        continue;
                    }
                    if (o.tag() != tag) throw new IllegalStateException("JOUST internal error: the Holding tag of " + o.type() + " is " + o.tag());
                    types.append("  ").append(o.holding()).append(" { instance: ByteArray, value: ").append(type(ownedType(o))).append(" }\n");
                    tag++;
                }
                types.append("}\n\n");
            } else {
                types.append("pub type Holding {\n  instance: ByteArray,\n  value: ").append(type(ownedType(c.owned().get(0)))).append(",\n}\n\n");
            }
        }
        // No Calls without a spend call: Aiken declares no empty type (spendless()).
        if (!spendless) {
            types.append("/// The spend redeemer (").append(c.validatorName())
                    .append(".Calls): one constructor per action and destroy, in declaration order (Call<record>).\n");
            types.append("pub type Calls {\n");
            for (TransitionIR t : spend) {
                var fs = fieldDecls(t);
                types.append("  ").append(ctor(t));
                if (!fs.isEmpty()) types.append(" { ").append(String.join(", ", fs)).append(" }");
                types.append("\n");
            }
            if (c.hasBatched()) {
                // ADR-0004 D3: after every action and destroy, in ValidatorGenerator's order.
                types.append("  Batch { valid_from: Int, valid_to: Int }\n  InBatch\n  CancelIntent\n");
            }
            // ADR-0016 I48: a keyed neighbour spent by a structural operation (after every action and destroy).
            if (c.hasKeyed()) types.append("  Link\n");
            types.append("}\n\n");
        }
        if (c.hasBatched()) types.append(intentTypes());
        var withdraw = c.purpose("WITHDRAW").orElse(null);
        if (withdraw != null) {
            var fs = new ArrayList<String>(List.of("marker: Int", "amount: Int"));
            for (ParamIR a : withdraw.args()) {
                var bp = purposeParam(withdraw, a.name());
                fs.add(label(bp) + ": " + type(bp.type()));
            }
            if (withdraw.hasCtx()) fs.add("ctx: " + type("Ctx"));
            types.append("/// The withdraw redeemer (").append(c.validatorName()).append(".Rewards); its leading marker (74) means it never\n")
                    .append("/// reads as Approvals (ADR-0010 r2).\n");
            types.append("pub type Rewards {\n  Rewards { ").append(String.join(", ", fs)).append(" }\n}\n\n");
        }

        // ---- arms
        int header = body.length();
        body.append("  mint(redeemer: Lifecycle, policy: PolicyId, self: Transaction) {\n");
        body.append("    when redeemer is {\n");
        body.append(indent(createArm(init), 6));
        body.append("      BurnInstance -> {\n").append(indent(burnArm(), 8)).append("      }\n");
        for (TransitionIR t : c.ownedInits()) {
            body.append(indent(t.keyed() ? insertArm(t) : c.assetAware() ? createObjectArmAssets(t) : createObjectArm(t), 6));
        }
        for (var o : c.keyedTypes()) if (!c.removals(o).isEmpty()) body.append(indent(removeArm(o), 6));
        if (c.hasBatched()) body.append(indent(createIntentArm(), 6));
        if (c.hasMints()) body.append("      ByAction { by } -> {\n").append(indent(byActionArm(), 8)).append("      }\n");
        if (c.migrate() != null) body.append(indent(adoptArm(c.migrate()), 6));
        body.append("    }\n  }\n\n");
        body.append(indent(spendless ? spendless() : spendHandler(spend), 2));
        body.append(purposeHandlers());
        if (governedElse != null) {
            // The purpose arms with governors read the script info from the context (review r3 C15); the fallback fails on
            // any other purpose, as JuLC's dispatch does.
            body.append("\n").append(indent(governedElse, 2));
        } else if (c.purposes().size() < 4) {
            // Every other purpose fails, as JuLC's dispatch does; Aiken refuses a fallback after all six handlers.
            body.append("\n  else(_) {\n    fail\n  }\n");
        }
        body.append("}\n");
        // With @Params (ADR-0009 D1): the validator's one parameter, applied at deployment as JuLC's PARAMS is; unused, it is
        // still applied (the script hash depends on it), named `_params` (aiken build -D denies an unused variable).
        String validatorParams = "";
        if (c.hasParams()) {
            if (b.params() == null) throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + b.contract()
                    + " has no params type");
            validatorParams = "(" + (used.contains("params") ? "" : "_") + "params: " + type(b.params().type()) + ")";
        }
        body.insert(header, "validator " + validatorId(name) + validatorParams + " {\n");

        // ---- constants: those the arms emitted (aiken build -D denies an unused one; review V6)
        var consts = new StringBuilder();
        if (used.contains("min_ada")) {
            consts.append("/// The min-ADA deposit the state UTxO holds (").append(c.validatorName()).append(".MIN_ADA).\nconst min_ada = ")
                    .append(c.minAda()).append("\n\n");
        }
        if (used.contains("max_datum_bytes")) {
            consts.append("/// The largest serialised state the validator accepts (MAX_DATUM_BYTES).\nconst max_datum_bytes = ")
                    .append(c.maxDatumBytes()).append("\n\n");
        }
        if (used.contains("max_validity_ms")) {
            consts.append("/// The widest validity interval a Ctx-reading call may use (MAX_VALIDITY_MS).\nconst max_validity_ms = ")
                    .append(c.maxValidityMs()).append("\n\n");
        }
        if (used.contains("joust_verifiers")) {
            consts.append("/// JOUST's shared verifiers (MapVerifier, OutputVerifier), which approve anything, so never an authorization.\n")
                    .append("const joust_verifiers: List<ByteArray> =\n  [\n    #\"").append(MapVerifierInfo.hashHex()).append("\",\n    #\"")
                    .append(MapVerifierInfo.hashHex("OutputVerifier")).append("\",\n  ]\n\n");
        }
        if (used.contains("output_verifier")) {
            consts.append("/// JOUST's OutputVerifier: its Rewarding redeemer is the output registry (sends and deposits, ADR-0007 D5).\n")
                    .append("const output_verifier: ByteArray =\n  #\"").append(MapVerifierInfo.hashHex("OutputVerifier")).append("\"\n\n");
        }
        if (used.contains("map_verifier")) {
            consts.append("/// JOUST's MapVerifier (ADR-0002 D9): its Rewarding redeemer holds every MerkleMap claim of the transaction.\n")
                    .append("const map_verifier: ByteArray =\n  #\"").append(MapVerifierInfo.hashHex()).append("\"\n\n");
        }
        if (used.contains("j__settle")) consts.append(settleFn());
        if (used.contains("j__batch")) consts.append(batchFns());
        consts.append(keyedFns());
        if (used.contains("j__bool")) {
            consts.append("/// True, after the Bool `b` is evaluated: a check expected with it is computed where it is written, at the cost of\n")
                    .append("/// one builtin, as the JuLC validator computes its locals (I8 order).\n")
                    .append("fn j__bool(b: Bool) -> Bool {\n  builtin.if_then_else(b, True, True)\n}\n\n");
        }
        if (used.contains("j__prior_credential")) {
            consts.append("/// The credential of a migrate's prior output: its address's field 0, read by position (the address's tag unread),\n")
                    .append("/// as JuLC's AddressLib reads prior.address() behind priorOk's length test.\n")
                    .append("fn j__prior_credential(o: Output) -> Data {\n  let address: Data = o.address\n")
                    .append("  builtin.head_list(builtin.snd_pair(builtin.un_constr_data(address)))\n}\n\n");
        }
        if (used.contains("j__seq")) {
            consts.append("/// True, after `x` is evaluated: a binding expected with it is computed where it is written, at a constant cost\n")
                    .append("/// (the value is wrapped as Data, never walked), as the JuLC validator computes its locals (I8 order).\n")
                    .append("fn j__seq(x: Data) -> Bool {\n  builtin.choose_data(x, True, True, True, True, True)\n}\n\n");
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

        // I3: over every arm recorded or emitted, the emitted checks equal the recorded ones, as a set.
        var all = new LinkedHashSet<String>(recorded.keySet());
        all.addAll(emitted.keySet());
        for (String arm : all) {
            var want = new TreeSet<String>();
            for (var ch : recorded.getOrDefault(arm, List.of())) want.add(ch.id());
            var got = new TreeSet<>(emitted.getOrDefault(arm, List.of()));
            if (want.isEmpty() || !want.equals(got)) {
                throw new IllegalStateException("JOUST internal error (ADR-0026 I3): the Aiken arm " + arm + " emitted " + got
                        + ", the JuLC validator records " + want);
            }
        }
        var em = new LinkedHashMap<String, List<String>>();
        emitted.forEach((k, v) -> em.put(k, List.copyOf(v)));
        var lifecycle = new ArrayList<>(List.of(new AikenWireCheck.OwnedCtor("CreateInstance", "CreateInstance", owned(init, true)),
                new AikenWireCheck.OwnedCtor("BurnInstance", "BurnInstance", List.of())));
        for (TransitionIR t : c.ownedInits()) {
            var seed = new AikenWireCheck.OwnedField("seed", "seed", "OutputReference");
            var inst = new AikenWireCheck.OwnedField("instance", "instance", "ByteArray");
            var fs = new ArrayList<AikenWireCheck.OwnedField>(t.keyed()
                    ? List.of(inst, new AikenWireCheck.OwnedField("anchor", "anchor", "OutputReference")) : List.of(seed, inst));
            fs.addAll(owned(t, false));
            lifecycle.add(new AikenWireCheck.OwnedCtor(t.variant(), initCtor(t), List.copyOf(fs)));
        }
        for (var o : c.keyedTypes()) {
            if (c.removals(o).isEmpty()) continue;
            lifecycle.add(new AikenWireCheck.OwnedCtor("Remove_" + o.simple(), "Remove_" + o.simple(), List.of(
                    new AikenWireCheck.OwnedField("anchor", "anchor", "OutputReference"),
                    new AikenWireCheck.OwnedField("removed", "removed", "OutputReference"))));
        }
        if (c.hasBatched()) {
            lifecycle.add(new AikenWireCheck.OwnedCtor("CreateIntent", "CreateIntent", List.of(new AikenWireCheck.OwnedField("seed", "seed",
                    "OutputReference"), new AikenWireCheck.OwnedField("intent", "intent", "Intent"))));
        }
        if (c.hasMints()) {
            lifecycle.add(new AikenWireCheck.OwnedCtor("ByAction", "ByAction", List.of(new AikenWireCheck.OwnedField("by", "by", "OutputReference"))));
        }
        if (c.migrate() != null) lifecycle.add(new AikenWireCheck.OwnedCtor("Adopt", "Adopt", owned(c.migrate(), true)));
        var calls = new ArrayList<AikenWireCheck.OwnedCtor>();
        for (TransitionIR t : spend) calls.add(new AikenWireCheck.OwnedCtor(t.variant(), ctor(t), owned(t, false)));
        var extra = new LinkedHashMap<String, List<AikenWireCheck.OwnedCtor>>();
        if (c.hasBatched()) {
            calls.add(new AikenWireCheck.OwnedCtor("Batch", "Batch", List.of(new AikenWireCheck.OwnedField("validFrom", "valid_from", "Int"),
                    new AikenWireCheck.OwnedField("validTo", "valid_to", "Int"))));
            calls.add(new AikenWireCheck.OwnedCtor("InBatch", "InBatch", List.of()));
            calls.add(new AikenWireCheck.OwnedCtor("CancelIntent", "CancelIntent", List.of()));
            extra.put("Intent", List.of(new AikenWireCheck.OwnedCtor("Intent", "Intent", List.of(
                    new AikenWireCheck.OwnedField("instance", "instance", "ByteArray"), new AikenWireCheck.OwnedField("owner", "owner", "ByteArray"),
                    new AikenWireCheck.OwnedField("refund", "refund", "Address"), new AikenWireCheck.OwnedField("deadline", "deadline", "Int"),
                    new AikenWireCheck.OwnedField("received", "received", "Int"), new AikenWireCheck.OwnedField("call", "call", "IntentCall")))));
            var ic = new ArrayList<AikenWireCheck.OwnedCtor>();
            for (TransitionIR t : c.batched()) {
                var fs = new ArrayList<AikenWireCheck.OwnedField>();
                for (ParamIR p : t.params()) {
                    var bp = param(t, p.name());
                    fs.add(new AikenWireCheck.OwnedField(p.name(), label(bp), bp.type()));
                }
                ic.add(new AikenWireCheck.OwnedCtor(t.intentVariant(), intentCtor(t), List.copyOf(fs)));
            }
            extra.put("IntentCall", List.copyOf(ic));
        }
        if (c.hasKeyed()) {
            calls.add(new AikenWireCheck.OwnedCtor("Link", "Link", List.of()));
            extra.put("Holding", holdingSpec());
        }
        String module = b.validatorModule();
        return new Output(module, "validators/" + module + ".ak", out.toString(), Collections.unmodifiableMap(em), List.copyOf(lifecycle),
                List.copyOf(calls), validatorId(name), Collections.unmodifiableMap(extra), AikenBindingReader.generatedCtors(c));
    }

    /**
     * A keyed contract's Holding (ADR-0016 D2), for the wire check (I1): its constructors in tag order, each with its fields
     * (a plain owned type's {@code Holding_<T>}: instance, value; a keyed type's Head_T, Keyed_T and Retired_T).
     */
    private List<AikenWireCheck.OwnedCtor> holdingSpec() {
        var out = new ArrayList<AikenWireCheck.OwnedCtor>();
        var inst = new AikenWireCheck.OwnedField("instance", "instance", "ByteArray");
        var next = new AikenWireCheck.OwnedField("next", "next", "ByteArray");
        var at = new AikenWireCheck.OwnedField("linkedAt", "linked_at", "Int");
        for (var o : c.owned()) {
            var value = new AikenWireCheck.OwnedField("value", "value", o.type());
            if (!o.isKeyed()) {
                out.add(new AikenWireCheck.OwnedCtor(o.holding(), o.holding(), List.of(inst, value)));
                continue;
            }
            out.add(new AikenWireCheck.OwnedCtor("Head_" + o.simple(), "Head_" + o.simple(), List.of(inst, next, at)));
            out.add(new AikenWireCheck.OwnedCtor(o.holding(), o.holding(), List.of(inst, next, at, value)));
            out.add(new AikenWireCheck.OwnedCtor("Retired_" + o.simple(), "Retired_" + o.simple(), List.of(inst, next, at,
                    new AikenWireCheck.OwnedField("key", "key", "ByteArray"))));
        }
        return List.copyOf(out);
    }

    /** A redeemer constructor's fields as declared: {@code seed} (create), the arguments, then {@code ctx}. */
    private List<AikenWireCheck.OwnedField> owned(TransitionIR t, boolean create) {
        var fs = new ArrayList<AikenWireCheck.OwnedField>();
        if (create) fs.add(new AikenWireCheck.OwnedField("seed", "seed", "OutputReference"));
        if (t.moves()) fs.add(new AikenWireCheck.OwnedField("into", "into", "ByteArray"));
        for (ParamIR p : t.params()) {
            var bp = param(t, p.name());
            fs.add(new AikenWireCheck.OwnedField(p.name(), label(bp), bp.type()));
        }
        if (t.hasCtx()) fs.add(new AikenWireCheck.OwnedField("ctx", "ctx", "Ctx"));
        // ADR-0007 r2: what the caller offers, a value on the wire (its shape is walked; the Aiken alias is not a key).
        if (ValidatorGenerator.takesAssets(t)) fs.add(new AikenWireCheck.OwnedField("assetsIn", "assets_in", null));
        if (t.resultEvents()) fs.add(new AikenWireCheck.OwnedField("events", "events", eventsType()));
        return List.copyOf(fs);
    }

    // ---- other purposes (ADR-0010): ValidatorGenerator's purposeEntrypoints
    //
    // Each handler binds what the JuLC entrypoint computes first (the policy from the purpose: a certificate or voter
    // the validator does not judge fails there), then its checks in recorded order, as the spend arms do (I8). The
    // script info a governor's approval is bound to (I33) is the context's own (governedElse; review r3 C15).

    /** The binding's parameter {@code javaName} of the purpose handler {@code pr}. */
    private AikenBindingReader.Param purposeParam(ContractIR.PurposeIR pr, String javaName) {
        AikenBindingReader.Method m = b.method(pr.method());
        if (m != null) for (var p : m.params()) if (p.java().equals(javaName)) return p;
        throw new IllegalStateException("JOUST internal error: the binding of " + b.contract() + " has no parameter " + javaName
                + " of " + pr.method());
    }

    /**
     * The fallback handler of the purpose arms with governors, or null. A governor's approval is bound to the script info
     * JuLC serialises, {@code ctx.scriptInfo()} as the ledger passed it (I33), so a governed arm reads it from the raw
     * context: each such arm is a branch of the one fallback, on the script info's constructor, and hashes
     * {@code ctx.info}'s own data, never one rebuilt from the handler's arguments (review r3 C15: a script info with a
     * field more must change the target, as it changes JuLC's).
     */
    private String governedElse;

    /** A purpose arm: its typed handler's header, or (with governors) its branch of the fallback, and its body. */
    private record PurposeArm(String header, String branch, String prelude, String body) {
        String typed() {
            return header + " {\n" + indent(body, 2) + "}\n";
        }
    }

    private String purposeHandlers() {
        var sb = new StringBuilder();
        var typed = new ArrayList<PurposeArm>();
        var governed = new ArrayList<PurposeArm>();
        PurposeArm propose = null;
        for (var pr : c.purposes()) {
            PurposeArm h = switch (pr.kind()) {
                case "WITHDRAW" -> withdrawHandler(pr);
                case "CERTIFY" -> certifyHandler(pr);
                case "VOTE" -> voteHandler(pr);
                case "PROPOSE" -> proposeHandler(pr);
                default -> throw new AikenException(UNSUPPORTED, "the purpose " + pr.kind() + " is not supported by the Aiken backend"
                        + " yet; build with onchain = julc");
            };
            if (!pr.authorizedBy().isEmpty()) governed.add(h);
            else typed.add(h);
            if (pr.kind().equals("PROPOSE")) propose = h;
        }
        // Review r3 V103 (Fable): with all six handlers typed, Aiken emits no fallback and its dispatch runs the last
        // handler (propose) for a script info tag no ledger writes (6, 7, 8...), where JuLC's dispatch fails. Then the
        // propose arm is a branch of the fallback instead, whose other branches fail.
        if (governed.isEmpty() && c.purposes().size() == 4) {
            typed.remove(propose);
            governed.add(new PurposeArm(propose.header(), "Proposing { proposal_procedure, .. }",
                    "let proposal: Data = proposal_procedure\n", propose.body()));
        }
        for (PurposeArm h : typed) sb.append("\n").append(indent(h.typed(), 2));
        if (!governed.isEmpty()) {
            var branches = new StringBuilder();
            for (PurposeArm h : governed) {
                branches.append("    ").append(h.branch()).append(" -> {\n").append(indent(h.prelude() + h.body(), 6)).append("    }\n");
            }
            // Only what a branch reads is bound (aiken build -D denies an unused variable).
            var e = new StringBuilder("else(ctx: ScriptContext) {\n");
            if (Pattern.compile("\\bself\\b").matcher(branches).find()) e.append("  let self = ctx.transaction\n");
            if (branches.indexOf("raw__info") >= 0) e.append("  let raw__info: Data = ctx.info\n");
            e.append("  when ctx.info is {\n").append(branches);
            // Every other purpose fails, as JuLC's dispatch does (spend and mint have their own handlers).
            e.append("    _ -> fail\n  }\n}\n");
            governedElse = e.toString();
        }
        return sb.toString();
    }

    /** The call of a purpose handler's function, its arguments by role. */
    private String purposeCall(ContractIR.PurposeIR pr, Map<String, String> byRole) {
        AikenBindingReader.Method m = b.method(pr.method());
        var args = new ArrayList<String>();
        for (var p : m.params()) {
            String v = p.role().equals("arg") ? "r." + label(p) : byRole.get(p.role());
            if (v == null) throw noTwin("purpose:" + pr.kind(), "the role " + p.role());
            if (p.role().equals("params")) k("params");
            args.add(v);
        }
        return "transitions." + m.function() + "(" + String.join(", ", args) + ")";
    }

    /**
     * The checks a purpose's recorded list shares (quorum, governors), or false for another id. The governors' target is
     * the raw script info of the fallback branch the arm runs in ({@link #governedElse}).
     */
    private boolean purposeAuth(Arm a, ContractIR.PurposeIR pr, ValidatorGenerator.Check ch, int tag) {
        String arm = "purpose:" + pr.kind();
        String id = ch.id();
        if (id.equals("check:quorum") && pr.quorumKeys() != null) {
            a.conj(ch, "auth.quorum_of(self, " + path(arm, id, pr.quorumKeys()) + ", " + path(arm, id, pr.quorumThreshold()) + ")", true);
            return true;
        }
        if (id.startsWith("check:authorized_")) {
            int i = Integer.parseInt(id.substring("check:authorized_".length()));
            if (i >= pr.authorizedBy().size()) throw noTwin(arm, id);
            if (i == 0) {
                // ctx.scriptInfo() as the ledger passed it (review r3 C15): the fallback's raw__info, never rebuilt.
                a.stmts.add("let target = crypto.blake2b_224(builtin.serialise_data(raw__info))");
            }
            // A governor's malformed redeemer fails (strict).
            a.conj(ch, "auth.authorized(self, " + path(arm, id, pr.authorizedBy().get(i)) + ", policy, target, " + (1000 + tag) + ", "
                    + k("joust_verifiers") + ")", true);
            return true;
        }
        return false;
    }

    private PurposeArm withdrawHandler(ContractIR.PurposeIR pr) {
        String arm = "purpose:WITHDRAW";
        Arm a = new Arm(arm);
        // Rewards fields are read by name; the redeemer is decoded whole, as Aiken decodes a handler's redeemer (Aiken refuses
        // more, never less: I2).
        a.stmts.add("let policy = purposes.script_hash(account)");
        var byRole = new LinkedHashMap<String, String>(Map.of("params", "params", "amount", "r.amount", "ctx", "r.ctx"));
        for (var ch : recordedFor(arm)) {
            String id = ch.id();
            switch (id) {
                case "purpose:withdraw" -> a.covered(id);
                case "check:marked" -> a.conj(ch, "r.marker == 74", true);
                case "check:amountOk" -> {
                    // The ledger requires the whole balance; the redeemer states it exactly (I37).
                    a.stmts.add("expect Some(balance) = pairs.get_first(self.withdrawals, account)");
                    a.conj(ch, "r.amount == balance", true);
                }
                case "check:ctxOk" -> {
                    if (!pr.hasCtx()) throw noTwin(arm, id);
                    a.conj(ch, "context.verify(r.ctx, self, r.amount, False, " + k("max_validity_ms") + ")", true);
                }
                case "check:allocated" -> {
                    a.bind("sends", type("List<Send>"), purposeCall(pr, byRole));
                    // Each send folded once (forced through their total): the total and the delivery checks read the same values.
                    a.stmts.add("let sent_each = effects.sends_folded(sends, policy)");
                    a.stmts.add("let sent_v = effects.total(sent_each)");
                    a.stmts.add(force("sent_v"));
                    // Fully allocated, lovelace only (I37). F24: JuLC's `allocated` is a statement, and its lovelaceValue(amount)
                    // fails at |amount| >= 2^127 before the conjunction: bound here, after the sends' total, as JuLC computes it.
                    a.bind("allocated_v__", "Value", "value.lovelace(r.amount)");
                    a.conj(ch, "value.data(sent_v) == value.data(allocated_v__)", true);
                }
                case "check:sent" -> a.conj(ch, "effects.sends_claimed(self, purposes.reward_ref(policy), sends, sent_each, "
                        + k("output_verifier") + ")", true);
                default -> {
                    if (!purposeAuth(a, pr, ch, 2)) throw noTwin(arm, id);
                }
            }
        }
        return new PurposeArm("withdraw(r: Rewards, account: Credential, self: Transaction)", "Withdrawing(account)",
                "expect r: Rewards = ctx.redeemer\n", a.body());
    }

    private PurposeArm certifyHandler(ContractIR.PurposeIR pr) {
        String arm = "purpose:CERTIFY";
        Arm a = new Arm(arm);
        // Only registration, delegation and DRep registration/update; any other certificate fails here, before the handler
        // runs (ADR-0010 r2), so the owner is forced first. The certificate is read from its data and decoded as JOUST's
        // TxCert (joust/ledger, JuLC's layout), never as the stdlib's Certificate: its `Never` deposit and refund refuse
        // the Conway certificates that carry them (review F19 on #226).
        a.stmts.add("let raw__cert: Data = certificate");
        a.stmts.add("let policy = purposes.cert_owner(raw__cert)");
        a.stmts.add(force("policy"));
        a.stmts.add("let cert: TxCert = j__ledger.tx_cert(raw__cert)");
        a.stmts.add(force("cert"));
        for (var ch : recordedFor(arm)) {
            String id = ch.id();
            switch (id) {
                case "purpose:certify" -> a.covered(id);
                case "check:allowed" -> a.conj(ch, purposeCall(pr, Map.of("params", "params", "cert", "cert")), true);
                default -> {
                    if (!purposeAuth(a, pr, ch, 3)) {
                        throw noTwin(arm, id);
                    }
                }
            }
        }
        return new PurposeArm("publish(_redeemer: Data, certificate: Certificate, self: Transaction)",
                "Publishing { certificate, .. }", "", a.body());
    }

    private PurposeArm voteHandler(ContractIR.PurposeIR pr) {
        String arm = "purpose:VOTE";
        Arm a = new Arm(arm);
        a.stmts.add("let policy = purposes.voter_owner(voter)");
        a.stmts.add(force("policy"));
        // Aiken binds a purpose's argument with let, unchecked: the voter the transition receives is decoded (refuse-more 12).
        a.stmts.add("let raw__voter: Data = voter");
        a.stmts.add("expect voter__: Voter = raw__voter");
        for (var ch : recordedFor(arm)) {
            String id = ch.id();
            switch (id) {
                case "purpose:vote" -> a.covered(id);
                case "check:any" -> {
                    // Exactly this voter's votes; every one must be allowed (fails if there are none).
                    a.stmts.add("expect Some(mine) = pairs.get_first(self.votes, voter)");
                    a.conj(ch, "mine != []", true);
                }
                // JuLC: for (var id : mine.keys()) all = all && T(params, voter, id, mine.get(id)). The vote is the first
                // entry of the id (JulcMap.get, EqualsData on the key), so duplicate ids see the first vote (review C11 on
                // #243). The id and that vote are decoded before the transition: a vote JuLC's switch would fail on (an
                // unknown tag) must not reach an accepting wildcard (C10); the ledger writes no other (refuse-more 12).
                case "check:all" -> a.conj(ch, "list.all(mine, fn(p) {\n  let raw__action: Data = p.1st\n"
                        + "  expect action__: GovernanceActionId = raw__action\n"
                        + "  expect Some(first__) = pairs.get_first(mine, p.1st)\n  let raw__vote: Data = first__\n"
                        + "  expect vote__: Vote = raw__vote\n  " + purposeCall(pr,
                        Map.of("params", "params", "voter", "voter__", "action", "action__", "vote", "vote__")) + "\n})", true);
                default -> {
                    if (!purposeAuth(a, pr, ch, 4)) throw noTwin(arm, id);
                }
            }
        }
        return new PurposeArm("vote(_redeemer: Data, voter: Voter, self: Transaction)", "Voting(voter)", "", a.body());
    }

    private PurposeArm proposeHandler(ContractIR.PurposeIR pr) {
        String arm = "purpose:PROPOSE";
        Arm a = new Arm(arm);
        for (var ch : recordedFor(arm)) {
            if (!ch.id().equals("purpose:propose")) throw noTwin(arm, ch.id());
            // Untraced: the JuLC entrypoint returns the handler's answer as it is.
            a.conj(ch, purposeCall(pr, Map.of("params", "params", "proposal", "proposal__")), false);
        }
        // Aiken binds a purpose's argument with let, unchecked (review C9 on #243): the proposal is decoded as JOUST's
        // ProposalProcedure (ParameterChange's parameters kept as Data, as JuLC holds them) before the transition reads it,
        // so a whole-value comparison never sees a shape JuLC's switches read otherwise (refuse-more 12).
        a.stmts.add(0, "let proposal__: ProposalProcedure = j__ledger.proposal(proposal)");
        a.stmts.add(1, force("proposal__"));
        // A propose handler has no governors (its recorded checks are the handler's answer alone); it is a fallback branch only
        // when every purpose has a handler (V103, purposeHandlers).
        return new PurposeArm("propose(_redeemer: Data, proposal: Data, _self: Transaction)", null, "", a.body());
    }

    /** Constants and hoisted locals the arms used (so only those are declared). */
    private final Set<String> used = new LinkedHashSet<>();

    /** {@code expect j__seq(<name>)}: {@code name} evaluated here, at a constant cost (I8 order; see {@link Arm}). */
    private String force(String name) {
        used.add("j__seq");
        return "expect j__seq(" + name + ")";
    }

    /** {@code expect j__bool(<name>)}: the Bool {@code name} evaluated here, without going through Data (I8 order). */
    private String forceBool(String name) {
        used.add("j__bool");
        return "expect j__bool(" + name + ")";
    }

    /** {@code name}, noted as used. */
    private String k(String name) {
        used.add(name);
        return name;
    }

    /** A redeemer's field declarations: the method's arguments (binding types), then {@code ctx: Ctx}. */
    private List<String> fieldDecls(TransitionIR t) {
        var fs = new ArrayList<String>();
        if (t.moves()) fs.add("into: ByteArray");   // field 0, where an @Admits validator reads it (I43)
        for (ParamIR p : t.params()) {
            AikenBindingReader.Param bp = param(t, p.name());
            fs.add(label(bp) + ": " + type(bp.type()));
        }
        if (t.hasCtx()) fs.add("ctx: " + type("Ctx"));
        if (ValidatorGenerator.takesAssets(t)) fs.add("assets_in: Value");
        if (t.resultEvents()) fs.add("events: " + type(eventsType()));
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
    private static final Set<String> IMPORTED_TYPES = Set.of("Ctx", "Payout", "OutputReference", "Value", "Funds", "Send", "Deposit",
            "DepositClaim", "Input", "Output");

    /** An Aiken type expression of the binding; notes the contract types it names (imported from the types module). */
    private String type(String expr) {
        Matcher m = TYPE_NAME.matcher(expr);
        while (m.find()) {
            String n = m.group();
            if (!PRELUDE_TYPES.contains(n) && !IMPORTED_TYPES.contains(n)) typeNames.add(n);
        }
        return expr;
    }

    /** The Aiken type of a transition's result, as the binding declares it, checked against what the arm expects. */
    private String resultType(TransitionIR t, String expected) {
        String ty = method(t).returns().type();
        if (expected != null && !expected.equals(ty)) {
            throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding gives " + t.method() + " the result type "
                    + ty + ", not " + expected);
        }
        return type(ty);
    }

    // ---- an arm: statements (lets and expects, in recorded order), then the conjunction of the checks
    //
    // Evaluation order (I8, review of #230): the JuLC validator computes every local of an arm strictly, in its recorded
    // order (the transition's result, the decoded output, each check's boolean), and only then evaluates its conjunction,
    // which traces the first false check. So a failing transition `require`, or a check that fails rather than answering
    // False, wins over an earlier false check. Aiken inlines a single-use let into its one use, which would move the
    // transition into the last conjunct. So every binding that can fail (the id, the output, a transition's result) is a
    // let forced at its position with `expect j__seq(x)` (a record is already Data: one builtin), and every check that can
    // fail rather than answer False (an inline datum read, contract code) is a let forced with `expect j__bool(x)` (one
    // builtin, no Data); the conjunction reads those, and holds the checks that cannot fail or trace as they are, where
    // their order is the same as being computed earlier (review V11 on #230: forcing every check cost 11-14% CPU).

    private final class Arm {
        final String name;
        final List<String> stmts = new ArrayList<>();
        final List<String> conjs = new ArrayList<>();
        /** Conjuncts the JuLC arm checks last (an asset-aware create's datum and value), in their order. */
        final List<String> tail = new ArrayList<>();
        final List<String> done = new ArrayList<>();
        int checks;

        Arm(String name) {
            this.name = name;
        }

        void stmt(String id, String s) {
            stmts.add(s);
            done.add(id);
        }

        /** {@code let <name>[: type] = <expr>}, forced here (I8 order). */
        void bind(String name, String type, String expr) {
            stmts.add("let " + name + (type == null ? "" : ": " + type) + " = " + expr);
            stmts.add(force(name));
        }

        /**
         * A check. {@code strict}: its twin can fail rather than answer False (it reads an inline datum, runs contract
         * code), so it is a let forced here with {@code expect j__bool(…)}; any other check cannot fail or trace, and its
         * place in the conjunction is the same as being computed earlier.
         */
        void conj(ValidatorGenerator.Check ch, String expr, boolean strict) {
            conjs.add(conjunct(ch, expr, strict));
        }

        /** {@link #conj}, but placed after every other conjunct (computed here, checked last, as the JuLC arm does). */
        void conjLast(ValidatorGenerator.Check ch, String expr, boolean strict) {
            tail.add(conjunct(ch, expr, strict));
        }

        /**
         * A strict check computed here (a JuLC local, in JuLC's statement order), its conjunct returned for {@link #place}
         * at its place in JuLC's conjunction, which may come later (review r3 C17: statement order is not conjunction order).
         */
        String early(ValidatorGenerator.Check ch, String expr) {
            return conjunct(ch, expr, true);
        }

        /** A conjunct {@link #early} computed, at its place in the conjunction. */
        void place(String conjunct) {
            conjs.add(conjunct);
        }

        private String conjunct(ValidatorGenerator.Check ch, String expr, boolean strict) {
            String v = expr;
            if (strict) {
                v = "ok__" + (++checks);
                stmts.add("let " + v + " = " + expr);
                stmts.add(forceBool(v));
            }
            done.add(ch.id());
            return traced(mutable(name, v, ch.id()), ch.trace());
        }

        /** A recorded check whose twin is emitted elsewhere (hoisted) or is the empty conjunct. */
        void covered(String id) {
            done.add(id);
        }

        String body() {
            conjs.addAll(tail);
            tail.clear();
            // Never an arm that accepts unconditionally (review V1): an arm without a conjunct is a generator bug.
            if (conjs.isEmpty()) throw new IllegalStateException("JOUST internal error (ADR-0026 I3): the Aiken arm " + name + " has no check");
            emitted.put(name, done);
            var sb = new StringBuilder();
            for (String s : stmts) sb.append(s).append("\n");
            if (conjs.size() == 1) {
                sb.append(conjs.get(0)).append("\n");
            } else {
                sb.append("and {\n");
                for (String x : conjs) sb.append("  ").append(x).append(",\n");
                sb.append("}\n");
            }
            return sb.toString();
        }
    }

    /** {@code debug.check(v, @"<trace>")} when traced and the check has a name, else {@code v}. */
    private String traced(String v, String trace) {
        return traces && trace != null ? "debug.check(" + v + ", @\"" + trace.replace("\"", "\\\"") + "\")" : v;
    }

    private List<ValidatorGenerator.Check> recordedFor(String arm) {
        return recorded.getOrDefault(arm, List.of());
    }

    private static AikenException noTwin(String arm, String id) {
        return new AikenException(UNSUPPORTED, "the check " + id + " (validator arm " + arm + ") is not supported by the Aiken backend"
                + " yet; build with onchain = julc");
    }

    /**
     * The Aiken expression of a lovelace operand token ({@link ValidatorGenerator#operand}): {@code 0}, {@code in}
     * ({@code in_lovelace}) or {@code minAda}, then {@code +received}, {@code -minAda}, {@code -payouts}; null for one
     * with no twin.
     */
    private String lovelace(String token, boolean hasCtx) {
        if (token.equals("0")) return "0";
        String[] parts = token.split("(?=[+-])");
        var sb = new StringBuilder();
        switch (parts[0]) {
            case "in" -> sb.append(k("in_lovelace"));
            case "minAda" -> sb.append(k("min_ada"));
            default -> {
                return null;
            }
        }
        for (int i = 1; i < parts.length; i++) {
            switch (parts[i]) {
                case "+received" -> {
                    if (!hasCtx) return null;
                    sb.append(" + ctx.received");
                }
                case "-minAda" -> sb.append(" - ").append(k("min_ada"));
                case "-payouts" -> sb.append(" - payout.total(payouts)");
                default -> {
                    return null;
                }
            }
        }
        return sb.toString();
    }

    /** {@code context.verify(…)} for a {@code ctxValid:<balance>:<payable|fixed>} identifier, or null. */
    private String ctxValid(String id, boolean hasCtx) {
        String rest = id.substring("ctxValid:".length());
        int colon = rest.lastIndexOf(':');
        if (!hasCtx || colon < 0) return null;
        String balance = lovelace(rest.substring(0, colon), true);
        String flag = rest.substring(colon + 1);
        if (balance == null || !(flag.equals("payable") || flag.equals("fixed"))) return null;
        return "context.verify(ctx, self, " + balance + ", " + bool(flag.equals("payable")) + ", " + k("max_validity_ms") + ")";
    }

    /** Whether the plain create arm already emitted seedNotPrior (after its value check, JuLC's conjunction order). */
    private boolean seedNotPriorDone;

    /** The recorded check {@code id} of {@code arm} (its trace name). */
    private ValidatorGenerator.Check recordedCheck(String arm, String id) {
        for (var ch : recordedFor(arm)) if (ch.id().equals(id)) return ch;
        throw new IllegalStateException("JOUST internal error (ADR-0026 I3): the JuLC validator records no " + id + " for " + arm);
    }

    /** The previous version's policy of a migration: its {@code @Migrate(from)} params field. */
    private String previousPolicy(String arm) {
        String from = c.migrate().reads().get(0).path();
        if (!from.startsWith("params.")) throw noTwin(arm, "seedNotPrior");
        return path(arm, "seedNotPrior", from);
    }

    /** I41: a creation's seed is not an instance of the previous version (ValidatorGenerator's notPreviousSeed). */
    private String seedNotPrior() {
        return "!purposes.seed_of_previous(self.inputs, seed, " + previousPolicy(CREATE) + ")";
    }

    /** {@code CreateInstance { … } -> { … }}. */
    // ---- M4: BigMap state (MerkleMaps through the map verifier's claims, ADR-0002 D9; ValidatorGenerator's openAll/commitAll)

    /** The Java names of the MerkleMap components of a record (the state's or an owned type's), in order: map 0, 1, … */
    private static List<String> mapComponents(List<ParamIR> components) {
        var out = new ArrayList<String>();
        for (ParamIR p : components) if (p.kind() == ParamIR.TypeKind.MERKLE_MAP) out.add(p.name());
        return out;
    }

    /** The MerkleMap components of what {@code t} acts on (its owned record, or the state). */
    private List<String> subjectMaps(TransitionIR t) {
        return mapComponents(t.owned() ? c.ownedOf(t).components() : c.stateComponents());
    }

    /** {@code let mc__ = bigmap.claims(self, map_verifier)}, forced: ValidatorGenerator's {@code MapClaims mc = claims(tx)}. */
    private void bindClaims(Arm a) {
        a.bind("mc__", null, "bigmap.claims(self, " + k("map_verifier") + ")");
    }

    /**
     * ValidatorGenerator's {@code openAll(current, mc, policy, own.outRef())}: {@code current} with each MerkleMap opened with
     * the claim for it (map {@code i}) and its proven reads, failing on a missing claim or another old root.
     */
    private String openAll(String type, List<String> maps, int fields) {
        var fs = new ArrayList<String>();
        for (int i = 0; i < maps.size(); i++) {
            String f = b.field(type, maps.get(i));
            fs.add(f + ": bigmap.open(current." + f + ".root, bigmap.claim_for(mc__, policy, own_ref, " + i + "))");
        }
        return record(type, "current", fs, maps.size() == fields);
    }

    /**
     * {@code type { ..from, fs }}, or {@code type { fs }} when {@code fs} replaces every field (#262 C300: Aiken v1.1.23 refuses a
     * record update that keeps no field, under -D). Every field is then a map, so {@code fs} is in declaration order.
     */
    private static String record(String type, String from, List<String> fs, boolean whole) {
        return type + " { " + (whole ? "" : ".." + from + ", ") + String.join(", ", fs) + " }";
    }

    /** The number of fields of what {@code t} acts on (its owned record, or the state). */
    private int subjectFields(TransitionIR t) {
        return (t.owned() ? c.ownedOf(t).components() : c.stateComponents()).size();
    }

    /**
     * ValidatorGenerator's {@code commitAll(current, raw, mc, policy, owner)} ({@code from} = {@code current}) or a creation's
     * {@code stored(MapWitnesses.commit(Mpf.emptyRoot(), …, claimFor(mc, policy, seed, -1 - i)))} ({@code from} = null): {@code raw}
     * with each MerkleMap committed to the claim's new root, the root only (I16, I17).
     */
    private String commitAll(String type, List<String> maps, int fields, String raw, String from, String owner) {
        var fs = new ArrayList<String>();
        for (int i = 0; i < maps.size(); i++) {
            String f = b.field(type, maps.get(i));
            String root = from == null ? "bigmap.empty_root" : from + "." + f + ".root";
            long index = from == null ? -1 - i : i;
            fs.add(f + ": bigmap.stored(bigmap.commit(" + root + ", " + raw + "." + f + ", bigmap.claim_for(mc__, policy, " + owner + ", "
                    + index + ")))");
        }
        return record(type, raw, fs, maps.size() == fields);
    }

    private String createArm(TransitionIR init) {
        Arm a = new Arm(CREATE);
        var pattern = new ArrayList<String>(List.of("seed"));
        for (ParamIR p : init.params()) {
            var bp = param(init, p.name());
            pattern.add(label(bp) + ": " + local(bp));
        }
        if (init.hasCtx()) pattern.add("ctx");
        boolean assets = c.assetAware();
        boolean offers = ValidatorGenerator.takesAssets(init);
        if (offers) pattern.add("assets_in: r__assets_in");
        if (init.resultEvents()) throw noTwin(CREATE, "events");
        if (init.resultSends() || init.resultMint() || init.resultDeposits() || init.receives()) throw noTwin(CREATE, "settle");
        a.bind("id", null, "instance.token_name(seed)");
        for (var ch : recordedFor(CREATE)) {
            String id = ch.id();
            String twin = null;
            boolean strict = false;
            if (assets) {
                // ADR-0007's create (ValidatorGenerator's createAssets): the same checks, the method's funds, and its exact
                // value with what it accepted; the datum and the value are checked last, after the output checks.
                switch (id) {
                    case "assets" -> {
                        a.covered(id);
                        continue;
                    }
                    case "funds:offered" -> {
                        if (!offers) throw noTwin(CREATE, id);
                        // ValueAdapter.fromWire: the redeemer's encoding may order a policy's token names otherwise.
                        a.bind("offered_in", "Value", "value.from_wire(r__assets_in)");
                        a.covered(id);
                        continue;
                    }
                    case "accepted" -> {
                        if (!init.resultAccepted() || !offers) throw noTwin(CREATE, id);
                        a.bind("accepted_v", "Value", "effects.method_value(result.accepted, policy, 1)");
                        a.conj(ch, "value.data(accepted_v) == value.data(offered_in)", true);
                        continue;
                    }
                    case "datum" -> {
                        a.conjLast(ch, createDatumOk(), true);
                        continue;
                    }
                    case "datumFits" -> {
                        if (createHasDatum()) a.covered(id);
                        else a.conjLast(ch, "instance.datum_fits(initial, " + k("max_datum_bytes") + ")", true);
                        continue;
                    }
                    default -> {
                        if (id.startsWith("valueExact:")) {
                            String op = id.substring("valueExact:".length());
                            boolean accepted = op.endsWith("+accepted");
                            if (accepted != init.resultAccepted()) throw noTwin(CREATE, id);
                            String l = lovelace(accepted ? op.substring(0, op.length() - "+accepted".length()) : op, init.hasCtx());
                            if (l == null || !l.startsWith("min_ada")) throw noTwin(CREATE, id);
                            // Canonical operands (lovelace, a method value): the unchecked builtins (m2a's precondition).
                            String in = accepted ? "value.union_value_unchecked(value.lovelace(" + l + "), accepted_v)" : "value.lovelace(" + l + ")";
                            // F24: JuLC computes `expected` as a statement before its conjunction, and insertCoin fails at
                            // |quantity| >= 2^127 (ctx.received is the redeemer's): bound and forced here, at its record position.
                            a.bind("expected__", "Value", "value.insert_coin_unchecked(policy, id, 1, " + in + ")");
                            a.conjLast(ch, "effects.holds_exactly(output.value, expected__)", true);
                            continue;
                        }
                        if (id.equals("true") || id.startsWith("exactValue:")) throw noTwin(CREATE, id);
                    }
                }
            }
            switch (id) {
                case "seedSpent" -> twin = "instance.seed_consumed(self.inputs, seed)";
                case "mintsExactlyOne" -> twin = "instance.mints_exactly_one(self.mint, policy, id)";
                case "onesMinted" -> {
                    // I1/I45: exactly the instance token and one head per keyed type, each once (fails on any other quantity).
                    if (!c.hasKeyed()) throw noTwin(CREATE, id);
                    twin = "keyed.ones_minted(self.mint, policy) == " + (1 + c.keyedTypes().size()) + " && instance.ledger_quantity(self.mint, policy, id) == 1";
                    strict = true;
                }
                case "uniqueOutput" -> {
                    a.bind("output", null, "instance.unique_output_with(self.outputs, policy, id)");
                    a.covered(id);
                }
                // JuLC's create computes one local, `shapeOk = isStateAddress(out.address(), policy) &&
                // out.referenceScript().isEmpty()`, recorded under both ids: the reference script is read only when the
                // address is the state address (#230 review round 4, Codex D8). One forced conjunct, both ids. A stakeSelf
                // contract's state address is staked to the script (ADR-0010 I36).
                case "stateAddress" -> {
                    String address = (c.stakeSelf() ? "instance.is_staked_state_address" : "instance.is_state_address") + "(output.address, policy)";
                    twin = createShapeHasRefScript() ? address + " && instance.has_no_reference_script(output)" : address;
                    strict = true;
                }
                case "noRefScript" -> {
                    if (createShapeHasAddress()) a.covered(id);
                    else twin = "instance.has_no_reference_script(output)";
                }
                case "true" -> {
                    if (init.hasCtx()) throw noTwin(CREATE, id);
                    a.covered(id);
                }
                // As JuLC's OutputLib.getInlineDatum: an output without an inline datum fails rather than answering False.
                // JuLC's create computes one local, `datumOk = equalsData(getInlineDatum(out), initial) &&
                // datumFits(initial)`, recorded under both ids (Codex C29): one forced conjunct, as shapeOk.
                case "datum" -> twin = createDatumOk();
                case "datumFits" -> {
                    if (createHasDatum()) a.covered(id);
                    else twin = "instance.datum_fits(initial, " + k("max_datum_bytes") + ")";
                }
                case "seedNotPrior" -> {
                    if (c.migrate() == null) throw noTwin(CREATE, id);
                    if (!seedNotPriorDone) twin = seedNotPrior();
                }
                default -> {
                    if (id.equals("run:" + init.method())) {
                        if (init.hasFunds()) {
                            a.stmts.add("let funds = Funds { policy: policy, self: id, received: " + (offers ? "offered_in" : "value.none()")
                                    + ", held: value.none(), deposits: [] }");
                        }
                        // Typed (review C2): a transition whose result is not the state fails to compile. With maps (M4)
                        // the made state is committed at mapsCommitted, recorded next (ValidatorGenerator: made, mc, initial).
                        String madeName = c.hasMaps() ? "made__" : "initial";
                        if (init.returnsRecord()) {
                            a.bind("result", resultType(init, null), call(init, null));
                            a.stmts.add("let " + madeName + ": State = result.state");
                        } else {
                            a.bind(madeName, resultType(init, "State"), call(init, null));
                        }
                        if (c.hasMaps()) a.covered(id);
                        else a.stmt(id, "let initial_data: Data = initial");
                    } else if (id.equals("mapsCommitted")) {
                        // M4: `MapClaims mc = claims(tx); initial = <made, each map committed from the empty root>` (I16, I17).
                        if (!c.hasMaps()) throw noTwin(CREATE, id);
                        bindClaims(a);
                        a.bind("initial", "State", commitAll("State", mapComponents(c.stateComponents()), c.stateComponents().size(), "made__", null, "seed"));
                        a.stmt(id, "let initial_data: Data = initial");
                    } else if (id.startsWith("ctxValid:0:")) {
                        twin = ctxValid(id, init.hasCtx());
                        if (twin == null) throw noTwin(CREATE, id);
                        strict = true;
                    } else if (id.startsWith("exactValue:")) {
                        String l = lovelace(id.substring("exactValue:".length()), init.hasCtx());
                        if (l == null || !l.startsWith("min_ada")) throw noTwin(CREATE, id);
                        a.conj(ch, "instance.exact_value(output.value, policy, id, " + l + ")", true);
                        // I41: JuLC's conjunction has seedNotPrior right after the value, before the output checks (I8 order).
                        if (c.migrate() != null) {
                            a.conj(recordedCheck(CREATE, "seedNotPrior"), seedNotPrior(), true);
                            seedNotPriorDone = true;
                        }
                    } else if (id.startsWith("head:")) {
                        // ADR-0016 D3: computed here, checked after every other conjunct (JuLC's conjunction ends with the heads).
                        var o = c.keyedTypes().stream().filter(x -> x.simple().equals(id.substring(5))).findFirst()
                                .orElseThrow(() -> noTwin(CREATE, id));
                        a.conjLast(ch, "keyed.head_created(self, policy, id, " + typeId(o) + ", " + o.keyed().headTag() + ", " + k("min_ada") + ", "
                                + bool(c.stakeSelf()) + ")", true);
                    } else if (id.startsWith("invariant:")) {
                        twin = invariant(CREATE, id, "initial");
                        strict = true;   // contract code
                    } else if (id.startsWith("quorumShape:")) {
                        twin = quorumShape(CREATE, id, "initial");
                    } else if (id.startsWith("paramsQuorum:")) {
                        String pair = id.substring("paramsQuorum:".length());
                        String[] kt = pair.split(",", -1);
                        if (!paramsQuorums(c).contains(pair) || kt.length != 2) throw noTwin(CREATE, id);
                        twin = "auth.quorum_well_formed(" + path(CREATE, id, kt[0]) + ", " + path(CREATE, id, kt[1]) + ")";
                    } else {
                        throw noTwin(CREATE, id);
                    }
                }
            }
            // JuLC's create computes every check as a local, in its recorded order, before its conjunction (seedSpent,
            // mintOk, shapeOk, ctxOk, the initializer, datumOk, valueOk, ...): every conjunct is bound and forced at its
            // position (I8; m1c's Arm.conj; review r7 on #238 C20: a shape that cannot be read fails before the
            // initializer, untraced, as JuLC's does).
            if (twin != null) a.conj(ch, twin, true);
        }
        return "CreateInstance { " + String.join(", ", pattern) + " } -> {\n" + indent(a.body(), 2) + "}\n";
    }

    /**
     * An object creation's shared state (ValidatorGenerator's createObject: {@code S shared = sharedState(tx, policy,
     * o.instance())}, run whether or not the method reads it). Read by the method: a typed {@code expect} (the refuse-more
     * list's item 1). Not read: JuLC's cast decodes nothing, so only the lookup and the inline datum are forced, by
     * {@code j__seq} (an unused {@code expect shared} would run too, but warns under {@code -D}).
     */
    private String sharedStatement(TransitionIR t) {
        String lookup = "objects.shared_state(self, policy, r__instance, " + bool(c.stakeSelf()) + ")";
        return t.shared() ? "expect shared: State = " + lookup : force(lookup);
    }

    /**
     * {@code Init<Variant> { … } -> { … }}: an object's creation (ValidatorGenerator's createObject). Its locals in the JuLC
     * order: the id; the instance's state from a reference input (fails without one, whether or not the method reads it);
     * the unique output; the method's result; the output's inline datum (read in datumOk). Then the conjunction.
     */
    private String createObjectArm(TransitionIR t) {
        String arm = "mint:" + t.variant();
        Arm a = new Arm(arm);
        var pattern = new ArrayList<String>(List.of("seed", "instance: r__instance"));
        for (ParamIR p : t.params()) {
            var bp = param(t, p.name());
            pattern.add(label(bp) + ": " + local(bp));
        }
        if (t.hasCtx()) pattern.add("ctx");
        if (t.hasFunds() || t.resultEvents() || t.returns() != TransitionIR.Returns.STATE) throw noTwin(arm, "run:" + t.method());
        // JuLC's createObject locals, in order (review r3 C17): id, seedSpent, mintOk, underInstance, the shared state, the
        // output, shapeOk, ctxOk, then the method (its requires trace only after the transaction checks), the datum and value.
        a.bind("id", null, "objects.object_id(seed)");
        boolean[] looked = {false}, made = {false};
        Runnable lookup = () -> {
            if (looked[0]) return;
            looked[0] = true;
            a.stmts.add(sharedStatement(t));
            a.bind("output", null, "instance.unique_output_with(self.outputs, policy, id)");
        };
        Runnable run = () -> {
            if (made[0]) return;
            made[0] = true;
            lookup.run();
            var maps = mapComponents(c.ownedOf(t).components());
            String type = ownedType(c.ownedOf(t));
            a.bind(maps.isEmpty() ? "made" : "made__", resultType(t, type), call(t, null));
            if (!maps.isEmpty()) {
                // M4: `R made = <call>; MapClaims mc = claims(tx); R value = <made, each map committed from the empty root,
                // claimed for the seed>` (ValidatorGenerator's createObject, ADR-0012 D2), recorded as mapsCommitted.
                bindClaims(a);
                a.bind("made", type(type), commitAll(type, maps, c.ownedOf(t).components().size(), "made__", null, "seed"));
            }
            a.stmts.add("let held: Data = " + holdingOf(t, "r__instance", "made"));
        };
        String received = t.hasCtx() ? " + ctx.received" : "";
        var invariants = new ArrayList<ValidatorGenerator.Check>();
        for (var ch : recordedFor(arm)) {
            String id = ch.id();
            String twin = null;
            boolean strict = false;
            switch (id) {
                case "check:shapeOk", "check:valueOk" -> lookup.run();
                case "check:datumOk" -> run.run();
                default -> {
                }
            }
            switch (id) {
                case "ownedInit" -> a.covered(id);
                // M4: computed with the method (run), at its JuLC position.
                case "mapsCommitted" -> {
                    if (mapComponents(c.ownedOf(t).components()).isEmpty()) throw noTwin(arm, id);
                    a.covered(id);
                }
                case "check:seedSpent" -> twin = "instance.seed_consumed(self.inputs, seed)";
                case "check:mintOk" -> twin = "instance.mints_exactly_one(self.mint, policy, id)";
                case "check:underInstance" -> twin = "builtin.length_of_bytearray(r__instance) == 32";
                // JuLC's shapeOk is one local, computed in order (M1 round 4, D8): one conjunct, forced at its position.
                case "check:shapeOk" -> {
                    twin = "instance.is_state_address_of(output.address, policy, " + bool(c.stakeSelf())
                            + ") && instance.has_no_reference_script(output)";
                    strict = true;
                }
                case "check:ctxOk" -> {
                    twin = t.hasCtx() ? "context.verify(ctx, self, 0, " + bool(t.payable()) + ", " + k("max_validity_ms") + ")" : "True";
                    strict = t.hasCtx();
                }
                // As JuLC's OutputLib.getInlineDatum: an output without an inline datum fails rather than answering False.
                case "check:datumOk" -> {
                    twin = "instance.inline_datum(output) == held && instance.datum_fits(held, " + k("max_datum_bytes") + ")";
                    strict = true;
                }
                case "check:valueOk" -> twin = "instance.exact_value(output.value, policy, id, " + k("min_ada") + received + ")";
                default -> {
                    // The new object's invariants and quorum shapes, computed after its datum and value and checked last (outputChecks).
                    if (!(id.startsWith("invariant:") || id.startsWith("quorumShape:")) || !ownedOutputCore(c, t.ownedType()).contains(id)) {
                        throw noTwin(arm, id);
                    }
                    invariants.add(ch);
                }
            }
            // JuLC's createObject computes every check as a local, in its recorded order (review r7 on #238, C20): forced here.
            if (twin != null) a.conj(ch, twin, true);
            if (id.equals("check:ctxOk")) run.run();
        }
        run.run();
        for (var ch : invariants) {
            if (ch.id().startsWith("invariant:")) a.conjLast(ch, invariant(arm, ch.id(), "made"), true);
            else a.conjLast(ch, ownedQuorumShape(arm, ch.id(), c.ownedOf(t), "made"), true);
        }
        return initCtor(t) + " { " + String.join(", ", pattern) + " } -> {\n" + indent(a.body(), 2) + "}\n";
    }

    /**
     * An {@code @OwnedInit} of an asset-aware contract (ValidatorGenerator's createObjectAssets). Its locals in the JuLC
     * order: the object id, the shared state, the output, the ctx, the funds offered, the method, what it accepted, the
     * output checks (contract code, before the datum), the Holding; then the conjunction in the JuLC order: seedSpent,
     * mintOk, underInstance, shapeOk, ctxOk, acceptedOk, the output checks, datumOk, valueOk (the exact value: the token,
     * the deposit plus what was received, and the accepted assets).
     */
    private String createObjectArmAssets(TransitionIR t) {
        String arm = "mint:" + t.variant();
        Arm a = new Arm(arm);
        boolean offers = ValidatorGenerator.takesAssets(t);
        var pattern = new ArrayList<String>(List.of("seed", "instance: r__instance"));
        for (ParamIR p : t.params()) {
            var bp = param(t, p.name());
            pattern.add(label(bp) + ": " + local(bp));
        }
        if (t.hasCtx()) pattern.add("ctx");
        if (offers) pattern.add("assets_in: r__assets_in");
        // JuLC's createObjectAssets reads only the made object and what it accepted: any other effect of the result would go
        // unchecked there, and an @OwnedInit that receives deposits or has maps is not built (refused, not guessed).
        boolean otherEffects = t.returnsRecord() && (t.resultPayouts() || t.resultSends() || t.resultMint() || t.resultDeposits()
                || t.resultEvents());
        if (t.receives() || t.resultEvents() || otherEffects
                || !(t.returns() == TransitionIR.Returns.STATE || t.returns() == TransitionIR.Returns.RESULT)) {
            throw noTwin(arm, "run:" + t.method());
        }
        var recorded = new LinkedHashMap<String, ValidatorGenerator.Check>();
        for (var ch : recordedFor(arm)) recorded.put(ch.id(), ch);
        var handled = new LinkedHashSet<String>();
        java.util.function.Function<String, ValidatorGenerator.Check> take = id -> {
            var ch = recorded.get(id);
            if (ch == null) throw new IllegalStateException("JOUST internal error (ADR-0026 I3): " + arm + " records no " + id);
            handled.add(id);
            return ch;
        };
        a.bind("id", null, "objects.object_id(seed)");
        a.conj(take.apply("check:seedSpent"), "instance.seed_consumed(self.inputs, seed)", true);
        a.conj(take.apply("check:mintOk"), "instance.mints_exactly_one(self.mint, policy, id)", true);
        a.conj(take.apply("check:underInstance"), "builtin.length_of_bytearray(r__instance) == 32", true);
        a.stmts.add(sharedStatement(t));
        a.bind("output", null, "instance.unique_output_with(self.outputs, policy, id)");
        a.conj(take.apply("check:shapeOk"), "instance.is_state_address_of(output.address, policy, " + bool(c.stakeSelf())
                + ") && instance.has_no_reference_script(output)", true);
        if (t.hasCtx()) {
            a.conj(take.apply("check:ctxOk"), "context.verify(ctx, self, 0, " + bool(t.payable()) + ", " + k("max_validity_ms") + ")", true);
        }
        if (offers) {
            // ValueAdapter.fromWire: the redeemer's encoding may order a policy's token names otherwise than the ledger.
            take.apply("funds:offered");
            a.bind("offered_in", "Value", "value.from_wire(r__assets_in)");
            a.covered("funds:offered");
        }
        if (t.hasFunds()) {
            a.stmts.add("let funds = Funds { policy: policy, self: id, received: " + (offers ? "offered_in" : "value.none()")
                    + ", held: value.none(), deposits: [] }");
        }
        take.apply("ownedInit");
        var maps = mapComponents(c.ownedOf(t).components());
        String madeName = maps.isEmpty() ? "made" : "made__";
        if (t.returnsRecord()) {
            a.bind("result", resultType(t, null), call(t, null));
            a.stmts.add("let " + madeName + ": " + type(ownedType(c.ownedOf(t))) + " = result.state");
        } else {
            a.bind(madeName, resultType(t, ownedType(c.ownedOf(t))), call(t, null));
        }
        a.covered("ownedInit");
        if (!maps.isEmpty()) {
            // M4: ValidatorGenerator's createObjectAssets: `made`, `MapClaims mc = claims(tx)`, `value` = made with each map
            // committed from the empty root (claimed for the seed), before what it accepted (ADR-0012 D2).
            take.apply("mapsCommitted");
            bindClaims(a);
            String type = ownedType(c.ownedOf(t));
            a.bind("made", type(type), commitAll(type, maps, c.ownedOf(t).components().size(), "made__", null, "seed"));
            a.covered("mapsCommitted");
        }
        if (t.resultAccepted()) {
            if (!offers) throw noTwin(arm, "accepted");
            var ch = take.apply("accepted");
            a.bind("accepted_v", "Value", "effects.method_value(result.accepted, policy, 1)");
            a.conj(ch, "value.data(accepted_v) == value.data(offered_in)", true);
        }
        for (String id : ownedOutputCore(c, t.ownedType())) {
            var ch = take.apply(id);
            if (id.startsWith("invariant:")) a.conj(ch, invariant(arm, id, "made"), true);
            else a.conj(ch, ownedQuorumShape(arm, id, c.ownedOf(t), "made"), true);
        }
        a.stmts.add("let held: Data = " + holdingOf(t, "r__instance", "made"));
        // As JuLC's OutputLib.getInlineDatum: an output without an inline datum fails rather than answering False.
        a.conj(take.apply("check:datumOk"), "instance.inline_datum(output) == held && instance.datum_fits(held, " + k("max_datum_bytes")
                + ")", true);
        String l = k("min_ada") + (t.hasCtx() ? " + ctx.received" : "");
        // Canonical operands (lovelace, a method value): the unchecked builtins, as the instance's asset-aware create.
        String in = t.resultAccepted() ? "value.union_value_unchecked(value.lovelace(" + l + "), accepted_v)" : "value.lovelace(" + l + ")";
        // F24: JuLC's `expected` is a statement before its conjunction (insertCoin fails at |quantity| >= 2^127): bound here.
        a.bind("expected__", "Value", "value.insert_coin_unchecked(policy, id, 1, " + in + ")");
        a.conj(take.apply("check:valueOk"), "effects.holds_exactly(output.value, expected__)", true);
        for (String id : recorded.keySet()) if (!handled.contains(id)) throw noTwin(arm, id);
        return initCtor(t) + " { " + String.join(", ", pattern) + " } -> {\n" + indent(a.body(), 2) + "}\n";
    }

    /**
     * {@code Adopt { … } -> { … }}: MINT Adopt (ADR-0011 D4, I41; ValidatorGenerator's adoptMethod). Its locals in the JuLC
     * order (the prior output, its instance token, its datum, the new output, the adopted state), then the conjunction in
     * the JuLC order: priorOk, shapeOk, priorBurned, mintOk, addressOk, ctxOk, datumOk, valueOk, the output checks and the
     * params' quorums. The prior state is decoded with a typed {@code expect} where JuLC casts (refuse-more: an ill-typed
     * field of a prior state of the right shape; the previous version's validator wrote it).
     */
    private String adoptArm(TransitionIR t) {
        Arm a = new Arm(ADOPT);
        var pattern = new ArrayList<String>(List.of("seed"));
        for (ParamIR p : t.params()) {
            var bp = param(t, p.name());
            pattern.add(label(bp) + ": " + local(bp));
        }
        if (t.hasCtx()) pattern.add("ctx");
        if (t.hasFunds() || t.resultEvents() || t.returns() != TransitionIR.Returns.STATE || t.reads().size() != 1) {
            throw noTwin(ADOPT, "run:" + t.method());
        }
        var old = t.reads().get(0);
        AikenBindingReader.Param prior = null;
        for (var p : method(t).params()) if (p.role().equals("prior")) prior = p;
        if (prior == null) throw new IllegalStateException("JOUST internal error: the binding of " + b.contract() + " has no prior state of "
                + t.method());
        var recorded = new LinkedHashSet<String>();
        for (var ch : recordedFor(ADOPT)) recorded.add(ch.id());
        if (!recorded.equals(new LinkedHashSet<>(adoptCore(c)))) {
            // Exactly the core: any other recorded check has no twin here.
            for (String id : recorded) if (!adoptCore(c).contains(id)) throw noTwin(ADOPT, id);
        }
        a.covered("adopt");
        a.stmts.add("let previous__ = " + previousPolicy(ADOPT));
        a.bind("id", null, "instance.token_name(seed)");
        a.bind("prior_out__", "Output", "purposes.spent_output(self.inputs, seed)");
        a.bind("prior_id__", null, "instance.id_of(prior_out__.value, previous__)");
        // JuLC's priorOk: length, then AddressLib.isScriptAddress && credentialHash == previous on the credential's data
        // (its switch: another tag or a missing or non-bytes hash fails, extra fields are not read); a local computed in
        // order, before the prior datum is read.
        // The credential is the address's field 0, read by position (the address's tag unread), as JuLC's accessor reads it,
        // and only behind the length test, as JuLC's `&&` reads prior.address() (#244 r4 V109).
        used.add("j__prior_credential");
        a.conj(recordedCheck(ADOPT, "check:priorOk"), "builtin.length_of_bytearray(prior_id__) == 32 && j__ledger.credential_is_script("
                + "j__prior_credential(prior_out__)) && j__ledger.credential_hash(j__prior_credential(prior_out__)) == previous__", true);
        a.bind("prior_data__", "Data", "instance.inline_datum(prior_out__)");
        // As JuLC's Builtins.constrTag: data that is not a constructor fails rather than answering False.
        a.conj(recordedCheck(ADOPT, "check:shapeOk"), "builtin.fst_pair(builtin.un_constr_data(prior_data__)) == 0 && purposes.field_count("
                + "prior_data__) == " + old.fields(), true);
        a.conj(recordedCheck(ADOPT, "check:priorBurned"), "instance.ledger_quantity(self.mint, previous__, prior_id__) == -1", true);
        a.conj(recordedCheck(ADOPT, "check:mintOk"), "instance.mints_exactly_one(self.mint, policy, id)", true);
        a.bind("output", null, "instance.unique_output_with(self.outputs, policy, id)");
        a.conj(recordedCheck(ADOPT, "check:addressOk"), "instance.is_state_address_of(output.address, policy, " + bool(c.stakeSelf())
                + ") && instance.has_no_reference_script(output)", true);
        if (t.hasCtx()) {
            a.conj(recordedCheck(ADOPT, "check:ctxOk"), "context.verify(ctx, self, 0, False, " + k("max_validity_ms") + ")", true);
        }
        a.stmts.add("expect prior__: " + type(prior.type()) + " = prior_data__");
        a.bind("initial", resultType(t, "State"), call(t, null));
        a.stmts.add("let initial_data: Data = initial");
        a.conj(recordedCheck(ADOPT, "check:datumOk"), "instance.inline_datum(output) == initial_data && instance.datum_fits(initial, "
                + k("max_datum_bytes") + ")", true);
        a.stmts.add("let lovelace__ = instance.ledger_lovelace(prior_out__.value)");
        a.conj(recordedCheck(ADOPT, "check:valueOk"), "lovelace__ >= " + k("min_ada") + " && instance.exact_value(output.value, policy, id,"
                + " lovelace__)", true);
        for (String id : outputCore(c)) {
            if (id.startsWith("invariant:")) a.conj(recordedCheck(ADOPT, id), invariant(ADOPT, id, "initial"), true);
            else a.conj(recordedCheck(ADOPT, id), quorumShape(ADOPT, id, "initial"), true);
        }
        for (String pair : paramsQuorums(c)) {
            String id = "paramsQuorum:" + pair;
            String[] kt = pair.split(",", -1);
            a.conj(recordedCheck(ADOPT, id), "auth.quorum_well_formed(" + path(ADOPT, id, kt[0]) + ", " + path(ADOPT, id, kt[1]) + ")", true);
        }
        return "Adopt { " + String.join(", ", pattern) + " } -> {\n" + indent(a.body(), 2) + "}\n";
    }

    /** I41: a migrating destroy's allocation, {@code purposes.migrated(…)} with the lovelace the instance keeps. */
    private String migratedTwin(TransitionIR t, String arm, String id) {
        if (t.migrateTo() == null || t.returns() != TransitionIR.Returns.PAYOUTS) throw noTwin(arm, id);
        String kept = k("in_lovelace") + (t.hasCtx() ? " + ctx.received" : "") + " - payout.total(payouts)";
        return "purposes.migrated(self, own_ref, " + path(arm, id, t.migrateTo()) + ", " + kept + ")";
    }

    // ---- keyed objects (ADR-0016): ValidatorGenerator's insertObject, removeMethod, keyedTransition, linkMethod
    //
    // Each arm computes the JuLC locals in their order (every one that can fail is forced where it stands), then checks
    // the conjunction in the JuLC order. The traced helpers (inserted, keyedContinues, retires) are emitted into the
    // validator module (j__inserted, j__keyed_continues, j__retires), the others are joust/keyed's.

    /** The constructor tag of the Link spend redeemer: after every action and destroy (ValidatorGenerator's linkTag). */
    private long linkTag() {
        return c.spendTransitions().size() + c.ownedSpendTransitions().size();
    }

    /** {@code #"<hex>"}: an Aiken byte-array literal. */
    private static String hex(byte[] bytes) {
        var sb = new StringBuilder("#\"");
        for (byte x : bytes) sb.append(String.format("%02x", x & 0xff));
        return sb.append('"').toString();
    }

    /** The keyed type's typeId literal (I2OSP(len(name), 1) ++ utf8(name), ADR-0016 D2). */
    private static String typeId(ContractIR.OwnedIR o) {
        return hex(o.keyed().typeId());
    }

    /** {@code maxKeyBytes} zero bytes: the envelope's widest next (D2). */
    private static String zeros(ContractIR.OwnedIR o) {
        return hex(new byte[o.keyed().maxKeyBytes()]);
    }

    /**
     * {@code InitInsert_<m> { … } -> { … }}: MINT Insert_m (ValidatorGenerator's insertObject, ADR-0016 D4a, I46). Locals in
     * the JuLC order: the shared state (only when the method reads it), the method's result, the insertion (j__inserted),
     * the signed key, the outputs; the conjunction insertOk, ctxOk, keySigned, then the new object's checks.
     */
    private String insertArm(TransitionIR t) {
        String arm = "mint:" + t.variant();
        var o = c.ownedOf(t);
        var k = o.keyed();
        Arm a = new Arm(arm);
        var pattern = new ArrayList<String>(List.of("instance: r__instance", "anchor: r__anchor"));
        for (ParamIR p : t.params()) {
            var bp = param(t, p.name());
            pattern.add(label(bp) + ": " + local(bp));
        }
        if (t.hasCtx()) pattern.add("ctx");
        if (t.hasFunds() || t.resultEvents() || t.returns() != TransitionIR.Returns.STATE) throw noTwin(arm, "run:" + t.method());
        var recordedIds = new LinkedHashSet<String>();
        for (var ch : recordedFor(arm)) recordedIds.add(ch.id());
        var core = core(c, arm);
        for (String id : recordedIds) if (!core.contains(id)) throw noTwin(arm, id);
        a.covered("keyedInit");
        if (t.shared()) a.stmts.add("expect shared: State = objects.shared_state(self, policy, r__instance, " + bool(c.stakeSelf()) + ")");
        // JuLC's insertObject computes ctxOk before the method and the insertion (review r3 C17); its conjunction checks
        // insertOk first.
        String ctxOk = t.hasCtx() ? a.early(recordedCheck(arm, "check:ctxOk"), "context.verify(ctx, self, 0, " + bool(t.payable()) + ", "
                + k("max_validity_ms") + ")") : null;
        a.bind("made", resultType(t, ownedType(o)), call(t, null));
        used.add("j__inserted");
        String lovelace = k("min_ada") + (t.hasCtx() ? " + ctx.received" : "");
        a.conj(recordedCheck(arm, "check:insertOk"), "j__inserted(self, policy, r__anchor, r__instance, " + typeId(o) + ", " + k.nodeTag()
                + ", " + k.keyIndex() + ", " + k.maxKeyBytes() + ", " + zeros(o) + ", " + k.cooldownMs() + ", " + k.windowMs() + ", made, "
                + lovelace + ")", true);
        if (ctxOk != null) a.place(ctxOk);
        if (k.signedKey()) {
            // I53: the key is a 28-byte key hash that signed the insert.
            String key = "made." + b.field(ownedType(o), k.keyField());
            a.conj(recordedCheck(arm, "check:keySigned"), "builtin.length_of_bytearray(" + key + ") == 28 && context.signed_by(self, " + key
                    + ")", true);
        }
        ownedOutputs(a, arm, o, "made");
        return initCtor(t) + " { " + String.join(", ", pattern) + " } -> {\n" + indent(a.body(), 2) + "}\n";
    }

    /** The checks of a new or continuing owned object {@code subject} (outputChecks): invariants (contract code), quorum shapes. */
    private void ownedOutputs(Arm a, String arm, ContractIR.OwnedIR o, String subject) {
        for (String id : ownedOutputCore(c, o.type())) {
            if (id.startsWith("invariant:")) a.conj(recordedCheck(arm, id), invariant(arm, id, subject), true);
            else a.conj(recordedCheck(arm, id), ownedQuorumShape(arm, id, o, subject), true);
        }
    }

    /** {@code quorumShape:<keys>,<threshold>} of an owned type: the quorum kept in the object is well formed. */
    private String ownedQuorumShape(String arm, String id, ContractIR.OwnedIR o, String subject) {
        String pair = id.substring("quorumShape:".length());
        String[] kt = pair.split(",", -1);
        if (!ownedQuorums(c, o.type()).contains(pair) || kt.length != 2 || kt[0].contains(".") || kt[1].contains(".")) throw noTwin(arm, id);
        String t = ownedType(o);
        return "auth.quorum_well_formed(" + subject + "." + b.field(t, kt[0]) + ", " + subject + "." + b.field(t, kt[1]) + ")";
    }

    /**
     * {@code Remove_<T> { anchor, removed } -> { … }}: MINT Remove_T (ValidatorGenerator's removeMethod, ADR-0016 D5, I49):
     * burns node {@code removed} and relinks its predecessor {@code anchor} past it.
     */
    private String removeArm(ContractIR.OwnedIR o) {
        String arm = "mint:Remove_" + o.simple();
        var k = o.keyed();
        Arm a = new Arm(arm);
        var recordedIds = new LinkedHashSet<String>();
        for (var ch : recordedFor(arm)) recordedIds.add(ch.id());
        if (!recordedIds.equals(new LinkedHashSet<>(core(c, arm)))) {
            for (String id : recordedIds) if (!core(c, arm).contains(id)) throw noTwin(arm, id);
        }
        a.covered("remove");
        String staked = bool(c.stakeSelf());
        a.conj(recordedCheck(arm, "check:distinct"), "anchor != removed", true);
        a.bind("prev", null, "purposes.spent_output(self.inputs, anchor)");
        a.bind("gone", null, "purposes.spent_output(self.inputs, removed)");
        a.bind("pd", "Data", "instance.inline_datum(prev)");
        a.bind("nd", "Data", "instance.inline_datum(gone)");
        a.bind("of", null, "builtin.un_b_data(keyed.field_at(nd, 0))");
        a.bind("removed_key", null, "keyed.key_of(nd, " + k.nodeTag() + ", " + k.keyIndex() + ")");
        a.stmts.add("let removed_tok = keyed.key_id(of, " + typeId(o) + ", removed_key)");
        // N is a live node (never a head or a retired node) of this type, bound to its token (I51); id_of fails only when the
        // first two hold, as JuLC's `&&` evaluates it.
        a.conj(recordedCheck(arm, "check:removedOk"), "builtin.fst_pair(builtin.un_constr_data(nd)) == " + k.nodeTag()
                + " && instance.is_state_address_of(gone.address, policy, " + staked + ") && instance.id_of(gone.value, policy) == removed_tok", true);
        a.bind("prev_key", null, "keyed.key_of(pd, " + k.nodeTag() + ", " + k.keyIndex() + ")");
        a.bind("prev_tok", null, "keyed.neighbour(self, policy, anchor, prev, pd, of, " + typeId(o) + ", prev_key, " + linkTag() + ", "
                + staked + ")");
        a.conj(recordedCheck(arm, "check:adjacent"), "builtin.un_b_data(keyed.field_at(pd, 1)) == removed_key", true);
        a.bind("upper", null, "keyed.link_upper(self.validity_range, pd, " + k.cooldownMs() + ", " + k.windowMs() + ")");
        a.conj(recordedCheck(arm, "check:burnOk"), "keyed.mints_exactly(self.mint, policy, removed_tok, -1)", true);
        a.conj(recordedCheck(arm, "check:relinkOk"), "keyed.relinked(self, policy, prev, pd, prev_tok, builtin.un_b_data(keyed.field_at(nd, 1)),"
                + " upper)", true);
        a.conj(recordedCheck(arm, "check:burned"), "keyed.no_output_with(self.outputs, policy, removed_tok)", true);
        return "Remove_" + o.simple() + " { anchor, removed } -> {\n" + indent(a.body(), 2) + "}\n";
    }

    /**
     * A keyed node's action or destroy (ValidatorGenerator's transition, then keyedTransition): the checks it shares with
     * plain owned methods, then per result the continuing node (j__keyed_continues), the retired node (j__retires) or the
     * removal (bound, allocated, burned, paid, viaRemove), each in the JuLC order.
     */
    private SpendArm keyedSpendArm(TransitionIR t) {
        String arm = "spend:" + t.variant();
        var o = c.ownedOf(t);
        var k = o.keyed();
        Arm a = new Arm(arm);
        var pattern = new ArrayList<String>();
        for (ParamIR p : t.params()) {
            var bp = param(t, p.name());
            pattern.add(label(bp) + ": " + local(bp));
        }
        if (t.hasCtx()) pattern.add("ctx");
        if (t.resultEvents()) pattern.add("events: r__events");
        if (t.moves() || t.admits() || t.hasFunds()) throw noTwin(arm, "run:" + t.method());
        var core = keyedCore(c, t);
        for (var ch : recordedFor(arm)) if (!core.contains(ch.id())) throw noTwin(arm, ch.id());
        for (String id : List.of("ownInput", "instanceId", "kind:node:" + o.simple(), "inlineDatum")) a.covered(id);
        for (var rd : t.reads()) a.stmt("reads:" + rd.name(), readStmt(t, arm, "reads:" + rd.name()));
        for (String f : t.signedBy()) {
            a.conj(recordedCheck(arm, "signed:" + f), "context.signed_by(self, current." + subjectField(t, f) + ")", true);
        }
        for (String f : t.validAfter()) {
            a.conj(recordedCheck(arm, "after:" + f), "context.starts_at_or_after(self.validity_range, current." + subjectField(t, f) + ")", true);
        }
        for (String f : t.validBefore()) {
            a.conj(recordedCheck(arm, "before:" + f), "context.ends_at_or_before(self.validity_range, current." + subjectField(t, f) + ")", true);
        }
        String received = t.hasCtx() ? " + ctx.received" : "";
        if (t.hasCtx()) {
            String id = "ctxValid:" + (t.destroys() && !t.retire() ? "in" : "in-minAda") + ":" + pay(t);
            a.conj(recordedCheck(arm, id), ctxValid(id, true), true);
        }
        if (t.quorumKeys() != null) {
            String id = "quorum:" + t.quorumKeys();
            a.conj(recordedCheck(arm, id), "auth.quorum_of(self, " + subjectPath(t, arm, id, t.quorumKeys()) + ", "
                    + subjectPath(t, arm, id, t.quorumThreshold()) + ")", true);
        }
        for (String f : t.authorizedBy()) {
            String id = "authorized:" + f;
            a.conj(recordedCheck(arm, id), "auth.authorized(self, " + subjectPath(t, arm, id, f) + ", policy, id, " + spendTag(t) + ", "
                    + k("joust_verifiers") + ")", true);
        }
        if (t.shared()) {
            a.stmt("sharedState", "expect shared: State = objects.shared_state(self, policy, held_instance, " + bool(c.stakeSelf()) + ")");
        }
        String node = "self, own, policy, id, " + typeId(o) + ", held, " + k.keyIndex();
        String in = k("in_lovelace");
        switch (t.returns()) {
            case STATE, RESULT -> {
                String lovelace = in + received;
                if (t.returns() == TransitionIR.Returns.RESULT) {
                    a.bind("result", resultType(t, null), call(t, "current"));
                    a.stmts.add("let payouts: List<Payout> = " + (t.resultPayouts() ? "result.payouts" : "[]"));
                    a.stmts.add("let next: " + type(ownedType(o)) + " = result.state");
                    lovelace = lovelace + " - payout.total(payouts)";
                } else {
                    a.bind("next", resultType(t, ownedType(o)), call(t, "current"));
                }
                used.add("j__keyed_continues");
                a.conj(recordedCheck(arm, "check:continues"), "j__keyed_continues(" + node + ", next, " + zeros(o) + ", " + lovelace + ")", true);
                if (t.returns() == TransitionIR.Returns.RESULT) {
                    a.conj(recordedCheck(arm, "check:paid"), "payout.paid(self.outputs, own_ref, payouts)", true);
                }
                ownedOutputs(a, arm, o, "next");
            }
            case PAYOUTS, SETTLE -> {
                if (t.returns() == TransitionIR.Returns.SETTLE) {
                    a.bind("result", resultType(t, null), call(t, "current"));
                    a.stmts.add("let payouts: List<Payout> = " + (t.resultPayouts() ? "result.payouts" : "[]"));
                } else {
                    a.bind("payouts", resultType(t, "List<Payout>"), call(t, "current"));
                }
                if (t.retire()) {
                    // I55: everything but the deposit is paid out; the node stays, retired, with its token and deposit.
                    a.conj(recordedCheck(arm, "check:allocated"), "payout.total(payouts) == " + in + " - " + k("min_ada"), true);
                    a.conj(recordedCheck(arm, "check:paid"), "payout.paid(self.outputs, own_ref, payouts)", true);
                    used.add("j__retires");
                    a.conj(recordedCheck(arm, "check:continues"), "j__retires(" + node + ")", true);
                } else {
                    a.conj(recordedCheck(arm, "check:bound"), "keyed.key_bound(id, " + typeId(o) + ", held, " + k.keyIndex() + ")", true);
                    a.conj(recordedCheck(arm, "check:allocated"), "payout.total(payouts) == " + in + received, true);
                    a.conj(recordedCheck(arm, "check:burned"), "instance.ledger_quantity(self.mint, policy, id) == -1", true);
                    a.conj(recordedCheck(arm, "check:paid"), "payout.paid(self.outputs, own_ref, payouts)", true);
                    // I49: only Remove_T naming this input burns it; fails when the transaction runs no mint of the policy.
                    a.conj(recordedCheck(arm, "check:viaRemove"), "keyed.removed_by(self, policy, " + lifecycleTag("Remove_" + o.simple())
                            + ", own_ref)", true);
                }
            }
        }
        if (t.resultEvents()) a.conj(recordedCheck(arm, "events"), "r__events == result.events", true);
        return new SpendArm(ctor(t), pattern.isEmpty() ? null : String.join(", ", pattern), a.body());
    }

    /**
     * A field path of what {@code t} acts on: {@code params.<f>}, or a field of its subject ({@code current}, the owned
     * record of an owned method), as ValidatorGenerator's {@code field(path)}.
     */
    private String subjectPath(TransitionIR t, String arm, String id, String path) {
        if (path.startsWith("params.") || !t.owned()) return path(arm, id, path);
        if (path.isEmpty() || path.contains(".")) throw noTwin(arm, id);
        return "current." + subjectField(t, path);
    }

    /**
     * The Link clause (ValidatorGenerator's linkMethod, I48): on a keyed token, the policy's mint redeemer is an Insert_* or
     * Remove_T of the node's own type naming this input as its anchor.
     */
    private String linkBody() {
        Arm a = new Arm(LINK);
        ValidatorGenerator.Check ch = null;
        for (var x : recordedFor(LINK)) {
            if (!x.id().equals("link")) throw noTwin(LINK, x.id());
            ch = x;
        }
        if (ch == null) throw noTwin(LINK, "link");
        a.stmts.add("let tag = builtin.fst_pair(builtin.un_constr_data(instance.inline_datum(own.output)))");
        a.bind("rd", "Data", "keyed.mint_redeemer(self, policy)");
        a.stmts.add("let op = builtin.fst_pair(builtin.un_constr_data(rd))");
        a.stmts.add(force("op"));
        a.stmts.add("let me: Data = own_ref");
        var arms = new ArrayList<String>();
        for (var o : c.keyedTypes()) {
            var kd = o.keyed();
            String own = "(tag == " + kd.headTag() + " || tag == " + kd.nodeTag() + " || tag == " + kd.retiredTag() + ")";
            var ops = new ArrayList<String>();
            var inserts = c.ownedInits().stream().filter(t -> t.ownedType().equals(o.type())).map(t -> "op == " + lifecycleTag(t.variant()))
                    .toList();
            if (!inserts.isEmpty()) ops.add("(" + String.join(" || ", inserts) + ") && keyed.field_at(rd, 1) == me");
            if (inserts.isEmpty() && c.removals(o).isEmpty()) ops.add("False");
            if (!c.removals(o).isEmpty()) ops.add("op == " + lifecycleTag("Remove_" + o.simple()) + " && keyed.field_at(rd, 0) == me");
            arms.add(own + " && (" + String.join(" || ", ops.stream().map(x -> "(" + x + ")").toList()) + ")");
        }
        a.conj(ch, String.join(" || ", arms.stream().map(x -> "(" + x + ")").toList()), false);
        return a.body();
    }

    /** j__inserted, j__keyed_continues, j__retires: the traced keyed helpers the arms used (ValidatorGenerator's keyedHelpers). */
    private String keyedFns() {
        var sb = new StringBuilder();
        String staked = bool(c.stakeSelf());
        if (used.contains("j__inserted")) {
            k("max_datum_bytes");
            sb.append("/// D4a 1-6 (ValidatorGenerator's `inserted`): the anchor spent with Link and bound to its token (I48, I51); key(A) < key <\n")
                    .append("/// A.next, 1 <= |key| <= maxKey (I46); the cooldown and window (I54); the mint is exactly the new token; the anchor is\n")
                    .append("/// relinked to the key; exactly one output holds the new token, at the state address, without a reference script, with\n")
                    .append("/// Keyed_T(instance, A.next, upper, value), whose envelope fits, and exactly `lovelace` plus the token.\n");
            String body = "let anchor = purposes.spent_output(self.inputs, ref)\n" + force("anchor") + "\n"
                    + "let ad = instance.inline_datum(anchor)\n" + force("ad") + "\n"
                    + "let anchor_key = keyed.key_of(ad, node, key_index)\n" + force("anchor_key") + "\n"
                    + "let anchor_tok = keyed.neighbour(self, policy, ref, anchor, ad, of, type_id, anchor_key, " + linkTag() + ", " + staked + ")\n"
                    + force("anchor_tok") + "\n"
                    + "let upper = keyed.link_upper(self.validity_range, ad, cooldown, window)\n" + force("upper") + "\n"
                    + "let key = builtin.un_b_data(keyed.field_at(value, key_index))\n" + force("key") + "\n"
                    + "let after = builtin.un_b_data(keyed.field_at(ad, 1))\n" + force("after") + "\n"
                    + "let place_ok = keyed.placed(anchor_key, key, after, max_key)\n" + forceBool("place_ok") + "\n"
                    + "let id = keyed.key_id(of, type_id, key)\n"
                    + "let mint_ok = instance.mints_exactly_one(self.mint, policy, id)\n" + forceBool("mint_ok") + "\n"
                    + "let relink_ok = keyed.relinked(self, policy, anchor, ad, anchor_tok, key, upper)\n" + forceBool("relink_ok") + "\n"
                    + "let out = instance.unique_output_with(self.outputs, policy, id)\n" + force("out") + "\n"
                    + "let shape_ok = instance.is_state_address_of(out.address, policy, " + staked + ") && instance.has_no_reference_script(out)\n" + forceBool("shape_ok") + "\n"
                    + "let datum_ok = instance.inline_datum(out) == keyed.keyed_datum(node, of, after, upper, value) && instance.datum_fits(\n"
                    + "  keyed.keyed_datum(node, of, zeros, keyed.time_placeholder, value),\n  max_datum_bytes,\n)\n" + forceBool("datum_ok") + "\n"
                    + "let value_ok = instance.exact_value(out.value, policy, id, lovelace)\n" + forceBool("value_ok") + "\n"
                    + helperConj("inserted", List.of("place_ok", "placeOk", "mint_ok", "mintOk", "relink_ok", "relinkOk", "shape_ok", "shapeOk",
                    "datum_ok", "datumOk", "value_ok", "valueOk"));
            sb.append("fn j__inserted(\n  self: Transaction,\n  policy: PolicyId,\n  ref: OutputReference,\n  of: ByteArray,\n  type_id: ByteArray,\n")
                    .append("  node: Int,\n  key_index: Int,\n  max_key: Int,\n  zeros: ByteArray,\n  cooldown: Int,\n  window: Int,\n  value: Data,\n")
                    .append("  lovelace: Int,\n) -> Bool {\n").append(indent(body, 2)).append("}\n\n");
        }
        if (used.contains("j__keyed_continues")) {
            k("max_datum_bytes");
            k("min_ada");
            sb.append("/// I50/I51 (ValidatorGenerator's `keyedContinues`): the token is the node's own; the unique output holding it is at the\n")
                    .append("/// same address, without a reference script, with exactly `lovelace` and the token, and the node's datum with only the\n")
                    .append("/// value replaced by `next_value` (the arm's next: a protected name is bound only by let/expect), which keeps the key;\n")
                    .append("/// its envelope fits (I13 amended).\n");
            String body = "let of = builtin.un_b_data(keyed.field_at(held, 0))\n"
                    + "let tag = builtin.fst_pair(builtin.un_constr_data(held))\n"
                    + "let key_kept = keyed.field_at(next_value, key_index) == keyed.field_at(keyed.field_at(held, 3), key_index)\n" + forceBool("key_kept") + "\n"
                    + "let datum = keyed.keyed_datum(tag, of, builtin.un_b_data(keyed.field_at(held, 1)), builtin.un_i_data(keyed.field_at(held, 2)), next_value)\n"
                    + "let out = instance.unique_output_with(self.outputs, policy, id)\n" + force("out") + "\n"
                    + "let same_address = out.address == own.output.address\n" + forceBool("same_address") + "\n"
                    + "let datum_ok = instance.inline_datum(out) == datum\n" + forceBool("datum_ok") + "\n"
                    + "let no_ref = instance.has_no_reference_script(out)\n" + forceBool("no_ref") + "\n"
                    + "let fits = instance.datum_fits(keyed.keyed_datum(tag, of, zeros, keyed.time_placeholder, next_value), max_datum_bytes)\n" + forceBool("fits") + "\n"
                    + "let value_ok = lovelace >= min_ada && instance.exact_value(out.value, policy, id, lovelace)\n" + forceBool("value_ok") + "\n"
                    + "let bound = keyed.key_bound(id, type_id, held, key_index)\n"
                    + helperConj("keyedContinues", List.of("bound", "keyBound(id, typeId, held, keyIndex)", "key_kept", "keyKept", "same_address",
                    "sameAddress", "datum_ok", "datumOk", "no_ref", "noRefScript", "fits", "fits", "value_ok", "valueOk"));
            sb.append("fn j__keyed_continues(\n  self: Transaction,\n  own: Input,\n  policy: PolicyId,\n  id: ByteArray,\n  type_id: ByteArray,\n")
                    .append("  held: Data,\n  key_index: Int,\n  next_value: Data,\n  zeros: ByteArray,\n  lovelace: Int,\n) -> Bool {\n")
                    .append(indent(body, 2)).append("}\n\n");
        }
        if (used.contains("j__retires")) {
            k("min_ada");
            sb.append("/// I55 (ValidatorGenerator's `retires`): the node's own token continues retired: same address, inline Retired_T(instance,\n")
                    .append("/// next, linkedAt, key), no reference script, at least the deposit and nothing but the token.\n");
            String body = "let parts = builtin.un_constr_data(held)\n"
                    + "let retired =\n  builtin.constr_data(\n    builtin.fst_pair(parts) + 1,\n    [\n      builtin.head_list(builtin.snd_pair(parts)),\n"
                    + "      keyed.field_at(held, 1),\n      keyed.field_at(held, 2),\n      keyed.field_at(keyed.field_at(held, 3), key_index),\n    ],\n  )\n"
                    + "let out = instance.unique_output_with(self.outputs, policy, id)\n" + force("out") + "\n"
                    + "let lovelace = instance.ledger_lovelace(out.value)\n"
                    + "let same_address = out.address == own.output.address\n" + forceBool("same_address") + "\n"
                    + "let datum_ok = instance.inline_datum(out) == retired\n" + forceBool("datum_ok") + "\n"
                    + "let no_ref = instance.has_no_reference_script(out)\n" + forceBool("no_ref") + "\n"
                    + "let value_ok = lovelace >= min_ada && instance.exact_value(out.value, policy, id, lovelace)\n" + forceBool("value_ok") + "\n"
                    + "let bound = keyed.key_bound(id, type_id, held, key_index)\n"
                    + helperConj("retires", List.of("bound", "keyBound(id, typeId, held, keyIndex)", "same_address", "sameAddress", "datum_ok",
                    "datumOk", "no_ref", "noRefScript", "value_ok", "valueOk"));
            sb.append("fn j__retires(\n  self: Transaction,\n  own: Input,\n  policy: PolicyId,\n  id: ByteArray,\n  type_id: ByteArray,\n")
                    .append("  held: Data,\n  key_index: Int,\n) -> Bool {\n").append(indent(body, 2)).append("}\n\n");
        }
        return sb.toString();
    }

    /** A traced helper's conjunction: {@code pairs} is (local, JuLC's name) twice over; each a mutation point of {@code keyed:<where>}. */
    private String helperConj(String where, List<String> pairs) {
        var sb = new StringBuilder("and {\n");
        for (int i = 0; i < pairs.size(); i += 2) {
            sb.append("  ").append(traced(mutable("keyed:" + where, pairs.get(i)), where + ": " + pairs.get(i + 1))).append(",\n");
        }
        return sb.append("}\n").toString();
    }

    // ---- batched intents (ADR-0004): ValidatorGenerator's batch()
    //
    // JuLC records each batch arm as one check (createIntent, batch, inBatch, cancelIntent): their conjunctions are plain
    // `&&`, untraced, so only the verdict and the traces of the batched actions' requires are observable. Every local the
    // JuLC function computes that can fail (an output, an inline datum, a field, a step, a redeemer lookup) is computed
    // here too, in its order.

    /** The batched actions' intent types (ADR-0004 D2): IntentCall (one constructor per batched action) and Intent. */
    private String intentTypes() {
        var sb = new StringBuilder();
        sb.append("/// The batched action an intent asks for, with its arguments (").append(c.validatorName()).append(".IntentCall).\n");
        sb.append("pub type IntentCall {\n");
        for (TransitionIR t : c.batched()) {
            var fs = new ArrayList<String>();
            for (ParamIR p : t.params()) {
                var bp = param(t, p.name());
                fs.add(label(bp) + ": " + type(bp.type()));
            }
            sb.append("  ").append(intentCtor(t)).append(fs.isEmpty() ? "" : " { " + String.join(", ", fs) + " }").append("\n");
        }
        sb.append("}\n\n");
        sb.append("/// An intent's datum (").append(c.validatorName()).append(".Intent, ADR-0004 D2).\n");
        sb.append("pub type Intent {\n  instance: ByteArray,\n  owner: ByteArray,\n  refund: Address,\n  deadline: Int,\n  received: Int,\n")
                .append("  call: IntentCall,\n}\n\n");
        return sb.toString();
    }

    /** The constructor tag of Batch in Calls: after every action and destroy (ValidatorGenerator's batchTag). */
    private long batchTag() {
        return c.spendTransitions().size() + c.ownedSpendTransitions().size();
    }

    /**
     * {@code CreateIntent { seed, intent } -> { … }} (ValidatorGenerator's createIntent, I22): signed by its owner, under a
     * 32-byte instance id, its exact output and datum, at least its payment and the deposit; received is zero unless the
     * action is payable.
     */
    private String createIntentArm() {
        Arm a = new Arm(CREATE_INTENT);
        ValidatorGenerator.Check ch = null;
        for (var x : recordedFor(CREATE_INTENT)) {
            if (!x.id().equals("createIntent")) throw noTwin(CREATE_INTENT, x.id());
            ch = x;
        }
        if (ch == null) throw noTwin(CREATE_INTENT, "createIntent");
        used.add("j__batch");
        a.stmts.add("let id = intents.intent_id(seed)");
        a.bind("output", null, "instance.unique_output_with(self.outputs, policy, id)");
        a.stmts.add("let intent_data: Data = intent");
        a.conj(ch, "instance.seed_consumed(self.inputs, seed)", true);
        a.conj(ch, "instance.mints_exactly_one(self.mint, policy, id)", true);
        a.conj(ch, "instance.is_instance_token(intent.instance)", true);
        a.conj(ch, "builtin.length_of_bytearray(intent.owner) == 28 && context.signed_by(self, intent.owner)", true);
        a.conj(ch, "instance.is_state_address_of(output.address, policy, " + bool(c.stakeSelf()) + ") && instance.has_no_reference_script(output)", true);
        // As JuLC's OutputLib.getInlineDatum: an output without an inline datum fails rather than answering False.
        a.conj(ch, "instance.inline_datum(output) == intent_data && instance.datum_fits(intent_data, " + k("max_datum_bytes") + ")", true);
        a.stmts.add("let lovelace__ = instance.ledger_lovelace(output.value)");
        a.conj(ch, "instance.exact_value(output.value, policy, id, lovelace__) && lovelace__ >= intent.received + intents.intent_deposit", true);
        a.conj(ch, "if j__payable(intent.call) {\n  intent.received >= 0\n} else {\n  intent.received == 0\n}", true);
        return "CreateIntent { seed, intent } -> {\n" + indent(a.body(), 2) + "}\n";
    }

    /** The spend clause of a batch redeemer: its constructor pattern, guard and body (ADR-0004 D3). */
    private record BatchClause(String head, String guard, String body) {}

    private List<BatchClause> batchClauses() {
        var out = new ArrayList<BatchClause>();
        Arm batch = new Arm(BATCH);
        for (var ch : recordedFor(BATCH)) {
            if (!ch.id().equals("batch")) throw noTwin(BATCH, ch.id());
            used.add("j__batch");
            batch.conj(ch, "j__batch(self, own, policy, id, current, r__valid_from, r__valid_to)", false);
        }
        out.add(new BatchClause("Batch { valid_from: r__valid_from, valid_to: r__valid_to }", "instance.is_instance_token(id)",
                "expect current: State = instance.inline_datum(own.output)\n" + batch.body()));
        Arm in = new Arm(IN_BATCH);
        for (var ch : recordedFor(IN_BATCH)) {
            if (!ch.id().equals("inBatch")) throw noTwin(IN_BATCH, ch.id());
            // I23: the intent's instance is spent here with Batch, which applies it.
            in.conj(ch, "intents.in_batch(self, policy, intents.instance_of(instance.inline_datum(own.output)), " + batchTag() + ", "
                    + bool(c.stakeSelf()) + ")", false);
        }
        out.add(new BatchClause("InBatch", "intents.is_intent_token(id)", in.body()));
        Arm cancel = new Arm(CANCEL_INTENT);
        for (var ch : recordedFor(CANCEL_INTENT)) {
            if (!ch.id().equals("cancelIntent")) throw noTwin(CANCEL_INTENT, ch.id());
            // I23: the owner signs and the intent token burns.
            // JuLC's cancelIntent computes signed and burned as locals before `signed && burned` (C20): both forced.
            // Each a mutation point of its own (review r3 C20), ids cancelIntent.signed and cancelIntent.burned.
            cancel.stmts.add("let signed__ = " + mutable(CANCEL_INTENT, "context.signed_by(self, intents.owner_of(instance.inline_datum(own.output)))",
                    "cancelIntent.signed"));
            cancel.stmts.add(forceBool("signed__"));
            cancel.stmts.add("let burned__ = " + mutable(CANCEL_INTENT, "instance.ledger_quantity(self.mint, policy, id) == -1", "cancelIntent.burned"));
            cancel.stmts.add(forceBool("burned__"));
            cancel.conj(ch, "signed__ && burned__", false);
        }
        out.add(new BatchClause("CancelIntent", "intents.is_intent_token(id)", cancel.body()));
        return out;
    }

    /**
     * {@code j__payable}, {@code j__step} and {@code j__batch}: the batch fold of ValidatorGenerator's onBatch (I24, I25).
     * Over every input in ledger order, an intent of this instance (its token, the state address, field 0) is decoded,
     * stepped with Ctx from the intent and the batch's bounds, and checked: spent with InBatch, in time, burned, refunded,
     * payouts tagged with its own input, the balance never negative. The continuing output holds the last state and
     * exactly the last balance. The intent's datum is decoded with a typed {@code expect} where JuLC casts: this validator's
     * CreateIntent wrote it from a typed redeemer, so it is never ill-typed on the ledger (the M3 notes' refuse-more list).
     */
    private String batchFns() {
        k("min_ada");
        k("max_datum_bytes");
        k("max_validity_ms");
        var sb = new StringBuilder();
        sb.append("/// Whether the batched action an intent asks for is payable (ValidatorGenerator's intentPayable).\n");
        // One batched action: Aiken refuses a single-clause `when` under -D (review C6); IntentCall has one constructor, so
        // the call (decoded with its type where the intent's datum is read) is not inspected again.
        boolean one = c.batched().size() == 1;
        if (one) {
            sb.append("fn j__payable(_call: IntentCall) -> Bool {\n  ").append(bool(c.batched().get(0).payable())).append("\n}\n\n");
        } else {
            sb.append("fn j__payable(call: IntentCall) -> Bool {\n  when call is {\n");
            for (TransitionIR t : c.batched()) {
                sb.append("    ").append(intentCtor(t)).append(t.params().isEmpty() ? "" : " { .. }").append(" -> ").append(bool(t.payable())).append("\n");
            }
            sb.append("  }\n}\n\n");
        }
        sb.append("/// One step of a batch: the batched action on `s`, with Ctx `cx`; its next state and payouts (ValidatorGenerator's step).\n");
        boolean bound = one && !c.batched().get(0).params().isEmpty();
        sb.append("fn j__step(s: State, ").append(one && !bound ? "_call" : "call").append(": IntentCall, cx: Ctx) -> (State, List<Payout>) {\n")
                .append(one ? "" : "  when call is {\n");
        for (TransitionIR t : c.batched()) {
            AikenBindingReader.Method m = method(t);
            var args = new ArrayList<String>();
            var pattern = new ArrayList<String>();
            for (var p : m.params()) {
                switch (p.role()) {
                    case "state" -> args.add("s");
                    case "ctx" -> args.add("cx");
                    case "arg" -> {
                        args.add("a__" + label(p));
                        pattern.add(label(p) + ": a__" + label(p));
                    }
                    default -> throw noTwin(BATCH, "the role " + p.role() + " of the batched action " + t.method());
                }
            }
            if (t.hasFunds() || t.resultEvents() || t.resultSends() || t.resultMint() || t.resultDeposits() || !t.hasCtx()) {
                throw noTwin(BATCH, "run:" + t.method());
            }
            String call = "transitions." + m.function() + "(" + String.join(", ", args) + ")";
            String head = intentCtor(t) + (pattern.isEmpty() ? "" : " { " + String.join(", ", pattern) + " }");
            String body = switch (t.returns()) {
                case STATE -> "{\n  let next: State = " + call + "\n  (next, [])\n}";
                case RESULT -> "{\n  let r: " + resultType(t, null) + " = " + call + "\n  (r.state, " + (t.resultPayouts() ? "r.payouts" : "[]")
                        + ")\n}";
                default -> throw noTwin(BATCH, "run:" + t.method());
            };
            if (one) {
                String inner = body.substring(2, body.length() - 2);   // the block's statements, without its braces
                sb.append(indent((pattern.isEmpty() ? "" : "let " + head + " = call\n") + inner.replace("\n  ", "\n").strip() + "\n", 2));
            } else {
                sb.append(indent(head + " -> " + body + "\n", 4));
            }
        }
        sb.append(one ? "}\n\n" : "  }\n}\n\n");
        sb.append("/// SPEND Batch (ValidatorGenerator's onBatch): folds the batched actions over this instance's intents, in ledger order.\n");
        // The arm's typed own state (expect current: State) is handed in as batch_state: a protected name (current, next,
        // initial, result) is bound only by let/expect (AikenDslCorpusTest, review r12 C38).
        sb.append("fn j__batch(\n  self: Transaction,\n  own: Input,\n  policy: PolicyId,\n  id: ByteArray,\n  batch_state: State,\n  from: Int,\n  to: Int,\n")
                .append(") -> Bool {\n");
        String staked = bool(c.stakeSelf());
        // JuLC's onBatch computes fromOk, toOk and narrow as locals before the loop, and every step's checks as locals
        // before combining them (review r3 C18): each is forced where JuLC computes it.
        String body = "let from_ok = context.starts_at(self.validity_range, from)\n" + forceBool("from_ok") + "\n"
                + "let to_ok = context.ends_at(self.validity_range, to)\n" + forceBool("to_ok") + "\n"
                + "let narrow = to - from <= max_validity_ms\n" + forceBool("narrow") + "\n"
                + "let start = instance.ledger_lovelace(own.output.value) - min_ada\n"
                + "let (state, balance, applied, ok) =\n"
                + "  list.foldl(\n"
                + "    self.inputs,\n"
                + "    (batch_state, start, 0, True),\n"
                + "    fn(input, acc) {\n"
                + "      let tok = intents.intent_token_of(input.output.value, policy)\n"
                + "      if intents.is_intent_token(tok) && instance.is_state_address_of(input.output.address, policy, " + staked + ") {\n"
                + "        let d = instance.inline_datum(input.output)\n"
                + "        if intents.instance_of(d) == id {\n"
                + "          let (s, b, n, good) = acc\n"
                + "          expect it: Intent = d\n"
                + "          let cx = Ctx { caller: it.owner, received: it.received, balance: b, valid_from: from, valid_to: to }\n"
                + "          let (stepped, payouts) = j__step(s, it.call, cx)\n"
                + "          let next_balance = b + it.received - payout.total(payouts)\n"
                + "          let rd = intents.redeemer_of(self, input)\n"
                + "          expect j__seq(rd)\n"
                + "          let via_in_batch = " + mutable(BATCH, "builtin.fst_pair(builtin.un_constr_data(rd)) == " + (batchTag() + 1) + "") + "\n"
                + "          " + forceBool("via_in_batch") + "\n"
                + "          let in_time = " + mutable(BATCH, "to <= it.deadline") + "\n"
                + "          " + forceBool("in_time") + "\n"
                + "          let burned = " + mutable(BATCH, "instance.ledger_quantity(self.mint, policy, tok) == -1") + "\n"
                + "          " + forceBool("burned") + "\n"
                + "          let refunded = " + mutable(BATCH, "intents.refunded(self.outputs, it.refund, input.output_reference, instance.ledger_lovelace(input.output.value) - it.received)") + "\n"
                + "          " + forceBool("refunded") + "\n"
                + "          let paid = " + mutable(BATCH, "payout.paid(self.outputs, input.output_reference, payouts)") + "\n"
                + "          " + forceBool("paid") + "\n"
                + "          let solvent = " + mutable(BATCH, "next_balance >= 0") + "\n"
                + "          " + forceBool("solvent") + "\n"
                + "          let step_ok = via_in_batch && in_time && burned && refunded && paid && solvent\n"
                + "          (stepped, next_balance, n + 1, good && step_ok)\n"
                + "        } else {\n"
                + "          acc\n"
                + "        }\n"
                + "      } else {\n"
                + "        acc\n"
                + "      }\n"
                + "    },\n"
                + "  )\n"
                + "let continues = instance.continues(self, own, policy, id, state, balance + min_ada, min_ada, max_datum_bytes)\n"
                + forceBool("continues") + "\n"
                + "and {\n" + String.join("", List.of("from_ok", "to_ok", "narrow", "ok", "applied > 0", "continues").stream()
                        .map(x -> "  " + mutable(BATCH, x) + ",\n").toList()) + "}\n";
        used.add("j__seq");
        sb.append(indent(body, 2)).append("}\n\n");
        return sb.toString();
    }

    /** JuLC's create {@code datumOk}: the inline datum equal to the initial state and, when recorded, its size bound. */
    private String createDatumOk() {
        var ids = recordedFor(CREATE).stream().map(ValidatorGenerator.Check::id).toList();
        int d = ids.indexOf("datum"), f = ids.indexOf("datumFits");
        if (d >= 0 && f >= 0 && f < d) {
            throw new IllegalStateException("JOUST internal error (ADR-0026 I3): the create arm records datumFits before datum");
        }
        // As JuLC's OutputLib.getInlineDatum: an output without an inline datum fails rather than answering False.
        return "instance.inline_datum(output) == initial_data"
                + (f >= 0 ? " && instance.datum_fits(initial, " + k("max_datum_bytes") + ")" : "");
    }

    private boolean createHasDatum() {
        return recordedFor(CREATE).stream().anyMatch(ch -> ch.id().equals("datum"));
    }

    /** The create arm records both halves of JuLC's {@code shapeOk} (stateAddress, then noRefScript). */
    private boolean createShapeHasRefScript() {
        return recordedFor(CREATE).stream().anyMatch(ch -> ch.id().equals("noRefScript"));
    }

    private boolean createShapeHasAddress() {
        var ids = recordedFor(CREATE).stream().map(ValidatorGenerator.Check::id).toList();
        int a = ids.indexOf("stateAddress"), r = ids.indexOf("noRefScript");
        if (a >= 0 && r >= 0 && a > r) {
            throw new IllegalStateException("JOUST internal error (ADR-0026 I3): the create arm records noRefScript before stateAddress");
        }
        return a >= 0;
    }

    private String burnArm() {
        Arm a = new Arm(BURN);
        for (var ch : recordedFor(BURN)) {
            // An asset-aware contract's burn takes only reserved names (user tokens burn through ByAction, I9).
            if (ch.id().equals("onlyBurns")) {
                // ADR-0016 I49: a keyed contract's burn never takes a keyed token (only Remove_T burns one).
                a.conj(ch, c.assetAware() ? "effects.only_burns_reserved(self.mint, policy)" : c.hasKeyed() ? "keyed.only_burns(self.mint, policy)"
                        : "instance.only_burns(self.mint, policy)", false);
            } else {
                throw noTwin(BURN, ch.id());
            }
        }
        return a.body();
    }

    /** MINT ByAction (I28): input {@code by} is a state UTxO spent with a method that may mint; that arm checks the mint. */
    private String byActionArm() {
        Arm a = new Arm(BY_ACTION);
        var tags = new ArrayList<String>();
        // Every Calls constructor whose method may mint, owned ones included, in spendTag's order (JuLC's byAction; review r3
        // C12: an owned action that mints is named by ByAction too).
        for (TransitionIR t : callsOrder()) if (t.resultMint()) tags.add(String.valueOf(spendTag(t)));
        for (var ch : recordedFor(BY_ACTION)) {
            if (ch.id().equals("byAction")) a.conj(ch, "effects.by_action(self, policy, by, [" + String.join(", ", tags) + "], "
                    + bool(c.stakeSelf()) + ")", false);
            else throw noTwin(BY_ACTION, ch.id());
        }
        return a.body();
    }

    /** The prelude identifiers every spend arm starts with, emitted once before the dispatch (hoisted). */
    private static final List<String> PRELUDE = List.of("ownInput", "instanceId", "lifecycleToken", "inlineDatum");

    /** A spend arm: its constructor pattern (null: a constructor without fields) and its body. */
    private record SpendArm(String ctor, String pattern, String body) {}

    /**
     * ADR-0026 r28 (M4b, item 7): the spend handler of a contract without actions or destroys. {@link ValidatorGenerator}
     * declares no {@code Calls} and no SPEND entrypoint for it, so JuLC's multi-validator dispatch (ValidatorWrapper's
     * {@code wrapMultiValidator}) fails a spend at the script info's tag, with its fallback {@code Error}: untraced, in
     * either build, before the datum, the redeemer, the own input or its token is read. This handler does the same: it
     * reads nothing and fails without a trace. Its datum argument keeps the state's type (no cast: Aiken casts no argument
     * it is not asked to read), so the state is in the blueprint and the wire check (I1) walks it against the description's
     * {@code x-joust.state}; the redeemer is opaque Data, as JuLC reads none.
     */
    private String spendless() {
        typeNames.add("State");
        return "spend(\n  _datum: Option<State>,\n  _redeemer: Data,\n  _own_ref: OutputReference,\n  _self: Transaction,\n) {\n"
                + "  // As JuLC's validator: no SPEND entrypoint, so its dispatch fails every spend, untraced, reading nothing.\n"
                + "  fail\n}\n";
    }

    private String spendHandler(List<TransitionIR> spend) {
        typeNames.add("State");
        var arms = new ArrayList<SpendArm>();
        for (TransitionIR t : spend) arms.add(t.keyed() ? keyedSpendArm(t) : c.assetAware() ? spendArmAssets(t) : spendArm(t));
        var batchClauses = c.hasBatched() ? batchClauses() : List.<BatchClause>of();
        // Every constructor the dispatch emits counts, Link included (review r3 C16: a keyed type with one spend arm has two).
        boolean single = arms.size() == 1 && batchClauses.isEmpty() && !c.hasKeyed();
        boolean redeemerUsed = !single || arms.get(0).pattern() != null;
        var sb = new StringBuilder();
        // The datum argument keeps the state's type (the blueprint's datum schema, I1) but is only ever read as data: Aiken
        // casts no argument it is not asked to read as its type, so no State decode happens at the boundary (m1c 30092353).
        sb.append("spend(\n  datum: Option<State>,\n  ").append(redeemerUsed ? "redeemer" : "_redeemer")
                .append(": Calls,\n  own_ref: OutputReference,\n  self: Transaction,\n) {\n");
        // As JuLC's compiler, which checks the entrypoint's Optional<PlutusData> datum before the handler runs
        // (StrictBoundaryGenerator.checkOptional): Some with exactly one field, or None with none; the field is never read.
        // The check gates the body, so the compiler cannot drop it as it drops an unused argument's cast (F30).
        sb.append("  // As JuLC's boundary: the datum argument has an Option's shape (its field unread), checked first.\n");
        sb.append("  let datum_argument: Data = datum\n");
        sb.append("  expect instance.datum_option_ok(datum_argument)\n");
        sb.append("  // The state is the own input's inline datum, read explicitly (F4), never the datum argument.\n");
        // ContextsLib.findOwnInput: every input's reference read, the LAST match kept (a `find_input` stops at the first
        // and skips a malformed input after it, which JuLC refuses; a repeated reference picks the other input; #238 r5).
        sb.append("  expect Some(own) = list.foldl(self.inputs, None, fn(i, r) { if i.output_reference == own_ref { Some(i) } else { r } })\n");
        // As JuLC's AddressLib.credentialHash(ownOut.address()): either credential kind's hash, decoded, the address read by
        // position (its tag unread); any other constructor fails, as the switch does (m1c 331a1c71, V13 / Codex D3).
        sb.append("  let policy = instance.credential_hash(own.output.address)\n");
        sb.append("  // Only a UTxO holding an instance token can be spent; anything else is junk (I10).\n");
        sb.append("  let id = ").append(c.assetAware() ? "effects.lifecycle_token_of" : "instance.id_of").append("(own.output.value, policy)\n");
        sb.append("  ").append(force("id")).append("\n");
        // As JuLC's preamble statement `BigInteger inLovelace = ValuesLib.lovelaceOf(ownOut.value())`, run on every spend
        // before the arm: read here and forced, whether or not an arm reads it, so a malformed lovelace fails before a
        // transition's require can trace (#238 r8 V21).
        sb.append("  let in_lovelace = instance.ledger_lovelace(own.output.value)\n");
        sb.append("  ").append(force("in_lovelace")).append("\n");
        // As JuLC's `isInstanceToken(id) && on<Call>(r, (State) (Object) OutputLib.getInlineDatum(ownOut), …)`: the kind
        // first (an answer of False, untraced), then the datum (none, or a hash, fails), then the arm (I8 order).
        var arm = new StringBuilder();
        arm.append("expect current: State = instance.inline_datum(own.output)\n");
        if (single) {
            // One call: Aiken refuses a single-clause `when` under -D (review C6); destructure the only constructor.
            SpendArm a = arms.get(0);
            if (a.pattern() != null) arm.append("let ").append(a.ctor()).append(" { ").append(a.pattern()).append(" } = redeemer\n");
            arm.append(a.body());
        } else {
            arm.append("when redeemer is {\n");
            for (SpendArm a : arms) {
                String head = a.ctor() + (a.pattern() == null ? "" : " { " + a.pattern() + " }");
                arm.append(indent(head + " -> {\n" + indent(a.body(), 2) + "}\n", 2));
            }
            arm.append("}\n");
        }
        if (c.ownedSpendTransitions().isEmpty() && !c.hasBatched() && !c.hasKeyed()) {
            sb.append("  if " + mutable("kind:spend", "instance.is_instance_token(id)", "kind.instance") + " {\n").append(indent(arm.toString(), 4)).append("  } else {\n    False\n  }\n");
        } else {
            // Instances and objects (ADR-0003): each call checks its kind first, as JuLC's `case <Call> r -> isInstanceToken(id)
            // && on<Call>(…)` / `isObjectToken(id) [&& tag] && on<Call>(…)` (I21, I42), then reads the datum it acts on.
            var when = new StringBuilder();
            for (int i = 0; i < spend.size(); i++) {
                TransitionIR t = spend.get(i);
                SpendArm a = arms.get(i);
                var body = new StringBuilder();
                String guard;
                // Each guard's parts are mutation points of their own, "kind:<arm>" (review r3 C20: the kind and the Holding tag).
                String kindArm = "kind:spend:" + t.variant();
                if (t.keyed()) {
                    // ADR-0016 I52/I42: keyed redeemers only for 0x4B tokens, on a live node of this type (JuLC's isNode).
                    var o = c.ownedOf(t);
                    guard = mutable(kindArm, "keyed.is_key_token(id)", "kind.keyed") + " && " + mutable(kindArm,
                            "builtin.fst_pair(builtin.un_constr_data(instance.inline_datum(own.output))) == " + o.keyed().nodeTag(), "kind.node");
                    body.append("expect held: Holding = instance.inline_datum(own.output)\n");
                    boolean usesInstance = Pattern.compile("\\bheld_instance\\b").matcher(a.body()).find();
                    body.append("expect ").append(o.holding()).append(" { instance: ").append(usesInstance ? "held_instance" : "_")
                            .append(", next: _, linked_at: _, value: current } = held\n");
                } else if (t.owned()) {
                    var o = c.ownedOf(t);
                    guard = mutable(kindArm, "objects.is_object_token(id)", "kind.object") + (c.sealedHolding()
                            ? " && " + mutable(kindArm, "builtin.fst_pair(builtin.un_constr_data(instance.inline_datum(own.output))) == " + o.tag(),
                            "kind.holding") : "");
                    body.append("expect held: Holding = instance.inline_datum(own.output)\n");
                    boolean usesInstance = Pattern.compile("\\bheld_instance\\b").matcher(a.body()).find();
                    body.append(c.sealedHolding() ? "expect " : "let ").append(holdingOf(t, usesInstance ? "held_instance" : "_", "current"))
                            .append(" = held\n");
                } else {
                    guard = mutable(kindArm, "instance.is_instance_token(id)", "kind.instance");
                    body.append("expect current: State = instance.inline_datum(own.output)\n");
                }
                body.append(a.body());
                String clause = "if " + guard + " {\n" + indent(body.toString(), 2) + "} else {\n  False\n}\n";
                if (single) {
                    if (a.pattern() != null) when.append("let ").append(a.ctor()).append(" { ").append(a.pattern()).append(" } = redeemer\n");
                    when.append(clause);
                } else {
                    String head = a.ctor() + (a.pattern() == null ? "" : " { " + a.pattern() + " }");
                    when.append(indent(head + " -> {\n" + indent(clause, 2) + "}\n", 2));
                }
            }
            if (c.hasKeyed()) {
                // I48/I52: a head, node or retired node (0x4B) relinked by a structural operation naming it.
                String clause = "if " + mutable("kind:spend:Link", "keyed.is_key_token(id)", "kind.keyed") + " {\n" + indent(linkBody(), 2)
                        + "} else {\n  False\n}\n";
                when.append(indent("Link -> {\n" + indent(clause, 2) + "}\n", 2));
            }
            for (BatchClause bc : batchClauses) {
                // ADR-0004: Batch only on an instance; InBatch and CancelIntent only on intents (0x49 tokens).
                String clause = "if " + mutable("kind:spend:" + bc.head().replaceAll(" .*", ""), bc.guard(),
                        bc.guard().contains("intent") ? "kind.intent" : "kind.instance") + " {\n" + indent(bc.body(), 2) + "} else {\n  False\n}\n";
                when.append(indent(bc.head() + " -> {\n" + indent(clause, 2) + "}\n", 2));
            }
            sb.append(indent(single ? when.toString() : "when redeemer is {\n" + when + "}\n", 2));
        }
        sb.append("}\n");
        return sb.toString();
    }

    /**
     * The transition's run (run:&lt;method&gt;), typed (review C2: a transition whose result is not what the binding says
     * fails to compile). A continuing method of a subject with MerkleMaps binds its raw next state ({@code raw__}), which
     * mapsCommitted, recorded next, commits ({@code next}), as ValidatorGenerator's {@code commitAll(current, <call>, …)}.
     */
    private void runTransition(Arm a, TransitionIR t, String call) {
        boolean commits = !subjectMaps(t).isEmpty() && (t.returns() == TransitionIR.Returns.STATE || t.returns() == TransitionIR.Returns.RESULT);
        String next = commits ? "raw__" : "next";
        switch (t.returns()) {
            case STATE -> a.bind(next, resultType(t, subjectType(t)), call);
            case PAYOUTS -> a.bind("payouts", resultType(t, "List<Payout>"), call);
            case RESULT -> {
                a.bind("result", resultType(t, null), call);
                a.stmts.add("let " + next + ": " + type(subjectType(t)) + " = result.state");
            }
            case SETTLE -> a.bind("result", resultType(t, null), call);
        }
    }

    /**
     * M4: a spend arm's MerkleMap checks (ValidatorGenerator's transition and transitionAssets): mapsOpened, before the
     * method, {@code MapClaims mc = claims(tx); S opened = openAll(current, mc, policy, own.outRef())} (the method then runs
     * on {@code opened}); mapsCommitted, right after it, {@code next = commitAll(current, <result>, mc, policy, own.outRef())}.
     * Each is forced at its recorded position: a missing claim fails before the method's requires can trace, untraced, as
     * JuLC's {@code Builtins.error()} (I8 order).
     */
    private void mapsCheck(Arm a, TransitionIR t, String armName, String id, boolean[] opened) {
        var maps = subjectMaps(t);
        if (maps.isEmpty()) throw noTwin(armName, id);
        String type = subjectType(t);
        if (id.equals("mapsOpened")) {
            if (opened[0]) throw noTwin(armName, id);
            bindClaims(a);
            a.bind("opened", type(type), openAll(type, maps, subjectFields(t)));
            opened[0] = true;
            a.covered(id);
        } else {
            boolean continuing = t.returns() == TransitionIR.Returns.STATE || t.returns() == TransitionIR.Returns.RESULT;
            if (!opened[0] || !continuing) throw noTwin(armName, id);
            a.bind("next", type(type), commitAll(type, maps, subjectFields(t), "raw__", "current", "own_ref"));
            a.covered(id);
        }
    }

    private SpendArm spendArm(TransitionIR t) {
        String armName = "spend:" + t.variant();
        Arm a = new Arm(armName);
        var pattern = new ArrayList<String>();
        if (t.moves()) pattern.add("into: r__into");
        boolean[] arrived = {false};
        for (ParamIR p : t.params()) {
            var bp = param(t, p.name());
            pattern.add(label(bp) + ": " + local(bp));
        }
        if (t.hasCtx()) pattern.add("ctx");
        if (t.resultEvents()) pattern.add("events: r__events");
        boolean[] opened = {false};
        for (var ch : recordedFor(armName)) {
            String id = ch.id();
            if (PRELUDE.contains(id)) {
                a.covered(id);
                continue;
            }
            String twin = null;
            boolean strict = false;
            if (id.equals("into") && t.moves()) {
                // I43: the destination is another instance.
                twin = "instance.is_instance_token(r__into) && r__into != held_instance";
            } else if (id.equals("admittedBy") && t.moves()) {
                // I43: the destination is spent here with an @Admits action naming the object; the method sees its input state.
                a.stmt(id, "expect destination__: State = objects.admitted_by(self, policy, r__into, id, " + tags(c.admits(),
                        x -> c.ownedOf(t).type().equals(x.admitsType())) + ", " + bool(c.stakeSelf()) + ")");
            } else if ((id.equals("arrivingValue") || id.equals("arrives")) && t.admits()) {
                // I43: the object arrives by a move naming this instance (computed first, as JuLC's locals), then its value.
                var at = c.ownedOf(t.admitsType());
                String object = local(param(t, t.params().get(0).name()));
                if (!arrived[0]) {
                    a.stmts.add("let arrives__ = objects.arrives_here(self, policy, " + object + ", id, " + tags(c.moves(),
                            x -> at.type().equals(x.ownedType())) + ", " + bool(c.stakeSelf()) + ")");
                    a.stmts.add(forceBool("arrives__"));
                    arrived[0] = true;
                }
                if (id.equals("arrivingValue")) {
                    if (t.arriving() == null) throw noTwin(armName, id);
                    a.stmt(id, "expect arriving__: " + type(ownedType(at)) + " = objects.arriving_value(self, policy, " + object + ", "
                            + bool(c.stakeSelf()) + ")");
                } else {
                    twin = "arrives__";
                }
            } else if (id.equals("datum:into") && t.moves()) {
                a.covered(id);   // the continuing Holding names the destination (continues)
            } else if (id.equals("kind:object") || id.startsWith("tag:") || id.equals("datum:holding")) {
                // The object's kind and Holding tag are tested by the dispatch (I21, I42); its continuing datum by continues.
                if (!t.owned()) throw noTwin(armName, id);
                a.covered(id);
            } else if (id.equals("sharedState")) {
                if (!t.shared()) throw noTwin(armName, id);
                // I20: the instance state, read through a reference input of exactly this object's instance.
                a.stmt(id, "expect shared: State = objects.shared_state(self, policy, held_instance, " + bool(c.stakeSelf()) + ")");
            } else if (id.equals("kind:instance")) {
                // Tested by the dispatch, before the datum is read and before anything else of the arm, as JuLC's
                // `isInstanceToken(id) && on<Call>(…)` does (I8 order).
                a.covered(id);
            } else if (id.equals("burned")) {
                twin = "instance.ledger_quantity(self.mint, policy, id) == -1";
            } else if (id.equals("paid")) {
                twin = "payout.paid(self.outputs, own_ref, payouts)";
            } else if (id.equals("migrated")) {
                twin = migratedTwin(t, armName, id);
                strict = true;   // fails unless exactly one output carries the successor's token
            } else if (id.equals("payouts:none") && settles(t) && !t.resultPayouts()) {
                a.stmt(id, "let payouts: List<Payout> = []");
            } else if (id.equals("payouts:result") && settles(t) && t.resultPayouts()) {
                a.stmt(id, "let payouts: List<Payout> = result.payouts");
            } else if (id.startsWith("ctxValid:")) {
                twin = ctxValid(id, t.hasCtx());
                if (twin == null) throw noTwin(armName, id);
                // JuLC computes ctxOk as a local before the method runs: forced here, at its recorded position (M1 round 4).
                strict = true;
            } else if (id.startsWith("continues:")) {
                String l = lovelace(id.substring("continues:".length()), t.hasCtx());
                if (l == null || !l.startsWith("in_lovelace")) throw noTwin(armName, id);
                String next = t.owned() ? holdingOf(t, t.moves() ? "r__into" : "held_instance", "next") : "next";
                twin = "instance.continues(self, own, policy, id, " + next + ", " + l + ", " + k("min_ada") + ", " + k("max_datum_bytes") + ")";
                strict = true;   // it reads the continuing output's inline datum
            } else if (id.startsWith("allocated:")) {
                String l = lovelace(id.substring("allocated:".length()), t.hasCtx());
                if (l == null || !l.startsWith("in_lovelace")) throw noTwin(armName, id);
                twin = "payout.total(payouts) == " + l;
            } else if (id.equals("run:" + t.method())) {
                runTransition(a, t, call(t, opened[0] ? "opened" : "current"));
                a.covered(id);
            } else if (id.equals("mapsOpened") || id.equals("mapsCommitted")) {
                mapsCheck(a, t, armName, id, opened);
            } else if (id.startsWith("reads:")) {
                a.stmt(id, readStmt(t, armName, id));
            } else if (id.startsWith("quorum:") && id.substring(7).equals(t.quorumKeys())) {
                // On an owned method, a field of the object (ValidatorGenerator's field(path) on held.value()).
                twin = "auth.quorum_of(self, " + subjectPath(t, armName, id, t.quorumKeys()) + ", " + subjectPath(t, armName, id, t.quorumThreshold()) + ")";
            } else if (id.startsWith("authorized:") && t.authorizedBy().contains(id.substring(11))) {
                twin = "auth.authorized(self, " + subjectPath(t, armName, id, id.substring(11)) + ", policy, id, " + spendTag(t) + ", "
                        + k("joust_verifiers") + ")";
                strict = true;   // a governor's malformed redeemer fails
            } else if (id.startsWith("invariant:") && continuing(t)) {
                twin = invariant(armName, id, "next");
                strict = true;   // contract code
            } else if (id.startsWith("quorumShape:") && continuing(t)) {
                twin = t.owned() ? ownedQuorumShape(armName, id, c.ownedOf(t), "next") : quorumShape(armName, id, "next");
            } else if (id.equals("events") && settles(t) && t.resultEvents()) {
                // As JuLC's equalsData(listData(r.events()), listData(result.events())): the lists' data, compared whole.
                twin = "r__events == result.events";
            } else if (id.startsWith("signed:") && t.signedBy().contains(id.substring(7))) {
                twin = "context.signed_by(self, current." + subjectField(t, id.substring(7)) + ")";
            } else if (id.startsWith("after:") && t.validAfter().contains(id.substring(6))) {
                twin = "context.starts_at_or_after(self.validity_range, current." + subjectField(t, id.substring(6)) + ")";
            } else if (id.startsWith("before:") && t.validBefore().contains(id.substring(7))) {
                twin = "context.ends_at_or_before(self.validity_range, current." + subjectField(t, id.substring(7)) + ")";
            } else {
                throw noTwin(armName, id);
            }
            // JuLC's arm computes every check as a local, in its recorded order (signatures, bounds, ctxOk, the
            // transition, continues, allocated, burned, paid, ...), then returns their conjunction: every conjunct is
            // bound and forced at its position (I8, as m1c's Arm.conj does; review r7 on #238, Fable V15: a check that
            // fails rather than answering False, such as paid on an unreadable credential, fails untraced, as JuLC's).
            if (twin != null) a.conj(ch, twin, true);
        }
        return new SpendArm(ctor(t), pattern.isEmpty() ? null : String.join(", ", pattern), a.body());
    }

    /**
     * A spend arm of an asset-aware contract (ValidatorGenerator's transitionAssets): the plain arm's authorisation and
     * output checks, the method's funds, then one settlement of its effects (j__settle), whose parts are recorded as their
     * own identifiers and checked together, as the JuLC arm checks them.
     */
    private SpendArm spendArmAssets(TransitionIR t) {
        String armName = "spend:" + t.variant();
        Arm a = new Arm(armName);
        boolean offers = ValidatorGenerator.takesAssets(t);
        boolean receiving = t.hasFunds() && t.receives();
        var pattern = new ArrayList<String>();
        if (t.moves()) pattern.add("into: r__into");
        for (ParamIR p : t.params()) {
            var bp = param(t, p.name());
            pattern.add(label(bp) + ": " + local(bp));
        }
        if (t.hasCtx()) pattern.add("ctx");
        if (offers) pattern.add("assets_in: r__assets_in");
        if (t.resultEvents()) pattern.add("events: r__events");
        boolean settled = false;
        boolean[] opened = {false};
        boolean[] arrived = {false};
        boolean inValue = false;
        for (var ch : recordedFor(armName)) {
            String id = ch.id();
            String twin = null;
            boolean strict = false;
            // JuLC computes `inValue = unValueData(ownOutValue(own))` right before fundsLocal (ValidatorGenerator's
            // transitionAssets), which decodes the offer and the deposits in: the own value is decoded (and forced) at
            // the first of the funds' identifiers or the transition, whichever is recorded first (Codex C28).
            if (!inValue && (id.equals("funds:offered") || id.equals("funds:depositsIn") || id.equals("run:" + t.method()))) {
                a.bind("in_value", null, "effects.ledger(own.output.value)");
                inValue = true;
            }
            if (PRELUDE.contains(id) || (id.equals("kind:instance") && !t.owned()) || id.equals("assets")) {
                a.covered(id);
            } else if ((id.equals("kind:object") || id.startsWith("tag:")) && t.owned()) {
                // The object's kind and Holding tag are tested by the dispatch (I21, I42).
                a.covered(id);
            } else if (id.equals("sharedState") && t.shared()) {
                // I20: the instance state, read through a reference input of exactly this object's instance.
                a.stmt(id, "expect shared: State = objects.shared_state(self, policy, held_instance, " + bool(c.stakeSelf()) + ")");
            } else if (id.equals("into") && t.moves()) {
                // I43: the destination is another instance.
                twin = "instance.is_instance_token(r__into) && r__into != held_instance";
            } else if (id.equals("admittedBy") && t.moves()) {
                a.stmt(id, "expect destination__: State = objects.admitted_by(self, policy, r__into, id, " + tags(c.admits(),
                        x -> c.ownedOf(t).type().equals(x.admitsType())) + ", " + bool(c.stakeSelf()) + ")");
            } else if ((id.equals("arrivingValue") || id.equals("arrives")) && t.admits()) {
                var at = c.ownedOf(t.admitsType());
                String object = local(param(t, t.params().get(0).name()));
                if (!arrived[0]) {
                    a.stmts.add("let arrives__ = objects.arrives_here(self, policy, " + object + ", id, " + tags(c.moves(),
                            x -> at.type().equals(x.ownedType())) + ", " + bool(c.stakeSelf()) + ")");
                    a.stmts.add(forceBool("arrives__"));
                    arrived[0] = true;
                }
                if (id.equals("arrivingValue")) {
                    if (t.arriving() == null) throw noTwin(armName, id);
                    a.stmt(id, "expect arriving__: " + type(ownedType(at)) + " = objects.arriving_value(self, policy, " + object + ", "
                            + bool(c.stakeSelf()) + ")");
                } else {
                    twin = "arrives__";
                }
            } else if (id.equals("funds:offered") && offers) {
                a.bind("offered_in", "Value", "value.from_wire(r__assets_in)");
                a.covered(id);
            } else if (id.equals("funds:depositsIn") && receiving) {
                a.bind("deposits_in", "List<DepositClaim>", "effects.deposits_into(self, policy, id, " + k("output_verifier") + ")");
                a.covered(id);
            } else if (id.startsWith("ctxValid:")) {
                twin = ctxValid(id, t.hasCtx());
                if (twin == null) throw noTwin(armName, id);
                // JuLC computes ctxOk as a local before the method runs: forced here, at its recorded position (M1 round 4).
                strict = true;
            } else if (id.equals("run:" + t.method())) {
                if (t.hasFunds()) {
                    a.stmts.add("let funds = effects.funds_of(policy, id, " + (offers ? "offered_in" : "value.none()") + ", in_value, "
                            + (receiving ? "deposits_in" : "[]") + ")");
                }
                runTransition(a, t, call(t, opened[0] ? "opened" : "current"));
                a.covered(id);
            } else if (id.equals("mapsOpened") || id.equals("mapsCommitted")) {
                mapsCheck(a, t, armName, id, opened);
            } else if (id.startsWith("reads:")) {
                a.stmt(id, readStmt(t, armName, id));
            } else if (id.startsWith("quorum:") && id.substring(7).equals(t.quorumKeys())) {
                // On an owned method, a field of the object (ValidatorGenerator's field(path) on held.value()).
                twin = "auth.quorum_of(self, " + subjectPath(t, armName, id, t.quorumKeys()) + ", "
                        + subjectPath(t, armName, id, t.quorumThreshold()) + ")";
            } else if (id.startsWith("authorized:") && t.authorizedBy().contains(id.substring(11))) {
                twin = "auth.authorized(self, " + subjectPath(t, armName, id, id.substring(11)) + ", policy, id, " + spendTag(t) + ", "
                        + k("joust_verifiers") + ")";
                strict = true;
            } else if (id.startsWith("invariant:") && continuing(t)) {
                twin = invariant(armName, id, "next");
                strict = true;
            } else if (id.startsWith("quorumShape:") && continuing(t)) {
                twin = t.owned() ? ownedQuorumShape(armName, id, c.ownedOf(t), "next") : quorumShape(armName, id, "next");
            } else if (id.equals("events") && settles(t) && t.resultEvents()) {
                twin = "r__events == result.events";
            } else if (id.startsWith("signed:") && t.signedBy().contains(id.substring(7))) {
                twin = "context.signed_by(self, current." + subjectField(t, id.substring(7)) + ")";
            } else if (id.startsWith("after:") && t.validAfter().contains(id.substring(6))) {
                twin = "context.starts_at_or_after(self.validity_range, current." + subjectField(t, id.substring(6)) + ")";
            } else if (id.startsWith("before:") && t.validBefore().contains(id.substring(7))) {
                twin = "context.ends_at_or_before(self.validity_range, current." + subjectField(t, id.substring(7)) + ")";
            } else if (id.equals("migrated") && t.migrateTo() != null) {
                // MS1: the instance moves into its successor, without a settlement (lovelace only: migration holds no assets).
                twin = migratedTwin(t, armName, id);
                strict = true;
            } else if (id.equals("burned") && t.migrateTo() != null) {
                twin = "instance.ledger_quantity(self.mint, policy, id) == -1";
            } else if (id.equals("paid") && t.migrateTo() != null) {
                twin = "payout.paid(self.outputs, own_ref, payouts)";
            } else if (id.startsWith("settle:")) {
                // The core list (assetCore) pins every part's operands to the State IR; the settlement is emitted once.
                if (settled) throw noTwin(armName, id);
                twin = settleCall(t, armName);
                settled = true;
            } else if (SETTLE_PARTS.stream().anyMatch(id::startsWith)) {
                if (!settled) throw noTwin(armName, id);
                a.covered(id);
            } else {
                throw noTwin(armName, id);
            }
            // Every check a local computed in its recorded order, as in the plain arm (Fable V15), except the settlement:
            // JuLC calls `settle(..)` inside its returned conjunction, so it runs only when every check before it holds.
            if (twin != null) a.conj(ch, twin, !id.startsWith("settle:"));
        }
        return new SpendArm(ctor(t), pattern.isEmpty() ? null : String.join(", ", pattern), a.body());
    }

    /** The parts of a settlement recorded after its {@code settle:} identifier (one conjunct in the JuLC arm). */
    private static final List<String> SETTLE_PARTS = List.of("payouts:", "sends:", "mint:", "accepted:", "deposits:", "receives:");

    /** {@code j__settle(…)} for {@code t}: the arguments ValidatorGenerator's transitionAssets passes its settle. */
    private String settleCall(TransitionIR t, String arm) {
        used.add("j__settle");
        k("min_ada");
        k("max_datum_bytes");
        if (anySends(c) || c.hasDeposits() || c.hasReceives()) k("output_verifier");
        // An object's next datum is its Holding (I19: its instance kept, or the destination in a move, I43).
        String next = !continuing(t) ? "0" : t.owned() ? holdingOf(t, t.moves() ? "r__into" : "held_instance", "next") : "next";
        var args = new ArrayList<String>(List.of("self", "own", "policy", "id", "in_value", next,
                bool(t.destroys()), t.hasCtx() ? "ctx.received" : "0",
                t.returns() == TransitionIR.Returns.PAYOUTS ? "payouts" : t.resultPayouts() ? "result.payouts" : "[]"));
        if (anySends(c)) args.add(t.resultSends() ? "result.sends" : "[]");
        if (c.hasMints()) {
            args.add(t.resultMint() ? "result.mint" : "value.none()");
            args.add(bool(t.resultMint()));
        }
        if (anyAccepts(c)) {
            if (t.resultAccepted() && !ValidatorGenerator.takesAssets(t)) throw noTwin(arm, "accepted:result");
            args.add(t.resultAccepted() ? "result.accepted" : "value.none()");
            args.add(bool(t.resultAccepted()));
            args.add(t.resultAccepted() ? "offered_in" : "value.none()");
        }
        if (c.hasDeposits()) args.add(t.resultDeposits() ? "result.deposits" : "[]");
        if (c.hasReceives()) {
            args.add(t.hasFunds() && t.receives() ? "deposits_in" : "[]");
            args.add(bool(t.receives()));
        }
        return "j__settle(" + String.join(", ", args) + ")";
    }

    /**
     * The settlement of an asset-aware transition (ValidatorGenerator's settleHelper, with the same parameters for this
     * contract): out = in + received + accepted + mint - payouts - sends - deposits made + deposits received (I26), or for
     * a destroy exactly the burned token; payouts tagged (I7); sends claimed (I29); the user mint exact (I28); accepted ==
     * offered (I31); deposits made and refused (I40). Every local computed in its order, then the named conjunction.
     */
    private String settleFn() {
        boolean sends = anySends(c), mints = c.hasMints(), accepts = anyAccepts(c), deposits = c.hasDeposits(), receives = c.hasReceives();
        var params = new ArrayList<String>(List.of("self: Transaction", "own: Input", "policy: PolicyId", "id: ByteArray",
                "in_value: Value", "next: Data", "destroy: Bool", "received: Int", "payouts: List<Payout>"));
        if (sends) params.add("sends: List<Send>");
        if (mints) params.addAll(List.of("mint: Value", "mints: Bool"));
        if (accepts) params.addAll(List.of("accepted: Value", "accepts: Bool", "assets_in: Value"));
        if (deposits) params.add("deposits: List<Deposit>");
        if (receives) params.addAll(List.of("deposits_in: List<DepositClaim>", "receiving: Bool"));
        var sb = new StringBuilder();
        sb.append("/// Settles an asset-aware transition (the JuLC validator's `settle`): its value equation, payouts, sends, mint,\n")
                .append("/// accepted assets and deposits, each computed in the JuLC order (I8), then checked in turn.\n");
        sb.append("fn j__settle(\n");
        for (String p : params) sb.append("  ").append(p).append(",\n");
        sb.append(") -> Bool {\n");
        var body = new ArrayList<String>();
        var checks = new ArrayList<String[]>();
        String acceptedV = null, mintV = null, sentV = null;
        if (accepts) {
            body.add("let accepted_v = if accepts {\n  effects.method_value(accepted, policy, 1)\n} else {\n  value.none()\n}");
            body.add(force("accepted_v"));
            body.add("let accepted_ok = !accepts || value.data(accepted_v) == value.data(assets_in)");
            checks.add(new String[]{"accepted_ok", "acceptedOk"});
            acceptedV = "accepted_v";
        }
        if (mints) {
            body.add("let mint_v = if mints {\n  effects.method_value(mint, policy, 2)\n} else {\n  value.none()\n}");
            body.add(force("mint_v"));
            mintV = "mint_v";
        }
        if (sends) {
            // Each send folded once (forced through their total): the total and the delivery checks read the same values.
            body.add("let sent_each = effects.sends_folded(sends, policy)");
            body.add("let sent_v = effects.total(sent_each)");
            body.add(force("sent_v"));
            sentV = "sent_v";
        }
        String outV = sentV;
        if (deposits) {
            // Every operand of the settlement sums is canonical: the own ledger value, lovelace, method values and their
            // totals, and scale_value's (checked) result. So the sums use the unchecked builtins.
            body.add("let out_v = value.union_value_unchecked(" + (sentV == null ? "value.none()" : sentV) + ", effects.deposits_total(deposits, policy))");
            body.add(force("out_v"));
            outV = "out_v";
        }
        String inV = acceptedV;
        if (receives) {
            body.add("let in_v = value.union_value_unchecked(" + (acceptedV == null ? "value.none()" : acceptedV)
                    + ", effects.deposited_total(deposits_in, policy))");
            body.add(force("in_v"));
            inV = "in_v";
        }
        var terms = new ArrayList<String>(List.of("value.lovelace(received - payout.total(payouts))"));
        if (inV != null) terms.add(inV);
        if (mintV != null) terms.add(mintV);
        if (outV != null) terms.add("value.scale_value(-1, " + outV + ")");
        String sum = terms.get(terms.size() - 1);
        for (int i = terms.size() - 2; i >= 0; i--) sum = "value.union_value_unchecked(" + terms.get(i) + ", " + sum + ")";
        body.add("let expected = value.union_value_unchecked(in_value, " + sum + ")");
        body.add("let value_ok = if destroy {\n  value.data(expected) == value.data(value.asset(policy, id, 1)) && instance.ledger_quantity(\n"
                + "    self.mint,\n    policy,\n    id,\n  ) == -1\n} else {\n  effects.continues_value(self, own, policy, id, next, expected, "
                + k("min_ada") + ", " + k("max_datum_bytes") + ")\n}");
        body.add(forceBool("value_ok"));
        checks.add(new String[]{"value_ok", "valueOk"});
        body.add("let paid = payouts == [] || payout.paid(self.outputs, own.output_reference, payouts)");
        body.add(forceBool("paid"));
        checks.add(new String[]{"paid", "paid"});
        if (sends) {
            body.add("let sent = effects.sends_claimed(self, own.output_reference, sends, sent_each, " + k("output_verifier") + ")");
            body.add(forceBool("sent"));
            checks.add(new String[]{"sent", "sent"});
        }
        if (mints) {
            body.add("let minted = !mints || effects.mint_matches(self, policy, own.output_reference, mint_v, destroy, id, "
                    + lifecycleTag("ByAction") + ")");
            body.add(forceBool("minted"));
            checks.add(new String[]{"minted", "minted"});
        }
        if (deposits) {
            body.add("let deposited = effects.deposits_made(self, own.output_reference, deposits, policy, id, " + k("output_verifier") + ")");
            body.add(forceBool("deposited"));
            checks.add(new String[]{"deposited", "deposited"});
        }
        if (receives) {
            body.add("let refuses = destroy || receiving || effects.no_deposits_at(self, policy, id, " + k("output_verifier") + ")");
            body.add(forceBool("refuses"));
            checks.add(new String[]{"refuses", "refuses"});
        }
        var conj = new StringBuilder("and {\n");
        // Each check of the settlement a mutation point of its own (#244 r7, #245 C81's class: a check inside a generated
        // helper is in the inventory), arm "settle" (the helper every settling arm calls).
        for (String[] ck : checks) conj.append("  ").append(traced(mutable("settle", ck[0], ck[1]), "settle: " + ck[1])).append(",\n");
        conj.append("}");
        body.add(conj.toString());
        for (String line : body) sb.append(indent(line + "\n", 2));
        sb.append("}\n\n");
        return sb.toString();
    }

    /**
     * The constructor tag of a Lifecycle constructor, in ValidatorGenerator's lifecycleNames order: CreateInstance,
     * BurnInstance, the owned inits, each keyed type's Remove_T, then CreateIntent, ByAction and Adopt.
     */
    private long lifecycleTag(String name) {
        var names = new ArrayList<String>(List.of("CreateInstance", "BurnInstance"));
        for (TransitionIR t : c.ownedInits()) names.add(t.variant());
        for (var o : c.keyedTypes()) if (!c.removals(o).isEmpty()) names.add("Remove_" + o.simple());
        if (c.hasBatched()) names.add("CreateIntent");
        if (c.hasMints()) names.add("ByAction");
        if (c.migrate() != null) names.add("Adopt");
        int i = names.indexOf(name);
        if (i < 0) throw new IllegalStateException("JOUST internal error: no Lifecycle constructor " + name);
        return i;
    }

    /** A transition returning a record: an action's (with the next state) or a destroy's (SETTLE). */
    private static boolean settles(TransitionIR t) {
        return t.returns() == TransitionIR.Returns.RESULT || t.returns() == TransitionIR.Returns.SETTLE;
    }

    /** A transition whose arm has a {@code next} state (an action returning the state or a record with it). */
    private static boolean continuing(TransitionIR t) {
        return t.returns() == TransitionIR.Returns.STATE || t.returns() == TransitionIR.Returns.RESULT;
    }

    /**
     * ValidatorGenerator's {@code field(path)}: {@code params.<f>} (the validator parameter) or a field of the current
     * state ({@code current.<f>}); one level only.
     */
    private String path(String arm, String id, String path) {
        boolean ofParams = path.startsWith("params.");
        String f = ofParams ? path.substring(7) : path;
        if (f.isEmpty() || f.contains(".")) throw noTwin(arm, id);
        if (ofParams) {
            if (b.params() == null) throw noTwin(arm, id);
            return k("params") + "." + b.field(b.params().type(), f);
        }
        if (arm.equals(CREATE)) throw noTwin(arm, id);   // no current state at create
        return "current." + stateField(f);
    }

    /** {@code invariant:<method>}: the binding's invariant function on {@code subject} (and the params). */
    private String invariant(String arm, String id, String subject) {
        String method = id.substring("invariant:".length());
        var inv = c.invariants().stream().filter(i -> i.method().equals(method)).findFirst().orElse(null);
        var bi = b.invariants().stream().filter(i -> i.name().equals(method)).findFirst().orElse(null);
        if (inv == null || bi == null) throw noTwin(arm, id);
        var args = new ArrayList<String>(List.of(subject));
        if (inv.takesParams()) args.add(k("params"));
        if (bi.params().size() != args.size()) {
            throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding gives the invariant " + method + " "
                    + bi.params().size() + " parameters, not " + args.size());
        }
        return "transitions." + bi.function() + "(" + String.join(", ", args) + ")";
    }

    /**
     * {@code quorumShape:<keys>,<threshold>}: the quorum kept in {@code subject} is well formed (keys ascending, threshold in
     * range), with exactly the threshold the identifier names (review C1 on #238).
     */
    private String quorumShape(String arm, String id, String subject) {
        String pair = id.substring("quorumShape:".length());
        String[] kt = pair.split(",", -1);
        if (!stateQuorums(c).contains(pair) || kt.length != 2) throw noTwin(arm, id);
        String keys = kt[0], threshold = kt[1];
        if (keys.contains(".") || threshold.contains(".")) throw noTwin(arm, id);
        return "auth.quorum_well_formed(" + subject + "." + stateField(keys) + ", " + subject + "." + stateField(threshold) + ")";
    }

    /**
     * {@code reads:<name>}: the state of another contract's instance from a reference input, as JuLC's {@code
     * foreignState} (I39): its token, its address, an inline datum of constructor 0 with the declared field count; then
     * decoded as the foreign state (Aiken checks the whole shape where JuLC reads the fields it needs: Aiken refuses more,
     * never less, I2). Fails rather than answering False, at its place (the arm's first).
     */
    private String readStmt(TransitionIR t, String arm, String id) {
        String name = id.substring("reads:".length());
        var rd = t.reads().stream().filter(r -> r.name().equals(name)).findFirst().orElse(null);
        if (rd == null) throw noTwin(arm, id);
        AikenBindingReader.Param bp = null;
        for (var p : method(t).params()) if (p.role().equals("reads") && p.java().equals(name)) bp = p;
        if (bp == null) throw new IllegalStateException("JOUST internal error: the binding of " + b.contract() + " has no read " + name
                + " of " + t.method());
        String fi = path(arm, id, rd.path());
        return "expect " + readLocal(bp) + ": " + type(bp.type()) + " = reads.foreign_state(self, " + fi + ".policy, " + fi
                + ".instance, " + rd.fields() + ")";
    }

    /** The local a read is bound to: {@code rd__<label>}. */
    private static String readLocal(AikenBindingReader.Param p) {
        return "rd__" + label(p);
    }

    /** The spend transitions in Calls order: the instance's, then the owned objects' (JuLC's spendTag and byAction). */
    private List<TransitionIR> callsOrder() {
        var spend = new ArrayList<TransitionIR>(c.spendTransitions());
        spend.addAll(c.ownedSpendTransitions());
        return spend;
    }

    /** The redeemer constructor tag of a spend transition: its position in Calls (JuLC's spendTag). */
    private long spendTag(TransitionIR t) {
        var spend = callsOrder();
        for (int i = 0; i < spend.size(); i++) if (spend.get(i).method().equals(t.method())) return i;
        throw new IllegalStateException("JOUST internal error: not a spend transition: " + t.method());
    }

    /** The events field's type: {@code List<E>}, E the binding's events type. */
    private String eventsType() {
        if (b.events() == null) throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + b.contract()
                + " has no events type");
        return "List<" + b.events().type() + ">";
    }

    /** The Aiken name of state field {@code javaField}, from the binding's {@code fields} (review C1). */
    private String stateField(String javaField) {
        return b.field("State", javaField);
    }

    /** The Calls constructor tags of the transitions of {@code ts} that {@code which} selects, as an Aiken list. */
    private String tags(List<TransitionIR> ts, java.util.function.Predicate<TransitionIR> which) {
        var out = new ArrayList<String>();
        for (TransitionIR x : ts) if (which.test(x)) out.add(String.valueOf(spendTag(x)));
        if (out.isEmpty()) throw new IllegalStateException("JOUST internal error: no transition pairs with this move or admit");
        return "[" + String.join(", ", out) + "]";
    }

    /** The Aiken type a transition acts on: its owned record, or the state. */
    private String subjectType(TransitionIR t) {
        return t.owned() ? ownedType(c.ownedOf(t)) : "State";
    }

    /** The Aiken name of field {@code javaField} of what {@code t} acts on (its owned record, or the state). */
    private String subjectField(TransitionIR t, String javaField) {
        return b.field(subjectType(t), javaField);
    }

    /** {@code transitions.<fn>(args)}: by the binding's parameter positions. */
    private String call(TransitionIR t, String state) {
        AikenBindingReader.Method m = method(t);
        var args = new ArrayList<String>();
        for (var p : m.params()) {
            switch (p.role()) {
                case "state" -> {
                    if (state == null) throw new IllegalStateException("JOUST internal error: " + t.method() + " takes no state");
                    args.add(state);
                }
                case "params" -> args.add(k("params"));
                case "shared" -> args.add("shared");
                case "into" -> args.add("destination__");
                case "arriving" -> args.add("arriving__");
                case "prior" -> args.add("prior__");
                case "reads" -> {
                    if (state == null) throw noTwin(CREATE, "reads:" + p.java());
                    args.add(readLocal(p));
                }
                case "ctx" -> args.add("ctx");
                case "arg" -> args.add(local(param(t, p.java())));
                case "funds" -> {
                    if (!t.hasFunds()) throw noTwin(state == null ? CREATE : "spend:" + t.variant(), "funds");
                    args.add("funds");
                }
                default -> throw noTwin(state == null ? CREATE : "spend:" + t.variant(), "funds");
            }
        }
        return "transitions." + m.function() + "(" + String.join(", ", args) + ")";
    }

    private static String bool(boolean v) {
        return v ? "True" : "False";
    }

    // ---- imports: exactly what the code uses (aiken build -D denies an unused import)

    /**
     * The modules a validator may import and, for each, the names it imports unqualified when the code names them
     * ({@link #imports}). A declared type or constructor of one of these names would meet the import in the validator
     * module, so each is in {@link AikenDeclarations#RESERVED} (written {@code X__}) or refused by the checker
     * (#262 V1000: AikenReservedTypesTest checks every one).
     */
    public static final Map<String, List<String>> IMPORTS;

    static {
        var m = new LinkedHashMap<String, List<String>>();
        m.put("aiken/builtin", List.of());
        m.put("aiken/collection/list", List.of());
        m.put("aiken/collection/pairs", List.of());
        m.put("aiken/crypto", List.of());
        m.put("cardano/address", List.of("Address", "Credential", "Script"));
        m.put("cardano/assets", List.of("PolicyId"));
        m.put("cardano/certificate", List.of("Certificate"));
        m.put("cardano/governance", List.of("GovernanceActionId", "Vote", "Voter"));
        m.put("cardano/script_context", List.of("Proposing", "Publishing", "ScriptContext", "Voting", "Withdrawing"));
        m.put("cardano/transaction", List.of("InlineDatum", "Input", "Output", "OutputReference", "Transaction"));
        m.put("joust/auth", List.of());
        m.put("joust/bigmap", List.of("MerkleMap"));
        m.put("joust/context", List.of("Ctx"));
        m.put("joust/debug", List.of());
        m.put("joust/effects", List.of());
        m.put("joust/funds", List.of("Deposit", "DepositClaim", "Funds", "Send"));
        m.put("joust/instance", List.of());
        m.put("joust/intents", List.of());
        m.put("joust/keyed", List.of());
        m.put("joust/ledger", List.of("TxCert", "ProposalProcedure"));
        m.put("joust/objects", List.of());
        m.put("joust/payout", List.of("Payout"));
        m.put("joust/purposes", List.of());
        m.put("joust/reads", List.of());
        m.put("joust/value", List.of("Value"));
        IMPORTS = java.util.Collections.unmodifiableMap(m);
    }

    private String imports(String code) {
        // A library type the binding places in another module (typeModules: Credential in cardano/address, ForeignInstance
        // in joust/funds, …) is imported from there, merged with that module's other names; the contract's own types from
        // its types module.
        var names = new ArrayList<String>();
        var elsewhere = new java.util.TreeMap<String, List<String>>();
        for (String n : typeNames) {
            if (!Pattern.compile("\\b" + n + "\\b").matcher(code).find()) continue;
            String module = b.typeModules() == null ? null : b.typeModules().get(n);
            if (module != null && !module.equals(b.typesModule())) elsewhere.computeIfAbsent(module, x -> new ArrayList<>()).add(n);
            else names.add(n);
        }
        var std = new LinkedHashMap<String, List<String>>(IMPORTS);
        std.put(b.transitionsModule(), List.of());
        for (var e : elsewhere.entrySet()) std.putIfAbsent(e.getKey(), List.of());
        var lines = new ArrayList<String>();
        for (var e : std.entrySet()) {
            var candidates = new ArrayList<String>(e.getValue());
            for (String n : elsewhere.getOrDefault(e.getKey(), List.of())) if (!candidates.contains(n)) candidates.add(n);
            lines.add(use(e.getKey(), code, candidates));
        }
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
        String own = MODULE_ALIASES.get(module);
        String alias = own != null ? own : module.substring(module.lastIndexOf('/') + 1);
        boolean aliasUsed = Pattern.compile("(?<![A-Za-z0-9_.])" + Pattern.quote(alias) + "\\.[a-z]").matcher(code).find();
        var names = new ArrayList<String>();
        for (String n : candidates) if (Pattern.compile("\\b" + n + "\\b").matcher(code).find()) names.add(n);
        if (!aliasUsed && names.isEmpty()) return null;
        return "use " + module + (names.isEmpty() ? "" : ".{" + String.join(", ", names) + "}") + (own != null ? " as " + own : "");
    }

    /**
     * The modules the validator calls by an alias of JOUST's own (the dsl's {@code AikenStd.MODULES}, review C5 on #243):
     * {@code joust/ledger} is {@code j__ledger}, as in the transitions.
     */
    private static final Map<String, String> MODULE_ALIASES = Map.of("joust/ledger", "j__ledger", "joust/certs", "j__certs");

    /** The code without comments and string literals (for the usage scans). */
    private static String code(String text) {
        var sb = new StringBuilder();
        for (String line : text.split("\n")) {
            int k = line.indexOf("//");
            sb.append(k >= 0 ? line.substring(0, k) : line).append("\n");
        }
        return sb.toString().replaceAll("@\"(?:[^\"\\\\]|\\\\.)*\"", "@\"\"");
    }

    private static String indent(String text, int n) {
        String pad = " ".repeat(n);
        var sb = new StringBuilder();
        for (String line : text.split("\n")) sb.append(line.isEmpty() ? "" : pad + line).append("\n");
        return sb.toString();
    }
}
