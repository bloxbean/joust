package org.julclang.state.examples.dsl;

import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * The scenario tests of each M1 contract (the copied ones, {@link M1VectorsAikenTest} and {@link M1RefusalsAikenTest}), run through the JUnit launcher:
 * for the verdict summary in a filtered run, and once per mutant ({@link AikenMutationTest}). A contract's scenarios are
 * the test methods of its classes, or, in a class shared by several contracts, the methods named with its prefix.
 */
final class Scenarios {
    private Scenarios() {}

    /** Per contract: the scenario classes, each with the method-name prefix that selects its scenarios ("" = all). */
    static final Map<String, List<Map.Entry<String, String>>> BY_CONTRACT = Map.of(
            "Counter2", List.of(Map.entry("Dsl2AikenTest", "counter_"), Map.entry("M1RefusalsAikenTest", "counter2_")),
            "Pledges", List.of(Map.entry("Dsl2AikenTest", "pledges_"), Map.entry("M1RefusalsAikenTest", "pledges_")),
            "Guards", List.of(Map.entry("GuardsAikenTest", ""), Map.entry("M1VectorsAikenTest", "guards_"), Map.entry("M1RefusalsAikenTest", "guards_")),
            "Vault", List.of(Map.entry("VaultAikenTest", ""), Map.entry("M1RefusalsAikenTest", "vault_")),
            "Escrow", List.of(Map.entry("EscrowAikenTest", ""), Map.entry("M1RefusalsAikenTest", "escrow_")),
            "Oracle", List.of(Map.entry("M1VectorsAikenTest", "oracle_"), Map.entry("M1RefusalsAikenTest", "oracle_")),
            "Vectors", List.of(Map.entry("M1VectorsAikenTest", "vectors_"), Map.entry("M1RefusalsAikenTest", "vectors_")),
            "Branches", List.of(Map.entry("M1VectorsAikenTest", "branches_"), Map.entry("M1RefusalsAikenTest", "branches_")),
            "Probe", List.of(Map.entry("ProbeAikenTest", "")));

    /**
     * A run's tests and failures. {@code failures}: the tests that failed with no verdict difference recorded while they ran
     * (or any failure, when no count of differences is given), containers that failed, and every aborted, skipped or
     * unfinished test: a broken run (#245 C90). {@code explained}: the tests that failed after a verdict difference of their
     * own (a mutant's acceptance failing the scenario's assertion: the kill itself).
     */
    record Result(long tests, List<String> failures, List<String> explained) {}

    /**
     * Whether {@code x} is a verdict assertion attributable to a recorded verdict difference (#234 r16 C202, r17 C207):
     * exactly a {@link org.julclang.state.testkit.StateHarness.VerdictAssertion} a verdict check issued during the running
     * test (the registered instance, by identity: not one saved by an earlier test, nor a copy), unwrapped (no cause, nothing
     * suppressed), naming an evaluation {@code disagreed} accepts. The ids are those of the results the check judged (r17
     * C206: never an observer's nested evaluations).
     */
    static boolean attributed(Throwable x, java.util.function.LongPredicate disagreed) {
        if (x == null || x.getClass() != org.julclang.state.testkit.StateHarness.VerdictAssertion.class) return false;
        if (!org.julclang.state.testkit.StateHarness.VerdictAssertion.issued(x)) return false;
        if (x.getCause() != null || x.getSuppressed().length > 0) return false;
        for (long id : ((org.julclang.state.testkit.StateHarness.VerdictAssertion) x).observations()) if (disagreed.test(id)) return true;
        return false;
    }

    /** A scenario failure that could not be described (#234 r15 C196). */
    static final String UNDESCRIBED = "a scenario failure that could not be described";

    /** The scenario methods of {@code contracts}: each class's test methods with its prefix, in a stable order. */
    static List<Method> methods(Collection<String> contracts) {
        var out = new ArrayList<Method>();
        for (String c : contracts) {
            var classes = BY_CONTRACT.get(c);
            if (classes == null) throw new IllegalArgumentException("no scenarios for " + c);
            for (var e : classes) {
                Class<?> k;
                try {
                    k = Class.forName(Scenarios.class.getPackageName() + "." + e.getKey());
                } catch (ClassNotFoundException x) {
                    throw new IllegalStateException(x);
                }
                var ms = new ArrayList<Method>();
                for (Method m : k.getDeclaredMethods()) {
                    if (m.isAnnotationPresent(org.junit.jupiter.api.Test.class) && m.getName().startsWith(e.getValue())) ms.add(m);
                }
                ms.sort(java.util.Comparator.comparing(Method::getName));
                for (Method m : ms) if (!out.contains(m)) out.add(m);
            }
        }
        return out;
    }

    /** A method's name as {@link AikenLegs#testSource} records it: {@code Class#method}. */
    static String source(Method m) {
        return m.getDeclaringClass().getSimpleName() + "#" + m.getName();
    }

    /** Runs the scenarios of {@code contracts}; {@code quiet} drops their standard output. */
    static Result run(Collection<String> contracts, boolean quiet) {
        return runMethods(methods(contracts), quiet, null);
    }

    /**
     * {@link #run}, with {@code disagreed} telling whether the harness evaluation of an id is a verdict difference recorded
     * in this run (a mutation run's sink): only a verdict assertion naming one explains its test's failure (#234 r16 C202).
     */
    static Result run(Collection<String> contracts, boolean quiet, java.util.function.LongPredicate disagreed) {
        return runMethods(methods(contracts), quiet, disagreed);
    }

