package org.julclang.state.toolchain;

import com.code_intelligence.jazzer.api.FuzzedDataProvider;
import com.code_intelligence.jazzer.junit.FuzzTest;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.julclang.state.dsl.v2.Interpreter.Tx;
import org.julclang.state.dsl.v2.Interpreter.ValueV;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

import java.math.BigInteger;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The five-way differential test (ADR-0018 J3, D15) on generated programs, with Jazzer's coverage guidance: its bytes
 * decode to a well-typed {@code .jsc} 2 contract ({@link JscGen}: M1, M2 and M4 features), sometimes with a {@code .jsc}
 * library, and a call sequence. Each program is built as the npm toolchain and as Gradle build it
 * ({@link GeneratedContracts}; their scripts must be the same bytes), and every call runs on the five legs of
 * {@link FourWay}: the Java reference interpreter, the JavaScript one ({@code js/jsc-interpreter} in Node, {@link JsLeg}),
 * the generated Java on the JVM, the UPLC transition program and the validator. They must agree on accepting or refusing
 * every call, both interpreters on the refusal's class ({@code require:<line>:<col>:<message>}, {@code input:…},
 * {@code domain:…}, {@code modifier:…}, {@code invariant:…}), and the other legs on the next state, payouts and events
 * as data. Calls chain: each runs on the state the last accepted call left, or (one in four) on a state of its own.
 * <p>
 * Any disagreement, a leg's crash, a {@code Limit}, or a program that does not build (a generator bug, H6) fails the
 * input; the program and its calls are written to {@code build/fuzz/FiveWayFuzzTest.failure-*.txt}, and Jazzer saves the
 * input as {@code crash-*} beside the seeds, which replays it. The run's counts (programs, calls, outcomes by refusal
 * class, features) go to {@code build/fuzz/FiveWayFuzzTest.summary.txt}.
 * <p>
 * {@code ./gradlew :julc-state-toolchain:test} replays {@code FiveWayFuzzTestInputs/generatedContractsAgree/};
 * {@code ./gradlew :julc-state-toolchain:fuzz --tests '*FiveWayFuzzTest' -Pfuzz.duration=20m} fuzzes.
 */
class FiveWayFuzzTest {

    static final FuzzData.Tally TALLY = new FuzzData.Tally("FiveWayFuzzTest");
    /** The tally key of a program the runtime refuses as too large to deploy (GeneratedContracts.OverScriptLimit). */
    static final String OVER_SCRIPT_LIMIT = "programs over a reference script's size (built both ways, not deployable)";
    /** The tally key of a program whose Aiken script alone is over a reference script's size (ADR-0026 D7: no Aiken leg). */
    static final String AIKEN_OVER_SCRIPT_LIMIT = "programs whose Aiken script alone is over a reference script's size (no Aiken leg, ADR-0026 D7)";
    static final BigInteger BALANCE = BigInteger.valueOf(100_000_000);

