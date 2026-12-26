package org.julclang.state.toolchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.ScriptPairing;
import org.julclang.state.runtime.StateContractHandle;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.ScriptContexts;
import org.julclang.state.testkit.StateHarness;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;

import java.io.IOException;
import java.math.BigInteger;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    /**
     * TEST ONLY (#245): examples:dsl-aiken's M2 probes (its src/probe/jsc, JuLC build in its probe source set), whose
     * scenarios are {@link AikenProbeFourWayTest}. Never examples, never in the size table.
     */
    static final Set<String> PROBES = Set.of("Settle", "Booth", "Addrs");
    /** Every contract with an Aiken leg. */
    static final Set<String> BUILT = union(union(M1, M2), PROBES);

    private static Set<String> union(Set<String> a, Set<String> b) {
        var u = new java.util.HashSet<>(a);
        u.addAll(b);
        return Set.copyOf(u);
    }
    static final String CLASSES = System.getProperty("joust.aiken.leg.classes");
    /**
     * ADR-0026 M4b: the M4 contracts (ADR-0026 §8: BigMap state, the .jsc library Shop imports) examples:dsl-aiken-m4 builds,
     * and its classes ({@code aikenLegM4Test}). The M4 legs are M3c's (the same observer, native pass and records), on in
     * their own task and JVM: with {@code joust.aiken.leg.m4classes} set, {@link #M3} and {@link #M3_CLASSES} name M4's
     * contracts and classes instead (the two tasks never share a JVM).
     */
    static final Set<String> M4 = Set.of("Points", "Token", "Ledger", "Shelf", "Bounds", "Locker", "Safes", "Armory", "MapInbox",
            "MapVotes", "Shop", "Drawers");
    /**
     * TEST ONLY (#262 r13 C403): the M4 probe among {@link #M4} (examples:dsl-aiken-m4's src/probe/jsc, its JuLC build that
     * module's probe source set): on the M4 legs as the M4 contracts are, never in the size table or the DevKit runs.
     */
    static final Set<String> M4_PROBES = Set.of("Drawers");
    static final String M4_CLASSES = System.getProperty("joust.aiken.leg.m4classes");
    /** Whether this JVM runs the M4 legs ({@code aikenLegM4Test}, {@code aikenLegM4NativeTest}). */
    static boolean onM4() {
        return M4_CLASSES != null && !M4_CLASSES.isBlank();
    }

    /** M3c's M3 contracts. */
    static final Set<String> M3_ONLY = Set.of("Bank", "Market", "Twin", "Jar", "Pool", "Registry", "Ferry", "Vouch", "Keys", "Members",
            "CounterV1", "Guardrail", "OwnedIntents", "TallyV1", "TallyV2", "CounterV2", "Mix", "Mixed", "RelayV1", "RelayV2", "TwinReader",
            "Desk", "StakedCounterV1", "StakedCounterV2", "StakedDesk", "StakedQueue", "StakedVault", "Steward", "Guild", "Studio", "StakedMint");
    /**
     * ADR-0026 M3c: the contracts of the extended legs ({@link #observeM3}, the native pass) in this JVM: M3's
     * (examples:dsl-aiken-m3 builds them, {@code aikenLegM3Test}) or, in the M4 tasks, M4's ({@link #M4}).
     */
    static final Set<String> M3 = onM4() ? M4 : M3_ONLY;
    /** The classes of the extended legs' Aiken builds: examples:dsl-aiken-m3's, or examples:dsl-aiken-m4's in the M4 tasks. */
    static final String M3_CLASSES = onM4() ? M4_CLASSES : System.getProperty("joust.aiken.leg.m3classes");
    /**
     * M3c: the trace comparison of the M3 legs (ADR-0026 I8), in both builds (#253 C121): on every context both validators
     * refuse, the two validators' whole trace lists are equal; there is no exception (no D12 or I8 trace exception is taken
     * for M3: none was needed). Per contract: refusals compared, (unused), of which untraced on both. The leg's test checks
     * that the refusals compared are every refusal ({@link #TALLY}).
     */
    static final Map<String, int[]> M3_TRACED = new ConcurrentHashMap<>();
    /**
     * M3c, ADR-0026 D7: per contract and arm (purpose and redeemer constructor), over the contexts both validators accept,
     * each figure's own maximum (#253 C129: not one context's): {JuLC CPU, Aiken CPU, JuLC mem, Aiken mem}, each the own
     * script's evaluation of the same context.
     */
    static final Map<String, long[]> M3_BUDGETS = new ConcurrentHashMap<>();

    /** Per contract: evaluations, Aiken accepted, Aiken refused. */
    static final Map<String, int[]> TALLY = new ConcurrentHashMap<>();
    /**
     * The contexts {@link ScriptContexts} refuses to translate (#234 r10, after #253 C132): the leg skips them (never counted
     * as equal), records every occurrence with its test, call, run and reason (#234 r11 C185), and the summary gates them
     * against {@link #EXPECTED_UNTRANSLATED} (C180).
     */
    static final org.julclang.state.testkit.Untranslated LEG_UNTRANSLATED = new org.julclang.state.testkit.Untranslated();
    /**
     * #242 r10 C167: where this thread's skips go instead of {@link #LEG_UNTRANSLATED} (a five-way plan's run, which gates
     * its own skips before it ends, so a saved case replayed alone is gated too).
     */
    static final ThreadLocal<org.julclang.state.testkit.Untranslated> CAPTURE = new ThreadLocal<>();
    /**
     * #245 r5 C126: a five-way plan's rule-8 record, where this thread's raw comparison problems go instead of
     * {@link #RAW_PROBLEMS} (its raw untranslated edits go to {@link #CAPTURE}, as its ordinary skips do), and its evaluated
     * raw edits are counted. The plan gates both before it records its coverage ({@link FiveWayFuzzTest#gate}), so a saved
     * case replayed alone is gated too.
     */
    static final class PlanRaw {
        final List<String> problems = java.util.Collections.synchronizedList(new ArrayList<>());
        final java.util.concurrent.atomic.AtomicInteger edits = new java.util.concurrent.atomic.AtomicInteger();
        /** #253 r9 C364: the plan's (or replay's) rule-8 bases taken: program identity and arm, and the exact context. */
        final Set<List<Object>> taken = ConcurrentHashMap.newKeySet();
    }

    /** #253 r9 C364: a generated program's bases taken outside any plan (by program identity and arm, and exact context). */
    static final Set<List<Object>> GENERATED_TAKEN = ConcurrentHashMap.newKeySet();

    /**
     * #253 r9 C364 (ADR-0026 r37: every distinct jointly accepted context, exact duplicates folded): whether this generated
     * program's {@code arm} (its identity included) takes {@code context} as a rule-8 base: once per exact context, scoped to
     * the active plan or replay ({@link #PLAN_RAW}), never capped at an arm's first context.
     */
    static boolean generatedTake(String arm, PlutusData context) {
        PlanRaw plan = PLAN_RAW.get();
        return (plan != null ? plan.taken : GENERATED_TAKEN).add(List.of(arm, org.julclang.state.testkit.DataKey.of(context)));
    }

    static final ThreadLocal<PlanRaw> PLAN_RAW = new ThreadLocal<>();

    /** A raw comparison problem: the active plan's ({@link #PLAN_RAW}) or, outside a plan, {@link #RAW_PROBLEMS}. */
    static void rawProblem(String problem) {
        PlanRaw plan = PLAN_RAW.get();
        (plan != null ? plan.problems : RAW_PROBLEMS).add(problem);
    }
    /** A regression's edit of the observed contexts (FiveWayRegressionTest makes one malformed); none otherwise. */
    static final ThreadLocal<java.util.function.UnaryOperator<PlutusData>> TAMPER = new ThreadLocal<>();
    /** The untranslated contexts expected ({@link org.julclang.state.testkit.Untranslated.Skip#stable}): none at M1. */
    static final List<String> EXPECTED_UNTRANSLATED = List.of();
    /** The leg's evaluations, numbered (the run identity of a skipped context). */
    static final java.util.concurrent.atomic.AtomicLong RUN = new java.util.concurrent.atomic.AtomicLong();

    /** The test method evaluating now ({@code Class#method}), from the stack: the innermost frame of a @Test method. */
    static String testName() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
                .filter(fr -> {
                    for (var m : fr.getDeclaringClass().getDeclaredMethods()) {
                        if (m.getName().equals(fr.getMethodName()) && m.isAnnotationPresent(org.junit.jupiter.api.Test.class)) return true;
                    }
                    return false;
                })
                .map(fr -> fr.getDeclaringClass().getSimpleName() + "#" + fr.getMethodName())
                .findFirst().orElse("?"));
    }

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
     * skips when FourWay builds a refused call's would-be transaction (the interpreter's test-only skip hook, InterpreterSkip; null: the first alone).
     */
    record Mutant(Map<String, String> scripts, List<String> mismatches, Map<String, int[]> evaluated, Map<String, Script> built,
                  java.util.function.Predicate<String> skip, List<String> traces, Set<String> rawDone, Map<String, String> allBut,
                  Map<String, String> confirmed, Set<String> sameKeys, List<Runnable> rawPending,
                  org.julclang.state.testkit.Untranslated untranslated, List<String> translationErrors, List<String> observerErrors,
                  java.util.concurrent.atomic.AtomicLong started, java.util.concurrent.atomic.AtomicLong completed, Set<Long> disagreements) {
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
                    ConcurrentHashMap.newKeySet(), java.util.Collections.synchronizedList(new ArrayList<>()),
                    new org.julclang.state.testkit.Untranslated(), java.util.Collections.synchronizedList(new ArrayList<>()),
                    java.util.Collections.synchronizedList(new ArrayList<>()), new java.util.concurrent.atomic.AtomicLong(),
                    new java.util.concurrent.atomic.AtomicLong(), ConcurrentHashMap.newKeySet());
        }

        /**
         * Whether every observation this run started (each evaluation the observer processed for it, each of rule 8's
         * deferred edit sets) completed (#234 r15 C196-C198, on M2): counted completed by its very last statement, so one
         * that failed, however, leaves started above completed, which breaks the run whatever is or is not recorded.
         */
        boolean complete() {
            return started.get() == completed.get();
        }

        /**
         * Whether this run is broken for want of a comparison (#234 r11 C185, C186, r12 C192, r13 C194): a context the
         * retargeting refused, a failed translation or a failure of the observer itself. Never a kill, and none of its
         * confirmations or same-key vectors counts as evidence.
         */
        boolean uncompared() {
            return !complete() || untranslated.size() > 0 || !translationErrors.isEmpty() || !observerErrors.isEmpty();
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
            for (Runnable r : pending) {
                started.incrementAndGet();
                try {
                    r.run();
                    completed.incrementAndGet();   // the very last statement: the edits were all processed
                } catch (Throwable e) {
                    failed(observerErrors, e, () -> "rule 8's edits");   // #234 r13 C194, r14, r15: broken, never a kill
                }
            }
        }
    }

    /** The description of an observer failure that could not be described (its rendering failed too). */
    static final String UNDESCRIBED = "an observer failure that could not be described";

    /**
     * Records a failed observation's description in {@code errors}, best-effort (#234 r15 C196, on M2): the run is already
     * broken (its observation never completed). Neither the throwable's toString nor anything else is rendered unguarded:
     * any failure while describing or recording leaves {@link #UNDESCRIBED}. A VirtualMachineError other than a stack
     * overflow is then rethrown, the original one.
     */
    static void failed(List<String> errors, Throwable e, java.util.function.Supplier<String> where) {
        Throwable fatal = e instanceof VirtualMachineError && !(e instanceof StackOverflowError) ? e : null;
        String x = UNDESCRIBED;
        try {
            x = where.get() + ": " + e.getClass().getName() + ": " + e.getMessage();
            if (e instanceof StackOverflowError) {
                // Where it recursed: the distinct frames nearest the overflow (the recursion repeats them).
                var frames = new java.util.LinkedHashSet<String>();
                for (StackTraceElement s : e.getStackTrace()) {
                    if (frames.size() >= 6) break;
                    frames.add(s.getClassName().replaceAll(".*\\.", "") + "." + s.getMethodName() + ":" + s.getLineNumber());
                }
                x += " (recursing in " + frames + ")";
            }
        } catch (Throwable f) {
            if (fatal == null && f instanceof VirtualMachineError && !(f instanceof StackOverflowError)) fatal = f;
        }
        try {
            errors.add(x);
        } catch (Throwable f) {
            if (fatal == null && f instanceof VirtualMachineError && !(f instanceof StackOverflowError)) fatal = f;
        }
        if (fatal instanceof VirtualMachineError vm) throw vm;
    }

    /** Whether every quantity of every input's and output's value in {@code context} is non-negative (as the ledger requires). */
    static boolean ledgerQuantities(PlutusData context) {
        return org.julclang.state.testkit.LedgerShape.quantities(context);   // #245 r7: the one place for the ledger's shape
    }

    /** Group confirmation (rule 3): each unconfirmed member's "all but" script evaluated on a group kill vector. */
    /**
     * The cache key of a member's "all but" script (#245 r2 C102): the member and the exact encoding of the params applied
     * to it (their Plutus data's CBOR), never a Java hash, which equal hashes of different params would share.
     */
    static String allButKey(String member, Object params) {
        return "allBut " + member + "@" + (params == null ? "" : HexFormat.of().formatHex(
                org.julclang.core.cbor.PlutusDataCborEncoder.encode(StateHarness.data(params))));
    }

    static void confirm(Mutant mutant, ContractSpec<?> spec, Object params, java.util.function.Function<byte[], PlutusData> context,
                                String vector) {
        for (var e : mutant.allBut().entrySet()) {
            if (mutant.confirmed().containsKey(e.getKey())) continue;
            Script s = mutant.built().computeIfAbsent(allButKey(e.getKey(), params), k -> build(spec, params, e.getValue()));
            PlutusData c;
            try {
                c = context.apply(s.policy());
            } catch (IllegalArgumentException untranslatable) {
                // #234 r11 C186 (carried to M2): a context the "all but" script cannot be given breaks the run (AikenLegMutants
                // reads translationErrors); it is never an exception a test failure could carry into a kill.
                mutant.translationErrors().add(vector + " (all-but " + e.getKey() + "): " + untranslatable.getMessage());
                continue;
            }
            if (!ValidatorTest.evaluate(s.program(), c).isSuccess()) mutant.confirmed().putIfAbsent(e.getKey(), vector);
        }
    }

    static final ThreadLocal<Mutant> MUTANT = new ThreadLocal<>();

    /**
     * ADR-0026 D10 rule 8, the raw-context differential (on unless {@code -Djoust.aiken.leg.raw=false}): every distinct
     * context both validators accept is a base of its arm (contract, purpose and redeemer constructor; RawBases, F56; a
     * mutation run keeps one per arm), edited by {@link RawContexts},
     * and both validators evaluate every edit. The Aiken validator must never accept what the JuLC one refuses, and
     * outside D12's refuse-more classes ({@link #refuseMoreClass}) the verdicts must be equal. A mutation run evaluates
     * the same edits for the mutated contract: a verdict difference on an edit the unmutated scripts agree on kills.
     */
    static final boolean RAW = !"false".equals(System.getProperty("joust.aiken.leg.raw", "true"));
    /**
     * Set by {@link FourWay} around a call the JVM refused with a require's key: each refusing Aiken evaluation's check (its
     * last trace's class), so the call's key is checked on the Aiken validator too (I8, both builds; #245 C85).
     */
    static final ThreadLocal<List<String>> REFUSALS = new ThreadLocal<>();
    /**
     * ADR-0026 r23 (#245 C83): a named vector of a four-way test, set around its call. A mutation run records, for the
     * mutant, {@code (untraced) <name>} when the mutant and the unmutated validator both refuse it untraced: the evidence
     * D10 requires for a REDECODE check that cannot raise its key.
     */
    static final ThreadLocal<String> VECTOR = new ThreadLocal<>();

    /**
     * #245 C81: a counterfactual own script hash, set around a four-way call. Both validators (JuLC and Aiken, mutated or
     * not) evaluate the call's contexts with this contract's own hash renamed to it, as {@link ScriptContexts} retargets a
     * context to a build's hash; a validator reads its own hash only from the context. It reaches what no ledger can hold:
     * a params field naming the contract's own policy (a script hash inside the parameters applied to that script), so
     * that made_all's not_self comparisons are decided by a verdict. Test-only; rule 8 and the budgets skip such contexts.
     */
    static final ThreadLocal<byte[]> OWN_AS = new ThreadLocal<>();

    /** The JuLC validator's verdicts on the spend contexts evaluated under {@link #OWN_AS}, in order, when set. */
    static final ThreadLocal<List<Boolean>> OWN_AS_JULC = new ThreadLocal<>();
    /** With {@link #REFUSALS}: each refusing evaluation's full trace lists, Aiken's then JuLC's (#245 C85). */
    static final ThreadLocal<List<List<String>>> REFUSAL_TRACES = new ThreadLocal<>();
    static final Set<String> RAW_DONE = ConcurrentHashMap.newKeySet();
    /** #253 ADR r34 F56: the bases taken (org.julclang.state.testkit.RawBases: every distinct jointly accepted context). */
    static final org.julclang.state.testkit.RawBases.Taken RAW_BASES = new org.julclang.state.testkit.RawBases.Taken();
    /** Every raw edit the unmutated differential classified (paired, vacuous, unpaired or untranslated). */
    static final java.util.concurrent.atomic.AtomicLong RAW_CLASSIFIED = new java.util.concurrent.atomic.AtomicLong();
    /** Per contract and list: edits, equal verdicts, Aiken alone accepts, Aiken alone refuses (a refuse-more class). */
    static final Map<String, int[]> RAW_TALLY = new ConcurrentHashMap<>();
    /** #245 r3 C104: per contract and list, the malformed-copy-before edits: both refuse, both accept, verdicts differ. */
    static final Map<String, int[]> RAW_BEFORE = new ConcurrentHashMap<>();
    /** Per arm kind (purpose): edits. */
    static final Map<String, int[]> RAW_ARMS = new ConcurrentHashMap<>();
    static final List<String> RAW_PROBLEMS = java.util.Collections.synchronizedList(new ArrayList<>());
    static final List<String> RAW_REFUSE_MORE = java.util.Collections.synchronizedList(new ArrayList<>());
    /** #262 V1007: rule 8 edits checked to commute with a pure renaming [0], and those on a re-sorted translation [1]. */
    static final java.util.concurrent.atomic.AtomicInteger[] RAW_COMMUTE = {new java.util.concurrent.atomic.AtomicInteger(),
            new java.util.concurrent.atomic.AtomicInteger()};

    /** {@code d} with every byte string equal to {@code from} replaced by {@code to}, map keys included, nothing re-sorted. */
    static PlutusData renamedEverywhere(PlutusData d, byte[] from, byte[] to) {
        // Iterative (post-order over an explicit stack): a deep opaque datum must not overflow the thread's stack (#253's
        // aDeepOpaqueDatum_crossesTheLegWithoutRecursion).
        record Node(PlutusData d, boolean expanded) {}
        var work = new java.util.ArrayDeque<Node>();
        var done = new java.util.ArrayDeque<PlutusData>();
        work.push(new Node(d, false));
        while (!work.isEmpty()) {
            Node n = work.pop();
            List<PlutusData> kids = children(n.d());
            if (!n.expanded() && !kids.isEmpty()) {
                work.push(new Node(n.d(), true));
                for (int i = kids.size() - 1; i >= 0; i--) work.push(new Node(kids.get(i), false));
                continue;
            }
            if (n.d() instanceof PlutusData.BytesData b) {
                done.push(Arrays.equals(b.value(), from) ? new PlutusData.BytesData(to.clone()) : b);
                continue;
            }
            // The children's results, in order: the last pushed is the last child.
            var rebuilt = new ArrayList<PlutusData>(kids.size());
            for (int i = 0; i < kids.size(); i++) rebuilt.add(null);
            for (int i = kids.size() - 1; i >= 0; i--) rebuilt.set(i, done.pop());
            done.push(switch (n.d()) {
                case PlutusData.ConstrData c -> new PlutusData.ConstrData(c.tag(), rebuilt);
                case PlutusData.ListData l -> new PlutusData.ListData(rebuilt);
                case PlutusData.MapData m -> {
                    var es = new ArrayList<PlutusData.Pair>(m.entries().size());
                    for (int i = 0; i < m.entries().size(); i++) es.add(new PlutusData.Pair(rebuilt.get(2 * i), rebuilt.get(2 * i + 1)));
                    yield new PlutusData.MapData(es);
                }
                default -> n.d();
            });
        }
        return done.pop();
    }

    /**
     * #262 V1005: per arm with an edit of a datum D12 lets the Aiken validator decode at entry (a class 1/2 or 2 refuse-more,
     * or a both-refuse I8 exception, RAW_I8_EXCEPTIONS), its well-typed control: the arm's accepted
     * context with the continuing state wrong but well typed (its first integer field plus one), on both validators:
     * {JuLC verdict, JuLC traces, Aiken verdict, Aiken traces}. Both refuse at the same named check, where JuLC refused the
     * ill-typed edits.
     */
    static final Map<String, List<String>> RAW_EARLIER_CONTROL = new ConcurrentHashMap<>();

    /** Per arm: the "a first input with ..." edits, each with both verdicts ({@code J+A-}: JuLC accepts, Aiken refuses). */
    static final Map<String, List<String>> RAW_FIRST_INPUT = new ConcurrentHashMap<>();
    /** #262 C307: per contract, the raw edits both validators refuse with equal whole trace lists, and of them untraced on both. */
    static final Map<String, int[]> RAW_TRACED = new ConcurrentHashMap<>();
    /**
     * One raw edit's unmutated outcome, complete and immutable (#234 final pass D43): both verdicts and the JuLC refusal's
     * key. The baseline and the mutation runs fill it by the same operation ({@link #rawBase}).
     */
    record RawBase(boolean julc, boolean aiken, String julcKey, List<String> julcTraces, List<String> aikenTraces) {
        static RawBase of(EvalResult j, EvalResult a) {
            String last = lastTrace(j);
            return new RawBase(j.isSuccess(), a.isSuccess(), last == null ? null : traceClass(last), traces(j), traces(a));
        }

        /** The Aiken refusal's check (its last trace's class), or null. */
        String aikenKey() {
            return aikenTraces.isEmpty() ? null : traceClass(aikenTraces.get(aikenTraces.size() - 1));
        }

        /**
         * Both refuse with the same ordered trace list (complete strings, #253 r6 C217; both untraced included): the baseline a
         * mutant's refusal is compared with (#245 C86; r2 C96: the whole list, never the last trace alone).
         */
        boolean sameRefusal() {
            return !julc && !aiken && org.julclang.state.testkit.RawI8.same(aikenTraces, julcTraces);
        }
    }

    /** A result's traces (none: empty). */
    static List<String> traces(EvalResult r) {
        return r.traces() == null ? List.of() : List.copyOf(r.traces());
    }

    /** Raw edits both validators refuse naming the same check, and those whose difference D12 lists (#245 C86). */
    static final java.util.concurrent.atomic.AtomicInteger RAW_SAME_REFUSAL = new java.util.concurrent.atomic.AtomicInteger();
    static final List<String> RAW_I8_EXCEPTIONS = java.util.Collections.synchronizedList(new ArrayList<>());

    /**
     * #253 r6 C217 (C199): both accept with the same complete trace lists, or the difference named ({@code what}); null when
     * equal. Shared by the leg's evaluations and rule 8's raw edits.
     */
    static String acceptedTraces(String what, List<String> aikenTraces, List<String> julcTraces) {
        return org.julclang.state.testkit.RawI8.same(aikenTraces, julcTraces) ? null
                : what + ": both accept, with different trace lists (Aiken " + aikenTraces + ", JuLC " + julcTraces + ")";
    }

    /**
     * A trace list as the checks it names, in order: each trace's first line ({@link #traceClass}); null is empty. For
     * mutation classification (a kill by another check) only: parity compares complete strings (C217).
     */
    static List<String> classes(List<String> traces) {
        return traces == null ? List.of() : traces.stream().map(AikenLeg::traceClass).toList();
    }

    /** A raw edit's full identity: the arm, the edit (index and name) and the whole JuLC context it edits (D43: no hash). */
    /** Keyed by the context's exact byte encoding ({@link org.julclang.state.testkit.DataKey}, #234 r16 C204: stack-safe by construction). */
    record RawKey(String arm, int index, String edit, org.julclang.state.testkit.DataKey context) {}

    private static final Map<RawKey, RawBase> RAW_BASELINE = new ConcurrentHashMap<>();
    private static final Set<RawKey> RAW_RECHECKED = ConcurrentHashMap.newKeySet();

    /**
     * The unmutated outcome of a raw edit, from the cache or evaluated. The first hit of each key in a mutation run is
     * evaluated again from cold; a difference fails the run (a warm cache must give what a cold one gives).
     */
    static RawBase rawBase(RawKey key, java.util.function.Supplier<EvalResult> j, java.util.function.Supplier<EvalResult> a, boolean recheck) {
        boolean[] fresh = {false};
        RawBase base = RAW_BASELINE.computeIfAbsent(key, k -> {
            fresh[0] = true;
            return RawBase.of(j.get(), a.get());
        });
        if (recheck && !fresh[0] && RAW_RECHECKED.add(key)) {
            RawBase cold = RawBase.of(j.get(), a.get());
            if (!cold.equals(base)) {
                throw new IllegalStateException("the raw baseline cache differs from a cold evaluation: " + key.arm() + " [" + key.edit()
                        + "]: cached " + base + ", cold " + cold);
            }
        }
        return base;
    }
    /**
     * #245 r7: the off-ledger bases (LedgerShape.unmintable). As F56 takes every distinct ledger context, every distinct
     * off-ledger context of an arm is one of its bases (a generated program's once per exact context in its plan, #253 r9 C364: {@link #generatedTake}; {@link #OFF_LEDGER_DONE} only marks the arm); #245 r8
     * C234: every name an off-ledger context excludes is collected for the mint proofs, taken or not
     * ({@link org.julclang.state.testkit.OffLedgerBases}).
     */
    static final Set<String> OFF_LEDGER_DONE = ConcurrentHashMap.newKeySet();
    static final org.julclang.state.testkit.OffLedgerBases OFF_LEDGER = new org.julclang.state.testkit.OffLedgerBases();
    /** #245 r7: each off-ledger base's edits the Aiken validator alone refuses (counted and pinned, never admitted). */
    static final Map<String, Integer> OFF_LEDGER_REFUSALS = new ConcurrentHashMap<>();
    /** #245 r7: each off-ledger base's edits (no rule-8 edits), and its Aiken-only refusals in full (both complete traces). */
    static final Map<String, Integer> OFF_LEDGER_EDITS = new ConcurrentHashMap<>();
    static final Set<String> OFF_LEDGER_REFUSED = ConcurrentHashMap.newKeySet();
    /**
     * #253 r8 (ADR-0026 r36/r37 rule 8, F61): every evaluated off-ledger context (a base's edit of either kind of base),
     * its Aiken-only refusals and both-refuse trace differences pinned per occurrence ({@code /aiken-offledger-edits.tsv}).
     */
    static final org.julclang.state.testkit.OffLedgerEdits OFF_LEDGER_CONTEXTS = new org.julclang.state.testkit.OffLedgerEdits();
    /**
     * #253 r8 (ADR-0026 r36 F63): the distinct jointly accepted contexts with a negative quantity in an input's or output's
     * value (no base: no ledger builds them), per leg; the count is printed and pinned ({@code /aiken-negative-quantities.tsv}).
     */
    static final Map<String, Set<org.julclang.state.testkit.DataKey>> NEGATIVE_QUANTITY = Map.of("m1m2", ConcurrentHashMap.newKeySet(),
            "m3", ConcurrentHashMap.newKeySet(), "m4", ConcurrentHashMap.newKeySet());   // #262 r9: M4's own (its observer is M3's)
    /** #262 r12: where each M4 negative-quantity context was met (contract, purpose and scenario), printed for review. */
    static final Map<org.julclang.state.testkit.DataKey, String> NEGATIVE_QUANTITY_WHERE = new ConcurrentHashMap<>();

    /** #253 r8: the negative-quantity count's problem against its pin for {@code leg} and this build (null: as pinned). */
    static String negativeQuantityProblem(String leg) {
        int n = NEGATIVE_QUANTITY.get(leg).size();
        try (var in = AikenLeg.class.getResourceAsStream("/aiken-negative-quantities.tsv")) {
            if (in == null) return "negative-quantity pins: no /aiken-negative-quantities.tsv on the class path";
            return org.julclang.state.testkit.CountPins.problem(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), leg,
                    offLedgerBuild(leg), "negative-quantity contexts", n);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** #253 r8: the edits of an off-ledger base that remove its reason, judged as ledger contexts (never coverage), per arm. */
    static final Map<String, Integer> OFF_LEDGER_LEDGER_EDITS = new ConcurrentHashMap<>();

    /** #253 r8: this run's off-ledger contexts' pin rows ({@link org.julclang.state.testkit.OffLedgerEdits#rows}). */
    static List<String> offLedgerEditRows(String leg) {
        return OFF_LEDGER_CONTEXTS.rows(leg, offLedgerBuild(leg));
    }

    /** #253 r8: the problems of this run's off-ledger contexts against {@code /aiken-offledger-edits.tsv}'s pins (an exact multiset). */
    static List<String> offLedgerEditProblems(String leg) {
        try (var in = AikenLeg.class.getResourceAsStream("/aiken-offledger-edits.tsv")) {
            if (in == null) return List.of("off-ledger context pins: no /aiken-offledger-edits.tsv on the class path");
            return org.julclang.state.testkit.OffLedgerEdits.problems(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), leg,
                    offLedgerBuild(leg), offLedgerEditRows(leg));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** #245 r7: each MINT arm's first ledger-shaped base and each contract's description, for {@link org.julclang.state.testkit.MintProof}. */
    static final Map<String, org.julclang.state.testkit.MintProof.Probe> MINT_PROBES = new ConcurrentHashMap<>();
    static final Map<String, com.fasterxml.jackson.databind.JsonNode> MINT_DESCRIPTIONS = new ConcurrentHashMap<>();

    /** #245 r7: the leg's proof that every name an off-ledger base excludes is unmintable (MintProof). */
    static List<String> mintProofs(String leg, java.util.function.Consumer<String> print) {
        String build = offLedgerBuild(leg);
        var proved = new java.util.TreeSet<String>();
        var problems = new ArrayList<>(org.julclang.state.testkit.MintProof.problems(leg, build, OFF_LEDGER.names(), MINT_PROBES, MINT_DESCRIPTIONS::get,
                print, proved));
        print.accept("MINT PROOFS " + leg + " " + build + ": " + proved.size() + " proofs");
        proved.forEach(r -> print.accept("MINT PROOF PIN\t" + r));
        try (var in = AikenLeg.class.getResourceAsStream("/aiken-offledger.tsv")) {
            if (in == null) return List.of("mint proofs: no /aiken-offledger.tsv on the class path");
            problems.addAll(org.julclang.state.testkit.MintProof.pinProblems(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8),
                    leg, build, proved));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return problems;
    }

    /** A leg's build by its trace setting (the M3 leg's own: {@link #M3_TRACES}). */
    static String offLedgerBuild(String leg) {
        return (leg.equals("m3") ? M3_TRACES : TRACES) ? "traced" : "default";
    }

    /** #245 r7, r8 C234: the off-ledger bases of this run, as pin rows ({@link org.julclang.state.testkit.OffLedgerBases#rows}). */
    static List<String> offLedgerRows(String leg) {
        return OFF_LEDGER.rows(leg, offLedgerBuild(leg), OFF_LEDGER_REFUSALS, RAW_DONE::contains);
    }

    /**
     * #245 r7: the problems of this run's off-ledger bases against {@code /aiken-offledger.tsv}'s pins for {@code leg} and
     * this build: exactly the pinned rows (a new base, a changed count or reason, a pinned row gone: each fails until reviewed).
     */
    static List<String> offLedgerProblems(String leg) {
        try (var in = AikenLeg.class.getResourceAsStream("/aiken-offledger.tsv")) {
            if (in == null) return List.of("off-ledger pins: no /aiken-offledger.tsv on the class path");
            return org.julclang.state.testkit.OffLedgerBases.problems(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), leg,
                    offLedgerBuild(leg), offLedgerRows(leg));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Rule 8's coverage per arm and arm kind, against the contracts' arm inventory (#234 final pass D44). */
    static final org.julclang.state.testkit.RawCoverage RAW_COVERAGE = new org.julclang.state.testkit.RawCoverage();

    /** The description of {@code contract}'s Aiken build (its arm inventory), beside its script in dsl-aiken's classes. */
    static Path descriptionFile(String contract) {
        return classesOf(contract).resolve("META-INF/joust/org.julclang.state.examples.dsl." + contract + ".json");
    }

    /** The classes that hold {@code contract}'s Aiken build: examples:dsl-aiken's (M1), examples:dsl-aiken-m3's (M3c). */
    static Path classesOf(String contract) {
        return Path.of(M1.contains(contract) || M3_CLASSES == null ? CLASSES : M3_CLASSES);
    }

    /** #245 r5 C127: the identity rule 8 keys an observed contract's arms by: a generated program by its own name. */
    static String rawIdentity(String contract, String program) {
        return GENERATED.equals(contract) && program != null ? GENERATED + ":" + program : contract;
    }

    /** The arm of a context: contract, purpose (the key's first word) and the redeemer's constructor. */
    static String arm(String contract, String key, PlutusData context) {
        PlutusData r = ((PlutusData.ConstrData) context).fields().get(1);
        // The full tag (#234 r13 C194): a redeemer is opaque data, of any tag; tag() refuses one outside an int.
        return contract + " " + key.replaceAll(" .*", "") + " " + (r instanceof PlutusData.ConstrData c ? "#" + c.constructorTag() : "?");
    }

    /**
     * D12's refuse-more classes that an edit of the transaction can reach (Aiken refuses, JuLC accepts), or null, established
     * on the evaluated arm (#245 r4 C118): class 2, the own input's datum (the own state's typed decode); class 1/2, the datum
     * of the reference input a read state of the arm resolves to (its read number: the entry key {@code #read:<word>.<n>});
     * class 3, a deposit claim's {@code by} in the arm's output registry ({@link #depositClaimBy}). Any other input's or
     * reference input's datum is no position.
     */
    /** RawContextsExtra's inner-constructor family names (both: every equal datum retagged, or the spent input's only). */
    static final java.util.regex.Pattern INNER = org.julclang.state.testkit.RawInner.INNER;

    /**
     * D12's refuse-more classes that an edit of the transaction can reach (Aiken refuses, JuLC accepts), or null,
     * established on the evaluated arm (#245 r4 C118): class 3, a deposit claim's {@code by} in the arm's output registry
     * ({@link #depositClaimBy}); class 4, a purpose's field ({@link #purposeField}); and the datum positions shared with the
     * processor gate ({@link org.julclang.state.testkit.RawPositions#datum}: class 1/2, the reference input a read state of
     * the arm resolves to; class 2, the own state at the arm's own token kind, and M3's positions). Any other: null.
     */
    static org.julclang.state.testkit.RawI8.Position refuseMoreClass(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm) {
        return refuseMoreClass(v, context, arm, org.julclang.state.testkit.LedgerShape.Mintable.NONE);
    }

    /**
     * The same on a contract of {@code kinds} ({@link #kinds}: ruling A, its own fungible tokens may sit beside the
     * instance; #245 r8 C237, a 0x4B name is one of them only where the contract has no keyed type).
     * <p>#245 r7 C231: every datum position is an edit inside the inline state payload only
     * ({@link org.julclang.state.testkit.RawArm#onlyInlinePayload}): the {@code OutputDatum} wrapper's edits ({@code tag 3},
     * a datum hash) are never one, and each position also requires its input's identity (the script address and the state's
     * token: {@link org.julclang.state.testkit.RawArm#ownStateAt}, {@link org.julclang.state.testkit.RawArm#readAt}).
     */
    static org.julclang.state.testkit.RawI8.Position refuseMoreClass(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm,
                                                                     org.julclang.state.testkit.LedgerShape.Mintable kinds) {
        if (arm == null || arm.word() == null) return null;
        var claim = depositClaimBy(v, context, arm);
        if (claim != null) return claim;
        var purposeField = purposeField(v, context, arm);
        if (purposeField != null) return purposeField;
        // #253 r7 (the coordinator's ruling (A)): the datum positions, shared with the processor gate (RawPositions).
        return org.julclang.state.testkit.RawPositions.datum(v, context, arm, kinds);
    }

    /**
     * What {@code description}'s policy mints ({@link org.julclang.state.testkit.LedgerShape.Mintable#of}: its owned, intent,
     * keyed and fungible kinds; #245 r8 C237, the one reading of them), none when unknown.
     */
    static org.julclang.state.testkit.LedgerShape.Mintable kinds(com.fasterxml.jackson.databind.JsonNode description) {
        var k = org.julclang.state.testkit.LedgerShape.Mintable.of(description);
        return k == null ? org.julclang.state.testkit.LedgerShape.Mintable.NONE : k;
    }

    /**
     * #253 r5, the coordinator's rulings 1-3 (D12 class 4, a purpose's field): on the arm of the script info's own purpose
     * only, (1) the Publishing script info's field 1 (the certificate) with a field more, on a certify arm; (2) the
     * Proposing script info's field 1 (the proposal procedure) with a field more, on a propose arm; (3) a voter's action id
     * with a field more, on a vote arm, only where that voter is the one the Voting script info's field 0 names (resolved by
     * value in the context, never by index). Anything else: null.
     */
    static org.julclang.state.testkit.RawI8.Position purposeField(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm) {
        var sc = (PlutusData.ConstrData) context;
        if (!(sc.fields().get(2) instanceof PlutusData.ConstrData si)) return null;
        int purpose = si.constructorTag().intValueExact();
        String w = arm.word();
        if (v.list().equals("script info") && si.fields().size() == 2) {
            if (purpose == 3 && w.startsWith("certify") && v.name().equals("script info (purpose 3): field 1 with a field more")) {
                return new org.julclang.state.testkit.RawI8.Position("4", "D12 class 4: the Publishing purpose's certificate (field 1)", w, null, 0);
            }
            if (purpose == 5 && w.startsWith("propose") && v.name().equals("script info (purpose 5): field 1 with a field more")) {
                return new org.julclang.state.testkit.RawI8.Position("4", "D12 class 4: the Proposing purpose's proposal procedure (field 1)", w, null, 0);
            }
            return null;
        }
        // #253 r6 C214 (the coordinator's ruling; D12 class 4, ADR-0026 line ~577: "the voter's entry in the votes map (each
        // action id and each of its votes; (r15, V111) a later vote with an extra field is refused too; other voters' entries
        // are read by neither)"): the voter the Voting purpose's field 0 names, by value; an action id with a field more, a
        // vote with a field more or under an unknown constructor, under that voter's existing action ids, a later
        // (duplicate-id) entry included. Another voter's entry is never class 4 (left unclassified: the gate fails).
        var m = java.util.regex.Pattern.compile("^voter (\\d+)'s (?:action id \\d+ with a field more|vote \\d+ (?:with a field more|under an unknown constructor 3)"
                + "|action id \\d+ repeated after it, its vote (?:with a field more|under an unknown constructor 3))$").matcher(v.name());
        if (v.list().equals("votes") && purpose == 4 && w.startsWith("vote") && si.fields().size() == 1 && m.matches()) {
            var info = (PlutusData.ConstrData) sc.fields().get(0);
            if (!(info.fields().get(12) instanceof PlutusData.MapData votes)) return null;
            int at = Integer.parseInt(m.group(1));
            if (at >= votes.entries().size() || !same(votes.entries().get(at).key(), si.fields().get(0))) return null;   // another voter's
            String what = v.name().contains("repeated after it") ? "a later (duplicate-id) vote" : v.name().contains("'s vote ") ? "vote" : "action id";
            return new org.julclang.state.testkit.RawI8.Position("4", "D12 class 4: the Voting purpose's voter's " + what, w, null, 0);
        }
        return null;
    }

    /** #253 r6 C214: the vote shapes each vote of the voting voter's entry must be paired in (RawContextsExtra's names). */
    static final List<String> VOTE_SHAPES = List.of("vote %d with a field more", "vote %d under an unknown constructor 3",
            "action id %d repeated after it, its vote with a field more", "action id %d repeated after it, its vote under an unknown constructor 3",
            "action id %d with a field more");

    /**
     * #253 r6 C214: the vote families not paired on a voting base ({@code paired}: "votes: <name>"): for the voter the Voting
     * purpose names (by value; on a vote arm), each of its action ids in every {@link #VOTE_SHAPES}. Empty off a vote arm.
     */
    static List<String> voteCoverage(PlutusData context, org.julclang.state.testkit.RawArm arm, Set<String> paired) {
        var sc = (PlutusData.ConstrData) context;
        if (arm == null || arm.word() == null || !arm.word().startsWith("vote") || !(sc.fields().get(2) instanceof PlutusData.ConstrData si)
                || !si.constructorTag().equals(java.math.BigInteger.valueOf(4)) || si.fields().size() != 1) return List.of();
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        if (!(info.fields().get(12) instanceof PlutusData.MapData votes)) return List.of("(no votes map)");
        var missing = new ArrayList<String>();
        boolean found = false;
        for (int at = 0; at < votes.entries().size(); at++) {
            var e = votes.entries().get(at);
            if (!same(e.key(), si.fields().get(0))) continue;
            found = true;
            if (!(e.value() instanceof PlutusData.MapData inner)) {
                missing.add("voter " + at + ": not a map");
                continue;
            }
            for (int j = 0; j < inner.entries().size(); j++) {
                for (String shape : VOTE_SHAPES) {
                    String name = "votes: voter " + at + "'s " + String.format(java.util.Locale.ROOT, shape, j);
                    if (!paired.contains(name)) missing.add(name);
                }
            }
        }
        if (!found) missing.add("(the voting voter has no entry)");
        return missing;
    }


    /** #253 r5 ruling 4 and ruling B: {@link org.julclang.state.testkit.RawInner#position} (shared with the processor gate). */
    static org.julclang.state.testkit.RawI8.Position innerConstructor(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm,
                                                                       int at, org.julclang.state.testkit.LedgerShape.Mintable kinds) {
        return org.julclang.state.testkit.RawInner.position(v, context, arm, at, kinds);
    }

    static org.julclang.state.testkit.RawI8.Position innerConstructor(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm, int at) {
        return org.julclang.state.testkit.RawInner.position(v, context, arm, at);
    }

    static PlutusData retagged(PlutusData context, int at, int out, PlutusData r) {
        return org.julclang.state.testkit.RawInner.retagged(context, at, out, r);
    }

    /** Why ruling 4 does not admit the edit (null: it does): {@link org.julclang.state.testkit.RawInner#whyNot}. */
    static String innerWhyNot(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm, int at, org.julclang.state.testkit.LedgerShape.Mintable kinds) {
        return org.julclang.state.testkit.RawInner.whyNot(v, context, arm, at, kinds);
    }

    static String innerWhyNot(RawContexts.Variant v, PlutusData context, int at) {
        return org.julclang.state.testkit.RawInner.whyNot(v, context, at);
    }

    /** What {@code contract}'s policy mints, by its description ({@link #kinds(com.fasterxml.jackson.databind.JsonNode)}). */
    static org.julclang.state.testkit.LedgerShape.Mintable kinds(String contract) {
        return KINDS.computeIfAbsent(contract, c -> {
            try {
                return kinds(description(c, null));
            } catch (RuntimeException e) {
                return org.julclang.state.testkit.LedgerShape.Mintable.NONE;   // fail closed: no kind beside the instance
            }
        });
    }

    private static final Map<String, org.julclang.state.testkit.LedgerShape.Mintable> KINDS = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * ADR-0026 D12's I8 exceptions a raw edit can reach (#245 C86), or null: the shared classifier
     * ({@link org.julclang.state.testkit.RawI8#exception}, #245 r3 C108, r4 C118) over the edit's position on the evaluated
     * arm and both complete ordered trace lists.
     */
    static String i8Exception(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm,
                              org.julclang.state.testkit.RawI8.Inventory inventory, List<String> aikenTraces, List<String> julcTraces) {
        return i8Exception(v, context, arm, org.julclang.state.testkit.LedgerShape.Mintable.NONE, inventory, aikenTraces, julcTraces);
    }

    /** The same on a contract of {@code kinds} ({@link #refuseMoreClass}). */
    static String i8Exception(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm, org.julclang.state.testkit.LedgerShape.Mintable kinds,
                              org.julclang.state.testkit.RawI8.Inventory inventory, List<String> aikenTraces, List<String> julcTraces) {
        return org.julclang.state.testkit.RawI8.exception(refuseMoreClass(v, context, arm, kinds), inventory, aikenTraces, julcTraces);
    }

    /**
     * #245 r5 C123: the check inventory of the arm of {@code julcContext} ({@link org.julclang.state.testkit.RawI8.Inventory}):
     * from the contract's description (as {@link #rawArm} reads it), {@code f}'s message map and its JuLC program's strings.
     */
    static org.julclang.state.testkit.RawI8.Inventory rawInventory(FourWay f, String contract, PlutusData julcContext) {
        var d = description(f, contract);
        com.fasterxml.jackson.databind.JsonNode messages;
        try {
            messages = new ObjectMapper().readTree(f.sourceMapJson).path("messages");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return org.julclang.state.testkit.RawI8.Inventory.of(d, julcContext, messages, f.programStrings());
    }

    private static final Map<String, com.fasterxml.jackson.databind.JsonNode> M3_MESSAGES = new ConcurrentHashMap<>();
    private static final Map<String, Set<String>> M3_STRINGS = new ConcurrentHashMap<>();
    private static final Map<String, Map<String, Set<String>>> M3_CONJUNCTS = new ConcurrentHashMap<>();

    /**
     * #253 r6 C216: the purpose handlers' conjuncts of {@code contract}'s generated JuLC validator {@code source}
     * ({@link org.julclang.state.testkit.RawI8#purposeConjuncts}); every purpose handler {@code description} lists
     * (withdraw, certify for publish, vote, propose) must be in it, else this throws: a source without them (the Aiken
     * build's holder class) would leave an arm's inventory without its conjuncts.
     */
    static Map<String, Set<String>> purposeConjunctsOf(String contract, String source, com.fasterxml.jackson.databind.JsonNode description) {
        var found = org.julclang.state.testkit.RawI8.purposeConjuncts(source);
        for (var h : description.path("x-joust").path("purposes")) {
            String p = h.path("redeemer").path("purpose").asText(h.path("purpose").asText());
            String pw = p.equals("publish") ? "certify" : p;
            if (List.of("withdraw", "certify", "vote", "propose").contains(pw) && !found.containsKey(pw)) {
                throw new IllegalStateException(contract + ": the generated validator has no " + pw + " handler (not the JuLC validator?)");
            }
        }
        return found;
    }

    /** examples/dsl's generated validator sources: the JuLC programs the M3 leg evaluates (#253 r6 C216). */
    static final Path JULC_GENERATED = Path.of("../examples/dsl/build/generated/sources/annotationProcessor/java/main/org/julclang/state/examples/dsl");
    /** #262 r13: the M4 probe's generated validator sources (examples:dsl-aiken-m4's probe source set, its JuLC build). */
    static final Path JULC_M4_PROBE_GENERATED = Path.of("../examples/dsl-aiken-m4/build/generated/sources/annotationProcessor/java/probe/org/julclang/state/examples/dsl");

    /**
     * #245 r5 C123 over M3 (#253): the same for a built contract, its message map the build's {@code <Contract>.jscmap.json}
     * (beside its classes, in the build's resources: never absent, the run fails without it) and its JuLC program's strings.
     */
    static org.julclang.state.testkit.RawI8.Inventory rawInventory(String contract, Program julc, PlutusData julcContext) {
        var messages = M3_MESSAGES.computeIfAbsent(contract, c -> {
            Path build = classesOf(c).getParent().getParent().getParent();   // <build>/classes/java/main
            Path map = build.resolve("resources/main/org/julclang/state/examples/dsl/" + c + ".jscmap.json");
            try {
                return new ObjectMapper().readTree(java.nio.file.Files.readString(map)).path("messages");
            } catch (IOException e) {
                throw new UncheckedIOException(c + ": no message map at " + map, e);
            }
        });
        var strings = M3_STRINGS.computeIfAbsent(contract, c -> org.julclang.state.testkit.RawI8.strings(julc));
        // #253 r6 C216: the purpose handlers' conjuncts from the generated JuLC validator. The program the leg evaluates is
        // examples/dsl's (FourWay loads its classes), so its source is examples/dsl's generated validator, never the Aiken
        // build's holder class of the same name (which has no handlers). Every purpose handler the description lists must
        // be found there (fail closed: an inventory without its purpose's conjuncts would silently admit nothing).
        var conjuncts = M3_CONJUNCTS.computeIfAbsent(contract, c -> {
            Path src = (M4_PROBES.contains(c) ? JULC_M4_PROBE_GENERATED : JULC_GENERATED).resolve(c + "Validator.java");
            try {
                return purposeConjunctsOf(c, java.nio.file.Files.readString(src), description(c, null));
            } catch (IOException e) {
                throw new UncheckedIOException(c + ": no generated validator at " + src, e);
            }
        });
        return org.julclang.state.testkit.RawI8.Inventory.of(description(contract, null), julcContext, messages, strings, conjuncts);
    }

    /**
     * Rule 8's verdict on one raw edit, as {@link #raw} decides it ({@link org.julclang.state.testkit.RawVerdict}, #262
     * C307, C317, C324), as text: null when the two validators agree; {@code "REFUSE-MORE: <position>"} at an exact D12
     * position of the evaluated arm with that position's entry failure; {@code "EARLIER: <case>"} for an I8 exception D12
     * lists (on the arm's inventory {@code inventory}); otherwise the problem.
     */
    static String rawVerdict(String what, RawContexts.Variant v, PlutusData julcContext, org.julclang.state.testkit.RawArm arm,
                             org.julclang.state.testkit.RawI8.Inventory inventory, EvalResult j, EvalResult a) {
        var p = j.isSuccess() && a.isSuccess() ? null : refuseMoreClass(v, julcContext, arm);
        var d = org.julclang.state.testkit.RawVerdict.decide(what, j.isSuccess(), traces(j), a.isSuccess(), traces(a), p, inventory);
        return switch (d.kind()) {
            case AGREE -> null;
            case REFUSE_MORE -> "REFUSE-MORE: " + d.detail();
            case I8_EXCEPTION -> "EARLIER: " + d.detail();
            case PROBLEM -> d.detail();
        };
    }

    /**
     * M4 (F42 on ADR r26): the M4 edit families beside RawContexts' and RawContextsExtra's: RawContextsMaps' (inside the
     * map verifier's {@code MapClaims}: the claims, the read and write proofs and their entries, before and after the match)
     * and the semantic claim edits ({@link AikenMapClaimEdits}, #262 V1001), each applied alike to both contexts by position.
     */
    static List<RawContexts.Variant> rawM4Variants(PlutusData julcContext) {
        var variants = new ArrayList<RawContexts.Variant>(org.julclang.state.testkit.RawContextsMaps.variants(julcContext));
        variants.addAll(AikenMapClaimEdits.variants(julcContext));
        return variants;
    }

    /**
     * #262 V1005: {@code sc} with the continuing state wrong but well typed: the first output at {@code policy}'s script
     * address with an inline constructor datum, its first integer field (top level, then one level down) plus one; null
     * when there is none. Resolved in the context given.
     */
    static PlutusData wrongState(PlutusData sc, byte[] policy) {
        var c = (PlutusData.ConstrData) sc;
        var info = (PlutusData.ConstrData) c.fields().get(0);
        var outs = new ArrayList<>(((PlutusData.ListData) info.fields().get(2)).items());
        for (int i = 0; i < outs.size(); i++) {
            if (!(outs.get(i) instanceof PlutusData.ConstrData o) || o.fields().size() != 4) continue;
            if (!(o.fields().get(0) instanceof PlutusData.ConstrData addr) || !(addr.fields().get(0) instanceof PlutusData.ConstrData cred)
                    || cred.tag() != 1 || !(cred.fields().get(0) instanceof PlutusData.BytesData h) || !Arrays.equals(h.value(), policy)) continue;
            if (!(o.fields().get(2) instanceof PlutusData.ConstrData od) || od.tag() != 2 || !(od.fields().get(0) instanceof PlutusData.ConstrData d)) continue;
            PlutusData bumped = bumpFirstInt(d, 2);
            if (bumped == null) bumped = flipFirst(d, 2, true);    // a Bool, or an enum's variant without fields: 0 <-> 1
            if (bumped == null) bumped = flipFirst(d, 2, false);   // a byte string: its last byte flipped, its length kept
            if (bumped == null) continue;
            var of = new ArrayList<>(o.fields());
            of.set(2, new PlutusData.ConstrData(2, List.of(bumped)));
            outs.set(i, new PlutusData.ConstrData(o.tag(), of));
            var fs = new ArrayList<>(info.fields());
            fs.set(2, new PlutusData.ListData(outs));
            return new PlutusData.ConstrData(c.tag(), List.of(new PlutusData.ConstrData(info.tag(), fs), c.fields().get(1), c.fields().get(2)));
        }
        return null;
    }

    /**
     * {@code d} with its first nullary constructor field 0 or 1 swapped ({@code bool}), or its first non-empty byte string's
     * last byte flipped; null when it has none (top level, then {@code depth - 1} levels down).
     */
    private static PlutusData flipFirst(PlutusData.ConstrData d, int depth, boolean bool) {
        for (int i = 0; i < d.fields().size(); i++) {
            PlutusData f = d.fields().get(i), to = null;
            if (bool && f instanceof PlutusData.ConstrData b && b.fields().isEmpty() && b.tag() <= 1) to = new PlutusData.ConstrData(1 - b.tag(), List.of());
            if (!bool && f instanceof PlutusData.BytesData b && b.value().length > 0) {
                byte[] v = b.value().clone();
                v[v.length - 1] ^= 0x01;
                to = new PlutusData.BytesData(v);
            }
            if (to != null) {
                var fs = new ArrayList<>(d.fields());
                fs.set(i, to);
                return new PlutusData.ConstrData(d.tag(), fs);
            }
        }
        if (depth > 1) {
            for (int i = 0; i < d.fields().size(); i++) {
                if (d.fields().get(i) instanceof PlutusData.ConstrData inner && !inner.fields().isEmpty()) {
                    PlutusData b = flipFirst(inner, depth - 1, bool);
                    if (b != null) {
                        var fs = new ArrayList<>(d.fields());
                        fs.set(i, b);
                        return new PlutusData.ConstrData(d.tag(), fs);
                    }
                }
            }
        }
        return null;
    }

    private static PlutusData bumpFirstInt(PlutusData.ConstrData d, int depth) {
        for (int i = 0; i < d.fields().size(); i++) {
            if (d.fields().get(i) instanceof PlutusData.IntData n) {
                var fs = new ArrayList<>(d.fields());
                fs.set(i, new PlutusData.IntData(n.value().add(java.math.BigInteger.ONE)));
                return new PlutusData.ConstrData(d.tag(), fs);
            }
        }
        if (depth > 1) {
            for (int i = 0; i < d.fields().size(); i++) {
                if (d.fields().get(i) instanceof PlutusData.ConstrData inner) {
                    PlutusData b = bumpFirstInt(inner, depth - 1);
                    if (b != null) {
                        var fs = new ArrayList<>(d.fields());
                        fs.set(i, b);
                        return new PlutusData.ConstrData(d.tag(), fs);
                    }
                }
            }
        }
        return null;
    }

    /**
     * A residue of the JuLC script in the Aiken validator's context: {@code julcHash} as a byte string anywhere in it (a
     * script credential, a policy, a claim's policy, a datum field), or null. A raw edit built from the JuLC context and
     * applied to the Aiken one (an input or output captured, not translated) leaves one.
     */
    static String residue(String what, PlutusData aikenContext, byte[] julcHash) {
        String at = find(aikenContext, julcHash, "");
        return at == null ? null : what + " names the JuLC script's hash at " + at + " in the Aiken validator's context (an untranslated edit)";
    }

    /**
     * The first position (depth first, fields and entries in order, a key before its value) of the byte string {@code h}
     * in {@code root}, or null. Iterative (an explicit stack), so a deep opaque datum (#253's
     * aDeepOpaqueDatum_crossesTheLegWithoutRecursion) cannot overflow the thread's stack; the path is built only on a hit.
     */
    private static String find(PlutusData root, byte[] h, String path) {
        record Frame(PlutusData d, Frame parent, String step) {}
        var stack = new java.util.ArrayDeque<Frame>();
        stack.push(new Frame(root, null, path));
        while (!stack.isEmpty()) {
            Frame f = stack.pop();
            PlutusData d = f.d();
            if (d instanceof PlutusData.BytesData b) {
                if (!Arrays.equals(b.value(), h)) continue;
                var steps = new ArrayList<String>();
                for (Frame x = f; x != null; x = x.parent()) steps.add(x.step());
                java.util.Collections.reverse(steps);
                String at = String.join("", steps);
                return at.isEmpty() ? "the root" : at;
            }
            if (d instanceof PlutusData.ConstrData c) {
                for (int i = c.fields().size() - 1; i >= 0; i--) stack.push(new Frame(c.fields().get(i), f, "/" + i));
            } else if (d instanceof PlutusData.ListData l) {
                for (int i = l.items().size() - 1; i >= 0; i--) stack.push(new Frame(l.items().get(i), f, "/" + i));
            } else if (d instanceof PlutusData.MapData m) {
                for (int i = m.entries().size() - 1; i >= 0; i--) {
                    stack.push(new Frame(m.entries().get(i).value(), f, "/" + i + "v"));
                    stack.push(new Frame(m.entries().get(i).key(), f, "/" + i + "k"));
                }
            }
        }
        return null;
    }


    /**
     * #245 r2 C97, r3 C109, r4 C119/C120: the redeemer a "redeemer values" edit is in, for the nested-list gate, decided by
     * the evaluated arm ({@link org.julclang.state.testkit.RawArm}): {@code approvals} (the Approvals redeemer of one of the
     * arm's governors, withdrawn from, its list naming this call: the evaluated spend's policy, target and action);
     * {@code sends} or {@code deposits out} (the arm's output registry, withdrawn from: its send claims or its deposit claims,
     * matched by the claim's {@code by}, field 1, the own input; for an arm that sends, or makes deposits); {@code deposits
     * in} (its deposit claims matched by the claim's output, field 0, the continuing output's index; for a receiving arm).
     * Else null: a look-alike redeemer of another purpose, another withdrawn script (a decoy), a list no element of which
     * the arm reads.
     */
    static Nested nestedCategory(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm) {
        if (!v.list().equals("redeemer values") || arm == null) return null;
        var m = java.util.regex.Pattern.compile("^redeemer (\\d+) list \\[(\\d*)\\]: (.*)$").matcher(v.name());
        if (!m.matches() || m.group(2).isEmpty()) return null;   // a list at a value's top level only: [0] or [1]
        int list = Integer.parseInt(m.group(2));
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        if (!(info.fields().get(9) instanceof PlutusData.MapData rs) || !(info.fields().get(6) instanceof PlutusData.MapData withdrawals)) return null;
        var entry = rs.entries().get(Integer.parseInt(m.group(1)));
        if (!(entry.key() instanceof PlutusData.ConstrData purpose) || !is(purpose, 2) || purpose.fields().size() != 1) return null;
        PlutusData cred = purpose.fields().get(0);
        if (withdrawals.entries().stream().noneMatch(e -> e.key().equals(cred))) return null;
        if (!(entry.value() instanceof PlutusData.ConstrData c) || !is(c, 0)) return null;
        if (!(sc.fields().get(2) instanceof PlutusData.ConstrData si) || !is(si, 1) || si.fields().isEmpty()) return null;
        PlutusData ownRef = si.fields().get(0);
        PlutusData ownIn = ((PlutusData.ListData) info.fields().get(0)).items().stream()
                .filter(in -> ((PlutusData.ConstrData) in).fields().get(0).equals(ownRef)).findFirst().orElse(null);
        if (ownIn == null) return null;
        int matched = -1;
        String category;
        if (arm.governors().contains(cred) && list == 0 && c.fields().size() == 1 && c.fields().get(0) instanceof PlutusData.ListData l) {
            // Approvals: Constr 0 [[Constr 0 [B policy, B target, I action], ...]]; the element naming this call is the match.
            category = "approvals";
            var out = (PlutusData.ConstrData) ((PlutusData.ConstrData) ownIn).fields().get(1);
            var pay = (PlutusData.ConstrData) ((PlutusData.ConstrData) out.fields().get(0)).fields().get(0);
            if (!is(pay, 1)) return null;
            PlutusData policy = pay.fields().get(0);
            PlutusData target = null;
            for (var p : ((PlutusData.MapData) out.fields().get(1)).entries()) {
                if (p.key().equals(policy) && p.value() instanceof PlutusData.MapData ts && ts.entries().size() == 1) target = ts.entries().get(0).key();
            }
            if (target == null || !(sc.fields().get(1) instanceof PlutusData.ConstrData redeemer)) return null;
            PlutusData action = PlutusData.integer(redeemer.constructorTag());
            for (int k = 0; k < l.items().size() && matched < 0; k++) {
                if (l.items().get(k) instanceof PlutusData.ConstrData a && is(a, 0) && a.fields().size() == 3 && a.fields().get(0).equals(policy)
                        && a.fields().get(1).equals(target) && a.fields().get(2).equals(action)) matched = k;
            }
        } else if (cred.equals(arm.outputVerifier()) && c.fields().size() == 2 && c.fields().get(0) instanceof PlutusData.ListData
                && c.fields().get(1) instanceof PlutusData.ListData && list <= 1) {
            // The arm's output registry's OutputClaims, Constr 0 [sends, deposits].
            var l = (PlutusData.ListData) c.fields().get(list);
            if (list == 0 && arm.sends() || list == 1 && arm.depositsOut()) {
                // Outgoing: the claim made by the own input (its by, field 1).
                category = list == 0 ? "sends" : "deposits out";
                for (int k = 0; k < l.items().size() && matched < 0; k++) {
                    if (l.items().get(k) instanceof PlutusData.ConstrData e && is(e, 0) && e.fields().size() >= 2 && e.fields().get(1).equals(ownRef)) matched = k;
                }
            } else if (list == 1 && arm.receives() && arm.continuing() >= 0) {
                // Incoming (effects.deposits_into): the claim into the continuing output (its output index, field 0).
                category = "deposits in";
                PlutusData at = PlutusData.integer(arm.continuing());
                for (int k = 0; k < l.items().size() && matched < 0; k++) {
                    if (l.items().get(k) instanceof PlutusData.ConstrData e && is(e, 0) && !e.fields().isEmpty() && e.fields().get(0).equals(at)) matched = k;
                }
            } else {
                return null;
            }
        } else {
            return null;
        }
        if (matched < 0) return null;   // no element the arm reads: not its list
        var ins = java.util.regex.Pattern.compile("^malformed element .* at (\\d+)$").matcher(m.group(3));
        return new Nested(category, ins.matches() && Integer.parseInt(ins.group(1)) > matched);
    }

    /**
     * #245 r3 C109: a nested-list edit's coverage: its category, and whether it is a malformed element inserted after the
     * element the evaluated call matches (strictly after it: an insertion at the match's index lands before it).
     */
    record Nested(String category, boolean afterMatch) {}

    /**
     * D12 class 3 (#245 C87's edits; #245 r4 C118, r5 C125): a deposit claim's {@code by} (field 1) replaced inside the arm's
     * output registry, where the arm decodes it: the redeemer of the Rewarding purpose of the registry's credential
     * ({@link org.julclang.state.testkit.RawArm#outputVerifier}), which the transaction withdraws from; its value
     * {@code OutputClaims} ({@code Constr 0 [sends, deposits]}), its deposits (list 1) holding {@code DepositClaim}s
     * ({@code Constr 0 [I output, by, value, memo]}). Only on a receiving arm, and only for a claim whose output (field 0)
     * is the arm's continuing output ({@link org.julclang.state.testkit.RawArm#continuing}, effects.index_with's): the one
     * path that decodes {@code by} as an OutputReference is effects.deposits_into, after keep_at filters the claims by that
     * output. A claim of another output, or an arm that only compares claims as data (its sends, the deposits its input
     * makes), never decodes {@code by}: no position. Or null (an unrelated Rewarding redeemer of that shape, no withdrawal).
     */
    static org.julclang.state.testkit.RawI8.Position depositClaimBy(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm) {
        if (!v.list().equals("redeemer values") || arm == null || arm.word() == null || !arm.readsRegistry() || !arm.receives()
                || arm.continuing() < 0) return null;
        var m = java.util.regex.Pattern.compile("^redeemer (\\d+) list \\[1\\]: element (\\d+) field 1 replaced by .*$").matcher(v.name());
        if (!m.matches()) return null;
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) context).fields().get(0);
        if (!(info.fields().get(9) instanceof PlutusData.MapData rs) || !(info.fields().get(6) instanceof PlutusData.MapData withdrawals)) return null;
        var entry = rs.entries().get(Integer.parseInt(m.group(1)));
        if (!(entry.key() instanceof PlutusData.ConstrData purpose) || !is(purpose, 2) || purpose.fields().size() != 1
                || !purpose.fields().get(0).equals(arm.outputVerifier())
                || withdrawals.entries().stream().noneMatch(e -> e.key().equals(arm.outputVerifier()))) return null;
        if (!(entry.value() instanceof PlutusData.ConstrData oc) || !is(oc, 0) || oc.fields().size() != 2
                || !(oc.fields().get(1) instanceof PlutusData.ListData ds)) return null;
        if (!(ds.items().get(Integer.parseInt(m.group(2))) instanceof PlutusData.ConstrData dc) || dc.fields().size() != 4
                || !(dc.fields().get(1) instanceof PlutusData.ConstrData by) || by.fields().size() != 2
                || !dc.fields().get(0).equals(PlutusData.integer(arm.continuing()))) return null;
        return new org.julclang.state.testkit.RawI8.Position("3", "D12 class 3: a deposit claim with a malformed by", arm.word(), null, 0);
    }

    /**
     * #245 r4 (fail closed): the raw edits whose edited context still names the other build's script (each a skip, never
     * a verdict; the leg's summary requires none).
     */
    static final List<org.julclang.state.testkit.Untranslated.Skip> RAW_UNTRANSLATED = java.util.Collections.synchronizedList(new ArrayList<>());

    /**
     * #253 r5 (the coordinator's ruling): the order-dependent edits, each build's own edit of its own base (the same
     * semantic edit; no translation of each other, so no rule-8 pair and no D12 position). One way, failing closed: JuLC
     * refuses and Aiken accepts is a STOP ({@link #UNPAIRED_ACCEPTS}); any other verdict difference is listed
     * ({@link #UNPAIRED_DIFFER}) until ruled on; equal verdicts are counted, per contract and family ({@link #UNPAIRED}),
     * against the pinned counts.
     */
    static final Map<String, int[]> UNPAIRED = new java.util.concurrent.ConcurrentSkipListMap<>();
    /** #253 ADR r34 F58 with every base (F56): each unpaired edit by its base too ({@link #baseOf}), for the pinned digest. */
    static final Map<String, int[]> UNPAIRED_EDITS = new java.util.concurrent.ConcurrentSkipListMap<>();

    /**
     * A base's name: the full SHA-256 of its exact, stack-safe encoding ({@link org.julclang.state.testkit.DataKey#digest};
     * #253 r6 C213: no truncation, no depth fallback; the run's own build, each build pinned on its own).
     */
    static String baseOf(PlutusData base) {
        return "base " + org.julclang.state.testkit.DataKey.digest(base);
    }

    /**
     * #253 r6 C213: an unpaired edit as the digest pins it: its base, both edited contexts (each by its full digest: a
     * substitution of either build's edit on the same base changes it) and its readable identity.
     */
    static String unpairedEdit(PlutusData julcBase, PlutusData jc, PlutusData ac, String identity) {
        return baseOf(julcBase) + "\tjulc " + org.julclang.state.testkit.DataKey.digest(jc) + "\taiken "
                + org.julclang.state.testkit.DataKey.digest(ac) + "\t" + identity;
    }

    /** The pinned unpaired set of a leg: per identity its count (readable), and the digest of every edit by base. */
    record Pins(Map<String, Integer> table, String digest, int edits) {}

    /** The digest of the unpaired edits by base (named, sorted, one line per edit), and their number. */
    static Map.Entry<String, Integer> unpairedDigest() {
        var lines = new ArrayList<String>();
        UNPAIRED_EDITS.forEach((k, n) -> {
            for (int i = 0; i < n[0]; i++) lines.add(named(k));
        });
        java.util.Collections.sort(lines);
        try {
            var md = java.security.MessageDigest.getInstance("SHA-256");
            for (String l : lines) md.update((l + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return Map.entry(HexFormat.of().formatHex(md.digest()), lines.size());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** #253 ADR r34 F54: the vacuous edits (neither changes its own base; never evaluated or counted), per contract and family. */
    static final Map<String, int[]> VACUOUS = new java.util.concurrent.ConcurrentSkipListMap<>();

    /**
     * #253 ADR r34 F56 (a measurement): per arm, the distinct jointly accepted ledger contexts (exact duplicates folded),
     * and the time rule 8 took on the arm's one base (nanoseconds).
     */
    static final Map<String, Set<org.julclang.state.testkit.DataKey>> BASES = new ConcurrentHashMap<>();
    static final Map<String, long[]> RAW_NANOS = new ConcurrentHashMap<>();

    static void baseCandidate(String arm, PlutusData julcContext) {
        BASES.computeIfAbsent(arm, k -> ConcurrentHashMap.newKeySet()).add(org.julclang.state.testkit.DataKey.of(julcContext));
    }

    /** F56: the bases' line: arms, distinct jointly accepted contexts, the histogram, rule 8's time, and the estimate with every one. */
    static String basesSummary(java.util.function.Predicate<String> arms) {
        long n = 0, distinct = 0, max = 0, nanos = 0, every = 0;
        var hist = new java.util.TreeMap<Long, Integer>();
        for (var e : BASES.entrySet()) {
            if (!arms.test(e.getKey())) continue;
            long d = e.getValue().size();
            n++;
            distinct += d;
            max = Math.max(max, d);
            hist.merge(d, 1, Integer::sum);
            long[] t = RAW_NANOS.get(e.getKey());
            if (t != null) {
                nanos += t[0];
                every += t[0] * d;
            }
        }
        return "rule 8 bases (F56): " + distinct + " distinct jointly accepted ledger contexts of " + n + " arms (at most " + max
                + " on an arm; arms by count " + hist + "); " + RAW_BASES.size() + " taken as bases (every one: RawBases.EVERY_BASE);"
                + " the mutation runs keep " + org.julclang.state.testkit.RawBases.MUTATION_BASES_PER_ARM + " per arm (" + n + ");"
                + " rule 8 took " + nanos / 1_000_000 + " ms";
    }

    /** F56: the leg's rule-8 line: bases, contexts, edits by kind, and refuse-more by class. */
    static String legSummary(String leg) {
        long paired = 0;
        for (int[] t : RAW_TALLY.values()) paired += t[0];
        int unpaired = 0, vacuous = 0;
        for (int[] x : UNPAIRED.values()) unpaired += x[0];
        for (int[] x : VACUOUS.values()) vacuous += x[0];
        long distinct = 0;
        for (var s : BASES.values()) distinct += s.size();
        return "RULE 8 " + leg + ": " + RAW_BASES.size() + " bases (" + distinct + " distinct jointly accepted contexts, " + BASES.size()
                + " arms; the mutation runs " + org.julclang.state.testkit.RawBases.MUTATION_BASES_PER_ARM + " per arm), " + RAW_CLASSIFIED.get()
                + " edits: " + paired + " paired, " + vacuous + " vacuous, " + unpaired + " unpaired, " + RAW_UNTRANSLATED.size()
                + " untranslated, " + offLedgerContexts() + " off-ledger contexts, " + offLedgerLedgerEdits() + " edits of off-ledger bases; refuse-more "
                + RAW_REFUSE_MORE.size() + " by class " + org.julclang.state.testkit.RawBases.byClass(RAW_REFUSE_MORE);
    }

    /**
     * #262 r9 (after #253 r8's merge): the classified edits that are no rule-8 edits since per-context off-ledger (F61), so the
     * RULE 8 line's edits are the sum of its parts: the evaluated off-ledger contexts (an edit that brings a reason, on either
     * kind of base), and the edits of an off-ledger base that remove its reason (judged as ledger contexts, never tallied).
     */
    static int offLedgerContexts() {
        return OFF_LEDGER_CONTEXTS.evaluated().values().stream().mapToInt(Integer::intValue).sum();
    }

    static int offLedgerLedgerEdits() {
        return OFF_LEDGER_LEDGER_EDITS.values().stream().mapToInt(Integer::intValue).sum();
    }

    /**
     * #262 r9 (after #253 r8's merge, F61, F63): a leg's off-ledger context gate, as the M3 leg's: prints the summary line the
     * checker requires (its counts equal to the RULE 8 line's off-ledger terms and to the printed pin rows), the pin rows, the
     * negative-quantity count; returns the problems against aiken-offledger-edits.tsv and aiken-negative-quantities.tsv. The
     * line and the gate are one call, so a leg that drops the gate drops the line, and the checker fails.
     */
    static List<String> offLedgerContextGate(String leg, String tag, java.util.function.Consumer<String> print) {
        print.accept(tag + " off-ledger contexts: " + offLedgerContexts() + " evaluated edits over " + OFF_LEDGER_CONTEXTS.evaluated().size()
                + " arms, " + OFF_LEDGER_CONTEXTS.size() + " pinned occurrences; " + offLedgerLedgerEdits()
                + " edits of an off-ledger base judged as ledger contexts");
        offLedgerEditRows(leg).forEach(r -> print.accept(tag + "   OFF-LEDGER CONTEXT PIN\t" + r));
        var problems = new ArrayList<>(offLedgerEditProblems(leg));
        print.accept(tag + " negative-quantity contexts: " + NEGATIVE_QUANTITY.get(leg).size() + " (no base; F63)");
        if (leg.equals("m4")) NEGATIVE_QUANTITY.get(leg).stream().map(k -> NEGATIVE_QUANTITY_WHERE.getOrDefault(k, "?")).sorted()
                .forEach(w -> print.accept(tag + "   NEGATIVE-QUANTITY CONTEXT\t" + w));
        String nq = negativeQuantityProblem(leg);
        if (nq != null) problems.add(nq);
        return problems;
    }

    /** #262 r9: the evaluated off-ledger contexts per reason, digests and numbers normalised (printed by the M4 leg). */
    static final Map<String, int[]> OFF_LEDGER_WHY = new java.util.concurrent.ConcurrentSkipListMap<>();

    /** #253 r5: the value families' edits per contract, {paired, order-dependent} (the (b) rewrite's per-family counts). */
    static final Map<String, int[]> VALUE_FAMILIES = new java.util.concurrent.ConcurrentSkipListMap<>();

    /**
     * #262 r4, r5 C349 (the write-of-nothing guard's condition, AikenMapClaimEdits): the map writes as an inventory of the
     * evaluated bases, independent of the edits. Per arm, every write of every MapClaims redeemer of each accepted,
     * ledger-shaped base the arm's edits run on ({@link #mapWriteBase}: base and "redeemer r's claims[i] write j"); of those
     * the writes that change their entry (before differs from after: the guard's own condition); the writes with an
     * evaluated semantic write edit ({@code seen}), and those with an evaluated "a write of nothing" ({@code nothing}).
     * {@link #mapWriteProblems} requires every write seen and every changing write, and only those, to carry the family.
     */
    record MapWrites(Set<String> writes, Set<String> changing, Set<String> seen, Set<String> nothing) {
        static MapWrites of() {
            return new MapWrites(ConcurrentHashMap.newKeySet(), ConcurrentHashMap.newKeySet(), ConcurrentHashMap.newKeySet(),
                    ConcurrentHashMap.newKeySet());
        }
    }

    static final Map<String, MapWrites> MAP_WRITES = new java.util.concurrent.ConcurrentSkipListMap<>();

    static final java.util.regex.Pattern MAP_WRITE = java.util.regex.Pattern.compile("^(redeemer \\d+'s claims\\[\\d+\\] write \\d+)(?:\\b.*)$");
    static final String WRITE_OF_NOTHING = "'s after = its before (a write of nothing)";

    /** The inventory of {@code base} (its key {@code key}) on {@code arm}: its writes and changing writes, from the base alone. */
    static void mapWriteBase(Map<String, MapWrites> into, String arm, String key, PlutusData base) {
        var w = into.computeIfAbsent(arm, k -> MapWrites.of());
        AikenMapClaimEdits.writes(base, false).forEach(x -> w.writes().add(key + "\t" + x));
        AikenMapClaimEdits.writes(base, true).forEach(x -> w.changing().add(key + "\t" + x));
    }

    /** An evaluated (ledger-shaped, paired) semantic edit {@code name} of {@code base} on {@code arm}. */
    static void mapWriteEdit(Map<String, MapWrites> into, String arm, String key, String name) {
        var m = MAP_WRITE.matcher(name);
        if (!m.matches()) return;
        var w = into.computeIfAbsent(arm, k -> MapWrites.of());
        w.seen().add(key + "\t" + m.group(1));
        if (name.equals(m.group(1) + WRITE_OF_NOTHING)) w.nothing().add(key + "\t" + m.group(1));
    }

    /** The lines of {@link #MAP_WRITES}: per arm, its bases with a map write, its writes, changing writes and carried families. */
    static List<String> mapWriteLines() {
        var out = new ArrayList<String>();
        MAP_WRITES.forEach((arm, w) -> {
            if (w.writes().isEmpty() && w.seen().isEmpty()) return;
            long bases = w.writes().stream().map(x -> x.substring(0, x.indexOf('\t'))).distinct().count();
            long carrying = w.nothing().stream().map(x -> x.substring(0, x.indexOf('\t'))).distinct().count();
            out.add(arm + ": " + bases + " bases with a map write, " + carrying + " carry \"a write of nothing\" (writes " + w.writes().size()
                    + ", changing " + w.changing().size() + ", with a write of nothing " + w.nothing().size() + ", with a semantic write edit "
                    + w.seen().size() + ")");
        });
        return out;
    }

    static List<String> mapWriteProblems() {
        return mapWriteProblems(MAP_WRITES);
    }

    /**
     * #262 r5 C349: per arm, every write of the inventory has an evaluated semantic write edit, every changing write an
     * evaluated "a write of nothing", and no edit names a write the inventory lacks or a no-op write's write of nothing.
     */
    static List<String> mapWriteProblems(Map<String, MapWrites> writes) {
        var out = new ArrayList<String>();
        writes.forEach((arm, w) -> {
            report(out, arm, "a write with no evaluated semantic write edit", minus(w.writes(), w.seen()));
            report(out, arm, "a changing write without an evaluated \"a write of nothing\"", minus(w.changing(), w.nothing()));
            report(out, arm, "a semantic write edit of a write the base does not have", minus(w.seen(), w.writes()));
            report(out, arm, "\"a write of nothing\" on a write that writes nothing (the guard)", minus(w.nothing(), w.changing()));
        });
        return out;
    }

    private static java.util.SortedSet<String> minus(Set<String> a, Set<String> b) {
        var out = new java.util.TreeSet<>(a);
        out.removeAll(b);
        return out;
    }

    private static void report(List<String> out, String arm, String what, java.util.SortedSet<String> xs) {
        if (!xs.isEmpty()) out.add(arm + ": " + xs.size() + " × " + what + " (first: " + xs.first().replace('\t', ' ') + ")");
    }

    /** #253 r5 ruling B: the spent-input-only retag's verdicts, unmutated runs only (arm and both verdicts, counted). */
    static final Map<String, int[]> SPENT_ONLY = new java.util.concurrent.ConcurrentSkipListMap<>();
    /** #253 r5: per contract, the inner-constructor edits the retired every-equal family made alike, and those it retagged more in. */
    static final Map<String, int[]> RETIRED = new java.util.concurrent.ConcurrentSkipListMap<>();
    static final List<String> UNPAIRED_ACCEPTS = java.util.Collections.synchronizedList(new ArrayList<>());
    static final List<String> UNPAIRED_DIFFER = java.util.Collections.synchronizedList(new ArrayList<>());

    /** The family of a raw edit, for the unpaired pins: its list and name, each policy's short hash as {@code <policy>}. */
    static String unpairedFamily(RawContexts.Variant v) {
        return v.list() + ": " + v.name().replaceAll("[0-9a-f]{8}…", "<policy>");
    }

    /**
     * #262 r4 C328 (Codex; the coordinator's ruling): a regression's forcing of the unpaired path, {aiken, julc}: every
     * edit the classification pairs becomes order-dependent and is judged on these results (never recorded in the
     * aggregate counts or pins). Null otherwise.
     */
    static final ThreadLocal<EvalResult[]> UNPAIRED_FORCED = new ThreadLocal<>();

    /**
     * #262 r10 V713 (Fable): a regression's forcing of the off-ledger contexts' results, {aiken, julc}: every evaluated
     * off-ledger context is judged on these (never recorded in the aggregate counts or pins). Null otherwise.
     */
    static final ThreadLocal<EvalResult[]> OFF_LEDGER_FORCED = new ThreadLocal<>();

    /**
     * An unpaired edit's verdicts and traces judged (#253 r5; ADR r34 F58): its problem, or null. Aiken accepting where
     * JuLC refuses is a STOP; a refusal by Aiken alone, an acceptance by both with other complete traces, or refusals by
     * both with other complete traces are differences until ruled on. #262 r4 C328: every one is a rule-8 problem where
     * it is found ({@link #rawProblem}: the plan's own gate, or the leg's), beside the aggregate lists.
     */
    static String unpairedJudged(String what, EvalResult a, EvalResult j) {
        if (a.isSuccess() && !j.isSuccess()) {
            return "STOP: " + what + ": the Aiken validator ACCEPTS its own edit where the JuLC validator refuses its own (unpaired;"
                    + " JuLC traces " + j.traces() + ")";
        } else if (a.isSuccess() != j.isSuccess()) {
            return what + ": the Aiken validator refuses its own edit where the JuLC validator accepts its own (unpaired;"
                    + " Aiken traces " + a.traces() + ")";
        } else if (a.isSuccess()) {
            // #253 ADR r34 F58: D12's by-key entry promises equal verdicts and traces: an acceptance by both with other traces.
            return acceptedTraces(what + " (unpaired)", a.traces(), j.traces());
        } else if (!org.julclang.state.testkit.RawI8.same(a.traces(), j.traces())) {
            return what + ": both refuse their own edits, naming different checks (unpaired; Aiken " + a.traces() + ", JuLC "
                    + j.traces() + ")";
        }
        return null;
    }

    private static String unpaired(String contract, String arm, RawContexts.Variant v, Program julc, PlutusData julcBase, PlutusData jc,
                                   Program aiken, PlutusData ac, org.julclang.state.testkit.RawTranslation.Renaming r) {
        EvalResult[] forced = UNPAIRED_FORCED.get();
        EvalResult j = forced != null ? forced[1] : ValidatorTest.evaluate(julc, jc), a = forced != null ? forced[0] : ValidatorTest.evaluate(aiken, ac);
        String what = arm + " [" + v.list() + ": " + v.name() + "]";
        String problem = unpairedJudged(what, a, j);
        // #262 r4 C328: returned where it is found, as a paired edit's problem is (a five-way plan's gate included).
        if (problem != null) rawProblem(problem);
        if (forced != null) return problem;   // a regression's: no count, no pin
        if (problem != null) {
            if (problem.startsWith("STOP: ")) UNPAIRED_ACCEPTS.add(problem.substring("STOP: ".length()));
            else UNPAIRED_DIFFER.add(problem);
        }
        String identity = unpairedIdentity(contract, arm, v, julcBase, jc, r);
        int[] n = UNPAIRED.computeIfAbsent(identity, k -> new int[1]);
        synchronized (n) {
            n[0]++;
        }
        int[] e = UNPAIRED_EDITS.computeIfAbsent(unpairedEdit(julcBase, jc, ac, identity), k -> new int[1]);
        synchronized (e) {
            e[0]++;
        }
        return problem;
    }

    /**
     * #253 ADR r34 F58: an unpaired edit's identity: contract, arm (its purpose and constructor), family and the places the
     * JuLC edit changes in its base ({@link org.julclang.state.testkit.RawTranslation#changes}, map entries by key, the
     * renamed hashes written {@code <own>} and {@code <renamed n>}, so that the identity holds across builds).
     */
    static String unpairedIdentity(String contract, String arm, RawContexts.Variant v, PlutusData julcBase, PlutusData jc,
                                   org.julclang.state.testkit.RawTranslation.Renaming r) {
        String path = String.join(", ", org.julclang.state.testkit.RawTranslation.changes(julcBase, jc, r, true).paths());
        int i = 0;
        for (byte[] t : r.pairs().values()) {
            path = path.replace(java.util.HexFormat.of().formatHex(t), i == 0 ? "<own>" : "<renamed " + i + ">");
            i++;
        }
        String a = arm.startsWith(contract + " ") ? arm.substring(contract.length() + 1) : arm;
        return contract + "\t" + a + "\t" + unpairedFamily(v) + "\t" + path;
    }

    /**
     * An unpaired identity with the other contracts' scripts the run attached (a migration's successor: each build's own
     * hash) by name; applied when the set is compared or printed, once every script of the run is known.
     */
    static String named(String identity) {
        String out = identity;
        for (var e : SCRIPT_NAMES.entrySet()) out = out.replace(e.getKey(), "<script " + e.getValue() + ">");
        return out;
    }

    /**
     * The pins' leg of this run: {@code leg}, or {@code leg-traced} in a traced run. An order-dependent edit depends on where
     * the hashes sort, and a traced build's scripts have other hashes: each build finds its own set (#253 ADR r34 F58).
     */
    static String unpairedLeg(String leg) {
        return (leg.equals("m3") ? M3_TRACES : TRACES) ? leg + "-traced" : leg;
    }

    /**
     * The pinned order-dependent edits of a leg ({@code m1m2} or {@code m3}), by identity ({@link #unpairedIdentity}: one
     * line per edit, a repeated line an edit evaluated as often). The pins never make an edit unpaired: classify does (the
     * predicate); the set it finds must be the pinned set, edit for edit (#253 ADR r34 F58).
     */
    static Pins unpairedPins(String leg) {
        var out = new java.util.TreeMap<String, Integer>();
        String digest = null;
        int edits = 0;
        try (var in = AikenLeg.class.getResourceAsStream("/aiken-unpaired.tsv")) {
            if (in == null) throw new IllegalStateException("aiken-unpaired.tsv is missing from the test resources");
            for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] f = line.split("\t");
                if (f.length == 4 && f[1].equals("#edits")) {
                    if (f[0].equals(leg)) {
                        digest = f[2];
                        edits = Integer.parseInt(f[3]);
                    }
                    continue;
                }
                if (f.length != 6) throw new IllegalStateException("aiken-unpaired.tsv: not leg, contract, arm, family, places, count: " + line);
                if (f[0].equals(leg)) out.merge(f[1] + "\t" + f[2] + "\t" + f[3] + "\t" + f[4], Integer.parseInt(f[5]), Integer::sum);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return new Pins(out, digest, edits);
    }

    /**
     * The unpaired set's problems for a leg: an Aiken-alone acceptance (STOP), another verdict difference, or counts that
     * differ from the pins (so the set can neither shrink nor grow silently). Printed on its own line by the summaries.
     */
    static List<String> unpairedProblems(String leg) {
        return unpairedProblems(leg, unpairedPins(leg));
    }

    /** The pins' lines of this run (to pin a set the predicate found): per identity its count, then the digest line. */
    static List<String> unpairedPinLines(String leg) {
        var out = new ArrayList<String>();
        var seen = new java.util.TreeMap<String, Integer>();
        UNPAIRED.forEach((k, n) -> seen.merge(named(k), n[0], Integer::sum));
        seen.forEach((k, n) -> out.add(leg + "\t" + k + "\t" + n));
        var d = unpairedDigest();
        if (d.getValue() > 0) out.add(leg + "\t#edits\t" + d.getKey() + "\t" + d.getValue());
        return out;
    }

    static List<String> unpairedProblems(String leg, Pins pinned) {
        var problems = new ArrayList<String>();
        UNPAIRED_ACCEPTS.forEach(x -> problems.add("STOP: " + x));
        UNPAIRED_DIFFER.forEach(problems::add);
        var seen = new java.util.TreeMap<String, Integer>();
        UNPAIRED.forEach((k, n) -> seen.merge(named(k), n[0], Integer::sum));
        var pins = pinned.table();
        // Every edit by base: the digest (an edit leaving one base while the same one enters another changes it); the
        // list is written beside the build for a diff.
        var digest = unpairedDigest();
        if (!UNPAIRED_EDITS.isEmpty() || pinned.digest() != null) {
            try {
                var lines = new ArrayList<String>();
                UNPAIRED_EDITS.forEach((k, n) -> {
                    for (int i = 0; i < n[0]; i++) lines.add(named(k));
                });
                java.util.Collections.sort(lines);
                var out = java.nio.file.Path.of("build", "aiken-unpaired-" + leg + ".tsv");
                java.nio.file.Files.createDirectories(out.getParent());
                java.nio.file.Files.write(out, lines);
            } catch (IOException | RuntimeException e) {
                problems.add("unpaired " + leg + ": the edits by base could not be written (" + e + ")");
            }
        }
        boolean none = UNPAIRED_EDITS.isEmpty() && pinned.digest() == null;
        if (!none && (!digest.getKey().equals(pinned.digest()) || digest.getValue() != pinned.edits())) {
            problems.add("unpaired " + leg + ": the edits by base differ from the pinned set (digest " + digest.getKey() + " of " + digest.getValue()
                    + " edits, pinned " + pinned.digest() + " of " + pinned.edits() + "; build/aiken-unpaired-" + leg + ".tsv lists them)");
        }
        if (!seen.equals(pins)) {
            var keys = new java.util.TreeSet<String>(seen.keySet());
            keys.addAll(pins.keySet());
            for (String k : keys) {
                if (!java.util.Objects.equals(seen.get(k), pins.get(k))) {
                    problems.add("unpaired " + leg + " " + k.replace("\t", " | ") + ": " + seen.get(k) + " evaluated, " + pins.get(k) + " pinned");
                }
            }
        }
        return problems;
    }

    /** The unpaired set's one-line summary. */
    static String unpairedSummary() {
        int total = 0;
        for (int[] n : UNPAIRED.values()) total += n[0];
        int vacuous = 0;
        for (int[] n : VACUOUS.values()) vacuous += n[0];
        return "unpaired (order-dependent, never rule-8 pairs): " + total + " edits, " + UNPAIRED.size() + " distinct (pinned by identity), "
                + "vacuous (no edit on either side, never evaluated or counted): " + vacuous + "; "
                + UNPAIRED_ACCEPTS.size() + " accepted by Aiken alone, " + UNPAIRED_DIFFER.size() + " other verdict differences";
    }

    /**
     * #253 r5, r6 V642: what the leg's translation renamed besides the script's hash (RawTranslation.learn), per arm and the
     * places the renamed values hold in the JuLC base (paths, the hash's own places left out), counted in bases. Pinned per
     * leg in aiken-learned.tsv ({@link #learnedProblems}): a learned value at a new arm or place fails until reviewed.
     */
    static final Map<String, int[]> LEARNED = new java.util.concurrent.ConcurrentSkipListMap<>();

    static void learned(String contract, String arm, PlutusData julcBase, org.julclang.state.testkit.RawTranslation.Renaming renaming, byte[] hash) {
        String h = java.util.HexFormat.of().formatHex(hash);
        var places = new java.util.TreeSet<String>();
        var work = new java.util.ArrayDeque<Object[]>();   // {node, path}
        work.push(new Object[]{julcBase, ""});
        while (!work.isEmpty()) {
            Object[] top = work.pop();
            String path = (String) top[1];
            switch ((PlutusData) top[0]) {
                case PlutusData.BytesData b -> {
                    String x = java.util.HexFormat.of().formatHex(b.value());
                    if (!x.equals(h) && renaming.pairs().containsKey(x)) places.add(path.isEmpty() ? "/" : path);
                }
                case PlutusData.ConstrData c -> { for (int i = 0; i < c.fields().size(); i++) work.push(new Object[]{c.fields().get(i), path + "/f" + i}); }
                case PlutusData.ListData l -> { for (int i = 0; i < l.items().size(); i++) work.push(new Object[]{l.items().get(i), path + "/i" + i}); }
                case PlutusData.MapData m -> {
                    for (int i = 0; i < m.entries().size(); i++) {
                        work.push(new Object[]{m.entries().get(i).key(), path + "/k" + i});
                        work.push(new Object[]{m.entries().get(i).value(), path + "/v" + i});
                    }
                }
                default -> { }
            }
        }
        String key = contract + " " + arm.substring(arm.indexOf(' ') + 1) + "\t" + (renaming.pairs().size() - 1) + "\t" + String.join(" ", places);
        int[] n = LEARNED.computeIfAbsent(key, k -> new int[1]);
        synchronized (n) {
            n[0]++;
        }
    }

    /** #253 r6 V642: this run's learned renamings as pin lines (leg, arm, values renamed, places, bases). */
    static List<String> learnedPinLines(String leg) {
        var out = new ArrayList<String>();
        LEARNED.forEach((k, n) -> out.add(leg + "\t" + k + "\t" + n[0]));
        return out;
    }

    /** #253 r6 V642: the learned renamings must be aiken-learned.tsv's for {@code leg}, exactly (a new or missing one fails). */
    static List<String> learnedProblems(String leg) {
        var pinned = new java.util.TreeMap<String, Integer>();
        try (var in = AikenLeg.class.getResourceAsStream("/aiken-learned.tsv")) {
            if (in == null) throw new IllegalStateException("aiken-learned.tsv is missing from the test resources");
            for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] f = line.split("\t", -1);
                if (f.length != 5) throw new IllegalStateException("aiken-learned.tsv: not leg, arm, values, places, bases: " + line);
                if (f[0].equals(leg)) pinned.put(f[1] + "\t" + f[2] + "\t" + f[3], Integer.parseInt(f[4]));
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        var seen = new java.util.TreeMap<String, Integer>();
        LEARNED.forEach((k, n) -> seen.put(k, n[0]));
        var problems = new ArrayList<String>();
        var keys = new java.util.TreeSet<>(seen.keySet());
        keys.addAll(pinned.keySet());
        for (String k : keys) {
            if (!java.util.Objects.equals(seen.get(k), pinned.get(k))) {
                problems.add("learned renaming " + leg + " " + k.replace("\t", " | ") + ": " + seen.get(k) + " bases, " + pinned.get(k) + " pinned (V642: review a new one)");
            }
        }
        return problems;
    }

    /**
     * #245 r4 (fail closed): refuses {@code context} (IllegalArgumentException, "untranslated") when a byte string equal to
     * {@code other} (the other build's script hash, which is its policy too) remains anywhere in it. Iterative.
     */
    static void residual(PlutusData context, byte[] other, String what) {
        var stack = new java.util.ArrayDeque<PlutusData>();
        stack.push(context);
        while (!stack.isEmpty()) {
            PlutusData d = stack.pop();
            if (d instanceof PlutusData.BytesData b && Arrays.equals(b.value(), other)) {
                throw new IllegalArgumentException("untranslated: " + what + " still names the other build's script "
                        + HexFormat.of().formatHex(other));
            }
            for (PlutusData c : children(d)) stack.push(c);
        }
    }

    /** {@link #residual} for a confirmation's context: a leak breaks the run (IllegalStateException). */
    static PlutusData residualOrFail(PlutusData context, byte[] other) {
        try {
            residual(context, other, "a confirmation's edited context");
        } catch (IllegalArgumentException leak) {
            throw new IllegalStateException(leak.getMessage(), leak);
        }
        return context;
    }

    /**
     * The role of the input or reference input a datum edit is in (reported with a refuse-more problem, so its position can be
     * matched against D12's classes): the spent input or not, at this script's address or not, the own-policy tokens it
     * holds by kind (instance: 32 bytes; object 0x4F, intent 0x49, keyed 0x4B: 29 bytes), and the arm's call (its
     * description policies).
     */
    static String inputRole(RawContexts.Variant v, PlutusData context, byte[] policy, org.julclang.state.testkit.RawArm arm) {
        var m = java.util.regex.Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum .*$").matcher(v.name());
        if (!m.matches()) return "";
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var in = (PlutusData.ConstrData) ((PlutusData.ListData) info.fields().get(m.group(1).equals("inputs") ? 0 : 1)).items().get(Integer.parseInt(m.group(2)));
        var out = (PlutusData.ConstrData) in.fields().get(1);
        var si = (PlutusData.ConstrData) sc.fields().get(2);
        boolean spent = si.constructorTag().equals(java.math.BigInteger.ONE) && si.fields().get(0).equals(in.fields().get(0));
        String addr = "elsewhere";
        if (out.fields().get(0) instanceof PlutusData.ConstrData a && a.fields().get(0) instanceof PlutusData.ConstrData pc
                && pc.constructorTag().equals(java.math.BigInteger.ONE) && pc.fields().get(0) instanceof PlutusData.BytesData h) {
            addr = Arrays.equals(h.value(), policy) ? "this script" : "script " + HexFormat.of().formatHex(h.value()).substring(0, 8);
        }
        var kinds = new java.util.TreeSet<String>();
        if (out.fields().get(1) instanceof PlutusData.MapData val) {
            for (var p : val.entries()) {
                if (!(p.key() instanceof PlutusData.BytesData k) || !(p.value() instanceof PlutusData.MapData ts)) continue;
                String who = Arrays.equals(k.value(), policy) ? "own" : "policy " + HexFormat.of().formatHex(k.value()).substring(0, Math.min(8, 2 * k.value().length));
                for (var t : ts.entries()) {
                    if (!(t.key() instanceof PlutusData.BytesData n)) continue;
                    byte[] b = n.value();
                    String kind = b.length == 32 ? "instance" : b.length == 29 && b[0] == 0x4F ? "object" : b.length == 29 && b[0] == 0x49 ? "intent"
                            : b.length == 29 && b[0] == 0x4B ? "keyed" : b.length + "-byte";
                    kinds.add(who + " " + kind);
                }
            }
        }
        return " [role: " + (spent ? "the spent input" : "not the spent input") + ", at " + addr + ", holding " + kinds + ", arm reads "
                + (arm == null ? "?" : arm.reads()) + "]";
    }

    /** #245 r4 C120: the nested-list edits by arm and category ({@code <arm>\t<category>}): {edits, after the match}. */
    static final Map<String, int[]> RAW_NESTED_ARMS = new ConcurrentHashMap<>();

    private static final Map<String, com.fasterxml.jackson.databind.JsonNode> DESCRIPTIONS = new ConcurrentHashMap<>();

    /**
     * #245 r4 C118-C120: the evaluated arm of {@code julcContext} ({@link org.julclang.state.testkit.RawArm}): from the
     * contract's description, its params as data and {@code f}'s output registry.
     */
    static org.julclang.state.testkit.RawArm rawArm(FourWay f, String contract, Object params, PlutusData julcContext) {
        PlutusData p = params == null ? null : params instanceof PlutusData pd ? pd : StateHarness.data(params);
        return rawArm(contract, p, julcContext, f.harness.outputVerifierHash(), f.aikenDescription);
    }

    /**
     * The same from the params as data and the output verifier's hash (M3's observer, #253), the description read from the
     * contract's build, or {@code generated} (a generated program's, #245 r4) when not null.
     */
    static org.julclang.state.testkit.RawArm rawArm(String contract, PlutusData p, PlutusData julcContext, byte[] outputVerifier) {
        return rawArm(contract, p, julcContext, outputVerifier, null);
    }

    static org.julclang.state.testkit.RawArm rawArm(String contract, PlutusData p, PlutusData julcContext, byte[] outputVerifier, String generated) {
        return org.julclang.state.testkit.RawArm.of(description(contract, generated), p, julcContext, outputVerifier);
    }

    /** The contract's description: a generated program's own ({@link FourWay#aikenDescription}), else its built file's. */
    private static com.fasterxml.jackson.databind.JsonNode description(FourWay f, String contract) {
        return description(contract, f.aikenDescription);
    }

    /** The same, {@code generated} a generated program's description (null: the contract's built file). */
    static com.fasterxml.jackson.databind.JsonNode description(String contract, String generated) {
        return DESCRIPTIONS.computeIfAbsent(generated != null ? "generated:" + generated : contract, c -> {
            try {
                return new ObjectMapper().readTree(generated != null ? generated : java.nio.file.Files.readString(descriptionFile(c)));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private static List<String> raw(String contract, String arm, Script aiken, Script built, Program julc, PlutusData julcContext,
                                    byte[] julcPolicy, Mutant mutant, ContractSpec<?> spec, Object params, OwnRefs refs,
                                    org.julclang.state.testkit.RawArm armFacts, org.julclang.state.testkit.RawI8.Inventory inventory,
                                    org.julclang.state.testkit.LedgerShape.Mintable kinds, String offLedger,
                                    com.fasterxml.jackson.databind.JsonNode description) {
        // #262 C318: the claim-aware translation (forBuild renames the map verifier's claims too), as the observer's.
        return raw(contract, arm, aiken, built, julc, julcContext, julcPolicy, mutant, spec, params, p -> forBuild(julcContext, julcPolicy, p, refs),
                armFacts, inventory, false, kinds, offLedger, description);
    }

    /**
     * Rule 8 on one arm, the base context translated to a script's hash by {@code translate} (M1/M2: {@link #forBuild} with
     * the evaluation's own-script references; M3, #253, and M4: {@link #forOther} with the contract's params and
     * authorizations), classified on the evaluated arm {@code armFacts} (#245 r4 C118-C120) and its check inventory (#245 r5
     * C123). {@code extra}: RawContextsExtra's families too (M3, M4); an M4 contract's arm gets RawContextsMaps' and the
     * claim edits as well ({@link #rawM4Variants}). {@code kinds}: what the contract's policy mints ({@link #kinds}; ruling
     * A, its fungible kind, and #245 r8 C237, a 0x4B name reserved only where it has a keyed type: the refuse-more positions
     * and the I8 exceptions alike). Every verdict is {@link org.julclang.state.testkit.RawVerdict}'s on the edit's position
     * ({@link #refuseMoreClass}), the one decision every rule 8 gate shares (#262 C324). Returns the problems found on the
     * arm and its untranslated edits (also in {@link #RAW_PROBLEMS} or the plan's record, and {@link #RAW_UNTRANSLATED} or
     * the capture), so that a generated program's suite fails on them too (#262 C318).
     * <p>#245 r7: {@code offLedger} non-null names why the base is one the ledger could not hold
     * ({@link org.julclang.state.testkit.LedgerShape#offLedger}): its edits are compared on verdicts only.
     */
    private static List<String> raw(String contract, String arm, Script aiken, Script built, Program julc, PlutusData julcContext,
                                    byte[] julcPolicy, Mutant mutant, ContractSpec<?> spec, Object params,
                                    java.util.function.Function<byte[], PlutusData> translate, org.julclang.state.testkit.RawArm armFacts,
                                    org.julclang.state.testkit.RawI8.Inventory inventory, boolean extra, org.julclang.state.testkit.LedgerShape.Mintable kinds,
                                    String offLedger, com.fasterxml.jackson.databind.JsonNode description) {
        var found = new ArrayList<String>();
        java.util.function.Consumer<String> problem = x -> {
            rawProblem(x);
            found.add(x);
        };
        PlutusData aikenContext = translate.apply(aiken.policy());
        if (mutant == null && offLedger == null && ((PlutusData.ConstrData) julcContext).fields().get(2) instanceof PlutusData.ConstrData si0
                && si0.constructorTag().signum() == 0) {
            MINT_PROBES.putIfAbsent(arm, new org.julclang.state.testkit.MintProof.Probe(julc, aiken.program(), julcContext, aikenContext, julcPolicy, aiken.policy()));
        }
        PlutusData builtContext = aiken == built ? aikenContext : translate.apply(built.policy());
        var rename = RawContexts.renaming(julcPolicy, aiken.policy());
        var renameBuilt = RawContexts.renaming(julcPolicy, built.policy());
        var variants = new ArrayList<>(RawContexts.variants(julcContext));
        // #253 r5 C197: over M3 (extra), RawContextsExtra's families too: the script info's, the redeemer keys', each
        // certificate's, voter's, voter action id's and proposal's field more (Steward's vote reads each action id).
        if (extra) variants.addAll(org.julclang.state.testkit.RawContextsExtra.variants(julcContext));
        // M4 (F42 on ADR r26): RawContextsMaps' (inside the map verifier's MapClaims) and the semantic claim edits (#262 V1001).
        if (extra && M4.contains(contract)) variants.addAll(rawM4Variants(julcContext));
        var contextKey = org.julclang.state.testkit.DataKey.of(julcContext);   // once: the context every edit of the arm edits
        if (mutant == null) {
            // #262 C318: the unchanged control first: both validators accept the arm's context as translated (the arm was
            // chosen because both accepted it); a translation that loses something makes every edit a refusal by Aiken for
            // that reason, never the edit's, so it fails here.
            EvalResult jc0 = ValidatorTest.evaluate(julc, julcContext), ac0 = ValidatorTest.evaluate(aiken.program(), aikenContext);
            if (!jc0.isSuccess() || !ac0.isSuccess()) {
                problem.accept(arm + ": the unchanged control is not accepted by both (JuLC " + (jc0.isSuccess() ? "accepts" : "refuses " + traces(jc0))
                        + ", Aiken " + (ac0.isSuccess() ? "accepts" : "refuses " + traces(ac0)) + ")");
                return found;
            }
        }
        // #262 r5 C349: the base's map writes, from the base alone (an unmutated, ledger-shaped M4 base whose edits run here).
        String mapBase = mutant == null && offLedger == null && extra && M4.contains(contract)
                ? org.julclang.state.testkit.DataKey.digest(julcContext) : null;
        if (mapBase != null) mapWriteBase(MAP_WRITES, arm, mapBase, julcContext);
        // #253 r5: the base pair as a structural translation (RawTranslation), once per arm; when not, every edit is untranslated.
        // The renaming is the leg's own on the base pair (RawTranslation.learn: the hash, and what the translation renamed
        // besides it, such as a governor's approval targets); every edit must be translated by it.
        var renaming = org.julclang.state.testkit.RawTranslation.learn(julcContext, aikenContext, julcPolicy, aiken.policy());
        var renamingBuilt = aiken == built ? renaming : org.julclang.state.testkit.RawTranslation.learn(julcContext, builtContext, julcPolicy, built.policy());
        if (renaming.pairs().size() > 1 && mutant == null) learned(contract, arm, julcContext, renaming, julcPolicy);
        String baseStructural = org.julclang.state.testkit.RawTranslation.checkBase(julcContext, aikenContext, renaming);
        if (baseStructural == null && aiken != built) {
            baseStructural = org.julclang.state.testkit.RawTranslation.checkBase(julcContext, builtContext, renamingBuilt);
        }
        // The coordinator's correction on #262 r1: the translated base names no JuLC hash (so that a residue in an edit is the edit's).
        if (baseStructural == null) baseStructural = residue("the translated base context", aikenContext, julcPolicy);
        // #262 V1007 (a measurement since #253 r5's structural pairing): whether the translation is the hash renamed and nothing else.
        boolean pure = org.julclang.state.testkit.RawTranslation.same(renamedEverywhere(julcContext, julcPolicy, aiken.policy()), aikenContext);
        if (mutant == null && extra && M4.contains(contract)) crossed(contract, arm, aiken, julc, julcContext, aikenContext, julcPolicy, rename, variants, armFacts, inventory, kinds);
        var spentOnly = new java.util.HashMap<String, EvalResult>();   // F59: input and tag to the spent-only twin's Aiken result
        var carried = new java.util.LinkedHashMap<String, EvalResult>();   // F59: the ruling-B rows' Aiken results
        var carriedWhat = new java.util.HashMap<String, String>();
        var paired = new java.util.HashSet<String>();   // #253 r6 C214: the families paired on this base (the vote coverage gate)
        // #253 r7 C334: on a ledger-shaped M3 base of the unmutated JuLC run, its eligible rule-8 vectors, carried on the base's
        // JuLC record ("raw") to the native pass's mutation replay: the edits paired (never order-dependent, untranslated or
        // vacuous) with equal verdicts (never refuse-more), each with its Aiken edit's vector id and outcome.
        RawExport export = mutant == null && extra && offLedger == null ? RAW_EXPORT.get() : null;
        List<Map<String, Object>> eligible = null;
        Map<String, Integer> left = null;
        List<String> unpairedNames = null;
        List<Map<String, Object>> excludedEdits = null;
        if (export != null) {
            eligible = new ArrayList<>();
            export.record().put("raw", eligible);
            // #253 r7 C334: the edits left out, by kind (never kill evidence), and the order-dependent ones by name.
            left = new TreeMap<>(Map.of("unpaired", 0, "untranslated", 0, "vacuous", 0, "refuse-more", 0));
            unpairedNames = new ArrayList<>();
            export.record().put("rawLeft", left);
            export.record().put("rawUnpaired", unpairedNames);
            // #253 r8 C346: every edit left out, by name and kind, with multiplicity: the native replay reconciles the
            // variants it makes against the eligible and the excluded inventories (an unexplained omission fails).
            excludedEdits = new ArrayList<>();
            export.record().put("rawExcluded", excludedEdits);
            // #253 r7 C334 (r7m2): the JuLC base (DataKey's stack-safe encoding: a base may be 100,000 levels deep) and its policy, so the native pass makes each eligible edit as this leg made
            // its Aiken edit: the JuLC base's variant applied to the native base under the hash's renaming.
            export.record().put("rawBase", HexFormat.of().formatHex(org.julclang.state.testkit.DataKey.bytes(julcContext)));   // any depth
            export.record().put("rawPolicy", HexFormat.of().formatHex(julcPolicy));
        }
        for (int i = 0; i < variants.size(); i++) {
            RawContexts.Variant v = variants.get(i);
            PlutusData jc, ac;
            try {
                jc = v.edit().apply(julcContext, k -> k);
                ac = v.edit().apply(aikenContext, rename);
            } catch (RuntimeException e) {
                throw new IllegalStateException(arm + ": raw edit " + v.list() + " / " + v.name() + " failed", e);
            }
            // #245 r4 (the m3b finding; fail closed): an edit must not carry one build's script hash into the other's
            // context (a constant captured from the context the variants came from). A violation is untranslated, recorded
            // as a skip (which breaks the run), and never evaluated.
            // #253 r5 (the coordinator's structural gate): the two edited contexts are translations of each other, byte for
            // byte (RawTranslation: the leg's renaming learned on the base pair, keys re-placed by order); one that fails
            // only by where the renamed hash sorts is order-dependent: never a pair, evaluated one way in the unmutated run.
            // #262 C325: this replaces M4's earlier commute check (V1007), which held only on a pure renaming.
            org.julclang.state.testkit.RawTranslation.Verdict verdict;
            try {
                residual(ac, julcPolicy, "the edited Aiken context");
                residual(jc, aiken.policy(), "the edited JuLC context");
                if (aiken != built) {
                    residual(v.edit().apply(builtContext, renameBuilt), julcPolicy, "the edited built context");
                    residual(jc, built.policy(), "the edited JuLC context");
                }
                verdict = org.julclang.state.testkit.RawTranslation.classify(julcContext, baseStructural, jc, ac, renaming, julcPolicy, v.edit());
                if (verdict.kind() == org.julclang.state.testkit.RawTranslation.Kind.PAIRED && aiken != built) {
                    var vb = org.julclang.state.testkit.RawTranslation.classify(julcContext, baseStructural, jc, v.edit().apply(builtContext, renameBuilt),
                            renamingBuilt, julcPolicy, v.edit());
                    // The built leg's pair must be what the Aiken leg's is (a vacuous or unpaired built pair beside a paired one is no
                    // translation). In a mutation run the built leg is the unmutated script, whose hash sorts elsewhere than the
                    // mutant's: there such an edit is only no vector (skipped as the order-dependent and vacuous edits are), never a
                    // broken run; an unmutated run with two builds still fails closed on it.
                    verdict = vb.kind() == org.julclang.state.testkit.RawTranslation.Kind.PAIRED || vb.kind() == org.julclang.state.testkit.RawTranslation.Kind.UNTRANSLATED
                            || mutant != null ? vb
                            : new org.julclang.state.testkit.RawTranslation.Verdict(org.julclang.state.testkit.RawTranslation.Kind.UNTRANSLATED, "the built context's pair is " + vb.kind() + " beside a paired one: " + vb.why());
                }
                if (mutant == null && UNPAIRED_FORCED.get() != null && verdict.kind() == org.julclang.state.testkit.RawTranslation.Kind.PAIRED) {
                    verdict = new org.julclang.state.testkit.RawTranslation.Verdict(org.julclang.state.testkit.RawTranslation.Kind.ORDER_DEPENDENT,
                            "forced order-dependent (the C328 regression)");
                }
                if (mutant == null) RAW_CLASSIFIED.incrementAndGet();
                if (verdict.kind() == org.julclang.state.testkit.RawTranslation.Kind.UNTRANSLATED) throw new IllegalArgumentException(verdict.why());
            } catch (IllegalArgumentException leak) {
                var skip = new org.julclang.state.testkit.Untranslated.Skip(contract, testName(), arm + " raw [" + v.list() + ": " + v.name() + "]",
                        RUN.incrementAndGet(), leak.getMessage());
                if (mutant != null) {
                    mutant.untranslated().add(skip);
                } else {
                    // #245 r5 C126: a five-way plan's own record (gated before the plan ends), as an ordinary skip is.
                    var capture = CAPTURE.get();
                    if (capture != null) capture.add(skip);
                    else RAW_UNTRANSLATED.add(skip);
                    found.add("untranslated: " + arm + " raw [" + v.list() + ": " + v.name() + "]: " + leak.getMessage());   // #262 C318
                }
                if (left != null) {
                    left.merge("untranslated", 1, Integer::sum);
                    excludedEdits.add(Map.of("edit", v.list() + ": " + v.name(), "kind", "untranslated"));
                }
                continue;
            }
            if (mutant == null && v.name().contains("value: polic")) {
                int[] ft = VALUE_FAMILIES.computeIfAbsent(contract + "\t" + unpairedFamily(v), k -> new int[2]);
                synchronized (ft) {
                    ft[verdict.kind() == org.julclang.state.testkit.RawTranslation.Kind.PAIRED ? 0 : 1]++;
                }
            }
            if (verdict.kind() == org.julclang.state.testkit.RawTranslation.Kind.VACUOUS) {
                // #253 ADR r34 F54: neither edit changes its own base: no edit (never evaluated, never coverage).
                if (mutant == null) {
                    int[] vn = VACUOUS.computeIfAbsent(contract + "\t" + unpairedFamily(v), k -> new int[1]);
                    synchronized (vn) {
                        vn[0]++;
                    }
                    // #253 r6 V643: a no-op in both builds is allowed only for the two families that empty the outputs, on a
                    // base with none (any other vacuous family has stopped editing: a rule-8 problem).
                    if (!vacuousAllowed(v, julcContext)) problem.accept(contract + " " + arm + " / " + v.name() + ": vacuous in both builds (V643: only"
                            + " \"an empty outputs list\" and \"no outputs\" on a base without outputs may be)");
                }
                if (left != null) {
                    left.merge("vacuous", 1, Integer::sum);
                    excludedEdits.add(Map.of("edit", v.list() + ": " + v.name(), "kind", "vacuous"));
                }
                continue;
            }
            if (verdict.kind() == org.julclang.state.testkit.RawTranslation.Kind.ORDER_DEPENDENT) {
                if (mutant == null) {
                    // #262 r4 C328, C318: an unpaired disagreement is the arm's problem too (returned with the paired ones).
                    String up = unpaired(contract, arm, v, julc, julcContext, jc, aiken.program(), ac, renaming);
                    if (up != null) found.add(up);
                }
                if (left != null) {
                    left.merge("unpaired", 1, Integer::sum);
                    unpairedNames.add(v.list() + ": " + v.name());
                    excludedEdits.add(Map.of("edit", v.list() + ": " + v.name(), "kind", "unpaired"));
                }
                continue;   // never a rule-8 pair, never a mutant's vector (nor coverage: RAW_COVERAGE counts pairs only)
            }
            paired.add(v.list() + ": " + v.name());
            RawKey bk = new RawKey(arm, i, v.list() + ": " + v.name(), contextKey);
            if (mutant != null) {
                RawContexts.Variant vv = v;
                PlutusData jcc = jc;
                // The unmutated (built) Aiken script on the same edit: the leg the baseline evaluated.
                RawBase base = rawBase(bk, () -> ValidatorTest.evaluate(julc, jcc),
                        () -> ValidatorTest.evaluate(built.program(), vv.edit().apply(builtContext, renameBuilt)), true);
                if (base.julc() != base.aiken()) continue;   // a refuse-more edit: not a vector for the mutants
                EvalResult ar = ValidatorTest.evaluate(aiken.program(), ac);
                boolean a = ar.isSuccess();
                if (!a && !base.julc()) {
                    // Both refuse: with the same key, a same-key vector (REDECODE, r6; every build keeps the keys, D7).
                    String at = lastTrace(ar), jk = base.julcKey();
                    if (at != null && traceClass(at).equals(jk)) mutant.sameKeys().add(jk);
                    // I8 on an edit (#245 C86), traced runs: where both unmutated validators refuse naming the same check, a
                    // mutant naming another (or refusing untraced where they name one) is killed by its trace.
                    // #245 r2 C96: against the complete agreeing baseline: a mutant whose ordered trace list differs anywhere.
                    if (TRACES && base.sameRefusal() && !classes(ar.traces()).equals(classes(base.aikenTraces()))) {
                        mutant.traces().add(contract + " raw " + arm + " [" + v.list() + ": " + v.name() + "]: Aiken traces " + at + ", JuLC " + jk
                                + " (Aiken's traces: " + ar.traces() + ")");
                    }
                }
                int[] e = mutant.evaluated().computeIfAbsent(contract, k -> new int[1]);
                synchronized (e) {
                    e[0]++;
                }
                if (a != base.julc()) {
                    String vector = contract + " raw " + arm + " [" + v.list() + ": " + v.name() + "]";
                    mutant.mismatches().add(vector + ": Aiken " + (a ? "accepts" : "refuses") + ", JuLC " + (base.julc() ? "accepts" : "refuses"));
                    if (a && !mutant.allBut().isEmpty()) {
                        confirm(mutant, spec, params, p -> residualOrFail(vv.edit().apply(translate.apply(p), RawContexts.renaming(julcPolicy, p)),
                                julcPolicy), vector);
                    }
                }
                continue;
            }
            RAW_COMMUTE[pure ? 0 : 1].incrementAndGet();
            PlutusData jcf = jc, acf = ac;
            String label = org.julclang.state.testkit.RawInner.labelProblem(v.name(), julcContext, jc);   // #253 r8 F70
            // #262 r10 V714: returned where it is found (C328's invariant), not only the aggregate's.
            if (label != null) problem.accept(arm + " [" + v.list() + ": " + v.name() + "]: " + label);
            EvalResult j = ValidatorTest.evaluate(julc, jcf), a = ValidatorTest.evaluate(aiken.program(), acf);
            rawBase(bk, () -> j, () -> a, false);   // the same operation as the mutation runs' (one complete entry)
            // #253 r8 (ADR-0026 r36/r37 rule 8, F61): off-ledger is decided on every evaluated context, in both builds; an edit
            // that removes its base's reason is judged as a ledger context, one that brings a reason is an off-ledger context.
            String offJ = org.julclang.state.testkit.LedgerShape.offLedger(description, jcf), offA = org.julclang.state.testkit.LedgerShape.offLedger(description, acf);
            if ((offJ == null) != (offA == null)) {
                // #262 r10 V713: returned, so it fails a generated program's suite outside a plan too.
                problem.accept(arm + " [" + v.list() + ": " + v.name() + "]: off-ledger in one build only (JuLC: " + offJ + "; Aiken: " + offA + ")");
            }
            String offEdit = offJ != null ? offJ : offA;
            if (eligible != null && j.isSuccess() == a.isSuccess()) {
                var x = new java.util.LinkedHashMap<String, Object>();
                x.put("edit", v.list() + ": " + v.name());
                x.put("id", vectorId(acf, aiken.policy(), export.params(), String.valueOf(export.record().get("scenario"))));
                x.put("accepted", a.isSuccess());
                x.put("traces", traces(a));
                eligible.add(x);
            } else if (eligible != null) {
                left.merge("refuse-more", 1, Integer::sum);   // the verdicts differ: never a mutant's vector
                excludedEdits.add(Map.of("edit", v.list() + ": " + v.name(), "kind", "refuse-more"));
            }
            if (offEdit != null) {
                // #245 r7, #253 r8 (ADR-0026 r36/r37 rule 8, F61): an off-ledger context keeps the verdict comparison and, where
                // both accept, the complete trace lists: an Aiken-only acceptance is an I2 problem, a trace difference where both
                // accept a problem. Each Aiken-only refusal and each pair of refusals with different traces is pinned per
                // occurrence (OFF_LEDGER_CONTEXTS), never classified or admitted. Its edits are no rule-8 edits: no tally, no
                // coverage (an arm needs a ledger-shaped base).
                String where = arm + " [" + v.list() + ": " + v.name() + "]";
                // #262 r10 V713: a regression's forced results ({aiken, julc}) for every off-ledger context; never recorded.
                EvalResult[] forced = OFF_LEDGER_FORCED.get();
                EvalResult fa = forced != null ? forced[0] : a, fj = forced != null ? forced[1] : j;
                if (offLedger != null) OFF_LEDGER_EDITS.merge(arm, 1, Integer::sum);
                OFF_LEDGER_CONTEXTS.evaluated(arm);
                int[] why = OFF_LEDGER_WHY.computeIfAbsent(v.list() + " | " + offEdit.replaceAll("[0-9a-f]{8,}", "<h>").replaceAll("\\d+", "N"), k -> new int[1]);
                synchronized (why) {
                    why[0]++;
                }
                String kind = null;
                if (fa.isSuccess() && !fj.isSuccess()) {
                    problem.accept(where + ": the Aiken validator ACCEPTS what the JuLC validator refuses, on an off-ledger context (" + offEdit
                            + "; JuLC traces " + fj.traces() + ")");
                } else if (fa.isSuccess()) {
                    String d = acceptedTraces(where, fa.traces(), fj.traces());
                    if (d != null) problem.accept(d + " (an off-ledger context: " + offEdit + ")");
                } else if (fj.isSuccess()) {
                    kind = org.julclang.state.testkit.OffLedgerEdits.REFUSES;
                    if (offLedger != null && forced == null) OFF_LEDGER_REFUSALS.merge(arm, 1, Integer::sum);
                    if (forced == null) OFF_LEDGER_REFUSED.add(where + ": Aiken refuses (traces " + fa.traces() + "), JuLC accepts (traces " + fj.traces() + ")");
                } else if (!org.julclang.state.testkit.RawI8.same(fa.traces(), fj.traces())) {
                    kind = org.julclang.state.testkit.OffLedgerEdits.TRACES;
                }
                if (kind != null) {
                    if (forced == null) OFF_LEDGER_CONTEXTS.record(arm, julcContext, v.list() + ": " + v.name(), kind, offEdit, fa.traces(), fj.traces());
                    // #262 r4 C328's pattern: a five-way plan pins no off-ledger context, so there it is the plan's own problem
                    // (its gate, a saved case replayed alone too), never only the aggregate count. #262 r10 V713: and a generated
                    // program's outside a plan (the seven generated suites assert their mismatches only, and pin nothing): a
                    // problem raw() returns, so it fails the suite (C318). The fixed legs pin theirs (aiken-offledger-edits.tsv).
                    if (PLAN_RAW.get() != null || GENERATED.equals(contract)) problem.accept(where + ": " + kind + " on an off-ledger context of a generated program (none is pinned; "
                            + offEdit + "; Aiken traces " + fa.traces() + ", JuLC traces " + fj.traces() + ")");
                }
                continue;
            }
            if (offLedger != null) {
                // #253 r8: an edit that removes the off-ledger base's reason is judged as a ledger context (below), counted
                // apart, never as coverage (the arm needs a ledger base).
                OFF_LEDGER_LEDGER_EDITS.merge(arm, 1, Integer::sum);
            }
            PlanRaw plan = PLAN_RAW.get();
            if (plan != null && offLedger == null) plan.edits.incrementAndGet();
            if (offLedger == null) {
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
            RAW_COVERAGE.edit(arm, v.list());
            if (mapBase != null && v.list().equals(AikenMapClaimEdits.LIST)) mapWriteEdit(MAP_WRITES, arm, mapBase, v.name());
            }
            if (offLedger == null && v.name().contains(" copied before it (another out-ref) with payment credential tag 2")) {
                // #245 r3 C104: a malformed copy ahead of the entry (a reference input's: reads.holds_instance meets it first).
                int[] b = RAW_BEFORE.computeIfAbsent(contract + "\t" + v.list(), k -> new int[3]);
                synchronized (b) {
                    b[j.isSuccess() == a.isSuccess() ? (j.isSuccess() ? 1 : 0) : 2]++;
                }
            }
            // The coordinator's note on #262 r1 (m3b's finding): the "a first input with ..." family, per arm and verdict (on
            // a ledger base only, as the tallies and the coverage since #253 r8).
            if (offLedger == null && v.name().startsWith("a first input")) {
                RAW_FIRST_INPUT.computeIfAbsent(arm, k -> java.util.Collections.synchronizedList(new ArrayList<>()))
                        .add((j.isSuccess() ? "J+" : "J-") + (a.isSuccess() ? "A+" : "A-") + " " + v.name());
            }
            Nested nested = offLedger != null ? null : nestedCategory(v, julcContext, armFacts);   // #245 r2 C97, r3 C109, r4 C119/C120
            if (nested != null) {
                RAW_COVERAGE.nested(nested.category(), nested.afterMatch());
                int[] na = RAW_NESTED_ARMS.computeIfAbsent(arm + "\t" + nested.category(), k -> new int[2]);
                synchronized (na) {
                    na[0]++;
                    if (nested.afterMatch()) na[1]++;
                }
            }
            String what = arm + " [" + v.list() + ": " + v.name() + "]";
            var innerFamily = INNER.matcher(v.name());
            if (innerFamily.matches()) {
                boolean only = innerFamily.group(2) != null;
                var tagM = java.util.regex.Pattern.compile("constructor (\\d+)").matcher(v.name());
                tagM.find();
                if (only) spentOnly.put(innerFamily.group(1) + "\t" + tagM.group(1), a);
                int[] so = SPENT_ONLY.computeIfAbsent(arm + "\t" + (only ? "spent only" : "spent and continuing") + "\t"
                        + (j.isSuccess() ? "JuLC accepts" : "JuLC refuses") + ", " + (a.isSuccess() ? "Aiken accepts" : "Aiken refuses"), k -> new int[1]);
                synchronized (so) {
                    so[0]++;
                }
                if (!only) {
                    // The retired every-equal family's edit of the same context: where it retagged more, coverage it had.
                    PlutusData old = org.julclang.state.testkit.RawContextsExtra.everyEqualRetagged(julcContext, Integer.parseInt(innerFamily.group(1)),
                            Integer.parseInt(tagM.group(1)));
                    int[] rc = RETIRED.computeIfAbsent(contract, k -> new int[2]);
                    synchronized (rc) {
                        rc[same(old, jc) ? 0 : 1]++;
                    }
                }
            }
            // #262 C324: the one verdict-and-trace decision (RawVerdict) on the edit's exact D12 position.
            var position = j.isSuccess() && a.isSuccess() ? null : refuseMoreClass(v, julcContext, armFacts, kinds);
            var decision = org.julclang.state.testkit.RawVerdict.decide(what, j.isSuccess(), traces(j), a.isSuccess(), traces(a), position, inventory);
            switch (decision.kind()) {
                case PROBLEM -> {
                    String why = "";
                    if (!a.isSuccess() && j.isSuccess()) {
                        why = inputRole(v, julcContext, julcPolicy, armFacts);
                        if (innerFamily.matches()) why += " [ruling 4: " + innerWhyNot(v, julcContext, armFacts, Integer.parseInt(innerFamily.group(1)), kinds) + "]";
                    }
                    problem.accept(decision.detail() + why);
                }
                case REFUSE_MORE -> {
                    RAW_REFUSE_MORE.add(what + " (" + decision.detail() + ")");
                    if (mutant == null && innerFamily.matches() && innerFamily.group(2) == null && decision.detail().contains("carried into the continuing output")) {
                        var tagM = java.util.regex.Pattern.compile("constructor (\\d+)").matcher(v.name());
                        tagM.find();
                        carried.put(innerFamily.group(1) + "\t" + tagM.group(1), a);
                        carriedWhat.put(innerFamily.group(1) + "\t" + tagM.group(1), what);
                    }
                    if (!position.klass().equals("3") && !position.klass().equals("4")) earlierControl(arm, julc, aiken, julcContext, aikenContext, julcPolicy);
                }
                case I8_EXCEPTION -> {
                    String at = lastTrace(a), jt = lastTrace(j);
                    RAW_I8_EXCEPTIONS.add(what + " (" + decision.detail() + "; Aiken " + (at == null ? null : traceClass(at)) + ", JuLC "
                            + (jt == null ? null : traceClass(jt)) + ")");
                    earlierControl(arm, julc, aiken, julcContext, aikenContext, julcPolicy);
                }
                case AGREE -> {
                    if (!a.isSuccess()) {
                        RAW_SAME_REFUSAL.incrementAndGet();
                        int[] tr = RAW_TRACED.computeIfAbsent(contract, k -> new int[2]);
                        synchronized (tr) {
                            tr[0]++;
                            if (traces(a).isEmpty()) tr[1]++;
                        }
                    }
                }
            }
        }
        // #253 r6 C214 (the nested coverage gate): on a voting arm, each vote of the voting voter's entry (by value) is edited
        // individually in every shape, its later duplicate-id entry too, and paired.
        if (mutant == null && extra) {
            for (String missing : voteCoverage(julcContext, armFacts, paired)) problem.accept(contract + " " + arm + ": the vote family " + missing + " was not paired (C214)");
        }
        // #253 ADR r34 F59: each ruling-B row (the retag carried into the continuing output, class 2) has its spent-only twin
        // on the same base, and the Aiken validator refuses the twin at the same point: the same failure, error and traces.
        carried.forEach((k, a) -> {
            String what = carriedWhat.get(k);
            EvalResult t = spentOnly.get(k);
            if (t == null) {
                problem.accept(what + ": ruling B without its spent-only twin (F59)");
            } else if (t.isSuccess()) {
                problem.accept(what + ": ruling B, and the Aiken validator ACCEPTS the spent-only twin (F59; JuLC's verdict aside)");
            } else if (t.getClass() != a.getClass() || !t.traces().equals(a.traces())
                    || (t instanceof EvalResult.Failure tf && a instanceof EvalResult.Failure af && !java.util.Objects.equals(tf.error(), af.error()))) {
                problem.accept(what + ": ruling B, and the Aiken validator refuses the spent-only twin at another point (F59): " + failure(t)
                        + " against " + failure(a));
            } else {
                int[] tw = TWINS.computeIfAbsent(contract, x -> new int[2]);
                synchronized (tw) {
                    tw[0]++;
                    if (t.budgetConsumed().equals(a.budgetConsumed())) tw[1]++;
                }
                // #253 r6 V643: the twin refuses at the same point, so with the same budget (gated, not only printed).
                if (!t.budgetConsumed().equals(a.budgetConsumed())) {
                    problem.accept(what + ": ruling B, and the spent-only twin's budget differs (V643): " + t.budgetConsumed() + " against " + a.budgetConsumed());
                }
            }
        });
        return found;
    }

    /**
     * #262 V1005: a datum position D12 lets the Aiken validator decode at entry (a refuse-more at class 1/2 or 2, or an I8
     * exception) has its well-typed control on the arm: the continuing state wrong but well typed, on both validators, once
     * per arm.
     */
    private static void earlierControl(String arm, Program julc, Script aiken, PlutusData julcContext, PlutusData aikenContext, byte[] julcPolicy) {
        RAW_EARLIER_CONTROL.computeIfAbsent(arm, x -> {
            PlutusData jw = wrongState(julcContext, julcPolicy), aw = wrongState(aikenContext, aiken.policy());
            if (jw == null || aw == null) return List.of("no well-typed control");
            EvalResult jr = ValidatorTest.evaluate(julc, jw), ar = ValidatorTest.evaluate(aiken.program(), aw);
            return List.of(String.valueOf(jr.isSuccess()), String.valueOf(traces(jr)), String.valueOf(ar.isSuccess()), String.valueOf(traces(ar)));
        });
    }

    /**
     * #262 V1012 (Fable r3): the crossed case of D12 class 2, evaluated: per M4 arm, once, each spent-state edit under
     * constructor 1 that edits the spent input alone (RawContexts' "datum field replaced by its fields under constructor 1"
     * and RawContextsExtra's "inner constructor 1" twin, at a class 2 position: since #253 r8 F70 labelled "(the spent input
     * only)" or "(the spent input and its datum argument)", by what it does to the datum argument) together with the arm's
     * well-typed wrong continuing state ({@link #wrongState}). Aiken's typed decode refuses at entry, untraced; JuLC, which
     * decodes the spent state lazily, refuses at the arm's own later check: in a traced build an I8 exception
     * (RawVerdict), in the default build an equal untraced refusal. Recorded per arm and edit with the decision and both
     * trace lists; never a rule 8 edit (not counted, not a mutant's vector).
     */
    static final Map<String, String> RAW_CROSSED = new java.util.concurrent.ConcurrentSkipListMap<>();
    private static final Set<String> CROSSED_ARMS = ConcurrentHashMap.newKeySet();
    /** #262 r9: the crossed contexts' F70 label checks ({@link org.julclang.state.testkit.RawInner#labelProblem}): {held, failed}. */
    static final java.util.concurrent.atomic.AtomicInteger[] CROSSED_LABELS = {new java.util.concurrent.atomic.AtomicInteger(),
            new java.util.concurrent.atomic.AtomicInteger()};
    /** #262 r9: package-private for AikenCrossedEditTest (both F70 twin labels must stay matched). */
    static final java.util.regex.Pattern CROSSED_EDIT =
            java.util.regex.Pattern.compile("inputs \\d+: resolved datum (field replaced by its fields under constructor 1|inner constructor 1 \\((?:"
                    + java.util.regex.Pattern.quote(org.julclang.state.testkit.RawContextsExtra.SPENT_ONLY) + "|"
                    + java.util.regex.Pattern.quote(org.julclang.state.testkit.RawContextsExtra.SPENT_AND_ARGUMENT) + ")\\))");

    private static void crossed(String contract, String arm, Script aiken, Program julc, PlutusData julcContext, PlutusData aikenContext,
                                byte[] julcPolicy, java.util.function.UnaryOperator<PlutusData> rename, List<RawContexts.Variant> variants,
                                org.julclang.state.testkit.RawArm armFacts, org.julclang.state.testkit.RawI8.Inventory inventory,
                                org.julclang.state.testkit.LedgerShape.Mintable kinds) {
        if (!CROSSED_ARMS.add(arm)) return;
        PlutusData jw = wrongState(julcContext, julcPolicy), aw = wrongState(aikenContext, aiken.policy());
        if (jw == null || aw == null) return;
        for (RawContexts.Variant v : variants) {
            if (!v.list().equals("inputs") || !CROSSED_EDIT.matcher(v.name()).matches()) continue;
            var position = refuseMoreClass(v, julcContext, armFacts, kinds);
            if (position == null || !position.klass().equals("2")) continue;
            PlutusData jx = v.edit().apply(jw, k -> k), ax = v.edit().apply(aw, rename);
            residual(ax, julcPolicy, "the crossed Aiken context");
            residual(jx, aiken.policy(), "the crossed JuLC context");
            EvalResult jr = ValidatorTest.evaluate(julc, jx), ar = ValidatorTest.evaluate(aiken.program(), ax);
            String what = arm + " [" + v.name() + " + the wrong continuing state]";
            // #262 r9 (after #253 r8 F70): the twin's label checked on the crossed context itself, as on every evaluated edit.
            String label = org.julclang.state.testkit.RawInner.labelProblem(v.name(), jw, jx);
            if (org.julclang.state.testkit.RawInner.INNER.matcher(v.name()).matches()) CROSSED_LABELS[label == null ? 0 : 1].incrementAndGet();
            if (label != null) rawProblem(what + ": " + label);
            var d = org.julclang.state.testkit.RawVerdict.decide(what, jr.isSuccess(), traces(jr), ar.isSuccess(), traces(ar), position, inventory);
            RAW_CROSSED.put(what, d.kind() + "; JuLC " + (jr.isSuccess() ? "accepts" : "refuses " + traces(jr)) + "; Aiken "
                    + (ar.isSuccess() ? "accepts" : "refuses " + traces(ar)));
        }
    }

    /**
     * #253 r6 V643: the vacuous edits rule 8 allows: RawContexts' "an empty outputs list" and RawContextsExtra's "no outputs",
     * each of the outputs list, on a base whose outputs list is empty.
     */
    static boolean vacuousAllowed(RawContexts.Variant v, PlutusData base) {
        if (!v.list().equals("outputs") || !(v.name().equals("an empty outputs list") || v.name().equals("no outputs"))) return false;
        return base instanceof PlutusData.ConstrData sc && !sc.fields().isEmpty() && sc.fields().get(0) instanceof PlutusData.ConstrData info
                && info.fields().size() > 2 && info.fields().get(2) instanceof PlutusData.ListData outs && outs.items().isEmpty();
    }

    /** #253 ADR r34 F59: per contract, the ruling-B rows whose twin the Aiken validator refuses alike, and of those with equal budgets. */
    static final Map<String, int[]> TWINS = new java.util.concurrent.ConcurrentSkipListMap<>();

    private static String failure(EvalResult r) {
        return r.getClass().getSimpleName() + (r instanceof EvalResult.Failure f ? " \"" + f.error() + "\"" : "") + " " + r.traces();
    }

    /**
     * #245 r4 C115: where a typed value sits in the transaction a FourWay built: a slot of the transaction (the spend
     * redeemer of an input, the mint redeemer, a withdrawal's redeemer, the evaluated purpose's redeemer, an output's, an
     * input's or a reference input's inline datum), its key (the input's out-ref as data, the output's index, the
     * withdrawal's credential as data; none for the mint and the evaluated purpose) and the path of the value's root in that
     * slot's payload. In a context, a slot is one payload, or two that are the same data by the ledger's construction (a
     * spend redeemer in the redeemer map and as the script's redeemer; a spent input's datum and the spending datum).
     */
    record Site(String slot, PlutusData key, int[] root) {
        static final String SPEND = "spend", MINT = "mint", WITHDRAWAL = "withdrawal", CURRENT = "current", OUTPUT = "output",
                INPUT = "input", REFERENCE = "reference";

        Site {
            root = root.clone();
        }

        @Override
        public String toString() {
            return slot + (key == null ? "" : " " + key) + " at " + Arrays.toString(root);
        }
    }

    /**
     * #245 r3 C106, r4 C115: one typed own-script reference, bound to its place: {@code value}, the data of the top-level
     * value the typed encoder made (an argument, a state, a memo), {@code paths}, the positions in it of the byte strings
     * naming this contract's script (a script credential's hash, a byte string the test built as the policy:
     * {@link FourWay#ownPolicy}), {@code wires}, the positions in it of values typed Value (wire values: their policies are
     * renamed as the runtime would write them for the other script, #245 r4 C117), and {@code site}, where in the
     * transaction that value's root sits. Path steps: a constructor's field, a list's item, a map's entry i as 2i (its key)
     * and 2i + 1 (its value).
     */
    record OwnRef(PlutusData value, List<int[]> paths, List<int[]> wires, Site site) {
        OwnRef {
            paths = paths.stream().map(int[]::clone).toList();
            wires = wires.stream().map(int[]::clone).toList();
        }

        OwnRef(PlutusData value, List<int[]> paths, Site site) {
            this(value, paths, List.of(), site);
        }
    }

    /**
     * #245 r3 C106, r4 C115: the bound own-script references of one evaluation, placed when it starts (and kept by every
     * deferred raw edit and confirmation of it). {@link #NONE}: no reference.
     */
    record OwnRefs(List<OwnRef> refs) {
        static final OwnRefs NONE = new OwnRefs(List.of());

        OwnRefs {
            refs = List.copyOf(refs);
        }
    }

    /**
     * #245 r3 C106, r4 C115/C116: a FourWay's typed encodings for the transactions it is building, and the references
     * bound for the evaluation running now.
     * <ul>
     *   <li>{@link #encoded}: a value encoded as data by the typed encoder ({@link FourWay#raw}), kept by its identity: it is
     *   bound where that very data object sits in the transaction (an argument in a redeemer, a memo, a send's or a read
     *   state's datum), never where an equal value does.</li>
     *   <li>{@link #state}: a state the harness encodes itself (from the Java value): bound only in the inline datums of
     *   inputs and outputs at this contract's own script address, where a subtree equals its encoding.</li>
     *   <li>{@link #place}: the references of one transaction, bound to its slots; {@link #within} runs one evaluation with
     *   them active (restored after it, also on failure). The observer reads only {@link #active}: an evaluation with no
     *   placement (a test's direct harness call) has none, so a mention is refused.</li>
     *   <li>{@link #clear}: every call starts and ends with no encoding (a call inherits none from an earlier one).</li>
     * </ul>
     */
    static final class OwnScope {
        /**
         * #262 r13 C405: an argument's place, as its encoder built it (M4 only): the redeemer constructor {@code tag} and the
         * field {@code field} of the redeemer the argument is. An encoding with a place binds only there: the field
         * {@code field} of a redeemer (a spend, mint or withdrawal redeemer, or the evaluated purpose's) whose constructor is
         * {@code tag}; anywhere else (another argument, another constructor, inside another value) it declares nothing, so
         * a mention of the own policy there is refused, never renamed.
         */
        record Place(int tag, int field) {
        }

        private record Enc(PlutusData value, List<int[]> paths, List<int[]> wires, Place place) {
            Enc(PlutusData value, List<int[]> paths, List<int[]> wires) {
                this(value, paths, wires, null);
            }
        }

        private final java.util.IdentityHashMap<PlutusData, Enc> encoded = new java.util.IdentityHashMap<>();
        private final List<Enc> states = new ArrayList<>();
        private volatile OwnRefs active = OwnRefs.NONE;

        synchronized void encoded(PlutusData value, List<int[]> paths) {
            encoded(value, paths, List.of());
        }

        synchronized void encoded(PlutusData value, List<int[]> paths, List<int[]> wires) {
            encoded(value, paths, wires, null);
        }

        /** #262 r13 C405: an encoding bound only at {@code place} (null: wherever the very data object sits, as before). */
        synchronized void encoded(PlutusData value, List<int[]> paths, List<int[]> wires, Place place) {
            if (!paths.isEmpty() || !wires.isEmpty()) encoded.put(value, new Enc(value, List.copyOf(paths), List.copyOf(wires), place));
        }

        synchronized void state(PlutusData value, List<int[]> paths, List<int[]> wires) {
            if (!paths.isEmpty() || !wires.isEmpty()) states.add(new Enc(value, List.copyOf(paths), List.copyOf(wires)));
        }

        /**
         * #245 r5 C122: an explicit wrapper the harness puts a declared state in ({@code outer}, an object's Holding with the
         * state {@code inner} at its field {@code field}): the wrapper is declared as a state of its own, the inner state's
         * positions under {@code field}, so it is bound at an own datum's root as any state is. Nothing when {@code inner} is
         * no declared state (it declares no reference).
         */
        synchronized void wrapped(PlutusData inner, PlutusData outer, int field) {
            var add = new ArrayList<Enc>();
            for (Enc st : states) {
                if (!st.value().equals(inner)) continue;
                add.add(new Enc(outer, st.paths().stream().map(q -> prefixed(field, q)).toList(), st.wires().stream().map(q -> prefixed(field, q)).toList()));
            }
            states.addAll(add);
        }

        private static int[] prefixed(int field, int[] path) {
            int[] out = new int[path.length + 1];
            out[0] = field;
            System.arraycopy(path, 0, out, 1, path.length);
            return out;
        }

        /** Encodings pending (for tests). */
        synchronized int pending() {
            return encoded.size() + states.size();
        }

        synchronized void clear() {
            encoded.clear();
            states.clear();
        }

        OwnRefs active() {
            return active;
        }

        /** Runs {@code run} with {@code placed} active, the previous references restored afterwards. */
        <T> T within(OwnRefs placed, java.util.function.Supplier<T> run) {
            OwnRefs before = active;
            active = placed;
            try {
                return run.get();
            } finally {
                active = before;
            }
        }

        /**
         * The references of {@code tx} (and of {@code current}, the evaluated purpose's redeemer when the harness takes it
         * apart from the transaction): each encoded value where its data object sits, each state where it is a subtree of an
         * own-address input's or output's inline datum ({@code policy}: this contract's script hash).
         */
        synchronized OwnRefs place(org.julclang.state.testkit.TxModel tx, List<PlutusData> current, byte[] policy) {
            var out = new ArrayList<OwnRef>();
            if (encoded.isEmpty() && states.isEmpty()) return OwnRefs.NONE;
            for (var e : tx.spendRedeemers.entrySet()) bind(e.getValue(), Site.SPEND, e.getKey().toPlutusData(), false, out);
            if (tx.mintRedeemer != null) bind(tx.mintRedeemer, Site.MINT, null, false, out);
            for (var e : tx.withdrawals.entrySet()) if (e.getValue() != null) bind(e.getValue(), Site.WITHDRAWAL, e.getKey().toPlutusData(), false, out);
            for (PlutusData c : current) bind(c, Site.CURRENT, null, false, out);
            for (int i = 0; i < tx.outputs.size(); i++) {
                var o = tx.outputs.get(i);
                if (o.datum() instanceof org.julclang.ledger.OutputDatum.OutputDatumInline d) {
                    bind(d.datum(), Site.OUTPUT, PlutusData.integer(i), stateSlot(o, policy), out);
                }
            }
            for (var in : tx.inputs) {
                if (in.resolved().datum() instanceof org.julclang.ledger.OutputDatum.OutputDatumInline d) {
                    bind(d.datum(), Site.INPUT, in.outRef().toPlutusData(), stateSlot(in.resolved(), policy), out);
                }
            }
            for (var in : tx.referenceInputs) {
                if (in.resolved().datum() instanceof org.julclang.ledger.OutputDatum.OutputDatumInline d) {
                    bind(d.datum(), Site.REFERENCE, in.outRef().toPlutusData(), false, out);
                }
            }
            return new OwnRefs(out);
        }

        private static boolean ownAddress(org.julclang.ledger.TxOut o, byte[] policy) {
            return o.address().credential() instanceof org.julclang.ledger.Credential.ScriptCredential sc && Arrays.equals(sc.hash().hash(), policy);
        }

        /**
         * #245 r5 C122: a datum slot the harness puts a state in: a UTxO at this contract's own address holding a thread
         * token of its policy (one token of quantity 1: the instance's, an object's, an intent's or a keyed node's; #262 r12:
         * or a thread token's name of quantity 1 beside other tokens of the policy). Another own-address UTxO (no thread
         * token) is no state's slot.
         */
        static boolean stateSlot(org.julclang.ledger.TxOut o, byte[] policy) {
            if (!ownAddress(o, policy)) return false;
            for (var p : o.value().toPlutusData() instanceof PlutusData.MapData m ? m.entries() : List.<PlutusData.Pair>of()) {
                if (p.key() instanceof PlutusData.BytesData b && Arrays.equals(b.value(), policy)) {
                    var names = ((PlutusData.MapData) p.value()).entries();
                    // #262 r12: a thread token (a reserved kind's name, quantity 1) among them; the state may also hold other
                    // tokens of its own policy (a Locker of its own policy's token, even another instance's thread token),
                    // which name no state. A state binds only as the whole datum, equal to a declared state (bind).
                    // Before #262 r12: one token of quantity 1, kept as is (this only adds slots).
                    if (names.size() == 1 && names.get(0).value().equals(PlutusData.integer(1))) return true;
                    return names.stream().anyMatch(e -> e.key() instanceof PlutusData.BytesData nb && threadName(nb.value())
                            && e.value().equals(PlutusData.integer(1)));
                }
            }
            return false;
        }

        /**
         * #262 r12: a thread token's name: an instance's (32 bytes) or an owned object's, an intent's or a keyed node's (29
         * bytes, kind byte 0x4F, 0x49 or 0x4B), the names the policy mints for state (ADR-0003, ADR-0004, ADR-0016).
         */
        static boolean threadName(byte[] n) {
            return n.length == 32 || n.length == 29 && (n[0] == 0x4F || n[0] == 0x49 || n[0] == 0x4B);
        }

        /**
         * #262 r13 C405: whether an encoding with {@code place} sits there: {@code payload} a redeemer (slot spend, mint,
         * withdrawal or current) whose constructor is the place's, the value its field {@code place.field()} itself. No
         * place: anywhere (the encodings before C405, and every one outside M4).
         */
        static boolean placed(Place place, PlutusData payload, String slot, int[] path) {
            if (place == null) return true;
            if (!List.of(Site.SPEND, Site.MINT, Site.WITHDRAWAL, Site.CURRENT).contains(slot)) return false;
            return path.length == 1 && path[0] == place.field() && payload instanceof PlutusData.ConstrData c
                    && c.constructorTag().intValueExact() == place.tag();
        }

        /** Every encoded value in {@code payload} (by identity), and, in a state's place, every subtree equal to a state. */
        private void bind(PlutusData payload, String slot, PlutusData key, boolean stateSlot, List<OwnRef> out) {
            var stack = new java.util.ArrayDeque<Map.Entry<PlutusData, int[]>>();
            stack.push(Map.entry(payload, new int[0]));
            while (!stack.isEmpty()) {
                var top = stack.pop();
                PlutusData node = top.getKey();
                int[] path = top.getValue();
                Enc e = encoded.get(node);
                if (e != null && placed(e.place(), payload, slot, path)) out.add(new OwnRef(node, e.paths(), e.wires(), new Site(slot, key, path)));
                // #245 r5 C122: a state only as the whole datum of its slot (a wrapper the harness uses is declared as a state
                // of its own, OwnScope#wrapped), never an equal subtree found inside a datum.
                if (stateSlot && path.length == 0) {
                    for (var st : states) if (st.value().equals(node)) out.add(new OwnRef(st.value(), st.paths(), st.wires(), new Site(slot, key, path)));
                }
                List<PlutusData> cs = children(node);
                for (int i = cs.size() - 1; i >= 0; i--) {
                    int[] p = Arrays.copyOf(path, path.length + 1);
                    p[path.length] = i;
                    stack.push(Map.entry(cs.get(i), p));
                }
            }
        }
    }

    /**
     * {@code context} (already retargeted, so {@code from} remains only in its opaque positions: {@link ScriptContexts#OPAQUE})
     * with the evaluation's bound own-script references renamed to {@code to}: inside the opaque payloads (the redeemers,
     * the datum map's values, inline datums and the spending datum), a byte string equal to {@code from} is renamed when it
     * is one of {@code refs}' occurrences: it is in a payload of the reference's site (#245 r4 C115), at the reference's
     * root followed by one of its paths, and the subtree at that root equals the reference's encoded value. Nothing outside
     * the payloads changes (a token name or a policy in a value is the retargeting's: renamed or refused). Refused (an
     * untranslatable context, recorded in the skip record and never counted; #245 r2 C101, V506, r3 C106, r4 C115): any
     * other mention of {@code from} in a payload (an equal value elsewhere, an equal subtree of the same payload, a payload
     * no reference is bound to), and a mention inside a map key (renaming it could change the key's place among its
     * neighbours). Stack-safe on payloads of any depth (#245 r3 C107).
     */
    static PlutusData ownScript(PlutusData context, byte[] from, byte[] to, OwnRefs refs) {
        if (Arrays.equals(from, to)) return context;
        var sc = (PlutusData.ConstrData) context;
        PlutusData info = sc.fields().get(2);
        boolean[] renamed = {false};
        PlutusData out = mapOpaqueAt(context, (where, d) -> {
            PlutusData r = ownRefs(d, from, to, applicable(where, info, refs, from, to));
            if (r != d) renamed[0] = true;
            return r;
        });
        if (renamed[0]) OWN_RENAMED.incrementAndGet();
        return out;
    }

    /** #245 r2 V506: the translations in which {@link #ownScript} renamed a typed own-script reference (reported). */
    static final java.util.concurrent.atomic.AtomicInteger OWN_RENAMED = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * #245 r4 C115: an opaque payload of a context: {@code kind} (redeemer: the script's own; redeemers: the redeemer map's
     * entry {@code index}, its purpose {@code key}; datums: the datum map's entry; input, reference, output: an inline
     * datum, {@code key} the input's out-ref; spending datum), and its index.
     */
    record Payload(String kind, int index, PlutusData key) {
    }

    /** The references bound to the payload {@code where} (the script info {@code info}: the evaluated purpose). */
    static List<OwnRef> applicable(Payload where, PlutusData info, OwnRefs refs, byte[] from, byte[] to) {
        var out = new ArrayList<OwnRef>();
        for (OwnRef r : refs.refs()) if (at(r.site(), where, info, from, to)) out.add(r);
        return out;
    }

    private static boolean at(Site s, Payload w, PlutusData info, byte[] from, byte[] to) {
        PlutusData purpose = purposeOf(info);
        return switch (s.slot()) {
            case Site.SPEND -> isRedeemerOf(w, purpose, PlutusData.constr(1, s.key()));
            case Site.MINT -> isRedeemerOf(w, purpose, PlutusData.constr(0, PlutusData.bytes(to)));
            case Site.WITHDRAWAL -> isRedeemerOf(w, purpose, PlutusData.constr(2, s.key()))
                    || isRedeemerOf(w, purpose, PlutusData.constr(2, renamedBytes(s.key(), from, to)));
            case Site.CURRENT -> w.kind().equals("redeemer") || w.kind().equals("redeemers") && w.key().equals(purpose);
            case Site.OUTPUT -> w.kind().equals("output") && s.key().equals(PlutusData.integer(w.index()));
            case Site.INPUT -> w.kind().equals("input") && s.key().equals(w.key())
                    || w.kind().equals("spending datum") && purpose != null && purpose.equals(PlutusData.constr(1, s.key()));
            case Site.REFERENCE -> w.kind().equals("reference") && s.key().equals(w.key());
            default -> false;
        };
    }

    /** The redeemer map's entry for {@code key}, or the script's redeemer when {@code key} is the evaluated purpose. */
    private static boolean isRedeemerOf(Payload w, PlutusData purpose, PlutusData key) {
        return w.kind().equals("redeemers") && w.key().equals(key) || w.kind().equals("redeemer") && key.equals(purpose);
    }

    /** The purpose a script info evaluates (a spending info without its datum), or null. */
    static PlutusData purposeOf(PlutusData info) {
        if (!(info instanceof PlutusData.ConstrData c)) return null;
        if (c.constructorTag().intValueExact() == 1 && c.fields().size() == 2) return PlutusData.constr(1, c.fields().get(0));
        return c;
    }

    /** A credential's data with each byte string equal to {@code from} as {@code to} (the retargeted own credential). */
    private static PlutusData renamedBytes(PlutusData d, byte[] from, byte[] to) {
        return switch (d) {
            case PlutusData.BytesData b -> Arrays.equals(b.value(), from) ? PlutusData.bytes(to) : d;
            case PlutusData.ConstrData c -> new PlutusData.ConstrData(c.constructorTag(), c.fields().stream().map(x -> renamedBytes(x, from, to)).toList());
            default -> d;
        };
    }

    /** A node's children in path order: a constructor's fields, a list's items, a map's keys and values interleaved. */
    private static List<PlutusData> children(PlutusData d) {
        return switch (d) {
            case PlutusData.ConstrData c -> c.fields();
            case PlutusData.ListData l -> l.items();
            case PlutusData.MapData m -> {
                var xs = new ArrayList<PlutusData>(2 * m.entries().size());
                for (var e : m.entries()) {
                    xs.add(e.key());
                    xs.add(e.value());
                }
                yield xs;
            }
            default -> List.of();
        };
    }

    /** {@code d} with its child {@code i} (in {@link #children}' order) replaced by {@code x}. */
    private static PlutusData withChild(PlutusData d, int i, PlutusData x) {
        return switch (d) {
            case PlutusData.ConstrData c -> {
                var fs = new ArrayList<>(c.fields());
                fs.set(i, x);
                yield new PlutusData.ConstrData(c.constructorTag(), fs);
            }
            case PlutusData.ListData l -> {
                var xs = new ArrayList<>(l.items());
                xs.set(i, x);
                yield new PlutusData.ListData(xs);
            }
            case PlutusData.MapData m -> {
                var es = new ArrayList<>(m.entries());
                var e = es.get(i / 2);
                es.set(i / 2, i % 2 == 0 ? new PlutusData.Pair(x, e.value()) : new PlutusData.Pair(e.key(), x));
                yield new PlutusData.MapData(es);
            }
            default -> throw new IllegalStateException("no child " + i + " in " + d.getClass().getSimpleName());
        };
    }

    /**
     * One payload with each bound occurrence of {@code from} renamed, else refused (C106, C115). Iterative: an explicit stack
     * of the open nodes (their path and next child), so a payload of any depth is walked in constant Java stack (C107); the
     * rename rebuilds only the nodes on each renamed path, bottom-up, and reports itself by identity (no recursive equality).
     */
    static PlutusData ownRefs(PlutusData payload, byte[] from, byte[] to, List<OwnRef> refs) {
        var nodes = new ArrayList<PlutusData>();          // the open nodes, root first
        var kids = new ArrayList<List<PlutusData>>();      // their children
        var next = new ArrayList<Integer>();              // the next child of each
        var keyed = new ArrayList<Boolean>();             // whether each is inside a map key
        var renames = new ArrayList<int[]>();
        var wires = new ArrayList<int[]>();
        nodes.add(payload);
        kids.add(children(payload));
        next.add(0);
        keyed.add(false);
        while (!nodes.isEmpty()) {
            int top = nodes.size() - 1;
            PlutusData node = nodes.get(top);
            if (node instanceof PlutusData.BytesData b && Arrays.equals(b.value(), from)) {
                int[] path = new int[top];
                for (int k = 1; k <= top; k++) path[k - 1] = next.get(k - 1) - 1;
                int[] wire = wireAt(nodes, path, refs);
                if (wire != null) {
                    // #245 r4 C117: a policy (or name) inside a bound wire value: the whole value is renamed below.
                    if (wires.stream().noneMatch(w -> Arrays.equals(w, wire))) wires.add(wire);
                    advance(nodes, kids, next, keyed);
                    continue;
                }
                if (keyed.get(top)) {
                    throw new IllegalArgumentException("own script: a map key names the script (its order may change), at " + Arrays.toString(path)
                            + " (no wire value declared there): not translated");
                }
                if (!declared(nodes, path, refs)) {
                    throw new IllegalArgumentException("own script: " + HexFormat.of().formatHex(from) + " in a payload at "
                            + Arrays.toString(path) + ", no such reference encoded for this evaluation: not translated");
                }
                renames.add(path);
            }
            int i = next.get(top);
            List<PlutusData> cs = kids.get(top);
            if (i < cs.size()) {
                next.set(top, i + 1);
                PlutusData c = cs.get(i);
                nodes.add(c);
                kids.add(children(c));
                next.add(0);
                keyed.add(keyed.get(top) || (node instanceof PlutusData.MapData && i % 2 == 0));
            } else {
                nodes.remove(top);
                kids.remove(top);
                next.remove(top);
                keyed.remove(top);
            }
        }
        PlutusData out = payload;
        for (int[] path : renames) {
            var chain = new ArrayList<PlutusData>(path.length + 1);
            PlutusData at = out;
            chain.add(at);
            for (int step : path) {
                at = children(at).get(step);
                chain.add(at);
            }
            PlutusData x = new PlutusData.BytesData(to.clone());
            for (int k = path.length - 1; k >= 0; k--) x = withChild(chain.get(k), path[k], x);
            out = x;
        }
        for (int[] path : wires) {
            var chain = new ArrayList<PlutusData>(path.length + 1);
            PlutusData at = out;
            chain.add(at);
            for (int step : path) {
                at = children(at).get(step);
                chain.add(at);
            }
            // As the runtime writes a Value for the other script: the policy renamed, the value in ledger order (one out of
            // ledger order naming the script is refused, never re-sorted).
            PlutusData x = ScriptContexts.renamedWireValue(at, from, to);
            for (int k = path.length - 1; k >= 0; k--) x = withChild(chain.get(k), path[k], x);
            out = x;
        }
        return out;
    }

    /** Pops the top node if it has no further child, else pushes nothing (the walk continues at its next child). */
    private static void advance(List<PlutusData> nodes, List<List<PlutusData>> kids, List<Integer> next, List<Boolean> keyed) {
        int top = nodes.size() - 1;
        if (next.get(top) < kids.get(top).size()) return;
        nodes.remove(top);
        kids.remove(top);
        next.remove(top);
        keyed.remove(top);
    }

    /**
     * #245 r4 C117: the bound wire value (its path in the payload) the occurrence at {@code path} is inside, or null: a
     * reference's root followed by one of its wires is a prefix of {@code path}, the root's node equals the reference's
     * value, and the node at the wire is a wire value.
     */
    private static int[] wireAt(List<PlutusData> nodes, int[] path, List<OwnRef> refs) {
        for (OwnRef r : refs) {
            int[] root = r.site().root();
            if (root.length > path.length || !Arrays.equals(root, Arrays.copyOf(path, root.length))) continue;
            for (int[] w : r.wires()) {
                int len = root.length + w.length;
                if (len > path.length || !Arrays.equals(w, Arrays.copyOfRange(path, root.length, len))) continue;
                // A policy only (a key of the value's outer map): a token name naming the script is refused below.
                if (path.length == len + 1 && path[len] % 2 == 0 && r.value().equals(nodes.get(root.length)) && isWire(nodes.get(len))) {
                    return Arrays.copyOf(path, len);
                }
            }
        }
        return null;
    }

    private static boolean isWire(PlutusData d) {
        return d instanceof PlutusData.MapData m && m.entries().stream().allMatch(e -> e.key() instanceof PlutusData.BytesData
                && e.value() instanceof PlutusData.MapData inner && inner.entries().stream()
                .allMatch(n -> n.key() instanceof PlutusData.BytesData && n.value() instanceof PlutusData.IntData));
    }

    /**
     * #245 r4 C115: whether the occurrence at {@code path} (its ancestors {@code nodes}, root first) is one of {@code refs}
     * (those bound to this payload): the occurrence's path is exactly a reference's root followed by one of its paths, and
     * the node at that root equals the reference's encoded value. An equal value at another root, or an equal subtree of
     * the same value at another path, is not.
     */
    private static boolean declared(List<PlutusData> nodes, int[] path, List<OwnRef> refs) {
        for (OwnRef r : refs) {
            int[] root = r.site().root();
            if (root.length > path.length || !Arrays.equals(root, Arrays.copyOf(path, root.length))) continue;
            for (int[] p : r.paths()) {
                if (root.length + p.length != path.length) continue;
                if (!Arrays.equals(p, Arrays.copyOfRange(path, root.length, path.length))) continue;
                if (r.value().equals(nodes.get(root.length))) return true;
            }
        }
        return false;
    }

    /**
     * The observer's translation of a context built for the JuLC script ({@code from}) to the script whose hash is
     * {@code to}: {@link ScriptContexts#retarget} at the ledger's typed positions, then {@link #ownScript} at the
     * evaluation's bound references {@code refs} (the one path every leg evaluation takes, tested by AikenLegOwnScriptTest).
     * #245 r4 C117: the runtime's positions (an Approvals' policies, a wire value's) are bound references too: the encoder
     * declares them where it writes them (the approver's withdrawal, the call's own redeemer), so an Approvals-shaped or a
     * Value-shaped payload anywhere else is never renamed by its shape. #262 (M4): the map verifier's claims are renamed at
     * their typed position first ({@link #withClaimsRenamed}: each claim's policy, field 0, in the MapVerifier's MapClaims
     * redeemer), as the ledger's positions are; any other mention of the script in a payload is still bound or refused.
     */
    static PlutusData forBuild(PlutusData context, byte[] from, byte[] to, OwnRefs refs) {
        return ownScript(withClaimsRenamed(ScriptContexts.retarget(context, from, to), from, to), from, to, refs);
    }

    /**
     * {@code context} with {@code f} applied to each opaque payload, exactly {@link ScriptContexts#OPAQUE}'s positions: the
     * script's redeemer, the redeemer map's values, the datum map's values, each inline datum's payload (inputs, reference
     * inputs, outputs) and the spending script info's datum payload. A context already validated (retargeted).
     */
    static PlutusData mapOpaque(PlutusData context, java.util.function.UnaryOperator<PlutusData> f) {
        return mapOpaqueAt(context, (where, d) -> f.apply(d));
    }

    /** {@link #mapOpaque} with each payload's place ({@link Payload}; #245 r4 C115). */
    static PlutusData mapOpaqueAt(PlutusData context, java.util.function.BiFunction<Payload, PlutusData, PlutusData> f) {
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var t = new ArrayList<>(info.fields());
        String[] inKinds = {"input", "reference"};
        for (int i : new int[]{0, 1}) {
            var xs = ((PlutusData.ListData) t.get(i)).items();
            var ys = new ArrayList<PlutusData>(xs.size());
            for (int k = 0; k < xs.size(); k++) {
                var c = (PlutusData.ConstrData) xs.get(k);
                var where = new Payload(inKinds[i], k, c.fields().get(0));
                ys.add(new PlutusData.ConstrData(c.constructorTag(), List.of(c.fields().get(0), inlineDatum(c.fields().get(1), d -> f.apply(where, d)))));
            }
            t.set(i, new PlutusData.ListData(ys));
        }
        var os = ((PlutusData.ListData) t.get(2)).items();
        var ys = new ArrayList<PlutusData>(os.size());
        for (int k = 0; k < os.size(); k++) {
            var where = new Payload("output", k, null);
            ys.add(inlineDatum(os.get(k), d -> f.apply(where, d)));
        }
        t.set(2, new PlutusData.ListData(ys));
        String[] mapKinds = {"redeemers", "datums"};
        for (int i : new int[]{9, 10}) {
            var es = ((PlutusData.MapData) t.get(i)).entries();
            var zs = new ArrayList<PlutusData.Pair>(es.size());
            for (int k = 0; k < es.size(); k++) zs.add(new PlutusData.Pair(es.get(k).key(), f.apply(new Payload(mapKinds[i - 9], k, es.get(k).key()), es.get(k).value())));
            t.set(i, new PlutusData.MapData(zs));
        }
        PlutusData si = sc.fields().get(2);
        if (si instanceof PlutusData.ConstrData c && c.constructorTag().intValueExact() == 1 && c.fields().size() == 2
                && c.fields().get(1) instanceof PlutusData.ConstrData m && m.constructorTag().intValueExact() == 0 && m.fields().size() == 1) {
            si = new PlutusData.ConstrData(c.constructorTag(), List.of(c.fields().get(0), new PlutusData.ConstrData(m.constructorTag(),
                    List.of(f.apply(new Payload("spending datum", 0, null), m.fields().get(0))))));
        }
        return new PlutusData.ConstrData(sc.constructorTag(), List.of(new PlutusData.ConstrData(info.constructorTag(), t),
                f.apply(new Payload("redeemer", 0, null), sc.fields().get(1)), si));
    }

    private static PlutusData inlineDatum(PlutusData txOut, java.util.function.UnaryOperator<PlutusData> f) {
        var o = (PlutusData.ConstrData) txOut;
        if (!(o.fields().get(2) instanceof PlutusData.ConstrData d) || d.constructorTag().intValueExact() != 2) return txOut;
        var fs = new ArrayList<>(o.fields());
        fs.set(2, new PlutusData.ConstrData(d.constructorTag(), List.of(f.apply(d.fields().get(0)))));
        return new PlutusData.ConstrData(o.constructorTag(), fs);
    }

    /** The contracts the current test attached (for {@link AikenLegMutants}' map of each contract's tests). */
    static final ThreadLocal<Set<String>> ATTACHED = new ThreadLocal<>();

    private static final Map<String, Script> SCRIPTS = new ConcurrentHashMap<>();

    /**
     * #234 D65 (ADR-0026 D6): the Aiken description {@code descriptionJson} of {@code contract} paired with the unapplied
     * script {@code cborHex} the leg loads ({@link org.julclang.state.runtime.ScriptPairing#check}): the description names
     * the Aiken backend and the script's hash. Returns that hash; a JuLC description, a missing or malformed hash, or another
     * script's is refused.
     */
    static String pairedHash(String contract, String descriptionJson, String cborHex) throws IOException {
        var x = new ObjectMapper().readTree(descriptionJson).path("x-joust");
        var o = org.julclang.state.runtime.ScriptPairing.onchain(contract, x.isMissingNode() ? null : x);
        if (!ContractSpec.AIKEN.equals(o.backend())) {
            throw new IllegalStateException(contract + ": the leg's description is not the Aiken build's (no x-joust.onchain): "
                    + descriptionFile(contract));
        }
        org.julclang.state.runtime.ScriptPairing.check(contract, x, cborHex);
        return o.scriptHash();
    }

    static boolean on() {
        return CLASSES != null && !CLASSES.isBlank();
    }

    /** M3c: whether the M3 legs are on ({@code aikenLegM3Test}: examples:dsl-aiken-m3's classes). */
    static boolean onM3() {
        return M3_CLASSES != null && !M3_CLASSES.isBlank();
    }

    /** Whether {@code f}'s accepted transactions meet the attack suite too: the leg is on and {@code f} has an Aiken leg. */
    static boolean attacks(FourWay f) {
        return on() && FourWay.PKG.equals(f.pkg) && BUILT.contains(f.name);
    }

    /**
     * #262 r12 (ADR-0026 D10 on M4): whether a refused call of {@code f} proposes its outcome without its failing check
     * (FourWay's InterpreterSkip proposal): the M2 leg's contracts ({@link #attacks}), and the M4 legs' (aikenLegM4Test and
     * the M4 mutation run; BigMap writes claimed, FourWay.proposalAfter). The attack suite stays the M2 leg's: on M4 it
     * waits for the M2+ harness (#245), as examples:dsl-aiken-m4 records.
     */
    static boolean proposals(FourWay f) {
        return attacks(f) || onM4() && FourWay.PKG.equals(f.pkg) && M4.contains(f.name);
    }

    /** The contract's Aiken script ({@code .plutus.json} beside its holder in dsl-aiken's classes), or null without one. */
    static Path scriptFile(String contract) {
        return classesOf(contract).resolve("META-INF/plutus/org/julclang/state/examples/dsl/" + contract + "Validator.plutus.json");
    }

    /**
     * Attaches the leg to {@code f}'s validator harness, when it is on and {@code f} is an M1 contract of examples/dsl, or
     * (M3c) when the M3 legs are on and {@code f} is an M3 contract.
     */
    static void attach(FourWay f) {
        boolean m3 = onM3() && FourWay.PKG.equals(f.pkg) && M3.contains(f.name);
        if (!m3 && (!on() || !FourWay.PKG.equals(f.pkg) || !BUILT.contains(f.name))) return;
        if (!Files.exists(scriptFile(f.name))) {
            throw new IllegalStateException("ADR-0026 Aiken leg: no Aiken script for " + f.name + " at " + scriptFile(f.name)
                    + " (examples:dsl-aiken was not built)");
        }
        String cborHex;
        try {
            cborHex = new ObjectMapper().readTree(Files.readString(scriptFile(f.name))).get("cborHex").asText();
            // #234 D65: the hand-off's script paired with the Aiken description the leg's coverage reads, before any params
            // or caching (a mutant's script, built later from its own source, is never paired with it).
            pairedHash(f.name, Files.readString(descriptionFile(f.name)), cborHex);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (m3 && NATIVE) observeNative(f.name, f.harness, f.spec, f.params == null ? null : f.java(f.params), cborHex);
        // #262 r12 (ruling 2): the M4 contracts' contexts are translated with the evaluation's typed own-script references
        // (forOther then ownScript: a state datum, a creation argument holding the own policy renamed, any other mention
        // refused). The M3 contracts keep their reviewed translation (successor pins, approvals, claims): applied there,
        // seven migration contexts (a V1 state's successor field naming the JuLC V2 hash, a V1 harness the leg does not
        // attach) would become untranslated, a change of M3's pinned untranslated list this round does not make.
        else if (m3) observeM3(f.name, f.harness, f.spec, f.params == null ? null : f.java(f.params), cborHex, M4.contains(f.name) ? f.own::active : null);
        else observe(f, cborHex, f.name, null);
    }

    /**
     * #253 C125: attaches the M3 leg to a harness an M3 attack or scenario test builds itself (not through {@link FourWay}):
     * every context it evaluates is evaluated on the contract's Aiken validator too, as {@link #attach} does. A no-op when
     * the M3 legs are off or the harness is no M3 contract's of examples/dsl. Returns {@code h}.
     */
    static <H extends StateHarness<?>> H leg(H h, Object javaParams) {
        Class<?> v = h.spec().validatorClass();
        if (!onM3() || v == null || !v.getPackageName().equals(FourWay.PKG) || !v.getSimpleName().endsWith("Validator")) return h;
        String name = v.getSimpleName().substring(0, v.getSimpleName().length() - "Validator".length());
        if (!M3.contains(name)) return h;
        String cborHex;
        try {
            cborHex = new ObjectMapper().readTree(Files.readString(scriptFile(name))).get("cborHex").asText();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (NATIVE) observeNative(name, h, h.spec(), javaParams, cborHex);
        else observeM3(name, h, h.spec(), javaParams, cborHex, null);
        return h;
    }

    /**
     * {@code StateHarness.of(spec, params)} ({@code params} null: none) with the M3 leg attached ({@link #leg}); outside the
     * M3 legs, exactly {@code StateHarness.of}.
     */
    @SuppressWarnings("unchecked")
    static <S> StateHarness<S> of(ContractSpec<S> spec, Object params) {
        // As FourWay's harness: in the traced M3 run, a JuLC script over the bound is applied for evaluation only (C126).
        return leg((StateHarness<S>) FourWay.harnessFor(spec.name(), spec, params), params);
    }

    /**
     * The evaluations inside {@link #refuseMore}: each a context the Aiken validator refused and the JuLC validator
     * accepted, in the named D12 refuse-more class.
     */
    static final List<String> REFUSE_MORE = java.util.Collections.synchronizedList(new ArrayList<>());
    private static final ThreadLocal<String> REFUSE_MORE_SCOPE = new ThreadLocal<>();

    /**
     * Runs {@code evaluation} with one D12 refuse-more class allowed (ADR-0026 D12, "Refusing more than JuLC": the class and
     * the vector named at the call, which a test states): inside, a context the Aiken validator refuses and the JuLC
     * validator accepts is recorded in {@link #REFUSE_MORE} instead of failing; the other direction (Aiken accepts what
     * JuLC refuses) still fails, and so does any trace difference. #253 V601, in the native pass ({@link #NATIVE}): the
     * harness is the Aiken build's, so a refusal is returned as null (the stated class, compared with the JuLC run's
     * record by {@link AikenLegM3NativeTest}); the test checks a non-null result as before.
     */
    static <T> T refuseMore(String d12Class, java.util.function.Supplier<T> evaluation) {
        String before = REFUSE_MORE_SCOPE.get();
        REFUSE_MORE_SCOPE.set(d12Class);
        try {
            T r = evaluation.get();
            return NATIVE && (r instanceof EvalResult e ? !e.isSuccess() : r instanceof StateHarness.Verdict v && !v.accepted()) ? null : r;
        } finally {
            REFUSE_MORE_SCOPE.set(before);
        }
    }

    /**
     * #253 r7 C333: whether an Aiken refusal inside an explicit D12 scope ({@link #refuseMore}) is the refuse-more one, by the
     * legs' shared entry condition ({@link org.julclang.state.testkit.RawI8#refuseMore}): the scope's class (its {@code D12
     * class} prefix) and the Aiken refusal at that class's entry. An explicit scope names no read, so a class-1/2 scope
     * has no entry key: untraced only, as every other class. A traced Aiken refusal names a later check: never refuse-more.
     */
    static boolean scopedRefusal(String scope, List<String> aikenTraces) {
        if (scope == null) return false;
        String k = scope.startsWith("D12 class 1/2") ? "1/2" : scope.startsWith("D12 class 4") ? "4" : scope.startsWith("D12 class 3") ? "3"
                : scope.startsWith("D12 class 2") ? "2" : null;
        if (k == null) return false;   // not a D12 class: never refuse-more
        return org.julclang.state.testkit.RawI8.refuseMore(new org.julclang.state.testkit.RawI8.Position(k, scope, "scope", null, 0), aikenTraces) != null;
    }

    /** The evaluations inside {@link #untracedRefusal}: both refused, Aiken untraced where JuLC traced, in the named class. */
    static final List<String> UNTRACED = java.util.Collections.synchronizedList(new ArrayList<>());
    private static final ThreadLocal<String> UNTRACED_SCOPE = new ThreadLocal<>();
    private static final ThreadLocal<List<String>> UNTRACED_JULC = new ThreadLocal<>();

    /**
     * Runs {@code evaluation} as one pinned row of ADR-0026 I8's exceptions (D12, "I8 exceptions": the crossed cases of the
     * refuse-more classes, where Aiken's typed decode refuses first, untraced, and JuLC refuses later with a key): inside,
     * a refusal by both with no Aiken trace and exactly JuLC's trace list {@code julcTraces} is recorded in
     * {@link #UNTRACED} instead of failing (#253 C131: pinned per build and vector, as AikenEmittedMigrateTest's crossed
     * rows); any other trace difference, any other JuLC trace list, and any verdict difference still fails.
     */
    static <T> T untracedRefusal(String i8Exception, List<String> julcTraces, java.util.function.Supplier<T> evaluation) {
        String before = UNTRACED_SCOPE.get();
        List<String> beforeTraces = UNTRACED_JULC.get();
        UNTRACED_SCOPE.set(i8Exception);
        UNTRACED_JULC.set(List.copyOf(julcTraces));
        try {
            return evaluation.get();
        } finally {
            UNTRACED_SCOPE.set(before);
            UNTRACED_JULC.set(beforeTraces);
        }
    }

    /** {@code StateHarness.of(spec)} with the M3 leg attached ({@link #leg}). */
    static <S> StateHarness<S> of(ContractSpec<S> spec) {
        return of(spec, null);
    }

    /**
     * M3c: an M3 contract's Aiken leg. As {@link #observe} (the same context, values in ledger order, the script's own hash
     * retargeted as {@link #forOther}, verdicts equal), and the complete trace lists equal on a refusal by both
     * ({@link #M3_TRACED}) and on an acceptance by both (#253 r5 C199). On an acceptance by both: the budgets
     * ({@link #M3_BUDGETS}), and rule 8 (#253, since 36104bcc): every edit of each distinct jointly accepted context of the arm (every base, RawBases, F56) in ledger order
     * ({@link RawContexts}, and {@link org.julclang.state.testkit.RawContextsExtra}'s families, #253 r5 C197), on both
     * validators, translated as {@link #forOther} (over M4 with the M4 edit families too, {@link #rawM4Variants}). The pinned M3-only
     * mutants run in examples:dsl-aiken's mutation run.
     */
    @SuppressWarnings({"rawtypes"})
    private static void observeM3(String contract, StateHarness<?> harness, ContractSpec spec, Object javaParams, String cborHex,
                                  java.util.function.Supplier<OwnRefs> ownRefs) {
        Script aiken = M3_TRACES ? evaluationOnly(spec, javaParams, cborHex) : script(spec, javaParams, cborHex);
        byte[] julcPolicy = harness.policy();
        if (Arrays.equals(julcPolicy, aiken.policy())) {
            throw new IllegalStateException(contract + ": the Aiken and the JuLC script have the same hash: the leg is not the Aiken build");
        }
        JULC_CONTRACTS.put(HexFormat.of().formatHex(julcPolicy), contract);
        harness.buildInLedgerOrder();   // #253 C187: contexts ordered where they are built; the observer never reorders one
        SCRIPT_NAMES.put(HexFormat.of().formatHex(julcPolicy), contract);
        PlutusData paramsData = javaParams == null ? null : javaParams instanceof PlutusData d ? d
                : org.julclang.clientlib.PlutusDataAdapter.fromClientLib(org.julclang.clientlib.PlutusDataAdapter.convert(javaParams));
        harness.observer((key, context, result) -> {
            // ADR-0026 D10 on M4 (#262 r12): a mutation run (AikenLegMutants, M4 mode) observes in its own record, as the M1/M2
            // observer does (observe); nothing of it reaches the leg's tallies, records or mismatches.
            // #262 r12: this evaluation's typed own-script references (a FourWay's; null for a harness a test builds itself).
            OwnRefs refs = ownRefs == null ? null : ownRefs.get();
            Mutant observing = MUTANT.get();
            if (observing != null) {
                observeM3Mutant(observing, contract, key, context, result, harness, spec, javaParams, paramsData, aiken, julcPolicy, refs);
                return;
            }
            observeM3Unmutated(contract, key, context, result, harness, spec, javaParams, paramsData, aiken, julcPolicy, refs);
        });
    }

    /**
     * ADR-0026 D10 on M4 (#262 r12): one evaluation of an M3/M4 contract in a mutation run ({@link AikenLegMutants} with the
     * M4 legs on), as {@link #observe}'s mutation branch: the mutant's script (or the unmutated one, in the baseline) on the
     * context as the leg translates it ({@link #forOther}); a kill is a verdict that differs from the JuLC validator's on
     * the observed context, or (traced) a refusal by both with different ordered trace classes; a group's members are
     * confirmed on a context the group accepts; rule 8's edits are deferred to {@link Mutant#runRaw}. Fail closed: counted
     * as started first and completed by the very last statement; any throwable is an observer error (a broken run), never a
     * kill.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void observeM3Mutant(Mutant mutant, String contract, String key, PlutusData julcContext, EvalResult j,
                                        StateHarness<?> harness, ContractSpec spec, Object javaParams, PlutusData paramsData,
                                        Script built, byte[] julcPolicy, OwnRefs refs) {
        mutant.started().incrementAndGet();
        try {
            Set<String> attached = ATTACHED.get();
            if (attached != null) attached.add(contract);
            Script aiken = !mutant.scripts().containsKey(contract) ? built
                    // Keyed by the params too (the unmutated build's hash): a test makes instances under other params.
                    : mutant.built().computeIfAbsent(contract + "@" + HexFormat.of().formatHex(built.policy()),
                            k -> build(spec, javaParams, mutant.scripts().get(contract)));
            Authorizations auth = authorizations(contract);
            PlutusData aikenContext;
            try {
                aikenContext = forOther(julcContext, julcPolicy, aiken.policy(), paramsData, auth, refs);
                residual(aikenContext, julcPolicy, "the Aiken context");
            } catch (IllegalArgumentException | ClassCastException | IndexOutOfBoundsException untranslatable) {
                String armName;
                try {
                    armName = arm(contract, key, julcContext);
                } catch (RuntimeException e) {
                    armName = key + " (no arm: " + e.getMessage() + ")";
                }
                mutant.untranslated().add(new org.julclang.state.testkit.Untranslated.Skip(contract, testName(), armName, RUN.incrementAndGet(),
                        String.valueOf(untranslatable.getMessage())));
                mutant.completed().incrementAndGet();
                return;
            }
            EvalResult a = ValidatorTest.evaluate(aiken.program(), aikenContext);
            int[] e = mutant.evaluated().computeIfAbsent(contract, k -> new int[1]);
            synchronized (e) {
                e[0]++;
            }
            if (a.isSuccess() != j.isSuccess()) {
                // #234 r16 C202: the harness's id of this evaluation, the only one a verdict assertion may be explained by.
                mutant.disagreements().add(StateHarness.observation());
                mutant.mismatches().add(contract + " " + key + ": Aiken " + (a.isSuccess() ? "accepts" : "refuses") + ", JuLC "
                        + (j.isSuccess() ? "accepts" : "refuses") + " (" + testName() + (VECTOR.get() == null ? "" : ", vector " + VECTOR.get()) + ")");
                if (a.isSuccess() && !mutant.allBut().isEmpty() && mutant.scripts().containsKey(contract)) {
                    confirm(mutant, spec, javaParams, p -> forOther(julcContext, julcPolicy, p, paramsData, auth, refs), contract + " " + key);
                }
            } else if (!a.isSuccess()) {
                // Both refuse with the same key: a same-key vector (REDECODE); every build keeps the require keys (D7).
                String at = lastTrace(a), jt = lastTrace(j);
                if (at != null && jt != null && traceClass(at).equals(traceClass(jt))) mutant.sameKeys().add(traceClass(at));
                if (at == null && jt == null && VECTOR.get() != null) mutant.sameKeys().add("(untraced) " + VECTOR.get());
                // A trace kill (I8), traced runs: both refuse with different ordered trace lists (#245 r2 C96: the whole list).
                if (TRACES && !classes(a.traces()).equals(classes(j.traces()))) {
                    mutant.traces().add(contract + " " + key + ": Aiken traces " + at + ", JuLC " + jt + " (Aiken's traces: " + a.traces() + ")");
                }
            }
            // Rule 8's edits as the mutant's vectors (ADR-0026 D10, r6), one base per arm and ledger slot, on a context the JuLC
            // validator accepts that the ledger could hold, built in ledger order.
            if (RAW && j.isSuccess() && mutant.scripts().containsKey(contract) && builtInLedgerOrder(julcContext) && ledgerQuantities(julcContext)) {
                String arm = arm(contract, key, julcContext);
                Program jp = harness.program();
                var description = description(contract, null);
                String off = org.julclang.state.testkit.LedgerShape.offLedger(description, julcContext);
                if (mutant.rawDone().add(org.julclang.state.testkit.LedgerShape.mutationSlot(arm, off))) {
                    mutant.rawPending().add(() -> raw(contract, arm, aiken, built, jp, julcContext, julcPolicy, mutant, spec, javaParams,
                            p -> forOther(julcContext, julcPolicy, p, paramsData, auth, refs), rawArm(contract, paramsData, julcContext, harness.outputVerifierHash()),
                            org.julclang.state.testkit.RawI8.Inventory.NONE, true, kinds(contract), off, description));
                }
            }
            mutant.completed().incrementAndGet();   // the very last statement: all processing succeeded
        } catch (Throwable x) {
            failed(mutant.observerErrors(), x, () -> contract + " " + key);   // broken, never a kill
        }
    }

    /** M3c's unmutated observation (the leg's tallies, records, budgets and rule 8), {@link #observeM3}'s body. */
    @SuppressWarnings({"rawtypes"})
    private static void observeM3Unmutated(String contract, String key, PlutusData context, EvalResult result, StateHarness<?> harness,
                                           ContractSpec spec, Object javaParams, PlutusData paramsData, Script aiken, byte[] julcPolicy,
                                           OwnRefs refs) {
        broken(contract, key, () -> {
            // #253 C187: the context as observed (the harness builds it in ledger order, buildInLedgerOrder): never reordered or
            // repaired here, before or after the translation.
            PlutusData julcContext = context;
            boolean ordered = builtInLedgerOrder(context);
            EvalResult j = result;
            // #253 V601: the JuLC run's record, which the native pass compares with the Aiken build's on its own transaction.
            var julcRecord = record(contract, key, harness.program(), julcPolicy, julcContext, j, paramsData, false);
            int position = (Integer) julcRecord.get("index");
            PlutusData aikenContext;
            try {
                aikenContext = forOther(julcContext, julcPolicy, aiken.policy(), paramsData, authorizations(contract), refs);
            } catch (IllegalArgumentException | ClassCastException | IndexOutOfBoundsException untranslatable) {
                // #253 C184 (m1d C184): a malformed shape anywhere the translation reads is a refusal to translate too.
                // #253 V605, V602: a context retarget refuses (a position not renamed names the script, or a value out of ledger
                // order names it) is not guessed: the native pass alone compares it.
                // #253 C136: each with its test, its position there (the native pass's record index), its purpose and the reason.
                M3_UNTRANSLATED.computeIfAbsent(contract, k -> java.util.Collections.synchronizedList(new ArrayList<>()))
                        .add(currentTest + " #" + position + " " + maskedKey(key) + " (" + purposeName(julcContext) + "): " + hashesMasked(untranslatable.getMessage()));
                // #253 C141: the record carries it, so the native pass keeps it in parity coverage but never takes it as
                // kill evidence.
                // #253 V615: its value edits too, so none of them is kill evidence either.
                markUntranslated(julcRecord);
                return null;
            }
            EvalResult a = ValidatorTest.evaluate(aiken.program(), aikenContext);
            int[] t = TALLY.computeIfAbsent(contract, k -> new int[4]);
            synchronized (t) {
                t[0]++;
                t[a.isSuccess() ? 1 : 2]++;
                if (!ordered) t[3]++;
            }
            String problem = null;
            // #253 V614: j is the evaluated result itself (the observer no longer reorders), so no ordering branch here.
            if (!a.isSuccess() && j.isSuccess() && scopedRefusal(REFUSE_MORE_SCOPE.get(), a.traces())) {
                // An explicit D12 refuse-more class around the evaluation (refuseMore): Aiken refuses, JuLC accepts. #253 r7
                // C333: at the class's entry only (the shared entry condition); a traced Aiken refusal falls through.
                REFUSE_MORE.add(contract + " " + key + ": " + REFUSE_MORE_SCOPE.get() + " (Aiken traces " + a.traces() + ")");
            } else if (a.isSuccess() != j.isSuccess()) {
                problem = contract + " " + key + ": the Aiken validator " + (a.isSuccess() ? "ACCEPTS" : "refuses")
                        + " what the JuLC validator " + (j.isSuccess() ? "accepts" : "refuses") + " (Aiken traces " + a.traces()
                        + ", JuLC traces " + j.traces() + ")";
                if (DUMP != null) dump(contract, key, julcContext, julcPolicy, aiken.policy(), paramsData, authorizations(contract));
            } else if (!a.isSuccess()) {
                List<String> at = traces(a), jt = traces(j);
                // #253 C122 (with #245 C85): this call's refusals, for FourWay.jvmKeyParity (the JVM's require key against
                // both validators', in both builds), as the M1/M2 observer records them.
                List<String> refusals = REFUSALS.get();
                if (refusals != null) refusals.add(at.isEmpty() ? "\u0000untraced" : traceClass(at.get(at.size() - 1)));
                List<List<String>> pairs = REFUSAL_TRACES.get();
                if (pairs != null) {
                    pairs.add(List.copyOf(at));
                    pairs.add(List.copyOf(jt));
                }
                if (!at.equals(jt) && at.isEmpty() && UNTRACED_SCOPE.get() != null && jt.equals(UNTRACED_JULC.get())) {
                    // A pinned I8 exception around the evaluation (untracedRefusal): both refuse, Aiken untraced, JuLC's
                    // trace list exactly the pinned one.
                    UNTRACED.add(contract + " " + key + ": " + UNTRACED_SCOPE.get() + " (JuLC traces " + jt + ")");
                } else if (!at.equals(jt)) {
                    problem = contract + " " + key + ": both refuse, with different trace lists (Aiken " + at + ", JuLC " + jt + ")";
                } else {
                    int[] c = M3_TRACED.computeIfAbsent(contract, k -> new int[3]);
                    synchronized (c) {
                        c[0]++;
                        if (at.isEmpty()) c[2]++;
                    }
                }
            } else if (acceptedTraces(contract + " " + key, traces(a), traces(j)) != null) {
                // #253 r5 C199: an acceptance by both with different complete trace lists (a trace only one build emits).
                problem = acceptedTraces(contract + " " + key, traces(a), traces(j));
            } else {
                String arm = arm(contract, key, julcContext);
                var ju = consumed(j);
                var au = consumed(a);
                M3_BUDGETS.merge(arm, new long[]{ju.cpuSteps(), au.cpuSteps(), ju.memoryUnits(), au.memoryUnits()}, AikenLeg::eachMax);
                // #253, ADR-0026 D10 rule 8 over M3: every distinct context both accept (one the ledger could hold) is a base,
                // edited by RawContexts; both validators evaluate every edit, translated as the leg translates (forOther).
                // #245 r7: a context the ledger could not hold (an own-policy token the policy cannot mint) is no base: each
                // distinct one is an off-ledger base of the arm, compared on verdicts only.
                boolean ledger = RAW && ordered && ledgerQuantities(julcContext);
                if (RAW && ordered && !ledger) {
                    var nk = org.julclang.state.testkit.DataKey.of(julcContext);
                    NEGATIVE_QUANTITY.get(M4.contains(contract) ? "m4" : "m3").add(nk);   // #253 r8 F63
                    if (M4.contains(contract)) NEGATIVE_QUANTITY_WHERE.putIfAbsent(nk, contract + " " + key + " in " + (scenario().isEmpty() ? testOf(currentTest) : scenario()));
                }
                String off = ledger ? org.julclang.state.testkit.LedgerShape.offLedger(description(contract, null), julcContext) : null;
                if (ledger) MINT_DESCRIPTIONS.putIfAbsent(contract, description(contract, null));
                if (ledger && off == null) baseCandidate(arm, julcContext);   // F56
                // F56 (the coordinator's ruling): every distinct jointly accepted context of the arm is a base (RawBases).
                // #245 r8 C234: every name an off-ledger context excludes is collected, taken or not.
                var excluded = off == null ? List.<String>of()
                        : org.julclang.state.testkit.LedgerShape.unmintableNames(description(contract, null), julcContext);
                if (off != null) OFF_LEDGER.exclude(contract, excluded);
                if (ledger && (off == null ? RAW_BASES.take(arm, julcContext) : OFF_LEDGER.take(contract, arm, julcContext, off, excluded))) {
                    (off == null ? RAW_DONE : OFF_LEDGER_DONE).add(arm);
                    Authorizations auth = authorizations(contract);
                    long t0 = System.nanoTime();
                    // #253 r7 C334: a stakeSelf contract's base carries its eligible vectors to the native replay.
                    if (spec.stakeSelf()) RAW_EXPORT.set(new RawExport(julcRecord, paramsData));
                    try {
                        raw(contract, arm, aiken, aiken, harness.program(), julcContext, julcPolicy, null, spec, javaParams,
                                p -> forOther(julcContext, julcPolicy, p, paramsData, auth, refs),
                                rawArm(contract, paramsData, julcContext, harness.outputVerifierHash()),
                                rawInventory(contract, harness.program(), julcContext), true, kinds(contract), off, description(contract, null));
                    } finally {
                        RAW_EXPORT.remove();
                    }
                    if (off == null) RAW_NANOS.merge(arm, new long[]{System.nanoTime() - t0}, (x, y) -> new long[]{x[0] + y[0]});
                    M3_RAW_CONTRACTS.add(contract);
                }
            }
            // A disagreement is recorded (the summary fails on it) and thrown outside the processing boundary (m1d
            // 21f90e7d, C197): nothing inside it is exempt.
            if (problem != null) MISMATCHES.add(problem);
            return problem;
        });
    }

    /** #253 r7 C334: the JuLC record of the base rule 8 is editing (M3, unmutated), and its params. */
    record RawExport(Map<String, Object> record, PlutusData params) { }

    private static final ThreadLocal<RawExport> RAW_EXPORT = new ThreadLocal<>();

    /** #253: the M3 contracts rule 8 edited (every jointly accepted base of each arm). */
    static final Set<String> M3_RAW_CONTRACTS = ConcurrentHashMap.newKeySet();

    /** #253 C129: each figure's own maximum. */
    static long[] eachMax(long[] x, long[] y) {
        long[] m = new long[x.length];
        for (int i = 0; i < x.length; i++) m[i] = Math.max(x[i], y[i]);
        return m;
    }

    /** The OutputVerifier's hash (JOUST's shared verifier of sends and deposits, ADR-0007 D5). */
    static final byte[] OUTPUT_VERIFIER = hashOf(org.julclang.state.verifier.OutputVerifier.class);
    /** The MapVerifier's hash (JOUST's shared verifier of MerkleMap claims, ADR-0002 D9; ADR-0026 M4 reads it by hash). */
    static final byte[] MAP_VERIFIER = hashOf(org.julclang.state.verifier.MapVerifier.class);

    private static byte[] hashOf(Class<?> validator) {
        try {
            return org.julclang.state.runtime.ValidatorScripts.load(validator).getScriptHash();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * M3c: {@code julcContext} (a context built for the script {@code from}) as JOUST's runtime would build the same
     * transaction for the script {@code to}: {@link ScriptContexts#retarget}'s ledger positions, then the redeemer positions
     * the runtime fills from the script's hash, each only in the redeemer of the script whose runtime role reads it (#253
     * C124); nothing else in any redeemer or datum is touched:
     * <ul>
     *   <li>the OutputVerifier's redeemer (the redeemer of its zero withdrawal, {@link #OUTPUT_VERIFIER}): the {@code by} of
     *   each send claim and deposit claim ({@code OutputClaims(claims, deposits)}, field 1 of each) that is
     *   {@code reward_ref(from)} = {@code TxOutRef(blake2b_256(from), -1)}, the claims of a purpose without an own input (a
     *   withdraw handler's sends, ADR-0010 with ADR-0007 D5); a memo or any other field is user data;</li>
     *   <li>a governor's redeemer (the redeemer of a zero withdrawal by a script credential the contract reads, #253 C133:
     *   at a position its {@code authorized} declarations name ({@link #authorizations}): a params field, as
     *   {@code authorized params.gov} reads it, or a field of its state or of an owned object in an input at its own address,
     *   as an owned object's {@code authorized guard} reads it; a script credential anywhere else is no governor): read as {@code authorized} reads it (any constructor; field 0 a list; of each
     *   element, field 0 the policy and field 1 the target; no tag or field count checked), each approval's policy when it
     *   is {@code from}, and, independently of the policy (#253 C120), its target when it is an own purpose's target
     *   ({@code blake2b_224} of the script info of a purpose of the script: the redeemer map's and the context's own); a
     *   thread token or any other target, the action and any extra field stay.</li>
     * </ul>
     * (#245's ScriptContexts.retargetWithRuntime has related rules for M2: an Approvals' policy and a call redeemer's
     * top-level wire values. The two are to be one rule set after the merge.)
     * <p>
     * #253 V601: the native pass ({@link #NATIVE}, {@link AikenLegM3NativeTest}) is the authoritative comparison; this
     * translation serves the leg (the budgets, and after #245 rule 8's edits, which only a translation reaches). Its limits:
     * a target of an own purpose the transaction does not carry is a hash of a hash and cannot be recognised (it stays); a
     * context {@link ScriptContexts#retarget} refuses (a ledger position it does not rename names the script, or a value out
     * of ledger order names it) is skipped by the leg and recorded ({@link #M3_UNTRANSLATED}), never guessed.
     */
    /**
     * #262 r12: {@link #forOther}, then the evaluation's typed own-script references renamed in the opaque payloads as the
     * M1/M2 leg renames them ({@link #ownScript}): a state datum, a redeemer argument, a wire value that holds this
     * contract's own policy by provenance (FourWay's ownPolicy, a script credential of the own hash, a typed Value naming
     * the policy) becomes the other build's policy; any other mention of the other build's hash in a payload (an equal
     * byte string without that provenance) refuses the translation (untranslated, never guessed), and a foreign policy is
     * never touched (only bytes equal to {@code from} are candidates). {@code refs} null: a harness a test builds itself
     * (no provenance known), translated as before.
     */
    static PlutusData forOther(PlutusData julcContext, byte[] from, byte[] to, PlutusData params, Authorizations auth, OwnRefs refs) {
        PlutusData out = forOther(julcContext, from, to, params, auth);
        return refs == null ? out : ownScript(out, from, to, refs);
    }

    static PlutusData forOther(PlutusData julcContext, byte[] from, byte[] to, PlutusData params, Authorizations auth) {
        PlutusData context = ScriptContexts.retarget(julcContext, from, to);
        if (Arrays.equals(from, to)) return context;
        var julcSc = (PlutusData.ConstrData) julcContext;
        var sc = (PlutusData.ConstrData) context;
        var julcInfo = (PlutusData.ConstrData) julcSc.fields().get(0);
        var otherInfo = (PlutusData.ConstrData) sc.fields().get(0);
        // Own purposes' targets: the purposes retarget renamed (the redeemer map's keys, and the context's own script info).
        var targets = new java.util.HashMap<String, byte[]>();
        var julcKeys = ((PlutusData.MapData) julcInfo.fields().get(9)).entries();
        var otherKeys = ((PlutusData.MapData) otherInfo.fields().get(9)).entries();
        for (int i = 0; i < julcKeys.size(); i++) {
            var k = (PlutusData.ConstrData) julcKeys.get(i).key();
            if (k.constructorTag().compareTo(BigInteger.TWO) >= 0 && !same(k, otherKeys.get(i).key())) targets.put(HexFormat.of().formatHex(purposeTarget(k)), purposeTarget(otherKeys.get(i).key()));
        }
        PlutusData julcSi = julcSc.fields().get(2), otherSi = sc.fields().get(2);
        if (((PlutusData.ConstrData) julcSi).constructorTag().compareTo(BigInteger.TWO) >= 0 && !same(julcSi, otherSi)) targets.put(HexFormat.of().formatHex(purposeTarget(julcSi)), purposeTarget(otherSi));
        Set<String> governors = governors(julcInfo, julcSc.fields().get(2), julcSc.fields().get(1), params, from, auth);
        governors.remove(HexFormat.of().formatHex(from));
        governors.remove(HexFormat.of().formatHex(OUTPUT_VERIFIER));
        String ov = HexFormat.of().formatHex(OUTPUT_VERIFIER);
        var fs = new ArrayList<>(otherInfo.fields());
        var entries = new ArrayList<PlutusData.Pair>();
        for (var p : otherKeys) {
            String w = withdrawingScript(p.key());
            PlutusData v = p.value();
            if (ov.equals(w)) v = outputClaims(v, rewardRef(from), rewardRef(to));
            else if (HexFormat.of().formatHex(MAP_VERIFIER).equals(w)) v = mapClaims(v, from, to);
            else if (w != null && governors.contains(w)) v = approvals(v, from, to, targets);
            entries.add(new PlutusData.Pair(p.key(), v));
        }
        fs.set(9, new PlutusData.MapData(entries));
        Map<String, Integer> pins = successorFields();
        successorPins(julcInfo.fields(), fs, from, to, pins);
        PlutusData scriptInfo = spendingDatumPins(julcInfo.fields().get(0), fs.get(0), sc.fields().get(2), from, pins);
        // The script's own redeemer is neither the OutputVerifier's nor a governor's (a governor is never the own script).
        return new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, fs), sc.fields().get(1), scriptInfo));
    }

    /**
     * The successor pins (ADR-0011 D4, a migration's {@code migrates to <field>}): a migrating contract's state names its
     * successor's policy in that field, as its admin set it. For the other script, the same transaction's states name the
     * other script: in each input, reference input and output at the address of a contract with a successor field
     * ({@code fields}: its JuLC script's hash to the field's index), that field when it is {@code from} becomes {@code to}
     * (#253 r1: CounterV1's A43 vector, whose successor is its own policy, and TallyV2's adoption, whose predecessor's
     * successor is TallyV2). {@code julc} is the JuLC context's TxInfo fields (addresses as built), {@code other} the
     * other script's (edited in place, same positions).
     */
    static void successorPins(List<PlutusData> julc, List<PlutusData> other, byte[] from, byte[] to, Map<String, Integer> fields) {
        if (fields.isEmpty()) return;
        for (int i : new int[]{0, 1, 2}) {
            var js = ((PlutusData.ListData) julc.get(i)).items();
            var os = new ArrayList<>(((PlutusData.ListData) other.get(i)).items());
            for (int n = 0; n < js.size(); n++) {
                var jOut = (PlutusData.ConstrData) (i == 2 ? js.get(n) : ((PlutusData.ConstrData) js.get(n)).fields().get(1));
                String at = scriptAddress(jOut.fields().get(0));
                Integer k = at == null ? null : fields.get(at);
                if (k == null) continue;
                var o = (PlutusData.ConstrData) os.get(n);
                var oOut = (PlutusData.ConstrData) (i == 2 ? o : o.fields().get(1));
                if (!(oOut.fields().get(2) instanceof PlutusData.ConstrData od && tagIs(od, 2)
                        && od.fields().get(0) instanceof PlutusData.ConstrData state && state.fields().size() > k
                        && state.fields().get(k) instanceof PlutusData.BytesData b && Arrays.equals(b.value(), from))) continue;
                var sf = new ArrayList<>(state.fields());
                sf.set(k, PlutusData.bytes(to));
                var of = new ArrayList<>(oOut.fields());
                of.set(2, new PlutusData.ConstrData(2, List.of(new PlutusData.ConstrData(state.constructorTag(), sf))));
                PlutusData edited = new PlutusData.ConstrData(oOut.constructorTag(), of);
                os.set(n, i == 2 ? edited : new PlutusData.ConstrData(o.constructorTag(), List.of(o.fields().get(0), edited)));
            }
            other.set(i, new PlutusData.ListData(os));
        }
    }

    /**
     * #253 C134: a spending script info ({@code Constr 1 [ref, Some datum]}) carries the spent input's datum, which
     * {@link #successorPins} renamed in the input: the script info's copy is the other script's input's datum, matched by the
     * input reference ({@code julcInputs}' and {@code otherInputs}' same position), when it is the JuLC input's inline datum.
     * A copy that names {@code from} at a successor field and is not that input's datum (no such input, no inline datum, or
     * another datum) is not translated faithfully: refused ({@link IllegalArgumentException}, recorded by the leg).
     */
    static PlutusData spendingDatumPins(PlutusData julcInputs, PlutusData otherInputs, PlutusData scriptInfo, byte[] from, Map<String, Integer> fields) {
        if (fields.isEmpty() || !(scriptInfo instanceof PlutusData.ConstrData si && tagIs(si, 1) && si.fields().size() == 2
                && si.fields().get(1) instanceof PlutusData.ConstrData some && tagIs(some, 0) && some.fields().size() == 1)) return scriptInfo;
        PlutusData datum = some.fields().get(0);
        var js = ((PlutusData.ListData) julcInputs).items();
        for (int n = 0; n < js.size(); n++) {
            var in = (PlutusData.ConstrData) js.get(n);
            if (!same(in.fields().get(0), si.fields().get(0))) continue;
            var jOut = (PlutusData.ConstrData) in.fields().get(1);
            if (jOut.fields().get(2) instanceof PlutusData.ConstrData jd && tagIs(jd, 2)) {
                var oOut = (PlutusData.ConstrData) ((PlutusData.ConstrData) ((PlutusData.ListData) otherInputs).items().get(n)).fields().get(1);
                PlutusData renamed = ((PlutusData.ConstrData) oOut.fields().get(2)).fields().get(0);
                if (same(jd.fields().get(0), datum)) {
                    return same(renamed, datum) ? scriptInfo : new PlutusData.ConstrData(1, List.of(si.fields().get(0), PlutusData.constr(0, renamed)));
                }
                // #253 C140: a supplied datum that differs from the resolved one must still differ after the translation
                // (the resolved datum's pin renamed to the supplied value would make a forged argument consistent).
                if (same(renamed, datum)) {
                    throw new IllegalArgumentException("not translated: the spending script info's datum differs from the spent input's"
                            + " and would equal it after the translation");
                }
            }
            break;
        }
        for (int k : new java.util.TreeSet<>(fields.values())) {
            if (datum instanceof PlutusData.ConstrData state && state.fields().size() > k
                    && state.fields().get(k) instanceof PlutusData.BytesData b && Arrays.equals(b.value(), from)) {
                throw new IllegalArgumentException("not translated: the spending script info's datum names the script at a successor field"
                        + " and is not the spent input's inline datum");
            }
        }
        return scriptInfo;
    }

    /** The hash (hex) of an address's script payment credential, else null. */
    static String scriptAddress(PlutusData address) {
        if (address instanceof PlutusData.ConstrData a && a.fields().get(0) instanceof PlutusData.ConstrData c && tagIs(c, 1)
                && c.fields().get(0) instanceof PlutusData.BytesData b) return HexFormat.of().formatHex(b.value());
        return null;
    }

    /** The JuLC scripts of the M3 contracts the legs attached (hash hex to contract), registered as each attaches. */
    static final Map<String, String> JULC_CONTRACTS = new ConcurrentHashMap<>();

    /** Per attached contract's JuLC script hash: its state's successor field index, for the contracts that migrate. */
    static Map<String, Integer> successorFields() {
        var out = new java.util.HashMap<String, Integer>();
        JULC_CONTRACTS.forEach((h, c) -> {
            Integer k = SUCCESSOR_FIELD.computeIfAbsent(c, AikenLeg::successorField);
            if (k >= 0) out.put(h, k);
        });
        return out;
    }

    private static final Map<String, Integer> SUCCESSOR_FIELD = new ConcurrentHashMap<>();

    /** The index in the contract's state of the field its migration names ({@code policies.migrateTo}), or -1. */
    static int successorField(String contract) {
        try {
            var d = new ObjectMapper().readTree(Files.readString(descriptionFile(contract)));
            String field = null;
            for (var a : d.path("x-joust").path("actions")) {
                var m = a.path("policies").path("migrateTo");
                if (m.isTextual()) field = m.asText();
            }
            if (field == null) return -1;
            var state = d.path("definitions").path(FourWay.PKG + "." + contract + ".State").path("anyOf");
            if (state.size() != 1) throw new IllegalStateException(contract + ": a migrating state of " + state.size() + " constructors");
            var fs = state.get(0).path("fields");
            for (int i = 0; i < fs.size(); i++) if (field.equals(fs.get(i).path("title").asText())) return i;
            throw new IllegalStateException(contract + ": no state field " + field);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The hash (hex) of the script a purpose withdraws for ({@code Rewarding(Script(h))}), else null. */
    static String withdrawingScript(PlutusData purpose) {
        if (purpose instanceof PlutusData.ConstrData p && tagIs(p, 2) && p.fields().size() == 1
                && p.fields().get(0) instanceof PlutusData.ConstrData c && tagIs(c, 1) && c.fields().size() == 1
                && c.fields().get(0) instanceof PlutusData.BytesData b) return HexFormat.of().formatHex(b.value());
        return null;
    }

    /**
     * #253 C133, C139: where a contract reads a governor, from its description's {@code authorizedBy} declarations, each with
     * the call it belongs to ({@link Selector}: the call's purpose and redeemer constructor). {@code params.x} is the params'
     * field {@code x}; a bare {@code x} is the field {@code x} of the call's owned type ({@code owned}), else of the state,
     * read from the datum of the input the call spends, matched by the datum's shape (a validator datum carrying the owned
     * record, or the state) and the record's own constructor and arity.
     */
    record Authorizations(List<ParamsField> params, List<DatumField> datumFields) {
        static final Authorizations NONE = new Authorizations(List.of(), List.of());

        /** The params fields any call reads a governor from (for reports). */
        Set<Integer> paramsFields() {
            var out = new java.util.TreeSet<Integer>();
            params.forEach(p -> out.add(p.field()));
            return out;
        }
    }

    /**
     * #253 C139: the call an authorization belongs to: a V3 ScriptPurpose kind ({@code purpose}: 0 minting, 1 spending,
     * 2 rewarding, 3 certifying, 4 voting, 5 proposing) and its redeemer's constructor ({@code index}); {@code only}: the
     * call is its purpose's only one (the handler does not dispatch on the redeemer).
     */
    record Selector(int purpose, int index, boolean only) {
        boolean selects(int kind, PlutusData redeemer) {
            return purpose == kind && (only || redeemer instanceof PlutusData.ConstrData r && tagIs(r, index));
        }
    }

    /** A governor at the params' field {@code field}, read by the call {@code sel}. */
    record ParamsField(Selector sel, int field) { }

    /**
     * A governor at field {@code field} of a datum of constructor {@code tag} with {@code size} fields, read by the call
     * {@code sel}: of its field {@code valueAt} (the owned record, of constructor {@code innerTag} with {@code innerSize}
     * fields), or of the datum itself ({@code valueAt} -1: the state).
     */
    record DatumField(Selector sel, int tag, int size, int valueAt, int innerTag, int innerSize, int field) { }

    private static final Map<String, Authorizations> AUTHORIZATIONS = new ConcurrentHashMap<>();

    /** {@code contract}'s {@link Authorizations}, from its description (cached). */
    static Authorizations authorizations(String contract) {
        return AUTHORIZATIONS.computeIfAbsent(contract, c -> {
            try {
                return authorizations(new ObjectMapper().readTree(Files.readString(descriptionFile(c))), c);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    static Authorizations authorizations(com.fasterxml.jackson.databind.JsonNode d, String contract) {
        var defs = d.path("definitions");
        var params = new ArrayList<ParamsField>();
        var datum = new ArrayList<DatumField>();
        var calls = new ArrayList<com.fasterxml.jackson.databind.JsonNode>();
        for (String k : List.of("actions", "purposes", "creations")) d.path("x-joust").path(k).forEach(calls::add);
        var perPurpose = new java.util.HashMap<Integer, Integer>();
        for (var call : calls) perPurpose.merge(purposeKind(call, contract), 1, Integer::sum);
        for (var call : calls) {
            int kind = purposeKind(call, contract);
            // #253 V613: `only` for the purpose kinds whose handler takes no other arm (rewarding, certifying, voting,
            // proposing); a spend or a mint also runs arms that are not described calls (moves, intents, keyed, burns).
            var sel = new Selector(kind, call.path("redeemer").path("index").asInt(), kind >= 2 && perPurpose.get(kind) == 1);
            for (var by : call.path("policies").path("authorizedBy")) {
                String name = by.asText();
                if (name.startsWith("params.")) {
                    params.add(new ParamsField(sel, fieldIndex(defs, ref(d.path("x-joust").path("params")), name.substring(7), contract)));
                    continue;
                }
                if (name.contains(".")) throw new IllegalStateException(contract + ": an authorizedBy of an unknown form: " + name);
                String owned = call.path("owned").asText(null);
                if (owned == null) {
                    String state = ref(d.path("x-joust").path("state"));
                    var ctor = single(defs, state, contract);
                    int tag = ctor.path("index").asInt(), size = ctor.path("fields").size();
                    datum.add(new DatumField(sel, tag, size, -1, tag, size, fieldIndex(defs, state, name, contract)));
                    continue;
                }
                var record = single(defs, owned, contract);
                int field = fieldIndex(defs, owned, name, contract);
                int found = 0;
                for (var it = defs.fields(); it.hasNext(); ) {
                    var def = it.next().getValue();
                    for (var ctor : def.path("anyOf")) {
                        var fs = ctor.path("fields");
                        for (int i = 0; i < fs.size(); i++) {
                            if (("#/definitions/" + owned).equals(fs.get(i).path("$ref").asText())) {
                                datum.add(new DatumField(sel, ctor.path("index").asInt(), fs.size(), i, record.path("index").asInt(),
                                        record.path("fields").size(), field));
                                found++;
                            }
                        }
                    }
                }
                if (found == 0) throw new IllegalStateException(contract + ": no datum carries the owned type " + owned);
            }
        }
        return new Authorizations(List.copyOf(params), List.copyOf(datum));
    }

    /** A call's V3 ScriptPurpose kind, from its description's redeemer purpose. */
    private static int purposeKind(com.fasterxml.jackson.databind.JsonNode call, String contract) {
        String p = call.path("redeemer").path("purpose").asText();
        return switch (p) {
            case "mint" -> 0;
            case "spend" -> 1;
            case "withdraw" -> 2;
            case "publish" -> 3;
            case "vote" -> 4;
            case "propose" -> 5;
            default -> throw new IllegalStateException(contract + ": a call of an unknown purpose: " + p);
        };
    }

    private static String ref(com.fasterxml.jackson.databind.JsonNode n) {
        String r = n.path("$ref").asText();
        if (!r.startsWith("#/definitions/")) throw new IllegalStateException("not a definition reference: " + n);
        return r.substring("#/definitions/".length());
    }

    private static com.fasterxml.jackson.databind.JsonNode single(com.fasterxml.jackson.databind.JsonNode defs, String type, String contract) {
        var any = defs.path(type).path("anyOf");
        if (any.size() != 1) throw new IllegalStateException(contract + ": " + type + " has " + any.size() + " constructors");
        return any.get(0);
    }

    private static int fieldIndex(com.fasterxml.jackson.databind.JsonNode defs, String type, String field, String contract) {
        var fs = single(defs, type, contract).path("fields");
        for (int i = 0; i < fs.size(); i++) if (field.equals(fs.get(i).path("title").asText())) return i;
        throw new IllegalStateException(contract + ": " + type + " has no field " + field);
    }

    /**
     * #253 C133, C139: the script credentials the contract reads as a governor ({@code auth}) in this transaction: for each
     * purpose of the own script in the redeemer map (minting under its policy, spending an input at its address, rewarding
     * its script credential, a certificate, voter or proposal naming it) whose redeemer selects an authorized call
     * ({@link Selector}), the declared params field, or the declared field of the datum of the input that call spends
     * (matched by the datum's and the owned record's constructor and arity). A script credential anywhere else (another
     * call's guard, another datum, a reference input, another address, a malformed record) is no governor.
     */
    static Set<String> governors(PlutusData.ConstrData info, PlutusData scriptInfo, PlutusData ownRedeemer, PlutusData params, byte[] from,
                                 Authorizations auth) {
        var out = new java.util.HashSet<String>();
        if (auth.params().isEmpty() && auth.datumFields().isEmpty()) return out;
        String own = HexFormat.of().formatHex(from);
        var inputs = ((PlutusData.ListData) info.fields().get(0)).items();
        // The redeemer map's purposes, and the context's own (its script info with its redeemer: the harness's map may omit
        // it); a spending script info names its input at field 0 (its datum at field 1 is not part of the purpose).
        var purposes = new ArrayList<>(((PlutusData.MapData) info.fields().get(9)).entries());
        if (scriptInfo instanceof PlutusData.ConstrData si) {
            PlutusData asPurpose = tagIs(si, 1) && si.fields().size() == 2 ? new PlutusData.ConstrData(1, List.of(si.fields().get(0))) : si;
            purposes.add(new PlutusData.Pair(asPurpose, ownRedeemer));
        }
        for (var e : purposes) {
            if (!(e.key() instanceof PlutusData.ConstrData p)) continue;
            BigInteger wide = p.constructorTag();
            int kind = wide.signum() >= 0 && wide.bitLength() < 8 ? wide.intValueExact() : -1;
            PlutusData.ConstrData spent = null;
            boolean ours = switch (kind) {
                case 0 -> p.fields().size() == 1 && p.fields().get(0) instanceof PlutusData.BytesData b && Arrays.equals(b.value(), from);
                case 1 -> {
                    for (PlutusData in : inputs) {
                        var txIn = (PlutusData.ConstrData) in;
                        if (p.fields().size() == 1 && same(txIn.fields().get(0), p.fields().get(0))
                                && own.equals(scriptAddress(((PlutusData.ConstrData) txIn.fields().get(1)).fields().get(0)))) {
                            spent = (PlutusData.ConstrData) txIn.fields().get(1);
                        }
                    }
                    yield spent != null;
                }
                case 2 -> p.fields().size() == 1 && own.equals(scriptCredential(p.fields().get(0)));
                case 3, 5 -> p.fields().size() == 2 && mentions(p.fields().get(1), from);
                case 4 -> p.fields().size() == 1 && mentions(p.fields().get(0), from);
                default -> false;
            };
            if (!ours) continue;
            PlutusData redeemer = e.value();
            for (ParamsField f : auth.params()) if (f.sel().selects(kind, redeemer)) scriptCredentialAt(params, f.field(), out);
            for (DatumField f : auth.datumFields()) {
                if (!f.sel().selects(kind, redeemer)) continue;
                if (kind == 1) {
                    datumGovernor(spent, f, out);
                } else {
                    // A non-spending call reads the state of an input at the own address.
                    for (PlutusData in : inputs) {
                        var txOut = (PlutusData.ConstrData) ((PlutusData.ConstrData) in).fields().get(1);
                        if (own.equals(scriptAddress(txOut.fields().get(0)))) datumGovernor(txOut, f, out);
                    }
                }
            }
        }
        return out;
    }

    /** {@code txOut}'s inline datum's governor at {@code f}, when the datum and its record have {@code f}'s shapes. */
    private static void datumGovernor(PlutusData.ConstrData txOut, DatumField f, Set<String> out) {
        if (!(txOut.fields().get(2) instanceof PlutusData.ConstrData od && tagIs(od, 2) && od.fields().size() == 1
                && od.fields().get(0) instanceof PlutusData.ConstrData d)) return;
        if (!tagIs(d, f.tag()) || d.fields().size() != f.size()) return;
        PlutusData inner = f.valueAt() < 0 ? d : d.fields().get(f.valueAt());
        if (!(inner instanceof PlutusData.ConstrData r) || !tagIs(r, f.innerTag()) || r.fields().size() != f.innerSize()) return;
        scriptCredentialAt(r, f.field(), out);
    }

    /** The hash (hex) of a script credential ({@code Constr 1 [B h]}), else null. */
    static String scriptCredential(PlutusData d) {
        return d instanceof PlutusData.ConstrData c && tagIs(c, 1) && c.fields().size() == 1 && c.fields().get(0) instanceof PlutusData.BytesData b
                ? HexFormat.of().formatHex(b.value()) : null;
    }

    /** Adds the hash of {@code d}'s field {@code i} when it is a script credential ({@code Constr 1 [B h]}, 28 bytes). */
    private static void scriptCredentialAt(PlutusData d, int i, Set<String> out) {
        if (d instanceof PlutusData.ConstrData c && c.fields().size() > i && c.fields().get(i) instanceof PlutusData.ConstrData cred
                && tagIs(cred, 1) && cred.fields().size() == 1 && cred.fields().get(0) instanceof PlutusData.BytesData b
                && b.value().length == 28) out.add(HexFormat.of().formatHex(b.value()));
    }

    /** The target an authorized purpose handler names (ValidatorGenerator: blake2b_224 of its script info's data). */
    static byte[] purposeTarget(PlutusData purpose) {
        return com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash224(org.julclang.core.cbor.PlutusDataCborEncoder.encode(purpose));
    }

    /**
     * ADR-0026 M4: the MapVerifier's redeemer (MapClaims: field 0 a list of claims, each with its map's policy at field 0),
     * read as {@code bigmap.claim_for} and JuLC's {@code MapWitnesses.claimFor} read it: a claim whose policy is {@code from}
     * names {@code to}. Everything else (owners, fields, roots, proofs, other claims, malformed elements) stays as it is.
     */
    static PlutusData mapClaims(PlutusData r, byte[] from, byte[] to) {
        if (!(r instanceof PlutusData.ConstrData c) || c.fields().isEmpty() || !(c.fields().get(0) instanceof PlutusData.ListData l)) return r;
        var items = new ArrayList<PlutusData>();
        for (PlutusData x : l.items()) {
            if (x instanceof PlutusData.ConstrData claim && !claim.fields().isEmpty() && claim.fields().get(0) instanceof PlutusData.BytesData p
                    && Arrays.equals(p.value(), from)) {
                var cf = new ArrayList<>(claim.fields());
                cf.set(0, PlutusData.bytes(to));
                items.add(new PlutusData.ConstrData(claim.constructorTag(), cf));
            } else {
                items.add(x);
            }
        }
        var fields = new ArrayList<>(c.fields());
        fields.set(0, new PlutusData.ListData(items));
        return new PlutusData.ConstrData(c.constructorTag(), fields);
    }

    /**
     * The OutputVerifier's {@code OutputClaims(claims, deposits)} with the {@code by} (field 1) of each claim renamed from
     * {@code f} to {@code t}; any other shape, field or value is left as it is.
     */
    static PlutusData outputClaims(PlutusData r, PlutusData f, PlutusData t) {
        if (!(r instanceof PlutusData.ConstrData c) || c.fields().size() < 2) return r;
        var fields = new ArrayList<>(c.fields());
        for (int i = 0; i < 2; i++) {
            if (!(fields.get(i) instanceof PlutusData.ListData l)) continue;
            var items = new ArrayList<PlutusData>();
            for (PlutusData x : l.items()) {
                if (x instanceof PlutusData.ConstrData claim && claim.fields().size() >= 2 && same(claim.fields().get(1), f)) {
                    var cf = new ArrayList<>(claim.fields());
                    cf.set(1, t);
                    items.add(new PlutusData.ConstrData(claim.constructorTag(), cf));
                } else {
                    items.add(x);
                }
            }
            fields.set(i, new PlutusData.ListData(items));
        }
        return new PlutusData.ConstrData(c.constructorTag(), fields);
    }

    /**
     * A governor's redeemer, read as {@code authorized} reads it: field 0 of any constructor a list, of each element field 0
     * the policy and field 1 the target. The policy {@code from} becomes {@code to}; independently, an own purpose's target
     * becomes the other script's ({@code targets}). Everything else (tags, actions, extra fields, other elements) stays.
     */
    static PlutusData approvals(PlutusData r, byte[] from, byte[] to, Map<String, byte[]> targets) {
        if (!(r instanceof PlutusData.ConstrData c) || c.fields().isEmpty() || !(c.fields().get(0) instanceof PlutusData.ListData l)) return r;
        var out = new ArrayList<PlutusData>();
        for (PlutusData a : l.items()) {
            if (!(a instanceof PlutusData.ConstrData x)) {
                out.add(a);
                continue;
            }
            var xf = new ArrayList<>(x.fields());
            if (xf.size() > 0 && xf.get(0) instanceof PlutusData.BytesData p && Arrays.equals(p.value(), from)) xf.set(0, PlutusData.bytes(to));
            if (xf.size() > 1 && xf.get(1) instanceof PlutusData.BytesData t) {
                byte[] other = targets.get(HexFormat.of().formatHex(t.value()));
                if (other != null) xf.set(1, PlutusData.bytes(other));
            }
            out.add(new PlutusData.ConstrData(x.constructorTag(), xf));
        }
        var cf = new ArrayList<>(c.fields());
        cf.set(0, new PlutusData.ListData(out));
        return new PlutusData.ConstrData(c.constructorTag(), cf);
    }

    static PlutusData rewardRef(byte[] h) {
        return new PlutusData.ConstrData(0, List.of(PlutusData.bytes(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(h)),
                PlutusData.integer(java.math.BigInteger.ONE.negate())));
    }

    /** M3c debugging: {@code -Djoust.aiken.leg.dump=<dir>} writes each disagreeing context (both scripts' forms) there. */
    static final String DUMP = System.getProperty("joust.aiken.leg.dump");

    private static void dump(String contract, String key, PlutusData julcContext, byte[] from, byte[] to, PlutusData params, Authorizations auth) {
        try {
            Path dir = Path.of(DUMP);
            Files.createDirectories(dir);
            String name = contract + "-" + key.replaceAll("[^A-Za-z0-9]+", "_") + "-" + System.nanoTime();
            Files.writeString(dir.resolve(name + ".julc.txt"), julcContext.toString());
            Files.writeString(dir.resolve(name + ".aiken.txt"), forOther(julcContext, from, to, params, auth).toString());
            Files.writeString(dir.resolve(name + ".julc.cbor"), HexFormat.of().formatHex(org.julclang.core.cbor.PlutusDataCborEncoder.encode(julcContext)));
            Files.writeString(dir.resolve(name + ".aiken.cbor"), HexFormat.of().formatHex(org.julclang.core.cbor.PlutusDataCborEncoder.encode(forOther(julcContext, from, to, params, auth))));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static org.julclang.vm.ExBudget consumed(EvalResult r) {
        return switch (r) {
            case EvalResult.Success s -> s.consumed();
            case EvalResult.Failure x -> x.consumed();
            case EvalResult.BudgetExhausted b -> b.consumed();
        };
    }

    /** Whether the M3 legs compare traced builds ({@code -Pjoust.traces}: examples/dsl and examples:dsl-aiken-m3 alike). */
    static final boolean M3_TRACES = Boolean.getBoolean("joust.aiken.leg.traces");

    /**
     * A traced build's Aiken script with its params applied, for evaluation only (a traced build may exceed the 15,000-byte
     * bound StateContractHandle.scriptFor holds every applied script to; a default build is always applied through it).
     * As the testkit's EvaluationScripts.forEvaluationOnly in #245; the two are to be one after the merge.
     */
    @SuppressWarnings({"rawtypes"})
    private static Script evaluationOnly(ContractSpec spec, Object params, String cborHex) {
        try {
            com.bloxbean.cardano.client.plutus.spec.PlutusV3Script s;
            if (params == null) {
                s = com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder().cborHex(cborHex).build();
            } else {
                PlutusData data = params instanceof PlutusData d ? d
                        : org.julclang.clientlib.PlutusDataAdapter.fromClientLib(org.julclang.clientlib.PlutusDataAdapter.convert(params));
                s = org.julclang.clientlib.JulcScriptAdapter.fromProgram(org.julclang.clientlib.JulcScriptAdapter.toProgram(cborHex).applyParams(data));
            }
            return new Script(UplcFlatDecoder.decodeProgram(unwrap(HexFormat.of().parseHex(s.getCborHex()))), s.getScriptHash(), s.getCborHex());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Per generated program's leg, all programs together: contexts, Aiken accepted, Aiken refused, (unused). */
    static final String GENERATED = "generated";

    /**
     * #242 r13 C200: one plan run's contexts of its generated program (its key, {@link GeneratedContracts#aikenProgram})
     * evaluated on both validators, those the Aiken validator accepted, and those it refused (review C9 on #242: coverage
     * per program). It belongs to the thread that runs the plan ({@link #PAIRED}, opened by {@link #beginPaired} and
     * removed by {@link #endPaired} in a {@code finally}), and only that thread's observations count in it: another run of
     * the same program, overlapping on another thread, keeps its own. {@link FiveWayFuzzTest} merges it into the seed or
     * the saved-case aggregate. (r12 read a JVM-wide counter before and after a run: an overlapping run's contexts leaked
     * into the difference.)
     */
    static final class Paired {
        final String program;
        long contexts, accepted, refused;

        Paired(String program) {
            this.program = program;
        }

        /** Contexts on both validators, Aiken accepted, Aiken refused. */
        long[] counts() {
            return new long[]{contexts, accepted, refused};
        }
    }

    /**
     * Per generated program, cumulative over the JVM: contexts on both validators, Aiken accepted, Aiken refused. Only the
     * single-program suites read it (AikenRound1FourWayTest and its kin, each after its own program's calls: "the Aiken
     * validator ran"); a five-way plan's coverage is its own run's ({@link Paired}, #242 r13 C200), never a difference of
     * this tally.
     */
    static final Map<String, int[]> BY_PROGRAM = new ConcurrentHashMap<>();

    /** The plan run open on this thread ({@link Paired}), or none. */
    static final ThreadLocal<Paired> PAIRED = new ThreadLocal<>();

    /**
     * Contexts of a generated program observed on a thread with no open run of that program (C200): compared like any other
     * (a disagreement is still a mismatch), but nobody's coverage.
     */
    static final java.util.concurrent.atomic.AtomicLong PAIRED_UNSCOPED = new java.util.concurrent.atomic.AtomicLong();

    /** Opens this thread's run of {@code program} ({@link Paired}); one at a time per thread. */
    static Paired beginPaired(String program) {
        Paired open = PAIRED.get();
        if (open != null) throw new IllegalStateException("a run of " + open.program + " is already open on this thread");
        Paired p = new Paired(program);
        PAIRED.set(p);
        return p;
    }

    /** Closes this thread's run {@code p} (in a {@code finally}). */
    static void endPaired(Paired p) {
        if (PAIRED.get() != p) throw new IllegalStateException("the run of " + p.program + " is not the one open on this thread");
        PAIRED.remove();
    }

    /** One context of {@code program} on both validators: counted in this thread's run of it, else unscoped. */
    static void countPaired(String program, boolean aikenAccepted) {
        Paired p = PAIRED.get();
        if (p == null || !p.program.equals(program)) {
            PAIRED_UNSCOPED.incrementAndGet();
            return;
        }
        p.contexts++;
        if (aikenAccepted) p.accepted++;
        else p.refused++;
    }

    /**
     * ADR-0026 M2c: a generated program's Aiken leg in the five-way test ({@link FiveWayFuzzTest}): its Aiken script, built
     * by the toolchain's two phases ({@link AikenToolchain}), evaluated on every context the JuLC validator is, verdicts
     * equal; and on each context the JuLC validator accepts, the ill-typed vectors ({@link #illTyped}). {@code program}
     * names the program its contexts count for ({@link #countPaired}).
     */
    static void attachGenerated(FourWay f, String cborHex, String program) {
        observe(f, cborHex, GENERATED, program);
    }

    /**
     * The ill-typed vectors' tally (I2: Aiken accepts ⇒ JuLC accepts): both refuse; JuLC accepts and Aiken refuses (Aiken
     * decides the shape, JuLC reads only what it uses: allowed); both accept; Aiken accepts and JuLC refuses (a violation,
     * also in {@link #MISMATCHES}).
     */
    static final Map<String, Integer> ILL_TYPED = new ConcurrentHashMap<>();

    /**
     * #242 r12 C171: set only while {@link FiveWayFuzzTest}'s target runs a generated seed's program. {@link #ILL_TYPED},
     * {@link #ILL_TYPED_BY_PLACE} and {@link #FIELDS_VARIED} count only those vectors (the five-way report's generated-seed
     * coverage); every other vector (a saved case's replay, any other test of the JVM) counts in {@link #ILL_TYPED_OTHER},
     * so it can never stand in for that coverage. An I2 violation is a mismatch wherever it happens.
     */
    static final ThreadLocal<Boolean> SEEDED = ThreadLocal.withInitial(() -> false);

    /** The ill-typed vectors outside a generated seed's run ({@link #SEEDED}), by outcome. */
    static final Map<String, Integer> ILL_TYPED_OTHER = new ConcurrentHashMap<>();

    /** The same vectors by place (redeemer, spent datum, output datum, params), nesting depth and outcome. */
    static final Map<String, Integer> ILL_TYPED_BY_PLACE = new ConcurrentHashMap<>();

    /**
     * M4 (the coordinator's decision 2 on M4b): the Aiken script attached to each generated program's legs, and, for the
     * legs {@link #record} names, every context the observer evaluated (JuLC's, in ledger order), so that a test can edit
     * an accepted one and evaluate both validators on it ({@link #both}).
     */
    private static final Map<FourWay, Script> ATTACHED_SCRIPTS = new ConcurrentHashMap<>();
    static final Map<FourWay, List<PlutusData>> SEEN = new ConcurrentHashMap<>();

    static void record(FourWay f) {
        SEEN.put(f, java.util.Collections.synchronizedList(new ArrayList<>()));
    }

    /** The JuLC and the Aiken validator of {@code f} on {@code julcContext} (the Aiken one retargeted), in that order. */
    static EvalResult[] both(FourWay f, PlutusData julcContext) {
        Script aiken = ATTACHED_SCRIPTS.get(f);
        if (aiken == null) throw new IllegalStateException(f.name + ": no Aiken leg attached");
        return new EvalResult[]{ValidatorTest.evaluate(f.harness.program(), julcContext),
                ValidatorTest.evaluate(aiken.program(), retargetGenerated(julcContext, f.harness.policy(), aiken.policy()))};
    }

    /**
     * #262 C318's regression: the Aiken validator of {@code f} on {@code julcContext} translated by the ledger positions only
     * ({@link ScriptContexts#retarget}, the map verifier's claims left under the JuLC policy), as the raw and ill-typed paths
     * translated it before.
     */
    static EvalResult aikenWithoutClaimRenaming(FourWay f, PlutusData julcContext) {
        Script aiken = ATTACHED_SCRIPTS.get(f);
        if (aiken == null) throw new IllegalStateException(f.name + ": no Aiken leg attached");
        return ValidatorTest.evaluate(aiken.program(), ScriptContexts.retarget(julcContext, f.harness.policy(), aiken.policy()));
    }

    /**
     * {@link #both(FourWay, PlutusData)} on {@code julcContext} edited by {@code after} on both sides, the Aiken one after its
     * retargeting (r28: a malformed datum argument, which {@link ScriptContexts#retarget} refuses to read).
     */
    static EvalResult[] both(FourWay f, PlutusData julcContext, java.util.function.UnaryOperator<PlutusData> after) {
        Script aiken = ATTACHED_SCRIPTS.get(f);
        if (aiken == null) throw new IllegalStateException(f.name + ": no Aiken leg attached");
        return new EvalResult[]{ValidatorTest.evaluate(f.harness.program(), after.apply(julcContext)),
                ValidatorTest.evaluate(aiken.program(), after.apply(retargetGenerated(julcContext, f.harness.policy(), aiken.policy())))};
    }

    /**
     * A generated program's context for its Aiken script: {@link ScriptContexts#retarget}, and (#262 C300: the first
     * generated programs with BigMaps) the map verifier's claims renamed to the Aiken policy ({@link #withClaimsRenamed}).
     */
    static PlutusData retargetGenerated(PlutusData julcContext, byte[] from, byte[] to) {
        return withClaimsRenamed(ScriptContexts.retarget(julcContext, from, to), from, to);
    }

    /**
     * {@code context} (already retargeted from {@code from} to {@code to}) with the map verifier's claims renamed to the
     * Aiken policy, as {@link #forOther} renames them for the corpus legs ({@link #mapClaims}); nothing else changes, and a
     * context without the map verifier's redeemer is returned as it is.
     */
    static PlutusData withClaimsRenamed(PlutusData context, byte[] from, byte[] to) {
        if (Arrays.equals(from, to)) return context;
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var keys = ((PlutusData.MapData) info.fields().get(9)).entries();
        String mv = HexFormat.of().formatHex(MAP_VERIFIER);
        if (keys.stream().noneMatch(p -> mv.equals(withdrawingScript(p.key())))) return context;
        var entries = new ArrayList<PlutusData.Pair>();
        for (var p : keys) entries.add(mv.equals(withdrawingScript(p.key())) ? new PlutusData.Pair(p.key(), mapClaims(p.value(), from, to)) : p);
        var fs = new ArrayList<>(info.fields());
        fs.set(9, new PlutusData.MapData(entries));
        return new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, fs), sc.fields().get(1), sc.fields().get(2)));
    }

    private static void observe(FourWay f, String cborHex, String contract, String program) {
        boolean illTyped = program != null;
        Object params = f.rawParams != null ? f.rawParams : f.params == null ? null : f.java(f.params);
        Script built = script(f.spec, params, cborHex);
        byte[] julcPolicy = f.harness.policy();
        if (Arrays.equals(julcPolicy, built.policy())) {
            throw new IllegalStateException(f.name + ": the Aiken and the JuLC script have the same hash: the leg is not the Aiken build");
        }
        ATTACHED_SCRIPTS.put(f, built);
        if (program == null && f.rawParams == null) SIZES.computeIfAbsent(contract, k -> new long[]{deployed(f.spec.scriptCborHex(), params, f.spec), deployed(built)});
        f.harness.observer((key, observed, result) -> {
            // #234 r15 C196-C198 (on M2): fail-closed by construction. In a mutation run the observation counts as started
            // first and as completed by the very last statement of its processing: any throwable leaves it uncompleted, which
            // breaks the run whatever is or is not recorded. The unmutated run's verdict difference is thrown outside the
            // processing boundary (C197).
            Mutant observing = MUTANT.get();
            if (observing != null) observing.started().incrementAndGet();
            String difference = null;
            try {
              observe:
              {
                var tamper = TAMPER.get();   // #242 r10 C167: a regression's edit of the observed context (or failure); none otherwise
                // #245 r3 C106: this evaluation's typed own-script references, captured now (the deferred raw edits keep them).
                OwnRefs refs = f.own.active();
                PlutusData context = tamper == null ? observed : tamper.apply(observed);
                Set<String> attached = ATTACHED.get();
                if (attached != null) attached.add(contract);
                Mutant mutant = observing;
                Script aiken = mutant == null || !mutant.scripts().containsKey(contract) ? built
                        // Keyed by the params too (the unmutated build's hash): a test makes instances under other params.
                        : mutant.built().computeIfAbsent(contract + "@" + java.util.HexFormat.of().formatHex(built.policy()),
                                k -> build(f.spec, params, mutant.scripts().get(contract)));
                // The same transaction for both scripts (#234 review C4, C5): only the typed script-hash positions retargeted
                // ({@link ScriptContexts}), never a redeemer or a datum. #234 r12 C187 (carried to M2): the context is retargeted
                // as it was observed, never repaired: the harness orders an ordinary transaction's values where it builds it
                // (StateHarness.built); a context a test supplies as data stays as it is, validated whole by retarget, and is
                // evaluated as given by both validators when retarget keeps it. A context the retargeting refuses is skipped,
                // never counted, and recorded per occurrence (C185): in a mutation run in the mutant's own record, which breaks
                // that run.
                long run = RUN.incrementAndGet();
                byte[] as = OWN_AS.get();
                PlutusData julcContext, aikenContext;
                boolean ordered;
                try {
                    // #245 C81: under a counterfactual own hash, both validators see the context retargeted to it.
                    // #262 C300, C318: the map verifier's claims renamed too (withClaimsRenamed), for both scripts.
                    julcContext = as == null ? context : withClaimsRenamed(forBuild(context, julcPolicy, as, refs), julcPolicy, as);
                    aikenContext = as != null ? julcContext
                            : withClaimsRenamed(forBuild(julcContext, julcPolicy, aiken.policy(), refs), julcPolicy, aiken.policy());
                    ordered = ScriptContexts.valuesInLedgerOrder(context);   // #234 r14: the values only, never the payloads
                    // #245 r4 (fail closed): no byte string naming the JuLC script may remain in the context the Aiken
                    // validator evaluates (a translation that missed one is untranslated, never a verdict).
                    if (!Arrays.equals(julcPolicy, aiken.policy())) residual(aikenContext, julcPolicy, "the Aiken context");
                } catch (IllegalArgumentException | ClassCastException | IndexOutOfBoundsException untranslatable) {
                    String armName;
                    try {
                        armName = arm(contract, key, context);
                    } catch (RuntimeException e) {
                        armName = key + " (no arm: " + e.getMessage() + ")";
                    }
                    var skip = new org.julclang.state.testkit.Untranslated.Skip(contract, testName(), armName, run,
                            String.valueOf(untranslatable.getMessage()));
                    if (mutant != null) {
                        mutant.untranslated().add(skip);
                    } else {
                        var capture = CAPTURE.get();   // #242 r10 C167: a five-way plan's own record, gated before it ends
                        (capture != null ? capture : LEG_UNTRANSLATED).add(skip);
                    }
                    break observe;
                }
                EvalResult j = as == null ? result : ValidatorTest.evaluate(f.harness.program(), julcContext);
                if (as != null && OWN_AS_JULC.get() != null && key.startsWith("SPEND")) OWN_AS_JULC.get().add(j.isSuccess());
                EvalResult a = ValidatorTest.evaluate(aiken.program(), aikenContext);
                if (mutant != null) {
                    // A mutation run: the kill is a disagreement on the observed context (the JuLC verdict is the baseline's).
                    int[] e = mutant.evaluated().computeIfAbsent(contract, k -> new int[1]);
                    synchronized (e) {
                        e[0]++;
                    }
                    if (a.isSuccess() != j.isSuccess()) {
                        // #234 r16 C202: the harness's id of this evaluation, the only one a verdict assertion may be explained by.
                        mutant.disagreements().add(StateHarness.observation());
                        mutant.mismatches().add(contract + " " + key + ": Aiken " + (a.isSuccess() ? "accepts" : "refuses") + ", JuLC "
                                + (j.isSuccess() ? "accepts" : "refuses") + " (" + testName() + (VECTOR.get() == null ? "" : ", vector " + VECTOR.get()) + ")");
                        if (a.isSuccess() && !mutant.allBut().isEmpty() && mutant.scripts().containsKey(contract)) {
                            confirm(mutant, f.spec, params, p -> as != null ? julcContext
                                            : withClaimsRenamed(forBuild(julcContext, julcPolicy, p, refs), julcPolicy, p),
                                    contract + " " + key);
                        }
                    } else if (!a.isSuccess()) {
                        // Both refuse with the same key: a same-key vector (REDECODE). Every build keeps the require keys since
                        // #230 review round 4 (D7), so it is recorded in both.
                        String at = lastTrace(a), jt = lastTrace(j);
                        if (at != null && jt != null && traceClass(at).equals(traceClass(jt))) mutant.sameKeys().add(traceClass(at));
                        if (at == null && jt == null && VECTOR.get() != null) mutant.sameKeys().add("(untraced) " + VECTOR.get());
                        // A trace kill (I8), traced runs: both refuse with different ordered trace lists (#245 r2 C96: the whole
                        // list, so an inner check replaced under the same outer one is a difference too).
                        if (TRACES && !classes(a.traces()).equals(classes(j.traces()))) {
                            mutant.traces().add(contract + " " + key + ": Aiken traces " + at + ", JuLC " + jt + " (Aiken's traces: " + a.traces() + ")");
                        }
                    }
                    if (RAW && as == null && j.isSuccess() && mutant.scripts().containsKey(contract) && ledgerQuantities(julcContext)) {
                        String arm = arm(contract, key, julcContext);
                        Program jp = f.harness.program();
                        var spec = f.spec;
                        // #245 r8 C236: the ledger shape decides the slot before it is taken: an off-ledger context has a slot of its
                        // own (LedgerShape.mutationSlot), so it never takes the arm's ledger base's place, in either order.
                        String off = org.julclang.state.testkit.LedgerShape.offLedger(description(f, contract), julcContext);
                        if (mutant.rawDone().add(org.julclang.state.testkit.LedgerShape.mutationSlot(arm, off))) mutant.rawPending().add(() -> raw(contract, arm, aiken, built, jp, julcContext, julcPolicy, mutant, spec, params, refs, rawArm(f, contract, params, julcContext),
                                org.julclang.state.testkit.RawI8.Inventory.NONE, kinds(description(f, contract)), off, description(f, contract)));   // a mutation run classifies nothing (its base does)
                    }
                    break observe;
                }
                String call = CALL.get();
                // Rule 8's bases and the budget inputs are contexts the ledger could hold: never one whose inputs or outputs carry
                // a negative quantity (#234 V208: a harness-only vector's burn, accepted by the policy while its spend is refused).
                boolean ledger = as == null && ledgerQuantities(julcContext);
                if (ledger && call != null && a.isSuccess() && j.isSuccess() && (key.startsWith("SPEND") || key.startsWith("MINT"))) {
                    BUDGETS.putIfAbsent(call + " (" + key.replaceAll(" .*", "") + ")", new long[]{j.budgetConsumed().cpuSteps(),
                            a.budgetConsumed().cpuSteps(), j.budgetConsumed().memoryUnits(), a.budgetConsumed().memoryUnits()});
                }
                List<PlutusData> seen = SEEN.get(f);
                if (seen != null) seen.add(julcContext);
                List<String> rawProblems = List.of();
                // #253 r8 (ADR-0026 r36 F63): a jointly accepted context with a negative quantity is no base: counted per leg, pinned.
                if (RAW && as == null && a.isSuccess() && j.isSuccess() && !ledger && PLAN_RAW.get() == null) NEGATIVE_QUANTITY.get("m1m2").add(org.julclang.state.testkit.DataKey.of(julcContext));
                if (RAW && ledger && a.isSuccess() && j.isSuccess()) {
                    // #245 r5 C127: a generated program's arms are keyed by the program's identity (every generated program is
                    // observed as GENERATED): two programs with the same purpose and constructor each reach rule 8, and their
                    // baselines (RawKey, by arm) never mix.
                    String arm = arm(rawIdentity(contract, program), key, julcContext);
                    // F56 (the coordinator's ruling): every distinct jointly accepted context of an arm is a base (RawBases), in the
                    // M1/M2 leg; the five-way target's generated programs too, per plan (#253 r9 C364; each plan's own record, its own gate).
                    // #245 r7: a context the ledger could not hold (an own-policy token the policy cannot mint) is no base: each
                    // distinct one is an off-ledger base of the arm, compared on verdicts only.
                    boolean generated = GENERATED.equals(contract);
                    String off = org.julclang.state.testkit.LedgerShape.offLedger(description(f, contract), julcContext);
                    String identity = rawIdentity(contract, program);
                    MINT_DESCRIPTIONS.putIfAbsent(identity, description(f, contract));
                    // #245 r8 C235: a five-way plan pins no off-ledger base: one fails the plan's own gate, whatever its verdicts
                    // (a saved case replayed alone too), and is taken nowhere (no base, no pin row, no excluded name).
                    boolean planOff = off != null && PLAN_RAW.get() != null;
                    if (planOff) {
                        rawProblem(arm + ": an off-ledger base in a generated program (the five-way pins none): " + off);
                    } else if (off != null) {
                        // #245 r8 C234: every name an off-ledger context excludes is collected, taken or not.
                        var names = org.julclang.state.testkit.LedgerShape.unmintableNames(description(f, contract), julcContext);
                        OFF_LEDGER.exclude(identity, names);
                        if (generated ? generatedTake(arm + " (off-ledger)", julcContext) && OFF_LEDGER.take(identity, arm, julcContext, off, names)
                                : OFF_LEDGER.take(identity, arm, julcContext, off, names)) {
                            OFF_LEDGER_DONE.add(arm);
                            // #262 C318: an off-ledger base's problems (an acceptance by Aiken alone) fail its suite too.
                            rawProblems = raw(contract, arm, aiken, built, f.harness.program(), julcContext, julcPolicy, null, f.spec, params, refs,
                                    rawArm(f, contract, params, julcContext), rawInventory(f, contract, julcContext),
                                    kinds(description(f, contract)), off, description(f, contract));
                        }
                    } else {
                        if (!generated) baseCandidate(arm, julcContext);
                        // #253 r9 C364: a generated program's every distinct context (by program, arm and exact data, in its
                        // plan), not its arm's first; a non-injective one fails the plan's gate (its edits untranslated: C126).
                        if (generated ? generatedTake(arm, julcContext) : RAW_BASES.take(arm, julcContext)) {
                            RAW_DONE.add(arm);
                            long t0 = System.nanoTime();
                            // #262 C318: the arm's rule 8 problems (a residue, an unchanged control refused, a verdict, an
                            // untranslated edit) fail its suite as a mismatch too.
                            rawProblems = raw(contract, arm, aiken, built, f.harness.program(), julcContext, julcPolicy, null, f.spec, params, refs,
                                    rawArm(f, contract, params, julcContext), rawInventory(f, contract, julcContext),
                                    kinds(description(f, contract)), null, description(f, contract));
                            if (!generated) RAW_NANOS.merge(arm, new long[]{System.nanoTime() - t0}, (x, y) -> new long[]{x[0] + y[0]});
                        }
                    }
                }
                int[] t = TALLY.computeIfAbsent(contract, k -> new int[4]);
                synchronized (t) {
                    t[0]++;
                    t[a.isSuccess() ? 1 : 2]++;
                    if (!ordered) t[3]++;
                }
                if (program != null) {
                    countPaired(program, a.isSuccess());   // C200: this thread's run only
                    int[] p = BY_PROGRAM.computeIfAbsent(program, k -> new int[3]);
                    synchronized (p) {
                        p[0]++;
                        p[a.isSuccess() ? 1 : 2]++;
                    }
                }
                String problem = null;
                if (a.isSuccess() != j.isSuccess()) {
                    problem = contract + " " + key + ": the Aiken validator " + (a.isSuccess() ? "ACCEPTS" : "refuses")
                            + " what the JuLC validator " + (j.isSuccess() ? "accepts" : "refuses") + " (Aiken traces " + a.traces()
                            + ", JuLC traces " + j.traces() + ")";
                } else if (a.isSuccess()) {
                    // #253 r6 C217: an acceptance by both leaves the same complete trace lists (I8 in both builds).
                    problem = acceptedTraces(contract + " " + key, a.traces(), j.traces());
                } else if (!a.isSuccess()) {
                    // ADR-0026 I8 in both builds (#245 C85): a refusal names the same check on both validators (the require keys
                    // are kept in every build, D7; the check names only with -Pjoust.traces).
                    String at = lastTrace(a), jt = lastTrace(j);
                    List<String> refusals = REFUSALS.get();
                    if (refusals != null) refusals.add(at == null ? "\u0000untraced" : traceClass(at));
                    List<List<String>> pairs = REFUSAL_TRACES.get();
                    if (pairs != null) {
                        pairs.add(List.copyOf(a.traces()));
                        pairs.add(List.copyOf(j.traces()));
                    }
                    // #245 r2 C96: the complete ordered trace lists, never the last one alone; #253 r6 C217: complete strings.
                    if ((at == null) != (jt == null)) {
                        problem = contract + " " + key + ": a one-sided refusal trace (Aiken " + a.traces() + ", JuLC " + j.traces() + ")";
                    } else if (!org.julclang.state.testkit.RawI8.same(a.traces(), j.traces())) {
                        problem = contract + " " + key + ": both refuse, with different trace lists: Aiken " + a.traces() + ", JuLC " + j.traces();
                    } else if (at != null) {
                        int[] c = TRACED.computeIfAbsent(contract, k -> new int[1]);
                        synchronized (c) {
                            c[0]++;
                        }
                    }
                }
                // #262 C318: outside a five-way plan, a generated program's rule 8 problems fail its suite as a mismatch; inside
                // one, the plan's own record holds them and its gate fails on them (#245 r5 C126: PLAN_RAW, CAPTURE).
                if (problem == null && !rawProblems.isEmpty() && PLAN_RAW.get() == null && CAPTURE.get() == null) {
                    problem = "rule 8 (raw edits): " + rawProblems;
                }
                if (problem != null) {
                    MISMATCHES.add(problem);
                    difference = problem;
                    break observe;
                }
                if (illTyped && as == null && j.isSuccess()) {
                    // #245 r7 C230: the vectors' D12 positions and crossed cases are decided on this arm (built once, on demand).
                    var armFacts = rawArm(f, contract, params, julcContext);
                    // #253 r8 C345: a params vector is judged on the arm's emitted entry-check steps (from the IR), the good
                    // params, this build and the default/traced transitions' comparison.
                    var arm = new IllTypedArm(armFacts, () -> rawInventory(f, contract, julcContext), kinds(description(f, contract)),
                            f.params == null || armFacts.word() == null ? null
                                    : new ParamsEntry(f.paramsEntryPlan().getOrDefault(armFacts.word(), List.of()), StateHarness.data(f.java(f.params)),
                                    TRACES ? "traced" : "default", f.aikenTransitionsDifference));
                    illTyped(f, contract + " " + key, julcContext, f.harness.program(), aiken, julcPolicy, cborHex, arm);
                }
              }
                if (observing != null) observing.completed().incrementAndGet();   // the very last statement: all processing succeeded
            } catch (Throwable e) {
                // #234 r13 C194, r14, r15 (on M2): any throwable while the observer processes a mutant's evaluation, an Error
                // included, leaves the observation uncompleted (the run is broken, never a kill: AikenLegMutants), its
                // description recorded best-effort, never left to the test; a VirtualMachineError other than a stack overflow
                // is rethrown, the original. An unmutated run fails its test with it.
                if (observing == null) throw e;
                failed(observing.observerErrors(), e, () -> contract + " " + key + " in " + testName());
                return;
            }
            if (difference != null) throw new AssertionError("ADR-0026 verdict equality (four-way Aiken leg): " + difference);
        });
    }

    // ------------------------------------------------------------------ ill-typed vectors (ADR-0026 I2, M2c)

    /** How deep the ill-typed variants go into a value (review C10/R7 on #242: nested positions, three levels). */
    static final int DEPTH = 3;

    /**
     * The ill-typed vectors of an accepted context ({@link #variants}, to {@link #DEPTH} levels): its redeemer; the datum
     * it spends, in the spending input only (the script info's datum and the resolved input's inline datum, never another
     * output that happens to hold an equal datum; review C5 on #242); each output's inline datum; and, for a contract with
     * params, the params both scripts are applied to (review C10/R7). The rule is I2's: whenever the Aiken validator
     * accepts a vector, the JuLC validator accepts it too (a .jsc contract's Aiken script decides the whole shape it
     * decodes; JuLC's reads what it uses). Reads' reference inputs are not varied: the generator makes no read (#105).
     */
    private static void illTyped(FourWay f, String key, PlutusData context, Program julc, Script aiken, byte[] julcPolicy, String aikenHex,
                                 IllTypedArm arm) {
        var c = (PlutusData.ConstrData) context;
        var fs = c.fields();
        var vectors = new java.util.LinkedHashMap<String, PlutusData>();
        // The redeemer (field 1).
        for (var w : variants(fs.get(1), DEPTH).entrySet()) vectors.put("redeemer" + w.getKey(), with(context, 1, w.getValue()));
        // The spent datum: the script info Spending (Constr 1 [ref, Some(datum)]) and the spending input's own datum.
        if (fs.get(2) instanceof PlutusData.ConstrData si && tagIs(si, 1) && si.fields().get(1) instanceof PlutusData.ConstrData some
                && tagIs(some, 0) && !some.fields().isEmpty()) {
            PlutusData ref = si.fields().get(0), datum = some.fields().get(0);
            var ws = variants(datum, DEPTH);
            for (var w : ws.entrySet()) vectors.put("spent datum" + w.getKey(), spent(context, ref, datum, w.getValue()));
            fieldCoverage(datum, ws.keySet());
        }
        // Each output's inline datum (TxOut Constr 0 [address, value, Constr 2 [d], script]) in the tx info's outputs (field 2).
        var info = (PlutusData.ConstrData) fs.get(0);
        var outs = ((PlutusData.ListData) info.fields().get(2)).items();
        for (int i = 0; i < outs.size(); i++) {
            if (!(outs.get(i) instanceof PlutusData.ConstrData o && o.fields().get(2) instanceof PlutusData.ConstrData od && tagIs(od, 2))) continue;
            for (var w : variants(od.fields().get(0), DEPTH).entrySet()) {
                var newOuts = new ArrayList<>(outs);
                newOuts.set(i, with(o, 2, new PlutusData.ConstrData(2, List.of(w.getValue()))));
                vectors.put("output " + i + " datum" + w.getKey(), with(context, 0, with(info, 2, new PlutusData.ListData(newOuts))));
            }
        }
        // #262 C318: the claim-aware translation on every path (the vectors and the params), and the unchanged control
        // first: the accepted context, translated, is accepted by the Aiken validator, so a refusal of a vector is the vector's.
        EvalResult control = ValidatorTest.evaluate(aiken.program(), retargetGenerated(context, julcPolicy, aiken.policy()));
        if (!control.isSuccess()) {
            String problem = key + ": the ill-typed vectors' unchanged control is refused by the Aiken validator (traces " + traces(control) + ")";
            MISMATCHES.add(problem);
            throw new AssertionError("ADR-0026 I2 (ill-typed vectors): " + problem);
        }
        for (var v : vectors.entrySet()) {
            EvalResult a = ValidatorTest.evaluate(aiken.program(), retargetGenerated(v.getValue(), julcPolicy, aiken.policy()));
            judge(key, v.getKey(), context, v.getValue(), a, () -> ValidatorTest.evaluate(julc, v.getValue()), arm);
        }
        // The params: both scripts applied to the same ill-typed params, the context retargeted to each applied hash.
        if (f.params != null) {
            for (ParamsVector pv : paramsVectors(f, aikenHex, julcPolicy)) {
                EvalResult a = ValidatorTest.evaluate(pv.aiken().program(), retargetGenerated(context, julcPolicy, pv.aiken().policy()));
                // #253 r8 C345: a params vector's "vector" is the edited params (its position is computed on them).
                judge(key, "params" + pv.label(), context, pv.params(), a,
                        () -> ValidatorTest.evaluate(pv.julc().program(), retargetGenerated(context, julcPolicy, pv.julc().policy())), arm);
            }
        }
    }

    /**
     * #245 r7 C230: what an ill-typed vector's verdicts are judged on: the evaluated arm ({@link org.julclang.state.testkit.RawArm}),
     * its check inventory (built only for a crossed case) and what the contract's policy mints (its kinds, #245 r8 C237);
     * #253 r8 C345: for a program with params, what a params vector is judged on ({@link ParamsEntry}; null: none).
     */
    record IllTypedArm(org.julclang.state.testkit.RawArm arm, java.util.function.Supplier<org.julclang.state.testkit.RawI8.Inventory> inventory,
                       org.julclang.state.testkit.LedgerShape.Mintable kinds, ParamsEntry params) {
        /** An arm with no params. */
        IllTypedArm(org.julclang.state.testkit.RawArm arm, java.util.function.Supplier<org.julclang.state.testkit.RawI8.Inventory> inventory,
                    org.julclang.state.testkit.LedgerShape.Mintable kinds) {
            this(arm, inventory, kinds, null);
        }
    }

    /**
     * #253 r8 C345 (the coordinator's ruling, option 2): what a params vector is judged on: the arm's entry-check steps as
     * the Aiken backend emits them ({@code AikenEmitter.paramsEntryPlan}, from the program's IR: {@code key <k>}, then
     * {@code check|decode <field> <kind>}; empty: the arm's method reads no params field and checks none), the params both
     * scripts were built with ({@code good}: the accepted base's), the build's trace mode, and whether the default and the
     * traced build's transitions are byte-identical ({@code transitionsDifference}: null if so).
     */
    record ParamsEntry(List<String> steps, PlutusData good, String build, String transitionsDifference) {
        public ParamsEntry {
            steps = List.copyOf(steps);
        }

        /** The arm's entry key ({@code #params:<word>.0}), or null (no step). */
        String key() {
            return steps.isEmpty() || !steps.get(0).startsWith("key ") ? null : steps.get(0).substring(4);
        }
    }

    /**
     * #253 r8 C345: the form the arm's params entry check takes on {@code edited} (the params a vector applies both
     * scripts to), computed from the emitted decode ({@link ParamsEntry#steps}), never from a trace. Each step reads its
     * field by position (a params value that is no constructor, or short of the field: a builtin failure, untraced); a field
     * equal to the good params' passes as it did on the accepted base; otherwise its kind decides: {@code int}/{@code bytes}
     * a leaf (another kind: untraced), {@code key} bytes (another kind: untraced) of 28 (else the entry key), {@code bool}
     * a constructor (another kind: untraced) with tag 0 or 1 and no field (else the entry key). {@code traces}: the refusal's
     * complete traces ({@code []} or the key alone), null when every step passes; {@code modelled} false at a step of
     * another kind (no position); {@code readsEdited}: the edit changes the whole params or a field the method reads.
     */
    record ParamsExpected(List<String> traces, boolean modelled, boolean readsEdited, String why) {}

    static ParamsExpected paramsExpected(ParamsEntry pe, PlutusData edited) {
        String key = pe.key();
        var reads = new java.util.TreeSet<Integer>();
        var steps = new ArrayList<String[]>();
        for (String st : pe.steps()) {
            if (st.startsWith("key ")) continue;
            String[] w = st.split(" ");
            steps.add(w);
            if (w[0].equals("decode")) reads.add(Integer.parseInt(w[1]));
        }
        var good = pe.good() instanceof PlutusData.ConstrData g ? g.fields() : List.<PlutusData>of();
        boolean whole = !(edited instanceof PlutusData.ConstrData);
        boolean readsEdited = whole && !reads.isEmpty();
        if (!whole) {
            var ef = ((PlutusData.ConstrData) edited).fields();
            for (int i : reads) {
                if (i >= ef.size() || i >= good.size() || !org.julclang.state.testkit.RawTranslation.same(ef.get(i), good.get(i))) readsEdited = true;
            }
        }
        for (String[] w : steps) {
            int i = Integer.parseInt(w[1]);
            String at = w[0] + " of field " + i + " (" + w[2] + ")";
            if (!(edited instanceof PlutusData.ConstrData ec)) return new ParamsExpected(List.of(), true, readsEdited, at + ": the params are no constructor (un_constr_data)");
            if (i >= ec.fields().size()) return new ParamsExpected(List.of(), true, readsEdited, at + ": no such field (head_list)");
            PlutusData x = ec.fields().get(i);
            if (i < good.size() && org.julclang.state.testkit.RawTranslation.same(x, good.get(i))) continue;
            switch (w[2]) {
                case "int" -> {
                    if (!(x instanceof PlutusData.IntData)) return new ParamsExpected(List.of(), true, readsEdited, at + ": not an integer (the leaf's kind check)");
                }
                case "bytes" -> {
                    if (!(x instanceof PlutusData.BytesData)) return new ParamsExpected(List.of(), true, readsEdited, at + ": not bytes (the leaf's kind check)");
                }
                case "key" -> {
                    if (!(x instanceof PlutusData.BytesData b)) return new ParamsExpected(List.of(), true, readsEdited, at + ": not bytes (un_b_data)");
                    if (b.value().length != 28) return new ParamsExpected(key == null ? null : List.of(key), key != null, readsEdited, at + ": " + b.value().length + " bytes (the guard)");
                }
                case "bool" -> {
                    if (!(x instanceof PlutusData.ConstrData c)) return new ParamsExpected(List.of(), true, readsEdited, at + ": no constructor (un_constr_data)");
                    boolean ok = (c.constructorTag().equals(BigInteger.ZERO) || c.constructorTag().equals(BigInteger.ONE)) && c.fields().isEmpty();
                    if (!ok) return new ParamsExpected(key == null ? null : List.of(key), key != null, readsEdited, at + ": not a Bool (the guard)");
                }
                default -> {
                    return new ParamsExpected(null, false, readsEdited, at + ": a kind not modelled");
                }
            }
        }
        return new ParamsExpected(null, true, readsEdited, "every step passes");
    }

    /**
     * #253 r7 C-params, r8 C345 (the coordinator's ruling, option 2): a params vector's D12 class 1 position, "the entry
     * check ({@code #params:}): a params field read only on a branch not taken". Only on an arm whose method reads the
     * field the vector edits (or a vector replacing the whole params, on an arm that reads any), from the program's IR,
     * and only where the emitted decode refuses the edit ({@link #paramsExpected}): its computed form is the position's,
     * {@link org.julclang.state.testkit.RawI8#refuseMore} admitting exactly that: untraced at a builtin, the arm's entry key
     * alone at a guard, in either build. Transitions that differ between the default and the traced build: no position
     * (judged a problem, never guessed). Else null.
     */
    static org.julclang.state.testkit.RawI8.Position paramsPosition(IllTypedArm arm, PlutusData edited) {
        if (arm == null || arm.arm() == null || arm.arm().word() == null || arm.params() == null || arm.params().transitionsDifference() != null) return null;
        var e = paramsExpected(arm.params(), edited);
        if (!e.modelled() || e.traces() == null || !e.readsEdited()) return null;
        return new org.julclang.state.testkit.RawI8.Position("1", "D12 class 1: the entry check (#params:), its emitted decode ("
                + arm.params().build() + " build): " + (e.traces().isEmpty() ? "untraced at a builtin" : "the entry key at a guard"),
                arm.arm().word(), e.traces().isEmpty() ? null : e.traces().get(0), 0);
    }

    /**
     * #245 r7 C230: an ill-typed vector's D12 position, or null. Only the spent datum is one: the vector edits the spent
     * input's inline state payload (and the script info's datum argument alike, {@link #spent}), at the spent input as both
     * validators resolve it, holding the own state's token (D12 class 2, the own state's typed decode; C231's identity:
     * {@link org.julclang.state.testkit.RawArm#ownStateAt}, {@link org.julclang.state.testkit.RawArm#onlyInlinePayload}).
     * The redeemer's, an output's datum's and the params' vectors are at no position here.
     */
    static org.julclang.state.testkit.RawI8.Position illTypedPosition(String label, PlutusData base, PlutusData vector,
                                                                      org.julclang.state.testkit.RawArm arm, org.julclang.state.testkit.LedgerShape.Mintable kinds) {
        if (arm == null || arm.word() == null || !label.startsWith("spent datum")) return null;
        int at = org.julclang.state.testkit.RawArm.spentAt(base);
        if (at < 0 || org.julclang.state.testkit.RawArm.ownStateAt(base, at, kinds, arm) == null
                || !org.julclang.state.testkit.RawArm.onlyInlinePayload(base, vector, 0, at)) return null;
        return new org.julclang.state.testkit.RawI8.Position("2", "D12 class 2: the own state's typed decode", arm.word(), null, 0);
    }

    /** An ill-typed vector's verdict class ({@code outcome}, as tallied), its problem (null: none) and its D12 admission (null: none). */
    record Judged(String outcome, String problem, String admitted) {}

    /**
     * #245 r7 C230: one ill-typed vector judged by the rules rule 8 applies (the shared decisions of
     * {@link org.julclang.state.testkit.RawI8}): both accept with the same complete trace lists (C217); the Aiken validator
     * never accepts what JuLC refuses (I2); JuLC accepts and Aiken refuses only at the vector's D12 position, at its entry
     * ({@link org.julclang.state.testkit.RawI8#refuseMore}, V1010); both refuse with the same complete trace lists, or a
     * crossed case D12 lists at that position ({@link org.julclang.state.testkit.RawI8#exception}). {@code base}: the
     * accepted context the vector edits.
     */
    static Judged judged(String key, String label, PlutusData base, PlutusData vector, EvalResult a, EvalResult j, IllTypedArm arm) {
        String where = key + ": the " + label + " vector";
        if (a.isSuccess() && j.isSuccess()) return new Judged("both accept", acceptedTraces(where, a.traces(), j.traces()), null);
        if (a.isSuccess()) {
            return new Judged("Aiken accepts, JuLC refuses (I2 violated)",
                    where + ": the Aiken validator ACCEPTS what the JuLC validator refuses (I2; JuLC traces " + j.traces() + ")", null);
        }
        // #253 r7 C-params, r8 C345: a params vector's position is class 1's entry check, computed on the edited params
        // ({@code vector}) from the emitted decode (paramsPosition); transitions that differ by build fail, never guessed.
        boolean params = label.startsWith("params");
        if (params && arm != null && arm.params() != null && arm.params().transitionsDifference() != null
                && (j.isSuccess() || !org.julclang.state.testkit.RawI8.same(a.traces(), j.traces()))) {
            return new Judged(j.isSuccess() ? "JuLC accepts, Aiken refuses" : "both refuse", where + ": the expected form of a params refusal is not computable: "
                    + arm.params().transitionsDifference() + " (Aiken traces " + a.traces() + ", JuLC traces " + j.traces() + ")", null);
        }
        var p = arm == null ? null : params ? paramsPosition(arm, vector) : illTypedPosition(label, base, vector, arm.arm(), arm.kinds());
        if (j.isSuccess()) {
            var c = org.julclang.state.testkit.RawI8.refuseMore(p, a.traces());
            return c != null ? new Judged("JuLC accepts, Aiken refuses", null, c.description())
                    : new Judged("JuLC accepts, Aiken refuses", where + ": the Aiken validator refuses what the JuLC validator accepts, "
                    + (p == null ? "at no D12 position" : "past the entry of " + p.description()) + " (Aiken traces " + a.traces() + ")", null);
        }
        if (org.julclang.state.testkit.RawI8.same(a.traces(), j.traces())) return new Judged("both refuse", null, null);
        String x = p == null ? null : org.julclang.state.testkit.RawI8.exception(p, arm.inventory().get(), a.traces(), j.traces());
        return x != null ? new Judged("both refuse", null, x)
                : new Judged("both refuse", where + ": both refuse, with different trace lists: Aiken " + a.traces() + ", JuLC " + j.traces(), null);
    }

    /** The ill-typed vectors admitted at a D12 position (a refuse-more row or a crossed case), by place and admission. */
    static final Map<String, Integer> ILL_TYPED_ADMITTED = new ConcurrentHashMap<>();

    /** Tallies one vector's verdicts and judges it ({@link #judged}); a problem goes to the leg's gate ({@link #MISMATCHES}), thrown. */
    private static void judge(String key, String label, PlutusData base, PlutusData vector, EvalResult a,
                              java.util.function.Supplier<EvalResult> julc, IllTypedArm arm) {
        judge(key, label, base, vector, a, julc.get(), arm, MISMATCHES);
    }

    /** {@link #judge}, its problems into {@code gate}: the five-way gate's list ({@link #MISMATCHES}) in every run. */
    static void judge(String key, String label, PlutusData base, PlutusData vector, EvalResult a, EvalResult j, IllTypedArm arm, List<String> gate) {
        Judged r = judged(key, label, base, vector, a, j, arm);
        if (SEEDED.get()) {
            ILL_TYPED.merge(r.outcome(), 1, Integer::sum);
            ILL_TYPED_BY_PLACE.merge(place(label) + ": " + r.outcome(), 1, Integer::sum);
        } else {
            ILL_TYPED_OTHER.merge(r.outcome(), 1, Integer::sum);
        }
        if (r.admitted() != null) ILL_TYPED_ADMITTED.merge(place(label) + ": " + r.outcome() + ": " + r.admitted(), 1, Integer::sum);
        if (r.problem() != null) {
            gate.add(r.problem());
            throw new AssertionError("ADR-0026 I2/I8 (ill-typed vectors): " + r.problem());
        }
    }

    /** A vector label's place and depth: {@code redeemer}, {@code spent datum}, {@code output datum} or {@code params}. */
    static String place(String label) {
        String where = label.startsWith("output ") ? "output datum" : label.startsWith("spent datum") ? "spent datum"
                : label.startsWith("params") ? "params" : "redeemer";
        int depth = 0;
        int at = label.indexOf(':');
        if (at >= 0) for (char ch : label.substring(at).toCharArray()) if (ch == '.' || ch == '[' || ch == '{') depth++;
        return where + " depth " + depth;
    }

    /**
     * {@code context} with the datum the spending input holds ({@code from}) replaced by {@code to} in exactly two places:
     * the script info's {@code Some(datum)} and the inline datum of the transaction input whose reference is {@code ref}
     * (the input being spent; review C5 on #242). Every other datum, an equal continuing output's included, is unchanged.
     * The spending input must be among the inputs with that inline datum: anything else is a harness bug, never a vector.
     */
    static PlutusData spent(PlutusData context, PlutusData ref, PlutusData from, PlutusData to) {
        var c = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) c.fields().get(0);
        var inputs = ((PlutusData.ListData) info.fields().get(0)).items();
        var newInputs = new ArrayList<>(inputs);
        int found = 0;
        for (int i = 0; i < inputs.size(); i++) {
            if (!(inputs.get(i) instanceof PlutusData.ConstrData in) || !same(in.fields().get(0), ref)) continue;
            var out = (PlutusData.ConstrData) in.fields().get(1);
            if (!(out.fields().get(2) instanceof PlutusData.ConstrData od && tagIs(od, 2) && same(od.fields().get(0), from))) {
                throw new IllegalStateException("ADR-0026 ill-typed vectors: the spending input " + ref + " does not hold the spent datum inline");
            }
            newInputs.set(i, with(in, 1, with(out, 2, new PlutusData.ConstrData(2, List.of(to)))));
            found++;
        }
        if (found != 1) throw new IllegalStateException("ADR-0026 ill-typed vectors: " + found + " inputs spend " + ref);
        var si = (PlutusData.ConstrData) c.fields().get(2);
        PlutusData withInputs = with(context, 0, with(info, 0, new PlutusData.ListData(newInputs)));
        return with(withInputs, 2, with(si, 1, new PlutusData.ConstrData(0, List.of(to))));
    }

    /**
     * A value's ill-typed variants, by label ({@code ": <path> <variant>"}): the value of another kind; a constructor with
     * a trailing field, of an unknown constructor, or short of its last field; a non-empty list with an item of another
     * kind than its first (an empty list's element type is unknown here, and {@code [0]} may be of it: no vector; review
     * C16 on #242); and, {@code depth} levels down, the same in every field of a constructor (the generated state's later
     * fields too, C16), a list's first two items and a map's first two values (and each of those keys of another kind).
     */
    static Map<String, PlutusData> variants(PlutusData x, int depth) {
        var out = new java.util.LinkedHashMap<String, PlutusData>();
        variants(x, depth, ":", out::put);
        return out;
    }

    private static void variants(PlutusData x, int depth, String path, java.util.function.BiConsumer<String, PlutusData> out) {
        out.accept(path + " of another kind", otherKind(x));
        if (x instanceof PlutusData.ConstrData c) {
            var trailing = new ArrayList<>(c.fields());
            trailing.add(PlutusData.integer(java.math.BigInteger.ZERO));
            out.accept(path + " with a trailing field", new PlutusData.ConstrData(c.constructorTag(), trailing));
            out.accept(path + " of an unknown constructor", new PlutusData.ConstrData(c.constructorTag().add(BigInteger.valueOf(17)), c.fields()));
            if (!c.fields().isEmpty()) out.accept(path + " short of its last field", new PlutusData.ConstrData(c.constructorTag(), c.fields().subList(0, c.fields().size() - 1)));
            if (depth > 0) {
                for (int i = 0; i < c.fields().size(); i++) {
                    int at = i;
                    variants(c.fields().get(i), depth - 1, path + "." + i, (k, v) -> out.accept(k, with(c, at, v)));
                }
            }
        } else if (x instanceof PlutusData.ListData l) {
            if (!l.items().isEmpty()) {
                var more = new ArrayList<>(l.items());
                more.add(otherKind(l.items().get(0)));
                out.accept(path + " with an item of another kind", new PlutusData.ListData(more));
            }
            if (depth > 0) {
                for (int i = 0; i < Math.min(2, l.items().size()); i++) {
                    int at = i;
                    variants(l.items().get(i), depth - 1, path + "[" + i + "]", (k, v) -> {
                        var items = new ArrayList<>(l.items());
                        items.set(at, v);
                        out.accept(k, new PlutusData.ListData(items));
                    });
                }
            }
        } else if (x instanceof PlutusData.MapData m && depth > 0) {
            for (int i = 0; i < Math.min(2, m.entries().size()); i++) {
                int at = i;
                var en = m.entries().get(i);
                variants(en.value(), depth - 1, path + "{" + i + "}", (k, v) -> {
                    var es = new ArrayList<>(m.entries());
                    es.set(at, new PlutusData.Pair(en.key(), v));
                    out.accept(k, new PlutusData.MapData(es));
                });
                var es = new ArrayList<>(m.entries());
                es.set(at, new PlutusData.Pair(otherKind(en.key()), en.value()));
                out.accept(path + "{" + i + "} key of another kind", new PlutusData.MapData(es));
            }
        }
    }

    /**
     * Per datum arity (the spent state's number of fields), the top-level fields the ill-typed vectors varied (review C16
     * on #242): {@link FiveWayFuzzTest} requires every field of every arity seen to be varied. Generated seeds only (C171).
     */
    static final Map<Integer, java.util.Set<Integer>> FIELDS_VARIED = new ConcurrentHashMap<>();

    private static void fieldCoverage(PlutusData datum, java.util.Set<String> labels) {
        if (!(datum instanceof PlutusData.ConstrData c) || !SEEDED.get()) return;   // C171: a generated seed's only
        var varied = FIELDS_VARIED.computeIfAbsent(c.fields().size(), k -> ConcurrentHashMap.newKeySet());
        var m = java.util.regex.Pattern.compile("^:\\.(\\d+)[ .\\[{]");
        for (String l : labels) {
            var x = m.matcher(l);
            if (x.find()) varied.add(Integer.parseInt(x.group(1)));
        }
    }

    /** The fields of {@link #FIELDS_VARIED} that no vector varied, by arity; empty when every field was. */
    static Map<Integer, java.util.Set<Integer>> fieldsNotVaried() {
        var out = new java.util.TreeMap<Integer, java.util.Set<Integer>>();
        FIELDS_VARIED.forEach((arity, varied) -> {
            var missing = new java.util.TreeSet<Integer>();
            for (int i = 0; i < arity; i++) if (!varied.contains(i)) missing.add(i);
            if (!missing.isEmpty()) out.put(arity, missing);
        });
        return out;
    }

    /** A params vector: its label, and the JuLC and the Aiken script applied to the same ill-typed params. */
    private record ParamsVector(String label, PlutusData params, Script julc, Script aiken) {}

    private static final Map<String, List<ParamsVector>> PARAMS_VECTORS = new ConcurrentHashMap<>();

    /**
     * The params vectors of {@code f}'s program (two levels of {@link #variants} of its params' data), each script applied
     * to them once and kept. The JuLC script applied to the good params must be the harness's (its hash), so that the
     * vectors vary the params and nothing else.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static List<ParamsVector> paramsVectors(FourWay f, String aikenHex, byte[] julcPolicy) {
        PlutusData good = StateHarness.data(f.java(f.params));
        String julcHex = org.julclang.state.runtime.ValidatorScripts.output(f.spec.validatorClass()).cborHex();
        return PARAMS_VECTORS.computeIfAbsent(julcHex + "|" + aikenHex + "|" + good, k -> {
            Script julcGood = applied(f.spec, julcHex, good);
            if (!Arrays.equals(julcGood.policy(), julcPolicy)) {
                throw new IllegalStateException(f.name + ": the JuLC script applied to its params is not the harness's script");
            }
            var out = new ArrayList<ParamsVector>();
            for (var w : variants(good, 2).entrySet()) {
                out.add(new ParamsVector(w.getKey(), w.getValue(), applied(f.spec, julcHex, w.getValue()), applied(f.spec, aikenHex, w.getValue())));
            }
            return List.copyOf(out);
        });
    }

    /** {@code cborHex} (an unapplied script) applied to the params {@code data}, decoded, with its hash. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Script applied(ContractSpec spec, String cborHex, PlutusData data) {
        try {
            var s = new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                    spec.maxValidityMs(), spec.stakeSelf(), cborHex, spec.mapFields(), spec.keyed());
            var applied = StateContractHandle.scriptFor(s, data);
            return new Script(UplcFlatDecoder.decodeProgram(unwrap(HexFormat.of().parseHex(applied.getCborHex()))), applied.getScriptHash(), applied.getCborHex());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static PlutusData otherKind(PlutusData x) {
        return x instanceof PlutusData.IntData ? PlutusData.bytes(new byte[0]) : PlutusData.integer(java.math.BigInteger.ZERO);
    }

    static PlutusData with(PlutusData c, int i, PlutusData x) {
        var cc = (PlutusData.ConstrData) c;
        var fs = new ArrayList<>(cc.fields());
        fs.set(i, x);
        return new PlutusData.ConstrData(cc.constructorTag(), fs);
    }

    /** Whether {@code c}'s constructor tag is {@code tag}, by the full tag (#234 r13 C194: tag() refuses one outside an int). */
    static boolean is(PlutusData.ConstrData c, int tag) {
        return c.constructorTag().equals(java.math.BigInteger.valueOf(tag));
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    static Script script(ContractSpec spec, Object params, String cborHex) {
        String key = spec.name() + "|" + cborHex + (params == null ? "" : "|" + StateHarness.data(params));
        return SCRIPTS.computeIfAbsent(key, k -> build(spec, params, cborHex));
    }

    /** The script of {@code cborHex} (a {@code .plutus.json}'s), its params applied. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Script build(ContractSpec spec, Object params, String cborHex) {
        {
            try {
                var aikenSpec = new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                        spec.maxValidityMs(), spec.stakeSelf(), cborHex, spec.mapFields(), spec.keyed());
                // A traced build is applied for evaluation only (it may exceed the reference-script bound); a default build
                // through the runtime, held to the bound.
                var s = TRACES ? org.julclang.state.testkit.EvaluationScripts.forEvaluationOnly(aikenSpec, params)
                        : StateContractHandle.scriptFor(aikenSpec, params);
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

    /**
     * Per contract, the contexts {@link #forOther} cannot translate (#253 V605, V602: a position it does not rename names the
     * script), with the reason: the leg skips them, and the native pass ({@link AikenLegM3NativeTest}) compares them.
     */
    static final Map<String, List<String>> M3_UNTRANSLATED = new ConcurrentHashMap<>();

    /**
     * #253 C180 (m1d C180): the contexts the M3 leg may skip, exactly: the certificates past Conway's (tags 11, 12 and 255
     * for StakedVault; 11 and 12 for Steward) of JscV2M3cAttackTest's A37, no V3 TxCert (retarget refuses them as
     * malformed; the native pass compares them). Each as M3_UNTRANSLATED records it: contract, then test, position, purpose
     * and reason, hashes masked ({@link #hashesMasked}). ADR-0026 M4: none for the M4 contracts (none certifies).
     */
    static final List<String> M3_EXPECTED_UNTRANSLATED = onM4() ? List.of() : expectedUntranslated();

    private static List<String> expectedUntranslated() {
        String test = "[engine:junit-jupiter]/[class:org.julclang.state.toolchain.JscV2M3cAttackTest]/[method:aCertificatePastConway_isRefused_notTakenByTheLastArm()]";
        // #234 r12 (e5f1e35c): retarget validates the whole V3 context first, so a TxCert tag past Conway's (0-10) is
        // refused as malformed, the certificate's own script credential masked (it is the JuLC build's hash). #234 r14
        // (87f8a8ae): the message renders the data briefly (to a bounded depth and length).
        String why = " CERTIFY (certifying): not retargeted: malformed: a TxCert of another shape: Constr ";
        String cred = " [Constr 1 [#<hash>]";
        var out = new ArrayList<String>();
        int i = 1;
        for (int tag : new int[]{11, 12, 255}) out.add("StakedVault " + test + " #" + i++ + why + tag + cred + ", Constr 1 []]");
        i = 6;
        for (int tag : new int[]{11, 12}) out.add("Steward " + test + " #" + i++ + why + tag + cred + "]");
        return List.copyOf(out);
    }

    /** {@code message} with every script-sized hash (28 or 32 bytes in hex) as {@code <hash>}: the same in both builds. */
    static String hashesMasked(String message) {
        return String.valueOf(message).replaceAll("(?<![0-9a-fA-F])([0-9a-fA-F]{64}|[0-9a-fA-F]{56})(?![0-9a-fA-F])", "<hash>");
    }

    /** #253 C180: the skipped contexts that are not expected, and the expected ones that were not skipped (empty: as pinned). */
    static List<String> untranslatedProblems(Map<String, List<String>> skipped, List<String> expected) {
        var actual = new ArrayList<String>();
        skipped.forEach((c, l) -> {
            synchronized (l) {
                l.forEach(x -> actual.add(c + " " + x));
            }
        });
        var problems = new ArrayList<String>();
        var left = new ArrayList<>(expected);
        for (String x : actual) if (!left.remove(x)) problems.add("skipped, not expected: " + x);
        for (String x : left) problems.add("expected, not skipped: " + x);
        return problems;
    }

    // ------------------------------------------------------------------ #253 V601: the native pass

    /**
     * #253 V601: the native pass ({@code joust.aiken.leg.native}, the task {@code aikenLegM3NativeTest}). Every M3 harness
     * the classes build ({@link FourWay#harnessFor}, {@link #of}) is the Aiken build's ({@link #nativeHarness}): each test
     * builds its transactions for the Aiken scripts, with no renaming, and its own assertions check the Aiken verdicts
     * against the JVM's and the interpreters'. Every evaluation is recorded ({@link #record}), as the JuLC run records its
     * own; {@link AikenLegM3NativeTest} pairs the two runs' records by test and position and compares verdicts and whole
     * trace lists. This is the authoritative comparison; the leg ({@link #observeM3}) stays for the budgets and for the
     * contexts only a translation can reach (rule 8's edits after #245).
     */
    static final boolean NATIVE = Boolean.getBoolean("joust.aiken.leg.native");
    /** The directory both runs write their records to ({@code julc.jsonl}, {@code aiken.jsonl}). */
    static final String RECORDS = System.getProperty("joust.aiken.leg.records");
    /** The test running now (the launcher's listener sets it; the classes run one test at a time). */
    static volatile String currentTest = "?";
    private static final Map<String, Integer> NEXT_INDEX = new ConcurrentHashMap<>();
    /** This run's records, in evaluation order. */
    static final List<Map<String, Object>> RECORDED = java.util.Collections.synchronizedList(new ArrayList<>());
    /** Native pass: per contract, the applied Aiken scripts over the reference-script bound (evaluated for evaluation only). */
    static final Map<String, String> NATIVE_OVER_BOUND = new ConcurrentHashMap<>();

    /** The M3 contract of {@code spec} (its validator class's name without "Validator"), or null. */
    static String m3Name(ContractSpec<?> spec) {
        Class<?> v = spec.validatorClass();
        if (v == null || !v.getPackageName().equals(FourWay.PKG) || !v.getSimpleName().endsWith("Validator")) return null;
        String name = v.getSimpleName().substring(0, v.getSimpleName().length() - "Validator".length());
        return M3.contains(name) ? name : null;
    }

    static String cborOf(String contract) {
        try {
            return new ObjectMapper().readTree(Files.readString(scriptFile(contract))).get("cborHex").asText();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The native pass's harness of an M3 contract: {@code spec} with the contract's Aiken script (examples:dsl-aiken-m3's
     * build of the build being compared), its params applied. A script over the reference-script bound (traced builds only)
     * is applied for evaluation only, recorded in {@link #NATIVE_OVER_BOUND}.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static StateHarness<?> nativeHarness(String contract, ContractSpec<?> spec, Object javaParams) {
        var a = new ContractSpec(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                spec.maxValidityMs(), spec.stakeSelf(), cborOf(contract), spec.mapFields(), spec.keyed());
        try {
            return javaParams == null ? StateHarness.of(a) : StateHarness.of(a, javaParams);
        } catch (org.julclang.state.runtime.JoustException overBound) {
            NATIVE_OVER_BOUND.put(contract, overBound.getMessage());
            return StateHarness.forEvaluationOnly(a, javaParams);
        }
    }

    /** The native pass's observer: {@code harness} must be the Aiken build's; each evaluation is recorded. */
    @SuppressWarnings({"rawtypes"})
    private static void observeNative(String contract, StateHarness<?> harness, ContractSpec spec, Object javaParams, String cborHex) {
        Script aiken = M3_TRACES ? evaluationOnly(spec, javaParams, cborHex) : script(spec, javaParams, cborHex);
        if (!Arrays.equals(harness.policy(), aiken.policy())) {
            throw new IllegalStateException(contract + ": the native pass's harness is not the Aiken build (" + HexFormat.of().formatHex(harness.policy())
                    + ", the Aiken script's hash " + HexFormat.of().formatHex(aiken.policy()) + ")");
        }
        harness.buildInLedgerOrder();   // #253 C187: as observeM3
        PlutusData paramsData = javaParams == null ? null : javaParams instanceof PlutusData d ? d
                : org.julclang.clientlib.PlutusDataAdapter.fromClientLib(org.julclang.clientlib.PlutusDataAdapter.convert(javaParams));
        boolean staked = spec.stakeSelf();
        SCRIPT_NAMES.put(HexFormat.of().formatHex(aiken.policy()), contract);
        if (staked) STAKED_CONTRACTS.add(contract);
        harness.observer((key, context, result) -> broken(contract, key, () -> {
            // #253 C187: as observed (built in ledger order), never reordered here
            record(contract, key, harness.program(), harness.policy(), context, result, paramsData, staked);
            return null;
        }));
    }

    /**
     * Records one evaluation (the context in ledger order, as the leg evaluates it) and, for a spend, the own input's value
     * under three order-relative malformations ({@link #valueEdits}): the same malformation on both backends, whatever
     * either script's hash (#253 V602).
     */
    static Map<String, Object> record(String contract, String key, Program program, byte[] policy, PlutusData ordered, EvalResult result,
                                      PlutusData params, boolean staked) {
        String k = maskedKey(key);
        var main = add(contract, k, vectorId(ordered, policy, params), result);
        if (staked) {
            var e = StakedEvaluation.of(main, contract, params, ordered, result);
            STAKED.add(e);
            STAKED_POLICY.put(e.at(), policy.clone());   // #253 r7 C334: the native edit's vector id masks this hash
        }
        if (k.startsWith("SPEND")) {
            var edits = new ArrayList<Map<String, Object>>();
            EDITS_OF.put(main, edits);
            for (var e : valueEdits(ordered, policy).entrySet()) {
                EvalResult r = ValidatorTest.evaluate(program, e.getValue());
                var edit = add(contract, k + " / " + e.getKey(), vectorId(e.getValue(), policy, params), r);
                edits.add(edit);
                // #253 C142: the value edits too (every recorded evaluation of a stakeSelf contract is replayed).
                if (staked) STAKED.add(StakedEvaluation.of(edit, contract, params, e.getValue(), r));
            }
        }
        return main;
    }

    /** #253 V615: each main record's value-edit records (by identity), marked with it. */
    static final Map<Map<String, Object>, List<Map<String, Object>>> EDITS_OF =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());

    /** #253 C141, V615: {@code main} and every value edit recorded with it are untranslated (parity only, never kill evidence). */
    static void markUntranslated(Map<String, Object> main) {
        main.put("untranslated", true);
        for (var edit : EDITS_OF.getOrDefault(main, List.of())) edit.put("untranslated", true);
    }

    /** The script info's purpose, by name (V3 ScriptInfo: minting, spending, rewarding, certifying, voting, proposing). */
    static String purposeName(PlutusData context) {
        BigInteger wide = ((PlutusData.ConstrData) ((PlutusData.ConstrData) context).fields().get(2)).constructorTag();
        // #253 C143: by the full tag (a context the native pass records unvalidated may carry any).
        int tag = wide.signum() >= 0 && wide.bitLength() < 8 ? wide.intValueExact() : -1;
        return switch (tag) {
            case 0 -> "minting";
            case 1 -> "spending";
            case 2 -> "rewarding";
            case 3 -> "certifying";
            case 4 -> "voting";
            case 5 -> "proposing";
            default -> "purpose " + wide;
        };
    }

    /**
     * #253 C130: a stable id of the vector an evaluation ran (with the test and the key, which names the purpose and any
     * value edit): a digest of its context with what depends on the script's own hash masked, so the JuLC run's and the
     * native run's contexts of one vector have one id, and two vectors with the same outcome have two. Masked: the
     * script's hash, its reward ref ({@code blake2b_256}), the transaction id (field 11, a digest of the body), and each
     * purpose's target ({@code blake2b_224} of the script info, by its position in the redeemer map; the context's own),
     * the other M3 contracts' scripts by name, the purpose targets the own script can have ({@link #derivedTargets}) and the
     * hashes a test derives from it ({@link #DERIVED}), a hash one byte from any of these as near it; a map keyed by them in
     * one order. Every other byte string is kept (#253 C138: V610's ordinal renaming merged independent constants), and the
     * applied params and the scenario ({@link #scenario}) are part of the identity.
     */
    static String vectorId(PlutusData ordered, byte[] policy, PlutusData params) {
        return vectorId(ordered, policy, params, scenario());
    }

    /** #253 r7 C334: {@link #vectorId(PlutusData, byte[], PlutusData)} under a given scenario (a recorded one, after the test). */
    static String vectorId(PlutusData ordered, byte[] policy, PlutusData params, String scenario) {
        var hex = HexFormat.of();
        var sc = (PlutusData.ConstrData) ordered;
        var subst = new java.util.HashMap<String, String>();
        subst.put(hex.formatHex(policy), "own policy");
        subst.put(hex.formatHex(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(policy)), "own reward ref");
        // The other M3 contracts' scripts the run attached (each run's own build: a migration's successor, a reader's
        // partner), by contract name.
        SCRIPT_NAMES.forEach((h, c) -> {
            subst.putIfAbsent(h, "script " + c);
            subst.putIfAbsent(hex.formatHex(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(hex.parseHex(h))), "reward ref " + c);
        });
        if (sc.fields().get(0) instanceof PlutusData.ConstrData info) {
            if (info.fields().size() > 11 && info.fields().get(11) instanceof PlutusData.BytesData t) subst.put(hex.formatHex(t.value()), "transaction id");
            if (info.fields().size() > 9 && info.fields().get(9) instanceof PlutusData.MapData redeemers) {
                for (int i = 0; i < redeemers.entries().size(); i++) subst.putIfAbsent(hex.formatHex(purposeTarget(redeemers.entries().get(i).key())), "target " + i);
            }
        }
        subst.putIfAbsent(hex.formatHex(purposeTarget(sc.fields().get(2))), "own target");
        // #253 C138: the targets of the purposes the own script can have in this transaction (an approval may name one the
        // redeemer map does not hold: a governor approving another index or kind), each depending on the own hash.
        derivedTargets(sc, policy).forEach((h, name) -> subst.putIfAbsent(h, name));
        // #253 C138: hashes a test derives from the own script outside the transaction (an approval's target for another
        // script info), registered by the test under a name that is the same in both builds.
        DERIVED.forEach((h, name) -> subst.putIfAbsent(h, name));
        // #253 C138: only the build-dependent hashes above are masked; every other byte string (a test's constant: a pool, a
        // key, a datum) stays as it is, so independent constants keep their evaluations apart. The applied params (masked
        // alike) and the scenario (the test's label for the call or attack, as both builds run it) are part of the identity.
        // #253 r3 follow-up: a content digest of the masked data, computed with an explicit stack (never recursion), so
        // data of any depth (a 100,000-level opaque datum) gets its id; equal to the masked tree's identity: the same
        // masked bytes, tags, integers, shapes and, for a hash-keyed map, its entries in one order.
        var sha = sha256();
        sha.update("joust-vector-v2".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        sha.update(maskedDigest(ordered, subst).digest());
        if (params == null) sha.update((byte) 0);
        else {
            sha.update((byte) 1);
            sha.update(maskedDigest(params, subst).digest());
        }
        sha.update(scenario.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String id = hex.formatHex(sha.digest()).substring(0, 24);
        if (VECTOR_DUMP != null) {   // debugging only: renders the masked tree (recursive; never on in the suites)
            PlutusData m = new PlutusData.ListData(List.of(masked(ordered, subst),
                    params == null ? new PlutusData.ConstrData(1, List.of()) : new PlutusData.ConstrData(0, List.of(masked(params, subst))),
                    PlutusData.bytes(scenario.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
            try {
                Path dir = Path.of(VECTOR_DUMP, NATIVE ? "aiken" : "julc");
                Files.createDirectories(dir);
                Files.writeString(dir.resolve(id + ".txt"), m.toString());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return id;
    }

    /**
     * #253 C138: the purpose targets ({@link #purposeTarget}) the own script's purposes in {@code sc}'s transaction can have,
     * by name: minting under its policy, rewarding under its script credential, voting as a committee member or DRep under
     * it, certifying each of the transaction's certificates and the script info's at each index up to their count, and
     * proposing each proposal procedure likewise. Each depends on the own hash, so the two builds' have different bytes.
     */
    static Map<String, String> derivedTargets(PlutusData.ConstrData sc, byte[] policy) {
        var hex = HexFormat.of();
        var out = new java.util.LinkedHashMap<String, String>();
        PlutusData own = PlutusData.bytes(policy.clone());
        PlutusData cred = new PlutusData.ConstrData(1, List.of(own));
        out.putIfAbsent(hex.formatHex(purposeTarget(new PlutusData.ConstrData(0, List.of(own)))), "minting target");
        out.putIfAbsent(hex.formatHex(purposeTarget(new PlutusData.ConstrData(2, List.of(cred)))), "rewarding target");
        for (int v : new int[]{0, 1}) {
            out.putIfAbsent(hex.formatHex(purposeTarget(new PlutusData.ConstrData(4, List.of(new PlutusData.ConstrData(v, List.of(cred)))))), "voting target " + v);
        }
        var certs = new ArrayList<PlutusData>();
        var proposals = new ArrayList<PlutusData>();
        if (sc.fields().get(0) instanceof PlutusData.ConstrData info && info.fields().size() > 13) {
            if (info.fields().get(5) instanceof PlutusData.ListData l) certs.addAll(l.items());
            if (info.fields().get(13) instanceof PlutusData.ListData l) proposals.addAll(l.items());
        }
        if (sc.fields().get(2) instanceof PlutusData.ConstrData si && si.fields().size() == 2) {
            if (BigInteger.valueOf(3).equals(si.constructorTag())) certs.add(si.fields().get(1));
            if (BigInteger.valueOf(5).equals(si.constructorTag())) proposals.add(si.fields().get(1));
        }
        for (int kind : new int[]{3, 5}) {
            var items = kind == 3 ? certs : proposals;
            for (int c = 0; c < items.size(); c++) {
                if (!mentions(items.get(c), policy)) continue;
                for (int i = 0; i <= items.size(); i++) {
                    out.putIfAbsent(hex.formatHex(purposeTarget(new PlutusData.ConstrData(kind, List.of(PlutusData.integer(i), items.get(c))))),
                            (kind == 3 ? "certifying" : "proposing") + " target " + c + "@" + i);
                }
            }
        }
        return out;
    }

    /** #253 C143: whether {@code c}'s constructor tag is {@code tag}, by the full tag (never narrowed to an int). */
    static boolean tagIs(PlutusData.ConstrData c, int tag) {
        return c.constructorTag().equals(BigInteger.valueOf(tag));
    }

    /** Whether {@code d} holds the bytes {@code h} anywhere (an explicit stack: data of any depth). */
    static boolean mentions(PlutusData d, byte[] h) {
        var pending = new java.util.ArrayDeque<PlutusData>();
        pending.push(d);
        while (!pending.isEmpty()) {
            switch (pending.pop()) {
                case PlutusData.BytesData b -> {
                    if (Arrays.equals(b.value(), h)) return true;
                }
                case PlutusData.ConstrData c -> c.fields().forEach(pending::push);
                case PlutusData.ListData l -> l.items().forEach(pending::push);
                case PlutusData.MapData m -> m.entries().forEach(e -> {
                    pending.push(e.key());
                    pending.push(e.value());
                });
                case PlutusData.IntData i -> { }
            }
        }
        return false;
    }

    /**
     * Structural equality with an explicit stack (#253 r3 follow-up: {@code PlutusData.equals} recurses, so a deep opaque
     * payload compared with it overflows the stack).
     */
    static boolean same(PlutusData a, PlutusData b) {
        var xs = new java.util.ArrayDeque<PlutusData>();
        var ys = new java.util.ArrayDeque<PlutusData>();
        xs.push(a);
        ys.push(b);
        while (!xs.isEmpty()) {
            PlutusData x = xs.pop(), y = ys.pop();
            if (x == y) continue;
            switch (x) {
                case PlutusData.ConstrData c -> {
                    if (!(y instanceof PlutusData.ConstrData d) || !c.constructorTag().equals(d.constructorTag()) || c.fields().size() != d.fields().size()) return false;
                    for (int i = 0; i < c.fields().size(); i++) { xs.push(c.fields().get(i)); ys.push(d.fields().get(i)); }
                }
                case PlutusData.ListData l -> {
                    if (!(y instanceof PlutusData.ListData k) || l.items().size() != k.items().size()) return false;
                    for (int i = 0; i < l.items().size(); i++) { xs.push(l.items().get(i)); ys.push(k.items().get(i)); }
                }
                case PlutusData.MapData m -> {
                    if (!(y instanceof PlutusData.MapData n) || m.entries().size() != n.entries().size()) return false;
                    for (int i = 0; i < m.entries().size(); i++) {
                        xs.push(m.entries().get(i).key());
                        ys.push(n.entries().get(i).key());
                        xs.push(m.entries().get(i).value());
                        ys.push(n.entries().get(i).value());
                    }
                }
                case PlutusData.IntData i -> {
                    if (!(y instanceof PlutusData.IntData j) || !i.value().equals(j.value())) return false;
                }
                case PlutusData.BytesData bb -> {
                    if (!(y instanceof PlutusData.BytesData cc) || !Arrays.equals(bb.value(), cc.value())) return false;
                }
            }
        }
        return true;
    }

    private static java.security.MessageDigest sha256() {
        try {
            return java.security.MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A node's digest in {@link #maskedDigest}, and whether it holds a masked hash. */
    record Digest(byte[] digest, boolean touched) {}

    private static final Object EXPANDED = new Object();

    /**
     * #253 r3 follow-up: the content digest of {@code d} as {@link #masked} masks it, computed bottom-up with an explicit
     * stack (no recursion: data of any depth). A byte string hashes as its masked bytes ({@code <name>}, by {@code subst} or
     * {@link #near}); an integer as its value; a constructor as its full tag and its fields' digests; a list as its items';
     * a map as its entries' (each the key's and the value's digests), sorted by those digests when a key holds a masked hash
     * (an order that depends on the hashes: one order for both builds).
     */
    static Digest maskedDigest(PlutusData d, Map<String, String> subst) {
        var work = new java.util.ArrayDeque<Object>();
        var done = new java.util.ArrayDeque<Digest>();
        work.push(d);
        while (!work.isEmpty()) {
            Object top = work.pop();
            if (top == EXPANDED) {
                PlutusData n = (PlutusData) work.pop();
                int k = switch (n) {
                    case PlutusData.ConstrData c -> c.fields().size();
                    case PlutusData.ListData l -> l.items().size();
                    case PlutusData.MapData m -> 2 * m.entries().size();
                    default -> 0;
                };
                var kids = new Digest[k];
                for (int i = k - 1; i >= 0; i--) kids[i] = done.pop();
                var sha = sha256();
                boolean touched = false;
                switch (n) {
                    case PlutusData.ConstrData c -> {
                        byte[] tag = c.constructorTag().toByteArray();
                        sha.update((byte) 0);
                        sha.update(java.nio.ByteBuffer.allocate(8).putInt(tag.length).putInt(k).array());
                        sha.update(tag);
                        for (Digest x : kids) { sha.update(x.digest()); touched |= x.touched(); }
                    }
                    case PlutusData.ListData l -> {
                        sha.update((byte) 1);
                        sha.update(java.nio.ByteBuffer.allocate(4).putInt(k).array());
                        for (Digest x : kids) { sha.update(x.digest()); touched |= x.touched(); }
                    }
                    case PlutusData.MapData m -> {
                        var pairs = new ArrayList<byte[]>();
                        boolean hashKeyed = false;
                        for (int i = 0; i < k; i += 2) {
                            var pe = sha256();
                            pe.update(kids[i].digest());
                            pe.update(kids[i + 1].digest());
                            pairs.add(pe.digest());
                            hashKeyed |= kids[i].touched();
                            touched |= kids[i].touched() || kids[i + 1].touched();
                        }
                        if (hashKeyed) pairs.sort(Arrays::compareUnsigned);
                        sha.update((byte) 2);
                        sha.update(java.nio.ByteBuffer.allocate(4).putInt(pairs.size()).array());
                        pairs.forEach(sha::update);
                    }
                    default -> throw new IllegalStateException("a leaf expanded");
                }
                done.push(new Digest(sha.digest(), touched));
                continue;
            }
            switch ((PlutusData) top) {
                case PlutusData.BytesData b -> {
                    String m = subst.get(HexFormat.of().formatHex(b.value()));
                    boolean masked = m != null;
                    if (m == null) m = near(b.value(), subst);
                    byte[] v = m == null ? b.value() : ("<" + m + ">").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    var sha = sha256();
                    sha.update((byte) 4);
                    sha.update(java.nio.ByteBuffer.allocate(4).putInt(v.length).array());
                    sha.update(v);
                    done.push(new Digest(sha.digest(), masked));
                }
                case PlutusData.IntData i -> {
                    byte[] v = i.value().toByteArray();
                    var sha = sha256();
                    sha.update((byte) 3);
                    sha.update(java.nio.ByteBuffer.allocate(4).putInt(v.length).array());
                    sha.update(v);
                    done.push(new Digest(sha.digest(), false));
                }
                case PlutusData.ConstrData c -> {
                    work.push(c);
                    work.push(EXPANDED);
                    for (int i = c.fields().size() - 1; i >= 0; i--) work.push(c.fields().get(i));
                }
                case PlutusData.ListData l -> {
                    work.push(l);
                    work.push(EXPANDED);
                    for (int i = l.items().size() - 1; i >= 0; i--) work.push(l.items().get(i));
                }
                case PlutusData.MapData m -> {
                    work.push(m);
                    work.push(EXPANDED);
                    for (int i = m.entries().size() - 1; i >= 0; i--) {
                        work.push(m.entries().get(i).value());
                        work.push(m.entries().get(i).key());
                    }
                }
            }
        }
        return done.pop();
    }

    /**
     * #253 C184, C187: whether every value of the observed context is a well-formed value in ledger order (a predicate only,
     * for the summary: the harness builds contexts in ledger order, and no observer reorders or repairs one).
     */
    static boolean builtInLedgerOrder(PlutusData context) {
        try {
            var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) context).fields().get(0);
            var values = new ArrayList<PlutusData>();
            for (int i : new int[]{0, 1}) {
                for (PlutusData in : ((PlutusData.ListData) info.fields().get(i)).items()) {
                    values.add(((PlutusData.ConstrData) ((PlutusData.ConstrData) in).fields().get(1)).fields().get(1));
                }
            }
            for (PlutusData out : ((PlutusData.ListData) info.fields().get(2)).items()) values.add(((PlutusData.ConstrData) out).fields().get(1));
            values.add(info.fields().get(4));
            for (PlutusData v : values) if (!(v instanceof PlutusData.MapData m) || !ScriptContexts.inLedgerOrder(m)) return false;
            return true;
        } catch (ClassCastException | IndexOutOfBoundsException malformed) {
            return false;
        }
    }

    /** The scripts of the M3 contracts attached in this run (either build), hash hex to contract (#253 C130). */
    static final Map<String, String> SCRIPT_NAMES = new ConcurrentHashMap<>();

    /**
     * #253 C138: hashes a test derives from an M3 script outside its transactions (hex to a name both builds give them:
     * JscV2M3cFourWayTest's approval targets of other script infos), masked by that name in vector ids.
     */
    static final Map<String, String> DERIVED = new ConcurrentHashMap<>();

    /** Registers {@code hash}, derived from a script of this run, as {@code name} ({@link #DERIVED}); returns {@code hash}. */
    static byte[] derived(byte[] hash, String name) {
        DERIVED.put(HexFormat.of().formatHex(hash), name);
        return hash;
    }

    private static final ThreadLocal<java.util.ArrayDeque<String>> SCENARIO = ThreadLocal.withInitial(java.util.ArrayDeque::new);

    /**
     * #253 C138: runs {@code body} under the scenario {@code label} (nested labels join, outermost first): the test's name for
     * the call, attack or mutant it evaluates, recorded with each evaluation and part of its vector id.
     */
    static <T> T scenario(String label, java.util.concurrent.Callable<T> body) throws Exception {
        SCENARIO.get().addLast(label);
        try {
            return body.call();
        } finally {
            SCENARIO.get().removeLast();
        }
    }

    /** {@link #scenario(String, java.util.concurrent.Callable)} for a body that throws no checked exception. */
    static <T> T within(String label, java.util.function.Supplier<T> body) {
        SCENARIO.get().addLast(label);
        try {
            return body.get();
        } finally {
            SCENARIO.get().removeLast();
        }
    }

    /** The current scenario ({@link #scenario(String, java.util.concurrent.Callable)}), or "" outside one. */
    static String scenario() {
        return String.join(" > ", SCENARIO.get());
    }

    /**
     * #262 r13 V721: a JUnit unique id as {@code <class simple name>#<method>} (the four-way tests set no scenario), the id
     * itself when it has no class and method segments.
     */
    static String testOf(String uniqueId) {
        var m = java.util.regex.Pattern.compile("\\[class:(?:[\\w.]*\\.)?([\\w$]+)\\]/\\[method:(\\w+)").matcher(uniqueId);
        return m.find() ? m.group(1) + "#" + m.group(2) : uniqueId;
    }
    /** Debugging #253 C130: {@code -Djoust.aiken.leg.vectorDump=<dir>} writes each masked context by its vector id. */
    static final String VECTOR_DUMP = System.getProperty("joust.aiken.leg.vectorDump");

    private static PlutusData masked(PlutusData d, Map<String, String> subst) {
        return switch (d) {
            case PlutusData.BytesData b -> {
                String m = subst.get(HexFormat.of().formatHex(b.value()));
                if (m == null) m = near(b.value(), subst);
                yield m == null ? b : PlutusData.bytes(("<" + m + ">").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            case PlutusData.ConstrData c -> new PlutusData.ConstrData(c.constructorTag(), c.fields().stream().map(x -> masked(x, subst)).toList());
            case PlutusData.ListData l -> new PlutusData.ListData(l.items().stream().map(x -> masked(x, subst)).toList());
            case PlutusData.MapData m -> {
                var entries = new ArrayList<PlutusData.Pair>();
                boolean hashKeyed = false;
                for (var e : m.entries()) {
                    hashKeyed |= touched(e.key(), subst);
                    entries.add(new PlutusData.Pair(masked(e.key(), subst), masked(e.value(), subst)));
                }
                // A map keyed by a masked hash (a value's policies, the redeemers' purposes) is in an order that depends on
                // the hashes: its masked entries in one order (by their encoding), the same for both builds.
                if (hashKeyed) entries.sort(java.util.Comparator.comparing(e -> HexFormat.of().formatHex(
                        org.julclang.core.cbor.PlutusDataCborEncoder.encode(new PlutusData.ListData(List.of(e.key(), e.value()))))));
                yield new PlutusData.MapData(entries);
            }
            default -> d;
        };
    }

    /**
     * A vector's hash one byte away from a masked one (FourWay's nearby values flip a byte string's last byte: a successor pin,
     * an approval's target): {@code near <name> at <position>}, as it depends on the script's hash too; else null.
     */
    private static String near(byte[] v, Map<String, String> subst) {
        if (v.length != 28 && v.length != 32) return null;
        for (var e : subst.entrySet()) {
            byte[] h = HexFormat.of().parseHex(e.getKey());
            if (h.length != v.length) continue;
            int diff = -1, n = 0;
            for (int i = 0; i < v.length && n < 2; i++) if (v[i] != h[i]) { diff = i; n++; }
            if (n == 1) return "near " + e.getValue() + " at " + diff + ": " + ((v[diff] ^ h[diff]) & 0xFF);
        }
        return null;
    }

    /** Whether {@code d} holds a masked hash anywhere. */
    private static boolean touched(PlutusData d, Map<String, String> subst) {
        return switch (d) {
            case PlutusData.BytesData b -> subst.containsKey(HexFormat.of().formatHex(b.value()));
            case PlutusData.ConstrData c -> c.fields().stream().anyMatch(x -> touched(x, subst));
            case PlutusData.ListData l -> l.items().stream().anyMatch(x -> touched(x, subst));
            case PlutusData.MapData m -> m.entries().stream().anyMatch(e -> touched(e.key(), subst) || touched(e.value(), subst));
            default -> false;
        };
    }

    private static synchronized Map<String, Object> add(String contract, String key, String vector, EvalResult r) {
        int i = NEXT_INDEX.merge(currentTest, 1, Integer::sum) - 1;
        var m = new java.util.LinkedHashMap<String, Object>();
        m.put("test", currentTest);
        m.put("index", i);
        m.put("contract", contract);
        m.put("key", key);
        m.put("vector", vector);
        m.put("scenario", scenario());
        // #253 C141: false until the JuLC run's leg refuses to translate this evaluation (markUntranslated).
        m.put("untranslated", false);
        m.put("accepted", r.isSuccess());
        m.put("traces", traces(r));
        m.put("refuseMore", REFUSE_MORE_SCOPE.get());
        m.put("untraced", UNTRACED_SCOPE.get());
        m.put("untracedJulc", UNTRACED_JULC.get());
        RECORDED.add(m);
        return m;
    }

    /** A harness key without the spent input's transaction id ({@code SPEND <index>}): the two runs' ids may differ. */
    static String maskedKey(String key) {
        int at = key.indexOf('@');
        return key.startsWith("SPEND ") && at > 0 ? key.substring(0, at) : key;
    }

    /**
     * #253 V602: the own input's value (a spend's) under order-relative malformations, each the same for any script hash:
     * the lovelace entry's key raised above every policy (28 bytes of 0xFF: out of order on both backends), lowered below
     * every policy but kept a policy id (28 bytes of 0x00: in order on both), and the own policy's entry duplicated. An edit
     * whose premise does not hold (no lovelace entry, a policy at or beyond the key) is skipped. Empty for a context with
     * no own input.
     */
    static Map<String, PlutusData> valueEdits(PlutusData context, byte[] policy) {
        var out = new java.util.LinkedHashMap<String, PlutusData>();
        var sc = (PlutusData.ConstrData) context;
        if (!(sc.fields().get(2) instanceof PlutusData.ConstrData info) || !tagIs(info, 1)) return out;
        PlutusData ref = info.fields().get(0);
        var tx = (PlutusData.ConstrData) sc.fields().get(0);
        var inputs = ((PlutusData.ListData) tx.fields().get(0)).items();
        for (int i = 0; i < inputs.size(); i++) {
            var in = (PlutusData.ConstrData) inputs.get(i);
            if (!same(in.fields().get(0), ref)) continue;
            var resolved = (PlutusData.ConstrData) in.fields().get(1);
            if (!(resolved.fields().get(1) instanceof PlutusData.MapData value)) return out;
            var es = value.entries();
            byte[] ff = StateHarness.fill(28, 0xFF), zero = StateHarness.fill(28, 0x00);
            boolean lovelaceFirst = !es.isEmpty() && es.get(0).key() instanceof PlutusData.BytesData b0 && b0.value().length == 0;
            boolean allBelowFf = true, allAboveZero = true;
            int own = -1;
            for (int e = lovelaceFirst ? 1 : 0; e < es.size(); e++) {
                if (!(es.get(e).key() instanceof PlutusData.BytesData b)) return out;
                if (Arrays.compareUnsigned(b.value(), ff) >= 0) allBelowFf = false;
                if (Arrays.compareUnsigned(b.value(), zero) <= 0) allAboveZero = false;
                if (Arrays.equals(b.value(), policy)) own = e;
            }
            if (lovelaceFirst && allBelowFf) out.put("value: the lovelace key raised above every policy", withValue(context, i, rekeyed(es, 0, ff)));
            if (lovelaceFirst && allAboveZero) out.put("value: the lovelace key lowered below every policy", withValue(context, i, rekeyed(es, 0, zero)));
            if (own >= 0) {
                var dup = new ArrayList<>(es);
                dup.add(own + 1, es.get(own));
                out.put("value: the own policy's entry duplicated", withValue(context, i, dup));
            }
            return out;
        }
        return out;
    }

    private static List<PlutusData.Pair> rekeyed(List<PlutusData.Pair> es, int at, byte[] key) {
        var r = new ArrayList<>(es);
        r.set(at, new PlutusData.Pair(new PlutusData.BytesData(key), es.get(at).value()));
        return r;
    }

    private static PlutusData withValue(PlutusData context, int input, List<PlutusData.Pair> value) {
        var sc = (PlutusData.ConstrData) context;
        var tx = (PlutusData.ConstrData) sc.fields().get(0);
        var tf = new ArrayList<>(tx.fields());
        var inputs = new ArrayList<>(((PlutusData.ListData) tf.get(0)).items());
        var in = (PlutusData.ConstrData) inputs.get(input);
        var resolved = (PlutusData.ConstrData) in.fields().get(1);
        var rf = new ArrayList<>(resolved.fields());
        rf.set(1, new PlutusData.MapData(value));
        inputs.set(input, new PlutusData.ConstrData(0, List.of(in.fields().get(0), new PlutusData.ConstrData(0, rf))));
        tf.set(0, new PlutusData.ListData(inputs));
        return new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, tf), sc.fields().get(1), sc.fields().get(2)));
    }

    // ------------------------------------------------------------------ the pinned M3-only support mutants

    /** One native evaluation of a stakeSelf contract (ADR-0010 I36): its applied params, its context and its outcome. */
    record StakedEvaluation(String test, int index, String contract, String key, PlutusData params, PlutusData context, boolean accepted,
                            List<String> traces, String scenario) {
        StakedEvaluation(String test, int index, String contract, String key, PlutusData params, PlutusData context, boolean accepted,
                         List<String> traces) {
            this(test, index, contract, key, params, context, accepted, traces, "");
        }

        static StakedEvaluation of(Map<String, Object> record, String contract, PlutusData params, PlutusData context, EvalResult r) {
            Object scenario = record.get("scenario");
            return new StakedEvaluation((String) record.get("test"), (Integer) record.get("index"), contract, (String) record.get("key"), params,
                    context, r.isSuccess(), AikenLeg.traces(r), scenario == null ? "" : scenario.toString());
        }

        /** The record's identity in both runs: test and index. */
        String at() {
            return test + " #" + index;
        }
    }

    /** The stakeSelf contracts the native pass attached (#253 C142: their every record must be replayed). */
    static final Set<String> STAKED_CONTRACTS = ConcurrentHashMap.newKeySet();

    /**
     * #253 (the coordinator's C143/C194 note): an exception while an observer processes an evaluation (recording,
     * translating, masking) is a broken run, recorded here, never thrown into the test (which could take it for an expected
     * refusal); the summary tests require none.
     */
    static final List<String> BROKEN = java.util.Collections.synchronizedList(new ArrayList<>());

    /**
     * #253 (the coordinator's fail-closed note, #234 Codex r14): observations started, completed and failed, counted with
     * plain increments before any formatting, so a failure that cannot even be recorded (a throwable whose toString()
     * throws, a stack overflow while reporting) still leaves the run unsound. A run is evidence only when started ==
     * completed and nothing failed, a snapshot taken once before any evidence (records, pairing, kills) is exported.
     */
    static final class Ledger {
        final java.util.concurrent.atomic.AtomicLong started = new java.util.concurrent.atomic.AtomicLong();
        final java.util.concurrent.atomic.AtomicLong completed = new java.util.concurrent.atomic.AtomicLong();
        final java.util.concurrent.atomic.AtomicLong failed = new java.util.concurrent.atomic.AtomicLong();

        Observations snapshot() {
            long f = failed.get();
            return new Observations(started.get(), completed.get(), f);
        }
    }

    record Observations(long started, long completed, long failed) {
        boolean sound() {
            return started == completed && failed == 0;
        }
    }

    /** This JVM's observer processing (the M3 leg's and the native pass's observers). */
    static final Ledger OBSERVED = new Ledger();

    static void broken(String contract, String key, java.util.function.Supplier<String> body) {
        broken(OBSERVED, contract, key, body);
    }

    /** An unmutated run's own disagreement, thrown outside the processing boundary (m1d 21f90e7d, #234 r15 C197). */
    static final class VerdictFailure extends AssertionError {
        VerdictFailure(String message) {
            super(message);
        }
    }

    /** An observer's processing failed; thrown after the failure is counted and recorded, so the test fails with it. */
    static final class ObserverFailure extends AssertionError {
        ObserverFailure(Throwable cause) {
            super("ADR-0026: the Aiken leg's observer failed (see AikenLeg.BROKEN)", cause);
        }
    }

    /**
     * One observation (m1d 21f90e7d, #234 r15 C196-C198), fail closed by construction: counted as started first and as
     * completed by the very last statement of its processing ({@code body}, which returns the evaluation's disagreement or
     * null), so a throwable from the processing, an Error included and nothing exempt, leaves it uncompleted, which makes
     * the run unsound whatever is or is not recorded. The failure is then recorded best-effort ({@link #failed}) and the test
     * fails with an {@link ObserverFailure} (a VirtualMachineError other than a stack overflow: the original, rethrown). The
     * disagreement is thrown outside the boundary, as a {@link VerdictFailure}, after the observation completed (and is in
     * {@link #MISMATCHES}).
     */
    static void broken(Ledger ledger, String contract, String key, java.util.function.Supplier<String> body) {
        ledger.started.incrementAndGet();
        String difference;
        try {
            difference = body.get();
            ledger.completed.incrementAndGet();   // the very last statement: all processing succeeded
        } catch (Throwable e) {
            ledger.failed.incrementAndGet();
            failed(BROKEN, e, () -> currentTest + " " + contract + " " + key);
            throw new ObserverFailure(e);
        }
        if (difference != null) throw new VerdictFailure("ADR-0026 verdict and trace equality (four-way Aiken leg, M3): " + difference);
    }

    /**
     * #253 r7 (the coordinator: a missing input fails, never skips): the JuLC run's records ({@code aikenLegM3Test}'s
     * {@code julc.jsonl}) the native pass pairs with, its non-blank lines; a missing file or one without a record fails.
     */
    static List<String> julcRecords(Path file) throws IOException {
        if (file == null || !Files.isRegularFile(file)) throw new IllegalStateException("the JuLC run's records (aikenLegM3Test) are missing: " + file);
        var lines = Files.readAllLines(file).stream().filter(l -> !l.isBlank()).toList();
        if (lines.isEmpty()) throw new IllegalStateException("the JuLC run's records (aikenLegM3Test) hold no record: " + file);
        return lines;
    }

    /** The native pass's evaluations of the stakeSelf contracts, for {@link #pinnedMutantKills}. */
    static final List<StakedEvaluation> STAKED = java.util.Collections.synchronizedList(new ArrayList<>());

    /** #253 r7 C334: each native stakeSelf record's own script hash, by {@link StakedEvaluation#at}. */
    static final Map<String, byte[]> STAKED_POLICY = new ConcurrentHashMap<>();

    /** Test, then index: a deterministic order of the native evaluations. */
    static final java.util.Comparator<StakedEvaluation> BY_AT = java.util.Comparator.comparing(StakedEvaluation::test).thenComparingInt(StakedEvaluation::index);

    /**
     * #253 r6 C218, r7 C334/C335: the pinned replay's rule-8 vectors.
     * <ul>
     *   <li>The arms are {@code expected}: every arm of every stakeSelf contract's description ({@link #stakeSelfArms}), read
     *   independently of the evaluations. Each must have a base and a positive count of eligible vectors.</li>
     *   <li>An arm's base is its first native evaluation (by test and index; {@code normalize}: an arm whose redeemer is no
     *   constructor counted as its purpose's one Unit handler) accepted natively and by the JuLC run ({@code julcAccepted}),
     *   translated ({@code untranslated}: never), and edited by the four-way leg as a ledger-shaped base: its JuLC record
     *   carries that leg's eligible paired vectors ({@code inventory}, by test and index; {@link #RAW_EXPORT}).</li>
     *   <li>Only those edits are vectors, each made as the four-way leg made its Aiken edit: the exported JuLC base's
     *   RawContexts or RawContextsExtra variant the inventory names, applied to the native base under the renaming learned
     *   on the two bases (the JuLC hash to the native base's, {@code nativePolicy}; a partner's hash; one to one, C338),
     *   each entry once, verified independently: its masked vector id
     *   ({@code editId}) is the four-way leg's Aiken edit's, and the unmutated script ({@code base}) gives the four-way leg's
     *   Aiken outcome (verdict and complete traces). An unpaired, untranslated, vacuous or refuse-more edit is in no
     *   inventory: never kill evidence ({@code excluded} counts them). An inventory entry no variant makes is a problem.</li>
     *   <li>An observed arm no stakeSelf description names ({@code undescribed}, e.g. an attack's "Rewards under constructor
     *   1"), each of whose evaluations both validators refuse, is listed; one either validator accepts is a problem.</li>
     * </ul>
     * Rule 8's parity of these edits is the four-way leg's; here they are kill evidence only.
     */
    record RawVectors(List<StakedEvaluation> vectors, java.util.SortedMap<String, Integer> perArm, List<String> problems, List<String> undescribed,
                      int excluded, java.util.SortedMap<String, Integer> left, java.util.SortedMap<String, String> perArmDetail) { }

    /**
     * #253 r7 C334: a base's eligible paired vectors as the four-way leg exported them ({@code eligible}), with the JuLC base
     * they were made on ({@code julcBase}) and its script hash ({@code julcPolicy}).
     */
    record RawInventory(PlutusData julcBase, byte[] julcPolicy, List<Map<String, Object>> eligible, Map<String, Integer> left, Set<String> unpaired,
                        List<Map<String, Object>> excluded) {
        RawInventory(PlutusData julcBase, byte[] julcPolicy, List<Map<String, Object>> eligible) {
            this(julcBase, julcPolicy, eligible, Map.of(), Set.of(), null);
        }

        /** From a JuLC record's {@code raw}, {@code rawBase} and {@code rawPolicy} (null: the record carries none). */
        @SuppressWarnings("unchecked")
        static RawInventory of(Map<String, Object> record) {
            if (!(record.get("raw") instanceof List<?> r)) return null;
            var hex = HexFormat.of();
            var left = new TreeMap<String, Integer>();
            ((Map<String, Object>) Objects.requireNonNull(record.get("rawLeft"), "rawLeft")).forEach((k, n) -> left.put(k, ((Number) n).intValue()));
            return new RawInventory(org.julclang.state.testkit.DataKey.decode(hex.parseHex((String) Objects.requireNonNull(record.get("rawBase"), "rawBase"))),
                    hex.parseHex((String) Objects.requireNonNull(record.get("rawPolicy"), "rawPolicy")), (List<Map<String, Object>>) r, left,
                    new java.util.TreeSet<>((List<String>) Objects.requireNonNull(record.get("rawUnpaired"), "rawUnpaired")),
                    (List<Map<String, Object>>) Objects.requireNonNull(record.get("rawExcluded"), "rawExcluded"));
        }
    }

    static RawVectors rawVectors(List<StakedEvaluation> evals, Map<String, RawInventory> inventory, Set<String> julcAccepted,
                                 Set<String> untranslated, java.util.function.Function<StakedEvaluation, Program> base,
                                 java.util.SortedSet<String> expected, java.util.function.UnaryOperator<String> normalize,
                                 java.util.function.Function<StakedEvaluation, byte[]> nativePolicy,
                                 java.util.function.BiFunction<StakedEvaluation, PlutusData, String> editId) {
        var byArm = new TreeMap<String, List<StakedEvaluation>>();
        var accepted = new java.util.HashSet<String>();
        for (var e : evals) {
            if (e.key().contains(" / ")) continue;
            String a = normalize.apply(arm(e.contract(), e.key(), e.context()));
            byArm.computeIfAbsent(a, k -> new ArrayList<>()).add(e);
            if (e.accepted() || julcAccepted.contains(e.at())) accepted.add(a);
        }
        var vectors = new ArrayList<StakedEvaluation>();
        var perArm = new TreeMap<String, Integer>();
        var problems = new ArrayList<String>();
        var undescribed = new ArrayList<String>();
        int excluded = 0;
        var leftTotal = new TreeMap<String, Integer>();
        var detail = new TreeMap<String, String>();
        if (expected.isEmpty()) problems.add("no stakeSelf description arm (the expected inventory is empty)");
        for (String arm : byArm.keySet()) {
            if (expected.contains(arm)) continue;
            if (accepted.contains(arm)) problems.add(arm + ": evaluated, accepted, and no stakeSelf description names it");
            else undescribed.add(arm);
        }
        for (String arm : expected) {
            var candidates = new ArrayList<>(byArm.getOrDefault(arm, List.of()));
            candidates.sort(BY_AT);
            StakedEvaluation b = null;
            for (var e : candidates) {
                if (e.accepted() && julcAccepted.contains(e.at()) && !untranslated.contains(e.at()) && inventory.containsKey(e.at())) {
                    b = e;
                    break;
                }
            }
            if (b == null) {
                problems.add(arm + ": no jointly accepted native base the four-way leg edited (" + candidates.size() + " native evaluations)");
                continue;
            }
            // #253 r7 C334 (r7m2): each eligible edit is made as the four-way leg made its Aiken edit: the JuLC base's variant
            // (by its name, generated from the JuLC base, as the leg's) applied to the native base under the renaming of the
            // JuLC base's build-dependent values to the native base's. The native base's own variants are no substitute: a
            // name carries each build's short keys and depth-first indexes, and a family keyed by an entry's place (a map's
            // first key) is another edit where the hashes sort otherwise. Each made edit must have the four-way leg's vector
            // id (masking only the build-dependent hashes), each inventory entry exactly once.
            var source = inventory.get(b.at());
            var queue = new java.util.HashMap<String, java.util.ArrayDeque<Map<String, Object>>>();
            for (var x : source.eligible()) queue.computeIfAbsent((String) x.get("edit"), k -> new java.util.ArrayDeque<>()).add(x);
            var variants = new ArrayList<>(RawContexts.variants(source.julcBase()));
            variants.addAll(org.julclang.state.testkit.RawContextsExtra.variants(source.julcBase()));
            // #253 r8 C346: the variants of the JuLC base, with multiplicity, are exactly the eligible and the excluded
            // inventories; per base, variants = eligible + every kind left out; the excluded counts are the left counts and
            // the unpaired ones the unpaired names. A lost inventory entry is an unexplained omission, never an exclusion.
            problems.addAll(reconcile(arm + " " + b.at(), variants, source));
            // The renaming is learned on the base pair (RawTranslation.learn: the own hash, and every value the builds differ
            // in at the same place: a partner script's hash, the transaction id), one to one over the JuLC base (C338).
            byte[] nativeHash = Objects.requireNonNull(nativePolicy.apply(b), b.at());
            var collision = org.julclang.state.testkit.RawTranslation.nonInjectiveBase(source.julcBase(), b.context(), source.julcPolicy(), nativeHash);
            if (collision != null) {
                problems.add(arm + " " + b.at() + ": the JuLC base and the native base are no one-to-one translation (" + collision.why() + ")");
                continue;
            }
            var learned = org.julclang.state.testkit.RawTranslation.learn(source.julcBase(), b.context(), source.julcPolicy(), nativeHash).pairs();
            java.util.function.UnaryOperator<PlutusData> rename = k -> k instanceof PlutusData.BytesData x
                    && learned.get(HexFormat.of().formatHex(x.value())) instanceof byte[] to ? new PlutusData.BytesData(to.clone()) : k;
            int n = 0;
            for (var v : variants) {
                String edit = v.list() + ": " + v.name();
                var q = queue.get(edit);
                if (q == null || q.isEmpty()) {
                    excluded++;
                    continue;
                }
                if (source.unpaired().contains(edit)) {
                    problems.add(arm + " " + b.at() + " [" + edit + "]: an edit the four-way leg found unpaired is in its inventory");
                    continue;
                }
                var want = q.poll();
                PlutusData edited;
                try {
                    edited = v.edit().apply(b.context(), rename);
                } catch (RuntimeException e) {
                    problems.add(arm + " " + b.at() + " [" + edit + "]: the edit does not apply to the native base (" + e.getMessage() + ")");
                    continue;
                }
                String id = editId.apply(b, edited);
                if (!want.get("id").equals(id)) {
                    problems.add(arm + " " + b.at() + " [" + edit + "]: the native edit is not the four-way leg's paired one (vector " + id
                            + ", four-way " + want.get("id") + ")");
                    continue;
                }
                EvalResult r = ValidatorTest.evaluate(base.apply(b), edited);
                List<String> traces = AikenLeg.traces(r);
                if (r.isSuccess() != (Boolean) want.get("accepted") || !traces.equals(want.get("traces"))) {
                    problems.add(arm + " " + b.at() + " [" + edit + "]: the native outcome (" + r.isSuccess() + " " + traces + ") is not the four-way"
                            + " leg's Aiken outcome (" + want.get("accepted") + " " + want.get("traces") + ")");
                    continue;
                }
                vectors.add(new StakedEvaluation("rule 8 " + b.test(), b.index() * 100_000 + n, b.contract(), b.key() + " / raw " + v.name(), b.params(),
                        edited, r.isSuccess(), traces, b.scenario()));
                n++;
            }
            for (var q : queue.values()) {
                for (var x : q) problems.add(arm + " " + b.at() + ": the eligible edit [" + x.get("edit") + "] no variant of the JuLC base makes");
            }
            if (n == 0) problems.add(arm + ": no eligible paired vector on its base " + b.at());
            perArm.put(arm, n);
            source.left().forEach((k, c) -> leftTotal.merge(k, c, Integer::sum));
            detail.put(arm, b.at() + "\t" + n + " replayed\t" + source.left() + "\t" + source.unpaired().size() + " unpaired by name");
        }
        return new RawVectors(vectors, perArm, problems, undescribed, excluded, leftTotal, detail);
    }

    /** The kinds an export may leave an edit out by (the four-way leg's left counts). */
    static final Set<String> LEFT_KINDS = Set.of("unpaired", "untranslated", "vacuous", "refuse-more");

    /**
     * #253 r8 C346: the problems of reconciling a base's variants ({@code variants}, made on the JuLC base) with its
     * export ({@code source}): the multiset of their names equal to the eligible's ⊎ the excluded's; each excluded kind one
     * of {@link #LEFT_KINDS}, counted as {@code left} says; the excluded unpaired names the unpaired names; and the per-base
     * identity, variants = eligible + the left counts' sum. An export without the excluded inventory: a problem.
     */
    static List<String> reconcile(String where, List<RawContexts.Variant> variants, RawInventory source) {
        var out = new ArrayList<String>();
        if (source.excluded() == null) return List.of(where + ": the export carries no excluded inventory (C346)");
        var made = new TreeMap<String, Integer>();
        for (var v : variants) made.merge(v.list() + ": " + v.name(), 1, Integer::sum);
        var exported = new TreeMap<String, Integer>();
        for (var x : source.eligible()) exported.merge((String) x.get("edit"), 1, Integer::sum);
        var kinds = new TreeMap<String, Integer>();
        var unpaired = new java.util.TreeSet<String>();
        for (var x : source.excluded()) {
            String kind = (String) x.get("kind"), edit = (String) x.get("edit");
            if (!LEFT_KINDS.contains(kind)) out.add(where + " [" + edit + "]: an excluded edit of an unknown kind " + kind);
            kinds.merge(kind, 1, Integer::sum);
            if ("unpaired".equals(kind)) unpaired.add(edit);
            exported.merge(edit, 1, Integer::sum);
        }
        var names = new java.util.TreeSet<>(made.keySet());
        names.addAll(exported.keySet());
        for (String n : names) {
            int m = made.getOrDefault(n, 0), e = exported.getOrDefault(n, 0);
            if (m > e) out.add(where + " [" + n + "]: " + (m - e) + " variant(s) in neither the eligible nor the excluded inventory (an unexplained omission)");
            if (e > m) out.add(where + " [" + n + "]: " + (e - m) + " inventory entr(ies) no variant of the JuLC base makes");
        }
        for (String k : LEFT_KINDS) {
            int counted = source.left().getOrDefault(k, 0), listed = kinds.getOrDefault(k, 0);
            if (counted != listed) out.add(where + ": " + counted + " " + k + " edits counted, " + listed + " listed as excluded");
        }
        if (!unpaired.equals(source.unpaired())) out.add(where + ": the excluded unpaired edits are not the unpaired names (" + unpaired.size() + " / "
                + source.unpaired().size() + ")");
        int leftSum = source.left().values().stream().mapToInt(Integer::intValue).sum();
        if (variants.size() != source.eligible().size() + leftSum) {
            out.add(where + ": " + variants.size() + " variants, " + source.eligible().size() + " eligible and " + leftSum + " left out (the accounting identity)");
        }
        return out;
    }

    /**
     * #253 r7 C335: an observed arm whose redeemer is no constructor ({@code "<contract> <PURPOSE> ?"}) as its purpose's one
     * Unit handler ({@link org.julclang.state.testkit.RawCoverage#unitHandler}, the four-way leg's normalisation); any other
     * arm as observed.
     */
    static String unitArm(String arm) {
        String[] w = arm.split(" ");
        if (w.length != 3 || !w[2].equals("?")) return arm;
        try {
            String h = org.julclang.state.testkit.RawCoverage.unitHandler(Files.readString(descriptionFile(w[0])), w[1]);
            return h == null ? arm : w[0] + " " + h;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * #253 r7 C335: the expected arms of the pinned replay, from the descriptions alone: every arm
     * ({@link org.julclang.state.testkit.RawCoverage#allArms}) of each description in {@code dir} whose
     * {@code x-joust.stakeSelf} is true, as {@code "<contract> <arm>"}.
     */
    static java.util.SortedSet<String> stakeSelfArms(Path dir) throws IOException {
        var out = new java.util.TreeSet<String>();
        var m = new ObjectMapper();
        try (var s = Files.list(dir)) {
            for (Path f : s.sorted().toList()) {
                String n = f.getFileName().toString();
                if (!n.endsWith(".json")) continue;
                String json = Files.readString(f);
                var d = m.readTree(json);
                if (!d.path("x-joust").path("stakeSelf").asBoolean(false)) continue;
                String contract = n.substring(0, n.length() - ".json".length()).replaceAll(".*\\.", "");
                for (String a : org.julclang.state.testkit.RawCoverage.allArms(json)) out.add(contract + " " + a);
            }
        }
        return out;
    }

    /**
     * The support-library mutants that examples:dsl-aiken's AikenMutationTest exempts by name, because only M3 contracts
     * reach them (#253 V608: the ids and reasons are its list, pinned-m3-only-mutants.tsv, checked by
     * {@link #pinnedMutantKills}): the id there, then the text replaced in
     * {@code lib/joust/instance.ak} and its replacement, as that test mutates (an {@code &&} operand as True; a one-expression
     * body as True). The exemption ends when the M3 mutation runs land with #245.
     */
    static final Map<String, String[]> PINNED_M3_MUTANTS = pinned();

    private static Map<String, String[]> pinned() {
        var m = new java.util.LinkedHashMap<String, String[]>();
        String chain = "ledger.credential_is_script(credential) && ledger.credential_hash(credential) == policy && stake == self_stake";
        m.put("instance.is_staked_state_address: ledger.credential_is_script(credential)",
                new String[]{chain, "True && ledger.credential_hash(credential) == policy && stake == self_stake"});
        m.put("instance.is_staked_state_address: ledger.credential_hash(credential) == policy",
                new String[]{chain, "ledger.credential_is_script(credential) && True && stake == self_stake"});
        m.put("instance.is_staked_state_address: stake == self_stake",
                new String[]{chain, "ledger.credential_is_script(credential) && ledger.credential_hash(credential) == policy && True"});
        m.put("instance.is_state_address_of: if staked { is_staked_state_address(address, policy) } else { is_state_address(address, policy) }",
                new String[]{"  if staked {\n    is_staked_state_address(address, policy)\n  } else {\n    is_state_address(address, policy)\n  }\n", "  True\n"});
        return java.util.Collections.unmodifiableMap(m);
    }

    /** An evaluation's outcome: its verdict and whole trace list. */
    record Outcome(boolean accepted, List<String> traces) {
        static Outcome of(EvalResult r) {
            return new Outcome(r.isSuccess(), AikenLeg.traces(r));
        }
    }

    /** {@link #pinnedMutantKills}'s result: per mutant its killing evaluations, and the replay's coverage. */
    record PinnedKills(Map<String, List<String>> kills, int replayed, int valueEdits, int untranslatedExcluded, java.util.SortedMap<String, Integer> rawPerArm) { }

    /**
     * #253 C141, C142: the evaluations of {@code evals} that {@code mutant} kills: its outcome (null: the mutant leaves that
     * contract's script unchanged) differs from the recorded one in verdict or in whole trace list, accepted or refused. An
     * evaluation the JuLC run's leg did not translate ({@code untranslated}, by {@link StakedEvaluation#at}) stays in the
     * native parity coverage but is never kill evidence.
     */
    static List<String> killsOf(List<StakedEvaluation> evals, java.util.function.Function<StakedEvaluation, Outcome> mutant, Set<String> untranslated,
                                Ledger ledger) {
        var killing = new ArrayList<String>();
        for (var e : evals) {
            if (untranslated.contains(e.at())) continue;
            ledger.started.incrementAndGet();
            try {
                Outcome o = mutant.apply(e);
                // #253 (StakedMint): the evaluation's scenario too, so the kills are attributed per contract, purpose and call.
                String where = e.scenario().isEmpty() ? "" : " [" + e.scenario() + "]";
                if (o != null && o.accepted() != e.accepted()) {
                    killing.add(e.contract() + " " + e.key() + ": by a verdict (mutant " + (o.accepted() ? "accepts" : "refuses") + ")" + where);
                } else if (o != null && !o.traces().equals(e.traces())) {
                    killing.add(e.contract() + " " + e.key() + ": by a trace (mutant " + o.traces() + ", recorded " + e.traces() + ")" + where);
                }
                ledger.completed.incrementAndGet();
            } catch (Throwable t) {
                ledger.failed.incrementAndGet();   // never a kill; the caller exports no kills from an unsound ledger
                failed(BROKEN, t, () -> "pinned mutant replay " + e.at() + " " + e.contract() + " " + e.key());
            }
        }
        return killing;
    }

    /**
     * #253 C142: the replay's coverage: {@code staked}'s evaluations are exactly {@code recorded}'s records of the stakeSelf
     * contracts ({@code contracts}), each once (by test and index); returns the problems (empty: complete).
     */
    static List<String> replayCoverage(List<StakedEvaluation> staked, List<Map<String, Object>> recorded, Set<String> contracts) {
        var inventory = new java.util.TreeSet<String>();
        for (var m : recorded) if (contracts.contains((String) m.get("contract"))) inventory.add(m.get("test") + " #" + m.get("index"));
        var seen = new java.util.TreeSet<String>();
        var problems = new ArrayList<String>();
        for (var e : staked) if (!seen.add(e.at())) problems.add("replayed twice: " + e.at());
        for (String r : inventory) if (!seen.contains(r)) problems.add("recorded, not replayed: " + r);
        for (String r : seen) if (!inventory.contains(r)) problems.add("replayed, not recorded: " + r);
        return problems;
    }

    /**
     * #253 (the coordinator's condition on the pinned exemption): each {@link #PINNED_M3_MUTANTS} mutant built into a copy of
     * examples:dsl-aiken-m3's Aiken project (the build being compared; only the stakeSelf contracts' validators kept) and
     * replayed on {@link #STAKED}: every recorded native evaluation of the stakeSelf contracts, value edits included (C142:
     * the coverage is checked against the records first). The unmutated copy must rebuild exactly the scripts the pass ran
     * and reproduce every evaluation exactly (verdict and whole trace list, accepted or refused). A kill is
     * {@link #killsOf}'s, never on an evaluation the JuLC run's leg did not translate ({@code untranslated}, C141). Returns,
     * per mutant, its killing evaluations (empty: it survived); a mutant that does not build fails here.
     */
    static PinnedKills pinnedMutantKills(Set<String> untranslated, Set<String> julcAccepted, Map<String, RawInventory> inventory)
            throws IOException {
        // #253 V608: the ids are examples:dsl-aiken's one list (AikenMutationTest exempts exactly these).
        Path pins = Path.of(Objects.requireNonNull(System.getProperty("joust.aiken.m3pins"), "joust.aiken.m3pins"));
        var listed = new java.util.LinkedHashSet<String>();
        for (String line : Files.readAllLines(pins)) if (!line.isBlank() && !line.startsWith("#")) listed.add(line.split("\t", -1)[0]);
        if (!listed.equals(PINNED_M3_MUTANTS.keySet())) {
            throw new IllegalStateException("the pinned M3-only mutants differ from " + pins + ": " + PINNED_M3_MUTANTS.keySet() + " vs " + listed);
        }
        Path work = Path.of(Objects.requireNonNull(System.getProperty("joust.aiken.m3work"), "joust.aiken.m3work"));
        Path kept;
        try (var s = Files.list(work)) {
            var dirs = s.filter(p -> Files.isDirectory(p) && p.getFileName().toString().startsWith("project-")).toList();
            if (dirs.size() != 1) throw new IllegalStateException("expected one kept project in " + work + ", found " + dirs);
            kept = dirs.get(0);
        }
        var compiler = AikenTestCompiler.find();
        if (compiler == null) throw new IllegalStateException("no Aiken compiler: " + AikenTestCompiler.missing());
        List<StakedEvaluation> evals;
        synchronized (STAKED) {
            evals = List.copyOf(STAKED);
        }
        List<Map<String, Object>> recorded;
        synchronized (RECORDED) {
            recorded = List.copyOf(RECORDED);
        }
        var coverage = replayCoverage(evals, recorded, STAKED_CONTRACTS);
        if (!coverage.isEmpty()) throw new IllegalStateException("the pinned mutants' replay does not cover the stakeSelf records: " + coverage);
        var contracts = new java.util.TreeSet<>(STAKED_CONTRACTS);
        if (contracts.isEmpty() || evals.isEmpty()) throw new IllegalStateException("no stakeSelf contract was evaluated natively");
        Map<String, String> baseline = buildStaked(compiler, kept, contracts, null, null);
        for (String c : contracts) {
            String expected = cborOf(c);
            if (!expected.equals(baseline.get(c))) {
                throw new IllegalStateException(c + ": the kept project's rebuild is not the script the native pass ran");
            }
        }
        // #253 C192, C142: the unmutated rebuild reproduces every evaluation exactly, accepted ones' traces included.
        var base = programs(baseline);
        for (var e : evals) {
            Outcome o = Outcome.of(ValidatorTest.evaluate(base.apply(e), e.context()));
            if (o.accepted() != e.accepted() || !o.traces().equals(e.traces())) {
                throw new IllegalStateException(e.at() + " " + e.contract() + " " + e.key() + ": the unmutated rebuild does not reproduce the native"
                        + " evaluation (" + o + ", recorded " + e.accepted() + " " + e.traces() + ")");
            }
        }
        // #253 r6 C218, r7 C334/C335: one base per described stakeSelf arm, its eligible rule-8 vectors (the four-way leg's
        // paired inventory, verified here) replayed too.
        Path descriptions = Path.of(Objects.requireNonNull(M3_CLASSES, "the M3 classes")).resolve("META-INF/joust");
        var expected = stakeSelfArms(descriptions);
        var raw = rawVectors(evals, inventory, julcAccepted, untranslated, base, expected, a -> unitArm(a), b -> STAKED_POLICY.get(b.at()), (b, edited) -> vectorId(edited,
                Objects.requireNonNull(STAKED_POLICY.get(b.at()), b.at()), b.params(), b.scenario()));
        if (!raw.problems().isEmpty()) throw new IllegalStateException("the pinned replay's rule-8 vectors do not cover the stakeSelf arms: " + raw.problems());
        // #253 r7 (the coordinator's (a)): the listed constructors, one line each, matched as an exact set by
        // check-aiken-parity.py --m3-native (a new one needs review). C335: each described arm, one line each with its count,
        // matched as an exact set against the descriptions by the checker too.
        System.out.println("[aiken native m3] C218: rule-8 vectors on " + raw.perArm().size() + " stakeSelf arms " + raw.perArm() + ", "
                + raw.undescribed().size() + " undescribed constructors");
        raw.perArm().forEach((a, n) -> System.out.println("[aiken native m3] C218 ARM\t" + a + "\t" + n));
        raw.undescribed().forEach(u -> System.out.println("[aiken native m3] C218 UNDESCRIBED CONSTRUCTOR\t" + u));
        System.out.println("[aiken native m3] C334: " + raw.vectors().size() + " eligible paired vectors replayed, " + raw.excluded()
                + " native edits outside the four-way leg's eligible inventory (never kill evidence)");
        System.out.println("[aiken native m3] C334: left out by the four-way leg on the replay's bases: " + raw.left());
        raw.perArmDetail().forEach((a, d) -> System.out.println("[aiken native m3] C334 BASE\t" + a + "\t" + d));
        var natives = evals;
        evals = new ArrayList<>(evals);
        evals.addAll(raw.vectors());
        var kills = new java.util.LinkedHashMap<String, List<String>>();
        var replayed = new Ledger();
        for (var m : PINNED_M3_MUTANTS.entrySet()) {
            Map<String, String> mutant = buildStaked(compiler, kept, contracts, m.getValue()[0], m.getValue()[1]);
            var programs = programs(mutant);
            kills.put(m.getKey(), killsOf(evals, e -> mutant.get(e.contract()).equals(baseline.get(e.contract())) ? null
                    : Outcome.of(ValidatorTest.evaluate(programs.apply(e), e.context())), untranslated, replayed));
        }
        // Fail closed: the kills are evidence only when every replay completed (one snapshot, before any kill is returned).
        var replay = replayed.snapshot();
        if (!replay.sound()) throw new IllegalStateException("the pinned mutants' replay is not evidence: " + replay + "; " + BROKEN);
        int edits = (int) natives.stream().filter(e -> e.key().contains(" / ")).count();
        int excluded = (int) natives.stream().filter(e -> untranslated.contains(e.at())).count();
        return new PinnedKills(kills, natives.size(), edits, excluded, raw.perArm());
    }

    /** Per evaluation, {@code scripts}' program for its contract with its params applied (cached). */
    private static java.util.function.Function<StakedEvaluation, Program> programs(Map<String, String> scripts) {
        var cache = new ConcurrentHashMap<String, Program>();
        return e -> cache.computeIfAbsent(e.contract() + "|" + (e.params() == null ? "" : e.params().toString()),
                k -> evaluationOnly(null, e.params(), scripts.get(e.contract())).program());
    }

    /**
     * The kept project copied, {@code find} replaced by {@code with} in {@code lib/joust/instance.ak} (null: unmutated), only
     * {@code contracts}' validators kept, built with the compact trace level (no {@code -D}: a mutant may leave a parameter
     * unused); returns each contract's script as its .plutus.json gives it (the compiled code in one CBOR byte string).
     */
    private static Map<String, String> buildStaked(org.julclang.state.aiken.AikenCompiler compiler, Path kept, Set<String> contracts,
                                                   String find, String with) throws IOException {
        Path dir = Files.createTempDirectory("joust-m3-pinned-");
        try {
            try (var s = Files.walk(kept)) {
                for (Path p : (Iterable<Path>) s::iterator) {
                    Path rel = kept.relativize(p);
                    if (rel.toString().equals("plutus.json")) continue;
                    Path to = dir.resolve(rel.toString());
                    if (Files.isDirectory(p)) Files.createDirectories(to);
                    else Files.copy(p, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
            var modules = new java.util.HashMap<String, String>();
            for (String c : contracts) modules.put(snake(c), c);
            // r28: each validator is validators/<package path>/<module>/script.ak (Binding.validatorModule).
            try (var s = Files.walk(dir.resolve("validators"))) {
                for (Path v : s.filter(Files::isRegularFile).toList()) {
                    if (!modules.containsKey(v.getParent().getFileName().toString())) Files.delete(v);
                }
            }
            if (find != null) {
                Path lib = dir.resolve("lib/joust/instance.ak");
                String text = Files.readString(lib);
                int at = text.indexOf(find);
                if (at < 0 || text.indexOf(find, at + 1) >= 0) throw new IllegalStateException("the pinned mutant's text is not once in instance.ak: " + find);
                Files.writeString(lib, text.replace(find, with));
            }
            var run = compiler.run(dir, List.of("build", "-t", "compact"));
            if (run.exitCode() != 0) throw new IllegalStateException("aiken build failed in " + dir + ": " + run.stderr() + run.stdout());
            var blueprint = org.julclang.state.aiken.Blueprint.parse(Files.readString(dir.resolve("plutus.json")));
            var out = new java.util.HashMap<String, String>();
            for (var v : blueprint.validators().entrySet()) {
                String path = v.getKey().substring(0, v.getKey().indexOf('.'));   // <package path>/<module>/script
                String module = path.endsWith("/script") ? path.substring(path.lastIndexOf('/', path.length() - "/script".length() - 1) + 1,
                        path.length() - "/script".length()) : path;
                String c = modules.get(module);
                if (c != null) out.put(c, cborBytes(v.getValue().compiledCode()));
            }
            for (String c : contracts) if (!out.containsKey(c)) throw new IllegalStateException(c + ": no validator " + snake(c) + " in the build");
            return out;
        } finally {
            try (var s = Files.walk(dir)) {
                s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /** A contract's Aiken module name (StakedCounterV1: staked_counter_v1). */
    static String snake(String contract) {
        return contract.replaceAll("([a-z0-9])([A-Z])", "$1_$2").replaceAll("([a-z])([0-9])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
    }

    /** {@code hex} (bytes) as one CBOR byte string, in hex. */
    static String cborBytes(String hex) {
        int n = hex.length() / 2;
        String head = n < 24 ? String.format("%02x", 0x40 + n) : n < 256 ? String.format("58%02x", n)
                : n < 65536 ? String.format("59%04x", n) : String.format("5a%08x", n);
        return head + hex;
    }

    /** The export's decision: whether the records were written, and why not. */
    record Export(boolean written, List<String> problems) {}

    /**
     * #253 r4 (Codex: the summaries checked outcomes after writing records): this run's records to {@code <RECORDS>/<file>},
     * decided once and before anything is written. The old file is deleted first; the records are written only when the
     * observations are sound (every one completed, none failed) and the run's outcomes are clean: no test failed or
     * aborted, no container failed or aborted, no failure at all. Otherwise nothing is written (and none is left over), so
     * the native pass, which reads only the file, can never pair a run that failed or aborted after its observations.
     */
    static Export exportRecords(Path dir, String file, Observations observed, org.junit.platform.launcher.listeners.TestExecutionSummary s,
                                List<Map<String, Object>> records) {
        try {
            Files.createDirectories(dir);
            Files.deleteIfExists(dir.resolve(file));
            var problems = new ArrayList<String>();
            if (!observed.sound()) problems.add("observations " + observed);
            if (s.getTestsFailedCount() != 0) problems.add(s.getTestsFailedCount() + " tests failed");
            if (s.getTestsAbortedCount() != 0) problems.add(s.getTestsAbortedCount() + " tests aborted");
            if (s.getContainersFailedCount() != 0) problems.add(s.getContainersFailedCount() + " containers failed");
            if (s.getContainersAbortedCount() != 0) problems.add(s.getContainersAbortedCount() + " containers aborted");
            if (s.getTotalFailureCount() != 0) problems.add(s.getTotalFailureCount() + " failures");
            if (s.getTestsSucceededCount() == 0) problems.add("no test succeeded");
            if (!problems.isEmpty()) return new Export(false, List.copyOf(problems));
            var mapper = new ObjectMapper();
            var sb = new StringBuilder();
            for (var m : records) sb.append(mapper.writeValueAsString(m)).append('\n');
            Files.writeString(dir.resolve(file), sb.toString());
            return new Export(true, List.of());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** {@link #exportRecords} of this JVM's records and observations to {@link #RECORDS}. */
    static Export writeRecords(String file, org.junit.platform.launcher.listeners.TestExecutionSummary s) {
        if (RECORDS == null) throw new IllegalStateException("joust.aiken.leg.records is not set");
        List<Map<String, Object>> records;
        synchronized (RECORDED) {
            records = List.copyOf(RECORDED);
        }
        return exportRecords(Path.of(RECORDS), file, OBSERVED.snapshot(), s, records);
    }

    /** Deletes {@code <RECORDS>/<file>} (a run starts with none: only a clean summary writes it). */
    static void clearRecords(String file) {
        if (RECORDS == null) return;
        try {
            Files.deleteIfExists(Path.of(RECORDS).resolve(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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
