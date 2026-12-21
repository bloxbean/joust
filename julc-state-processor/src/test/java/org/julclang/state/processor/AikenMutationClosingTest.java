package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #244 r6 C70, ADR-0026 D10 rule 8: the closing step of the mutation runs. A fixture's mutation run ({@code @AfterAll})
 * consumes the vectors recorded by then; suites that run later can record more on another build of the same validator
 * (AikenSpendBoundaryM3Test rebuilds Pool; the raw-context gate edits its contexts). This class runs last
 * ({@link AikenClosingLast}, junit-platform.properties): for every validator with a mutation run, each vector recorded
 * on any build of it, params included, must be among those its mutation runs consumed; when some were recorded later,
 * the validator's mutation runs (its fixture's {@code @AfterAll}) run again on every vector, with all their assertions.
 * After its closing step a validator takes no new vector (the test recording one fails), and once the closing step has
 * begun no validator takes its first mutation run (#244 r8 C102), so the check holds whatever the class order.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AikenMutationClosingTest {

    private static final String PROBE = "t.aiken.ClosingProbeValidator";

    /**
     * #244 r8 V115: the replays re-run each fixture's mutation runs (every mutant on every vector), which took 452 s on 16
     * cores beside two other builds, against the module's 10-minute default ({@code junit.jupiter.execution.timeout.default},
     * build.gradle). This method has its own 60 minutes, for smaller runners. A timeout fails the test: the closing step
     * fails closed (no validator is reported closed unless its checks all ran). Each validator's line carries its time.
     */
    @Test
    @Order(1)
    @org.junit.jupiter.api.Timeout(value = 60, unit = java.util.concurrent.TimeUnit.MINUTES)
    void everyRecordedVector_isConsumedByAMutationRun() throws Exception {
        // #244 r9: without the pinned compiler (not required) no mutation run ran: the closing step skips, as they did;
        // required and missing, this fails.
        AikenTestSupport.aiken();
        // #244 r8 C102: from here on, no validator takes its first mutation run (it would never be closed).
        AikenMutants.closingBegins();
        var failures = new java.util.ArrayList<String>();
        for (String v : AikenMutants.owned()) {
            if (v.equals(PROBE)) continue;
            try {
                long t0 = System.nanoTime();
                String line = AikenMutants.close(v, true);
                System.out.println("D10 closing: " + line + " (" + (System.nanoTime() - t0) / 1_000_000_000L + " s)");
            } catch (AssertionError e) {
                failures.add(e.getMessage());
            }
            System.out.println("D10 closing: " + v + " recorded by " + String.join(", ", AikenMutants.recorders(v)));
        }
        for (String v : AikenMutants.unowned()) {
            // #244 r10: CI shards this suite; a mutation-tested validator's vectors recorded in a JVM without its mutation
            // runs would escape them (its recorders belong in its fixture's shard, .github/ci/processor-aiken-shards.txt).
            if (AikenMutants.strays(List.of(v)).contains(v)) {
                failures.add(v + ": vectors recorded (by " + String.join(", ", AikenMutants.recorders(v)) + ") in a test JVM without its"
                        + " mutation runs: run its recorders with its fixture (D10 rule 8)");
            } else {
                System.out.println("D10 closing: " + v + ": vectors, no mutation run in this module");
            }
        }
        assertEquals(List.of(), failures, "the closing step");
    }

    /**
     * #244 r7 (#245 C90's class): a mutant run with a kill on one vector and a broken verdict on another (the validator
     * accepts, the dropped conjunct refuses) is not a kill: the broken run is recorded, whatever the vector order.
     * #244 r8 C100: the same holds for every kind guard, checked on the real kind points of this run's validators: only
     * the forward verdict (the validator refuses, the mutant accepts) kills, and the reverse one is broken.
     */
    @Test
    @Order(3)
    void aBrokenVerdict_beside_aKill_isRecorded() {
        var broken = new java.util.ArrayList<String>();
        assertTrue(AikenMutants.killed("spend:X: ok__1", List.of(false, true), new boolean[]{true, false}, broken));
        assertEquals(1, broken.size(), broken.toString());
        broken.clear();
        assertTrue(AikenMutants.killed("spend:X: ok__1", List.of(true, false), new boolean[]{false, true}, broken));
        assertEquals(1, broken.size(), broken.toString());
        broken.clear();
        assertTrue(!AikenMutants.killed("spend:X: ok__1", List.of(true, false), new boolean[]{true, false}, broken));
        assertTrue(broken.isEmpty());
        var kinds = new java.util.ArrayList<String>();
        for (String v : AikenMutants.owned()) for (String p : AikenMutants.points(v)) if (p.startsWith("kind:")) kinds.add(p);
        if (kinds.isEmpty()) {
            // #244 r10: no fixture with mutation runs in this JVM (CI's shard `rest`): its kind points are checked in the
            // shards of their fixtures (check-processor-aiken.py requires this line, N > 0, wherever a validator closed).
            System.out.println("D10 closing: no mutation fixture in this test JVM, so no kind point to check here");
            return;
        }
        for (String kind : kinds) {
            // Forward: the kill.
            broken.clear();
            assertTrue(AikenMutants.killed(kind, List.of(false), new boolean[]{true}, broken), kind);
            assertTrue(broken.isEmpty(), broken.toString());
            // Reverse alone: no kill, and broken.
            assertTrue(!AikenMutants.killed(kind, List.of(true), new boolean[]{false}, broken), kind);
            assertEquals(1, broken.size(), broken.toString());
            // Beside a kill, either order: still broken.
            broken.clear();
            AikenMutants.killed(kind, List.of(true, false), new boolean[]{false, true}, broken);
            AikenMutants.killed(kind, List.of(false, true), new boolean[]{true, false}, broken);
            assertEquals(2, broken.size(), broken.toString());
        }
        System.out.println("D10 closing: " + kinds.size() + " kind points, the reverse verdict broken on each");
    }

    /**
     * #244 r10: the shard guard. A mutation-tested validator with vectors and no mutation run in the JVM is a stray (its
     * recorders ran in another shard than its fixture); a validator no fixture mutation-tests is not. Recorders are the
     * outermost test class on the recording thread's stack.
     */
    @Test
    @Order(6)
    void aMutationTestedValidator_recordedWithoutItsFixture_isAStray() {
        assertEquals(List.of("t.aiken.PoolValidator", "t.aiken.RegistryValidator"),
                AikenMutants.strays(List.of("t.aiken.RegistryValidator", "t.aiken.JarValidator", "t.aiken.PoolValidator", "t.m3.RegistryValidator")));
        assertEquals(12, AikenMutants.MUTATED.size());
        assertEquals("AikenMutationClosingTest", AikenMutants.recorder());
    }

    /**
     * #244 r8 V117: the inventory marks only the lines a mutant changes. A mutant changing two lines far apart (Desk's
     * settlement calls: the call, and {@code held_instance} renamed to {@code _}) leaves the check sites between unmarked.
     */
    @Test
    @Order(5)
    void theInventory_marksOnlyTheChangedLines() {
        String[] base = {"fn v() {", "  expect held_instance = x", "  let ok__1 = a", "  debug.check(b)", "  j__settle(c)", "}"};
        String[] mutant = {"fn v() {", "  expect _ = x", "  let ok__1 = a", "  debug.check(b)", "  j__settle(True)", "}"};
        assertEquals(List.of(1, 4), AikenMutants.changedLines(base, mutant, 1, 1));
        // A conjunct replaced by one line, a line deleted, a line inserted.
        assertEquals(List.of(2, 3), AikenMutants.changedLines(base, new String[]{"fn v() {", "  expect held_instance = x", "  True",
                "  j__settle(c)", "}"}, 2, 2));
        assertEquals(List.of(3), AikenMutants.changedLines(base, new String[]{"fn v() {", "  expect held_instance = x", "  let ok__1 = a",
                "  j__settle(c)", "}"}, 3, 2));
        assertEquals(List.of(), AikenMutants.changedLines(base, new String[]{"fn v() {", "  expect held_instance = x", "  let ok__1 = a",
                "  trace @\"t\"", "  debug.check(b)", "  j__settle(c)", "}"}, 3, 3));
    }

    /**
     * #244 r8 C102: once the closing step has begun, a validator's first mutation run fails (it has no owner, so it would
     * never be closed and its vectors would escape reconciliation); a validator owned before closing may still re-run.
     */
    @Test
    @Order(4)
    void aFirstMutationRun_afterClosingBegins_fails() {
        AikenMutants.forget(PROBE);
        boolean was = AikenMutants.closing(true);
        try {
            Program first = Program.plutusV3(Term.error());
            AikenMutants.named(first, PROBE);
            AikenMutants.recordRaw(first, PlutusData.integer(1), PlutusData.integer(10), "probe edit 1");
            // No owner when closing begins: the first registration fails.
            AssertionError late = assertThrows(AssertionError.class,
                    () -> AikenMutants.consumed(PROBE, AikenMutants.vectors(first), "probe run", () -> {}));
            assertTrue(late.getMessage().contains("first mutation run (probe run) came after the closing step began"), late.getMessage());
            assertTrue(!AikenMutants.owned().contains(PROBE));
            // Owned before closing: its replay registers again.
            AikenMutants.closing(false);
            AikenMutants.consumed(PROBE, AikenMutants.vectors(first), "probe run", () -> {});
            AikenMutants.closing(true);
            AikenMutants.consumed(PROBE, AikenMutants.vectors(first), "probe run", () -> {});
            assertTrue(AikenMutants.owned().contains(PROBE));
        } finally {
            AikenMutants.closing(was);
            AikenMutants.forget(PROBE);
        }
    }

    /**
     * The regression: a fresh vector recorded through a second build of a validator after its mutation run's snapshot
     * fails the closing step unless a mutation run consumes it, and a validator closed takes no new vector.
     */
    @Test
    @Order(2)
    void aVectorRecordedLater_throughASecondBuild_mustBeConsumed() throws Exception {
        AikenMutants.forget(PROBE);
        // The probe's mutation runs are first runs: this regression runs as before the closing step.
        boolean was = AikenMutants.closing(false);
        try {
            Program first = Program.plutusV3(Term.error()), second = Program.plutusV3(Term.error());
            AikenMutants.named(first, PROBE);
            AikenMutants.named(second, PROBE);
            PlutusData params = PlutusData.integer(1);
            AikenMutants.recordRaw(first, params, PlutusData.integer(10), "probe edit 1");
            // The fixture's mutation run: it consumes the vectors recorded by then.
            AtomicInteger replays = new AtomicInteger();
            AikenMutants.consumed(PROBE, AikenMutants.vectors(first), "probe run", replays::incrementAndGet);
            assertTrue(AikenMutants.close(PROBE, false).contains("1 vectors recorded, all consumed"));
            AikenMutants.forget(PROBE);

            AikenMutants.named(first, PROBE);
            AikenMutants.named(second, PROBE);
            AikenMutants.recordRaw(first, params, PlutusData.integer(10), "probe edit 1");
            AikenMutants.consumed(PROBE, AikenMutants.vectors(first), "probe run", replays::incrementAndGet);
            // A later suite, on another build of the same validator: the same context with other params is a new vector.
            AikenMutants.recordRaw(second, PlutusData.integer(2), PlutusData.integer(10), "probe edit 2");
            AssertionError unconsumed = assertThrows(AssertionError.class, () -> AikenMutants.close(PROBE, false));
            assertTrue(unconsumed.getMessage().contains("1 vectors recorded after its mutation runs (probe run) and not consumed"),
                    unconsumed.getMessage());
            // A replay that consumes nothing more does not close it either.
            AssertionError idle = assertThrows(AssertionError.class, () -> AikenMutants.close(PROBE, true));
            assertTrue(idle.getMessage().contains("still not consumed after replaying probe run"), idle.getMessage());
            assertEquals(1, replays.get());
            // A replay that runs the mutation run on every vector recorded closes it.
            AikenMutants.forget(PROBE);
            AikenMutants.named(first, PROBE);
            AikenMutants.named(second, PROBE);
            AikenMutants.recordRaw(first, params, PlutusData.integer(10), "probe edit 1");
            AikenMutants.Replay[] rerun = new AikenMutants.Replay[1];
            rerun[0] = () -> AikenMutants.consumed(PROBE, AikenMutants.vectors(second), "probe run", rerun[0]);
            AikenMutants.consumed(PROBE, AikenMutants.vectors(first), "probe run", rerun[0]);
            AikenMutants.recordRaw(second, PlutusData.integer(2), PlutusData.integer(10), "probe edit 2");
            String line = AikenMutants.close(PROBE, true);
            assertTrue(line.contains("2 vectors recorded, all consumed (1 recorded after probe run, replayed)"), line);
            // Closed: a vector recorded now, on either build, fails the test recording it.
            AssertionError late = assertThrows(AssertionError.class,
                    () -> AikenMutants.recordRaw(first, params, PlutusData.integer(11), "probe edit 3"));
            assertTrue(late.getMessage().contains("after the closing step"), late.getMessage());
            assertThrows(AssertionError.class, () -> AikenMutants.record(first, PlutusData.integer(3), PlutusData.integer(12)));
            assertThrows(AssertionError.class, () -> AikenMutants.record(second, PlutusData.integer(3), PlutusData.integer(13)));
        } finally {
            AikenMutants.closing(was);
            AikenMutants.forget(PROBE);
        }
    }
}
