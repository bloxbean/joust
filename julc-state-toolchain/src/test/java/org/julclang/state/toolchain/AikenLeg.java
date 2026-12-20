package org.julclang.state.toolchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.StateContractHandle;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.ScriptContexts;
import org.julclang.state.testkit.StateHarness;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ADR-0026 M1: the Aiken leg of the four- and five-way differential ({@link FourWay}). The validator leg evaluates
 * examples/dsl's JuLC validator. For an M1 contract, every script context it evaluates is also evaluated on the
 * contract's Aiken validator, examples:dsl-aiken's build, read by path and never put on this class path. Both contexts
 * are in ledger order, and they differ only at the typed positions of the script's own hash ({@link ScriptContexts}).
 * The verdicts must be equal.
 * The other legs already agree with the JuLC validator, so equal verdicts put the Aiken validator in agreement with the
 * reference interpreters, the JVM and the transition program on every vector. Every evaluation of the validator leg is
 * evaluated on the Aiken script once: per contract the two scripts see the same number of contexts.
 * <p>
 * The leg is on only when {@code joust.aiken.leg.classes} names dsl-aiken's classes directory (the {@code aikenLegTest}
 * task, {@link AikenLegFourWayTest}). It is off in {@code test}, so mutants ({@link FourWay#useScript}) never meet it.
 */
final class AikenLeg {
    private AikenLeg() {}

    /** The M1 contracts examples:dsl-aiken builds. */
    static final Set<String> M1 = Set.of("Counter2", "Pledges", "Vectors", "Vault", "Escrow", "Oracle", "Guards", "Branches");
    /** The M2 contracts examples:dsl-aiken builds (ADR-0026 §8; Shop is M4's, TwinReader M3's; Inbox and Treasury use only M2 features). */
    static final Set<String> M2 = Set.of("Crowdfund", "StdBytes", "Coins", "Wards", "Dex", "Pot", "Council", "Ratio", "Stash",
            "StashReader", "Tips", "Tipper", "Stall", "Kiosk", "Inbox", "Treasury");
    /** Every contract with an Aiken leg. */
    static final Set<String> BUILT = union(M1, M2);

    private static Set<String> union(Set<String> a, Set<String> b) {
        var u = new java.util.HashSet<>(a);
        u.addAll(b);
        return Set.copyOf(u);
    }
    static final String CLASSES = System.getProperty("joust.aiken.leg.classes");

    /** Per contract: evaluations, Aiken accepted, Aiken refused. */
    static final Map<String, int[]> TALLY = new ConcurrentHashMap<>();

    /**
     * Whether both validators are traced (-Pjoust.traces: examples/dsl's JuLC builds and examples:dsl-aiken's Aiken
     * builds): a refusal then names its check or require key on both sides, the same one (ADR-0026 I8), as
     * examples:dsl-aiken's AikenLegs compares for the scenarios. Both untraced is a refusal no check names on either side.
     */
    static final boolean TRACES = Boolean.getBoolean("joust.aiken.leg.traces");

    /** The call FourWay is evaluating ({@code Contract.method}), for the budgets (null: an attack or a fixture). */
    static final ThreadLocal<String> CALL = new ThreadLocal<>();
    /**
     * ADR-0026 D7 for the M2 contracts: per call, its first evaluation both validators accept (each script's own spend or
     * mint, on the same context): {JuLC CPU, Aiken CPU, JuLC mem, Aiken mem}.
     */
    static final Map<String, long[]> BUDGETS = new ConcurrentHashMap<>();
    /** Per contract: {JuLC bytes, Aiken bytes} as deployed (params applied, the first params a test uses). */
    static final Map<String, long[]> SIZES = new ConcurrentHashMap<>();
    /** Refusals compared by trace class (both traced, the same class), per contract. */
    static final Map<String, int[]> TRACED = new ConcurrentHashMap<>();
    static final List<String> MISMATCHES = java.util.Collections.synchronizedList(new ArrayList<>());

    record Script(Program program, byte[] policy, String cborHex) {}

    /**
     * A mutation run (examples:dsl-aiken's AikenMutationTest, through {@link AikenLegMutants}): the mutated scripts by
     * contract, and where the run's evaluations go. Per thread, read at each evaluation (the four-way classes share their
     * legs across tests). The verdicts of a mutation run are its own: they never reach the tally or the mismatches, and a
     * disagreement does not throw.
     */
    /**
     * A mutant on the leg: its scripts, what it saw, and (a transition require's mutant) the refusals the interpreter
     * skips when FourWay builds a refused call's would-be transaction ({@code Interpreter.SKIP}; null: the first alone).
     */
    record Mutant(Map<String, String> scripts, List<String> mismatches, Map<String, int[]> evaluated, Map<String, Script> built,
                  java.util.function.Predicate<String> skip, List<String> traces, Set<String> rawDone, Map<String, String> allBut,
                  Map<String, String> confirmed, Set<String> sameKeys, List<Runnable> rawPending) {
        Mutant(Map<String, String> scripts) {
            this(scripts, null);
        }

        Mutant(Map<String, String> scripts, java.util.function.Predicate<String> skip) {
            this(scripts, skip, Map.of());
        }

        /**
         * {@code allBut}, for a group mutant (ADR-0026 D10 rule 3, r6): each member's "all but this member" script (CBOR hex),
         * the group's other members removed and this one kept. A member is confirmed ({@code confirmed}: member -> the
         * vector) on a context the group accepts and the JuLC validator refuses, and that script refuses.
         * {@code sameKeys}: the trace classes with which this mutant and the JuLC validator both refused a context (traced
         * runs; REDECODE's vector).
         */
        Mutant(Map<String, String> scripts, java.util.function.Predicate<String> skip, Map<String, String> allBut) {
            this(scripts, java.util.Collections.synchronizedList(new ArrayList<>()), new ConcurrentHashMap<>(), new ConcurrentHashMap<>(), skip,
                    java.util.Collections.synchronizedList(new ArrayList<>()), ConcurrentHashMap.newKeySet(), allBut, new ConcurrentHashMap<>(),
                    ConcurrentHashMap.newKeySet(), java.util.Collections.synchronizedList(new ArrayList<>()));
        }

        /**
         * Rule 8's edits for this mutant (one per arm, recorded during the run): evaluated after it only when the run's own
         * vectors did not decide it (no verdict difference, or a group with an unconfirmed member), as they cost an
         * evaluation per edit.
         */
        void runRaw() {
            List<Runnable> pending;
            synchronized (rawPending) {
                pending = List.copyOf(rawPending);
                rawPending.clear();
            }
            pending.forEach(Runnable::run);
        }
    }

    /** Group confirmation (rule 3): each unconfirmed member's "all but" script evaluated on a group kill vector. */
    private static void confirm(Mutant mutant, ContractSpec<?> spec, Object params, java.util.function.Function<byte[], PlutusData> context,
                                String vector) {
        for (var e : mutant.allBut().entrySet()) {
            if (mutant.confirmed().containsKey(e.getKey())) continue;
            Script s = mutant.built().computeIfAbsent("allBut " + e.getKey() + "@" + (params == null ? "" : String.valueOf(params.hashCode())),
                    k -> build(spec, params, e.getValue()));
            if (!ValidatorTest.evaluate(s.program(), context.apply(s.policy())).isSuccess()) mutant.confirmed().putIfAbsent(e.getKey(), vector);
        }
    }

    static final ThreadLocal<Mutant> MUTANT = new ThreadLocal<>();

    /**
     * ADR-0026 D10 rule 8, the raw-context differential (on unless {@code -Djoust.aiken.leg.raw=false}): each arm's first
     * context both validators accept (per contract, purpose and redeemer constructor) is edited by {@link RawContexts},
     * and both validators evaluate every edit. The Aiken validator must never accept what the JuLC one refuses, and
     * outside D12's refuse-more classes ({@link #refuseMoreClass}) the verdicts must be equal. A mutation run evaluates
     * the same edits for the mutated contract: a verdict difference on an edit the unmutated scripts agree on kills.
     */
    static final boolean RAW = !"false".equals(System.getProperty("joust.aiken.leg.raw", "true"));
    static final Set<String> RAW_DONE = ConcurrentHashMap.newKeySet();
    /** Per contract and list: edits, equal verdicts, Aiken alone accepts, Aiken alone refuses (a refuse-more class). */
    static final Map<String, int[]> RAW_TALLY = new ConcurrentHashMap<>();
    /** Per arm kind (purpose): edits. */
    static final Map<String, int[]> RAW_ARMS = new ConcurrentHashMap<>();
    static final List<String> RAW_PROBLEMS = java.util.Collections.synchronizedList(new ArrayList<>());
    static final List<String> RAW_REFUSE_MORE = java.util.Collections.synchronizedList(new ArrayList<>());
    /** The unmutated verdicts of an edit (JuLC, Aiken), for the mutation runs. */
    private static final Map<String, boolean[]> RAW_BASELINE = new ConcurrentHashMap<>();
    /** The JuLC validator's refusal key on an edit (traced runs), for the same-key vectors. */
    private static final Map<String, String> RAW_JULC_KEY = new ConcurrentHashMap<>();

    /** The arm of a context: contract, purpose (the key's first word) and the redeemer's constructor. */
    static String arm(String contract, String key, PlutusData context) {
        PlutusData r = ((PlutusData.ConstrData) context).fields().get(1);
        return contract + " " + key.replaceAll(" .*", "") + " " + (r instanceof PlutusData.ConstrData c ? "#" + c.tag() : "?");
    }

    /**
     * D12's refuse-more classes that an edit of the transaction can reach (Aiken refuses, JuLC accepts), or null. Class 1
     * and 2: a read state (a reference input's datum) or the own state (the own input's datum) decoded at entry.
     */
    static String refuseMoreClass(RawContexts.Variant v, PlutusData context) {
        var m = java.util.regex.Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum (tag 3|field replaced by .*)$").matcher(v.name());
        if (!m.matches()) return null;
        if (m.group(1).equals("reference inputs")) return "D12 class 1/2: a read state decoded at entry";
        // The own input's datum: the own state's typed decode (class 2). Another input's datum is no state of this script.
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        if (purpose.tag() != 1) return null;
        PlutusData in = ((PlutusData.ListData) info.fields().get(0)).items().get(Integer.parseInt(m.group(2)));
        return ((PlutusData.ConstrData) in).fields().get(0).equals(purpose.fields().get(0)) ? "D12 class 2: the own state's typed decode" : null;
    }

    private static void raw(String contract, String arm, Script aiken, Script built, Program julc, PlutusData julcContext,
                            byte[] julcPolicy, Mutant mutant, ContractSpec<?> spec, Object params) {
        PlutusData aikenContext = ownScript(ScriptContexts.retargetWithRuntime(julcContext, julcPolicy, aiken.policy()), julcPolicy, aiken.policy());
        PlutusData builtContext = aiken == built ? aikenContext
                : ownScript(ScriptContexts.retargetWithRuntime(julcContext, julcPolicy, built.policy()), julcPolicy, built.policy());
        var rename = RawContexts.renaming(julcPolicy, aiken.policy());
        var renameBuilt = RawContexts.renaming(julcPolicy, built.policy());
        var variants = RawContexts.variants(julcContext);
        for (int i = 0; i < variants.size(); i++) {
            RawContexts.Variant v = variants.get(i);
            PlutusData jc, ac;
            try {
                jc = v.edit().apply(julcContext, k -> k);
                ac = v.edit().apply(aikenContext, rename);
            } catch (RuntimeException e) {
                throw new IllegalStateException(arm + ": raw edit " + v.list() + " / " + v.name() + " failed", e);
            }
            if (mutant != null) {
                String bk = arm + "\0" + i + "\0" + julcContext.hashCode();
                RawContexts.Variant vv = v;
                PlutusData jcc = jc;
                boolean[] base = RAW_BASELINE.computeIfAbsent(bk, k -> {
                    EvalResult jr = ValidatorTest.evaluate(julc, jcc);
                    String jt = lastTrace(jr);
                    if (jt != null) RAW_JULC_KEY.put(k, traceClass(jt));
                    return new boolean[]{jr.isSuccess(), ValidatorTest.evaluate(built.program(), vv.edit().apply(builtContext, renameBuilt)).isSuccess()};
                });
                if (base[0] != base[1]) continue;   // a refuse-more edit: not a vector for the mutants
                EvalResult ar = ValidatorTest.evaluate(aiken.program(), ac);
                boolean a = ar.isSuccess();
                if (!a && !base[0]) {
                    // Both refuse: with the same key, a same-key vector (REDECODE, r6; every build keeps the keys, D7).
                    String at = lastTrace(ar), jk = RAW_JULC_KEY.get(bk);
                    if (at != null && traceClass(at).equals(jk)) mutant.sameKeys().add(jk);
                }
                int[] e = mutant.evaluated().computeIfAbsent(contract, k -> new int[1]);
                synchronized (e) {
                    e[0]++;
                }
                if (a != base[0]) {
                    String vector = contract + " raw " + arm + " [" + v.list() + ": " + v.name() + "]";
                    mutant.mismatches().add(vector + ": Aiken " + (a ? "accepts" : "refuses") + ", JuLC " + (base[0] ? "accepts" : "refuses"));
                    if (a && !mutant.allBut().isEmpty()) {
                        confirm(mutant, spec, params, p -> vv.edit().apply(ownScript(ScriptContexts.retargetWithRuntime(julcContext, julcPolicy, p),
                                julcPolicy, p), RawContexts.renaming(julcPolicy, p)), vector);
                    }
                }
                continue;
            }
            EvalResult j = ValidatorTest.evaluate(julc, jc), a = ValidatorTest.evaluate(aiken.program(), ac);
            RAW_BASELINE.put(arm + "\0" + i + "\0" + julcContext.hashCode(), new boolean[]{j.isSuccess(), a.isSuccess()});
            int[] t = RAW_TALLY.computeIfAbsent(contract + "\t" + v.list(), k -> new int[4]);
            int[] ak = RAW_ARMS.computeIfAbsent(arm.split(" ")[1], k -> new int[1]);
            synchronized (t) {
                t[0]++;
                if (j.isSuccess() == a.isSuccess()) t[1]++;
                else t[a.isSuccess() ? 2 : 3]++;
            }
            synchronized (ak) {
                ak[0]++;
            }
            String what = arm + " [" + v.list() + ": " + v.name() + "]";
            if (a.isSuccess() && !j.isSuccess()) {
                RAW_PROBLEMS.add(what + ": the Aiken validator ACCEPTS what the JuLC validator refuses (JuLC traces " + j.traces() + ")");
            } else if (!a.isSuccess() && j.isSuccess()) {
                String c = refuseMoreClass(v, julcContext);
                if (c == null) RAW_PROBLEMS.add(what + ": the Aiken validator refuses what the JuLC validator accepts (Aiken traces " + a.traces() + ")");
                else RAW_REFUSE_MORE.add(what + " (" + c + ")");
            }
        }
    }

    /**
     * {@code context} (already retargeted) with every remaining mention of the JuLC build's hash renamed to the Aiken
     * build's: an argument or a datum naming this contract's own script (Coins' beneficiary: "the beneficiary cannot be
     * this contract's own script"), which a user of the Aiken build would name by its hash. Other contracts' hashes and
     * every other byte string stay; a 28-byte hash matching another byte string by chance is not a concern.
     */
    static PlutusData ownScript(PlutusData context, byte[] from, byte[] to) {
        return switch (context) {
            case PlutusData.BytesData b when java.util.Arrays.equals(b.value(), from) -> new PlutusData.BytesData(to.clone());
            case PlutusData.ConstrData c -> new PlutusData.ConstrData(c.tag(), c.fields().stream().map(x -> ownScript(x, from, to)).toList());
            case PlutusData.ListData l -> new PlutusData.ListData(l.items().stream().map(x -> ownScript(x, from, to)).toList());
            case PlutusData.MapData m -> new PlutusData.MapData(m.entries().stream()
                    .map(e -> new PlutusData.Pair(ownScript(e.key(), from, to), ownScript(e.value(), from, to))).toList());
            default -> context;
        };
    }
    /** The contracts the current test attached (for {@link AikenLegMutants}' map of each contract's tests). */
    static final ThreadLocal<Set<String>> ATTACHED = new ThreadLocal<>();

    private static final Map<String, Script> SCRIPTS = new ConcurrentHashMap<>();

    static boolean on() {
        return CLASSES != null && !CLASSES.isBlank();
    }

    /** Whether {@code f}'s accepted transactions meet the attack suite too: the leg is on and {@code f} has an Aiken leg. */
    static boolean attacks(FourWay f) {
        return on() && FourWay.PKG.equals(f.pkg) && BUILT.contains(f.name);
    }

    /** The contract's Aiken script ({@code .plutus.json} beside its holder in dsl-aiken's classes), or null without one. */
    static Path scriptFile(String contract) {
        return Path.of(CLASSES).resolve("META-INF/plutus/org/julclang/state/examples/dsl/" + contract + "Validator.plutus.json");
    }

    /** Attaches the leg to {@code f}'s validator harness, when it is on and {@code f} is an M1 contract of examples/dsl. */
    static void attach(FourWay f) {
        if (!on() || !FourWay.PKG.equals(f.pkg) || !BUILT.contains(f.name)) return;
        if (!Files.exists(scriptFile(f.name))) {
            throw new IllegalStateException("ADR-0026 Aiken leg: no Aiken script for " + f.name + " at " + scriptFile(f.name)
                    + " (examples:dsl-aiken was not built)");
        }
        Object params = f.rawParams != null ? f.rawParams : f.params == null ? null : f.java(f.params);
        Script built = script(f.spec, params);
        byte[] julcPolicy = f.harness.policy();
        if (Arrays.equals(julcPolicy, built.policy())) {
            throw new IllegalStateException(f.name + ": the Aiken and the JuLC script have the same hash: the leg is not the Aiken build");
        }
        String contract = f.name;
        if (f.rawParams == null) SIZES.computeIfAbsent(contract, k -> new long[]{deployed(f.spec.scriptCborHex(), params, f.spec), deployed(built)});
        f.harness.observer((key, context, result) -> {
            Set<String> attached = ATTACHED.get();
            if (attached != null) attached.add(contract);
            Mutant mutant = MUTANT.get();
            Script aiken = mutant == null || !mutant.scripts().containsKey(contract) ? built
                    // Keyed by the params too (the unmutated build's hash): a test makes instances under other params.
                    : mutant.built().computeIfAbsent(contract + "@" + java.util.HexFormat.of().formatHex(built.policy()),
                            k -> build(f.spec, params, mutant.scripts().get(contract)));
            // The same transaction for both scripts (#234 review C4, C5): values in ledger order, and only the typed
            // script-hash positions retargeted ({@link ScriptContexts}), never a redeemer or a datum.
            PlutusData julcContext = ScriptContexts.ledgerOrdered(context);
            boolean ordered = julcContext.equals(context);
            EvalResult j = ordered ? result : ValidatorTest.evaluate(f.harness.program(), julcContext);
            PlutusData aikenContext = ownScript(ScriptContexts.retargetWithRuntime(julcContext, julcPolicy, aiken.policy()), julcPolicy, aiken.policy());
            EvalResult a = ValidatorTest.evaluate(aiken.program(), aikenContext);
            if (mutant != null) {
                // A mutation run: the kill is a disagreement on the ledger-ordered context (the JuLC verdict is the baseline's).
                int[] e = mutant.evaluated().computeIfAbsent(contract, k -> new int[1]);
                synchronized (e) {
                    e[0]++;
                }
                if (a.isSuccess() != j.isSuccess()) {
                    mutant.mismatches().add(contract + " " + key + ": Aiken " + (a.isSuccess() ? "accepts" : "refuses") + ", JuLC "
                            + (j.isSuccess() ? "accepts" : "refuses"));
                    if (a.isSuccess() && !mutant.allBut().isEmpty() && mutant.scripts().containsKey(contract)) {
                        confirm(mutant, f.spec, params, p -> ownScript(ScriptContexts.retargetWithRuntime(julcContext, julcPolicy, p), julcPolicy, p),
                                contract + " " + key);
                    }
                } else if (!a.isSuccess()) {
                    // Both refuse with the same key: a same-key vector (REDECODE). Every build keeps the require keys since
                    // #230 review round 4 (D7), so it is recorded in both.
                    String at = lastTrace(a), jt = lastTrace(j);
                    if (at != null && jt != null && traceClass(at).equals(traceClass(jt))) mutant.sameKeys().add(traceClass(at));
                    // A trace kill (I8), traced runs: both refuse, naming different checks, or only one names its check.
                    if (TRACES && ((at == null) != (jt == null) || at != null && !traceClass(at).equals(traceClass(jt)))) {
                        mutant.traces().add(contract + " " + key + ": Aiken traces " + at + ", JuLC " + jt + " (Aiken's traces: " + a.traces() + ")");
                    }
                }
                if (RAW && j.isSuccess() && mutant.scripts().containsKey(contract)) {
                    String arm = arm(contract, key, julcContext);
                    Program jp = f.harness.program();
                    var spec = f.spec;
                    if (mutant.rawDone().add(arm)) mutant.rawPending().add(() -> raw(contract, arm, aiken, built, jp, julcContext, julcPolicy, mutant, spec, params));
                }
                return;
            }
            String call = CALL.get();
            if (call != null && a.isSuccess() && j.isSuccess() && (key.startsWith("SPEND") || key.startsWith("MINT"))) {
                BUDGETS.putIfAbsent(call + " (" + key.replaceAll(" .*", "") + ")", new long[]{j.budgetConsumed().cpuSteps(),
                        a.budgetConsumed().cpuSteps(), j.budgetConsumed().memoryUnits(), a.budgetConsumed().memoryUnits()});
            }
            if (RAW && a.isSuccess() && j.isSuccess()) {
                String arm = arm(contract, key, julcContext);
                if (RAW_DONE.add(arm)) raw(contract, arm, aiken, built, f.harness.program(), julcContext, julcPolicy, null, f.spec, params);
            }
            int[] t = TALLY.computeIfAbsent(contract, k -> new int[4]);
            synchronized (t) {
                t[0]++;
                t[a.isSuccess() ? 1 : 2]++;
                if (!ordered) t[3]++;
            }
            String problem = null;
            if (!ordered && j.isSuccess() != result.isSuccess()) {
                problem = contract + " " + key + ": the vector's transaction is not in ledger order, and in ledger order the JuLC validator "
                        + (j.isSuccess() ? "accepts" : "refuses") + " it";
            } else if (a.isSuccess() != j.isSuccess()) {
                problem = contract + " " + key + ": the Aiken validator " + (a.isSuccess() ? "ACCEPTS" : "refuses")
                        + " what the JuLC validator " + (j.isSuccess() ? "accepts" : "refuses") + " (Aiken traces " + a.traces()
                        + ", JuLC traces " + j.traces() + ")";
            } else if (TRACES && !a.isSuccess()) {
                String at = lastTrace(a), jt = lastTrace(j);
                if ((at == null) != (jt == null)) {
                    problem = contract + " " + key + ": a one-sided refusal trace (Aiken " + a.traces() + ", JuLC " + j.traces() + ")";
                } else if (at != null && !traceClass(at).equals(traceClass(jt))) {
                    problem = contract + " " + key + ": both refuse, with different checks: Aiken traces \"" + at + "\", JuLC \"" + jt + "\"";
                } else if (at != null) {
                    int[] c = TRACED.computeIfAbsent(contract, k -> new int[1]);
                    synchronized (c) {
                        c[0]++;
                    }
                }
            }
            if (problem != null) {
                MISMATCHES.add(problem);
                throw new AssertionError("ADR-0026 verdict equality (four-way Aiken leg): " + problem);
            }
        });
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Script script(ContractSpec spec, Object params) {
        String key = spec.name() + (params == null ? "" : "|" + StateHarness.data(params));
        return SCRIPTS.computeIfAbsent(key, k -> {
            try {
                return build(spec, params, new ObjectMapper().readTree(Files.readString(scriptFile(spec.name()))).get("cborHex").asText());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** The script of {@code cborHex} (a {@code .plutus.json}'s), its params applied. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Script build(ContractSpec spec, Object params, String cborHex) {
        {
            try {
                var aikenSpec = new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                        spec.maxValidityMs(), spec.stakeSelf(), cborHex, spec.mapFields(), spec.keyed());
                var s = StateContractHandle.scriptFor(aikenSpec, params, TRACES);
                return new Script(UplcFlatDecoder.decodeProgram(unwrap(HexFormat.of().parseHex(s.getCborHex()))), s.getScriptHash(), s.getCborHex());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** The deployed size of a script (its flat program in one CBOR byte string, as a reference script holds it). */
    static long deployed(Script s) {
        byte[] flat = unwrap(HexFormat.of().parseHex(s.cborHex()));
        return flat.length + (flat.length < 24 ? 1 : flat.length < 256 ? 2 : flat.length < 65536 ? 3 : 5);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static long deployed(String cborHex, Object params, ContractSpec spec) {
        try {
            var s = StateContractHandle.scriptFor(spec, params);
            byte[] flat = unwrap(HexFormat.of().parseHex(s.getCborHex()));
            return flat.length + (flat.length < 24 ? 1 : flat.length < 256 ? 2 : flat.length < 65536 ? 3 : 5);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String lastTrace(EvalResult r) {
        List<String> t = r.traces();
        return t == null || t.isEmpty() ? null : t.get(t.size() - 1);
    }

    /** What a refusal trace names (its first line): a require key, or a validator check's name (AikenLegs.traceClass). */
    static String traceClass(String trace) {
        String t = trace.strip();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl);
    }

    /** The per-contract tally, for the report. */
    static Map<String, int[]> tally() {
        return new TreeMap<>(TALLY);
    }

    /** The flat program inside the (double) CBOR byte-string wrapping of a {@code .plutus.json} {@code cborHex}. */
    static byte[] unwrap(byte[] cbor) {
        byte[] once = unwrapOne(cbor);
        try {
            return unwrapOne(once);
        } catch (IllegalArgumentException single) {
            return once;
        }
    }

    private static byte[] unwrapOne(byte[] b) {
        int major = (b[0] & 0xff) >> 5, info = b[0] & 0x1f;
        if (major != 2) throw new IllegalArgumentException("not a CBOR byte string");
        int off;
        long len;
        if (info < 24) { len = info; off = 1; }
        else if (info == 24) { len = b[1] & 0xff; off = 2; }
        else if (info == 25) { len = ((b[1] & 0xff) << 8) | (b[2] & 0xff); off = 3; }
        else if (info == 26) { len = ((long) (b[1] & 0xff) << 24) | ((b[2] & 0xff) << 16) | ((b[3] & 0xff) << 8) | (b[4] & 0xff); off = 5; }
        else throw new IllegalArgumentException("unsupported CBOR length");
        if (off + len != b.length) throw new IllegalArgumentException("trailing bytes");
        return Arrays.copyOfRange(b, off, b.length);
    }
}
