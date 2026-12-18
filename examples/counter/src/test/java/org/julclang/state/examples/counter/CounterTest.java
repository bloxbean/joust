package org.julclang.state.examples.counter;

import org.julclang.ledger.TxId;
import org.julclang.ledger.TxOutRef;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.Payouts;
import org.julclang.state.api.RequireException;
import org.julclang.state.testkit.Attacks;
import org.julclang.state.testkit.StateHarness;
import org.julclang.state.testkit.TransitionCoverage;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The same Counter source, tested two ways:
 * 1. plain JVM unit tests of the developer's methods (no chain, no compiler);
 * 2. the generated CounterValidator, as compiled by the build, evaluated against runtime-shaped transactions, plus the
 *    attack suite on each of them.
 */
class CounterTest {

    static final byte[] ALICE = StateHarness.fill(28, 0x11);
    static final byte[] BOB = StateHarness.fill(28, 0x22);

    final StateHarness<Counter.State> h = StateHarness.of(CounterClient.SPEC);

    @Nested
    class PlainJava {
        @Test
        void incrementResetClose() {
            var s0 = Counter.init(h.ctx(ALICE, BigInteger.ZERO, BigInteger.ZERO));
            var s1 = Counter.increment(s0, BigInteger.valueOf(5));
            var s2 = Counter.increment(s1, BigInteger.TWO);
            assertEquals(BigInteger.valueOf(7), Counter.count(s2));
            assertEquals(BigInteger.ZERO, Counter.reset(s2).count());
        }

        @Test
        void rulesFailOnTheJvmWithTheirMessage() {
            var s = Counter.init(h.ctx(ALICE, BigInteger.ZERO, BigInteger.ZERO));
            var e = assertThrows(RequireException.class, () -> Counter.increment(s, BigInteger.ZERO));
            assertEquals("increment must be positive", e.getMessage());
        }
    }

    @Nested
    class OnChain {

        Ctx aliceCtx(BigInteger balance) {
            return h.ctx(ALICE, BigInteger.ZERO, balance);
        }

        @Test
        void coverageCountsTheEvaluatedRedeemerAndOnlyAcceptedTransactionsPassTheGate() {
            var coverage = TransitionCoverage.of(Counter.class);
            h.coverage(coverage);
            assertEquals(4, coverage.calls().size());
            Ctx ctx = aliceCtx(BigInteger.ZERO);
            var state = Counter.init(ctx);
            h.assertAccepted(h.create(new CounterValidator.CreateInstance(h.seed(), ctx), state, ctx));
            var live = h.live(state, BigInteger.ZERO);
            h.assertAccepted(h.act(live, new CounterValidator.Increment(BigInteger.TEN),
                    Counter.increment(state, BigInteger.TEN), null, null));
            h.assertRejected(h.act(live, new CounterValidator.Reset(), Counter.reset(state), BOB, null), "wrong owner");
            var snapshot = coverage.calls();
            assertEquals(new TransitionCoverage.Call("action", "reset", 0, 1), snapshot.get(2));
            coverage.assertMinimum(50);
            var failure = assertThrows(AssertionError.class, () -> coverage.assertMinimum(51));
            assertEquals("2/4 transitions covered, expected at least 51%. Missing [action:reset, destroy:close]", failure.getMessage());
            h.assertAccepted(h.act(live, new CounterValidator.Reset(), Counter.reset(state), ALICE, null));
            Ctx close = aliceCtx(live.lovelace());
            h.assertAccepted(h.destroy(live, new CounterValidator.Close(close), new CounterValidator.BurnInstance(),
                    Counter.close(state, close), ALICE, close));
            coverage.assertMinimum(100);
            assertEquals(4, coverage.calls().stream().mapToLong(TransitionCoverage.Call::accepted).sum());
            assertEquals(0, snapshot.get(2).accepted());
            assertThrows(IllegalArgumentException.class, () -> coverage.assertMinimum(101));
        }

        @Test
        void aSecondInputWithTheSameShortReferenceCannotHideARejectedCall() {
            var coverage = TransitionCoverage.of(Counter.class);
            h.coverage(coverage);
            var state = Counter.init(aliceCtx(BigInteger.ZERO));
            var live = h.live(state, BigInteger.ZERO);
            var tx = h.act(live, new CounterValidator.Increment(BigInteger.TEN), state, null, null);
            var hash = live.ref().txId().hash().clone();
            hash[31] ^= 1;
            var other = new TxOutRef(new TxId(hash), live.ref().index());
            var combined = h.withInstance(tx, StateHarness.fill(32, 0x25), other, state,
                    new CounterValidator.Increment(BigInteger.TEN), Counter.increment(state, BigInteger.TEN), live.lovelace());
            var verdict = h.evaluate(combined);
            assertEquals(2, verdict.results().size());
            assertFalse(verdict.spend(live.ref()).isSuccess());
            assertTrue(verdict.spend(other).isSuccess());
            assertThrows(IllegalArgumentException.class, () -> verdict.spend(h.seed()));
            assertEquals(new TransitionCoverage.Call("action", "increment", 0, 2), coverage.calls().get(1));
            assertThrows(AssertionError.class, () -> coverage.assertMinimum(1));
        }

        @Test
        void create() {
            Ctx ctx = aliceCtx(BigInteger.ZERO);
            var tx = h.create(new CounterValidator.CreateInstance(h.seed(), ctx), Counter.init(ctx), ctx);
            System.out.println("[create] " + h.assertAccepted(tx));
            System.out.println("  attacks rejected: " + Attacks.assertAllRejected(h, tx));
        }

