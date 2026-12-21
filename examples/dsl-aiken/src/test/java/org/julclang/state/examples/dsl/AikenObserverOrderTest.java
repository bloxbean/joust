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
 * #234 r12 C187, through the real observer ({@link AikenLegs#of}): the harness orders an ordinary transaction's values where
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
}
