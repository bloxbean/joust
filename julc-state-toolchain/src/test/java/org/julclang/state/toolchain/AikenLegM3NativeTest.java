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
 * #253 V601: the native pass, ADR-0026 M3c's authoritative verdict and trace comparison. The task
 * {@code aikenLegM3NativeTest} (run after {@code aikenLegM3Test}, in its own JVM) runs {@link AikenLegM3FourWayTest#CLASSES}
 * with {@code joust.aiken.leg.native}: every M3 harness is the Aiken build's ({@link AikenLeg#nativeHarness}), so each test
 * builds its transactions for the Aiken scripts, with nothing renamed, and its own assertions hold the Aiken verdicts to the
 * JVM's and the interpreters'. Each evaluation is recorded ({@link AikenLeg#record}: the context in ledger order, and a
 * spend's three order-relative value malformations), and the records are paired with the JuLC run's
 * ({@code aikenLegM3Test}'s {@code julc.jsonl}) by test and position:
 * <ul>
 *   <li>each test made the same evaluations, of the same purposes, in the same order;</li>
 *   <li>the verdicts are equal, except a refusal by Aiken of what JuLC accepts inside a stated D12 class
 *       ({@link AikenLeg#refuseMore}); an Aiken-only acceptance is never allowed;</li>
 *   <li>on a refusal by both, the whole trace lists are equal, except an untraced Aiken refusal inside a stated I8
 *       exception ({@link AikenLeg#untracedRefusal});</li>
 *   <li>every M3 contract has accepted and refused evaluations, and every refusal is compared.</li>
 * </ul>
 */
class AikenLegM3NativeTest {

    /**
     * In the traced build, the Aiken scripts over the reference-script bound once their params are applied (applied for
     * evaluation only; traced builds are for debugging, never deployed): Mix 15,433 bytes, Mixed 15,397, Registry 15,405.
     * In the default build, none.
     */
    static final Set<String> TRACED_OVER_BOUND = Set.of("Mix", "Mixed", "Registry");

    @Test
    @SuppressWarnings("unchecked")
    void theAikenBuildsOwnTransactions_agreeWithTheJulcRun() throws Exception {
        if (Boolean.getBoolean("joust.aiken.required")) assertTrue(AikenLeg.onM3() && AikenLeg.NATIVE, "-Pjoust.aiken.required: the native pass must run");
        assumeTrue(AikenLeg.onM3() && AikenLeg.NATIVE, "the native pass runs in aikenLegM3NativeTest");
        Path julcFile = Path.of(Objects.requireNonNull(AikenLeg.RECORDS, "joust.aiken.leg.records")).resolve("julc.jsonl");
        assertTrue(Files.exists(julcFile), "the JuLC run's records (aikenLegM3Test) at " + julcFile);
        var request = LauncherDiscoveryRequestBuilder.request();
        for (Class<?> c : AikenLegM3FourWayTest.CLASSES) request.selectors(selectClass(c));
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
        LauncherFactory.create().execute(request.build(), summary, listener);
        AikenLeg.writeRecords("aiken.jsonl");
        var s = summary.getSummary();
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
        // Per contract: evaluations, Aiken accepted, Aiken refused, refusals with equal whole trace lists, D12 refuse-more,
        // I8 exceptions, malformed-value evaluations.
        var tally = new TreeMap<String, int[]>();
        var mismatches = new ArrayList<String>();
        var tests = new TreeSet<String>();
        tests.addAll(julc.keySet());
        tests.addAll(aiken.keySet());
        for (String test : tests) {
            var js = julc.getOrDefault(test, List.of());
            var as = aiken.getOrDefault(test, List.of());
            if (js.size() != as.size()) {
                mismatches.add(test + ": the JuLC run made " + js.size() + " evaluations, the native run " + as.size());
                continue;
            }
            for (int i = 0; i < js.size(); i++) {
                var j = js.get(i);
                var a = as.get(i);
                String where = test + " #" + i + " " + a.get("contract") + " " + a.get("key");
                if (!j.get("contract").equals(a.get("contract")) || !j.get("key").equals(a.get("key"))) {
                    mismatches.add(where + ": not the same evaluation (JuLC run: " + j.get("contract") + " " + j.get("key") + ")");
                    continue;
                }
                int[] t = tally.computeIfAbsent((String) a.get("contract"), k -> new int[7]);
                t[0]++;
                if (((String) a.get("key")).contains(" / value: ")) t[6]++;
                boolean ja = (Boolean) j.get("accepted"), aa = (Boolean) a.get("accepted");
                var jt = (List<String>) j.get("traces");
                var at = (List<String>) a.get("traces");
                t[aa ? 1 : 2]++;
                if (aa && !ja) {
                    mismatches.add(where + ": the Aiken build ACCEPTS what the JuLC build refuses (JuLC traces " + jt + ")");
                } else if (!aa && ja) {
                    if (a.get("refuseMore") != null && a.get("refuseMore").equals(j.get("refuseMore"))) t[4]++;
                    else mismatches.add(where + ": the Aiken build refuses what the JuLC build accepts (Aiken traces " + at + ")");
                } else if (!aa) {
                    if (at.equals(jt)) t[3]++;
                    else if (at.isEmpty() && a.get("untraced") != null && a.get("untraced").equals(j.get("untraced"))) t[5]++;
                    else mismatches.add(where + ": both refuse, with different trace lists (Aiken " + at + ", JuLC " + jt + ")");
                }
            }
        }

        System.out.println("[aiken native m3] build: " + (traces ? "traced (-Pjoust.traces)" : "default") + "; " + s.getTestsSucceededCount()
                + " tests passed on the Aiken builds, " + s.getTestsFailedCount() + " failed, " + s.getTestsAbortedCount() + " aborted, "
                + s.getTestsSkippedCount() + " skipped; " + tests.size() + " tests' evaluations paired with the JuLC run");
        perClass.forEach((c, t) -> System.out.println("[aiken native m3]   " + c + ": " + t[0] + " passed, " + t[1] + " failed, " + t[2]
                + " aborted, " + t[3] + " skipped"));
        AikenLeg.NATIVE_OVER_BOUND.forEach((c, m) -> System.out.println("[aiken native m3]   over the bound, evaluated for evaluation only: " + c + " (" + m + ")"));
        int[] total = new int[7];
        tally.forEach((c, t) -> {
            for (int i = 0; i < 7; i++) total[i] += t[i];
            System.out.println("[aiken native m3]   " + c + ": " + t[0] + " evaluations paired (" + t[1] + " accepted, " + t[2]
                    + " refused; " + t[6] + " of them malformed values); refusals with equal whole trace lists " + t[3] + " of " + t[2]
                    + " (D12 refuse-more " + t[4] + ", I8 exceptions " + t[5] + ")");
        });
        System.out.println("[aiken native m3] total: " + total[0] + " evaluations paired (" + total[1] + " accepted, " + total[2]
                + " refused; " + total[6] + " malformed values); refusals with equal whole trace lists " + total[3] + " of " + total[2]
                + " (D12 refuse-more " + total[4] + ", I8 exceptions " + total[5] + "); mismatches " + mismatches.size());
        failures.forEach(f -> System.out.println("[aiken native m3]   FAILED " + (f.length() > 1500 ? f.substring(0, 1500) + "..." : f)));
        mismatches.forEach(m -> System.out.println("[aiken native m3]   MISMATCH " + m));

        assertEquals(List.of(), mismatches, "the Aiken builds' native runs disagree with the JuLC run");
        assertEquals(List.of(), failures, "the M3 tests on the Aiken builds");
        assertEquals(0, s.getTestsAbortedCount(), "tests aborted");
        assertEquals(0, s.getTestsSkippedCount(), "tests skipped");
        assertEquals(traces ? TRACED_OVER_BOUND : Set.of(), AikenLeg.NATIVE_OVER_BOUND.keySet(), "the Aiken scripts over the reference-script bound");
        for (Class<?> c : AikenLegM3FourWayTest.CLASSES) {
            int[] t = perClass.get(c.getSimpleName());
            assertNotNull(t, c.getSimpleName() + " ran no test");
            assertTrue(t[0] > 0, c.getSimpleName() + ": no test passed");
        }
        for (String c : AikenLeg.M3) {
            int[] t = tally.get(c);
            assertNotNull(t, c + " never ran natively");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused native evaluations (" + t[1] + ", " + t[2] + ")");
            assertEquals(t[2], t[3] + t[4] + t[5], c + ": every refusal compared by its whole trace list (or in a stated D12 class)");
        }
        assertTrue(total[6] > 0, "no malformed-value evaluation (#253 V602)");

        // The pinned M3-only support mutants (examples:dsl-aiken's AikenMutationTest exempts them by name, as no M1 contract
        // reaches them): each must be killed here, by a verdict or a trace, on the stakeSelf contracts' native contexts.
        var kills = AikenLeg.pinnedMutantKills();
        kills.forEach((id, k) -> System.out.println("[aiken native m3] pinned M3-only mutant " + id + ": "
                + (k.isEmpty() ? "SURVIVED" : "killed on " + k.size() + " evaluations (" + k.stream().filter(x -> x.contains("by a verdict")).count()
                + " by a verdict), e.g. " + k.get(0))));
        assertEquals(AikenLeg.PINNED_M3_MUTANTS.keySet(), kills.keySet());
        kills.forEach((id, k) -> assertFalse(k.isEmpty(), "the pinned M3-only mutant survives the stakeSelf contracts' native contexts: " + id));
    }
}
