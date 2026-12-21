package org.julclang.state.toolchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * ADR-0026 M4b: the four- and five-way tests of the M4 contracts (BigMap state, the .jsc library Shop imports), run with
 * the Aiken leg on, as {@link AikenLegM3FourWayTest} runs M3's: the task {@code aikenLegM4Test} sets
 * {@code joust.aiken.leg.m4classes} to examples:dsl-aiken-m4's classes, so {@link AikenLeg#M3} is {@link AikenLeg#M4} in its
 * JVM. Every context the validator leg evaluates for an M4 contract is also evaluated on its Aiken validator (the
 * MapVerifier's claims renamed to the Aiken policy, {@link AikenLeg#mapClaims}): equal verdicts, and on every refusal by
 * both equal whole trace lists, with no D12 or I8 exception. The task then runs {@link AikenLegM4NativeTest}.
 */
class AikenLegM4FourWayTest {

    /** The test classes that build the M4 contracts of examples/dsl, with the attack suites of those that have one. */
    static final List<Class<?>> CLASSES = List.of(JscV2M4PointsFourWayTest.class, JscV2M1aFourWayTest.class, JscV2M1cFourWayTest.class,
            JscV2M3a2FourWayTest.class, JscV2M3a3FourWayTest.class, JscV2M3MatrixTest.class, JscV2LibraryFiveWayTest.class,
            JscV2M2cFourWayTest.class, JscV2M3a2AttackTest.class, JscV2M3a3AttackTest.class);

    @Test
    void theFourWayVectorsOfTheM4ContractsAgreeWithTheAikenValidators() {
        if (Boolean.getBoolean("joust.aiken.required")) assertTrue(AikenLeg.onM4() && AikenLeg.onM3(), "-Pjoust.aiken.required: the M4 Aiken leg must run");
        assumeTrue(AikenLeg.onM4() && AikenLeg.onM3(), "the M4 Aiken leg runs in aikenLegM4Test (joust.aiken.leg.m4classes)");
        var request = LauncherDiscoveryRequestBuilder.request();
        for (Class<?> c : CLASSES) request.selectors(selectClass(c));
        var summary = new SummaryGeneratingListener();
        var perClass = new TreeMap<String, int[]>();
        TestExecutionListener counts = new TestExecutionListener() {
            int[] of(TestIdentifier id) {
                String c = id.getSource().filter(MethodSource.class::isInstance).map(x -> ((MethodSource) x).getClassName())
                        .map(n -> n.substring(n.lastIndexOf('.') + 1)).orElse("?");
                return perClass.computeIfAbsent(c, k -> new int[4]);
            }

            @Override
            public void executionStarted(TestIdentifier id) {
                if (id.isTest()) AikenLeg.currentTest = id.getUniqueId();
            }

            @Override
            public void executionFinished(TestIdentifier id, TestExecutionResult r) {
                if (id.isTest()) of(id)[switch (r.getStatus()) { case SUCCESSFUL -> 0; case FAILED -> 1; case ABORTED -> 2; }]++;
            }

            @Override
            public void executionSkipped(TestIdentifier id, String reason) {
                if (id.isTest()) of(id)[3]++;
            }
        };
        AikenLeg.clearRecords("julc.jsonl");
        LauncherFactory.create().execute(request.build(), summary, counts);
        var observed = AikenLeg.OBSERVED.snapshot();
        var s = summary.getSummary();
        var failures = new ArrayList<String>();
        boolean traces = Boolean.getBoolean("joust.aiken.leg.traces");
        s.getFailures().forEach(f -> failures.add(f.getTestIdentifier().getDisplayName() + ": " + f.getException()));
        FourWay.OVER_BOUND.forEach((c, m) -> System.out.println("[aiken leg m4]   over the bound, evaluated for evaluation only: " + c + " (" + m[0] + ")"));
        System.out.println("[aiken leg m4] build: " + (traces ? "traced (-Pjoust.traces)" : "default") + "; " + s.getTestsSucceededCount()
                + " four-way tests passed, " + s.getTestsFailedCount() + " failed, " + s.getTestsAbortedCount() + " aborted, "
                + s.getTestsSkippedCount() + " skipped");
        perClass.forEach((c, t) -> System.out.println("[aiken leg m4]   " + c + ": " + t[0] + " passed, " + t[1] + " failed, " + t[2]
                + " aborted, " + t[3] + " skipped"));
        AikenLeg.tally().forEach((c, t) -> {
            if (!AikenLeg.M4.contains(c)) return;
            int[] tr = AikenLeg.M3_TRACED.getOrDefault(c, new int[3]);
            System.out.println("[aiken leg m4]   " + c + ": " + t[0] + " contexts on both validators (" + t[1] + " accepted, " + t[2]
                    + " refused; " + t[3] + " out of ledger order as observed, evaluated as observed); refusals with equal whole trace lists "
                    + tr[0] + " of " + t[2] + " (untraced on both " + tr[2] + "), mismatches "
                    + AikenLeg.MISMATCHES.stream().filter(m -> m.startsWith(c + " ")).count());
        });
        AikenLeg.LEG_UNTRANSLATED.forEach((c, l) -> {
            synchronized (l) {
                l.forEach(x -> System.out.println("[aiken leg m4]     UNTRANSLATED " + c + " " + x));
            }
        });
        failures.forEach(f -> System.out.println("[aiken leg m4]   FAILED " + (f.length() > 1500 ? f.substring(0, 1500) + "..." : f)));
        AikenLeg.MISMATCHES.forEach(m -> System.out.println("[aiken leg m4]   MISMATCH " + m));
        AikenLeg.BROKEN.forEach(b -> System.out.println("[aiken leg m4]   BROKEN " + b));
        System.out.println("[aiken leg m4] observations: " + observed);
        // The JuLC scripts over the reference-script bound, applied for evaluation only: in the traced build Mix, an M3
        // contract JscV2M3MatrixTest builds beside MapInbox and MapVotes (AikenLegM3FourWayTest.TRACED_OVER_BOUND); each
        // refused by the deploy path with the exact message for its size. No M4 contract, and none in the default build.
        assertEquals(traces ? AikenLegM3FourWayTest.TRACED_OVER_BOUND : Set.of(), FourWay.OVER_BOUND.keySet(),
                "the JuLC scripts over the reference-script bound");
        FourWay.OVER_BOUND.forEach((c, m) -> assertEquals(m[1], m[0], c + ": the deploy path's exact refusal"));
        // No skipped context.
        assertEquals(List.of(), AikenLeg.untranslatedProblems(AikenLeg.LEG_UNTRANSLATED, List.of()), "the contexts the M4 leg skipped (none)");
        assertTrue(observed.sound(), "the JuLC run's observations are not evidence (started, completed, failed): " + observed);
        assertEquals(List.of(), AikenLeg.BROKEN, "observer processing failures (broken runs)");
        for (String c : AikenLeg.M4) assertEquals(AikenLeg.Authorizations.NONE, AikenLeg.authorizations(c), c + " declares no authorization");
        // M4 takes no D12 or I8 exception: every refusal by both is compared by its whole trace list.
        assertEquals(List.of(), AikenLeg.REFUSE_MORE, "D12 refuse-more on the M4 leg");
        assertEquals(List.of(), AikenLeg.UNTRACED, "I8 exceptions on the M4 leg");
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        assertEquals(List.of(), failures, "four-way tests with the M4 Aiken leg on");
        assertTrue(s.getTestsSucceededCount() > 0, "no four-way test ran");
        assertEquals(0, s.getTestsAbortedCount(), "four-way tests aborted (an assumption failed): " + perClass.keySet());
        assertEquals(0, s.getContainersFailedCount(), "containers failed");
        assertEquals(0, s.getContainersAbortedCount(), "containers aborted");
        assertEquals(0, s.getTestsSkippedCount(), "four-way tests skipped");
        for (Class<?> c : CLASSES) {
            int[] t = perClass.get(c.getSimpleName());
            assertNotNull(t, c.getSimpleName() + " ran no test");
            assertTrue(t[0] > 0, c.getSimpleName() + ": no test passed");
        }
        // Every M4 contract reaches the leg with accepted and refused contexts, every refusal compared by its trace list.
        for (String c : new TreeSet<>(AikenLeg.M4)) {
            int[] t = AikenLeg.tally().get(c);
            assertNotNull(t, c + " never reached the M4 Aiken leg");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused contexts on the Aiken leg (" + t[1] + ", " + t[2] + ")");
            int[] tr = AikenLeg.M3_TRACED.get(c);
            assertNotNull(tr, c + ": no refusal compared by trace");
            assertEquals(t[2], tr[0], c + ": every refusal compared by its whole trace list");
        }
        System.out.println("[aiken leg m4] budgets (" + (traces ? "traced" : "default") + " build; per arm, each figure's maximum over the accepted contexts):");
        System.out.println("[aiken leg m4] | arm | JuLC CPU | Aiken CPU | ratio | JuLC mem | Aiken mem | ratio |");
        new TreeMap<>(AikenLeg.M3_BUDGETS).forEach((arm, b) -> System.out.printf("[aiken leg m4] | %s | %,d | %,d | %.2f | %,d | %,d | %.2f |%n",
                arm, b[0], b[1], (double) b[1] / b[0], b[2], b[3], (double) b[3] / b[2]));
        if (AikenLeg.RECORDS != null) {
            var export = AikenLeg.writeRecords("julc.jsonl", s);
            assertTrue(export.written(), "the JuLC run's records not exported: " + export.problems());
        }
    }

    /**
     * ADR-0026 D7, I9 (and the coordinator's M4 rule): both backends' script sizes for the M4 contracts, as deployed in a
     * reference script (the flat program in one CBOR byte string, {@link AikenLegM3FourWayTest#deployed}), unapplied, from
     * the two builds' hand-off files. A default build's Aiken script must fit the runtime's 15,000-byte reference-script
     * bound (the 16 KB transaction limit less room for the transaction), less 1,000 bytes for applied params when the
     * contract has params; JuLC's is reported beside it. A traced build is reported, not bounded.
     */
    @Test
    void sizesOnBothBackends() throws Exception {
        assumeTrue(AikenLeg.onM4(), "run by aikenLegM4Test (joust.aiken.leg.m4classes)");
        boolean traces = Boolean.getBoolean("joust.aiken.leg.traces");
        Path aiken = Path.of(AikenLeg.M4_CLASSES), julc = Path.of("../examples/dsl/build/classes/java/main");
        var json = new ObjectMapper();
        var over = new ArrayList<String>();
        System.out.println("[aiken size m4] " + (traces ? "traced" : "default") + " builds, unapplied, as deployed (bytes):");
        System.out.println("[aiken size m4] | contract | params | JuLC | Aiken | Aiken / JuLC | bound |");
        for (String c : new TreeSet<>(AikenLeg.M4)) {
            String rel = "META-INF/plutus/org/julclang/state/examples/dsl/" + c + "Validator.plutus.json";
            int a = AikenLegM3FourWayTest.deployed(json.readTree(Files.readString(aiken.resolve(rel))).get("cborHex").asText());
            int j = AikenLegM3FourWayTest.deployed(json.readTree(Files.readString(julc.resolve(rel))).get("cborHex").asText());
            var xj = json.readTree(Files.readString(aiken.resolve("META-INF/joust/org.julclang.state.examples.dsl." + c + ".json"))).path("x-joust");
            boolean params = xj.has("params") && !xj.get("params").isNull();
            int bound = 15_000 - (params ? 1_000 : 0);
            System.out.printf("[aiken size m4] | %s | %s | %,d | %,d | %.2f | %,d |%n", c, params ? "yes" : "no", j, a, (double) a / j, bound);
            if (!traces && a > bound) over.add(c + ": " + a + " bytes, over " + bound);
        }
        assertEquals(List.of(), over, "default Aiken builds over their bound");
    }
}
