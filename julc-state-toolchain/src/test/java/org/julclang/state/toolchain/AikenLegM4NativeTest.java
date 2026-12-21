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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * ADR-0026 M4b: the native pass over the M4 contracts, M3c's authoritative comparison ({@link AikenLegM3NativeTest}) on
 * examples:dsl-aiken-m4's builds. The task {@code aikenLegM4NativeTest} (after {@code aikenLegM4Test}, in its own JVM)
 * runs {@link AikenLegM4FourWayTest#CLASSES} with every M4 harness the Aiken build's: each test builds its own
 * transactions (the MapVerifier's claims for the Aiken policy) and its own assertions hold the Aiken verdicts to the JVM's
 * and the interpreters'. The records are paired with the JuLC run's by test and position ({@link AikenLegM3NativeTest#pair}):
 * the same evaluations, equal verdicts, equal whole trace lists on every refusal; M4 takes no D12 or I8 exception.
 */
class AikenLegM4NativeTest {

    @Test
    @SuppressWarnings("unchecked")
    void theAikenBuildsOwnTransactions_agreeWithTheJulcRun() throws Exception {
        if (Boolean.getBoolean("joust.aiken.required")) assertTrue(AikenLeg.onM4() && AikenLeg.NATIVE, "-Pjoust.aiken.required: the M4 native pass must run");
        assumeTrue(AikenLeg.onM4() && AikenLeg.NATIVE, "the M4 native pass runs in aikenLegM4NativeTest");
        Path julcFile = Path.of(Objects.requireNonNull(AikenLeg.RECORDS, "joust.aiken.leg.records")).resolve("julc.jsonl");
        assertTrue(Files.exists(julcFile), "the JuLC run's records (aikenLegM4Test) at " + julcFile);
        var request = LauncherDiscoveryRequestBuilder.request();
        for (Class<?> c : AikenLegM4FourWayTest.CLASSES) request.selectors(selectClass(c));
        var summary = new SummaryGeneratingListener();
        var perClass = new TreeMap<String, int[]>();
        TestExecutionListener listener = new TestExecutionListener() {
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
        AikenLeg.clearRecords("aiken.jsonl");
        LauncherFactory.create().execute(request.build(), summary, listener);
        var s = summary.getSummary();
        var observed = AikenLeg.OBSERVED.snapshot();
        System.out.println("[aiken native m4] observations: " + observed);
        AikenLeg.BROKEN.forEach(b -> System.out.println("[aiken native m4]   BROKEN " + b));
        s.getFailures().forEach(f -> System.out.println("[aiken native m4]   FAILED " + f.getTestIdentifier().getUniqueId()));
        var export = AikenLeg.writeRecords("aiken.jsonl", s);
        assertTrue(export.written(), "the native run is not evidence; nothing exported or paired: " + export.problems());
        boolean traces = AikenLeg.M3_TRACES;
        var failures = new ArrayList<String>();
        s.getFailures().forEach(f -> failures.add(f.getTestIdentifier().getUniqueId() + ": " + f.getException()));

        var mapper = new ObjectMapper();
        Map<String, List<Map<String, Object>>> julc = new LinkedHashMap<>(), aiken = new LinkedHashMap<>();
        for (String line : Files.readAllLines(julcFile)) {
            if (line.isBlank()) continue;
            Map<String, Object> m = mapper.readValue(line, Map.class);
            julc.computeIfAbsent((String) m.get("test"), k -> new ArrayList<>()).add(m);
        }
        synchronized (AikenLeg.RECORDED) {
            for (var m : AikenLeg.RECORDED) aiken.computeIfAbsent((String) m.get("test"), k -> new ArrayList<>()).add(m);
        }
        var tally = new TreeMap<String, int[]>();
        var tests = new TreeSet<String>();
        tests.addAll(julc.keySet());
        tests.addAll(aiken.keySet());
        var mismatches = AikenLegM3NativeTest.pair(julc, aiken, tally);
        System.out.println("[aiken native m4] build: " + (traces ? "traced (-Pjoust.traces)" : "default") + "; " + s.getTestsSucceededCount()
                + " tests passed on the Aiken builds, " + s.getTestsFailedCount() + " failed, " + s.getTestsAbortedCount() + " aborted, "
                + s.getTestsSkippedCount() + " skipped; " + tests.size() + " tests' evaluations paired with the JuLC run");
        perClass.forEach((c, t) -> System.out.println("[aiken native m4]   " + c + ": " + t[0] + " passed, " + t[1] + " failed, " + t[2]
                + " aborted, " + t[3] + " skipped"));
        int[] total = new int[7];
        tally.forEach((c, t) -> {
            for (int i = 0; i < 7; i++) total[i] += t[i];
            System.out.println("[aiken native m4]   " + c + ": " + t[0] + " evaluations paired (" + t[1] + " accepted, " + t[2]
                    + " refused; " + t[6] + " of them malformed values); refusals with equal whole trace lists " + t[3] + " of " + t[2]
                    + " (D12 refuse-more " + t[4] + ", I8 exceptions " + t[5] + ")");
        });
        System.out.println("[aiken native m4] total: " + total[0] + " evaluations paired (" + total[1] + " accepted, " + total[2]
                + " refused; " + total[6] + " malformed values); refusals with equal whole trace lists " + total[3] + " of " + total[2]
                + " (D12 refuse-more " + total[4] + ", I8 exceptions " + total[5] + "); mismatches " + mismatches.size());
        failures.forEach(f -> System.out.println("[aiken native m4]   FAILED " + (f.length() > 1500 ? f.substring(0, 1500) + "..." : f)));
        mismatches.forEach(m -> System.out.println("[aiken native m4]   MISMATCH " + m));

        assertEquals(List.of(), mismatches, "the Aiken builds' native runs disagree with the JuLC run");
        assertEquals(List.of(), failures, "the M4 tests on the Aiken builds");
        assertEquals(0, s.getTestsAbortedCount(), "tests aborted");
        assertEquals(0, s.getContainersFailedCount(), "containers failed");
        assertEquals(0, s.getContainersAbortedCount(), "containers aborted");
        assertEquals(0, s.getTestsSkippedCount(), "tests skipped");
        assertEquals(Set.of(), AikenLeg.NATIVE_OVER_BOUND.keySet(), "the Aiken scripts over the reference-script bound");
        for (Class<?> c : AikenLegM4FourWayTest.CLASSES) {
            int[] t = perClass.get(c.getSimpleName());
            assertNotNull(t, c.getSimpleName() + " ran no test");
            assertTrue(t[0] > 0, c.getSimpleName() + ": no test passed");
        }
        for (String c : AikenLeg.M4) {
            int[] t = tally.get(c);
            assertNotNull(t, c + " never ran natively");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused native evaluations (" + t[1] + ", " + t[2] + ")");
            assertEquals(t[2], t[3], c + ": every refusal compared by its whole trace list (M4 takes no D12 or I8 exception)");
        }
        var untranslated = new TreeSet<String>();
        julc.forEach((t, l) -> l.forEach(m -> { if (Boolean.TRUE.equals(m.get("untranslated"))) untranslated.add(t + " #" + m.get("index")); }));
        assertEquals(Set.of(), untranslated, "the JuLC run's untranslated records (none on M4)");
        assertEquals(List.of(), AikenLeg.BROKEN, "observer processing failures (broken runs)");
    }
}
