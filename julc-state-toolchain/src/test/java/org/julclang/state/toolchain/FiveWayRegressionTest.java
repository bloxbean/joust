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
        // Every saved plan but the over-limit fixtures (never built here, C168), each with the Aiken leg where the gate admits it.
        for (Path path : plans().filter(x -> !x.getFileName().toString().startsWith("over-script-limit")).toList()) {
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

    static java.util.Map<String, long[]> deepCopy(java.util.Map<String, long[]> m) {
        var out = new java.util.HashMap<String, long[]>();
        m.forEach((k, v) -> out.put(k, v.clone()));
        return out;
    }

    @ParameterizedTest
    @MethodSource("plans")
    void savedCasesAgreeOnAllFiveLegs(Path plan) throws Exception {
        var p = PlanCodec.read(Files.readString(plan));
        assertEquals(PlanCodec.write(p), PlanCodec.write(PlanCodec.read(PlanCodec.write(p))), "the plan reads back as itself");
        long over = FiveWayFuzzTest.TALLY.counts.getOrDefault(FiveWayFuzzTest.OVER_SCRIPT_LIMIT, 0L);
        FiveWayFuzzTest.run(p);
        // over-script-limit-*.plan: a program the runtime must refuse as too large, which the target must count and skip
        // (not pass by running nothing for another reason).
        if (plan.getFileName().toString().startsWith("over-script-limit")) {
            assertEquals(over + 1, (long) FiveWayFuzzTest.TALLY.counts.getOrDefault(FiveWayFuzzTest.OVER_SCRIPT_LIMIT, 0L),
                    plan + " is no longer over the reference-script limit");
        }
    }
}
