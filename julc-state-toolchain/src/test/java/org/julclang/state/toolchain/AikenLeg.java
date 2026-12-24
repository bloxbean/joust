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
     * ADR-0026 D10 rule 8, the raw-context differential (on unless {@code -Djoust.aiken.leg.raw=false}): each arm's first
     * context both validators accept (per contract, purpose and redeemer constructor) is edited by {@link RawContexts},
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
    /** Per contract and list: edits, equal verdicts, Aiken alone accepts, Aiken alone refuses (a refuse-more class). */
    static final Map<String, int[]> RAW_TALLY = new ConcurrentHashMap<>();
    /** #245 r3 C104: per contract and list, the malformed-copy-before edits: both refuse, both accept, verdicts differ. */
    static final Map<String, int[]> RAW_BEFORE = new ConcurrentHashMap<>();
    /** Per arm kind (purpose): edits. */
    static final Map<String, int[]> RAW_ARMS = new ConcurrentHashMap<>();
    static final List<String> RAW_PROBLEMS = java.util.Collections.synchronizedList(new ArrayList<>());
    static final List<String> RAW_REFUSE_MORE = java.util.Collections.synchronizedList(new ArrayList<>());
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

    private static List<String> traces(EvalResult r) {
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
     * #245 r7: the off-ledger bases (LedgerShape.unmintable). #245 r8 C234: every distinct off-ledger context of an arm is
     * one of its bases, and every name one excludes is collected for the mint proofs ({@link org.julclang.state.testkit.OffLedgerBases}).
     */
    static final org.julclang.state.testkit.OffLedgerBases OFF_LEDGER = new org.julclang.state.testkit.OffLedgerBases();
    /** #245 r7: each off-ledger base's edits the Aiken validator alone refuses (counted and pinned, never admitted). */
    static final Map<String, Integer> OFF_LEDGER_REFUSALS = new ConcurrentHashMap<>();
    /** #245 r7: each off-ledger base's edits (no rule-8 edits), and its Aiken-only refusals in full (both complete traces). */
    static final Map<String, Integer> OFF_LEDGER_EDITS = new ConcurrentHashMap<>();
    static final Set<String> OFF_LEDGER_REFUSED = ConcurrentHashMap.newKeySet();

    /** #245 r7: each MINT arm's first ledger-shaped base and each contract's description, for {@link org.julclang.state.testkit.MintProof}. */
    static final Map<String, org.julclang.state.testkit.MintProof.Probe> MINT_PROBES = new ConcurrentHashMap<>();
    static final Map<String, com.fasterxml.jackson.databind.JsonNode> MINT_DESCRIPTIONS = new ConcurrentHashMap<>();

    /** #245 r7: the leg's proof that every name an off-ledger base excludes is unmintable (MintProof). */
    static List<String> mintProofs(String leg, java.util.function.Consumer<String> print) {
        String build = TRACES ? "traced" : "default";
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

    /** #245 r7, r8 C234: the off-ledger bases of this run, as pin rows ({@link org.julclang.state.testkit.OffLedgerBases#rows}). */
    static List<String> offLedgerRows(String leg) {
        return OFF_LEDGER.rows(leg, TRACES ? "traced" : "default", OFF_LEDGER_REFUSALS, RAW_DONE::contains);
    }

    /**
     * #245 r7: the problems of this run's off-ledger bases against {@code /aiken-offledger.tsv}'s pins for {@code leg} and
     * this build: exactly the pinned rows (a new base, a changed count or reason, a pinned row gone: each fails until reviewed).
     */
    static List<String> offLedgerProblems(String leg) {
        try (var in = AikenLeg.class.getResourceAsStream("/aiken-offledger.tsv")) {
            if (in == null) return List.of("off-ledger pins: no /aiken-offledger.tsv on the class path");
            return org.julclang.state.testkit.OffLedgerBases.problems(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), leg,
                    TRACES ? "traced" : "default", offLedgerRows(leg));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Rule 8's coverage per arm and arm kind, against the contracts' arm inventory (#234 final pass D44). */
    static final org.julclang.state.testkit.RawCoverage RAW_COVERAGE = new org.julclang.state.testkit.RawCoverage();

    /** The description of {@code contract}'s Aiken build (its arm inventory), beside its script in dsl-aiken's classes. */
    static Path descriptionFile(String contract) {
        return Path.of(CLASSES).resolve("META-INF/joust/org.julclang.state.examples.dsl." + contract + ".json");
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
        var m = java.util.regex.Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum field replaced by .*$").matcher(v.name());
        if (!m.matches()) return null;
        var sc = (PlutusData.ConstrData) context;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        int at = Integer.parseInt(m.group(2));
        boolean reference = m.group(1).equals("reference inputs");
        if (!org.julclang.state.testkit.RawArm.onlyInlinePayload(context, v.edit().apply(context, k -> k), reference ? 1 : 0, at)) return null;
        var purpose = (PlutusData.ConstrData) sc.fields().get(2);
        boolean spend = purpose.constructorTag().equals(java.math.BigInteger.ONE);
        List<PlutusData> ins = ((PlutusData.ListData) info.fields().get(0)).items();
        // The spent input's script hash: the own policy (a spend's: its instance and objects are under it).
        byte[] own = null;
        if (purpose.constructorTag().signum() == 0 && purpose.fields().get(0) instanceof PlutusData.BytesData pol) own = pol.value();   // a mint: its policy
        int spent = org.julclang.state.testkit.RawArm.spentAt(context);
        if (spend && spent >= 0) own = org.julclang.state.testkit.RawArm.scriptHash((PlutusData.ConstrData) ((PlutusData.ConstrData) ins.get(spent)).fields().get(1));
        if (reference) {
            var ri = (PlutusData.ConstrData) ((PlutusData.ListData) info.fields().get(1)).items().get(at);
            int n = org.julclang.state.testkit.RawArm.readAt(context, at, arm);
            if (n > 0) {
                return new org.julclang.state.testkit.RawI8.Position("1/2", "D12 class 1/2: a read state decoded at entry", arm.word(),
                        "#read:" + arm.word() + "." + n, n);
            }
            // #245 r4 (M3): an owned call's shared state (policies.shared): the reference input at the own address holding
            // the own instance token (D12 class 2, "shared ... object state").
            var o = (PlutusData.ConstrData) ri.fields().get(1);
            if (arm.shared() && spend && own != null && Arrays.equals(org.julclang.state.testkit.RawArm.scriptHash(o), own)
                    && org.julclang.state.testkit.RawArm.holdsInstance(o, own)) {
                return new org.julclang.state.testkit.RawI8.Position("2", "D12 class 2: an owned call's shared state (M3)", arm.word(), null, 0);
            }
            // #245 r4 (M3, coordinator r30 (a)): an owned or keyed creation's instance state: the reference input at the own
            // address holding the own instance token. Only init's and the instance's continuing outputs write that datum,
            // each deep-checked (inline datum == the result). Review F48: only a creation reading the instance
            // (recipe.shared), and only the instance its redeemer names.
            if (arm.creation() && !spend && own != null && arm.instanceField() >= 0 && Arrays.equals(org.julclang.state.testkit.RawArm.scriptHash(o), own)
                    && sc.fields().get(1) instanceof PlutusData.ConstrData r && r.fields().size() > arm.instanceField()
                    && r.fields().get(arm.instanceField()) instanceof PlutusData.BytesData named
                    && Arrays.equals(org.julclang.state.testkit.RawArm.instanceName(o, own), named.value())) {
                return new org.julclang.state.testkit.RawI8.Position("2", "D12 class 2: a creation's instance state (M3)", arm.word(), null, 0);
            }
            return null;   // a reference input no read or shared state of this arm resolves to
        }
        if (!spend) return null;
        // The own input's datum: the own state's typed decode (class 2). #253 r6 C215, #245 r7 C231: only the spent input as
        // both validators resolve it (the last under the out-ref), at a script, holding the own state's token by its own
        // policy (RawArm.ownTokenKind: one instance or object token, quantity 1; ruling A's fungible tokens beside an
        // instance). Any other input under the out-ref is no position.
        var in = (PlutusData.ConstrData) ins.get(at);
        if (org.julclang.state.testkit.DataKey.of(in.fields().get(0)).equals(org.julclang.state.testkit.DataKey.of(purpose.fields().get(0)))) {
            if (at != spent || org.julclang.state.testkit.RawArm.ownStateAt(context, at, kinds) == null) return null;
            return new org.julclang.state.testkit.RawI8.Position("2", "D12 class 2: the own state's typed decode", arm.word(), null, 0);
        }
        // #245 r4 (M3): a move's destination (policies.into): the input at the own address holding the own instance token the
        // redeemer's field 0 names (D12 class 2, "a move's destination").
        var o = (PlutusData.ConstrData) in.fields().get(1);
        if (arm.into() && own != null && sc.fields().get(1) instanceof PlutusData.ConstrData r && !r.fields().isEmpty()
                && r.fields().get(0) instanceof PlutusData.BytesData into && Arrays.equals(org.julclang.state.testkit.RawArm.scriptHash(o), own)
                && Arrays.equals(org.julclang.state.testkit.RawArm.instanceName(o, own), into.value())) {
            return new org.julclang.state.testkit.RawI8.Position("2", "D12 class 2: a move's destination (M3)", arm.word(), null, 0);
        }
        // #245 r4 (M3, coordinator r30 (b)): an intent's datum on the batch arm: an input at the own address holding an own
        // 0x49 token. Only CreateIntent writes it: the output's datum == the MINT redeemer's intent, which JuLC's strict
        // boundary check (Lifecycle) and Aiken's typed redeemer check whole (PoolTest#createIntent_aMalformedIntent...).
        // Review F49: only an intent whose field 0 (its instance) is the instance being batched (the spent input's).
        byte[] batched = own == null || spent < 0 ? null
                : org.julclang.state.testkit.RawArm.instanceName((PlutusData.ConstrData) ((PlutusData.ConstrData) ins.get(spent)).fields().get(1), own);
        PlutusData intent = org.julclang.state.testkit.RawArm.inline(o);
        if (arm.batch() && own != null && batched != null && Arrays.equals(org.julclang.state.testkit.RawArm.scriptHash(o), own)
                && org.julclang.state.testkit.RawArm.holdsIntent(o, own)
                && intent instanceof PlutusData.ConstrData id && !id.fields().isEmpty() && id.fields().get(0) instanceof PlutusData.BytesData of
                && Arrays.equals(of.value(), batched)) {
            return new org.julclang.state.testkit.RawI8.Position("2", "D12 class 2: an intent on the batch (M3)", arm.word(), null, 0);
        }
        return null;   // another input's datum is no state this arm decodes in a D12 class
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

    /** #245 r4 C120: the nested-list edits by arm and category ({@code <arm>\t<category>}): {edits, after the match}. */
    static final Map<String, int[]> RAW_NESTED_ARMS = new ConcurrentHashMap<>();

    private static final Map<String, com.fasterxml.jackson.databind.JsonNode> DESCRIPTIONS = new ConcurrentHashMap<>();

    /**
     * #245 r4 C118-C120: the evaluated arm of {@code julcContext} ({@link org.julclang.state.testkit.RawArm}): from the
     * contract's description, its params as data and {@code f}'s output registry.
     */
    static org.julclang.state.testkit.RawArm rawArm(FourWay f, String contract, Object params, PlutusData julcContext) {
        var d = description(f, contract);
        PlutusData p = params == null ? null : params instanceof PlutusData pd ? pd : StateHarness.data(params);
        return org.julclang.state.testkit.RawArm.of(d, p, julcContext, f.harness.outputVerifierHash());
    }

    /** The contract's description: a generated program's own ({@link FourWay#aikenDescription}), else its built file's. */
    private static com.fasterxml.jackson.databind.JsonNode description(FourWay f, String contract) {
        return DESCRIPTIONS.computeIfAbsent(f.aikenDescription != null ? "generated:" + f.aikenDescription : contract, c -> {
            try {
                return new ObjectMapper().readTree(f.aikenDescription != null ? f.aikenDescription : java.nio.file.Files.readString(descriptionFile(c)));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    private static void raw(String contract, String arm, Script aiken, Script built, Program julc, PlutusData julcContext,
                            byte[] julcPolicy, Mutant mutant, ContractSpec<?> spec, Object params, OwnRefs refs,
                            org.julclang.state.testkit.RawArm armFacts, org.julclang.state.testkit.RawI8.Inventory inventory, org.julclang.state.testkit.LedgerShape.Mintable kinds,
                            String offLedger) {
        PlutusData aikenContext = forBuild(julcContext, julcPolicy, aiken.policy(), refs);
        if (mutant == null && offLedger == null && ((PlutusData.ConstrData) julcContext).fields().get(2) instanceof PlutusData.ConstrData si0
                && si0.constructorTag().signum() == 0) {
            MINT_PROBES.putIfAbsent(arm, new org.julclang.state.testkit.MintProof.Probe(julc, aiken.program(), julcContext, aikenContext, julcPolicy, aiken.policy()));
        }
        PlutusData builtContext = aiken == built ? aikenContext
                : forBuild(julcContext, julcPolicy, built.policy(), refs);
        var rename = RawContexts.renaming(julcPolicy, aiken.policy());
        var renameBuilt = RawContexts.renaming(julcPolicy, built.policy());
        var variants = RawContexts.variants(julcContext);
        var contextKey = org.julclang.state.testkit.DataKey.of(julcContext);   // once: the context every edit of the arm edits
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
            try {
                residual(ac, julcPolicy, "the edited Aiken context");
                residual(jc, aiken.policy(), "the edited JuLC context");
                if (aiken != built) {
                    residual(v.edit().apply(builtContext, renameBuilt), julcPolicy, "the edited built context");
                    residual(jc, built.policy(), "the edited JuLC context");
                }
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
                }
                continue;
            }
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
                        confirm(mutant, spec, params, p -> residualOrFail(vv.edit().apply(forBuild(julcContext, julcPolicy, p, refs),
                                RawContexts.renaming(julcPolicy, p)), julcPolicy), vector);
                    }
                }
                continue;
            }
            PlutusData jcf = jc, acf = ac;
            EvalResult j = ValidatorTest.evaluate(julc, jcf), a = ValidatorTest.evaluate(aiken.program(), acf);
            rawBase(bk, () -> j, () -> a, false);   // the same operation as the mutation runs' (one complete entry)
            if (offLedger != null) {
                // #245 r7 (the coordinator's ruling on Settle SPEND #4): a base the ledger could not hold (LedgerShape.unmintable)
                // keeps the verdict comparison: an Aiken-only acceptance is an I2 problem; an Aiken-only refusal is counted
                // (pinned per leg and build), never admitted; traces are not compared. Its edits are no rule-8 edits: no
                // tally, no coverage (an arm needs a ledger-shaped base).
                String where = arm + " [" + v.list() + ": " + v.name() + "]";
                OFF_LEDGER_EDITS.merge(arm, 1, Integer::sum);
                if (a.isSuccess() && !j.isSuccess()) {
                    rawProblem(where + ": the Aiken validator ACCEPTS what the JuLC validator refuses, on an off-ledger base (JuLC traces " + j.traces() + ")");
                } else if (!a.isSuccess() && j.isSuccess()) {
                    OFF_LEDGER_REFUSALS.merge(arm, 1, Integer::sum);
                    OFF_LEDGER_REFUSED.add(where + ": Aiken refuses (traces " + a.traces() + "), JuLC accepts (traces " + j.traces() + ")");
                    // #262 r4 C328's pattern: a five-way plan pins no off-ledger base, so there the refusal is the plan's own
                    // problem (its gate, a saved case replayed alone too), never only the aggregate count.
                    if (PLAN_RAW.get() != null) rawProblem(where + ": the Aiken validator refuses what the JuLC validator accepts, on an off-ledger"
                            + " base of a generated program (none is pinned; Aiken traces " + a.traces() + ", JuLC traces " + j.traces() + ")");
                }
                continue;
            }
            PlanRaw plan = PLAN_RAW.get();
            if (plan != null) plan.edits.incrementAndGet();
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
            if (v.name().contains(" copied before it (another out-ref) with payment credential tag 2")) {
                // #245 r3 C104: a malformed copy ahead of the entry (a reference input's: reads.holds_instance meets it first).
                int[] b = RAW_BEFORE.computeIfAbsent(contract + "\t" + v.list(), k -> new int[3]);
                synchronized (b) {
                    b[j.isSuccess() == a.isSuccess() ? (j.isSuccess() ? 1 : 0) : 2]++;
                }
            }
            Nested nested = nestedCategory(v, julcContext, armFacts);   // #245 r2 C97, r3 C109, r4 C119/C120
            if (nested != null) {
                RAW_COVERAGE.nested(nested.category(), nested.afterMatch());
                int[] na = RAW_NESTED_ARMS.computeIfAbsent(arm + "\t" + nested.category(), k -> new int[2]);
                synchronized (na) {
                    na[0]++;
                    if (nested.afterMatch()) na[1]++;
                }
            }
            String what = arm + " [" + v.list() + ": " + v.name() + "]";
            if (a.isSuccess() && j.isSuccess()) {
                // #253 r6 C217 (C199's rule, here at its origin): both accept with the same complete trace lists.
                String diff = acceptedTraces(what, a.traces(), j.traces());
                if (diff != null) rawProblem(diff);
            } else if (a.isSuccess() && !j.isSuccess()) {
                rawProblem(what + ": the Aiken validator ACCEPTS what the JuLC validator refuses (JuLC traces " + j.traces() + ")");
            } else if (!a.isSuccess() && j.isSuccess()) {
                // #262 r3 V1010 (C324): a D12 position and an untraced Aiken refusal at its entry (the shared decision).
                var c = org.julclang.state.testkit.RawI8.refuseMore(refuseMoreClass(v, julcContext, armFacts, kinds), a.traces());
                if (c == null) rawProblem(what + ": the Aiken validator refuses what the JuLC validator accepts (Aiken traces " + a.traces() + ")");
                else RAW_REFUSE_MORE.add(what + " (" + c + ")");
            } else if (!a.isSuccess()) {
                // I8 on ill-typed data (#245 C86): where both refuse, the refusals name the same check (in both builds: the
                // keys are kept, D7), or the difference is one D12 lists.
                // #245 r2 C96: the complete ordered trace lists; a D12 exception holds for the complete pair only.
                String at = lastTrace(a), jt = lastTrace(j);
                String aKey = at == null ? null : traceClass(at), jk = jt == null ? null : traceClass(jt);
                if (org.julclang.state.testkit.RawI8.same(a.traces(), j.traces())) {
                    RAW_SAME_REFUSAL.incrementAndGet();
                } else {
                    String x = i8Exception(v, julcContext, armFacts, kinds, inventory, a.traces(), j.traces());
                    if (x == null) rawProblem(what + ": both refuse, naming different checks (I8): Aiken " + a.traces() + ", JuLC " + j.traces());
                    else RAW_I8_EXCEPTIONS.add(what + " (" + x + "; Aiken " + aKey + ", JuLC " + jk + ")");
                }
            }
        }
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
        private record Enc(PlutusData value, List<int[]> paths, List<int[]> wires) {
        }

        private final java.util.IdentityHashMap<PlutusData, Enc> encoded = new java.util.IdentityHashMap<>();
        private final List<Enc> states = new ArrayList<>();
        private volatile OwnRefs active = OwnRefs.NONE;

        synchronized void encoded(PlutusData value, List<int[]> paths) {
            encoded(value, paths, List.of());
        }

        synchronized void encoded(PlutusData value, List<int[]> paths, List<int[]> wires) {
            if (!paths.isEmpty() || !wires.isEmpty()) encoded.put(value, new Enc(value, List.copyOf(paths), List.copyOf(wires)));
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
         * token of its policy (one token of quantity 1: the instance's, an object's, an intent's or a keyed node's). Another
         * own-address UTxO (no thread token) is no state's slot.
         */
        static boolean stateSlot(org.julclang.ledger.TxOut o, byte[] policy) {
            if (!ownAddress(o, policy)) return false;
            for (var p : o.value().toPlutusData() instanceof PlutusData.MapData m ? m.entries() : List.<PlutusData.Pair>of()) {
                if (p.key() instanceof PlutusData.BytesData b && Arrays.equals(b.value(), policy)) {
                    var names = ((PlutusData.MapData) p.value()).entries();
                    return names.size() == 1 && names.get(0).value().equals(PlutusData.integer(1));
                }
            }
            return false;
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
                if (e != null) out.add(new OwnRef(node, e.paths(), e.wires(), new Site(slot, key, path)));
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
     * Value-shaped payload anywhere else is never renamed by its shape.
     */
    static PlutusData forBuild(PlutusData context, byte[] from, byte[] to, OwnRefs refs) {
        return ownScript(ScriptContexts.retarget(context, from, to), from, to, refs);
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
        String cborHex;
        try {
            cborHex = new ObjectMapper().readTree(Files.readString(scriptFile(f.name))).get("cborHex").asText();
            // #234 D65: the hand-off's script paired with the Aiken description the leg's coverage reads, before any params
            // or caching (a mutant's script, built later from its own source, is never paired with it).
            pairedHash(f.name, Files.readString(descriptionFile(f.name)), cborHex);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        observe(f, cborHex, f.name, null);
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

    private static void observe(FourWay f, String cborHex, String contract, String program) {
        boolean illTyped = program != null;
        Object params = f.rawParams != null ? f.rawParams : f.params == null ? null : f.java(f.params);
        Script built = script(f.spec, params, cborHex);
        byte[] julcPolicy = f.harness.policy();
        if (Arrays.equals(julcPolicy, built.policy())) {
            throw new IllegalStateException(f.name + ": the Aiken and the JuLC script have the same hash: the leg is not the Aiken build");
        }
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
                    julcContext = as == null ? context : forBuild(context, julcPolicy, as, refs);
                    aikenContext = as != null ? julcContext
                            : forBuild(julcContext, julcPolicy, aiken.policy(), refs);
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
                                            : forBuild(julcContext, julcPolicy, p, refs),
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
                                org.julclang.state.testkit.RawI8.Inventory.NONE, kinds(description(f, contract)), off));   // a mutation run classifies nothing (its base does)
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
                if (RAW && ledger && a.isSuccess() && j.isSuccess()) {
                    // #245 r5 C127: a generated program's arms are keyed by the program's identity (every generated program is
                    // observed as GENERATED): two programs with the same purpose and constructor each reach rule 8, and their
                    // baselines (RawKey, by arm) never mix.
                    String arm = arm(rawIdentity(contract, program), key, julcContext);
                    // #245 r7: a base the ledger could not hold (an own-policy token the policy cannot mint) is the arm's
                    // off-ledger base, compared on verdicts only; the arm's rule-8 base is a ledger-shaped one.
                    String off = org.julclang.state.testkit.LedgerShape.offLedger(description(f, contract), julcContext);
                    String identity = rawIdentity(contract, program);
                    MINT_DESCRIPTIONS.putIfAbsent(identity, description(f, contract));
                    // #245 r8 C235: a five-way plan pins no off-ledger base: one fails the plan's own gate, whatever its verdicts
                    // (a saved case replayed alone too), and is taken nowhere (no base, no pin row, no excluded name).
                    boolean planOff = off != null && PLAN_RAW.get() != null;
                    if (planOff) rawProblem(arm + ": an off-ledger base in a generated program (the five-way pins none): " + off);
                    // #245 r8 C234: every distinct off-ledger context is a base, every name it excludes collected for the proofs.
                    boolean take = planOff ? false : off == null ? RAW_DONE.add(arm)
                            : OFF_LEDGER.take(identity, arm, julcContext, off, org.julclang.state.testkit.LedgerShape.unmintableNames(description(f, contract), julcContext));
                    if (take) raw(contract, arm, aiken, built, f.harness.program(), julcContext,
                            julcPolicy, null, f.spec, params, refs, rawArm(f, contract, params, julcContext), rawInventory(f, contract, julcContext),
                            kinds(description(f, contract)), off);
                }
                int[] t = TALLY.computeIfAbsent(contract, k -> new int[4]);
                synchronized (t) {
                    t[0]++;
                    t[a.isSuccess() ? 1 : 2]++;
                    if (!ordered) t[3]++;
                }
                if (program != null) countPaired(program, a.isSuccess());   // C200: this thread's run only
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
                if (problem != null) {
                    MISMATCHES.add(problem);
                    difference = problem;
                    break observe;
                }
                if (illTyped && as == null && j.isSuccess()) {
                    // #245 r7 C230: the vectors' D12 positions and crossed cases are decided on this arm (built once, on demand).
                    var armFacts = rawArm(f, contract, params, julcContext);
                    var arm = new IllTypedArm(armFacts, () -> rawInventory(f, contract, julcContext), kinds(description(f, contract)));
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
        if (fs.get(2) instanceof PlutusData.ConstrData si && is(si, 1) && si.fields().get(1) instanceof PlutusData.ConstrData some
                && is(some, 0) && !some.fields().isEmpty()) {
            PlutusData ref = si.fields().get(0), datum = some.fields().get(0);
            var ws = variants(datum, DEPTH);
            for (var w : ws.entrySet()) vectors.put("spent datum" + w.getKey(), spent(context, ref, datum, w.getValue()));
            fieldCoverage(datum, ws.keySet());
        }
        // Each output's inline datum (TxOut Constr 0 [address, value, Constr 2 [d], script]) in the tx info's outputs (field 2).
        var info = (PlutusData.ConstrData) fs.get(0);
        var outs = ((PlutusData.ListData) info.fields().get(2)).items();
        for (int i = 0; i < outs.size(); i++) {
            if (!(outs.get(i) instanceof PlutusData.ConstrData o && o.fields().get(2) instanceof PlutusData.ConstrData od && is(od, 2))) continue;
            for (var w : variants(od.fields().get(0), DEPTH).entrySet()) {
                var newOuts = new ArrayList<>(outs);
                newOuts.set(i, with(o, 2, new PlutusData.ConstrData(2, List.of(w.getValue()))));
                vectors.put("output " + i + " datum" + w.getKey(), with(context, 0, with(info, 2, new PlutusData.ListData(newOuts))));
            }
        }
        for (var v : vectors.entrySet()) {
            EvalResult a = ValidatorTest.evaluate(aiken.program(), ScriptContexts.retarget(v.getValue(), julcPolicy, aiken.policy()));
            judge(key, v.getKey(), context, v.getValue(), a, () -> ValidatorTest.evaluate(julc, v.getValue()), arm);
        }
        // The params: both scripts applied to the same ill-typed params, the context retargeted to each applied hash.
        if (f.params != null) {
            for (ParamsVector pv : paramsVectors(f, aikenHex, julcPolicy)) {
                EvalResult a = ValidatorTest.evaluate(pv.aiken().program(), ScriptContexts.retarget(context, julcPolicy, pv.aiken().policy()));
                judge(key, "params" + pv.label(), context, context, a,
                        () -> ValidatorTest.evaluate(pv.julc().program(), ScriptContexts.retarget(context, julcPolicy, pv.julc().policy())), arm);
            }
        }
    }

    /**
     * #245 r7 C230: what an ill-typed vector's verdicts are judged on: the evaluated arm ({@link org.julclang.state.testkit.RawArm}),
     * its check inventory (built only for a crossed case) and what the contract's policy mints (its kinds, #245 r8 C237).
     */
    record IllTypedArm(org.julclang.state.testkit.RawArm arm, java.util.function.Supplier<org.julclang.state.testkit.RawI8.Inventory> inventory,
                       org.julclang.state.testkit.LedgerShape.Mintable kinds) {}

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
        if (at < 0 || org.julclang.state.testkit.RawArm.ownStateAt(base, at, kinds) == null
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
        var p = arm == null ? null : illTypedPosition(label, base, vector, arm.arm(), arm.kinds());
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
            if (!(inputs.get(i) instanceof PlutusData.ConstrData in) || !in.fields().get(0).equals(ref)) continue;
            var out = (PlutusData.ConstrData) in.fields().get(1);
            if (!(out.fields().get(2) instanceof PlutusData.ConstrData od && is(od, 2) && od.fields().get(0).equals(from))) {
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
            // By the full tag (#234 r13 C194, on M2c): a datum or a redeemer may carry any constructor tag.
            out.accept(path + " with a trailing field", new PlutusData.ConstrData(c.constructorTag(), trailing));
            out.accept(path + " of an unknown constructor", new PlutusData.ConstrData(c.constructorTag().add(java.math.BigInteger.valueOf(17)), c.fields()));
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
    private record ParamsVector(String label, Script julc, Script aiken) {}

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
                out.add(new ParamsVector(w.getKey(), applied(f.spec, julcHex, w.getValue()), applied(f.spec, aikenHex, w.getValue())));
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
