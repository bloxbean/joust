package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * ADR-0026 M1: the four- and five-way tests of the M1 contracts, run with the Aiken leg on ({@link AikenLeg}). The task
 * {@code aikenLegTest} runs this class with {@code joust.aiken.leg.classes} set to examples:dsl-aiken's classes. Every
 * context the validator leg evaluates for Counter2, Pledges, Vectors, Vault, Escrow, Oracle or Branches is then also
 * evaluated on the Aiken validator, and the verdicts must be equal. Guards has no four-way test here; examples:dsl-aiken
 * covers it. Without the pinned Aiken compiler the task is skipped with examples:dsl-aiken, unless
 * {@code -Pjoust.aiken.required=true}.
 */
class AikenLegFourWayTest {

    /** The four-way test classes that build M1 contracts of examples/dsl. */
    static final List<Class<?>> CLASSES = List.of(JscV2FourWayTest.class, JscV2M1cFourWayTest.class, JscV2M2cFourWayTest.class,
            JscV2M1eR2BuildTest.class);
    /** The M1 contracts those classes cover (each must reach the Aiken leg). */
    static final Set<String> COVERED = Set.of("Counter2", "Pledges", "Vectors", "Vault", "Escrow", "Oracle", "Branches");

    @Test
    void theFourWayVectorsOfTheM1ContractsAgreeWithTheAikenValidators() {
        if (Boolean.getBoolean("joust.aiken.required")) assertTrue(AikenLeg.on(), "-Pjoust.aiken.required: the Aiken leg must run");
        assumeTrue(AikenLeg.on(), "the Aiken leg runs in aikenLegTest (joust.aiken.leg.classes)");
        var request = LauncherDiscoveryRequestBuilder.request();
        for (Class<?> c : CLASSES) request.selectors(selectClass(c));
        var summary = new SummaryGeneratingListener();
        // #234 review C13: per class, the tests that passed, failed, were aborted or skipped (none may be skipped or
        // aborted: a four-way test that does not run says nothing about the Aiken leg).
        var perClass = new TreeMap<String, int[]>();
        TestExecutionListener counts = new TestExecutionListener() {
            int[] of(TestIdentifier id) {
                String c = id.getSource().filter(MethodSource.class::isInstance).map(x -> ((MethodSource) x).getClassName())
                        .map(n -> n.substring(n.lastIndexOf('.') + 1)).orElse("?");
                return perClass.computeIfAbsent(c, k -> new int[4]);
            }

            @Override
            public void executionFinished(TestIdentifier id, TestExecutionResult r) {
                if (!id.isTest()) return;
                of(id)[switch (r.getStatus()) { case SUCCESSFUL -> 0; case FAILED -> 1; case ABORTED -> 2; }]++;
            }

            @Override
            public void executionSkipped(TestIdentifier id, String reason) {
                if (id.isTest()) of(id)[3]++;
            }
        };
        LauncherFactory.create().execute(request.build(), summary, counts);
        var s = summary.getSummary();
        var failures = new ArrayList<String>();
        s.getFailures().forEach(f -> failures.add(f.getTestIdentifier().getDisplayName() + ": " + f.getException()));
        System.out.println("[aiken leg] " + s.getTestsSucceededCount() + " four-way tests passed, " + s.getTestsFailedCount() + " failed, "
                + s.getTestsAbortedCount() + " aborted, " + s.getTestsSkippedCount() + " skipped");
        perClass.forEach((c, t) -> System.out.println("[aiken leg]   " + c + ": " + t[0] + " passed, " + t[1] + " failed, " + t[2] + " aborted, "
                + t[3] + " skipped"));
        AikenLeg.tally().forEach((c, t) -> System.out.println("[aiken leg]   " + c + ": " + t[0] + " contexts, each on both validators ("
                + t[1] + " accepted, " + t[2] + " refused; " + t[3] + " built out of ledger order, evaluated ordered), mismatches "
                + AikenLeg.MISMATCHES.stream().filter(m -> m.startsWith(c + " ")).count()));
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        assertEquals(List.of(), failures, "four-way tests with the Aiken leg on");
        assertTrue(s.getTestsSucceededCount() > 0, "no four-way test ran");
        assertEquals(0, s.getTestsAbortedCount(), "four-way tests aborted (an assumption failed): " + perClass.keySet());
        assertEquals(0, s.getTestsSkippedCount(), "four-way tests skipped");
        for (Class<?> c : CLASSES) {
            int[] t = perClass.get(c.getSimpleName());
            assertNotNull(t, c.getSimpleName() + " ran no test");
            assertTrue(t[0] > 0, c.getSimpleName() + ": no test passed");
        }
        for (String c : COVERED) {
            int[] t = AikenLeg.tally().get(c);
            assertNotNull(t, c + " never reached the Aiken leg");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused contexts on the Aiken leg");
        }
    }
}
