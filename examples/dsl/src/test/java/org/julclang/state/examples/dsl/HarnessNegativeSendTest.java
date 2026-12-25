package org.julclang.state.examples.dsl;

import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.TxOut;
import org.julclang.state.api.Assets;
import org.julclang.state.api.Payouts;
import org.julclang.state.api.Sends;
import org.julclang.state.runtime.Transition;
import org.julclang.state.testkit.StateHarness;
import org.julclang.state.testkit.TxModel;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The testkit's send outputs (ADR-0026 D10, #234 V208): by default a send of a negative quantity gets its output and the
 * ledger rule refuses the transaction; {@link StateHarness#unsentNegativeSends} (a mutation run's option alone) leaves it
 * unsent instead, so the validator decides. A send of positive quantities keeps its output either way. The default is what
 * every other test relies on.
 */
class HarnessNegativeSendTest {

    static final byte[] OWNER = StateHarness.fill(28, 0x0A);
    static final byte[] BOB = StateHarness.fill(28, 0xB0);
    static final byte[] CAROL = StateHarness.fill(28, 0xC0);
    static final byte[] POLICY = StateHarness.fill(28, 0x70);
    static final byte[] NAME = {0x4E};

    static boolean sendsTo(TxModel tx, byte[] who) {
        for (TxOut o : tx.outputs) {
            if (o.address().credential() instanceof Credential.PubKeyCredential pk && Arrays.equals(pk.hash().hash(), who)) return true;
        }
        return false;
    }

    /** Coins' close with two sends: a negative quantity to Bob and a positive one to Carol. */
    static TxModel negativeSend(StateHarness<Coins.State> h) {
        Address bob = StateHarness.pkhAddress(BOB), carol = StateHarness.pkhAddress(CAROL);
        var s = new Coins.State(OWNER, bob, BigInteger.ZERO, NAME);
        var held = h.held(s, BigInteger.valueOf(5_000_000), Assets.of(POLICY, NAME, BigInteger.TEN));
        var sends = Sends.add(Sends.of(bob, Assets.of(POLICY, NAME, BigInteger.valueOf(-3)), new OutputDatum.NoOutputDatum()),
                carol, Assets.of(POLICY, NAME, BigInteger.TWO), new OutputDatum.NoOutputDatum());
        Transition<Coins.State> t = Transition.full(null, Payouts.none(), sends, Assets.none(), Assets.none());
        var ctx = h.ctx(OWNER, BigInteger.ZERO, BigInteger.valueOf(5_000_000));
        return h.stepWith(held, new CoinsValidator.Close(ctx), new CoinsValidator.BurnInstance(), t, null, OWNER, ctx, null);
    }

    @Test
    void byDefault_aNegativeSendGetsItsOutput_andTheLedgerRuleRefusesTheTransaction() {
        var h = StateHarness.of(CoinsClient.SPEC);
        TxModel tx = negativeSend(h);
        assertTrue(sendsTo(tx, BOB), "the default keeps the negative send's output");
        assertTrue(sendsTo(tx, CAROL));
        var v = h.evaluate(tx);
        assertFalse(v.accepted());
        assertEquals(java.util.Set.of("LEDGER"), v.results().keySet(), "refused by the ledger rule, before any validator: " + v.results());
    }

    @Test
    void theMutationRunsOption_leavesItUnsent_keepsTheOthers_andTheValidatorDecides() {
        var h = StateHarness.of(CoinsClient.SPEC).unsentNegativeSends(true);
        TxModel tx = negativeSend(h);
        assertFalse(sendsTo(tx, BOB), "the option leaves the negative send unsent");
        assertTrue(sendsTo(tx, CAROL), "a positive send keeps its output");
        assertEquals(1, tx.sendOutputs.size());
        var v = h.evaluate(tx);
        assertFalse(v.accepted());
        assertFalse(v.results().containsKey("LEDGER"), "the validator ran: " + v.results());
        // Off again, the harness is back to the default.
        assertTrue(sendsTo(negativeSend(h.unsentNegativeSends(false)), BOB));
    }
}
