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

    record Result(long tests, List<String> failures) {}

    /** Runs the scenarios of {@code contracts}; {@code quiet} drops their standard output. */
    static Result run(Collection<String> contracts, boolean quiet) {
        var selectors = new ArrayList<org.junit.platform.engine.DiscoverySelector>();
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
                for (Method m : k.getDeclaredMethods()) {
                    if (m.isAnnotationPresent(org.junit.jupiter.api.Test.class) && m.getName().startsWith(e.getValue())) {
                        selectors.add(DiscoverySelectors.selectMethod(k, m));
                    }
                }
            }
        }
        if (selectors.isEmpty()) throw new IllegalStateException("no scenario methods for " + contracts);
        // Timeouts off for the nested run (#234 review D13): its tests then run on the calling thread, where a mutation run's
        // AikenLegs.MUTANT is set (the build's default timeout would run each in a separate thread).
        LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder.request().selectors(selectors)
                .configurationParameter("junit.jupiter.execution.timeout.mode", "disabled").build();
        var summary = new SummaryGeneratingListener();
        PrintStream out = System.out;
        if (quiet) System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        try {
            LauncherFactory.create().execute(request, summary);
        } finally {
            if (quiet) System.setOut(out);
        }
        var s = summary.getSummary();
        var failures = new ArrayList<String>();
        for (var f : s.getFailures()) failures.add(f.getTestIdentifier().getDisplayName() + ": " + f.getException());
        return new Result(s.getTestsFoundCount(), failures);
    }
}