    static Result runMethods(List<Method> methods, boolean quiet) {
        return runMethods(methods, quiet, null);
    }

    /** Runs {@code methods} through the launcher; {@code quiet} drops their standard output. */
    static Result runMethods(List<Method> methods, boolean quiet, java.util.function.LongPredicate disagreed) {
        var selectors = new ArrayList<org.junit.platform.engine.DiscoverySelector>();
        for (Method m : methods) selectors.add(DiscoverySelectors.selectMethod(m.getDeclaringClass(), m));
        if (selectors.isEmpty()) throw new IllegalStateException("no scenario methods");
        // Timeouts off for the nested run (#234 review D13): its tests then run on the calling thread, where a mutation run's
        // AikenLegs.MUTANT is set (the build's default timeout would run each in a separate thread).
        LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder.request().selectors(selectors)
                .configurationParameter("junit.jupiter.execution.timeout.mode", "disabled").build();
        var summary = new SummaryGeneratingListener();
        var failures = new ArrayList<String>();
        var explained = new ArrayList<String>();
        var failedCount = new java.util.concurrent.atomic.AtomicLong();
        var explainedCount = new java.util.concurrent.atomic.AtomicLong();
        // #245 C90: each failure attributed to its own test: explained only when that test recorded a verdict difference.
        var listener = new org.junit.platform.launcher.TestExecutionListener() {
            @Override
            public void executionStarted(org.junit.platform.launcher.TestIdentifier t) {
                // #234 r17 C207: a test boundary: only verdict assertions issued from here on can explain this test's failure.
                if (t.isTest()) org.julclang.state.testkit.StateHarness.VerdictAssertion.startTest();
            }

            @Override
            public void executionFinished(org.junit.platform.launcher.TestIdentifier t, org.junit.platform.engine.TestExecutionResult r) {
                if (r.getStatus() != org.junit.platform.engine.TestExecutionResult.Status.FAILED) return;
                // #234 r16 C202: explicit attribution. The only explainable failure is the harness's verdict assertion
                // (StateHarness.VerdictAssertion, thrown only by its verdict checks), the test's own throwable as it is
                // (unwrapped: no cause, nothing suppressed), naming an evaluation whose verdict difference this run recorded.
                // Anything else (another assertion, any other exception, a wrapped or chained VirtualMachineError) is a failure
                // of the run. r15 (C196): classified first, then described best-effort, every failure counted.
                boolean isExplained = t.isTest() && disagreed != null && r.getThrowable().filter(x -> attributed(x, disagreed)).isPresent();
                (isExplained ? explainedCount : failedCount).incrementAndGet();
                String what = UNDESCRIBED;
                try {
                    what = t.getDisplayName() + ": " + r.getThrowable().map(x -> x.getClass().getName() + ": " + x.getMessage()).orElse("");
                } catch (Throwable f) {
                    // the constant
                }
                if (isExplained) explained.add(what);
                else failures.add(what);
            }
        };
        PrintStream out = System.out;
        if (quiet) System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        try {
            LauncherFactory.create().execute(request, summary, listener);
        } finally {
            if (quiet) System.setOut(out);
        }
        var s = summary.getSummary();
        // r15: a failure whose record did not complete (the listener itself failed while recording it) is a failure of the
        // run, never lost: the summary's failed tests and containers against the failures counted and recorded.
        // #234 r17 C208: reconciled first, over the listener's records only (the completeness diagnostics below are not
        // failed events).
        long counted = failedCount.get() + explainedCount.get(), recorded = failures.size() + explained.size();
        long reported = s.getTestsFailedCount() + s.getContainersFailedCount();
        if (counted != recorded || reported != counted) {
            failures.add((reported - Math.min(reported, recorded)) + " failure(s) not recorded (" + reported + " reported, " + counted + " counted, "
                    + recorded + " recorded)");
        }
        // #234 r16 C203: an aborted, skipped or unfinished container (a class whose @BeforeAll or @AfterAll aborts, say) is a
        // failure of the run too, as a test is.
        if (s.getContainersAbortedCount() > 0) failures.add(s.getContainersAbortedCount() + " container(s) aborted");
        if (s.getContainersSkippedCount() > 0) failures.add(s.getContainersSkippedCount() + " container(s) skipped");
        long containersUnfinished = s.getContainersFoundCount() - s.getContainersSucceededCount() - s.getContainersFailedCount()
                - s.getContainersAbortedCount() - s.getContainersSkippedCount();
        if (containersUnfinished > 0) failures.add(containersUnfinished + " container(s) found but never finished");
        // #245 C90: an aborted or skipped test, or one that never finished, is a failure of the run too (D10: a broken run).
        if (s.getTestsAbortedCount() > 0) failures.add(s.getTestsAbortedCount() + " test(s) aborted");
        if (s.getTestsSkippedCount() > 0) failures.add(s.getTestsSkippedCount() + " test(s) skipped");
        long unfinished = s.getTestsFoundCount() - s.getTestsSucceededCount() - s.getTestsFailedCount() - s.getTestsAbortedCount()
                - s.getTestsSkippedCount();
        if (unfinished > 0) failures.add(unfinished + " test(s) found but never finished");
        return new Result(s.getTestsFoundCount(), failures, explained);
    }
}
