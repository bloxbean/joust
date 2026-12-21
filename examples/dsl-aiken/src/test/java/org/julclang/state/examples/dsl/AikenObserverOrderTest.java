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
                        base.context(), base.source(), base.seq() + 1));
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

    /** Armed only by the regression below (unarmed, as Gradle runs it, it passes): a scenario that overflows its stack. */
    static class OverflowingScenario {
        static volatile boolean armed;
        static final java.util.concurrent.atomic.AtomicInteger DIFFERENCES = new java.util.concurrent.atomic.AtomicInteger();

        @Test
        void overflows() {
            if (!armed) return;
            DIFFERENCES.incrementAndGet();   // a verdict difference of its own, then the overflow
            throw new StackOverflowError("injected");
        }
    }

    /** #234 r14: a scenario failing with a VirtualMachineError after its own verdict difference is a failure, never explained. */
    @Test
    void aStackOverflowAfterAVerdictDifference_isNeverExplained() throws Exception {
        OverflowingScenario.armed = true;
        try {
            var r = Scenarios.runMethods(List.of(OverflowingScenario.class.getDeclaredMethod("overflows")), true,
                    OverflowingScenario.DIFFERENCES::get);
            assertEquals(List.of(), r.explained());
            assertEquals(1, r.failures().size(), r.failures().toString());
            assertTrue(r.failures().get(0).contains("StackOverflowError"), r.failures().get(0));
        } finally {
            OverflowingScenario.armed = false;
        }
    }
}
