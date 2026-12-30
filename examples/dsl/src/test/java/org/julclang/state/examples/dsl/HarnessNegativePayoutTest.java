package org.julclang.state.examples.dsl;

import org.julclang.ledger.Credential;
import org.julclang.ledger.TxOut;
import org.julclang.state.api.Payouts;
import org.julclang.state.testkit.StateHarness;
import org.julclang.state.testkit.TxModel;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The testkit's payout outputs (ADR-0026 D10): by default a negative payout gets its output and the ledger rule refuses the
 * transaction; {@link StateHarness#unpaidNegativePayouts} (a mutation run's option alone) leaves it unpaid instead, so
 * the validator decides. The default is what every other test relies on.
 */
class HarnessNegativePayoutTest {

    static final byte[] OWNER = StateHarness.fill(28, 0x0A);
    static final byte[] BOB = StateHarness.fill(28, 0xB0);

    static boolean paysTo(TxModel tx, byte[] who) {
        for (TxOut o : tx.outputs) {
            if (o.address().credential() instanceof Credential.PubKeyCredential pk && Arrays.equals(pk.hash().hash(), who)) return true;
        }
        return false;
    }

    static TxModel negativePay(StateHarness<Counter2.State> h) {
        var s = new Counter2.State(BigInteger.valueOf(4), OWNER);
        var live = h.live(s, BigInteger.valueOf(5_000_000));
        return h.act(live, new Counter2Validator.Increment(BigInteger.ONE), new Counter2.State(BigInteger.valueOf(5), OWNER),
                Payouts.of(BOB, BigInteger.valueOf(-1)), null, null);
    }

    @Test
    void byDefault_aNegativePayoutGetsItsOutput_andTheLedgerRuleRefusesTheTransaction() {
        var h = StateHarness.of(Counter2Client.SPEC);
        TxModel tx = negativePay(h);
        assertTrue(paysTo(tx, BOB), "the default keeps the negative payout's output");
        var v = h.evaluate(tx);
        assertFalse(v.accepted());
        assertEquals(java.util.Set.of("LEDGER"), v.results().keySet(), "refused by the ledger rule, before any validator: " + v.results());
    }

    @Test
    void theMutationRunsOption_leavesItUnpaid_andTheValidatorDecides() {
        var h = StateHarness.of(Counter2Client.SPEC).unpaidNegativePayouts(true);
        TxModel tx = negativePay(h);
        assertFalse(paysTo(tx, BOB), "the option leaves the negative payout unpaid");
        var v = h.evaluate(tx);
        assertFalse(v.accepted());
        assertFalse(v.results().containsKey("LEDGER"), "the validator ran: " + v.results());
        // Off again, the harness is back to the default.
        assertTrue(paysTo(negativePay(h.unpaidNegativePayouts(false)), BOB));
    }
}
