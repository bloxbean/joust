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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * ADR-0026 M3c: the four- and five-way tests of the M3 contracts, run with the Aiken leg on ({@link AikenLeg#observeM3}).
 * The task {@code aikenLegM3Test} runs this class with {@code joust.aiken.leg.m3classes} set to examples:dsl-aiken-m3's
 * classes. Every context the validator leg evaluates for an M3 contract is also evaluated on its Aiken validator: the
 * verdicts must be equal, and on every refusal by both the refusal's trace (its {@code require} key or check name) must be
 * JuLC's, in the build the task runs (default, or traced with {@code -Pjoust.traces}: examples/dsl and examples:dsl-aiken-m3
 * are built alike). The per-arm budgets and both backends' script sizes are reported (ADR-0026 D7).
 * <p>
 * Twin, Jar and TwinReader have no four-way test (the scenario tests and the processor's evaluation tests cover them);
 * every other M3 contract must reach the leg with accepted and refused contexts. Rule 8's raw edits, rule 9 and the
 * mutation runs over M3 are not part of this class (deferred until #245's harness is merged).
 */
class AikenLegM3FourWayTest {

    /** The four-way test classes that build M3 contracts of examples/dsl. */
    static final List<Class<?>> CLASSES = List.of(JscV2M3a1FourWayTest.class, JscV2M3a2FourWayTest.class, JscV2M3a3FourWayTest.class,
            JscV2M3bFourWayTest.class, JscV2M3cFourWayTest.class, JscV2M3MatrixTest.class, JscV2M1cFourWayTest.class);
    /** The M3 contracts no four-way test builds. */
    static final Set<String> NO_FOUR_WAY = Set.of("Twin", "Jar", "TwinReader");
    /**
     * In the traced build only: four-way tests whose JuLC script (examples/dsl's traced build) is over the 15,000-byte bound
     * the harness holds an applied script to, so the four-way test itself cannot run (independently of the Aiken leg): the
     * test and its exact refusal. Their contracts are then not required to reach the leg in that build.
     */
    static final Map<String, String> TRACED_JULC_OVER_BOUND = Map.of("mix_aPartOfEveryMilestone()", "Mix: the applied script is ");
    static final Set<String> TRACED_NOT_REACHED = Set.of("Mix");

    @Test
    void theFourWayVectorsOfTheM3ContractsAgreeWithTheAikenValidators() {
        if (Boolean.getBoolean("joust.aiken.required")) assertTrue(AikenLeg.onM3(), "-Pjoust.aiken.required: the M3 Aiken leg must run");
        assumeTrue(AikenLeg.onM3(), "the M3 Aiken leg runs in aikenLegM3Test (joust.aiken.leg.m3classes)");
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
            public void executionFinished(TestIdentifier id, TestExecutionResult r) {
                if (id.isTest()) of(id)[switch (r.getStatus()) { case SUCCESSFUL -> 0; case FAILED -> 1; case ABORTED -> 2; }]++;
            }

            @Override
            public void executionSkipped(TestIdentifier id, String reason) {
                if (id.isTest()) of(id)[3]++;
            }
        };
        LauncherFactory.create().execute(request.build(), summary, counts);
        var s = summary.getSummary();
        var failures = new ArrayList<String>();
        boolean traces = Boolean.getBoolean("joust.aiken.leg.traces");
        var overBound = new ArrayList<String>();
        s.getFailures().forEach(f -> {
            String name = f.getTestIdentifier().getDisplayName();
            String expected = traces ? TRACED_JULC_OVER_BOUND.get(name) : null;
            if (expected != null && f.getException() instanceof org.julclang.state.runtime.JoustException e && e.getMessage().startsWith(expected)) {
                overBound.add(name + ": " + e.getMessage());
            } else {
                failures.add(name + ": " + f.getException());
            }
        });
        overBound.forEach(o -> System.out.println("[aiken leg m3]   NOT RUN in the traced build (examples/dsl's JuLC script over the bound): " + o));
        if (traces) assertEquals(TRACED_JULC_OVER_BOUND.size(), overBound.size(), "the traced build's over-bound JuLC scripts: " + overBound);
        System.out.println("[aiken leg m3] build: " + (traces ? "traced (-Pjoust.traces)" : "default") + "; " + s.getTestsSucceededCount()
                + " four-way tests passed, " + s.getTestsFailedCount() + " failed, " + s.getTestsAbortedCount() + " aborted, "
                + s.getTestsSkippedCount() + " skipped");
        perClass.forEach((c, t) -> System.out.println("[aiken leg m3]   " + c + ": " + t[0] + " passed, " + t[1] + " failed, " + t[2]
                + " aborted, " + t[3] + " skipped"));
        var covered = new TreeSet<>(AikenLeg.M3);
        covered.removeAll(NO_FOUR_WAY);
        AikenLeg.tally().forEach((c, t) -> {
            if (!AikenLeg.M3.contains(c)) return;
            int[] tr = AikenLeg.M3_TRACED.getOrDefault(c, new int[3]);
            System.out.println("[aiken leg m3]   " + c + ": " + t[0] + " contexts on both validators (" + t[1] + " accepted, " + t[2]
                    + " refused; " + t[3] + " built out of ledger order, evaluated ordered); refusals with equal keys " + tr[0]
                    + " (whole trace lists equal " + tr[1] + ", untraced on both " + tr[2] + "), mismatches "
                    + AikenLeg.MISMATCHES.stream().filter(m -> m.startsWith(c + " ")).count());
        });
        failures.forEach(f -> System.out.println("[aiken leg m3]   FAILED " + (f.length() > 1500 ? f.substring(0, 1500) + "..." : f)));
        AikenLeg.MISMATCHES.forEach(m -> System.out.println("[aiken leg m3]   MISMATCH " + m));
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        assertEquals(List.of(), failures, "four-way tests with the M3 Aiken leg on");
        assertTrue(s.getTestsSucceededCount() > 0, "no four-way test ran");
        assertEquals(0, s.getTestsAbortedCount(), "four-way tests aborted (an assumption failed): " + perClass.keySet());
        assertEquals(0, s.getTestsSkippedCount(), "four-way tests skipped");
        for (Class<?> c : CLASSES) {
            int[] t = perClass.get(c.getSimpleName());
            assertNotNull(t, c.getSimpleName() + " ran no test");
            assertTrue(t[0] > 0, c.getSimpleName() + ": no test passed");
        }
        if (traces) covered.removeAll(TRACED_NOT_REACHED);
        for (String c : covered) {
            int[] t = AikenLeg.tally().get(c);
            assertNotNull(t, c + " never reached the M3 Aiken leg");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused contexts on the Aiken leg (" + t[1] + ", " + t[2] + ")");
            assertNotNull(AikenLeg.M3_TRACED.get(c), c + ": no refusal compared by trace");
        }
        // ADR-0026 D7: the budget of each arm's largest accepted context, on both validators.
        System.out.println("[aiken leg m3] budgets (" + (traces ? "traced" : "default") + " build; per arm, the largest accepted context):");
        System.out.println("[aiken leg m3] | arm | JuLC CPU | Aiken CPU | ratio | JuLC mem | Aiken mem | ratio |");
        new TreeMap<>(AikenLeg.M3_BUDGETS).forEach((arm, b) -> System.out.printf("[aiken leg m3] | %s | %,d | %,d | %.2f | %,d | %,d | %.2f |%n",
                arm, b[0], b[1], (double) b[1] / b[0], b[2], b[3], (double) b[3] / b[2]));
    }

    /** Bytes of a deployed script: its flat program in one CBOR byte string, as a reference script holds it. */
    static int deployed(String cborHex) {
        byte[] flat = AikenLeg.unwrap(HexFormat.of().parseHex(cborHex));
        return flat.length + (flat.length < 24 ? 1 : flat.length < 256 ? 2 : flat.length < 65536 ? 3 : 5);
    }

    /**
     * ADR-0026 D7, I9: both backends' script sizes for the M3 contracts, unapplied, from the two builds' hand-off files
     * (examples/dsl's JuLC build and examples:dsl-aiken-m3's Aiken build, read by path). A default build's Aiken script must
     * fit the runtime's 15,000-byte bound, less 1,000 bytes of room for applied params when the contract has params (as
     * AikenDslCorpusTest holds the processor's corpus); a traced build is reported, not bounded.
     */
    @Test
    void sizesOnBothBackends() throws Exception {
        assumeTrue(AikenLeg.onM3(), "run by aikenLegM3Test (joust.aiken.leg.m3classes)");
        boolean traces = Boolean.getBoolean("joust.aiken.leg.traces");
        Path aiken = Path.of(AikenLeg.M3_CLASSES), julc = Path.of("../examples/dsl/build/classes/java/main");
        var json = new ObjectMapper();
        var over = new ArrayList<String>();
        System.out.println("[aiken size m3] " + (traces ? "traced" : "default") + " builds, unapplied (bytes):");
        System.out.println("[aiken size m3] | contract | params | JuLC | Aiken | Aiken / JuLC | bound |");
        for (String c : new TreeSet<>(AikenLeg.M3)) {
            String rel = "META-INF/plutus/org/julclang/state/examples/dsl/" + c + "Validator.plutus.json";
            int a = deployed(json.readTree(Files.readString(aiken.resolve(rel))).get("cborHex").asText());
            int j = deployed(json.readTree(Files.readString(julc.resolve(rel))).get("cborHex").asText());
            var xj = json.readTree(Files.readString(aiken.resolve("META-INF/joust/org.julclang.state.examples.dsl." + c + ".json"))).path("x-joust");
            boolean params = xj.has("params") && !xj.get("params").isNull();
            int bound = 15_000 - (params ? 1_000 : 0);
            System.out.printf("[aiken size m3] | %s | %s | %,d | %,d | %.2f | %,d |%n", c, params ? "yes" : "no", j, a, (double) a / j, bound);
            if (!traces && a > bound) over.add(c + ": " + a + " bytes, over " + bound);
        }
        assertEquals(List.of(), over, "default Aiken builds over their bound");
    }
}
