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
     * #242 r10 C167, through the saved-case path ({@link FiveWayFuzzTest#run}, no {@code @AfterAll} report): a saved plan
     * with the Aiken leg whose first observed context is translated (compared) and whose second the retargeting refuses (a
     * script info of an unknown constructor) fails the plan, with the refused context recorded once; the aggregate record
     * here is the test's own, so the five-way report is untouched.
     */
    @org.junit.jupiter.api.Test
    void aSavedPlanWithARefusedContext_fails_evenWithAnotherCompared() throws Exception {
        for (Path path : plans().toList()) {
            var p = PlanCodec.read(Files.readString(path));
            String program;
            try {
                program = GeneratedContracts.built(p).aikenProgram();
            } catch (GeneratedContracts.OverScriptLimit | GeneratedContracts.BuildFailure e) {
                continue;
            }
            if (program == null) continue;
            var seen = new java.util.concurrent.atomic.AtomicInteger();
            AikenLeg.TAMPER.set(ctx -> {
                if (seen.incrementAndGet() != 2) return ctx;
                var sc = (org.julclang.core.PlutusData.ConstrData) ctx;
                return new org.julclang.core.PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1),
                        new org.julclang.core.PlutusData.ConstrData(99, List.of())));
            });
            var record = new org.julclang.state.testkit.Untranslated();
            int[] before = AikenLeg.paired(program);
            Throwable thrown;
            try {
                thrown = assertThrows(Throwable.class, () -> FiveWayFuzzTest.run(p, record));
            } catch (AssertionError ranClean) {
                if (seen.get() < 2) continue;   // a plan of one observation: no second context to refuse
                throw ranClean;
            } finally {
                AikenLeg.TAMPER.remove();
            }
            assertTrue(seen.get() >= 2, path + ": two contexts observed");
            assertEquals(1, record.size(), path + ": the refused context recorded once: " + record.all());
            assertTrue(record.all().get(0).reason().contains("malformed"), record.all().get(0).toString());
            assertTrue(AikenLeg.paired(program)[0] > before[0], path + ": the first context was compared");
            assertTrue(String.valueOf(thrown.getMessage()).contains("could not compare"), String.valueOf(thrown.getMessage()));
            return;
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(AikenTestCompiler.REQUIRED, "no Aiken compiler: no saved plan has the leg");
        fail("no saved plan with the Aiken leg and two observed contexts");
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
