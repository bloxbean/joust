package org.julclang.state.toolchain;

import org.julclang.state.examples.dsl.CounterV2;
import org.julclang.state.examples.dsl.CounterV2Client;
import org.julclang.state.examples.dsl.CounterV2Validator;
import org.julclang.state.testkit.StateHarness;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * #234 r16 C202, C203 (on M2): a four-way mutant run ({@link AikenLegMutants#run}) explains a test's failure only by
 * explicit attribution (the harness's verdict assertion, unwrapped, naming an evaluation whose verdicts differed in the
 * run), and counts aborted containers as failures.
 */
class AikenLegMutantsRunTest {

    @BeforeAll
    static void crypto() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
    }

    /** A real verdict assertion: CounterV2's valid increment, asserted rejected. */
    static StateHarness.VerdictAssertion aVerdictAssertion() {
        byte[] admin = StateHarness.fill(28, 0xAD);
        @SuppressWarnings("unchecked")
        var h = (StateHarness<Object>) (StateHarness<?>) StateHarness.of(CounterV2Client.SPEC, new CounterV2.Config(StateHarness.fill(28, 0x7E)));
        var s = new CounterV2.State(admin, BigInteger.valueOf(41), BigInteger.ONE);
        var live = h.live(s, BigInteger.valueOf(10_000_000));
        var tx = h.act(live, new CounterV2Validator.Increment(), new CounterV2.State(admin, BigInteger.valueOf(42), BigInteger.ONE), null, null);
        return assertThrows(StateHarness.VerdictAssertion.class, () -> h.assertRejected(tx, "a valid increment"));
    }

    /** Armed only by the regressions below (unarmed it passes). */
    static class Throws {
        static volatile Supplier<Throwable> armed;

        @Test
        void fails() throws Throwable {
            var t = armed;
            if (t != null) throw t.get();
        }
    }

    /** Armed only by the regressions below (unarmed it passes, and so does its cleanup). */
    static class CleanupAborts {
        static volatile boolean armed;

        @Test
        void passes() {
        }

        @AfterAll
        static void cleanup() {
            Assumptions.assumeTrue(!armed, "the cleanup aborts");
        }
    }

    /** #245 r3 C112: a method named like the JavaScript tests, in a class that is not one of them: never excluded. */
    static class NotJavaScript {
        static volatile boolean armed;

        @Test
        void passes() {
        }

        @Test
        void fiveWay_nonJS() {
            if (armed) throw new IllegalStateException("a fiveWay_ method that needs no JavaScript leg");
        }
    }

    /**
     * #245 r3 C112 (Codex's fixture): the exclusion is by exact class and method, so a throwing fiveWay_ method of another
     * class runs and fails the run; and the baseline is reconciled against the applicable method inventory.
     */
    @Test
    void onlyTheNamedJavaScriptTestsAreExcluded_andTheInventoryIsReconciled() {
        NotJavaScript.armed = true;
        try {
            var passed = new java.util.TreeSet<String>();
            var failures = AikenLegMutants.runStructured(List.of(selectClass(NotJavaScript.class)), new AikenLeg.Mutant(Map.of()), null, passed);
            assertEquals(1, failures.size(), failures.toString());
            assertEquals(java.util.Set.of("NotJavaScript#passes"), passed);
            assertEquals(List.of("an applicable test that did not pass: NotJavaScript#fiveWay_nonJS"),
                    AikenLegMutants.inventoryProblems(List.of(NotJavaScript.class), passed));
        } finally {
            NotJavaScript.armed = false;
        }
        var passed = new java.util.TreeSet<String>();
        assertEquals(List.of(), AikenLegMutants.runStructured(List.of(selectClass(NotJavaScript.class)), new AikenLeg.Mutant(Map.of()), null, passed));
        assertEquals(List.of(), AikenLegMutants.inventoryProblems(List.of(NotJavaScript.class), passed));
        assertEquals(List.of("a test outside the applicable inventory ran: Throws#fails"),
                AikenLegMutants.inventoryProblems(List.of(NotJavaScript.class), new java.util.TreeSet<>(List.of("NotJavaScript#passes",
                        "NotJavaScript#fiveWay_nonJS", "Throws#fails"))));
        // Every exclusion names an existing test method of a class the leg's run selects.
        assertEquals(List.of(), AikenLegMutants.inventoryProblems(AikenLegFourWayTest.CLASSES, allApplicable()).stream()
                .filter(x -> x.startsWith("an exclusion")).toList());
    }

    static java.util.Set<String> allApplicable() {
        var out = new java.util.TreeSet<String>();
        for (Class<?> c : AikenLegFourWayTest.CLASSES) {
            for (var m : c.getDeclaredMethods()) {
                String k = c.getSimpleName() + "#" + m.getName();
                if (m.isAnnotationPresent(Test.class) && !AikenLegMutants.INAPPLICABLE.contains(k)) out.add(k);
            }
        }
        return out;
    }

    /** {@code v}'s ids recorded as the mutant's disagreements, then {@code v}. */
    static StateHarness.VerdictAssertion recorded(AikenLeg.Mutant mutant, StateHarness.VerdictAssertion v) {
        for (long id : v.observations()) mutant.disagreements().add(id);
        return v;
    }

    /**
     * #234 r16, r17 (on M2): only a verdict assertion issued in the failing test, unwrapped, naming a recorded disagreement
     * explains it; one issued by an earlier test and rethrown (C207) is a failure, as are the r16 cases.
     */
    @Test
    void onlyAnUnwrappedVerdictAssertion_namingARecordedDifference_isExplained() {
        var mutant = new AikenLeg.Mutant(Map.of());
        var va = recorded(mutant, aVerdictAssertion());   // issued outside (before) the run's test
        var cases = new LinkedHashMap<String, Supplier<Throwable>>();
        cases.put("a verdict assertion naming another evaluation", AikenLegMutantsRunTest::aVerdictAssertion);
        cases.put("a genuine verdict assertion issued by an earlier test, rethrown", () -> va);
        cases.put("an unrelated IllegalStateException", () -> new IllegalStateException("unrelated"));
        cases.put("an unrelated AssertionError", () -> new AssertionError("unrelated"));
        cases.put("a wrapped StackOverflowError", () -> new org.opentest4j.AssertionFailedError("wrapped", new StackOverflowError()));
        cases.put("the verdict assertion wrapped", () -> new RuntimeException(recorded(mutant, aVerdictAssertion())));
        try {
            Throws.armed = () -> recorded(mutant, aVerdictAssertion());
            assertEquals(List.of(), AikenLegMutants.run(List.of(selectClass(Throws.class)), mutant, null), "explained");
            for (var c : cases.entrySet()) {
                Throws.armed = c.getValue();
                var failures = AikenLegMutants.run(List.of(selectClass(Throws.class)), mutant, null);
                assertEquals(1, failures.size(), c.getKey() + ": " + failures);
            }
        } finally {
            Throws.armed = null;
        }
    }

    @Test
    void aCleanupThatAborts_isAFailureOfTheRun() {
        CleanupAborts.armed = true;
        try {
            var failures = AikenLegMutants.run(List.of(selectClass(CleanupAborts.class)), new AikenLeg.Mutant(Map.of()), null);
            assertTrue(failures.stream().anyMatch(f -> f.startsWith("containers: aborted")), failures.toString());
            assertFalse(AikenLegMutants.evidence(new AikenLeg.Mutant(Map.of()), failures));
        } finally {
            CleanupAborts.armed = false;
        }
    }

    /**
     * #245 r2 C100: the baseline breaks on every failure by its recorded status, never by its text: a fixture failing with
     * "skipped (" in its message, an abort and a skip each break it (the old filter dropped all three).
     */
    @Test
    void theBaseline_breaksOnEveryFailure_byItsStatus() {
        try {
            Throws.armed = () -> new IllegalStateException("fixture: skipped (invalid)");
            var failed = AikenLegMutants.runStructured(List.of(selectClass(Throws.class)), new AikenLeg.Mutant(Map.of()), null);
            assertEquals(1, failed.size(), failed.toString());
            assertEquals(AikenLegMutants.Status.FAILED, failed.get(0).status());
            assertEquals(1, AikenLegMutants.baselineBroken(failed).size());
            Throws.armed = () -> new org.opentest4j.TestAbortedException("aborted fixture");
            var aborted = AikenLegMutants.runStructured(List.of(selectClass(Throws.class)), new AikenLeg.Mutant(Map.of()), null);
            assertTrue(aborted.stream().anyMatch(f -> f.status() == AikenLegMutants.Status.ABORTED), aborted.toString());
            assertFalse(AikenLegMutants.baselineBroken(aborted).isEmpty());
        } finally {
            Throws.armed = null;
        }
        CleanupAborts.armed = true;
        try {
            var cleanup = AikenLegMutants.runStructured(List.of(selectClass(CleanupAborts.class)), new AikenLeg.Mutant(Map.of()), null);
            assertTrue(cleanup.stream().anyMatch(f -> f.status() == AikenLegMutants.Status.CONTAINER_ABORTED), cleanup.toString());
            assertFalse(AikenLegMutants.baselineBroken(cleanup).isEmpty());
        } finally {
            CleanupAborts.armed = false;
        }
        assertEquals(List.of(), AikenLegMutants.baselineBroken(
                AikenLegMutants.runStructured(List.of(selectClass(Throws.class)), new AikenLeg.Mutant(Map.of()), null)), "a passing baseline");
    }
}
