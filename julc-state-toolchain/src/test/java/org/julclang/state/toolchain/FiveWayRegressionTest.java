package org.julclang.state.toolchain;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The five-way cases saved at the source level (review r1, design F8; JuLC ADR-063 H4): each {@code .plan} in
 * {@code FiveWayRegressions/} holds a program's {@code .jsc} files, params and calls ({@link PlanCodec}), and replays as
 * that program and those calls whatever version of {@link JscGen} decodes Jazzer's bytes today. A fixed five-way finding
 * is kept here; its Jazzer bytes are only corpus. {@code control-*.plan} are hand-checked controls that keep the replay
 * itself honest.
 */
class FiveWayRegressionTest {

    static final Path DIR = Path.of("src/test/resources/org/julclang/state/toolchain/FiveWayRegressions");

    @BeforeAll
    static void crypto() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
    }

    static Stream<Path> plans() throws IOException {
        try (var files = Files.list(DIR)) {
            List<Path> ps = files.filter(p -> p.toString().endsWith(".plan")).sorted().toList();
            assertFalse(ps.isEmpty(), "no saved five-way case in " + DIR);
            return ps.stream();
        }
    }

    /** Writes control-seed-<n>.plan from JscGen's seeded program n (JOUST_WRITE_CONTROL_PLAN=n; a control's maintenance). */
    @org.junit.jupiter.api.Test
    void writeAControlPlan() throws Exception {
        String n = System.getenv("JOUST_WRITE_CONTROL_PLAN");
        org.junit.jupiter.api.Assumptions.assumeTrue(n != null, "JOUST_WRITE_CONTROL_PLAN is not set");
        var plan = JscGen.generate(JscGen.of(new java.util.SplittableRandom(Long.parseLong(n))));
        Files.createDirectories(DIR);
        Files.writeString(DIR.resolve("control-seed-" + n + ".plan"), PlanCodec.write(plan));
    }

    /**
     * The saved plan {@link #aSavedPlanWithARefusedContext_fails_evenWithAnotherCompared} replays (#242 r11 C168): one the
     * Aiken gate admits, within the reference-script limit, whose calls observe at least two contexts. Dedicated, so the
     * regression never builds another saved plan (an over-limit one would be counted before its own replay).
     */
    static final String REFUSED_CONTEXT_PLAN = "control-seed-11.plan";

    /**
     * #242 r10 C167, through the saved-case path ({@link FiveWayFuzzTest#run}, no {@code @AfterAll} report): a saved plan
     * with the Aiken leg whose first observed context is translated (compared) and whose second the retargeting refuses (a
     * script info of an unknown constructor) fails the plan, with the refused context recorded once; the aggregate record
     * here is the test's own, so the five-way report is untouched. #242 r11: the leg's availability is checked before
     * anything is built (C168), and the deliberate failure writes no reproducer (C169).
     */
    @org.junit.jupiter.api.Test
    void aSavedPlanWithARefusedContext_fails_evenWithAnotherCompared() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(GeneratedContracts.AIKEN_OFF, "the five-way Aiken leg is off (joust.aiken.fiveway=false)");
        org.junit.jupiter.api.Assumptions.assumeTrue(AikenTestCompiler.find() != null, "no pinned Aiken compiler (under required, find() fails)");
        Path path = DIR.resolve(REFUSED_CONTEXT_PLAN);
        var p = PlanCodec.read(Files.readString(path));
        String program = GeneratedContracts.built(p).aikenProgram();
        assertNotNull(program, path + " has the Aiken leg");
        var seen = new java.util.concurrent.atomic.AtomicInteger();
        AikenLeg.TAMPER.set(ctx -> {
            if (seen.incrementAndGet() != 2) return ctx;
            var sc = (org.julclang.core.PlutusData.ConstrData) ctx;
            return new org.julclang.core.PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1),
                    new org.julclang.core.PlutusData.ConstrData(99, List.of())));
        });
        var record = new org.julclang.state.testkit.Untranslated();
        FiveWayFuzzTest.LAST_RUN.remove();
        List<Path> reproducers = reproducers();
        Throwable thrown;
        FiveWayFuzzTest.NO_REPRODUCER.set(true);
        try {
            thrown = assertThrows(Throwable.class, () -> FiveWayFuzzTest.run(p, record));
        } finally {
            AikenLeg.TAMPER.remove();
            FiveWayFuzzTest.NO_REPRODUCER.remove();
        }
        assertTrue(seen.get() >= 2, path + ": two contexts observed");
        assertEquals(1, record.size(), path + ": the refused context recorded once: " + record.all());
        assertTrue(record.all().get(0).reason().contains("malformed"), record.all().get(0).toString());
        long[] run = FiveWayFuzzTest.LAST_RUN.get();   // #242 r13 C200: this thread's run only
        FiveWayFuzzTest.LAST_RUN.remove();
        assertNotNull(run, path + ": the plan's run was recorded");
        assertTrue(run[0] > 0, path + ": the first context was compared");
        assertTrue(String.valueOf(thrown.getMessage()).contains("could not compare"), String.valueOf(thrown.getMessage()));
        assertEquals(reproducers, reproducers(), "the deliberate failure wrote no reproducer under build/fuzz");
    }

    /**
     * #245 r8 C235 (Codex): the five-way pins no off-ledger base, so one fails a plan's own gate whatever its verdicts, a
     * saved case replayed alone included. The replay's observed contexts gain a reference input holding a token of the
     * own policy that its policy cannot mint (29 bytes, 0x4F: the program has no owned type), which both validators
     * ignore: the plan fails naming the off-ledger base, and no off-ledger base, pin row or excluded name is taken.
     */
    @org.junit.jupiter.api.Test
    void aSavedPlanWithAnOffLedgerBase_failsThePlansGate() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(GeneratedContracts.AIKEN_OFF, "the five-way Aiken leg is off (joust.aiken.fiveway=false)");
        org.junit.jupiter.api.Assumptions.assumeTrue(AikenTestCompiler.find() != null, "no pinned Aiken compiler (under required, find() fails)");
        org.junit.jupiter.api.Assumptions.assumeTrue(AikenLeg.RAW, "rule 8 is off");
        var p = PlanCodec.read(Files.readString(DIR.resolve("open-action-unsigned.plan")));
        assertNotNull(GeneratedContracts.built(p).aikenProgram(), "the saved plan has the Aiken leg");
        var tampered = new java.util.concurrent.atomic.AtomicInteger();
        AikenLeg.TAMPER.set(ctx -> {
            byte[] own = org.julclang.state.testkit.LedgerShape.ownPolicy(ctx);
            if (own == null) return ctx;
            tampered.incrementAndGet();
            return withReferenceInput(ctx, own, org.julclang.state.testkit.StateHarness.fill(29, 0x4F));
        });
        List<String> before = List.copyOf(AikenLeg.RAW_PROBLEMS);
        List<String> rowsBefore = AikenLeg.offLedgerRows("five-way");
        var namesBefore = AikenLeg.OFF_LEDGER.names();
        List<Path> reproducers = reproducers();
        FiveWayFuzzTest.NO_REPRODUCER.set(true);
        Throwable thrown;
        try {
            thrown = assertThrows(Throwable.class, () -> FiveWayFuzzTest.run(p, new org.julclang.state.testkit.Untranslated()), "the plan's gate fails");
        } finally {
            AikenLeg.TAMPER.remove();
            FiveWayFuzzTest.NO_REPRODUCER.remove();
            synchronized (AikenLeg.RAW_PROBLEMS) {
                AikenLeg.RAW_PROBLEMS.clear();
                AikenLeg.RAW_PROBLEMS.addAll(before);
            }
        }
        assertTrue(tampered.get() > 0, "the replay's contexts were observed");
        assertTrue(String.valueOf(thrown.getMessage()).contains("an off-ledger base in a generated program"), String.valueOf(thrown.getMessage()));
        assertEquals(rowsBefore, AikenLeg.offLedgerRows("five-way"), "no off-ledger base taken");
        assertEquals(namesBefore, AikenLeg.OFF_LEDGER.names(), "no excluded name collected");
        assertEquals(reproducers, reproducers(), "the deliberate failure wrote no reproducer under build/fuzz");
    }

    /** {@code ctx} with one more reference input (last): a key-hash address holding 2 ada and {@code name} of {@code policy}. */
    static org.julclang.core.PlutusData withReferenceInput(org.julclang.core.PlutusData ctx, byte[] policy, byte[] name) {
        var sc = (org.julclang.core.PlutusData.ConstrData) ctx;
        var info = (org.julclang.core.PlutusData.ConstrData) sc.fields().get(0);
        var refs = new java.util.ArrayList<>(((org.julclang.core.PlutusData.ListData) info.fields().get(1)).items());
        var value = new org.julclang.core.PlutusData.MapData(List.of(
                new org.julclang.core.PlutusData.Pair(org.julclang.core.PlutusData.bytes(new byte[0]), new org.julclang.core.PlutusData.MapData(List.of(
                        new org.julclang.core.PlutusData.Pair(org.julclang.core.PlutusData.bytes(new byte[0]), org.julclang.core.PlutusData.integer(2_000_000))))),
                new org.julclang.core.PlutusData.Pair(org.julclang.core.PlutusData.bytes(policy), new org.julclang.core.PlutusData.MapData(List.of(
                        new org.julclang.core.PlutusData.Pair(org.julclang.core.PlutusData.bytes(name), org.julclang.core.PlutusData.integer(1)))))));
        var address = org.julclang.core.PlutusData.constr(0, org.julclang.core.PlutusData.constr(0, org.julclang.core.PlutusData.bytes(
                org.julclang.state.testkit.StateHarness.fill(28, 0x5A))), org.julclang.core.PlutusData.constr(1));
        var out = org.julclang.core.PlutusData.constr(0, address, value, org.julclang.core.PlutusData.constr(0), org.julclang.core.PlutusData.constr(1));
        var ref = org.julclang.core.PlutusData.constr(0, org.julclang.core.PlutusData.bytes(org.julclang.state.testkit.StateHarness.fill(32, 0xEE)),
                org.julclang.core.PlutusData.integer(7));
        refs.add(org.julclang.core.PlutusData.constr(0, ref, out));
        var fs = new java.util.ArrayList<>(info.fields());
        fs.set(1, new org.julclang.core.PlutusData.ListData(refs));
        return new org.julclang.core.PlutusData.ConstrData(sc.constructorTag(), List.of(new org.julclang.core.PlutusData.ConstrData(info.constructorTag(), fs),
                sc.fields().get(1), sc.fields().get(2)));
    }

    /** The five-way target's reproducers under build/fuzz, sorted. */
    static List<Path> reproducers() throws IOException {
        Path dir = Path.of("build/fuzz");
        if (!Files.isDirectory(dir)) return List.of();
        try (var files = Files.list(dir)) {
            return files.filter(f -> f.getFileName().toString().startsWith("FiveWayFuzzTest.failure-")).sorted().toList();
        }
    }

    /**
     * #242 r12 C171: a saved case's replay never counts as the generated seeds' coverage. Replaying the saved plans (the
     * over-limit fixtures excepted) leaves every seed counter as it was and fills the saved-case ones (contexts and vectors); and the report's seed gate, given
     * no seed coverage, fails however much the saved cases covered.
     */
    @org.junit.jupiter.api.Test
    void savedReplays_neverCountAsGeneratedSeedCoverage() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(GeneratedContracts.AIKEN_OFF, "the five-way Aiken leg is off (joust.aiken.fiveway=false)");
        org.junit.jupiter.api.Assumptions.assumeTrue(AikenTestCompiler.find() != null, "no pinned Aiken compiler (under required, find() fails)");
        var seedRuns = deepCopy(FiveWayFuzzTest.AIKEN_RUNS);
        var seedIllTyped = new java.util.HashMap<>(AikenLeg.ILL_TYPED);
        var seedPlaces = new java.util.HashMap<>(AikenLeg.ILL_TYPED_BY_PLACE);   // #242 r13 C201
        var seedFields = new java.util.HashMap<Integer, java.util.Set<Integer>>();
        AikenLeg.FIELDS_VARIED.forEach((k, v) -> seedFields.put(k, new java.util.TreeSet<>(v)));
        long savedBefore = FiveWayFuzzTest.SAVED_RUNS.values().stream().mapToLong(r -> r[0]).sum();
        int otherBefore = AikenLeg.ILL_TYPED_OTHER.values().stream().mapToInt(Integer::intValue).sum();
        // Every saved plan but the over-limit fixtures (never built here, C168; the Aiken-only one too, whose count
        // savedCasesAgreeOnAllFiveLegs reads), each with the Aiken leg where the gate admits it.
        for (Path path : plans().filter(x -> !x.getFileName().toString().contains("over-script-limit")).toList()) {
            FiveWayFuzzTest.run(PlanCodec.read(Files.readString(path)), new org.julclang.state.testkit.Untranslated());
        }
        assertEquals(seedRuns.keySet(), FiveWayFuzzTest.AIKEN_RUNS.keySet(), "a replay added no seed program");
        FiveWayFuzzTest.AIKEN_RUNS.forEach((k, v) -> assertArrayEquals(seedRuns.get(k), v, k));
        assertEquals(seedIllTyped, AikenLeg.ILL_TYPED, "a replay added no seed ill-typed vector");
        assertEquals(seedPlaces, AikenLeg.ILL_TYPED_BY_PLACE, "a replay added no seed ill-typed vector by place");
        var fieldsAfter = new java.util.HashMap<Integer, java.util.Set<Integer>>();
        AikenLeg.FIELDS_VARIED.forEach((k, v) -> fieldsAfter.put(k, new java.util.TreeSet<>(v)));
        assertEquals(seedFields, fieldsAfter, "a replay varied no seed field");
        assertTrue(FiveWayFuzzTest.SAVED_RUNS.values().stream().mapToLong(r -> r[0]).sum() > savedBefore, "the replay's contexts counted as a saved case's");
        assertTrue(AikenLeg.ILL_TYPED_OTHER.values().stream().mapToInt(Integer::intValue).sum() > otherBefore, "the replays' ill-typed vectors counted apart");
        // The gate itself: saved cases with coverage, generated seeds with none.
        var problems = FiveWayFuzzTest.seedCoverageProblems(java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), java.util.Map.of());
        assertFalse(problems.isEmpty(), "no seed coverage fails the gate whatever the saved cases covered");
        assertTrue(problems.stream().anyMatch(x -> x.contains("no generated seed's program")), problems.toString());
        // And seed coverage alone passes it.
        assertEquals(List.of(), FiveWayFuzzTest.seedCoverageProblems(java.util.Map.of("x", new long[]{2, 1, 1}),
                java.util.Map.of("both refuse", 1), java.util.Map.of(2, java.util.Set.of(0, 1)), java.util.Map.of()));
    }

    /**
     * #242 r13 C200: two runs of the same generated program overlap on two threads, a generated seed's and a saved case's,
     * in a fixed order: the seed's run opens and counts an Aiken acceptance; the saved case's run then opens, counts a
     * refusal and closes; the seed's run closes last. Each run's counts are its own thread's ({@link AikenLeg.Paired}): the
     * seed aggregate gets only the acceptance, the saved one only the refusal. (r12's accounting, a JVM-wide counter read
     * before and after the seed's run, gave the seed [2, 1, 1]: the refusal it never saw.) The accounting is the one
     * {@link FiveWayFuzzTest}'s plan run and {@link AikenLeg}'s observer use; the aggregates are the test's own.
     */
    @org.junit.jupiter.api.Test
    void overlappingRunsOfOneProgram_countOnlyTheirOwnContexts() throws Exception {
        String program = "C200 overlap " + System.nanoTime();
        var seeds = new java.util.concurrent.ConcurrentHashMap<String, long[]>();
        var saved = new java.util.concurrent.ConcurrentHashMap<String, long[]>();
        var seedCounted = new java.util.concurrent.CountDownLatch(1);
        var savedClosed = new java.util.concurrent.CountDownLatch(1);
        var errors = java.util.Collections.synchronizedList(new java.util.ArrayList<Throwable>());
        Thread seed = new Thread(() -> {
            AikenLeg.SEEDED.set(true);
            AikenLeg.Paired p = AikenLeg.beginPaired(program);
            try {
                AikenLeg.countPaired(program, true);
                seedCounted.countDown();
                if (!savedClosed.await(30, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("the saved run never closed");
                FiveWayFuzzTest.recordRun(seeds, saved, program, p.counts());
            } catch (Throwable e) {
                errors.add(e);
            } finally {
                AikenLeg.endPaired(p);
                AikenLeg.SEEDED.remove();
            }
        }, "C200 seed");
        Thread replay = new Thread(() -> {
            try {
                if (!seedCounted.await(30, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("the seed run never counted");
                AikenLeg.Paired p = AikenLeg.beginPaired(program);
                try {
                    AikenLeg.countPaired(program, false);
                    FiveWayFuzzTest.recordRun(seeds, saved, program, p.counts());
                } finally {
                    AikenLeg.endPaired(p);
                }
            } catch (Throwable e) {
                errors.add(e);
            } finally {
                savedClosed.countDown();
            }
        }, "C200 saved case");
        seed.start();
        replay.start();
        seed.join(60_000);
        replay.join(60_000);
        assertFalse(seed.isAlive() || replay.isAlive(), "the two runs finished");
        assertEquals(List.of(), errors);
        assertEquals(java.util.Set.of(program), seeds.keySet());
        assertArrayEquals(new long[]{1, 1, 0}, seeds.get(program), "the seed run: its own acceptance only");
        assertEquals(java.util.Set.of(program), saved.keySet());
        assertArrayEquals(new long[]{1, 0, 1}, saved.get(program), "the saved case's run: its own refusal only");
        assertNull(AikenLeg.PAIRED.get(), "no run left open on the test's thread");
    }

    /**
     * #242 r13 C202: the seed gate's totals are longs with exact arithmetic, and a count must be positive. Counts of
     * Integer.MAX_VALUE and 1 (whose int sum is -2147483648) pass as the 2147483648 they are; a total past Long.MAX_VALUE
     * and a negative count fail the gate.
     */
    @org.junit.jupiter.api.Test
    void seedCoverageGate_rejectsOverflowAndNonPositiveCounts() {
        var fields = java.util.Map.of(2, java.util.Set.of(0, 1));
        var none = java.util.Map.<Integer, java.util.Set<Integer>>of();
        int max = Integer.MAX_VALUE;
        assertEquals(Integer.MIN_VALUE, max + 1, "the int sum r12 computed");
        assertEquals(List.of(), FiveWayFuzzTest.seedCoverageProblems(
                java.util.Map.of("a", new long[]{max, max, 0}, "b", new long[]{1, 1, 0}),
                java.util.Map.of("both refuse", max, "both accept", 1), fields, none));
        var overflow = FiveWayFuzzTest.seedCoverageProblems(
                java.util.Map.of("a", new long[]{Long.MAX_VALUE, 1, 0}, "b", new long[]{1, 1, 0}), java.util.Map.of("both refuse", 1), fields, none);
        assertTrue(overflow.stream().anyMatch(x -> x.contains("overflow")), overflow.toString());
        var negative = FiveWayFuzzTest.seedCoverageProblems(
                java.util.Map.of("a", new long[]{-3, -1, -2}), java.util.Map.of("both refuse", -1), fields, none);
        assertTrue(negative.stream().anyMatch(x -> x.contains("no generated seed's program")), negative.toString());
        assertTrue(negative.stream().anyMatch(x -> x.contains("accepted no generated seed's context")), negative.toString());
        assertTrue(negative.stream().anyMatch(x -> x.contains("no ill-typed vector")), negative.toString());
        assertTrue(negative.stream().anyMatch(x -> x.contains("a negative seed count")), negative.toString());
        assertTrue(negative.stream().anyMatch(x -> x.contains("a negative ill-typed vector count")), negative.toString());
    }

    // ------------------------------------------------------------------ #245 r7 C230: ill-typed vectors, judged as rule 8 judges

    static final byte[] OWN = org.julclang.state.testkit.StateHarness.fill(28, 0xD0), ID = org.julclang.state.testkit.StateHarness.fill(32, 0x11);
    static final org.julclang.core.PlutusData STATE = org.julclang.core.PlutusData.constr(0, org.julclang.core.PlutusData.integer(7),
            org.julclang.core.PlutusData.integer(8));
    static final org.julclang.core.PlutusData OWN_REF = org.julclang.core.PlutusData.constr(0,
            org.julclang.core.PlutusData.bytes(new byte[32]), org.julclang.core.PlutusData.integer(0));

    /** A spend of the own input (at the OWN script, holding {@code value}) under constructor 0, its state continuing to output 0. */
    static org.julclang.core.PlutusData spendOf(org.julclang.ledger.Value value) {
        var ownRef = new org.julclang.ledger.TxOutRef(new org.julclang.ledger.TxId(new byte[32]), java.math.BigInteger.ZERO);
        var own = new org.julclang.ledger.TxOut(new org.julclang.ledger.Address(new org.julclang.ledger.Credential.ScriptCredential(
                new org.julclang.ledger.ScriptHash(OWN)), java.util.Optional.empty()), value, new org.julclang.ledger.OutputDatum.OutputDatumInline(STATE),
                java.util.Optional.empty());
        return org.julclang.testkit.ScriptContextTestBuilder.spending(ownRef, STATE).redeemer(org.julclang.core.PlutusData.constr(0))
                .input(new org.julclang.ledger.TxInInfo(ownRef, own)).output(own).buildPlutusData();
    }

    static org.julclang.ledger.Value instance() {
        return org.julclang.ledger.Value.lovelace(java.math.BigInteger.valueOf(2_000_000)).merge(org.julclang.ledger.Value.singleton(
                new org.julclang.ledger.PolicyId(OWN), new org.julclang.ledger.TokenName(ID), java.math.BigInteger.ONE));
    }

    static org.julclang.vm.EvalResult accepts(String... traces) {
        return new org.julclang.vm.EvalResult.Success(new org.julclang.core.Term.Const(org.julclang.core.Constant.unit()), org.julclang.vm.ExBudget.ZERO, List.of(traces));
    }

    static org.julclang.vm.EvalResult refuses(String... traces) {
        return new org.julclang.vm.EvalResult.Failure("error", org.julclang.vm.ExBudget.ZERO, List.of(traces));
    }

    // #253 r7 C-kind: an instance-kind arm (RawArm.of takes the kind from the description's call; a hand-built arm states it).
    static final org.julclang.state.testkit.RawArm SPEND0 = new org.julclang.state.testkit.RawArm("spend0", List.of(), List.of(), null, false, false,
            false, null, -1).withSpent("own state", -1);
    static final org.julclang.state.testkit.RawI8.Inventory ALL = new org.julclang.state.testkit.RawI8.Inventory(java.util.Set.of("Go: x"));

    /** Judges one vector into a gate list of its own (the five-way gate's role, AikenLeg.MISMATCHES): its problem, or null. */
    static String gate(String label, org.julclang.core.PlutusData base, org.julclang.core.PlutusData vector, org.julclang.vm.EvalResult a,
                       org.julclang.vm.EvalResult j) {
        return gate(new AikenLeg.IllTypedArm(SPEND0, () -> ALL, org.julclang.state.testkit.LedgerShape.Mintable.NONE), label, base, vector, a, j);
    }

    /** The same on {@code arm}. */
    static String gate(AikenLeg.IllTypedArm arm, String label, org.julclang.core.PlutusData base, org.julclang.core.PlutusData vector,
                       org.julclang.vm.EvalResult a, org.julclang.vm.EvalResult j) {
        var gate = new java.util.ArrayList<String>();
        try {
            AikenLeg.judge("C", label, base, vector, a, j, arm, gate);
        } catch (AssertionError e) {
            assertEquals(1, gate.size(), "a problem lands in the gate, once");
            assertTrue(e.getMessage().contains(gate.get(0)), e.getMessage());
            return gate.get(0);
        }
        assertEquals(List.of(), gate);
        return null;
    }

    /**
     * #245 r7 C230 (Codex's injected pairs): the ill-typed vectors are judged by the shared decisions rule 8 applies
     * (RawI8.same, refuseMore, exception), each problem into the five-way gate: a traced Aiken refusal of an output datum's
     * vector JuLC accepts, two acceptances with different multi-line traces, and two refusals with unrelated traces are
     * problems; the spent datum's vector is admitted only at its D12 position (the spent input holding the own instance
     * token, the edit inside the inline payload), untraced at the entry, or as its crossed case.
     */
    @org.junit.jupiter.api.Test
    void illTypedVectors_judgedByTheSharedDecisions_intoTheFiveWayGate() {
        var base = spendOf(instance());
        var bad = org.julclang.core.PlutusData.constr(1, org.julclang.core.PlutusData.integer(7), org.julclang.core.PlutusData.integer(8));
        var spent = AikenLeg.spent(base, OWN_REF, STATE, bad);
        var info = (org.julclang.core.PlutusData.ConstrData) ((org.julclang.core.PlutusData.ConstrData) base).fields().get(0);
        var outs = new java.util.ArrayList<>(((org.julclang.core.PlutusData.ListData) info.fields().get(2)).items());
        var o = (org.julclang.core.PlutusData.ConstrData) outs.get(0);
        outs.set(0, AikenLeg.with(o, 2, org.julclang.core.PlutusData.constr(2, bad)));
        var output = AikenLeg.with(base, 0, AikenLeg.with(info, 2, new org.julclang.core.PlutusData.ListData(outs)));
        // Codex's three pairs.
        assertNotNull(gate("output 0 datum: [0] under constructor 1", base, output, refuses("Go: x"), accepts()), "a traced Aiken-only refusal");
        assertNotNull(gate("redeemer: under constructor 1", base, base, accepts("a\nline two"), accepts("a\nline three")), "different multi-line traces");
        assertNotNull(gate("spent datum: under constructor 1", base, spent, refuses("#params:mint0.0"), refuses("Go: x")), "unrelated refusals");
        // Equal verdicts with equal complete traces: no problem.
        assertNull(gate("redeemer: under constructor 1", base, base, accepts("a\nline two"), accepts("a\nline two")));
        assertNull(gate("redeemer: under constructor 1", base, base, refuses("Go: x"), refuses("Go: x")));
        // I2: never admitted.
        assertNotNull(gate("spent datum: under constructor 1", base, spent, accepts(), refuses("Go: x")));
        // The spent datum's D12 position: untraced at the entry (refuse-more), or the crossed case (JuLC later, by the arm's check).
        assertNull(gate("spent datum: under constructor 1", base, spent, refuses(), accepts()));
        assertNull(gate("spent datum: under constructor 1", base, spent, refuses(), refuses("Go: x")));
        assertNotNull(gate("spent datum: under constructor 1", base, spent, refuses("Go: x"), accepts()), "a traced Aiken refusal is past the entry");
        assertNotNull(gate("spent datum: under constructor 1", base, spent, refuses(), refuses("Elsewhere: y")), "not the arm's check");
        // No position: the redeemer's, an output's or the params' vectors; and a spent input without the own instance token (C231).
        assertNotNull(gate("redeemer: under constructor 1", base, base, refuses(), accepts()));
        assertNotNull(gate("output 0 datum: [0] under constructor 1", base, output, refuses(), accepts()));
        assertNotNull(gate("params: [0] under constructor 1", base, base, refuses(), accepts()), "an arm with no params");
        var lovelace = spendOf(org.julclang.ledger.Value.lovelace(java.math.BigInteger.valueOf(2_000_000)));
        assertNotNull(gate("spent datum: under constructor 1", lovelace, AikenLeg.spent(lovelace, OWN_REF, STATE, bad), refuses(), accepts()),
                "a lovelace-only spent input holds no own state");
        // C231: the wrapper (OutputDatum under constructor 3), the payload untouched, is no position.
        var in = (org.julclang.core.PlutusData.ConstrData) ((org.julclang.core.PlutusData.ListData) info.fields().get(0)).items().get(0);
        var io = (org.julclang.core.PlutusData.ConstrData) in.fields().get(1);
        var wrapper = AikenLeg.with(base, 0, AikenLeg.with(info, 0, new org.julclang.core.PlutusData.ListData(List.of(AikenLeg.with(in, 1,
                AikenLeg.with(io, 2, org.julclang.core.PlutusData.constr(3, STATE)))))));
        assertNotNull(gate("spent datum: under constructor 1", base, wrapper, refuses(), accepts()), "a wrapper edit");
    }

    static final String CAPPED = """
            jsc 1
            package org.julclang.state.examples.dsl

            contract Capped {
              params { cap: Int, owner: Key }
              state { n: Int }

              init(x: Int) {
                return { n: if x > 100 { params.cap } else { x } }
              }

              action bump() open {
                return { n: state.n + 1 }
              }
            }
            """;

    static org.julclang.core.PlutusData key(int n) {
        return org.julclang.core.PlutusData.bytes(new byte[n]);
    }

    static org.julclang.core.PlutusData ints(long n) {
        return org.julclang.core.PlutusData.integer(java.math.BigInteger.valueOf(n));
    }

    /**
     * #253 r7 C-params, r8 C345 (the coordinator's ruling, option 2; from #262's FiveWayFuzzTest seed-04): an init reads
     * {@code params.cap} only on a branch it does not take, so JuLC accepts a params vector Aiken's entry decode refuses.
     * D12 class 1's position, "the entry check (#params:)", admits it only on an arm whose method reads the edited field
     * (from the IR), and only in the one form the emitted decode computes for the edit (AikenLeg.paramsExpected), never
     * inferred from the trace: untraced at a builtin (a bare Int field of another kind; seed-04's whole replacement, at the
     * first decode), the arm's entry key alone at a guard (a 27-byte Key), in both builds. Negatives in each build: the
     * other form, an extra trace, another arm's key, a field the arm does not read, an Aiken-only acceptance (I2).
     */
    @org.junit.jupiter.api.Test
    void cParams_theExpectedForm_isTheEmittedDecodes_inBothBuilds() throws Exception {
        var base = spendOf(instance());
        var mint0 = new org.julclang.state.testkit.RawArm("mint0", List.of(), List.of(), null, false, false, false, null, -1);
        var spend1 = new org.julclang.state.testkit.RawArm("spend1", List.of(), List.of(), null, false, false, false, null, -1);
        var capped = org.julclang.state.dsl.v2.JscV2.aikenParamsEntryPlan(org.julclang.state.dsl.v2.JscV2.lower(CAPPED, "Capped.jsc").irJson());
        // The plan as the emitter writes it: init checks the Key it is made under, then decodes the Int it reads.
        assertEquals(java.util.Map.of("mint0", List.of("key #params:mint0.0", "check 1 key", "decode 0 int")), capped);
        var dsl = java.nio.file.Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl");
        var vault = org.julclang.state.dsl.v2.JscV2.aikenParamsEntryPlan(org.julclang.state.dsl.v2.JscV2.lower(
                java.nio.file.Files.readString(dsl.resolve("StakedVault.jsc")), "StakedVault.jsc").irJson());
        assertEquals(List.of("key #params:spend1.0", "decode 3 key"), vault.get("spend1"), vault.toString());
        var cappedGood = org.julclang.core.PlutusData.constr(0, ints(5), key(28));
        var vaultGood = org.julclang.core.PlutusData.constr(0, new org.julclang.core.PlutusData.ListData(List.of(key(28))), ints(1), key(28), key(28), ints(9));
        String params = "params: (a vector)";
        for (String build : List.of("default", "traced")) {
            var init = new AikenLeg.IllTypedArm(mint0, () -> ALL, org.julclang.state.testkit.LedgerShape.Mintable.NONE,
                    new AikenLeg.ParamsEntry(capped.get("mint0"), cappedGood, build, null));
            var close = new AikenLeg.IllTypedArm(spend1, () -> ALL, org.julclang.state.testkit.LedgerShape.Mintable.NONE,
                    new AikenLeg.ParamsEntry(vault.get("spend1"), vaultGood, build, null));
            // Positives: seed-04's whole replacement and a bare Int field, untraced at a builtin; a 27-byte Key, the key alone.
            var whole = ints(0);
            var cap = org.julclang.core.PlutusData.constr(0, key(0), key(28));
            var payee = org.julclang.core.PlutusData.constr(0, new org.julclang.core.PlutusData.ListData(List.of(key(28))), ints(1), key(28), key(27), ints(9));
            assertNull(gate(init, params, base, whole, refuses(), accepts()), build + ": the whole params replaced, untraced");
            assertNull(gate(init, params, base, cap, refuses(), accepts()), build + ": a bare Int field, untraced");
            assertNull(gate(close, params, base, payee, refuses("#params:spend1.0"), accepts()), build + ": a 27-byte Key, the key alone");
            // Negatives: the other form, an extra trace, another arm's key, a field the arm does not read, I2.
            assertNotNull(gate(init, params, base, whole, refuses("#params:mint0.0"), accepts()), build + ": the keyed form where the decode is bare");
            assertNotNull(gate(init, params, base, cap, refuses("#params:mint0.0"), accepts()), build + ": the keyed form at an Int leaf");
            assertNotNull(gate(close, params, base, payee, refuses(), accepts()), build + ": untraced where the guard names the key");
            assertNotNull(gate(close, params, base, payee, refuses("#params:spend1.0", "over the cap"), accepts()), build + ": an extra trace");
            assertNotNull(gate(init, params, base, cap, refuses("x", "#params:mint0.0"), accepts()), build + ": a trace before the key");
            assertNotNull(gate(close, params, base, payee, refuses("#params:mint0.0"), accepts()), build + ": another arm's key");
            var owner = org.julclang.core.PlutusData.constr(0, ints(5), key(27));
            assertNotNull(gate(init, params, base, owner, refuses("#params:mint0.0"), accepts()), build + ": the Key init checks but does not read");
            var vaultCap = org.julclang.core.PlutusData.constr(0, new org.julclang.core.PlutusData.ListData(List.of(key(28))), ints(1), key(28), key(28), key(0));
            assertNotNull(gate(close, params, base, vaultCap, refuses(), accepts()), build + ": a field close does not read");
            assertNotNull(gate(init, params, base, cap, accepts(), refuses()), build + ": I2");
            assertNotNull(gate(close, params, base, payee, accepts(), refuses("#params:spend1.0")), build + ": I2, JuLC with the key");
            // An edit every step passes (a trailing field, the tag: no field read changes): no position.
            var trailing = org.julclang.core.PlutusData.constr(0, ints(5), key(28), ints(0));
            assertNotNull(gate(init, params, base, trailing, refuses(), accepts()), build + ": an edit the decode passes");
            // Both refuse alike: no problem; class 1 has no crossed case.
            assertNull(gate(close, params, base, payee, refuses("#params:spend1.0"), refuses("#params:spend1.0")));
            assertNotNull(gate(init, params, base, cap, refuses(), refuses("Go: x")), build + ": no crossed case at class 1");
            // The redeemer's and an output datum's vectors stay at no position, on the arm that reads params too.
            assertNotNull(gate(init, "redeemer: under constructor 1", base, base, refuses(), accepts()));
            assertNotNull(gate(init, "output 0 datum: [0] under constructor 1", base, base, refuses(), accepts()));
        }
        // Transitions that differ between the builds: a problem, never a guess (an equal refusal needs no position).
        var differs = new AikenLeg.IllTypedArm(mint0, () -> ALL, org.julclang.state.testkit.LedgerShape.Mintable.NONE,
                new AikenLeg.ParamsEntry(capped.get("mint0"), cappedGood, "default", "the transitions module x differs"));
        String d = gate(differs, params, base, ints(0), refuses(), accepts());
        assertTrue(d != null && d.contains("not computable"), String.valueOf(d));
        assertNull(gate(differs, params, base, ints(0), refuses(), refuses()));
        // A method that reads no params field and checks none (no plan), the unresolved arm, no params: no position.
        var none = new AikenLeg.IllTypedArm(mint0, () -> ALL, org.julclang.state.testkit.LedgerShape.Mintable.NONE,
                new AikenLeg.ParamsEntry(List.of(), cappedGood, "default", null));
        assertNotNull(gate(none, params, base, ints(0), refuses(), accepts()), "a method reading no params");
        assertNull(AikenLeg.paramsPosition(new AikenLeg.IllTypedArm(org.julclang.state.testkit.RawArm.NONE, () -> ALL,
                org.julclang.state.testkit.LedgerShape.Mintable.NONE, new AikenLeg.ParamsEntry(capped.get("mint0"), cappedGood, "default", null)), ints(0)));
        assertNull(AikenLeg.paramsPosition(new AikenLeg.IllTypedArm(mint0, () -> ALL, org.julclang.state.testkit.LedgerShape.Mintable.NONE), ints(0)));
    }

    /**
     * #253 r7 C-params: the arms whose method reads a params field come from the lowering's IR (the Aiken emitter's own
     * condition for the entry decode), never from verdicts. The seed-04 shape (an init reading params.cap only on one
     * branch) has its init's key; an action reading none has none; examples/dsl's StakedVault (an init reading no params
     * field; close and collect reading params.payee) and Stash (an init reading params.v and params.h).
     */
    @org.junit.jupiter.api.Test
    void cParams_theArmsThatReadParams_comeFromTheIr() throws Exception {
        var keys = org.julclang.state.dsl.v2.JscV2.aikenParamsEntryKeys(org.julclang.state.dsl.v2.JscV2.lower(CAPPED, "Capped.jsc").irJson());
        assertEquals(java.util.Map.of("mint0", java.util.Set.of("#params:mint0.0")), keys);
        var dsl = java.nio.file.Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl");
        var vault = org.julclang.state.dsl.v2.JscV2.aikenParamsEntryKeys(org.julclang.state.dsl.v2.JscV2.lower(
                java.nio.file.Files.readString(dsl.resolve("StakedVault.jsc")), "StakedVault.jsc").irJson());
        assertFalse(vault.containsKey("mint0"), "StakedVault's init reads no params field: " + vault);
        assertEquals(java.util.Set.of("#params:spend1.0"), vault.get("spend1"), vault.toString());
        assertEquals(java.util.Set.of("#params:withdraw0.0"), vault.get("withdraw0"), vault.toString());
        var stash = org.julclang.state.dsl.v2.JscV2.aikenParamsEntryKeys(org.julclang.state.dsl.v2.JscV2.lower(
                java.nio.file.Files.readString(dsl.resolve("Stash.jsc")), "Stash.jsc").irJson());
        assertEquals(java.util.Map.of("mint0", java.util.Set.of("#params:mint0.0")), stash);
    }

    /**
     * #262 r4 C328 (Codex): an order-dependent edit's disagreement is a rule-8 problem where it is found, never only an
     * aggregate list's. Judged: Aiken accepting alone (a STOP), refusing alone, both accepting with other complete traces,
     * both refusing with other ones; equal verdicts and traces are none. Then a saved plan replayed through the five-way
     * gate with its edits forced order-dependent ({@link AikenLeg#UNPAIRED_FORCED}): each disagreement, in both verdict
     * directions, fails the plan's own gate; agreement passes it.
     */
    @org.junit.jupiter.api.Test
    void anOrderDependentEditsDisagreement_failsThePlansGate_inBothDirections() throws Exception {
        assertTrue(AikenLeg.unpairedJudged("C SPEND #0 [inputs: x]", accepts(), refuses("Go: x")).startsWith("STOP: "), "Aiken accepts alone");
        assertNotNull(AikenLeg.unpairedJudged("C SPEND #0 [inputs: x]", refuses(), accepts()), "Aiken refuses alone");
        assertNotNull(AikenLeg.unpairedJudged("C SPEND #0 [inputs: x]", accepts("a"), accepts("b")), "both accept, other traces");
        assertNotNull(AikenLeg.unpairedJudged("C SPEND #0 [inputs: x]", refuses("Go: x"), refuses("Go: y")), "both refuse, other traces");
        assertNull(AikenLeg.unpairedJudged("C SPEND #0 [inputs: x]", accepts("a"), accepts("a")));
        assertNull(AikenLeg.unpairedJudged("C SPEND #0 [inputs: x]", refuses("Go: x"), refuses("Go: x")));
        // Outside a plan, the leg's own list (RAW_PROBLEMS, which every fixed leg asserts empty) gets it.
        var plan = new AikenLeg.PlanRaw();
        AikenLeg.PLAN_RAW.set(plan);
        try {
            AikenLeg.rawProblem(AikenLeg.unpairedJudged("C SPEND #0 [inputs: x]", accepts(), refuses()));
        } finally {
            AikenLeg.PLAN_RAW.remove();
        }
        assertEquals(1, plan.problems.size(), "into the plan's own problems");
        org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> FiveWayFuzzTest.gate(new org.julclang.state.testkit.Untranslated(), plan));

        // A saved plan, replayed through the five-way gate.
        org.junit.jupiter.api.Assumptions.assumeFalse(GeneratedContracts.AIKEN_OFF, "the five-way Aiken leg is off (joust.aiken.fiveway=false)");
        org.junit.jupiter.api.Assumptions.assumeTrue(AikenTestCompiler.find() != null, "no pinned Aiken compiler (under required, find() fails)");
        org.junit.jupiter.api.Assumptions.assumeTrue(AikenLeg.RAW, "rule 8 is off");
        // A saved plan whose accepted contexts reach rule 8 (its arms' raw edits classified).
        var p = PlanCodec.read(Files.readString(DIR.resolve("open-action-unsigned.plan")));
        assertNotNull(GeneratedContracts.built(p).aikenProgram(), "the saved plan has the Aiken leg");
        var cases = new java.util.LinkedHashMap<String, org.julclang.vm.EvalResult[]>();
        cases.put("Aiken accepts alone", new org.julclang.vm.EvalResult[]{accepts(), refuses("Go: x")});
        cases.put("Aiken refuses alone", new org.julclang.vm.EvalResult[]{refuses(), accepts()});
        cases.put("both accept, other traces", new org.julclang.vm.EvalResult[]{accepts("a"), accepts("b")});
        cases.put("both refuse, other traces", new org.julclang.vm.EvalResult[]{refuses("Go: x"), refuses("Go: y")});
        List<String> before = List.copyOf(AikenLeg.RAW_PROBLEMS);
        List<Path> reproducers = reproducers();
        FiveWayFuzzTest.NO_REPRODUCER.set(true);
        try {
            for (var c : cases.entrySet()) {
                AikenLeg.UNPAIRED_FORCED.set(c.getValue());
                Throwable thrown;
                // Rule 8 runs once per generated program and arm (RAW_DONE): each replay takes the plan's arms again.
                retake();
                try {
                    thrown = org.junit.jupiter.api.Assertions.assertThrows(Throwable.class, () -> FiveWayFuzzTest.run(p, new org.julclang.state.testkit.Untranslated()),
                            c.getKey() + ": the plan's gate fails");
                } finally {
                    AikenLeg.UNPAIRED_FORCED.remove();
                }
                assertTrue(String.valueOf(thrown.getMessage()).contains("unpaired"), c.getKey() + ": " + thrown.getMessage());
            }
            AikenLeg.UNPAIRED_FORCED.set(new org.julclang.vm.EvalResult[]{refuses("Go: x"), refuses("Go: x")});
            retake();
            long classified = AikenLeg.RAW_CLASSIFIED.get();
            try {
                FiveWayFuzzTest.run(p, new org.julclang.state.testkit.Untranslated());   // agreement: the gate passes
            } finally {
                AikenLeg.UNPAIRED_FORCED.remove();
            }
            assertTrue(AikenLeg.RAW_CLASSIFIED.get() > classified, "the replay reached rule 8 (its edits forced order-dependent)");
        } finally {
            FiveWayFuzzTest.NO_REPRODUCER.remove();
            AikenLeg.RAW_DONE.addAll(RETAKEN);
            RETAKEN.clear();
            // The deliberate problems are this test's: the five-way report's list is restored.
            synchronized (AikenLeg.RAW_PROBLEMS) {
                AikenLeg.RAW_PROBLEMS.clear();
                AikenLeg.RAW_PROBLEMS.addAll(before);
            }
        }
        assertEquals(reproducers, reproducers(), "the deliberate failures wrote no reproducer under build/fuzz");
    }

    /** The generated programs' arms {@link #retake} released, restored after the test. */
    static final java.util.Set<String> RETAKEN = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Releases every generated program's taken arm (RAW_DONE), so that a replay of a saved plan reaches rule 8 again. */
    static void retake() {
        for (String arm : List.copyOf(AikenLeg.RAW_DONE)) {
            if (arm.startsWith(AikenLeg.GENERATED) && AikenLeg.RAW_DONE.remove(arm)) RETAKEN.add(arm);
        }
    }

    static java.util.Map<String, long[]> deepCopy(java.util.Map<String, long[]> m) {
        var out = new java.util.HashMap<String, long[]>();
        m.forEach((k, v) -> out.put(k, v.clone()));
        return out;
    }

    /** A throwable whose description fails: getMessage (and so toString) throws (#234 r15 C196). */
    static final class Undescribable extends AssertionError {
        @Override
        public String getMessage() {
            throw new IllegalStateException("toString fails");
        }

        @Override
        public String toString() {
            return getMessage();
        }
    }

    /** A VirtualMachineError whose description fails too. */
    static final class UndescribableVm extends InternalError {
        @Override
        public String getMessage() {
            throw new IllegalStateException("toString fails");
        }
    }

    /**
     * #234 r15 C196-C198 (on M2), through a saved plan in a mutation run (the mutant: the unmutated scripts): an observation
     * that fails inside the observer's processing (the second observed context's edit throws a throwable whose
     * description fails) never completes, so the run is not evidence (never a kill), its failure recorded as the constant
     * description and never escaping into the plan; a VirtualMachineError is rethrown, the original. A run is evidence
     * only complete and without a failed test.
     */
    @org.junit.jupiter.api.Test
    void aMutationRunsObservationThatFails_isNeverEvidence_evenUndescribable() throws Exception {
        var errors = new java.util.ArrayList<String>();
        var fatal = new UndescribableVm();
        assertSame(fatal, assertThrows(UndescribableVm.class, () -> AikenLeg.failed(errors, fatal, () -> "the boundary")));
        assertEquals(List.of(AikenLeg.UNDESCRIBED), errors, "recorded before the original is rethrown");
        var raw = new AikenLeg.Mutant(java.util.Map.of());
        raw.rawPending().add(() -> { throw new Undescribable(); });
        raw.runRaw();
        assertFalse(raw.complete(), "rule 8's deferred edits: the failed set never completed");
        var clean = new AikenLeg.Mutant(java.util.Map.of());
        assertTrue(AikenLegMutants.evidence(clean, List.of()));
        assertFalse(AikenLegMutants.evidence(clean, List.of("a test failed after its own verdict difference with a StackOverflowError")));
        for (Path path : plans().toList()) {
            // An over-limit fixture has no leg, and building it here would count it in the tally that
            // savedCasesAgreeOnAllFiveLegs reads for that plan (GeneratedContracts counts an over-limit program once).
            if (path.getFileName().toString().contains("over-script-limit")) continue;
            var p = PlanCodec.read(Files.readString(path));
            String program;
            try {
                program = GeneratedContracts.built(p).aikenProgram();
            } catch (GeneratedContracts.OverScriptLimit | GeneratedContracts.BuildFailure e) {
                continue;
            }
            if (program == null) continue;
            boolean ran = true;
            // The VirtualMachineError here is describable (the plan's own reporting renders what escapes it); an
            // undescribable one is checked at the boundary itself below.
            for (Throwable injected : List.<Throwable>of(new Undescribable(), new InternalError("injected"))) {
                var mutant = new AikenLeg.Mutant(java.util.Map.of());
                var seen = new java.util.concurrent.atomic.AtomicInteger();
                AikenLeg.TAMPER.set(ctx -> {
                    if (seen.incrementAndGet() != 2) return ctx;
                    if (injected instanceof Error e) throw e;
                    throw (RuntimeException) injected;
                });
                AikenLeg.MUTANT.set(mutant);
                Throwable escaped = null;
                try {
                    FiveWayFuzzTest.run(p, new org.julclang.state.testkit.Untranslated());
                } catch (Throwable t) {
                    escaped = t;
                } finally {
                    AikenLeg.TAMPER.remove();
                    AikenLeg.MUTANT.remove();
                }
                if (seen.get() < 2) {   // a plan of one observation: try the next
                    ran = false;
                    break;
                }
                boolean same = false;
                for (Throwable t = escaped; t != null && !same; t = t.getCause()) same = t == injected;
                if (injected instanceof VirtualMachineError) assertTrue(same, path + ": the original VirtualMachineError, rethrown");
                else assertFalse(same, path + ": the observer's failure escaped into the plan");
                assertEquals(1, mutant.observerErrors().size(), path.toString());
                if (injected instanceof Undescribable) assertEquals(List.of(AikenLeg.UNDESCRIBED), mutant.observerErrors(), path.toString());
                assertEquals(mutant.started().get() - 1, mutant.completed().get(), path + ": the failed observation never completed");
                assertTrue(mutant.uncompared());
                assertFalse(AikenLegMutants.evidence(mutant, List.of()), "never evidence, never a kill");
            }
            if (ran) return;
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(AikenTestCompiler.REQUIRED, "no Aiken compiler: no saved plan has the leg");
        fail("no saved plan with the Aiken leg and two observed contexts");
    }

    @ParameterizedTest
    @MethodSource("plans")
    void savedCasesAgreeOnAllFiveLegs(Path plan) throws Exception {
        var p = PlanCodec.read(Files.readString(plan));
        assertEquals(PlanCodec.write(p), PlanCodec.write(PlanCodec.read(PlanCodec.write(p))), "the plan reads back as itself");
        boolean aikenOverPlan = plan.getFileName().toString().startsWith("aiken-over-script-limit");
        boolean leg = !GeneratedContracts.AIKEN_OFF && AikenTestCompiler.find() != null;
        String key = GeneratedContracts.populationKey(p);
        if (aikenOverPlan) {
            // #279 review (Codex F13, F14): the over-limit ceilings' population is admitted only through built(). Before this
            // program's first admission (no other test builds it), a direct build() of it leaves it out of POPULATION;
            // run() below admits it, with its Aiken outcome exactly when the leg runs.
            synchronized (GeneratedContracts.class) {   // built() holds this lock: no admission in between
                assertFalse(GeneratedContracts.POPULATION.contains(key), plan + " was admitted before its replay");
                long total = GeneratedContracts.POPULATION.total(), aikenOverCount = GeneratedContracts.POPULATION.aikenOver();
                var direct = GeneratedContracts.build(p);
                assertEquals(leg, direct.aikenOverScriptLimit(), plan + ": the direct build's own outcome");
                assertFalse(GeneratedContracts.POPULATION.contains(key), plan + ": a direct build entered the ceilings' population");
                assertEquals(List.of(total, aikenOverCount), List.of(GeneratedContracts.POPULATION.total(),
                        GeneratedContracts.POPULATION.aikenOver()), plan + ": a direct build changed the ceilings' counts");
            }
        }
        // Read after the direct build, which counts its own Aiken outcome in the tally: the replay's must add one more.
        long over = FiveWayFuzzTest.TALLY.counts.getOrDefault(FiveWayFuzzTest.OVER_SCRIPT_LIMIT, 0L);
        long aikenOver = FiveWayFuzzTest.TALLY.counts.getOrDefault(FiveWayFuzzTest.AIKEN_OVER_SCRIPT_LIMIT, 0L);
        long validator = FiveWayFuzzTest.TALLY.counts.getOrDefault("legs: validator", 0L);
        FiveWayFuzzTest.run(p);
        // aiken-over-script-limit-*.plan (JuLC 0.1.0-pre24): a program whose JuLC script fits the reference-script limit and
        // whose Aiken script does not (ADR-0026 D7). It must run its four legs and the JuLC validator, and its Aiken leg
        // must be counted as over the limit, not fail the build or pass by running nothing for another reason.
        // #279 review F1: the Aiken half only where the leg runs (a pinned compiler, not -Djoust.aiken.fiveway=false); under
        // joust.aiken.required the compiler is found or the run fails, so there it is always checked.
        if (aikenOverPlan) {
            assertEquals(over, (long) FiveWayFuzzTest.TALLY.counts.getOrDefault(FiveWayFuzzTest.OVER_SCRIPT_LIMIT, 0L),
                    plan + "'s JuLC script is over the reference-script limit");
            assertTrue(GeneratedContracts.POPULATION.contains(key), plan + ": built() did not admit it");
            assertEquals(leg, GeneratedContracts.POPULATION.isAikenOver(key), plan + ": built() admitted it with another Aiken outcome");
            assertEquals(aikenOver + (leg ? 1 : 0), (long) FiveWayFuzzTest.TALLY.counts.getOrDefault(FiveWayFuzzTest.AIKEN_OVER_SCRIPT_LIMIT, 0L),
                    plan + (leg ? "'s Aiken script is no longer over the reference-script limit" : ": counted without the Aiken leg"));
            if (leg) assertTrue(GeneratedContracts.AIKEN_OVER_SCRIPT_LIMIT.contains(GeneratedContracts.aikenProgram(p)),
                    plan + ": its own program is the one counted");
            // #279 review F4: its JuLC validator ran (the program was deployed and evaluated, not skipped).
            assertTrue(FiveWayFuzzTest.TALLY.counts.getOrDefault("legs: validator", 0L) > validator, plan + ": the JuLC validator never ran");
        }
        // over-script-limit-*.plan: a program the runtime must refuse as too large, which the target must count and skip
        // (not pass by running nothing for another reason).
        if (plan.getFileName().toString().startsWith("over-script-limit")) {
            assertEquals(over + 1, (long) FiveWayFuzzTest.TALLY.counts.getOrDefault(FiveWayFuzzTest.OVER_SCRIPT_LIMIT, 0L),
                    plan + " is no longer over the reference-script limit");
        }
    }
}
