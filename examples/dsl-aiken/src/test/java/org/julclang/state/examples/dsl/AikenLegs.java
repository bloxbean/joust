package org.julclang.state.examples.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.state.runtime.ContractSpec;
import org.julclang.state.runtime.StateContractHandle;
import org.julclang.state.testkit.EvaluationScripts;
import org.julclang.state.testkit.RawContexts;
import org.julclang.state.testkit.RawCoverage;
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
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ADR-0026 D10's two legs: every transaction a test evaluates on a contract's Aiken validator (this module's build) is
 * also evaluated on its JuLC validator (examples/dsl's build, read by path), and the verdicts must be equal.
 * <p>
 * {@link #of} is {@code StateHarness.of} for the scenario tests this module copies from examples/dsl and the Java examples
 * (build.gradle's {@code copyScenarios}): the harness it returns evaluates the Aiken script, and its observer runs the JuLC
 * script on the same transaction. Both contexts are in ledger order (values sorted), and the JuLC one is retargeted at
 * the typed positions of the script's own hash only ({@link ScriptContexts}: policy ids, script credentials, purposes),
 * never in a redeemer or datum. Equal verdicts per script evaluation (each spend and the mint). With traces on both sides,
 * a refusal traced on one side must be traced on the other, with the same failing check or {@code require} key, and the
 * JVM's key where the test states it ({@link #expecting}); a refusal no check names (a failing {@code expect} or builtin)
 * is untraced on both.
 * <p>
 * Mutation runs ({@link AikenMutationTest}) set {@link #MUTANT}, per thread (several run at once, #234 review D13): a
 * mutant Aiken script for one contract, and a {@link Sink} that records the run's evaluations and mismatches rather than
 * throwing (some scenario tests catch nothing, others assert).
 */
public final class AikenLegs {
    private AikenLegs() {}

    static final Path JULC_CLASSES = Path.of(prop("joust.julc.classes"));
    /** The test-only probe contracts (src/probe/jsc): their JuLC leg is this module's probe source set, not examples/dsl. */
    static final List<String> PROBES = List.of(prop("joust.aiken.probes").split(","));
    /**
     * TEST ONLY (#245): the M2 probes (src/probe/jsc, JuLC leg in the probe source set as for PROBES), whose scenarios are the
     * toolchain's four-way tests (AikenProbeFourWayTest), so they are mutated as the M2 contracts are, never measured here.
     */
    static final List<String> LEG_PROBES = List.of(prop("joust.aiken.legProbes").split(","));

    /** Whether {@code contract} is a probe of either kind (its JuLC build is the probe source set's). */
    static boolean probe(String contract) {
        return PROBES.contains(contract) || LEG_PROBES.contains(contract);
    }
    static final Path JULC_PROBE_CLASSES = Path.of(prop("joust.julc.probe.classes"));
    static final Path AIKEN_CLASSES = Path.of(prop("joust.aiken.classes"));
    static final ObjectMapper JSON = new ObjectMapper();

    /**
     * The project the processor built and kept (ADR-0026 D5): {@code <work>/project-<random>}, one per build. The build
     * empties the work directory before each compile, so there is exactly one.
     */
    static java.nio.file.Path keptProject() {
        java.nio.file.Path work = java.nio.file.Path.of(prop("joust.aiken.work"));
        try (var s = java.nio.file.Files.list(work)) {
            var dirs = s.filter(p -> java.nio.file.Files.isDirectory(p) && p.getFileName().toString().startsWith("project-")).toList();
            if (dirs.size() != 1) throw new IllegalStateException("expected one kept project in " + work + ", found " + dirs);
            return dirs.get(0);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    static String prop(String name) {
        String v = System.getProperty(name);
        if (v == null) throw new IllegalStateException("system property " + name + " is not set (examples/dsl-aiken/build.gradle sets it)");
        return v;
    }

    /** One script evaluation on both legs. */
    public record Run(String contract, String key, String call, boolean aiken, boolean julc, String aikenTrace, String julcTrace,
                      long aikenCpu, long aikenMem, long julcCpu, long julcMem,
                      /* the evaluated context (the Aiken leg's), the test method that built it, its place in this JVM's order */
                      PlutusData context, String source, long seq,
                      /* the harness's id of the evaluation (StateHarness.observation, #234 r16 C202); -1 for a raw edit */
                      long observation) {
        boolean agree() {
            return aiken == julc;
        }

        boolean tracesCompared() {
            return !aiken && !julc && aikenTrace != null && julcTrace != null;
        }
    }

    /** Every evaluation of this JVM, in order (a test reads its own slice of it). */
    public static final List<Run> RUNS = java.util.Collections.synchronizedList(new ArrayList<>());
    /** The order of evaluations in this JVM (a test method's own evaluations keep their order whatever runs beside it). */
    static final java.util.concurrent.atomic.AtomicLong SEQ = new java.util.concurrent.atomic.AtomicLong();

    /** The test method evaluating now ({@code Class#method}), from the stack: the innermost frame of a @Test method. */
    static String testSource() {
        return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames -> frames
                .filter(f -> {
                    for (var m : f.getDeclaringClass().getDeclaredMethods()) {
                        if (m.getName().equals(f.getMethodName()) && m.isAnnotationPresent(org.junit.jupiter.api.Test.class)) return true;
                    }
                    return false;
                })
                .map(f -> f.getDeclaringClass().getSimpleName() + "#" + f.getMethodName())
                .findFirst().orElse("?"));
    }

    /** The verdict mismatches; in a normal run, every one also failed its test. */
    public static final List<String> MISMATCHES = java.util.Collections.synchronizedList(new ArrayList<>());

    /** A mutation run's evaluations and mismatches (its own, whatever runs beside it). */
    /**
     * A mutation run's own record. {@code traces}: refusals on which the two legs trace different checks, or only one traces
     * (traced builds; ADR-0026 I8): a trace kill, reported apart from the verdict kills (#226 F21, the coordinator's
     * decision on the D10 rule).
     */
    record Sink(List<Run> runs, List<String> verdicts, List<String> orders, List<String> all, List<String> traces,
                Map<String, String> confirmed, java.util.Set<String> sameKeys, java.util.Set<String> rawDone, List<Runnable> rawPending,
                org.julclang.state.testkit.Untranslated untranslated, List<String> translationErrors, List<String> observerErrors,
                java.util.concurrent.atomic.AtomicLong started, java.util.concurrent.atomic.AtomicLong completed,
                java.util.concurrent.atomic.AtomicLong nonInjective) {
        Sink() {
            this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ConcurrentHashMap<>(),
                    ConcurrentHashMap.newKeySet(), ConcurrentHashMap.newKeySet(), new ArrayList<>(), new org.julclang.state.testkit.Untranslated(),
                    java.util.Collections.synchronizedList(new ArrayList<>()), java.util.Collections.synchronizedList(new ArrayList<>()),
                    new java.util.concurrent.atomic.AtomicLong(), new java.util.concurrent.atomic.AtomicLong(), new java.util.concurrent.atomic.AtomicLong());
        }

        /**
         * Whether every observation this run started (each evaluation the observer processed, each of rule 8's deferred edit
         * sets) completed (#234 r15 C196-C198): an observation counts as completed by its very last statement, after all its
         * processing succeeded, so one that failed, however (its failure's description or recording failing too), leaves
         * started above completed. Fail-closed by construction: no record of the failure is needed to break the run.
         */
        boolean complete() {
            return started.get() == completed.get();
        }

        /**
         * Whether this run is broken for want of a comparison (#234 r11 C185, C186, r12 C192, r13 C194, r15): an observation
         * that did not complete, a context the retargeting refused, a translation that failed while confirming a group
         * member, or a recorded failure of the observer. Such a run is never a kill, and none of its confirmations or
         * same-key vectors counts as evidence (AikenMutationTest.kill decides that once, with the scenarios' failures).
         */
        boolean uncompared() {
            return !complete() || untranslated.size() > 0 || !translationErrors.isEmpty() || !observerErrors.isEmpty();
        }

        /** Rule 8's edits recorded during the run, evaluated after it when its own vectors did not decide the mutant. */
        void runRaw() {
            var pending = List.copyOf(rawPending);
            rawPending.clear();
            for (Runnable r : pending) {
                started.incrementAndGet();
                try {
                    r.run();
                    completed.incrementAndGet();   // the very last statement: the edits were all processed
                } catch (Throwable e) {
                    failed(observerErrors, e, () -> "rule 8's edits");   // #234 r13 C194, r14, r15: the run is broken, never a kill
                }
            }
        }
    }

    /** The description of an observer failure that could not be described (its rendering failed too). */
    static final String UNDESCRIBED = "an observer failure that could not be described";

    /**
     * Records a failed observation's description in {@code errors}, best-effort (#234 r15 C196): the run is already broken
     * (its observation never completed), so nothing here is needed for that. The description renders neither the
     * throwable ({@code toString}, {@code getMessage} may be anything) nor anything else unguarded: any failure while
     * describing or recording, a stack overflow included, leaves the constant {@link #UNDESCRIBED}. A VirtualMachineError
     * other than a stack overflow is then rethrown, the original one, so the run fails loudly.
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

    /**
     * A mutation run on this thread: the contract whose Aiken script is replaced, the replacement (CBOR hex), its sink; for
     * a group mutant, each member's "all but this member" script (ADR-0026 D10 rule 3, r6): the member is confirmed
     * ({@link Sink#confirmed}) on a context the group accepts, the JuLC validator refuses and that script refuses.
     */
    record Mutant(String contract, String cborHex, Sink sink, Map<String, String> allBut) {
        Mutant(String contract, String cborHex, Sink sink) {
            this(contract, cborHex, sink, Map.of());
        }
    }

    /**
     * ADR-0026 D10 rule 8 on the scenarios (on unless {@code -Djoust.aiken.raw=false}): every distinct context both
     * validators accept is a base of its arm (RawBases, F56; a mutation run keeps one per arm), edited ({@link RawContexts}) and both evaluate every edit; the Aiken validator must never accept
     * what the JuLC one refuses, and otherwise the verdicts must be equal (D12's refuse-more classes aside). A mutation
     * run evaluates the same edits: a verdict difference on an edit the unmutated scripts agree on is a kill.
     */
    static final boolean RAW = !"false".equals(System.getProperty("joust.aiken.raw", "true"));
    static final java.util.Set<String> RAW_DONE = ConcurrentHashMap.newKeySet();
    /** #253 ADR r34 F56: the bases taken (org.julclang.state.testkit.RawBases: every distinct jointly accepted context). */
    static final org.julclang.state.testkit.RawBases.Taken RAW_BASES = new org.julclang.state.testkit.RawBases.Taken();
    /**
     * #253 r7 C338 (b', the coordinator's ruling): the jointly accepted contexts that are no rule-8 base (the renaming not
     * one to one over the base pair's byte strings): no edits, never evaluated, no coverage; pinned exactly per build in
     * {@code /aiken-raw-non-injective.tsv}. A mutation run counts its own in its sink ({@link Sink#nonInjective}).
     */
    static final org.julclang.state.testkit.NonInjectiveBases RAW_NON_INJECTIVE = new org.julclang.state.testkit.NonInjectiveBases();
    static final java.util.concurrent.atomic.AtomicLong RAW_CLASSIFIED = new java.util.concurrent.atomic.AtomicLong();
    static final Map<String, int[]> RAW_TALLY = new ConcurrentHashMap<>();
    static final List<String> RAW_PROBLEMS = java.util.Collections.synchronizedList(new ArrayList<>());
    static final List<String> RAW_REFUSE_MORE = java.util.Collections.synchronizedList(new ArrayList<>());
    /** Raw edits both validators refuse naming the same check (or both untraced), and those whose difference D12 lists. */
    static final java.util.concurrent.atomic.AtomicInteger RAW_SAME_REFUSAL = new java.util.concurrent.atomic.AtomicInteger();
    static final List<String> RAW_I8_EXCEPTIONS = java.util.Collections.synchronizedList(new ArrayList<>());

    /** The check a refusal's traces name (its last trace's class), or null for an untraced refusal (reported only). */
    static String refusalKey(List<String> traces) {
        return traces == null || traces.isEmpty() ? null : traceClass(traces.get(traces.size() - 1));
    }

    /**
     * ADR-0026 D12's I8 exceptions a raw edit can reach (#245 C86), or null: the shared position-specific classifier
     * ({@link org.julclang.state.testkit.RawI8#exception}, #245 r3 C108) over the edit's refuse-more position and both
     * complete ordered trace lists.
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

    private static final Map<Program, java.util.Set<String>> PROGRAM_STRINGS = java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());

    /**
     * #245 r5 C123: the check inventory of the arm of {@code julcContext} ({@link org.julclang.state.testkit.RawI8.Inventory}):
     * the contract's description, the JuLC build's message map and the JuLC program's strings.
     */
    static org.julclang.state.testkit.RawI8.Inventory rawInventory(String contract, Program julc, PlutusData julcContext) {
        description(contract);
        JsonNode messages = JULC_JSCMAPS.computeIfAbsent(contract, c -> jscmap(AikenParityTest.julcJsc(c), c)).get("messages");
        var strings = PROGRAM_STRINGS.computeIfAbsent(julc, org.julclang.state.testkit.RawI8::strings);
        return org.julclang.state.testkit.RawI8.Inventory.of(DESCRIPTIONS.get(contract), julcContext, messages, strings);
    }

    private static final Map<String, com.fasterxml.jackson.databind.JsonNode> DESCRIPTIONS = new ConcurrentHashMap<>();

    /**
     * #245 r4 C118: the evaluated arm of {@code julcContext} ({@link org.julclang.state.testkit.RawArm}) from the contract's
     * description and its params (no output registry: M1's contracts have none).
     */
    static org.julclang.state.testkit.RawArm rawArm(String contract, Object params, PlutusData julcContext) {
        var d = description(contract);
        PlutusData p = params == null ? null : params instanceof PlutusData pd ? pd : org.julclang.state.testkit.StateHarness.data(params);
        return org.julclang.state.testkit.RawArm.of(d, p, julcContext, null);
    }

    static com.fasterxml.jackson.databind.JsonNode description(String contract) {
        return DESCRIPTIONS.computeIfAbsent(contract, c -> {
            try {
                return new com.fasterxml.jackson.databind.ObjectMapper().readTree(java.nio.file.Files.readString(
                        AIKEN_CLASSES.resolve("META-INF/joust/org.julclang.state.examples.dsl." + c + ".json")));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    /** Rule 8's coverage per arm and arm kind, against the contracts' arm inventory (#234 final pass D44). */
    static final RawCoverage RAW_COVERAGE = new RawCoverage();

    static void rawCoverage(String contract, String arm, String list) {
        RAW_COVERAGE.edit(arm, list);
    }
    /**
     * One raw edit's unmutated outcome, complete and immutable (#234 final pass D43): both verdicts, both trace lists, the
     * JuLC refusal's key, and the traces both refusals share (a mutant refusing with others is killed by its trace). The
     * baseline and the mutation run fill it by the same operation ({@link #rawBase}), so a cache hit carries the trace
     * evidence too.
     */
    record RawBase(boolean julc, boolean aiken, List<String> julcTraces, List<String> aikenTraces, String julcKey, List<String> sameTraces) {
        static RawBase of(EvalResult j, EvalResult a) {
            List<String> jt = List.copyOf(rawTraces(j)), at = List.copyOf(rawTraces(a));
            String last = lastTrace(j);
            return new RawBase(j.isSuccess(), a.isSuccess(), jt, at, last == null ? null : traceClass(last),
                    !j.isSuccess() && !a.isSuccess() && jt.equals(at) ? jt : null);
        }
    }

    /**
     * A raw edit's full identity: the arm, the edit (index and name) and the whole JuLC context it edits (D43: no hash),
     * keyed by its exact byte encoding ({@link DataKey}, #234 r16 C204: stack-safe by construction, equal exactly when the
     * contexts are, whatever their depth or shape).
     */
    record RawKey(String arm, int index, String edit, org.julclang.state.testkit.DataKey context) {}

    private static final Map<RawKey, RawBase> RAW_BASELINE = new ConcurrentHashMap<>();
    /** Keys whose cached outcome was evaluated again from cold in a mutation run, and the outcomes that differed (D43). */
    static final java.util.Set<RawKey> RAW_RECHECKED = ConcurrentHashMap.newKeySet();
    static final List<String> RAW_CACHE_MISMATCHES = java.util.Collections.synchronizedList(new ArrayList<>());

    /**
     * The unmutated outcome of a raw edit, from the cache or evaluated ({@code j}: the JuLC script on its context, {@code a}:
     * the unmutated Aiken script on its own). The first hit of each key in a mutation run evaluates it again from cold and
     * records any difference: a warm cache must give what a cold one gives.
     */
    static RawBase rawBase(RawKey key, java.util.function.Supplier<EvalResult> j, java.util.function.Supplier<EvalResult> a, boolean recheck) {
        boolean[] fresh = {false};
        RawBase base = RAW_BASELINE.computeIfAbsent(key, k -> {
            fresh[0] = true;
            return RawBase.of(j.get(), a.get());
        });
        if (recheck && !fresh[0] && RAW_RECHECKED.add(key)) {
            RawBase cold = RawBase.of(j.get(), a.get());
            if (!cold.equals(base)) RAW_CACHE_MISMATCHES.add(key.arm() + " [" + key.edit() + "]: cached " + base + ", cold " + cold);
        }
        return base;
    }
    private static final Map<String, Leg> ALL_BUT = new ConcurrentHashMap<>();

    static String arm(String contract, String key, PlutusData context) {
        PlutusData r = ((PlutusData.ConstrData) context).fields().get(1);
        // The full tag (#234 r13 C194): a redeemer is opaque data, of any tag; tag() refuses one outside an int.
        return contract + " " + key.replaceAll(" .*", "") + " " + (r instanceof PlutusData.ConstrData c ? "#" + c.constructorTag() : "?");
    }

    /** Whether every quantity of every input's and output's value in {@code context} is non-negative (as the ledger requires). */
    static boolean ledgerQuantities(PlutusData context) {
        return org.julclang.state.testkit.LedgerShape.quantities(context);   // #245 r7: the one place for the ledger's shape
    }

    /**
     * #245 r7: the arms with an off-ledger base (LedgerShape.unmintable); as F56 takes every distinct ledger context, every
     * distinct off-ledger context of an arm is one of its off-ledger bases; #245 r8 C234: every name one excludes is
     * collected for the mint proofs ({@link org.julclang.state.testkit.OffLedgerBases}). Per arm, the bases' count, why
     * (each distinct reason) and their Aiken-only refusals.
     */
    static final java.util.Set<String> OFF_LEDGER_DONE = ConcurrentHashMap.newKeySet();
    static final org.julclang.state.testkit.OffLedgerBases OFF_LEDGER = new org.julclang.state.testkit.OffLedgerBases();
    static final Map<String, Integer> OFF_LEDGER_REFUSALS = new ConcurrentHashMap<>();
    /** #245 r7: each off-ledger base's edits (no rule-8 edits), and its Aiken-only refusals in full (both complete traces). */
    static final Map<String, Integer> OFF_LEDGER_EDITS = new ConcurrentHashMap<>();
    static final java.util.Set<String> OFF_LEDGER_REFUSED = ConcurrentHashMap.newKeySet();
    /**
     * #253 r8 (ADR-0026 r36/r37 rule 8, F61): every evaluated off-ledger context (an edit of either kind of base, a
     * non-injective context's own edits), its Aiken-only refusals and both-refuse trace differences pinned per occurrence
     * ({@code /aiken-offledger-edits.tsv}).
     */
    static final org.julclang.state.testkit.OffLedgerEdits OFF_LEDGER_CONTEXTS = new org.julclang.state.testkit.OffLedgerEdits();
    /** #253 r8: the edits of an off-ledger base that remove its reason, judged as ledger contexts (never coverage), per arm. */
    static final Map<String, Integer> OFF_LEDGER_LEDGER_EDITS = new ConcurrentHashMap<>();
    /** #253 r8 (ADR-0026 r36 F63): the distinct jointly accepted contexts with a negative quantity (no base), counted and pinned. */
    static final java.util.Set<org.julclang.state.testkit.DataKey> NEGATIVE_QUANTITY = ConcurrentHashMap.newKeySet();
    /** #253 r8 (ADR-0026 r37 F67): a non-injective context's own edits, evaluated per build, by outcome (never coverage). */
    static final Map<String, Integer> NON_INJECTIVE_OUTCOMES = new ConcurrentHashMap<>();

    /**
     * #253 r8: why an edit's two contexts (each build's) are off-ledger ({@link org.julclang.state.testkit.LedgerShape#offLedger}),
     * or null; decided on both, and a decision on one build only is a problem.
     */
    static String offLedgerEdit(String contract, String vector, PlutusData jc, PlutusData ac) {
        String offJ = org.julclang.state.testkit.LedgerShape.offLedger(description(contract), jc), offA = org.julclang.state.testkit.LedgerShape.offLedger(description(contract), ac);
        if ((offJ == null) != (offA == null)) RAW_PROBLEMS.add(contract + " " + vector + ": off-ledger in one build only (JuLC: " + offJ + "; Aiken: " + offA + ")");
        return offJ != null ? offJ : offA;
    }

    /**
     * #253 r8 (ADR-0026 r36/r37 rule 8, F61): an off-ledger context judged: the verdicts, and the complete traces where both
     * accept (problems); an Aiken-only refusal or a both-refuse trace difference pinned per occurrence. Returns what was
     * pinned ({@link org.julclang.state.testkit.OffLedgerEdits#REFUSES}, {@link org.julclang.state.testkit.OffLedgerEdits#TRACES}) or null.
     */
    static String offLedgerJudged(String arm, PlutusData base, String vector, String edit, String why, boolean aiken, boolean julc,
                                  List<String> aikenTraces, List<String> julcTraces) {
        OFF_LEDGER_CONTEXTS.evaluated(arm);
        String kind = null;
        if (aiken && !julc) {
            RAW_PROBLEMS.add(vector + ": the Aiken validator ACCEPTS what the JuLC validator refuses, on an off-ledger context (" + why + "; JuLC traces "
                    + julcTraces + ")");
        } else if (aiken) {
            if (!org.julclang.state.testkit.RawI8.same(aikenTraces, julcTraces)) {
                RAW_PROBLEMS.add(vector + ": both accept, with different trace lists, on an off-ledger context (" + why + "; Aiken " + aikenTraces + ", JuLC "
                        + julcTraces + ")");
            }
        } else if (julc) {
            kind = org.julclang.state.testkit.OffLedgerEdits.REFUSES;
            OFF_LEDGER_REFUSED.add(vector + ": Aiken refuses (traces " + aikenTraces + "), JuLC accepts (traces " + julcTraces + ")");
        } else if (!org.julclang.state.testkit.RawI8.same(aikenTraces, julcTraces)) {
            kind = org.julclang.state.testkit.OffLedgerEdits.TRACES;
        }
        if (kind != null) OFF_LEDGER_CONTEXTS.record(arm, base, edit, kind, why, aikenTraces, julcTraces);
        return kind;
    }

    /** #253 r8: this run's off-ledger contexts' pin rows. */
    static List<String> offLedgerEditRows(String leg) {
        return OFF_LEDGER_CONTEXTS.rows(leg, TRACES ? "traced" : "default");
    }

    /** #253 r8: the off-ledger contexts' problems against {@code /aiken-offledger-edits.tsv} (an exact multiset, per build). */
    static List<String> offLedgerEditProblems(String leg) {
        try (var in = AikenLegs.class.getResourceAsStream("/aiken-offledger-edits.tsv")) {
            if (in == null) return List.of("off-ledger context pins: no /aiken-offledger-edits.tsv on the class path");
            return org.julclang.state.testkit.OffLedgerEdits.problems(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), leg,
                    TRACES ? "traced" : "default", offLedgerEditRows(leg));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** #253 r8: the negative-quantity count's problem against {@code /aiken-negative-quantities.tsv} (null: as pinned). */
    static String negativeQuantityProblem(String leg) {
        try (var in = AikenLegs.class.getResourceAsStream("/aiken-negative-quantities.tsv")) {
            if (in == null) return "negative-quantity pins: no /aiken-negative-quantities.tsv on the class path";
            return org.julclang.state.testkit.CountPins.problem(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), leg,
                    TRACES ? "traced" : "default", "negative-quantity contexts", NEGATIVE_QUANTITY.size());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
    /** #245 r7: each MINT arm's first ledger-shaped base, for {@link org.julclang.state.testkit.MintProof}. */
    static final Map<String, org.julclang.state.testkit.MintProof.Probe> MINT_PROBES = new ConcurrentHashMap<>();

    /** #245 r7: the leg's proof that every name an off-ledger base excludes is unmintable (MintProof). */
    static List<String> mintProofs(String leg, java.util.function.Consumer<String> print) {
        String build = TRACES ? "traced" : "default";
        var proved = new java.util.TreeSet<String>();
        var problems = new ArrayList<>(org.julclang.state.testkit.MintProof.problems(leg, build, OFF_LEDGER.names(), MINT_PROBES, AikenLegs::description,
                print, proved));
        print.accept("MINT PROOFS " + leg + " " + build + ": " + proved.size() + " proofs");
        proved.forEach(r -> print.accept("MINT PROOF PIN\t" + r));
        try (var in = AikenLegs.class.getResourceAsStream("/aiken-offledger.tsv")) {
            if (in == null) return List.of("mint proofs: no /aiken-offledger.tsv on the class path");
            problems.addAll(org.julclang.state.testkit.MintProof.pinProblems(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8),
                    leg, build, proved));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return problems;
    }

    /** #245 r7, r8 C234: this run's off-ledger bases as pin rows ({@link org.julclang.state.testkit.OffLedgerBases#rows}). */
    static List<String> offLedgerRows(String leg) {
        return OFF_LEDGER.rows(leg, TRACES ? "traced" : "default", OFF_LEDGER_REFUSALS, RAW_DONE::contains);
    }

    /** #253 r7 C338 (b'): this run's non-injective contexts as pin rows ({@link org.julclang.state.testkit.NonInjectiveBases#rows}). */
    static List<String> nonInjectiveRows(String leg) {
        return RAW_NON_INJECTIVE.rows(leg, TRACES ? "traced" : "default");
    }

    /** #253 r7 C338 (b'): the problems of this run's non-injective contexts against {@code /aiken-raw-non-injective.tsv} (exact, per build). */
    static List<String> nonInjectiveProblems(String leg) {
        try (var in = AikenLegs.class.getResourceAsStream("/aiken-raw-non-injective.tsv")) {
            if (in == null) return List.of("non-injective pins: no /aiken-raw-non-injective.tsv on the class path");
            return org.julclang.state.testkit.NonInjectiveBases.problems(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), leg,
                    TRACES ? "traced" : "default", nonInjectiveRows(leg));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** #245 r7: the problems of this run's off-ledger bases against {@code /aiken-offledger.tsv}'s pins for {@code leg} and this build. */
    static List<String> offLedgerProblems(String leg) {
        try (var in = AikenLegs.class.getResourceAsStream("/aiken-offledger.tsv")) {
            if (in == null) return List.of("off-ledger pins: no /aiken-offledger.tsv on the class path");
            return org.julclang.state.testkit.OffLedgerBases.problems(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8), leg,
                    TRACES ? "traced" : "default", offLedgerRows(leg));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * D12's refuse-more classes an edit can reach, established on the evaluated arm (#245 r4 C118): the own input's datum
     * (class 2), or the datum of the reference input a read state of the arm resolves to (class 1/2, its entry key
     * {@code #read:<word>.<n>}). Any other datum is no position.
     * <p>#245 r7 C231: only an edit inside the inline state payload ({@link org.julclang.state.testkit.RawArm#onlyInlinePayload};
     * never the {@code OutputDatum} wrapper), at the input's identity: the spent input as both validators resolve it, at a
     * script holding the own state's token ({@link org.julclang.state.testkit.RawArm#ownStateAt}), or the read's reference
     * input at a script holding its instance token ({@link org.julclang.state.testkit.RawArm#readAt}).
     */
    static org.julclang.state.testkit.RawI8.Position refuseMoreClass(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm) {
        return refuseMoreClass(v, context, arm, org.julclang.state.testkit.LedgerShape.Mintable.NONE);
    }

    /** The same on a contract of {@code kinds} ({@link #kinds}; #245 r8 C237: a 0x4B name is reserved only in a keyed one). */
    static org.julclang.state.testkit.RawI8.Position refuseMoreClass(RawContexts.Variant v, PlutusData context, org.julclang.state.testkit.RawArm arm,
                                                                     org.julclang.state.testkit.LedgerShape.Mintable kinds) {
        if (arm == null || arm.word() == null) return null;
        var m = java.util.regex.Pattern.compile("^(inputs|reference inputs) (\\d+): resolved datum field replaced by .*$").matcher(v.name());
        if (!m.matches()) return null;
        int at = Integer.parseInt(m.group(2));
        boolean reference = m.group(1).equals("reference inputs");
        if (!org.julclang.state.testkit.RawArm.onlyInlinePayload(context, v.edit().apply(context, k -> k), reference ? 1 : 0, at)) return null;
        if (reference) {
            int n = org.julclang.state.testkit.RawArm.readAt(context, at, arm);
            if (n == 0) return null;
            return new org.julclang.state.testkit.RawI8.Position("1/2", "D12 class 1/2: a read state decoded at entry", arm.word(),
                    "#read:" + arm.word() + "." + n, n);
        }
        return org.julclang.state.testkit.RawArm.ownStateAt(context, at, kinds, arm) != null
                ? new org.julclang.state.testkit.RawI8.Position("2", "D12 class 2: the own state's typed decode", arm.word(), null, 0) : null;
    }

    /** What {@code contract}'s policy mints, by its description ({@link org.julclang.state.testkit.LedgerShape.Mintable#of}; #245 r8 C237). */
    static org.julclang.state.testkit.LedgerShape.Mintable kinds(String contract) {
        var k = org.julclang.state.testkit.LedgerShape.Mintable.of(description(contract));
        return k == null ? org.julclang.state.testkit.LedgerShape.Mintable.NONE : k;
    }

    /**
     * The edits of the arm of {@code julcContext} (the JuLC leg's context); {@code aikenContext}, the same transaction for
     * the Aiken script {@code aiken} ({@code aikenPolicy}). Baseline: tallied and gated; a mutation run ({@code sink}):
     * a difference on an edit the unmutated scripts agree on is a run that disagrees.
     */
    /** #245 r4 (fail closed): the baseline's raw edits whose edited context still names the other build's script. */
    static final List<String> RAW_UNTRANSLATED = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    /** #253 ADR r34 F54: the vacuous edits (neither changes its own base; never evaluated or counted), per contract and family. */
    static final Map<String, int[]> RAW_VACUOUS = new java.util.concurrent.ConcurrentSkipListMap<>();

    /** #253 ADR r34 F56 (a measurement): per arm, the distinct jointly accepted ledger contexts, and rule 8's time on its base (ns). */
    static final Map<String, java.util.Set<org.julclang.state.testkit.DataKey>> BASES = new ConcurrentHashMap<>();
    static final Map<String, Long> RAW_NANOS = new ConcurrentHashMap<>();

    static String basesSummary() {
        long n = 0, distinct = 0, max = 0, nanos = 0, every = 0;
        var hist = new java.util.TreeMap<Long, Integer>();
        for (var e : BASES.entrySet()) {
            long c = e.getValue().size();
            n++;
            distinct += c;
            max = Math.max(max, c);
            hist.merge(c, 1, Integer::sum);
            Long t = RAW_NANOS.get(e.getKey());
            if (t != null) {
                nanos += t;
                every += t * c;
            }
        }
        long paired = 0;
        for (int[] t : RAW_TALLY.values()) paired += t[0];
        int vacuous = 0;
        for (int[] x : RAW_VACUOUS.values()) vacuous += x[0];
        return "rule 8 bases (F56): " + distinct + " distinct jointly accepted ledger contexts of " + n + " arms (at most " + max
                + " on an arm; arms by count " + hist + "); " + RAW_BASES.size() + " taken as bases (every one: RawBases.EVERY_BASE);"
                + " the mutation runs keep " + org.julclang.state.testkit.RawBases.MUTATION_BASES_PER_ARM + " per arm (" + n + "); rule 8 took "
                + nanos / 1_000_000 + " ms\n[aiken parity] RULE 8 dsl-aiken: " + RAW_BASES.size() + " bases (" + distinct + " distinct jointly"
                + " accepted contexts, " + n + " arms; the mutation runs " + org.julclang.state.testkit.RawBases.MUTATION_BASES_PER_ARM + " per arm), "
                + RAW_CLASSIFIED.get() + " edits: " + paired + " paired, " + vacuous + " vacuous, 0 unpaired (none here: one would be untranslated), "
                + RAW_UNTRANSLATED.size() + " untranslated; refuse-more " + RAW_REFUSE_MORE.size() + " by class "
                + org.julclang.state.testkit.RawBases.byClass(RAW_REFUSE_MORE);
    }

    /**
     * #245 r4 (fail closed): why {@code context} is untranslated (a byte string equal to {@code other}, the other build's
     * script hash and policy, remains in it), or null. Iterative.
     */
    static String leak(PlutusData context, byte[] other, String what) {
        var stack = new java.util.ArrayDeque<PlutusData>();
        stack.push(context);
        while (!stack.isEmpty()) {
            PlutusData d = stack.pop();
            switch (d) {
                case PlutusData.BytesData b -> {
                    if (java.util.Arrays.equals(b.value(), other)) {
                        return "untranslated: " + what + " still names the other build's script " + java.util.HexFormat.of().formatHex(other);
                    }
                }
                case PlutusData.ConstrData c -> c.fields().forEach(stack::push);
                case PlutusData.ListData l -> l.items().forEach(stack::push);
                case PlutusData.MapData m -> m.entries().forEach(e -> {
                    stack.push(e.key());
                    stack.push(e.value());
                });
                default -> { }
            }
        }
        return null;
    }

    /** {@link #leak} for a confirmation's context: a leak breaks the run. */
    static PlutusData noLeak(PlutusData context, byte[] other) {
        String l = leak(context, other, "a confirmation's edited context");
        if (l != null) throw new IllegalStateException(l);
        return context;
    }

    static final java.util.Set<org.julclang.state.testkit.DataKey> NON_INJECTIVE_DONE = ConcurrentHashMap.newKeySet();

    /**
     * #253 r8 (ADR-0026 r37 F67, the coordinator's item B4): a non-injective context (no rule-8 base: no translation pairs
     * its edits), its edits made by each build on its own context (the same family, by index and name, the own hash's short
     * key masked) and judged under the full verdict rule: JuLC refusing and Aiken accepting stops the milestone (a problem);
     * JuLC accepting and Aiken refusing only at an exact D12 position of each build's own context, at its entry; both
     * refusing with equal complete traces or a crossed case D12 lists, on each build's own context; both accepting with equal
     * complete traces. Anything else is a problem. An off-ledger edit is judged as one ({@link #offLedgerJudged}). Counted by
     * outcome ({@link #NON_INJECTIVE_OUTCOMES}), never coverage.
     */
    static void nonInjectiveRaw(String contract, String arm, Leg julc, PlutusData julcContext, Program aiken, byte[] aikenPolicy,
                                PlutusData aikenContext, Object params) {
        var jv = RawContexts.variants(julcContext);
        var av = RawContexts.variants(aikenContext);
        String jk = org.julclang.state.testkit.RawContexts.shortKeyOf(julc.policy()), ak = org.julclang.state.testkit.RawContexts.shortKeyOf(aikenPolicy);
        if (jv.size() != av.size()) {
            RAW_PROBLEMS.add(contract + " raw " + arm + ": a non-injective context's edits differ in number by build (JuLC " + jv.size() + ", Aiken " + av.size() + ")");
            return;
        }
        var julcArm = rawArm(contract, params, julcContext);
        var aikenArm = rawArm(contract, params, aikenContext);
        var kinds = kinds(contract);
        for (int i = 0; i < jv.size(); i++) {
            var vj = jv.get(i);
            var va = av.get(i);
            String name = vj.list() + ": " + vj.name().replace(jk, "<own>");
            if (!name.equals(va.list() + ": " + va.name().replace(ak, "<own>"))) {
                RAW_PROBLEMS.add(contract + " raw " + arm + ": a non-injective context's edit " + i + " is another family by build (JuLC " + vj.name()
                        + ", Aiken " + va.name() + ")");
                continue;
            }
            String vector = "raw " + arm + " [non-injective: " + name + "]";
            PlutusData jc = vj.edit().apply(julcContext, k -> k), ac = va.edit().apply(aikenContext, k -> k);
            EvalResult j = ValidatorTest.evaluate(julc.program(), jc), a = ValidatorTest.evaluate(aiken, ac);
            String off = offLedgerEdit(contract, vector, jc, ac);
            String outcome;
            if (off != null) {
                String kind = offLedgerJudged(arm, julcContext, vector, "non-injective " + name, off, a.isSuccess(), j.isSuccess(), a.traces(), j.traces());
                // #253 r8 (the coordinator's condition 1): broken down by verdicts and traces; a refusal by Aiken alone or a
                // trace difference is pinned per occurrence (offLedgerJudged), an acceptance by Aiken alone is a problem (I2).
                boolean sameTraces = org.julclang.state.testkit.RawI8.same(a.traces(), j.traces());
                String verdicts = a.isSuccess() && j.isSuccess() ? "both accept" + (sameTraces ? ", equal traces" : ", different traces")
                        : !a.isSuccess() && !j.isSuccess() ? "both refuse" + (sameTraces ? " alike" : ", different traces")
                        : a.isSuccess() ? "Aiken alone accepts (I2)" : "Aiken alone refuses";
                outcome = "off-ledger, " + verdicts + (kind == null ? "" : " (pinned)");
            } else if (a.isSuccess() && !j.isSuccess()) {
                RAW_PROBLEMS.add(contract + " " + vector + ": the Aiken validator ACCEPTS what the JuLC validator refuses (I2; JuLC traces " + j.traces() + ")");
                outcome = "Aiken accepts, JuLC refuses";
            } else if (a.isSuccess()) {
                if (!org.julclang.state.testkit.RawI8.same(a.traces(), j.traces())) {
                    RAW_PROBLEMS.add(contract + " " + vector + ": both accept, with different trace lists (Aiken " + a.traces() + ", JuLC " + j.traces() + ")");
                }
                outcome = "both accept";
            } else if (j.isSuccess()) {
                var pj = org.julclang.state.testkit.RawI8.refuseMore(refuseMoreClass(vj, julcContext, julcArm, kinds), a.traces());
                var pa = org.julclang.state.testkit.RawI8.refuseMore(refuseMoreClass(va, aikenContext, aikenArm, kinds), a.traces());
                if (pj == null || pa == null) {
                    RAW_PROBLEMS.add(contract + " " + vector + ": the Aiken validator refuses what the JuLC validator accepts, at no D12 position of each build's"
                            + " own context (JuLC's: " + pj + "; Aiken's: " + pa + "; Aiken traces " + a.traces() + ")");
                }
                outcome = "JuLC accepts, Aiken refuses" + (pj != null && pa != null ? " (" + pj.description() + ")" : "");
            } else if (org.julclang.state.testkit.RawI8.same(a.traces(), j.traces())) {
                outcome = "both refuse alike";
            } else {
                String xj = i8Exception(vj, julcContext, julcArm, kinds, rawInventory(contract, julc.program(), julcContext), a.traces(), j.traces());
                String xa = i8Exception(va, aikenContext, aikenArm, kinds, rawInventory(contract, julc.program(), julcContext), a.traces(), j.traces());
                if (xj == null || xa == null) {
                    RAW_PROBLEMS.add(contract + " " + vector + ": both refuse, naming different checks (I8), at no crossed case of each build's own context: Aiken "
                            + a.traces() + ", JuLC " + j.traces());
                }
                outcome = "both refuse, a crossed case";
            }
            NON_INJECTIVE_OUTCOMES.merge(arm + " | " + outcome, 1, Integer::sum);
        }
    }

    private static void raw(String contract, String arm, String call, Leg julc, PlutusData julcContext, Program aiken, byte[] aikenPolicy,
                            PlutusData aikenContext, ContractSpec<?> spec, Object params, Sink sink, Mutant mutant, String offLedger) {
        if (sink == null && offLedger == null && ((PlutusData.ConstrData) julcContext).fields().get(2) instanceof PlutusData.ConstrData si0
                && si0.constructorTag().signum() == 0) {
            MINT_PROBES.putIfAbsent(arm, new org.julclang.state.testkit.MintProof.Probe(julc.program(), aiken, julcContext, aikenContext, julc.policy(), aikenPolicy));
        }
        var variants = RawContexts.variants(julcContext);
        var rename = RawContexts.renaming(julc.policy(), aikenPolicy);
        Leg unmutated = sink == null ? null : leg(spec, params);
        var contextKey = org.julclang.state.testkit.DataKey.of(julcContext);   // once: the context every edit of the arm edits
        boolean julcHoldsAiken = leak(julcContext, aikenPolicy, "") != null;
        if (leak(aikenContext, julc.policy(), "") != null) {
            // The base itself carries the JuLC policy into the Aiken leg: every edit of this arm is untranslated.
            String l = contract + " raw " + arm + ": untranslated: the base Aiken context names the JuLC script";
            if (sink != null) sink.translationErrors().add(l);
            else RAW_UNTRANSLATED.add(l);
            return;
        }
        var renaming = org.julclang.state.testkit.RawTranslation.learn(julcContext, aikenContext, julc.policy(), aikenPolicy);
        // #253 r6 V642: the M1 contracts' translation renames the script's hash only (no governor, no approval target): any
        // other learned value is a rule-8 problem until it is reviewed and pinned.
        if (renaming.pairs().size() != 1 && sink == null) {
            RAW_PROBLEMS.add(contract + " raw " + arm + ": the translation learned " + (renaming.pairs().size() - 1) + " renamed value(s) besides the hash (V642)");
        }
        String baseStructural = org.julclang.state.testkit.RawTranslation.checkBase(julcContext, aikenContext, renaming);
        for (int i = 0; i < variants.size(); i++) {
            var v = variants.get(i);
            PlutusData jc = v.edit().apply(julcContext, k -> k), ac = v.edit().apply(aikenContext, rename);
            RawKey key = new RawKey(arm, i, v.list() + ": " + v.name(), contextKey);
            String vector = "raw " + arm + " [" + v.list() + ": " + v.name() + "]";
            // #245 r4 (the m3b finding; fail closed): an edit must not carry one build's script hash into the other's context
            // (a constant captured from the context the variants came from): untranslated, never a verdict. The variants come
            // from the JuLC context, so the JuLC policy must not reach the Aiken context. The Aiken policy may stand in the
            // JuLC context as user data (M1 renames no payload: M1VectorsAikenTest's argument equal to the own policy, the same
            // bytes in both contexts); where the base JuLC context holds none, an edit may not bring it in either.
            String leak = leak(ac, julc.policy(), "the edited Aiken context");
            if (leak == null && !julcHoldsAiken) leak = leak(jc, aikenPolicy, "the edited JuLC context");
            // #253 r5 (the coordinator's structural gate): the edited pair is a translation of each other, byte for byte.
            // An order-dependent pair (RawTranslation.classify) has no unpaired set here (the M1/M2 and M3 legs hold it):
            // it is untranslated, which breaks the run, until one arises and is ruled on.
            if (leak == null) {
                var verdict = org.julclang.state.testkit.RawTranslation.classify(julcContext, baseStructural, jc, ac, renaming, julc.policy(), v.edit());
                if (sink == null) RAW_CLASSIFIED.incrementAndGet();
                if (verdict.kind() == org.julclang.state.testkit.RawTranslation.Kind.VACUOUS) {
                    // #253 ADR r34 F54: neither edit changes its own base: no edit (never evaluated, never coverage).
                    if (sink == null) {
                        int[] vn = RAW_VACUOUS.computeIfAbsent(contract + "\t" + v.list() + ": " + v.name(), k -> new int[1]);
                        synchronized (vn) {
                            vn[0]++;
                        }
                    }
                    continue;
                }
                if (verdict.kind() != org.julclang.state.testkit.RawTranslation.Kind.PAIRED) leak = verdict.kind() + ": " + verdict.why();
            }
            if (leak != null) {
                if (sink != null) sink.translationErrors().add(contract + " " + vector + ": " + leak);
                else RAW_UNTRANSLATED.add(contract + " " + vector + ": " + leak);
                continue;
            }
            if (sink != null) {
                // The unmutated Aiken script on the same edit: the leg the baseline evaluated (same script, same policy).
                PlutusData uc;
                try {
                    PlutusData ub = ScriptContexts.retargetWithRuntime(julcContext, julc.policy(), unmutated.policy());
                    uc = v.edit().apply(ub, RawContexts.renaming(julc.policy(), unmutated.policy()));
                    String l = leak(uc, julc.policy(), "the edited unmutated context");
                    // #253 r5: the unmutated pair too is a translation of the JuLC edit, byte for byte.
                    if (l == null) l = org.julclang.state.testkit.RawTranslation.check(julcContext, ub, jc, uc, julc.policy(), unmutated.policy());
                    if (l != null) throw new IllegalArgumentException(l);
                } catch (IllegalArgumentException untranslatable) {
                    // #234 r11 C186: a translation failure breaks the mutant's run; it is never a kill.
                    sink.translationErrors().add(contract + " " + vector + ": " + untranslatable.getMessage());
                    continue;
                }
                RawBase base = rawBase(key, () -> ValidatorTest.evaluate(julc.program(), jc), () -> ValidatorTest.evaluate(unmutated.program(), uc), true);
                if (base.julc() != base.aiken()) continue;
                EvalResult ar = ValidatorTest.evaluate(aiken, ac);
                boolean a = ar.isSuccess();
                if (!a && !base.julc()) {   // a same-key vector, in both builds (D7: the keys kept)
                    String at = lastTrace(ar);
                    if (at != null && traceClass(at).equals(base.julcKey())) sink.sameKeys().add(base.julcKey());
                }
                sink.runs().add(new Run(contract, vector, call, a, base.julc(), null, null, 0, 0, 0, 0, null, null, -1, -1));
                // I8 on an edit (#230 review round 5, D15): where both unmutated validators refuse with the same traces, a
                // mutant refusing with other traces is killed by its trace.
                List<String> same = base.sameTraces();
                if (!a && same != null && !rawTraces(ar).equals(same)) {
                    sink.traces().add(contract + " " + vector + ": both refuse, the traces differ (Aiken: " + rawTraces(ar) + "; JuLC: " + same + ")");
                }
                if (a != base.julc()) {
                    sink.verdicts().add(vector + ": Aiken " + (a ? "accepts" : "refuses") + ", JuLC " + (base.julc() ? "accepts" : "refuses"));
                    if (a && !mutant.allBut().isEmpty()) {
                        confirm(mutant, spec, params, p -> noLeak(v.edit().apply(ScriptContexts.retargetWithRuntime(julcContext, julc.policy(), p),
                                RawContexts.renaming(julc.policy(), p)), julc.policy()), vector);
                    }
                }
                continue;
            }
            RawBase b = rawBase(key, () -> ValidatorTest.evaluate(julc.program(), jc), () -> ValidatorTest.evaluate(aiken, ac), false);
            // #253 r8 (ADR-0026 r36/r37 rule 8, F61): off-ledger is decided on every evaluated context, in both builds; an edit
            // that removes its base's reason is judged as a ledger context, one that brings a reason is an off-ledger context.
            String offEdit = offLedgerEdit(contract, vector, jc, ac);
            if (offEdit != null) {
                if (offLedger != null) OFF_LEDGER_EDITS.merge(arm, 1, Integer::sum);
                String kind = offLedgerJudged(arm, julcContext, vector, v.list() + ": " + v.name(), offEdit, b.aiken(), b.julc(), b.aikenTraces(), b.julcTraces());
                if (offLedger != null && org.julclang.state.testkit.OffLedgerEdits.REFUSES.equals(kind)) OFF_LEDGER_REFUSALS.merge(arm, 1, Integer::sum);
                continue;
            }
            if (offLedger != null) {
                OFF_LEDGER_LEDGER_EDITS.merge(arm, 1, Integer::sum);   // #253 r8: judged as a ledger context below, never coverage
            } else {
            int[] t = RAW_TALLY.computeIfAbsent(contract + "\t" + v.list(), k -> new int[4]);
            synchronized (t) {
                t[0]++;
                if (b.julc() == b.aiken()) t[1]++;
                else t[b.aiken() ? 2 : 3]++;
            }
            rawCoverage(contract, arm, v.list());
            }
            if (b.aiken() && b.julc() && !org.julclang.state.testkit.RawI8.same(b.aikenTraces(), b.julcTraces())) {
                // #253 r6 C217: both accept with the same complete trace lists (as the leg's own evaluations compare them).
                RAW_PROBLEMS.add(vector + ": both accept, with different trace lists (Aiken " + b.aikenTraces() + ", JuLC " + b.julcTraces() + ")");
            } else if (b.aiken() && !b.julc()) {
                RAW_PROBLEMS.add(vector + ": the Aiken validator ACCEPTS what the JuLC validator refuses (JuLC traces " + b.julcTraces() + ")");
            } else if (!b.aiken() && b.julc()) {
                // #262 r3 V1010 (C324): a D12 position and an untraced Aiken refusal at its entry (the shared decision).
                var c = org.julclang.state.testkit.RawI8.refuseMore(refuseMoreClass(v, julcContext, rawArm(contract, params, julcContext), kinds(contract)), b.aikenTraces());
                if (c == null) RAW_PROBLEMS.add(vector + ": the Aiken validator refuses what the JuLC validator accepts (Aiken traces " + b.aikenTraces() + ")");
                else RAW_REFUSE_MORE.add(vector + " (" + c + ")");
            } else if (!b.aiken()) {
                // I8 on ill-typed data (#245 C86): where both refuse, the refusals name the same check (in both builds: the
                // keys are kept, D7), or the difference is one D12 lists.
                // #245 r3 C108: the complete ordered lists (the shared comparator), never the last trace alone.
                String ak = refusalKey(b.aikenTraces()), jk = refusalKey(b.julcTraces());
                if (org.julclang.state.testkit.RawI8.same(b.aikenTraces(), b.julcTraces())) {
                    RAW_SAME_REFUSAL.incrementAndGet();
                } else {
                    String x = i8Exception(v, julcContext, rawArm(contract, params, julcContext), kinds(contract), rawInventory(contract, julc.program(), julcContext),
                            b.aikenTraces(), b.julcTraces());
                    if (x == null) RAW_PROBLEMS.add(vector + ": both refuse, naming different checks (I8): Aiken " + b.aikenTraces() + ", JuLC "
                            + b.julcTraces());
                    else RAW_I8_EXCEPTIONS.add(vector + " (" + x + "; Aiken " + ak + ", JuLC " + jk + ")");
                }
            }
        }
    }

    /** Rule 3: each unconfirmed member's "all but" script on a context the group accepts and the JuLC validator refuses. */
    private static void confirm(Mutant mutant, ContractSpec<?> spec, Object params, java.util.function.Function<byte[], PlutusData> context,
                                String vector) {
        for (var e : mutant.allBut().entrySet()) {
            if (mutant.sink().confirmed().containsKey(e.getKey())) continue;
            // #260 V801 (#245 C102): keyed by the exact script source and the params' data, never a hash code (a collision
            // would confirm a member with another member's script).
            Leg l = ALL_BUT.computeIfAbsent(e.getValue() + "\u0000|" + (params == null ? "" : StateHarness.data(params)),
                    k -> leg(withScript(spec, e.getValue()), params));
            PlutusData c;
            try {
                c = context.apply(l.policy());
            } catch (IllegalArgumentException untranslatable) {
                // #234 r11 C186: a context the "all but" script cannot be given is a broken run (recorded in the sink and read
                // by AikenMutationTest.kill), never an exception a scenario's listener could take for the mutant's kill.
                mutant.sink().translationErrors().add(vector + " (all-but " + e.getKey() + "): " + untranslatable.getMessage());
                continue;
            }
            if (!ValidatorTest.evaluate(l.program(), c).isSuccess()) mutant.sink().confirmed().putIfAbsent(e.getKey(), vector);
        }
    }

    static final ThreadLocal<Mutant> MUTANT = new ThreadLocal<>();

    private record Leg(Program program, byte[] policy) {}

    private static final Map<String, Leg> JULC = new ConcurrentHashMap<>();

    public static <S> StateHarness<S> of(ContractSpec<S> spec) {
        return of(spec, null);
    }

    public static <S> StateHarness<S> of(ContractSpec<S> spec, Object params) {
        ContractSpec<S> aikenSpec = spec;
        Mutant mutant = MUTANT.get();
        if (mutant != null && mutant.contract().equals(spec.name())) aikenSpec = withScript(spec, mutant.cborHex());
        Sink sink = mutant == null ? null : mutant.sink();
        StateHarness<S> h = params == null ? StateHarness.of(aikenSpec) : StateHarness.of(aikenSpec, params);
        Leg julc = julcLeg(spec, params);
        Leg aiken = leg(aikenSpec, params);
        byte[] aikenPolicy = h.policy();
        if (Arrays.equals(aikenPolicy, julc.policy())) {
            throw new IllegalStateException(spec.name() + ": the Aiken and the JuLC script have the same hash: the Aiken leg is not the Aiken build");
        }
        if (!Arrays.equals(aikenPolicy, aiken.policy())) throw new IllegalStateException(spec.name() + ": the harness is not the Aiken leg");
        String contract = spec.name();
        h.observer((key, context, result) -> {
            // #234 r15 C196-C198: fail-closed by construction. An observation counts as started first and as completed by the
            // very last statement of its processing; any throwable from the processing leaves it uncompleted, which breaks a
            // mutation run whatever else is or is not recorded. The unmutated run's own verdict or trace difference (C197) is
            // thrown outside the processing boundary: nothing inside it, in a mutation run or not, is exempt.
            if (sink != null) sink.started().incrementAndGet();
            String difference = null;
            try {
              observe:
              {
                FAULT.get().run();   // a regression's injected failure (#234 r13 C194); a no-op otherwise
                // Both legs see the same transaction (#234 review C4, C5): for the JuLC leg only the typed script-hash positions
                // retargeted (never a redeemer or a datum). #234 r12 C187: the context is retargeted as it was observed, never
                // repaired: the harness puts an ordinary transaction's values in ledger order where it builds it
                // (StateHarness.built), and a context a test supplies as data (a malformed vector) stays as it is: retarget
                // validates it whole and refuses what it cannot translate faithfully (a value out of ledger order naming the
                // script among them); one it keeps is evaluated as given by both validators (counted in REORDERED).
                PlutusData aikenContext = context, julcContext;
                boolean ordered;
                try {
                    julcContext = ScriptContexts.retargetWithRuntime(context, aikenPolicy, julc.policy());
                    ordered = ScriptContexts.valuesInLedgerOrder(context);   // #234 r14: the values only, never the payloads
                } catch (IllegalArgumentException | ClassCastException | IndexOutOfBoundsException untranslatable) {
                    // #234 r10, r11 (C185): a context retarget refuses (the script's hash at a position it does not rename, a
                    // malformed position, a value out of ledger order naming it) is not guessed: skipped, never counted, and each
                    // occurrence recorded with its test, call, run and reason (a mutation run's in its own sink).
                    String callName;
                    try {
                        callName = call(spec.validatorClass(), key, context);
                    } catch (RuntimeException e) {
                        callName = key + " (no call: " + e.getMessage() + ")";
                    }
                    var skip = new org.julclang.state.testkit.Untranslated.Skip(contract, testSource(), callName, SEQ.incrementAndGet(),
                            String.valueOf(untranslatable.getMessage()));
                    (sink != null ? sink.untranslated() : CAPTURE.get() != null ? CAPTURE.get() : UNTRANSLATED).add(skip);
                    break observe;
                }
                EvalResult a = result;
                EvalResult j = ValidatorTest.evaluate(julc.program(), julcContext);
                if (!ordered && sink == null) REORDERED.incrementAndGet();
                String expected = EXPECTED.get();
                Run run = new Run(contract, key, call(spec.validatorClass(), key, context), a.isSuccess(), j.isSuccess(), lastTrace(a), lastTrace(j),
                        a.budgetConsumed().cpuSteps(), a.budgetConsumed().memoryUnits(), j.budgetConsumed().cpuSteps(), j.budgetConsumed().memoryUnits(),
                        aikenContext, testSource(), SEQ.incrementAndGet(), StateHarness.observation());
                if (sink == null) RUNS.add(run);
                else sink.runs().add(run);
                // Rule 8's bases are an arm's jointly accepted contexts the ledger could hold: never one whose inputs or outputs carry a
                // negative quantity (#234 V208: a harness-only vector's burn, accepted by the policy while its spend is refused).
                if (RAW && sink == null && j.isSuccess() && a.isSuccess() && !ledgerQuantities(julcContext)) {
                    NEGATIVE_QUANTITY.add(org.julclang.state.testkit.DataKey.of(julcContext));   // #253 r8 F63: no base, counted
                }
                if (RAW && j.isSuccess() && (sink == null ? a.isSuccess() : mutant.contract().equals(contract)) && ledgerQuantities(julcContext)) {
                    String arm = arm(contract, key, julcContext);
                    // F56 (the coordinator's ruling): unmutated, every distinct jointly accepted context of the arm is a base;
                    // a mutation run keeps one per arm (RawBases.MUTATION_BASES_PER_ARM).
                    // #245 r7: a context the ledger could not hold (an own-policy token the policy cannot mint) is no base: each
                    // distinct one is an off-ledger base of the arm, compared on verdicts only.
                    // #245 r8 C236: the ledger shape decides a mutation run's slot too (an off-ledger context has its own,
                    // LedgerShape.mutationSlot: it never takes the ledger base's place, in either order). C234: every name an
                    // off-ledger context excludes is collected for the proofs.
                    String off = org.julclang.state.testkit.LedgerShape.offLedger(description(contract), julcContext);
                    // #253 r7 C338 (b', the coordinator's ruling): a context on which the renaming is not one to one over the
                    // base pair's byte strings (its own data holds the value the renaming targets) is no rule-8 base, decided by
                    // the predicate on the pair before any edit: no edits, never evaluated, no coverage, and it takes no
                    // mutation run's slot (the arm's next base does). Pinned per build (RAW_NON_INJECTIVE); a mutation run
                    // counts it (never a broken run).
                    boolean nonInjective = sink == null ? RAW_NON_INJECTIVE.excluded(arm, julcContext, aikenContext, julc.policy(), aikenPolicy)
                            : org.julclang.state.testkit.RawTranslation.nonInjectiveBase(julcContext, aikenContext, julc.policy(), aikenPolicy) != null;
                    if (nonInjective && sink != null) sink.nonInjective().incrementAndGet();
                    // #253 r8 (ADR-0026 r37 F67): unmutated, each build evaluates its own edits of a non-injective context, on its
                    // own context, under the full verdict rule; counted, never coverage.
                    if (nonInjective && sink == null && NON_INJECTIVE_DONE.add(org.julclang.state.testkit.DataKey.of(julcContext))) {
                        nonInjectiveRaw(contract, arm, julc, julcContext, aiken.program(), aikenPolicy, aikenContext, params);
                    }
                    if (sink == null && off == null && !nonInjective) BASES.computeIfAbsent(arm, k -> ConcurrentHashMap.newKeySet()).add(org.julclang.state.testkit.DataKey.of(julcContext));
                    boolean take = !nonInjective && (sink != null ? sink.rawDone().add(org.julclang.state.testkit.LedgerShape.mutationSlot(arm, off))
                            : off == null ? RAW_BASES.take(arm, julcContext)
                            : OFF_LEDGER.take(contract, arm, julcContext, off, org.julclang.state.testkit.LedgerShape.unmintableNames(description(contract), julcContext)));
                    if (take) {
                        if (sink == null) (off == null ? RAW_DONE : OFF_LEDGER_DONE).add(arm);
                        Runnable r = () -> raw(contract, arm, run.call(), julc, julcContext, aiken.program(), aikenPolicy, aikenContext, spec, params, sink,
                                mutant, off);
                        if (sink == null) {
                            long t0 = System.nanoTime();
                            r.run();
                            if (off == null) RAW_NANOS.merge(arm, System.nanoTime() - t0, Long::sum);
                        } else {
                            sink.rawPending().add(r);
                        }
                    }
                }
                if (sink != null && !run.agree() && run.aiken() && !mutant.allBut().isEmpty() && mutant.contract().equals(contract)) {
                    confirm(mutant, spec, params, p -> ScriptContexts.retargetWithRuntime(aikenContext, aikenPolicy, p), contract + " " + key);
                }
                if (sink != null && !run.aiken() && !run.julc() && run.aikenTrace() != null && run.julcTrace() != null
                        && traceClass(run.aikenTrace()).equals(traceClass(run.julcTrace()))) {
                    sink.sameKeys().add(traceClass(run.aikenTrace()));
                }
                // #234 review C23: the ordering problem and the verdict problem are recorded independently (a kill must not
                // hide an ordering failure of the same run); the trace comparison applies when the verdicts agree.
                // #234 r12 C187: no context is re-evaluated in another order, so no ordering problem arises here (kept null).
                String order = null, verdict = null, problem = null, traceDiff = null;
                if (!run.agree()) {
                    verdict = contract + " " + key + ": the Aiken validator " + (run.aiken() ? "ACCEPTS" : "refuses") + " what the JuLC validator "
                            + (run.julc() ? "accepts" : "refuses") + " (Aiken: " + describe(a) + "; JuLC: " + describe(j) + ")";
                } else if (!rawTraces(a).equals(rawTraces(j))) {
                    // I8 in both builds (#230 review round 4, D7: compact everywhere), on every evaluation, an acceptance
                    // included (round 5, D13): the two validators leave the same list of traces, compared as they are
                    // (traceClass only resolves a key).
                    problem = contract + " " + key + ": " + (!run.aiken() && (run.aikenTrace() == null) != (run.julcTrace() == null)
                            ? "a one-sided refusal trace" : "the traces differ") + " (Aiken: " + rawTraces(a) + ", " + describe(a) + "; JuLC: "
                            + rawTraces(j) + ", " + describe(j) + ")";
                    traceDiff = problem;
                } else if (!run.aiken()) {
                    // The same traces: every refusal names its key the way the JVM refused, when the test states it. Both
                    // untraced is a refusal no key names on either side (a failing expect or builtin, as in JuLC).
                    if (run.aikenTrace() == null) {
                        if (expected != null && !expected.equals(NO_KEY)) {
                            problem = contract + " " + key + ": both refuse untraced, but the JVM refused with \"" + expected + "\"";
                        }
                    } else if (NO_KEY.equals(expected)) {
                        problem = contract + " " + key + ": a builtin failure on the JVM, but both legs trace \"" + traceClass(run.aikenTrace()) + "\"";
                    } else if (expected != null && !traceClass(run.aikenTrace()).equals(expected)) {
                        problem = contract + " " + key + ": both refuse with \"" + traceClass(run.aikenTrace()) + "\", but the JVM refused with \""
                                + expected + "\"";
                    } else {
                        problem = site(contract, run.call(), traceClass(run.aikenTrace()), expected != null);
                    }
                }
                if (expected != null && !run.aiken()) EXPECTED_CHECKED.incrementAndGet();
                // #234 review C11: a kill is a disagreement of the two legs on the same context (r12: as observed); a test's
                // context that is out of order and evaluates otherwise as built is a broken run, never a kill.
                if (sink != null) {   // a mutation run: recorded in its own sink, never thrown
                    if (order != null) sink.orders().add(order);
                    if (verdict != null) sink.verdicts().add(verdict);
                    if (traceDiff != null && order == null) sink.traces().add(traceDiff);
                    for (String x : new String[]{order, verdict, problem}) if (x != null) sink.all().add(x);
                    break observe;
                }
                if (order != null) {
                    MISMATCHES.add(order);
                    ORDER_MISMATCHES.add(order);
                }
                if (verdict != null) {
                    MISMATCHES.add(verdict);
                    VERDICT_MISMATCHES.add(verdict);
                }
                if (problem != null) MISMATCHES.add(problem);
                difference = order != null ? order : verdict != null ? verdict : problem;
              }
                if (sink != null) sink.completed().incrementAndGet();   // the very last statement: all processing succeeded
            } catch (Throwable e) {
                // #234 r13 C194, r14, r15: any throwable while the observer processes an evaluation (retargeting, naming the
                // call, comparing, confirming, recording), an Error included, is never left to the scenario, where a mutation
                // run would count it as explained after a verdict difference of the same test. The observation stays
                // uncompleted (a mutation run is broken, never a kill); its description is recorded best-effort; a
                // VirtualMachineError other than a stack overflow is rethrown, the original; an unmutated run fails its test.
                failed(sink != null ? sink.observerErrors() : OBSERVER_ERRORS, e, () -> contract + " " + key + " in " + testSource());
                if (sink == null) throw new AssertionError("ADR-0026: the Aiken leg's observer failed (see OBSERVER_ERRORS)", e);
                return;
            }
            if (difference != null) throw new VerdictFailure("ADR-0026 verdict equality: " + difference);
        });
        return h;
    }

    /**
     * Whether both validators are traced (-Pjoust.traces): their refusals then also name the failing check. Refusals are
     * compared by trace class in both builds (I8; #230 review round 4, D7).
     */
    static final boolean TRACES = Boolean.getBoolean("joust.aiken.traces");
    /** Contexts observed out of ledger order (a test's own data: the harness orders what it builds), evaluated as given. */
    static final java.util.concurrent.atomic.AtomicInteger REORDERED = new java.util.concurrent.atomic.AtomicInteger();
    /**
     * The contexts {@link ScriptContexts} refuses to translate (#234 r10): skipped, never counted, every occurrence recorded
     * (#234 r11 C185), and gated by AikenParityTest's summary against {@link #EXPECTED_UNTRANSLATED} (C180). A mutation
     * run's are in its own sink ({@link Sink#untranslated}).
     */
    static final org.julclang.state.testkit.Untranslated UNTRANSLATED = new org.julclang.state.testkit.Untranslated();
    /** The untranslated contexts expected ({@link org.julclang.state.testkit.Untranslated.Skip#stable}): none at M1. */
    static final List<String> EXPECTED_UNTRANSLATED = List.of();
    /**
     * #234 r12 C191: where this thread's unmutated runs record their skips instead of {@link #UNTRANSLATED} (the mutation
     * baseline, which runs after the parity summary has gated {@link #UNTRANSLATED}, captures and gates its own).
     */
    static final ThreadLocal<org.julclang.state.testkit.Untranslated> CAPTURE = new ThreadLocal<>();
    /**
     * #234 r13 C194: the observer's own failures in unmutated runs (each also fails its test); a mutation run's are in its
     * sink ({@link Sink#observerErrors}). Gated empty by AikenParityTest's summary and by the mutation baseline.
     */
    static final List<String> OBSERVER_ERRORS = java.util.Collections.synchronizedList(new ArrayList<>());
    /** An unmutated run's verdict or trace difference, thrown by the observer to fail the test (never recorded as its failure). */
    static final class VerdictFailure extends AssertionError {
        VerdictFailure(String message) {
            super(message);
        }
    }

    /** A regression's injected observer failure (AikenObserverOrderTest); a no-op otherwise. */
    static final ThreadLocal<Runnable> FAULT = ThreadLocal.withInitial(() -> () -> { });
    /** Contexts a test built out of ledger order whose as-built Aiken verdict differs from the ordered one (C11). */
    public static final List<String> ORDER_MISMATCHES = java.util.Collections.synchronizedList(new ArrayList<>());
    /** The verdict mismatches only (no trace differences): what kills a mutant (#234 review C6). */
    public static final List<String> VERDICT_MISMATCHES = java.util.Collections.synchronizedList(new ArrayList<>());
    /** The require key the JVM refused the call with, for the evaluations of the transaction a test builds for it. */
    static final ThreadLocal<String> EXPECTED = new ThreadLocal<>();
    /** Refusals whose trace was checked against the JVM's require key. */
    static final java.util.concurrent.atomic.AtomicInteger EXPECTED_CHECKED = new java.util.concurrent.atomic.AtomicInteger();

    /** The JVM's refusal was a builtin failure (no key): in traced runs both legs must refuse untraced. */
    static final String NO_KEY = "\u0000no key";
    /** Traced refusals tied to their one .jsc site; the messages that repeat within one method (#234 review C4). */
    static final java.util.concurrent.atomic.AtomicInteger SITES_RESOLVED = new java.util.concurrent.atomic.AtomicInteger();
    public static final java.util.Set<String> SITES_SHARED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Map<String, JsonNode> JSCMAPS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, JsonNode> JULC_JSCMAPS = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * #234 review C4: a traced refusal naming a {@code require} or {@code pay} key is tied to its .jsc site through the
     * message map ({@code <Contract>.jscmap.json}): the key must be a site of the method the redeemer calls (init for
     * the create), so a key that two methods share (Oracle's "price must be positive", lines 11 and 17) resolves to the
     * method's own. A key repeated within one method is listed (it cannot be resolved further). Null, or the problem.
     */
    static String site(String contract, String call, String traceClass, boolean jvmKey) {
        JsonNode messages = JSCMAPS.computeIfAbsent(contract, c -> jscmap(Path.of(prop("joust.aiken.jsc")), c)).get("messages");
        JsonNode julc = JULC_JSCMAPS.computeIfAbsent(contract, c -> jscmap(AikenParityTest.julcJsc(c), c)).get("messages");
        return site(contract, call, traceClass, jvmKey, messages, julc, () -> checkNames(contract, call), true);
    }

    /**
     * {@link #site} over the given message maps, the Aiken build's and the JuLC build's, and the called arm's check names
     * (AikenSitesTest). #234 review r4 (C20): a key must be in both maps, at the same sites of the called method.
     */
    static String site(String contract, String call, String traceClass, boolean jvmKey, JsonNode messages, JsonNode julcMessages,
                       java.util.function.Supplier<java.util.Set<String>> checks, boolean count) {
        JsonNode sites = messages == null ? null : messages.get(traceClass);
        JsonNode julcSites = julcMessages == null ? null : julcMessages.get(traceClass);
        if ((sites == null) != (julcSites == null)) {
            return contract + " " + call + ": the refusal \"" + traceClass + "\" is in the " + (sites == null ? "JuLC" : "Aiken")
                    + " build's " + contract + ".jscmap.json only, not in the " + (sites == null ? "Aiken" : "JuLC") + " build's";
        }
        if (sites != null && !sites.equals(julcSites)) {
            return contract + " " + call + ": the refusal \"" + traceClass + "\" has other sites in the two builds' maps: Aiken " + sites
                    + ", JuLC " + julcSites;
        }
        if (sites == null) {
            // #234 review C20: not in the message map. Only a check of the called arm's validator may be named so (its
            // names read from the traced validator, independently of the map); a key the JVM refused with never is.
            if (!jvmKey && checks.get().contains(traceClass)) return null;
            return contract + " " + call + ": the refusal \"" + traceClass + "\" is neither in " + contract + ".jscmap.json"
                    + (jvmKey ? " (the JVM refused with it)" : " nor a check of the " + call + " arm " + checks.get());
        }
        String method = call.equals("CreateInstance") ? "init" : Character.toLowerCase(call.charAt(0)) + call.substring(1);
        var mine = new ArrayList<JsonNode>();
        for (JsonNode n : sites) if (method.equals(n.path("in").asText())) mine.add(n);
        if (mine.isEmpty()) {
            return contract + " " + call + ": the refusal \"" + traceClass + "\" is no site of " + method + " (its sites: " + sites + ")";
        }
        if (!count) return null;
        if (mine.size() > 1) SITES_SHARED.add(contract + "." + method + ": \"" + traceClass + "\" at " + mine.size() + " sites");
        else SITES_RESOLVED.incrementAndGet();
        return null;
    }

    private static final Map<String, Map<String, java.util.Set<String>>> CHECK_NAMES = new java.util.concurrent.ConcurrentHashMap<>();

    /** The names the traced validator of {@code contract} gives the checks of {@code call}'s arm ({@code debug.check}). */
    static java.util.Set<String> checkNames(String contract, String call) {
        var arms = CHECK_NAMES.computeIfAbsent(contract, c -> {
            var g = org.julclang.state.processor.AikenCheckIds.generate(Path.of(prop("joust.aiken.jsc")), Path.of(prop("joust.aiken.emitted"))).get(c);
            if (g == null) throw new IllegalStateException("AikenCheckIds found no " + c);
            var out = new java.util.HashMap<String, java.util.Set<String>>();
            AikenMutationTest.traceNames(g.traced()).forEach((arm, names) -> out.put(arm.substring(arm.indexOf(':') + 1), java.util.Set.copyOf(names.values())));
            return out;
        });
        return arms.getOrDefault(call, java.util.Set.of());
    }

    private static JsonNode jscmap(Path dir, String contract) {
        try (var s = java.nio.file.Files.walk(dir)) {
            Path p = s.filter(f -> f.getFileName().toString().equals(contract + ".jscmap.json")).findFirst()
                    .orElseThrow(() -> new IllegalStateException("no " + contract + ".jscmap.json"));
            return JSON.readTree(p.toFile());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** Runs {@code r} with {@code key} as the JVM's refusal of the call (checked against both traces in traced runs, I8). */
    static void expecting(String key, Runnable r) {
        String before = EXPECTED.get();
        EXPECTED.set(key);
        try {
            r.run();
        } finally {
            EXPECTED.set(before);
        }
    }

    /**
     * The call a script evaluation is: the redeemer's constructor, named by the validator's {@code Lifecycle} (mint) or
     * {@code Calls} (spend) variant in declaration order ({@code CreateInstance}, {@code Increment}, …).
     */
    static String call(Class<?> validator, String key, PlutusData context) {
        if (!(context instanceof PlutusData.ConstrData sc) || sc.fields().size() < 2 || !(sc.fields().get(1) instanceof PlutusData.ConstrData r)) {
            return key;
        }
        String family = key.equals("MINT") ? "Lifecycle" : key.startsWith("SPEND") ? "Calls" : null;
        if (family == null) return key;
        for (Class<?> n : validator.getDeclaredClasses()) {
            if (n.getSimpleName().equals(family) && n.isSealed()) {
                Class<?>[] variants = n.getPermittedSubclasses();
                // By the full tag, narrowed only inside the variants' range (#234 r13 C194: a redeemer may carry any tag).
                java.math.BigInteger tag = r.constructorTag();
                return tag.signum() >= 0 && tag.compareTo(java.math.BigInteger.valueOf(variants.length)) < 0
                        ? variants[tag.intValueExact()].getSimpleName() : family + "#" + tag;
            }
        }
        return family + "#" + r.constructorTag();
    }

    /** {@code spec} with its script given (as a described contract's is), for a mutant. */
    static <S> ContractSpec<S> withScript(ContractSpec<S> spec, String cborHex) {
        return new ContractSpec<>(spec.name(), spec.validatorClass(), spec.stateClass(), spec.minAda(), spec.maxDatumBytes(),
                spec.maxValidityMs(), spec.stakeSelf(), cborHex, spec.mapFields(), spec.keyed());
    }

    /** examples/dsl's JuLC script for {@code spec}'s contract, with {@code params} applied. */
    private static Leg julcLeg(ContractSpec<?> spec, Object params) {
        String key = spec.name() + (params == null ? "" : "|" + StateHarness.data(params));
        return JULC.computeIfAbsent(key, k -> leg(withScript(spec, julcCborHex(spec.name())), params, false));
    }

    /** The JuLC build's script hash of {@code spec} (no params; a test's check that a value is no script hash). */
    static byte[] julcPolicy(ContractSpec<?> spec) {
        return julcLeg(spec, null).policy().clone();
    }

    /** The program and hash of {@code spec}'s script with {@code params} applied. */
    private static Leg leg(ContractSpec<?> spec, Object params) {
        return leg(spec, params, TRACES);
    }

    /**
     * {@code traced}: a traced Aiken build, applied for evaluation only ({@link EvaluationScripts}: it may exceed the
     * reference-script bound); otherwise the runtime applies the params and holds the script to the bound. The JuLC leg
     * and every default build go through the runtime.
     */
    private static Leg leg(ContractSpec<?> spec, Object params, boolean traced) {
        var script = traced ? EvaluationScripts.forEvaluationOnly(spec, params) : StateContractHandle.scriptFor(spec, params);
        try {
            return new Leg(UplcFlatDecoder.decodeProgram(unwrap(HexFormat.of().parseHex(script.getCborHex()))), script.getScriptHash());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The JuLC validator's {@code .plutus.json} {@code cborHex} for contract {@code name}: from examples/dsl's classes, or
     * for a probe from the probe source set's.
     */
    static String julcCborHex(String name) {
        return cborHex(probe(name) ? JULC_PROBE_CLASSES : JULC_CLASSES, name);
    }

    /** The Aiken validator's (this module's classes). */
    static String aikenCborHex(String name) {
        return cborHex(AIKEN_CLASSES, name);
    }

    static String cborHex(Path classes, String name) {
        Path f = classes.resolve("META-INF/plutus/org/julclang/state/examples/dsl/" + name + "Validator.plutus.json");
        try {
            return JSON.readTree(Files.readString(f)).get("cborHex").asText();
        } catch (IOException e) {
            throw new UncheckedIOException("no script " + f, e);
        }
    }

    /** The flat program inside the double CBOR byte-string wrapping of a {@code .plutus.json} {@code cborHex}. */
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

    static String lastTrace(EvalResult r) {
        List<String> t = r.traces();
        return t == null || t.isEmpty() ? null : t.get(t.size() - 1);
    }

    /**
     * What a refusal trace names: a {@code require} key or message, or a validator check's name. JuLC's traced checks and
     * Aiken's {@code debug.check} trace the bare name; a {@code require} traces its key on both sides.
     */
    static String traceClass(String trace) {
        String t = trace.strip();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl);
    }

    /** Every trace an evaluation left, in order and unmodified (#230 review round 5, D13: compared as they are). */
    static List<String> rawTraces(EvalResult r) {
        List<String> t = r.traces();
        return t == null ? List.of() : t;
    }

    static String describe(EvalResult r) {
        String s = r.isSuccess() ? "accepted" : (r instanceof EvalResult.Failure f ? "refused: " + f.error() : "refused: " + r.getClass().getSimpleName());
        String t = lastTrace(r);
        return t == null ? s : s + ", trace \"" + t + "\"";
    }

    /** Runs per contract, accepted/refused/traces compared, for the reports. */
    static Map<String, int[]> tally(List<Run> runs) {
        var out = new TreeMap<String, int[]>();
        for (Run r : runs) {
            int[] t = out.computeIfAbsent(r.contract(), k -> new int[4]);
            t[0]++;
            if (r.aiken()) t[1]++;
            else t[2]++;
            if (r.tracesCompared()) t[3]++;
        }
        return out;
    }
}
