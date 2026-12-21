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
    /**
     * #234 review C21: the test methods that must pass, named here independently of discovery (a method that loses its
     * {@code @Test} is missing, not silently absent).
     */
    static final java.util.Map<String, Set<String>> REQUIRED_METHODS = java.util.Map.of(
            "JscV2FourWayTest", Set.of("counter2", "pledges", "vectors_bytesBindingsAtTheirDomainEdges", "vectors_integerSigns",
                    "vectors_booleanCollections_andDestroy", "vectors_payEvaluatesItsRecipient_evenForZero", "fiveWay_theJavaScriptInterpreterAgrees"),
            "JscV2M1cFourWayTest", Set.of("vault", "escrow", "crowdfund", "token", "pool", "fiveWay_theJavaScriptInterpreterAgrees"),
            "JscV2M2cFourWayTest", Set.of("oracle", "kiosk", "pot", "stall", "tips", "tipper", "aReceiverOfEveryMemoTypeBuilds", "inbox",
                    "stashParams_areCheckedAtInit_andEveryStateItMakesIsReadable"),
            "JscV2M1eR2BuildTest", Set.of("everyStringALinkedScriptTraces_isInItsMessageMap", "actualRefusalTraces_areExplainedAtTheirSites",
                    "elseIfChains_onAllFourLegs"));
    /** The least contexts each contract's Aiken leg evaluates (the vectors at this revision; more is fine, fewer is not). */
    static final java.util.Map<String, Integer> MIN_CONTEXTS = java.util.Map.of("Branches", 48, "Counter2", 22, "Escrow", 264, "Oracle", 75,
            "Pledges", 86, "Vault", 180, "Vectors", 292);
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
        var passed = new java.util.concurrent.ConcurrentHashMap<String, Set<String>>();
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
                if (r.getStatus() == TestExecutionResult.Status.SUCCESSFUL) {
                    id.getSource().filter(MethodSource.class::isInstance).map(x -> (MethodSource) x).ifPresent(m -> passed
                            .computeIfAbsent(m.getClassName().substring(m.getClassName().lastIndexOf('.') + 1), k -> java.util.concurrent.ConcurrentHashMap.newKeySet())
                            .add(m.getMethodName()));
                }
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
        // #234 r10, r11 (C180, C185): the contexts the retargeting refuses, skipped, each occurrence listed (never counted as
        // equal), and gated: any not on the expected list (none at M1) fails, whatever the remaining coverage.
        var skips = AikenLeg.LEG_UNTRANSLATED.all();
        System.out.println("[aiken leg] untranslated: " + skips.size() + " contexts skipped (retarget refuses them)");
        skips.forEach(x -> System.out.println("[aiken leg]   untranslated " + x));
        assertEquals(List.of(), org.julclang.state.testkit.Untranslated.problems(skips, AikenLeg.EXPECTED_UNTRANSLATED),
                "contexts the leg could not compare (the retargeting refuses them)");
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
        REQUIRED_METHODS.forEach((c, methods) -> {
            var missing = new java.util.TreeSet<>(methods);
            missing.removeAll(passed.getOrDefault(c, Set.of()));
            assertEquals(Set.of(), missing, c + ": required four-way tests that did not run and pass");
        });
        for (String c : COVERED) {
            int[] t = AikenLeg.tally().get(c);
            assertNotNull(t, c + " never reached the Aiken leg");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused contexts on the Aiken leg");
            assertTrue(t[0] >= MIN_CONTEXTS.getOrDefault(c, 1), c + ": " + t[0] + " contexts, fewer than " + MIN_CONTEXTS.get(c));
        }
        if (AikenLeg.RAW) raw();
    }

    /** The lists and maps rule 8 must cover with a non-zero count (ADR-0026 D10 rule 8, r6). */
    static final List<String> RAW_REQUIRED = org.julclang.state.testkit.RawCoverage.REQUIRED;

    /** ADR-0026 D10 rule 8: the raw-context differential's report and gate ({@link AikenLeg#raw}). */
    static void raw() {
        var perList = new TreeMap<String, int[]>();
        var perContract = new TreeMap<String, int[]>();
        AikenLeg.RAW_TALLY.forEach((k, t) -> {
            String[] cl = k.split("\t");
            for (var m : List.of(perList.computeIfAbsent(cl[1], x -> new int[4]), perContract.computeIfAbsent(cl[0], x -> new int[4]))) {
                for (int i = 0; i < 4; i++) m[i] += t[i];
            }
        });
        int total = perList.values().stream().mapToInt(t -> t[0]).sum();
        int aikenOnly = perList.values().stream().mapToInt(t -> t[2]).sum();
        long arms = AikenLeg.RAW_DONE.size();
        System.out.println("[aiken leg] raw: " + total + " edited contexts over " + arms + " arms of " + perContract.size() + " contracts; "
                + aikenOnly + " accepted by the Aiken validator alone; " + AikenLeg.RAW_REFUSE_MORE.size() + " refused by it alone in a D12"
                + " refuse-more class; " + AikenLeg.RAW_PROBLEMS.size() + " problems");
        perList.forEach((l, t) -> System.out.println("[aiken leg]   raw list " + l + ": " + t[0] + " edits, " + t[1] + " equal, " + t[2]
                + " accepted by Aiken alone, " + t[3] + " refused by Aiken alone"));
        new TreeMap<>(AikenLeg.RAW_ARMS).forEach((k, t) -> System.out.println("[aiken leg]   raw arm kind " + k + ": " + t[0] + " edits"));
        perContract.forEach((c, t) -> System.out.println("[aiken leg]   raw contract " + c + ": " + t[0] + " edits, " + t[1] + " equal"));
        AikenLeg.RAW_REFUSE_MORE.stream().sorted().forEach(x -> System.out.println("[aiken leg]   raw refuse-more: " + x));
        AikenLeg.RAW_PROBLEMS.stream().sorted().forEach(x -> System.out.println("[aiken leg]   RAW PROBLEM: " + x));
        for (String l : RAW_REQUIRED) {
            int[] t = perList.get(l);
            assertTrue(t != null && t[0] > 0, "rule 8: no edited context for " + l);
        }
        for (String c : COVERED) assertTrue(perContract.containsKey(c), "rule 8: no edited context for " + c);
        // #234 final pass D44: the arms each contract has, from its description (not from the run), each with edits, and every
        // required list edited under every arm kind.
        for (String c : COVERED) {
            try {
                AikenLeg.RAW_COVERAGE.inventory(c, java.nio.file.Files.readString(AikenLeg.descriptionFile(c)));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        AikenLeg.RAW_COVERAGE.report("[aiken leg]", System.out::println);
        var coverage = AikenLeg.RAW_COVERAGE.problems();
        coverage.forEach(x -> System.out.println("[aiken leg]   RAW COVERAGE: " + x));
        assertEquals(List.of(), coverage, "ADR-0026 D10 rule 8 (coverage per arm and arm kind)");
        assertEquals(AikenLeg.RAW_COVERAGE.expectedArms(), (int) arms, "rule 8: the edited arms are the inventory's");
        assertEquals(List.of(), AikenLeg.RAW_PROBLEMS.stream().sorted().toList(), "ADR-0026 D10 rule 8 (raw-context differential)");
    }
}