    /**
     * Per program this test ran with the Aiken leg ({@link GeneratedContracts#aikenProgram}): the contexts its calls
     * evaluated on both validators, and how many of them the Aiken validator accepted and refused (review C9 on #242).
     */
    static final java.util.Map<String, long[]> AIKEN_RUNS = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * #242 r12 C171: the same for every other plan run in this JVM (a saved case's replay, FiveWayRegressionTest): kept apart,
     * so saved cases never count as the generated seeds' coverage ({@link AikenLeg#SEEDED}).
     */
    static final java.util.Map<String, long[]> SAVED_RUNS = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * #242 r13 C200: one plan run's paired counts ({@link AikenLeg.Paired}, this thread's only) merged into {@code seeds}
     * while a generated seed runs ({@link AikenLeg#SEEDED}), else into {@code saved}. Exact arithmetic: an overflow throws.
     */
    static void recordRun(java.util.Map<String, long[]> seeds, java.util.Map<String, long[]> saved, String program, long[] run) {
        (AikenLeg.SEEDED.get() ? seeds : saved).merge(program, run.clone(), (x, y) -> new long[]{
                Math.addExact(x[0], y[0]), Math.addExact(x[1], y[1]), Math.addExact(x[2], y[2])});
    }

    /** #242 r13 C200: the paired counts of the last plan run on this thread (read by FiveWayRegressionTest, then removed). */
    static final ThreadLocal<long[]> LAST_RUN = new ThreadLocal<>();

    /**
     * #242 r12 C171: what the five-way report requires of the generated seeds' Aiken coverage under
     * {@code joust.aiken.required}: programs and contexts on both validators, some accepted, ill-typed vectors, and every
     * spent-datum field varied. Only seed counters are passed; empty when it holds.
     */
    static List<String> seedCoverageProblems(java.util.Map<String, long[]> seedRuns, java.util.Map<String, Integer> illTyped,
                                             java.util.Map<Integer, java.util.Set<Integer>> fieldsVaried,
                                             java.util.Map<Integer, java.util.Set<Integer>> fieldsNotVaried) {
        var out = new java.util.ArrayList<String>();
        // #242 r13 C202: long totals with exact arithmetic, and a count must be positive (never only non-zero): a negative
        // count, or a total that overflows, is a broken count and fails the gate.
        long contexts = 0, accepted = 0, vectors = 0;
        try {
            for (var e : seedRuns.entrySet()) {
                long[] r = e.getValue();
                if (r[0] < 0 || r[1] < 0 || r[2] < 0) out.add("-Pjoust.aiken.required: a negative seed count for " + e.getKey() + ": " + java.util.Arrays.toString(r));
                contexts = Math.addExact(contexts, r[0]);
                accepted = Math.addExact(accepted, r[1]);
            }
            for (var e : illTyped.entrySet()) {
                if (e.getValue() < 0) out.add("-Pjoust.aiken.required: a negative ill-typed vector count for " + e.getKey() + ": " + e.getValue());
                vectors = Math.addExact(vectors, (long) e.getValue());
            }
        } catch (ArithmeticException overflow) {
            out.add("-Pjoust.aiken.required: the generated seeds' counts overflow");
            return out;
        }
        if (seedRuns.isEmpty() || contexts <= 0) out.add("-Pjoust.aiken.required: the five-way Aiken leg ran on no generated seed's program");
        if (accepted <= 0) out.add("-Pjoust.aiken.required: the Aiken validator accepted no generated seed's context (the leg compared refusals only)");
        if (vectors <= 0) out.add("-Pjoust.aiken.required: no ill-typed vector ran on a generated seed");
        // Review C16: every field of the spent state, the later ones too, was varied, at every arity seen.
        if (fieldsVaried.isEmpty()) out.add("-Pjoust.aiken.required: no generated seed's spent datum was varied");
        if (!fieldsNotVaried.isEmpty()) out.add("spent-datum fields no ill-typed vector varied, by arity: " + fieldsNotVaried);
        return out;
    }

    @BeforeAll
    static void crypto() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
    }

    @AfterAll
    static void report() {
        TALLY.count("programs seen (distinct)", GeneratedContracts.POPULATION.total());
        // A bound on what the over-limit skip can remove (review r3, design F20): past 2% of the distinct programs seen
        // (once there are 100 to judge by), oversized ones included (#123, review r4 Codex C15), the generator is making
        // contracts too large to deploy, and the run fails rather than test a shrinking share. The long campaigns saw 1
        // in about 2,000.
        String verdict = GeneratedContracts.Population.verdict(GeneratedContracts.POPULATION.total(), GeneratedContracts.POPULATION.over());
        // ADR-0026 M2c: the Aiken leg, per program this test ran (review C9 on #242), and the ill-typed vectors (I2).
        int programs = AIKEN_RUNS.size();
        long contexts = 0, accepted = 0, refused = 0;
        for (long[] r : AIKEN_RUNS.values()) {
            contexts = Math.addExact(contexts, r[0]);
            accepted = Math.addExact(accepted, r[1]);
            refused = Math.addExact(refused, r[2]);
        }
        TALLY.count("programs with the Aiken leg (distinct, run here)", programs);
        TALLY.count("legs: Aiken validator", contexts);
        TALLY.count("Aiken validator accepted", accepted);
        TALLY.count("Aiken validator refused", refused);
        AikenLeg.ILL_TYPED.forEach((k, n) -> TALLY.count("ill-typed vectors: " + k, n));
        AikenLeg.ILL_TYPED_BY_PLACE.forEach((k, n) -> TALLY.count("ill-typed vectors by place: " + k, n));
        TALLY.write();
        int violations = AikenLeg.ILL_TYPED.getOrDefault("Aiken accepts, JuLC refuses (I2 violated)", 0);
        // One line, every count present: .github/ci/check-aiken-parity.py --five-way reads it (no silent skip, D10).
        // The programs with the leg are this run's seeds; the gate, backend and over-limit counts are the JVM's sets (saved
        // cases included, #279 review Fable F8). The over-limit ceiling is judged below, on POPULATION, not on this line.
        System.out.println("[five-way aiken] required=" + AikenTestCompiler.REQUIRED + " off=" + GeneratedContracts.AIKEN_OFF + "; "
                + programs + " programs with the Aiken leg, " + GeneratedContracts.AIKEN_GATE_REFUSED.size() + " refused by the gate, "
                + GeneratedContracts.AIKEN_BACKEND_REFUSED.size() + " refused by the backend, " + GeneratedContracts.AIKEN_OVER_SCRIPT_LIMIT.size()
                + " over the reference-script limit as Aiken alone; " + contexts + " contexts on both validators ("
                + accepted + " accepted, " + refused + " refused by the Aiken validator); ill-typed vectors "
                + AikenLeg.ILL_TYPED.values().stream().mapToLong(Integer::longValue).sum() + ", I2 violations " + violations
                + "; mismatches " + AikenLeg.MISMATCHES.size());
        System.out.println("[five-way aiken] ill-typed vectors " + new java.util.TreeMap<>(AikenLeg.ILL_TYPED));
        new java.util.TreeMap<>(AikenLeg.ILL_TYPED_BY_PLACE).forEach((k, n) -> System.out.println("[five-way aiken]   " + k + ": " + n));
        // #245 r7 C230: the vectors admitted at a D12 position (refuse-more at the entry, or a crossed case), by place.
        new java.util.TreeMap<>(AikenLeg.ILL_TYPED_ADMITTED).forEach((k, n) -> System.out.println("[five-way aiken]   admitted " + k + ": " + n));
        long savedContexts = SAVED_RUNS.values().stream().mapToLong(r -> r[0]).sum();
        System.out.println("[five-way aiken] saved cases (not seed coverage): " + SAVED_RUNS.size() + " programs, " + savedContexts
                + " contexts; other ill-typed vectors " + AikenLeg.ILL_TYPED_OTHER.values().stream().mapToLong(Integer::longValue).sum()
                + "; contexts outside any plan run (C200, nobody's coverage) " + AikenLeg.PAIRED_UNSCOPED.get());
        System.out.println("[five-way aiken] spent-datum fields varied by arity " + new java.util.TreeMap<>(AikenLeg.FIELDS_VARIED));
        // #234 r11 C180, C185 (carried to M2c): a generated program's context the retargeting refuses is skipped by the leg,
        // each occurrence listed, and gated: none is expected.
        var skips = AikenLeg.LEG_UNTRANSLATED.all();
        System.out.println("[five-way aiken] untranslated: " + skips.size() + " contexts skipped (retarget refuses them)");
        skips.forEach(x -> System.out.println("[five-way aiken]   untranslated " + x));
        assertEquals(List.of(), org.julclang.state.testkit.Untranslated.problems(skips, AikenLeg.EXPECTED_UNTRANSLATED),
                "contexts the five-way Aiken leg could not compare (the retargeting refuses them)");
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        // #245 r7: the generated programs' off-ledger bases, pinned like the legs' (none is pinned: any fails).
        AikenLeg.offLedgerRows("five-way").forEach(r -> System.out.println("[five-way aiken]   OFF-LEDGER PIN\t" + r));
        AikenLeg.offLedgerProblems("five-way").forEach(AikenLeg::rawProblem);
        AikenLeg.mintProofs("five-way", x -> System.out.println("[five-way aiken]   " + x)).forEach(AikenLeg::rawProblem);
        // #245 r5 C126: every plan gates its own raw problems; the aggregate lists them too (none expected).
        AikenLeg.RAW_PROBLEMS.forEach(x -> System.out.println("[five-way aiken]   RAW PROBLEM " + x));
        assertEquals(List.of(), List.copyOf(AikenLeg.RAW_PROBLEMS), "ADR-0026 D10 rule 8 on the generated programs' raw edits");
        // Under required, the leg must have run here (no silent skip): some program the gate admits, its contexts on both
        // validators, some of them accepted (review R8), and its ill-typed vectors.
        // #242 r12 C171: from the generated seeds' counters only (a saved case's replay counts apart, in SAVED_RUNS and
        // AikenLeg.ILL_TYPED_OTHER), whatever else ran in this JVM.
        if (AikenTestCompiler.REQUIRED && GeneratedContracts.POPULATION.total() > 0) {
            assertEquals(List.of(), seedCoverageProblems(AIKEN_RUNS, AikenLeg.ILL_TYPED, AikenLeg.FIELDS_VARIED, AikenLeg.fieldsNotVaried()));
        }
        assertNull(verdict, verdict);
        String aikenVerdict = GeneratedContracts.Population.aikenVerdict(GeneratedContracts.POPULATION.total(),
                GeneratedContracts.POPULATION.aikenOver());
        assertNull(aikenVerdict, aikenVerdict);
    }

    /** A call's transaction: an init creates the instance (nothing held yet); other calls find 100 ADA held. */
    static Tx tx(String kind, byte[] caller, long received, BigInteger[] window) {
        BigInteger from = window == null ? JscGen.T0 : window[0], to = window == null ? JscGen.T0.add(JscGen.WINDOW) : window[1];
        return FourWay.tx(caller, received, kind.equals("init") ? 0 : BALANCE.longValueExact(), from, to);
    }

    @FuzzTest(maxDuration = "60s")
    void generatedContractsAgree(FuzzedDataProvider data) throws Exception {
        TALLY.input();
        JscGen.Plan plan = JscGen.generate(JscGen.of(data));
        AikenLeg.SEEDED.set(true);   // #242 r12 C171: this run's Aiken coverage is the generated seeds'
        try {
            run(plan);
        } catch (Throwable e) {
            // The finding at the source level (review r1, design F8): the program and its calls as a .plan, which
            // FiveWayRegressionTest replays whatever version of JscGen decodes these bytes later; save it under
            // src/test/resources/org/julclang/state/toolchain/FiveWayRegressions/ once a fix makes it pass.
            String planText = PlanCodec.write(plan);
            var dir = java.nio.file.Path.of("build/fuzz");
            java.nio.file.Files.createDirectories(dir);
            var p = dir.resolve("FiveWayFuzzTest.failure-" + Integer.toHexString(planText.hashCode()) + ".plan");
            java.nio.file.Files.writeString(p, planText);
            throw new AssertionError(e.getMessage() + " (source-level case: " + p + ")", e);
        } finally {
            AikenLeg.SEEDED.remove();
        }
    }

    /** Builds {@code plan}'s program both ways and runs its calls on the five legs; any disagreement throws. */
    static void run(JscGen.Plan plan) throws Exception {
        run(plan, AikenLeg.LEG_UNTRANSLATED);
    }

    /**
     * {@link #run(JscGen.Plan)}; the plan's own untranslated contexts are gated before it ends (#242 r10 C167: a saved case
     * replayed alone too, with no {@code @AfterAll} report) and then added to {@code record} (the aggregate report's).
     */
    static void run(JscGen.Plan plan, org.julclang.state.testkit.Untranslated record) throws Exception {
        var skips = new org.julclang.state.testkit.Untranslated();
        var raw = new AikenLeg.PlanRaw();
        AikenLeg.CAPTURE.set(skips);
        AikenLeg.PLAN_RAW.set(raw);
        try {
            runPlan(plan, skips, raw);
        } finally {
            AikenLeg.CAPTURE.remove();
            AikenLeg.PLAN_RAW.remove();
            skips.all().forEach(record::add);
            AikenLeg.RAW_PROBLEMS.addAll(raw.problems);
            if (raw.edits.get() > 0) TALLY.count("rule 8: raw edits evaluated on both validators (generated programs)", raw.edits.get());
        }
    }

    /**
     * A plan's gate, before it records its coverage: no context of the plan the retargeting refused, its ordinary contexts'
     * and (#245 r5 C126) its raw edits' (whose edited context still names the other build's script), and no rule-8 problem
     * on its raw edits ({@link AikenLeg.PlanRaw}): an incomplete differential is never a pass.
     */
    static void gate(org.julclang.state.testkit.Untranslated skips, AikenLeg.PlanRaw raw) {
        assertEquals(List.of(), org.julclang.state.testkit.Untranslated.problems(skips.all(), AikenLeg.EXPECTED_UNTRANSLATED),
                "contexts of this plan the five-way Aiken leg could not compare (the retargeting refuses them)");
        assertEquals(List.of(), List.copyOf(raw.problems), "ADR-0026 D10 rule 8 on this plan's raw edits");
    }

    private static void runPlan(JscGen.Plan plan, org.julclang.state.testkit.Untranslated skips, AikenLeg.PlanRaw raw) throws Exception {
        GeneratedContracts.Built built;
        try {
            built = GeneratedContracts.built(plan);
        } catch (GeneratedContracts.BuildFailure e) {
            var path = reproducer(e.getMessage());
            throw new AssertionError("a generated program does not build (" + path + "): " + e.getMessage().lines().findFirst().orElse(""), e);
        } catch (GeneratedContracts.OverScriptLimit e) {
            // Built both ways with the same script (I1), then refused by the runtime as too large to deploy: no on-chain
            // leg can run it, so it is counted and skipped (reviewing.md §3).
            // (GeneratedContracts counts each such program once.)
            return;
        }
        FourWay f = built.legs();
        plan.features().forEach(x -> TALLY.count("feature " + x));
        f.jsCalls.clear();
        Rec chained = null;
        int calls = 0;
        // The Aiken leg's evaluations of this program's calls (review C9 on #242): every call the validator leg evaluates
        // is evaluated on the Aiken script too, so a program with the leg whose validator ran must show paired contexts.
        // #242 r13 C200: counted in this thread's run of the program only (an overlapping run of it elsewhere keeps its own).
        String aikenProgram = built.aikenProgram();
        AikenLeg.Paired paired = aikenProgram == null ? null : AikenLeg.beginPaired(aikenProgram);
        int validatorRunsAtStart = f.validatorRuns;
        try {
            for (JscGen.Step s : plan.steps()) {
                String kind = plan.kinds().get(s.method());
                Rec state = kind.equals("init") ? null : (s.state() != null ? s.state() : chained);
                if (!kind.equals("init") && state == null) continue;
                boolean view = kind.equals("view");
                Tx t = view ? null : tx(kind, s.caller(), s.received(), s.window());
                // An asset-aware contract's calls carry their funds: what is offered (only to the accepting method) and held.
                if (t != null && f.assets) t = f.funds(t, s.offered() == null ? ValueV.NONE : s.offered(), ValueV.NONE);
                byte[] signer = view ? null : s.caller();
                // Co-signers beside the caller (who always signs): a stranger calling an `only owner` method the owner also
                // signs is accepted; the unsigned caller is the attack suite's, in mutants below (review r1, design F1).
                List<byte[]> signers = view || s.cosigners().isEmpty() ? null : withCaller(s.caller(), s.cosigners());
                int validatorRunsBefore = f.validatorRuns;
                f.as(signers, null);
                // An init carries a candidate first state, which the validator must refuse to create when the interpreters
                // refuse the init (review r1, Codex C2); an accepted init proposes its own.
                String out = f.check(s.method(), state, s.args(), t, signer, kind.equals("init") ? s.candidate() : null);
                calls++;
                TALLY.count(kind + " " + (out.equals("refused") ? "refused " + refusalClass(f.lastRefusal) : "accepted"));
                TALLY.count("legs: interpreter, JVM", 1);
                if (!view) {
                    int ran = f.validatorRuns - validatorRunsBefore;
                    assertTrue(ran > 0, s.method() + ": the validator leg did not run (every non-view call needs its observation)");
                    TALLY.count("legs: transition program", 1);
                    TALLY.count("legs: validator", ran);
                    if (signers != null) TALLY.count("calls with co-signers");
                }
                if (out.startsWith("ok:") && !view && s.mutants()) {
                    // Every next state, payout and event one step away, and the attack suite (an unsigned caller among them):
                    // the validator must refuse each (review r1, design F1).
                    // A method checks a signature when it reads the transaction (its caller signs) or has a modifier that names
                    // who signs (only, quorum, authorized). Otherwise anyone may call it (`open`, or no modifier), so its
                    // transaction is built unsigned and the signer attacks do not apply, as in the hand-written four-way tests.
                    // (The long campaign at 9b8caf3f found the oracle counting `open` as a signing modifier:
                    // FiveWayRegressions/open-action-unsigned.plan.)
                    boolean signs = f.interp.usesTx(s.method()) || f.interp.modifiers(s.method()).stream()
                            .anyMatch(m -> m.startsWith("only ") || m.startsWith("quorum") || m.startsWith("authorized"));
                    int mutantsBefore = f.mutantsRejected, attacksBefore = f.attacksRejected;
                    f.as(signs ? signers : null, null);
                    f.mutants(s.method(), state, s.args(), t, signs ? signer : null);
                    TALLY.count("mutants rejected", f.mutantsRejected - mutantsBefore);
                    TALLY.count("attacks rejected", f.attacksRejected - attacksBefore);
                }
                if (out.startsWith("ok:") && !view && readsTime(plan, s.method()) && s.mutants()) {
                    // The honest transaction with an unbounded validity end (CLAUDE.md: IntervalLib.finite*Bound is -1 there):
                    // the interpreters cannot express it, and a method that reads the window (after/before) must be refused
                    // (semantics §2.6: an unbounded window end never passes). A method that reads only the caller or the
                    // balance does not depend on the window, and its validator need not bind it (review r1, design F2).
                    for (boolean upper : new boolean[]{true, false}) {
                        f.as(signers, null);
                        f.txTweak = tx -> tx.range = unbounded(tx.range, upper);
                        try {
                            Boolean accepted = f.validator(s.method(), state, s.args(), t, signer, kind.equals("init") ? s.candidate() : null);
                            assertNotEquals(Boolean.TRUE, accepted, s.method() + ": the validator accepts the honest transaction with an unbounded "
                                    + (upper ? "upper" : "lower") + " end " + f.lastVerdict);
                            TALLY.count("unbounded windows rejected");
                        } finally {
                            f.txTweak = null;
                            f.as(null, null);
                        }
                    }
                }
                if (out.startsWith("ok:") && !view && !kind.equals("destroy")) {
                    f.as(signers, null);
                    chained = f.next(s.method(), state, s.args(), f.itx(t, signer));
                    f.as(null, null);
                } else if (out.startsWith("ok:") && kind.equals("destroy")) {
                    chained = null;
                }
            }
            // #242 r10 C167: a context of this plan the retargeting refused fails the plan (none is expected), whatever the
            // remaining comparisons: an incomplete differential is never a pass.
            // #245 r5 C126: its raw edits' skips and rule-8 problems too.
            gate(skips, raw);
            int js = JsLeg.check(f);
            TALLY.count("legs: JavaScript interpreter", js);
            if (paired != null) {
                long[] run = paired.counts();
                assertTrue(f.validatorRuns == validatorRunsAtStart || run[0] > 0, "the Aiken leg of " + aikenProgram
                        + " evaluated none of the " + (f.validatorRuns - validatorRunsAtStart) + " validator runs of its calls");
                recordRun(AIKEN_RUNS, SAVED_RUNS, aikenProgram, run);
            }
        } catch (Throwable e) {
            var path = reproducer(plan.describe() + "\nafter " + calls + " calls:\n" + e);
            throw new AssertionError("the legs disagree on a generated program (" + path + "): " + e.getMessage(), e);
        } finally {
            if (paired != null) {
                AikenLeg.endPaired(paired);
                LAST_RUN.set(paired.counts());
            }
        }
    }

    /**
     * #242 r11 C169: set by a deliberate negative regression (its failure is the expected outcome, never a finding), so
     * the failing plan writes no reproducer under {@code build/fuzz} (where every {@code failure-*} file is a finding);
     * the failure and its assertion are unchanged.
     */
    static final ThreadLocal<Boolean> NO_REPRODUCER = ThreadLocal.withInitial(() -> false);

    private static Object reproducer(String text) {
        if (NO_REPRODUCER.get()) return "no reproducer: a deliberate negative regression";
        return FuzzData.reproducer("FiveWayFuzzTest", text);
    }

    /** Whether the generated method's body reads the validity window (an after/before require): read from its source. */
    static boolean readsTime(JscGen.Plan plan, String method) {
        String src = plan.source();
        var m = java.util.regex.Pattern.compile("\\n  (?:(?:action|destroy|view) )?" + java.util.regex.Pattern.quote(method) + "\\(").matcher(src);
        if (!m.find()) return false;
        int end = src.indexOf("\n  }", m.end());
        String body = src.substring(m.end(), end < 0 ? src.length() : end);
        return body.contains("after(") || body.contains("before(");
    }

    /** {@code r} with one end unbounded (the upper +inf, or the lower -inf). */
    static org.julclang.ledger.Interval unbounded(org.julclang.ledger.Interval r, boolean upper) {
        return upper ? new org.julclang.ledger.Interval(r.from(), new org.julclang.ledger.IntervalBound(new org.julclang.ledger.IntervalBoundType.PosInf(), false))
                : new org.julclang.ledger.Interval(new org.julclang.ledger.IntervalBound(new org.julclang.ledger.IntervalBoundType.NegInf(), false), r.to());
    }

    static List<byte[]> withCaller(byte[] caller, List<byte[]> cosigners) {
        var out = new java.util.ArrayList<byte[]>();
        out.add(caller);
        for (byte[] k : cosigners) if (!java.util.Arrays.equals(k, caller)) out.add(k);
        return out;
    }

    /** A refusal's class without its detail's position or message: require, input:<parameter>, domain:<op>, modifier, invariant. */
    static String refusalClass(String refusal) {
        if (refusal == null) return "(by a modifier or check on the validator only)";
        if (refusal.startsWith("require:")) return "require";
        if (refusal.startsWith("modifier:") || refusal.startsWith("invariant:")) return refusal.substring(0, refusal.indexOf(':'));
        return refusal;
    }
}
