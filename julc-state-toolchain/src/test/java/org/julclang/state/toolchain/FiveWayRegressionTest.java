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
        int[] before = AikenLeg.paired(program);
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
        assertTrue(AikenLeg.paired(program)[0] > before[0], path + ": the first context was compared");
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
