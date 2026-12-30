package org.julclang.state.examples.dsl;

import org.julclang.core.PlutusData;
import org.julclang.state.testkit.ScriptContexts;
import org.julclang.state.testkit.StateHarness;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #234 r12 C187 and r13 C194, through the real observer ({@link AikenLegs#of}): the harness orders an ordinary transaction's values where
 * it builds it, and the observer retargets the context it observes as it is, never repaired. A context supplied as data
 * with a value out of ledger order is refused (skipped and recorded) when the value names the script as a policy, and
 * evaluated as given by both validators, not sorted, when it does not. The observer records into its own sink here (a
 * mutation run's record for a contract no mutant targets), so the parity summary's records are untouched.
 */
class AikenObserverOrderTest {
    static final byte[] OWNER = StateHarness.fill(28, 0x0A), HIGH = StateHarness.fill(28, 0xFF), OTHER = StateHarness.fill(28, 0x01);

    static PlutusData c(int tag, PlutusData... fields) {
        return PlutusData.constr(tag, fields);
    }

    static PlutusData tokens(long n) {
        return new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(n))));
    }

    /** A value whose policies are lovelace, 0xFF.. and then {@code last}: out of ledger order whatever {@code last} is (below 0xFF..). */
    static PlutusData outOfOrder(byte[] last) {
        return new PlutusData.MapData(List.of(
                new PlutusData.Pair(PlutusData.bytes(new byte[0]), new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[0]), PlutusData.integer(2_000_000))))),
                new PlutusData.Pair(PlutusData.bytes(HIGH), tokens(1)),
                new PlutusData.Pair(PlutusData.bytes(last), tokens(1))));
    }

    /** {@code ctx} with one more reference input, a key-held output carrying {@code value}. */
    static PlutusData withReferenceInput(PlutusData ctx, PlutusData value) {
        var sc = (PlutusData.ConstrData) ctx;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var f = new ArrayList<>(info.fields());
        var refs = new ArrayList<>(((PlutusData.ListData) f.get(1)).items());
        refs.add(c(0, c(0, PlutusData.bytes(StateHarness.fill(32, 0x5E)), PlutusData.integer(0)),
                c(0, c(0, c(0, PlutusData.bytes(OWNER)), c(1)), value, c(0), c(1))));
        f.set(1, new PlutusData.ListData(refs));
        return new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
    }

    @Test
    void theObserverRetargetsWhatItObserves_refusingOrKeepingAValueOutOfLedgerOrder_neverSortingIt() {
        var sink = new AikenLegs.Sink();
        AikenLegs.MUTANT.set(new AikenLegs.Mutant("(no mutant: the observer regression)", null, sink));
        try {
            StateHarness<Counter2.State> h = AikenLegs.of(Counter2Client.SPEC);
            var s = new Counter2.State(BigInteger.valueOf(4), OWNER);
            var live = h.live(s, BigInteger.valueOf(3_000_000));
            h.evaluate(h.act(live, new Counter2Validator.Increment(BigInteger.valueOf(5)), Counter2.increment(s, BigInteger.valueOf(5)), null, null));
            assertEquals(1, sink.runs().size(), "the ordinary transaction reached the legs");
            AikenLegs.Run base = sink.runs().get(0);
            PlutusData ctx = base.context();
            assertEquals(ScriptContexts.ledgerOrdered(ctx), ctx, "the harness orders the transaction it builds");
            assertTrue(base.aiken() && base.julc(), "accepted on both legs");

            // A value out of ledger order naming the script (the Aiken leg's hash: the one the observed context names) as a
            // policy: retarget refuses it; skipped and recorded, never evaluated in another order.
            PlutusData naming = withReferenceInput(ctx, outOfOrder(h.policy()));
            h.evaluateContext(base.key(), naming);
            assertEquals(1, sink.untranslated().size(), "the context naming the script out of order is skipped and recorded");
            assertEquals(1, sink.runs().size(), "and not compared");

            // Out of order without the script's policy: evaluated as given by both validators, not sorted.
            PlutusData plain = withReferenceInput(ctx, outOfOrder(OTHER));
            assertNotEquals(ScriptContexts.ledgerOrdered(plain), plain);
            h.evaluateContext(base.key(), plain);
            assertEquals(2, sink.runs().size(), "the context not naming the script is compared");
            assertEquals(plain, sink.runs().get(1).context(), "as given, never sorted");
            assertEquals(1, sink.untranslated().size());
            assertTrue(sink.translationErrors().isEmpty());
        } finally {
            AikenLegs.MUTANT.remove();
        }
    }

    static final List<BigInteger> WIDE_TAGS = List.of(BigInteger.ONE.shiftLeft(31), BigInteger.ONE.shiftLeft(40));

    /** {@code ctx} with its redeemer replaced. */
    static PlutusData withRedeemer(PlutusData ctx, PlutusData redeemer) {
        var sc = (PlutusData.ConstrData) ctx;
        return new PlutusData.ConstrData(0, List.of(sc.fields().get(0), redeemer, sc.fields().get(2)));
    }

    /** {@code ctx} with one more reference input, a key-held output carrying an inline datum. */
    static PlutusData withInlineDatum(PlutusData ctx, PlutusData datum) {
        var sc = (PlutusData.ConstrData) ctx;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var f = new ArrayList<>(info.fields());
        var refs = new ArrayList<>(((PlutusData.ListData) f.get(1)).items());
        PlutusData lovelace = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[0]),
                new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[0]), PlutusData.integer(2_000_000)))))));
        refs.add(c(0, c(0, PlutusData.bytes(StateHarness.fill(32, 0x5F)), PlutusData.integer(0)),
                c(0, c(0, c(0, PlutusData.bytes(OWNER)), c(1)), lovelace, c(2, datum), c(1))));
        f.set(1, new PlutusData.ListData(refs));
        return new PlutusData.ConstrData(0, List.of(new PlutusData.ConstrData(0, f), sc.fields().get(1), sc.fields().get(2)));
    }

    /**
     * #234 r13 C194: opaque data of any constructor tag (2^31, 2^40) in a redeemer and in an inline datum is compared like
     * any other, named by its full tag, never an exception of the observer's bookkeeping; rule 8's edits of such a context
     * keep the tag whole. And a failure of the observer itself is recorded in the run's sink, which is then never compared
     * (never a kill), and never thrown into the scenario (where a verdict difference of the same test would explain it); in
     * an unmutated run it is recorded and fails the test.
     */
    @Test
    void opaqueDataOfAnyTag_isCompared_andAnObserverFailure_breaksTheRun() {
        var sink = new AikenLegs.Sink();
        AikenLegs.MUTANT.set(new AikenLegs.Mutant("(no mutant: the observer regression)", null, sink));
        StateHarness<Counter2.State> h;
        AikenLegs.Run base;
        try {
            h = AikenLegs.of(Counter2Client.SPEC);
            var s = new Counter2.State(BigInteger.valueOf(4), OWNER);
            var live = h.live(s, BigInteger.valueOf(3_000_000));
            h.evaluate(h.act(live, new Counter2Validator.Increment(BigInteger.valueOf(5)), Counter2.increment(s, BigInteger.valueOf(5)), null, null));
            base = sink.runs().get(0);
            int runs = 1;
            for (BigInteger tag : WIDE_TAGS) {
                // A redeemer of that tag: both validators refuse it, the call named by its full tag.
                h.evaluateContext(base.key(), withRedeemer(base.context(), new PlutusData.ConstrData(tag, List.of())));
                assertEquals(++runs, sink.runs().size(), "the redeemer of tag " + tag + " is compared");
                AikenLegs.Run r = sink.runs().get(runs - 1);
                assertEquals("Calls#" + tag, r.call());
                assertFalse(r.aiken() || r.julc(), "refused on both legs");
                assertTrue(AikenLegs.arm(base.contract(), base.key(), r.context()).endsWith(" #" + tag), "the arm by its full tag");
                // An inline datum of that tag at a reference input: compared, and rule 8 edits it with its tag kept whole.
                PlutusData withDatum = withInlineDatum(base.context(), new PlutusData.ConstrData(tag, List.of(PlutusData.integer(1))));
                h.evaluateContext(base.key(), withDatum);
                assertEquals(++runs, sink.runs().size(), "the inline datum of tag " + tag + " is compared");
                var variants = org.julclang.state.testkit.RawContexts.variants(withDatum);
                BigInteger next = tag.add(BigInteger.ONE);
                assertTrue(variants.stream().anyMatch(v -> v.name().endsWith("datum field replaced by its fields under constructor " + next)),
                        "the inline datum retagged to " + next);
            }
            assertTrue(sink.observerErrors().isEmpty(), "no observer failure: " + sink.observerErrors());
            assertFalse(sink.uncompared());

            // A failure of the observer itself (injected): recorded in the sink, not thrown into the scenario; the run is then
            // never compared, whatever its verdicts.
            AikenLegs.FAULT.set(() -> { throw new IllegalStateException("injected"); });
            try {
                assertDoesNotThrow(() -> h.evaluateContext(base.key(), base.context()));
            } finally {
                AikenLegs.FAULT.remove();
            }
            assertEquals(1, sink.observerErrors().size());
            assertTrue(sink.observerErrors().get(0).contains("injected"), sink.observerErrors().get(0));
            assertTrue(sink.uncompared(), "a run with an observer failure is never compared");
        } finally {
            AikenLegs.MUTANT.remove();
        }

        // In an unmutated run, the observer's failure is recorded and fails the test.
        StateHarness<Counter2.State> u = AikenLegs.of(Counter2Client.SPEC);
        AikenLegs.FAULT.set(() -> { throw new IllegalStateException("injected, unmutated"); });
        int before = AikenLegs.OBSERVER_ERRORS.size();
        try {
            var e = assertThrows(AssertionError.class, () -> u.evaluateContext(base.key(), base.context()));
            assertTrue(e.getMessage().contains("observer failed"), e.getMessage());
            assertEquals(before + 1, AikenLegs.OBSERVER_ERRORS.size());
        } finally {
            AikenLegs.FAULT.remove();
            // This regression's own entry only (the parity summary gates the list empty).
            AikenLegs.OBSERVER_ERRORS.removeIf(x -> x.contains("injected, unmutated"));
        }
    }

    /**
     * #234 r14 (Codex r13's probe): after an earlier disagreement in the same run, an Error thrown while the observer
     * processes an evaluation (a StackOverflowError, an AssertionError) is recorded in the run's sink and never escapes into
     * the scenario: the run is uncompared (broken, never a kill). In an unmutated run it fails the test.
     */
    @Test
    void anErrorInTheObserver_afterADisagreement_breaksTheRun_neverEscapes() {
        for (Error injected : List.of(new StackOverflowError("injected"), new AssertionError("injected"))) {
            var sink = new AikenLegs.Sink();
            AikenLegs.MUTANT.set(new AikenLegs.Mutant("(no mutant: the observer regression)", null, sink));
            try {
                StateHarness<Counter2.State> h = AikenLegs.of(Counter2Client.SPEC);
                var s = new Counter2.State(BigInteger.valueOf(4), OWNER);
                var live = h.live(s, BigInteger.valueOf(3_000_000));
                h.evaluate(h.act(live, new Counter2Validator.Increment(BigInteger.valueOf(5)), Counter2.increment(s, BigInteger.valueOf(5)), null, null));
                AikenLegs.Run base = sink.runs().get(0);
                // An earlier disagreement of this run (the Aiken leg accepting what JuLC refuses).
                sink.runs().add(new AikenLegs.Run(base.contract(), base.key(), base.call(), true, false, null, null, 0, 0, 0, 0,
                        base.context(), base.source(), base.seq() + 1, base.observation()));
                AikenLegs.FAULT.set(() -> { throw injected; });
                try {
                    assertDoesNotThrow(() -> h.evaluateContext(base.key(), base.context()), injected + " escaped the observer");
                } finally {
                    AikenLegs.FAULT.remove();
                }
                assertEquals(1, sink.observerErrors().size(), injected.toString());
                assertTrue(sink.observerErrors().get(0).contains(injected.getClass().getSimpleName()), sink.observerErrors().get(0));
                assertTrue(sink.uncompared(), "a run with an observer failure is never compared, whatever its verdicts");
            } finally {
                AikenLegs.MUTANT.remove();
            }
        }
    }

    /** Armed only by the regression below (unarmed, as Gradle runs it, it passes): a scenario that throws what it is given. */
    static class AttributionScenario {
        static volatile java.util.function.Supplier<Throwable> armed;

        @Test
        void fails() throws Throwable {
            var t = armed;
            if (t != null) throw t.get();
        }
    }

    /** A real verdict assertion: Counter2's valid increment, asserted rejected (on its plain harness). */
    static StateHarness.VerdictAssertion aVerdictAssertion() {
        StateHarness<Counter2.State> h = StateHarness.of(Counter2Client.SPEC);
        var s = new Counter2.State(BigInteger.valueOf(4), OWNER);
        var live = h.live(s, BigInteger.valueOf(3_000_000));
        var tx = h.act(live, new Counter2Validator.Increment(BigInteger.valueOf(5)), Counter2.increment(s, BigInteger.valueOf(5)), null, null);
        return assertThrows(StateHarness.VerdictAssertion.class, () -> h.assertRejected(tx, "a valid increment"));
    }

    /** {@code v}'s ids added to {@code recorded} (as a mutation run records the differences), then {@code v}. */
    static <T extends StateHarness.VerdictAssertion> T recordedIn(java.util.Set<Long> recorded, T v) {
        for (long id : v.observations()) recorded.add(id);
        return v;
    }

    /**
     * An unrelated verdict assertion (Counter2's valid increment asserted rejected) whose evaluation's observer evaluates
     * another transaction on a second harness ({@code nested}: through evaluate or assertAccepted), and that nested
     * evaluation is a recorded difference (Codex r16 C206's pattern: the leg's own).
     */
    static StateHarness.VerdictAssertion anUnrelatedAssertionWithANestedEvaluation(java.util.Set<Long> recorded, boolean viaAssertAccepted) {
        StateHarness<Counter2.State> inner = StateHarness.of(Counter2Client.SPEC);
        inner.observer((key, ctx, result) -> recorded.add(StateHarness.observation()));   // the nested evaluation differs
        var s = new Counter2.State(BigInteger.valueOf(4), OWNER);
        var innerTx = inner.act(inner.live(s, BigInteger.valueOf(3_000_000)), new Counter2Validator.Increment(BigInteger.valueOf(5)),
                Counter2.increment(s, BigInteger.valueOf(5)), null, null);
        StateHarness<Counter2.State> outer = StateHarness.of(Counter2Client.SPEC);
        outer.observer((key, ctx, result) -> {
            if (viaAssertAccepted) inner.assertAccepted(innerTx);
            else inner.evaluate(innerTx);
        });
        var tx = outer.act(outer.live(s, BigInteger.valueOf(3_000_000)), new Counter2Validator.Increment(BigInteger.valueOf(5)),
                Counter2.increment(s, BigInteger.valueOf(5)), null, null);
        int before = recorded.size();
        var v = assertThrows(StateHarness.VerdictAssertion.class, () -> outer.assertRejected(tx, "a valid increment"));
        assertTrue(recorded.size() > before, "the nested evaluation was recorded as a difference");
        return v;
    }

    /** {@code v} serialised and read back: a copy, not the instance the verdict check issued. */
    static Throwable copyOf(Throwable v) {
        try {
            var bytes = new java.io.ByteArrayOutputStream();
            try (var out = new java.io.ObjectOutputStream(bytes)) {
                out.writeObject(v);
            }
            try (var in = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()))) {
                return (Throwable) in.readObject();
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * #234 r16 (Codex r15 C202), r17 (Codex r16 C206, C207): explicit attribution. With a recorded verdict difference in the
     * run, only the harness's verdict assertion issued in the failing test, unwrapped and naming that evaluation, explains
     * the test's failure. Each of these is a failure: a verdict assertion naming another evaluation; an unrelated
     * IllegalStateException or AssertionError; a StackOverflowError wrapped by assertDoesNotThrow or thrown directly; a
     * verdict assertion wrapped or with something suppressed; an unrelated verdict assertion whose observer ran a nested
     * evaluate() or assertAccepted() that is a recorded difference (C206); a genuine assertion issued by an earlier test and
     * rethrown, and a serialised copy of one issued in this test (C207).
     */
    @Test
    void onlyAnUnwrappedVerdictAssertion_namingARecordedDifference_isExplained() throws Exception {
        var recorded = java.util.concurrent.ConcurrentHashMap.<Long>newKeySet();
        var va = recordedIn(recorded, aVerdictAssertion());   // issued before (outside) the scenario's test
        assertTrue(va.observations().length > 0, "the assertion names the evaluations it judged");
        java.util.function.LongPredicate disagreed = recorded::contains;
        var cases = new java.util.LinkedHashMap<String, java.util.function.Supplier<Throwable>>();
        cases.put("an unrelated verdict assertion with a nested evaluate()", () -> anUnrelatedAssertionWithANestedEvaluation(recorded, false));
        cases.put("an unrelated verdict assertion with a nested assertAccepted()", () -> anUnrelatedAssertionWithANestedEvaluation(recorded, true));
        cases.put("a genuine verdict assertion issued by an earlier test, rethrown", () -> va);
        cases.put("a serialised copy of a verdict assertion issued in this test", () -> copyOf(recordedIn(recorded, aVerdictAssertion())));
        cases.put("a verdict assertion naming another evaluation", AikenObserverOrderTest::aVerdictAssertion);
        cases.put("an unrelated IllegalStateException", () -> new IllegalStateException("unrelated"));
        cases.put("an unrelated AssertionError", () -> new AssertionError("unrelated"));
        cases.put("a StackOverflowError wrapped by assertDoesNotThrow", () -> {
            try {
                assertDoesNotThrow(() -> { throw new StackOverflowError("wrapped"); });
                return new IllegalStateException("not wrapped");
            } catch (org.opentest4j.AssertionFailedError e) {
                return e;
            }
        });
        cases.put("a StackOverflowError", () -> new StackOverflowError("direct"));
        cases.put("the verdict assertion wrapped", () -> new RuntimeException(va));
        cases.put("the verdict assertion with a suppressed StackOverflowError", () -> {
            var v = aVerdictAssertion();
            for (long id : v.observations()) recorded.add(id);
            v.addSuppressed(new StackOverflowError("suppressed"));
            return v;
        });
        try {
            AttributionScenario.armed = () -> recordedIn(recorded, aVerdictAssertion());
            var r = Scenarios.runMethods(List.of(AttributionScenario.class.getDeclaredMethod("fails")), true, disagreed);
            assertEquals(1, r.explained().size(), "the verdict assertion naming the recorded difference: " + r);
            assertEquals(List.of(), r.failures());
            for (var c : cases.entrySet()) {
                AttributionScenario.armed = c.getValue();
                r = Scenarios.runMethods(List.of(AttributionScenario.class.getDeclaredMethod("fails")), true, disagreed);
                assertEquals(List.of(), r.explained(), c.getKey());
                assertEquals(1, r.failures().size(), c.getKey() + ": " + r.failures());
                assertFalse(AikenMutationTest.evidence(new AikenLegs.Sink(), r), c.getKey() + ": no kill");
            }
        } finally {
            AttributionScenario.armed = null;
        }
    }

    /** Armed only by the regression below (unarmed it passes, and so does its cleanup): a test whose class cleanup aborts. */
    static class AbortingCleanupScenario {
        static volatile String armed;

        @Test
        void observes() {
            String mode = armed;
            if (mode == null) return;
            StateHarness<Counter2.State> h = AikenLegs.of(Counter2Client.SPEC);   // in the caller's mutation sink
            var s = new Counter2.State(BigInteger.valueOf(4), OWNER);
            var live = h.live(s, BigInteger.valueOf(3_000_000));
            if (mode.equals("verdict")) {
                h.evaluate(h.act(live, new Counter2Validator.Increment(BigInteger.valueOf(5)), Counter2.increment(s, BigInteger.valueOf(5)), null, null));
            } else {
                // Both refuse a wrong next state with the same key: a same-key observation.
                h.evaluate(h.act(live, new Counter2Validator.Increment(BigInteger.valueOf(5)), Counter2.increment(s, BigInteger.valueOf(6)), null, null));
            }
        }

        @org.junit.jupiter.api.AfterAll
        static void cleanup() {
            org.junit.jupiter.api.Assumptions.assumeTrue(armed == null, "the cleanup aborts");
        }
    }

    /**
     * #234 r16 (Codex r15 C203): a class cleanup that aborts (an aborted container) after a verdict observation and after a
     * same-key observation makes the run a failure, so it is not evidence: no kill, no confirmation, no same-key vector.
     */
    @Test
    void aCleanupThatAborts_afterAVerdictOrASameKeyObservation_isNeverEvidence() throws Exception {
        for (String mode : List.of("verdict", "sameKey")) {
            var sink = new AikenLegs.Sink();
            AikenLegs.MUTANT.set(new AikenLegs.Mutant("(no mutant: the cleanup regression)", null, sink));
            AbortingCleanupScenario.armed = mode;
            Scenarios.Result r;
            try {
                r = Scenarios.runMethods(List.of(AbortingCleanupScenario.class.getDeclaredMethod("observes")), true,
                        id -> sink.runs().stream().anyMatch(x -> !x.agree() && x.observation() == id));
            } finally {
                AbortingCleanupScenario.armed = null;
                AikenLegs.MUTANT.remove();
            }
            assertEquals(1, sink.runs().size(), mode + ": observed");
            if (mode.equals("verdict")) {
                AikenLegs.Run base = sink.runs().get(0);
                sink.runs().add(new AikenLegs.Run(base.contract(), base.key(), base.call(), true, false, null, null, 0, 0, 0, 0,
                        base.context(), base.source(), base.seq() + 1, base.observation()));
            } else {
                AikenLegs.Run run = sink.runs().get(0);
                assertTrue(!run.aiken() && !run.julc(), "both refuse: " + run);
                // Traced builds record the shared key from the scenario itself; untraced ones name no key there.
                if (AikenLegs.TRACES) assertFalse(sink.sameKeys().isEmpty(), "a same-key observation: " + run);
                else sink.sameKeys().add("(untraced) both refuse");
            }
            assertTrue(sink.complete() && !sink.uncompared(), mode + ": the observations themselves are complete");
            assertTrue(r.failures().stream().anyMatch(f -> f.contains("container(s) aborted")), mode + ": " + r.failures());
            // #234 r17 C208: the container diagnostic is no failed event: the reconciliation stays clean.
            assertTrue(r.failures().stream().noneMatch(f -> f.contains("not recorded")), mode + ": " + r.failures());
            assertFalse(AikenMutationTest.evidence(sink, r), mode + ": never evidence");
        }
    }

    /** A throwable whose description fails: {@code toString} and {@code getMessage} throw {@code thrown} (Codex r14 C196). */
    static final class Undescribable extends AssertionError {
        final java.util.function.Supplier<RuntimeException> thrown;
        final Error error;

        Undescribable(java.util.function.Supplier<RuntimeException> thrown, Error error) {
            this.thrown = thrown;
            this.error = error;
        }

        @Override
        public String getMessage() {
            if (error != null) throw error;
            throw thrown.get();
        }

        @Override
        public String toString() {
            return getMessage();
        }
    }

    /** A VirtualMachineError whose description fails too. */
    static final class UndescribableVm extends InternalError {
        @Override
        public String getMessage() {
            throw new IllegalStateException("toString fails");
        }

        @Override
        public String toString() {
            return getMessage();
        }
    }

    /**
     * Runs Counter2's increment in a mutation sink, adds an earlier disagreement to it (the Aiken leg accepting what JuLC
     * refuses), then evaluates the same context with {@code injected} thrown inside the observer's processing.
     */
    static AikenLegs.Sink afterADisagreement(Throwable injected, Class<? extends Throwable> escapes) {
        var sink = new AikenLegs.Sink();
        AikenLegs.MUTANT.set(new AikenLegs.Mutant("(no mutant: the observer regression)", null, sink));
        try {
            StateHarness<Counter2.State> h = AikenLegs.of(Counter2Client.SPEC);
            var s = new Counter2.State(BigInteger.valueOf(4), OWNER);
            var live = h.live(s, BigInteger.valueOf(3_000_000));
            h.evaluate(h.act(live, new Counter2Validator.Increment(BigInteger.valueOf(5)), Counter2.increment(s, BigInteger.valueOf(5)), null, null));
            AikenLegs.Run base = sink.runs().get(0);
            assertTrue(sink.complete() && !sink.uncompared(), "the run so far is evidence");
            sink.runs().add(new AikenLegs.Run(base.contract(), base.key(), base.call(), true, false, null, null, 0, 0, 0, 0,
                    base.context(), base.source(), base.seq() + 1, base.observation()));
            AikenLegs.FAULT.set(() -> {
                if (injected instanceof Error e) throw e;
                throw (RuntimeException) injected;
            });
            try {
                if (escapes == null) {
                    assertDoesNotThrow(() -> h.evaluateContext(base.key(), base.context()), "escaped the observer");
                } else {
                    Throwable t = assertThrows(escapes, () -> h.evaluateContext(base.key(), base.context()));
                    assertSame(injected, t, "the original VirtualMachineError, rethrown");
                }
            } finally {
                AikenLegs.FAULT.remove();
            }
            assertFalse(sink.complete(), "the failed observation never completed");
            assertEquals(sink.started().get() - 1, sink.completed().get());
            assertTrue(sink.uncompared(), "never compared, never a kill, whatever its verdicts");
            return sink;
        } finally {
            AikenLegs.MUTANT.remove();
        }
    }

    /**
     * #234 r15 (Codex r14 C196, C197): an observation's failure breaks the run by construction (started, never completed),
     * whatever happens while it is described or recorded: a throwable whose toString and getMessage throw, the same as a
     * VirtualMachineError (rethrown, the original, the run broken first), a stack overflow while describing it, and the
     * verdict exception itself thrown inside a mutation run's processing (no exemption). Rule 8's deferred edits likewise.
     */
    @Test
    void anObservationThatFails_breaksTheRun_evenWhenItsFailureCannotBeDescribed() {
        var sink = afterADisagreement(new Undescribable(() -> new IllegalStateException("toString fails"), null), null);
        assertEquals(List.of(AikenLegs.UNDESCRIBED), sink.observerErrors());
        sink = afterADisagreement(new Undescribable(null, new StackOverflowError("while describing")), null);
        assertEquals(List.of(AikenLegs.UNDESCRIBED), sink.observerErrors());
        sink = afterADisagreement(new UndescribableVm(), UndescribableVm.class);
        assertEquals(List.of(AikenLegs.UNDESCRIBED), sink.observerErrors());
        sink = afterADisagreement(new AikenLegs.VerdictFailure("injected inside a mutation run"), null);
        assertEquals(1, sink.observerErrors().size());
        assertTrue(sink.observerErrors().get(0).contains("injected inside a mutation run"), sink.observerErrors().get(0));

        // Rule 8's deferred edits: a failure there, undescribable, leaves its observation uncompleted.
        var raw = new AikenLegs.Sink();
        raw.rawPending().add(() -> { throw new Undescribable(() -> new IllegalStateException("toString fails"), null); });
        raw.rawPending().add(() -> { });
        raw.runRaw();
        assertEquals(2, raw.started().get());
        assertEquals(1, raw.completed().get());
        assertTrue(raw.uncompared());
        var vm = new AikenLegs.Sink();
        var fatal = new UndescribableVm();
        vm.rawPending().add(() -> { throw fatal; });
        assertSame(fatal, assertThrows(UndescribableVm.class, vm::runRaw));
        assertFalse(vm.complete());
    }

    /**
     * #234 r15 (Codex r14 C198): a run is evidence only when every observation completed, nothing is untranslated or
     * failed, and no scenario failed; kill() decides it once, before exporting anything.
     */
    @Test
    void aRunIsEvidence_onlyComplete_andWithoutAScenarioFailure() {
        var sink = new AikenLegs.Sink();
        sink.started().incrementAndGet();
        sink.completed().incrementAndGet();
        assertTrue(AikenMutationTest.evidence(sink, new Scenarios.Result(1, List.of(), List.of())));
        assertTrue(AikenMutationTest.evidence(sink, new Scenarios.Result(1, List.of(), List.of("explained by its own verdict difference"))));
        assertFalse(AikenMutationTest.evidence(sink, new Scenarios.Result(1, List.of("a StackOverflowError while reporting"), List.of())));
        sink.started().incrementAndGet();
        assertFalse(AikenMutationTest.evidence(sink, new Scenarios.Result(1, List.of(), List.of())), "an observation never completed");
    }

    /**
     * #234 r15 (Codex r14 C199): a 100,000-level opaque inline datum through rule 8 in a mutation run (the mutant: the
     * unmutated Aiken script) is compared, edit by edit, without a stack overflow: the raw cache keys it by its byte
     * encoding (r16 C204, stack-safe by construction), and the run stays complete with no disagreement: neither a kill nor a broken run.
     */
    @Test
    void aDeepOpaqueDatum_throughRule8_isCompared_neverAKill() {
        AikenLegs.Run base;
        var first = new AikenLegs.Sink();
        AikenLegs.MUTANT.set(new AikenLegs.Mutant("(no mutant: the observer regression)", null, first));
        try {
            StateHarness<Counter2.State> h = AikenLegs.of(Counter2Client.SPEC);
            var s = new Counter2.State(BigInteger.valueOf(4), OWNER);
            var live = h.live(s, BigInteger.valueOf(3_000_000));
            h.evaluate(h.act(live, new Counter2Validator.Increment(BigInteger.valueOf(5)), Counter2.increment(s, BigInteger.valueOf(5)), null, null));
            base = first.runs().get(0);
        } finally {
            AikenLegs.MUTANT.remove();
        }
        PlutusData deep = PlutusData.integer(7);
        for (int i = 0; i < 100_000; i++) deep = new PlutusData.ConstrData(0, List.of(deep));
        PlutusData ctx = withInlineDatum(base.context(), deep);

        var sink = new AikenLegs.Sink();
        AikenLegs.MUTANT.set(new AikenLegs.Mutant("Counter2", Counter2Client.SPEC.scriptCborHex(), sink));
        try {
            StateHarness<Counter2.State> h = AikenLegs.of(Counter2Client.SPEC);
            h.evaluateContext(base.key(), ctx);
            assertEquals(1, sink.runs().size());
            assertTrue(sink.runs().get(0).aiken() && sink.runs().get(0).julc(), "accepted on both legs");
            assertEquals(1, sink.rawPending().size(), "rule 8 takes it as its arm's first accepted context");
            sink.runRaw();
        } finally {
            AikenLegs.MUTANT.remove();
        }
        assertEquals(List.of(), sink.observerErrors());
        assertTrue(sink.complete(), sink.started() + " started, " + sink.completed() + " completed");
        assertFalse(sink.uncompared());
        long raw = sink.runs().stream().filter(r -> r.key().startsWith("raw ")).count();
        assertTrue(raw > 10, raw + " edits compared");
        assertTrue(sink.runs().stream().allMatch(AikenLegs.Run::agree), "no disagreement: never a kill");
        assertTrue(sink.verdicts().isEmpty(), sink.verdicts().toString());
    }

    /**
     * #253 r7 C338 (b', the coordinator's ruling), in a mutation run (the mutant: the unmutated Aiken script): a jointly
     * accepted context on which the renaming is not one to one (M1VectorsAikenTest's own-policy argument) is no rule-8
     * base. It is counted, generates no edit, takes no slot of its arm, and breaks nothing; the arm's next, translatable
     * context (a 28-byte argument equal to no script hash) takes the slot, and its edits are compared.
     */
    @Test
    void aNonInjectiveContext_inAMutationRun_takesNoSlot_andBreaksNothing() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
        var sink = new AikenLegs.Sink();
        AikenLegs.MUTANT.set(new AikenLegs.Mutant("Vectors", VectorsClient.SPEC.scriptCborHex(), sink));
        try {
            StateHarness<Vectors.State> h = AikenLegs.of(VectorsClient.SPEC);
            var s = M1VectorsAikenTest.vs();
            var live = h.live(s, BigInteger.ZERO);
            byte[] policy = h.policy();
            h.evaluate(h.act(live, new VectorsValidator.Pick(policy, BigInteger.ZERO), Vectors.pick(s, policy, BigInteger.ZERO), null, null));
            assertEquals(1, sink.runs().size());
            assertTrue(sink.runs().get(0).aiken() && sink.runs().get(0).julc(), "accepted on both legs");
            assertEquals(1, sink.nonInjective().get(), "the own-policy argument's context: no rule-8 base");
            assertEquals(0, sink.rawPending().size(), "it generates no edit and takes no slot");
            assertTrue(sink.rawDone().isEmpty(), "no slot taken: " + sink.rawDone());
            byte[] arg = new byte[28];
            for (int i = 0; i < arg.length; i++) arg[i] = (byte) (0x3C + 7 * i);
            assertFalse(java.util.Arrays.equals(arg, policy));
            h.evaluate(h.act(live, new VectorsValidator.Pick(arg, BigInteger.ZERO), Vectors.pick(s, arg, BigInteger.ZERO), null, null));
            assertEquals(1, sink.nonInjective().get(), "a translatable context is a base");
            assertEquals(1, sink.rawPending().size(), "the translatable context takes the arm's slot");
            sink.runRaw();
        } finally {
            AikenLegs.MUTANT.remove();
        }
        assertEquals(List.of(), sink.translationErrors(), "no broken run");
        assertEquals(List.of(), sink.observerErrors());
        assertTrue(sink.complete(), sink.started() + " started, " + sink.completed() + " completed");
        assertFalse(sink.uncompared());
        long raw = sink.runs().stream().filter(r -> r.key().startsWith("raw ")).count();
        assertTrue(raw > 10, raw + " edits compared");
        assertTrue(sink.runs().stream().allMatch(AikenLegs.Run::agree), "no disagreement: never a kill");
    }
}
