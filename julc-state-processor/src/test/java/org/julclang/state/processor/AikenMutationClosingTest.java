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
 * After its closing step a validator takes no new vector (the test recording one fails), so the check holds whatever
 * the class order.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AikenMutationClosingTest {

    private static final String PROBE = "t.aiken.ClosingProbeValidator";

    @Test
    @Order(1)
    void everyRecordedVector_isConsumedByAMutationRun() throws Exception {
        var failures = new java.util.ArrayList<String>();
        for (String v : AikenMutants.owned()) {
            if (v.equals(PROBE)) continue;
            try {
                System.out.println("D10 closing: " + AikenMutants.close(v, true));
            } catch (AssertionError e) {
                failures.add(e.getMessage());
            }
        }
        for (String v : AikenMutants.unowned()) System.out.println("D10 closing: " + v + ": vectors, no mutation run in this module");
        assertEquals(List.of(), failures, "the closing step");
    }

    /**
     * #244 r7 (#245 C90's class): a mutant run with a kill on one vector and a broken verdict on another (the validator
     * accepts, the dropped conjunct refuses) is not a kill: the broken run is recorded, whatever the vector order. A kind
     * guard's reroute counts as its kill.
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
        assertTrue(AikenMutants.killed("kind:spend:X: instance.is_instance_token(id)", List.of(true), new boolean[]{false}, broken));
        assertTrue(broken.isEmpty());
    }

    /**
     * The regression: a fresh vector recorded through a second build of a validator after its mutation run's snapshot
     * fails the closing step unless a mutation run consumes it, and a validator closed takes no new vector.
     */
    @Test
    @Order(2)
    void aVectorRecordedLater_throughASecondBuild_mustBeConsumed() throws Exception {
        AikenMutants.forget(PROBE);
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
            AikenMutants.forget(PROBE);
        }
    }
}