        @Test
        void create_wrongInitialState_rejected() {
            Ctx ctx = aliceCtx(BigInteger.ZERO);
            var bogus = new Counter.State(BigInteger.valueOf(1000), ALICE);
            h.assertRejected(h.create(new CounterValidator.CreateInstance(h.seed(), ctx), bogus, ctx), "initial state != init()");
        }

        @Test
        void create_ownerIsSomeoneElse_rejected() {
            Ctx ctx = aliceCtx(BigInteger.ZERO);
            var stolen = new Counter.State(BigInteger.ZERO, BOB);
            h.assertRejected(h.create(new CounterValidator.CreateInstance(h.seed(), ctx), stolen, ctx), "owner != caller");
        }

        @Test
        void increment_byAnyone() {
            var live = h.live(new Counter.State(BigInteger.valueOf(3), ALICE), BigInteger.ZERO);
            var next = Counter.increment(live.state(), BigInteger.TEN);          // the client computes this on the JVM
            var tx = h.act(live, new CounterValidator.Increment(BigInteger.TEN), next, null, null);
            System.out.println("[increment] " + h.assertAccepted(tx));
            System.out.println("  attacks rejected: " + Attacks.assertAllRejected(h, tx));
        }

        @Test
        void increment_wrongResult_rejected() {
            var live = h.live(new Counter.State(BigInteger.valueOf(3), ALICE), BigInteger.ZERO);
            var cheat = new Counter.State(BigInteger.valueOf(999), ALICE);
            h.assertRejected(h.act(live, new CounterValidator.Increment(BigInteger.TEN), cheat, null, null), "wrong next state");
        }

        @Test
        void increment_nonPositive_rejectedOnChainToo() {
            var live = h.live(new Counter.State(BigInteger.valueOf(3), ALICE), BigInteger.ZERO);
            h.assertRejected(h.act(live, new CounterValidator.Increment(BigInteger.ZERO), live.state(), null, null),
                    "Require.that(by > 0)");
        }

        @Test
        void increment_hugeNumberCannotOutgrowTheDatum() {
            var live = h.live(new Counter.State(BigInteger.valueOf(3), ALICE), BigInteger.ZERO);
            var by = BigInteger.TEN.pow(400);    // ~170 bytes, over maxDatumBytes = 128
            var next = Counter.increment(live.state(), by);
            h.assertRejected(h.act(live, new CounterValidator.Increment(by), next, null, null), "datum over maxDatumBytes");
        }

        @Test
        void reset_byOwner() {
            var live = h.live(new Counter.State(BigInteger.valueOf(42), ALICE), BigInteger.ZERO);
            var tx = h.act(live, new CounterValidator.Reset(), Counter.reset(live.state()), ALICE, null);
            System.out.println("[reset] " + h.assertAccepted(tx));
            System.out.println("  attacks rejected: " + Attacks.assertAllRejected(h, tx));
        }

        @Test
        void reset_byNonOwner_rejected() {
            var live = h.live(new Counter.State(BigInteger.valueOf(42), ALICE), BigInteger.ZERO);
            h.assertRejected(h.act(live, new CounterValidator.Reset(), Counter.reset(live.state()), BOB, null),
                    "@OnlyOwner");
        }

        @Test
        void close_paysEverythingBackToTheOwner() {
            var live = h.live(new Counter.State(BigInteger.valueOf(42), ALICE), BigInteger.ZERO);
            Ctx ctx = aliceCtx(live.lovelace());          // in @Destroy, balance is everything, deposit included
            var payouts = Counter.close(live.state(), ctx);
            var tx = h.destroy(live, new CounterValidator.Close(ctx), new CounterValidator.BurnInstance(), payouts, ALICE, ctx);
            System.out.println("[close] " + h.assertAccepted(tx));
            System.out.println("  attacks rejected: " + Attacks.assertAllRejected(h, tx));
        }

        @Test
        void close_keepingPartOfTheDeposit_rejected() {
            var live = h.live(new Counter.State(BigInteger.valueOf(42), ALICE), BigInteger.ZERO);
            Ctx ctx = aliceCtx(live.lovelace());
            var short1 = Payouts.of(ALICE, live.lovelace().subtract(BigInteger.ONE));
            h.assertRejected(h.destroy(live, new CounterValidator.Close(ctx), new CounterValidator.BurnInstance(), short1, ALICE, ctx),
                    "destroy must allocate everything");
        }

        @Test
        void close_doubleSatisfaction_rejected() {
            // Two counters of Alice closed in one tx, with only one instance's payout output present.
            var a = h.live(new Counter.State(BigInteger.ONE, ALICE), BigInteger.ZERO);
            var b = new StateHarness.Live<>(new org.julclang.ledger.TxOutRef(
                    new org.julclang.ledger.TxId(StateHarness.fill(32, 0x7B)), BigInteger.ZERO),
                    new Counter.State(BigInteger.TWO, ALICE), a.lovelace());
            Ctx ctx = aliceCtx(a.lovelace());
            var txA = h.destroy(a, new CounterValidator.Close(ctx), new CounterValidator.BurnInstance(),
                    Counter.close(a.state(), ctx), ALICE, ctx);
            var txB = h.destroy(b, new CounterValidator.Close(ctx), new CounterValidator.BurnInstance(),
                    Counter.close(b.state(), ctx), ALICE, ctx);
            h.assertRejected(Attacks.sharedPayouts(txA, txB), "one payout output satisfying two instances");
        }
    }
}
