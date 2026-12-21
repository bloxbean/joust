package org.julclang.state.examples.dsl;

import org.julclang.core.types.JulcList;
import org.julclang.ledger.Interval;
import org.julclang.ledger.IntervalBound;
import org.julclang.ledger.IntervalBoundType;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.Value;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.Payout;
import org.julclang.state.api.Payouts;
import org.julclang.state.testkit.Attacks;
import org.julclang.state.testkit.StateHarness;
import org.julclang.state.testkit.TxModel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.julclang.state.testkit.StateHarness.T0;
import static org.julclang.state.testkit.StateHarness.WINDOW_MS;
import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 D10 (#234 review D1, D2): the transactions that decide the checks no M1 example decides alone, on the test-only
 * contract {@code Probe} (src/probe/jsc). Each refused transaction is one the method itself accepts (the JVM computes its
 * result), so that only the validator's check can refuse it: both validators must, and a mutant without the check does
 * not. Each accepted one runs the attack suite too.
 */
class ProbeAikenTest {
    static final byte[] OWNER = StateHarness.fill(28, 0xA1), OTHER = StateHarness.fill(28, 0xB2);
    static final BigInteger ADA = BigInteger.valueOf(1_000_000), FUNDS = ADA.multiply(BigInteger.TEN);
    /** The deadline of the live instance: after the harness window, so that late() is accepted in it. */
    static final BigInteger DEADLINE = T0.add(WINDOW_MS).add(BigInteger.valueOf(60_000));

    final StateHarness<Probe.State> h = AikenLegs.of(ProbeClient.SPEC);
    final Probe.State s = new Probe.State(OWNER, BigInteger.ZERO, BigInteger.ZERO, new byte[0], DEADLINE);
    final StateHarness.Live<Probe.State> live = h.live(s, FUNDS);

    @BeforeAll
    static void crypto() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
    }

    /** An action's Ctx: its balance is the instance's funds (the input's lovelace less the deposit). */
    Ctx ctx(BigInteger received) {
        return h.ctx(OWNER, received, FUNDS);
    }

    /** A destroy's Ctx: its balance is the input's lovelace, deposit included. */
    Ctx destroyCtx() {
        return h.ctx(OWNER, BigInteger.ZERO, live.lovelace());
    }

    /** Accepted, with the attack suite and a token of another kind in the state UTxO refused ({@code next}: null for a destroy). */
    void accepted(TxModel tx, Probe.State next) {
        h.assertAccepted(tx);
        Attacks.assertAllRejected(h, tx);
        if (tx.kind != TxModel.Kind.CREATE) M1RefusalsAikenTest.kinds(h, tx, live, next, "a probe call");
    }

    @Test
    void theCallsAsTheRuntimeBuildsThem_areAccepted() {
        Ctx c0 = h.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        accepted(h.create(new ProbeValidator.CreateInstance(h.seed(), DEADLINE, c0), Probe.init(DEADLINE, c0), c0), null);
        Ctx c = ctx(BigInteger.ZERO);
        accepted(h.act(live, new ProbeValidator.Bump(c), Probe.bump(s, c), OWNER, c), Probe.bump(s, c));
        Ctx paid = ctx(ADA);
        accepted(h.act(live, new ProbeValidator.Give(paid), Probe.give(s, paid), OWNER, paid), Probe.give(s, paid));
        // A payable call may receive nothing (received >= 0, at its bound).
        accepted(h.act(live, new ProbeValidator.Give(c), Probe.give(s, c), OWNER, c), Probe.give(s, c));
        accepted(h.act(live, new ProbeValidator.Note(c), Probe.note(s, c), OWNER, c), Probe.note(s, c));
        byte[] three = {1, 2, 3};
        accepted(h.act(live, new ProbeValidator.Store(three), Probe.store(s, three), null, null), Probe.store(s, three));
        var take = Probe.take(s, ADA);
        accepted(h.act(live, new ProbeValidator.Take(ADA), take.state(), take.payouts(), OWNER, null), take.state());
        accepted(h.act(live, new ProbeValidator.Late(c), Probe.late(s, c), OWNER, c), Probe.late(s, c));
        BigInteger part = ADA.multiply(BigInteger.valueOf(3));
        Ctx d = destroyCtx();
        accepted(h.destroy(live, new ProbeValidator.Split(part, BigInteger.ZERO, d), new ProbeValidator.BurnInstance(),
                Probe.split(s, part, BigInteger.ZERO, d), OWNER, d), null);
        // The window's width may be exactly maxValidityMs.
        Ctx widest = new Ctx(OWNER, BigInteger.ZERO, FUNDS, T0, T0.add(BigInteger.valueOf(h.spec().maxValidityMs())));
        Probe.State far = new Probe.State(OWNER, BigInteger.ZERO, BigInteger.ZERO, new byte[0], widest.validTo());
        var farLive = h.live(far, FUNDS);
        h.assertAccepted(h.act(farLive, new ProbeValidator.Bump(widest), Probe.bump(far, widest), OWNER, widest));
    }

    /**
     * ADR-0026 D10 rule 4 (r6): asHash and a map argument's order check, each the only check between the redeemer and
     * acceptance. A 28-byte value and a canonical map are accepted; a 5-byte value and keys out of order are refused by both
     * validators (the JVM refuses both calls too: their would-be states are built by hand), and by no mutant without the check.
     */
    @Test
    void asHashAndAMapArgumentsOrder_areTheOnlyChecks() {
        byte[] h28 = StateHarness.fill(28, 0x5C), h5 = {1, 2, 3, 4, 5};
        accepted(h.act(live, new ProbeValidator.Hash(h28), Probe.hash(s, h28), null, null), Probe.hash(s, h28));
        Probe.State five = new Probe.State(OWNER, BigInteger.ZERO, BigInteger.ZERO, h5, DEADLINE);
        h.assertRejected(h.act(live, new ProbeValidator.Hash(h5), five, null, null), "asHash of 5 bytes");
        org.julclang.core.types.JulcMap<byte[], BigInteger> ordered = org.julclang.core.types.JulcMap.<byte[], BigInteger>empty()
                .insert(OTHER, BigInteger.ONE).insert(OWNER, BigInteger.TWO);   // insert prepends: OWNER (0xA1..) before OTHER (0xB2..)
        accepted(h.act(live, new ProbeValidator.Tally(ordered), Probe.tally(s, ordered), null, null), Probe.tally(s, ordered));
        // The redeemer's map with its two keys swapped (the encoder writes maps canonical, so the swap is made on the data).
        TxModel swapped = h.act(live, new ProbeValidator.Tally(ordered), new Probe.State(OWNER, BigInteger.valueOf(3), BigInteger.ZERO,
                new byte[0], DEADLINE), null, null);
        var ref = swapped.spendRedeemers.keySet().iterator().next();
        var r = (org.julclang.core.PlutusData.ConstrData) swapped.spendRedeemers.get(ref);
        var m = (org.julclang.core.PlutusData.MapData) r.fields().get(0);
        var entries = new java.util.ArrayList<>(m.entries());
        java.util.Collections.reverse(entries);
        var fields = new java.util.ArrayList<>(r.fields());
        fields.set(0, new org.julclang.core.PlutusData.MapData(entries));
        swapped.spendRedeemers.put(ref, new org.julclang.core.PlutusData.ConstrData(r.tag(), fields));
        h.assertRejected(swapped, "map keys out of order (the JVM refuses the call: the would-be state by hand)");
        // Keys of unequal length: the shorter first is canonical (#ff before #0000), whatever the bytes; swapped, refused.
        org.julclang.core.types.JulcMap<byte[], BigInteger> mixed = org.julclang.core.types.JulcMap.<byte[], BigInteger>empty()
                .insert(new byte[]{0, 0}, BigInteger.ONE).insert(new byte[]{(byte) 0xFF}, BigInteger.TWO);
        accepted(h.act(live, new ProbeValidator.Tally(mixed), Probe.tally(s, mixed), null, null), Probe.tally(s, mixed));
        h.assertRejected(withMap(h.act(live, new ProbeValidator.Tally(mixed), Probe.tally(s, mixed), null, null), true, null),
                "a longer key before a shorter one");
        // Three keys, the last two swapped: the order is checked down the whole map, not at its head only
        // (map.keys_data_from's recursion).
        org.julclang.core.types.JulcMap<byte[], BigInteger> three = org.julclang.core.types.JulcMap.<byte[], BigInteger>empty()
                .insert(new byte[]{3}, BigInteger.ONE).insert(new byte[]{2}, BigInteger.ONE).insert(new byte[]{1}, BigInteger.ONE);
        accepted(h.act(live, new ProbeValidator.Tally(three), Probe.tally(s, three), null, null), Probe.tally(s, three));
        TxModel tail = h.act(live, new ProbeValidator.Tally(three), Probe.tally(s, three), null, null);
        var tref = tail.spendRedeemers.keySet().iterator().next();
        var tr = (org.julclang.core.PlutusData.ConstrData) tail.spendRedeemers.get(tref);
        var tentries = new java.util.ArrayList<>(((org.julclang.core.PlutusData.MapData) tr.fields().get(0)).entries());
        java.util.Collections.swap(tentries, 1, 2);
        var tfields = new java.util.ArrayList<>(tr.fields());
        tfields.set(0, new org.julclang.core.PlutusData.MapData(tentries));
        tail.spendRedeemers.put(tref, new org.julclang.core.PlutusData.ConstrData(tr.tag(), tfields));
        h.assertRejected(tail, "the second and third map keys out of order");
        // A later key of 65 bytes, after a 1-byte one (shorter first: canonical): each key is checked, not the first only
        // (map.keys_data_from's key_ok).
        TxModel longTail = h.act(live, new ProbeValidator.Tally(three), new Probe.State(OWNER, BigInteger.TWO, BigInteger.ZERO, new byte[0],
                DEADLINE), null, null);   // the would-be state of the two entries, by hand (the JVM refuses the call)
        var lref = longTail.spendRedeemers.keySet().iterator().next();
        var lr = (org.julclang.core.PlutusData.ConstrData) longTail.spendRedeemers.get(lref);
        var lfields = new java.util.ArrayList<>(lr.fields());
        lfields.set(0, new org.julclang.core.PlutusData.MapData(java.util.List.of(
                new org.julclang.core.PlutusData.Pair(new org.julclang.core.PlutusData.BytesData(new byte[]{1}), new org.julclang.core.PlutusData.IntData(BigInteger.ONE)),
                new org.julclang.core.PlutusData.Pair(new org.julclang.core.PlutusData.BytesData(new byte[65]), new org.julclang.core.PlutusData.IntData(BigInteger.ONE)))));
        longTail.spendRedeemers.put(lref, new org.julclang.core.PlutusData.ConstrData(lr.tag(), lfields));
        h.assertRejected(longTail, "a later map key of 65 bytes");
        // A first key of 65 bytes (a map's Bytes key is at most 64), the only entry.
        h.assertRejected(withMap(h.act(live, new ProbeValidator.Tally(mixed), new Probe.State(OWNER, BigInteger.ONE, BigInteger.ZERO, new byte[0],
                DEADLINE), null, null), false, new byte[65]), "a 65-byte map key");
    }

    /** {@code tx} with its spend redeemer's map (field 0) reversed, or replaced by the one entry {@code key -> 1}. */
    static TxModel withMap(TxModel tx, boolean reverse, byte[] key) {
        var ref = tx.spendRedeemers.keySet().iterator().next();
        var r = (org.julclang.core.PlutusData.ConstrData) tx.spendRedeemers.get(ref);
        var m = (org.julclang.core.PlutusData.MapData) r.fields().get(0);
        var entries = new java.util.ArrayList<>(m.entries());
        if (reverse) java.util.Collections.reverse(entries);
        else entries = new java.util.ArrayList<>(java.util.List.of(new org.julclang.core.PlutusData.Pair(new org.julclang.core.PlutusData.BytesData(key),
                new org.julclang.core.PlutusData.IntData(BigInteger.ONE))));
        var fields = new java.util.ArrayList<>(r.fields());
        fields.set(0, new org.julclang.core.PlutusData.MapData(entries));
        tx.spendRedeemers.put(ref, new org.julclang.core.PlutusData.ConstrData(r.tag(), fields));
        return tx;
    }

    @Test
    void aCallThatIsNotPayable_withLovelaceReceived_isRefused() {
        // context.verify: received == 0 unless payable. The continuing output holds the input plus what was received.
        Ctx c = ctx(ADA);
        h.assertRejected(h.act(live, new ProbeValidator.Bump(c), Probe.bump(s, c), OWNER, c), "bump() is not payable");
    }

    @Test
    void aCallThatIsNotPayable_withANegativeAmountReceived_isRefused() {
        // context.verify: received == 0, in the direction that takes funds out (the continuing output 1 lovelace short).
        Ctx c = ctx(BigInteger.ONE.negate());
        h.assertRejected(h.act(live, new ProbeValidator.Bump(c), Probe.bump(s, c), OWNER, c), "bump() with received = -1");
    }

    @Test
    void aPayableCall_withANegativeAmountReceived_isRefused() {
        // context.verify: received >= 0 when payable (give() never reads it).
        Ctx c = ctx(ADA.negate());
        h.assertRejected(h.act(live, new ProbeValidator.Give(c), Probe.give(s, c), OWNER, c), "a negative amount received");
        // At the bound (#234 review D14): one lovelace taken out of the instance is refused too.
        Ctx one = ctx(BigInteger.ONE.negate());
        h.assertRejected(h.act(live, new ProbeValidator.Give(one), Probe.give(s, one), OWNER, one), "received = -1 on a payable call");
    }

    /**
     * instance.seed_consumed (#234 review D14): the create must spend the seed itself. A transaction spending another
     * output of the seed's transaction (the same id, the next index) and not the seed is refused.
     */
    @Test
    void aCreateSpendingASiblingOfTheSeed_isRefused() {
        Ctx c0 = h.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        TxModel tx = h.create(new ProbeValidator.CreateInstance(h.seed(), DEADLINE, c0), Probe.init(DEADLINE, c0), c0);
        var seed = tx.inputs.get(0);
        assertEquals(h.seed(), seed.outRef());
        tx.inputs.set(0, new org.julclang.ledger.TxInInfo(new org.julclang.ledger.TxOutRef(h.seed().txId(), h.seed().index().add(BigInteger.ONE)),
                seed.resolved()));
        h.assertRejected(tx, "a sibling output of the seed's transaction spent instead of the seed");
    }

    @Test
    void aBalanceOtherThanTheInstances_isRefused() {
        // context.verify: ctx.balance == the instance's funds (note() stores it; the continuing value is unchanged).
        for (BigInteger lie : java.util.List.of(FUNDS.add(BigInteger.ONE), FUNDS.subtract(BigInteger.ONE), live.lovelace())) {
            Ctx c = h.ctx(OWNER, BigInteger.ZERO, lie);
            h.assertRejected(h.act(live, new ProbeValidator.Note(c), Probe.note(s, c), OWNER, c), "the balance " + lie);
        }
    }

    @Test
    void aWindowWiderThanMaxValidity_withTheCtxWidenedToMatch_isRefused() {
        // context.verify: validTo - validFrom <= maxValidityMs. The Ctx and the transaction's range agree (the attack
        // suite widens only the range, which starts_at refuses first).
        BigInteger to = T0.add(BigInteger.valueOf(h.spec().maxValidityMs() + 1));
        Ctx wide = new Ctx(OWNER, BigInteger.ZERO, FUNDS, T0, to);
        Probe.State far = new Probe.State(OWNER, BigInteger.ZERO, BigInteger.ZERO, new byte[0], to);
        var farLive = h.live(far, FUNDS);
        h.assertRejected(h.act(farLive, new ProbeValidator.Bump(wide), Probe.bump(far, wide), OWNER, wide), "a window 1 ms too wide");
        Ctx wideLate = new Ctx(OWNER, BigInteger.ZERO, FUNDS, T0, to);
        h.assertRejected(h.act(farLive, new ProbeValidator.Late(wideLate), Probe.late(far, wideLate), OWNER, wideLate), "late, 1 ms too wide");
    }

    @Test
    void aNextStateOverMaxDatumBytes_isRefused() {
        // instance.continues: datum_fits(next) on an action (inits are covered by M1RefusalsAikenTest).
        byte[] big = new byte[200];
        h.assertRejected(h.act(live, new ProbeValidator.Store(big), Probe.store(s, big), null, null), "a state over 128 bytes");
    }

    /**
     * ADR-0026 D10 rule 3 (r6): the pay pair on a path with no Ctx coupling. take's amount comes from the redeemer alone,
     * so take(-1) reaches both the generated #pay check and payout.paid's positive-amount check. Each masks the other by
     * construction (every pay is followed by paid): both validators refuse; a build without both accepts (the negative
     * payout left unpaid, as a mutation run builds it); a build with either one alone refuses. The JVM refuses the call
     * (#pay), so the would-be state is the input's.
     */
    @Test
    void aNegativePayout_isRefusedByThePayPair() {
        var hn = AikenLegs.of(ProbeClient.SPEC).unpaidNegativePayouts(true);
        var ln = hn.live(s, FUNDS);
        BigInteger minus = BigInteger.ONE.negate();
        hn.assertRejected(hn.act(ln, new ProbeValidator.Take(minus), s, Payouts.of(OWNER, minus), OWNER, null), "take(-1)");
    }

    /**
     * split(-1, 0) (#234 final pass V208): the part comes from the redeemer, unguarded, so only #pay:spend10.1 and
     * payout.paid's positive-amount check refuse it; the two payouts to the owner sum to the balance, paid in one output.
     * In a method of its own (a group mutant killed by an earlier vector of a method ends that method).
     */
    @Test
    void split_aNegativePart_isRefusedByThePayPair() {
        Ctx d = destroyCtx();
        h.assertRejected(h.destroy(live, new ProbeValidator.Split(BigInteger.ONE.negate(), BigInteger.ZERO, d), new ProbeValidator.BurnInstance(),
                Payouts.of(OWNER, live.lovelace()), OWNER, d), "split(-1, 0)");
    }

    /** split(balance + 1, 0) (V208): the second payout, balance - part, is -1; only #pay:spend10.2 and paid's check refuse it. */
    @Test
    void split_aPartOverTheBalance_isRefusedByThePayPair() {
        Ctx d = destroyCtx();
        h.assertRejected(h.destroy(live, new ProbeValidator.Split(live.lovelace().add(BigInteger.ONE), BigInteger.ZERO, d),
                new ProbeValidator.BurnInstance(), Payouts.of(OWNER, live.lovelace()), OWNER, d), "split(balance + 1, 0)");
    }

    /**
     * ADR-0026 D10 rule 4 (r6): payout.paid's {@code bytearray.length(p.to) == 28} decides alone. A state whose owner is a
     * 29-byte key (no ledger signatory has 29 bytes, but the datum decoder reads any byte string as a Key, as JuLC's does),
     * and take(ADA) paid in full to a key credential of those 29 bytes: every other check passes (the signatory is the
     * owner, the output pays the payout), so only the length refuses. Both validators refuse (JuLC's payoutsTagged checks
     * the payee's length too); a build without the check accepts.
     */
    @Test
    void aPayoutToAKeyOfAnotherLength_isRefusedByPaidAlone() {
        byte[] owner29 = StateHarness.fill(29, 0xA1);
        Probe.State s29 = new Probe.State(owner29, BigInteger.ZERO, BigInteger.ZERO, new byte[0], DEADLINE);
        var l29 = h.live(s29, FUNDS);
        TxModel tx = h.act(l29, new ProbeValidator.Take(ADA), s29, Payouts.of(owner29, ADA), owner29, null);
        assertEquals(1, tx.payoutOutputs.size(), "the harness pays the 29-byte key in one output");
        h.assertRejected(tx, "take(ADA) paid to a 29-byte key");
    }

    @Test
    void anActionLeavingLessThanTheDeposit_isRefused() {
        // instance.continues: lovelace >= min_ada (I14: an action never spends the deposit).
        BigInteger amount = FUNDS.add(BigInteger.ONE);
        var take = Probe.take(s, amount);
        h.assertRejected(h.act(live, new ProbeValidator.Take(amount), take.state(), take.payouts(), OWNER, null), "1 lovelace under the deposit");
    }

    @Test
    void twoPayoutsToOneKey_paidOnlyTheLargerOne_areRefused() {
        // payout.paid: the outputs to a key must hold the sum of its payouts, not each one alone.
        BigInteger part = ADA.multiply(BigInteger.valueOf(3));
        Ctx d = destroyCtx();
        JulcList<Payout> payouts = Probe.split(s, part, BigInteger.ZERO, d);
        TxModel tx = h.destroy(live, new ProbeValidator.Split(part, BigInteger.ZERO, d), new ProbeValidator.BurnInstance(), payouts, OWNER, d);
        assertEquals(1, tx.payoutOutputs.size(), "the harness pays one key in one output");
        int i = tx.payoutOutputs.get(0);
        TxOut o = tx.outputs.get(i);
        tx.outputs.set(i, new TxOut(o.address(), Value.lovelace(live.lovelace().subtract(part).max(part)), o.datum(), o.referenceScript()));
        h.assertRejected(tx, "the outputs pay the larger payout only");
    }

    @Test
    void aPayout_besideOtherOutputsToThePayee_isAccepted() {
        // payout.paid reads each output to the payee's key for the tag: an output there with no datum or a datum hash is
        // not tagged (both validators skip it), so a payee's own change beside the payout leaves the destroy accepted.
        // This decides tagged_with's dispatch on a ledger-legal transaction (#227 review R13): reading an inline datum's
        // field from every datum would fail on the no-datum output.
        BigInteger part = ADA.multiply(BigInteger.valueOf(3));
        Ctx d = destroyCtx();
        JulcList<Payout> payouts = Probe.split(s, part, BigInteger.ZERO, d);
        for (var datum : java.util.List.<org.julclang.ledger.OutputDatum>of(new org.julclang.ledger.OutputDatum.NoOutputDatum(),
                new org.julclang.ledger.OutputDatum.OutputDatumHash(new org.julclang.ledger.DatumHash(StateHarness.fill(32, 0x6D))))) {
            for (boolean after : new boolean[]{true, false}) {
                TxModel tx = h.destroy(live, new ProbeValidator.Split(part, BigInteger.ZERO, d), new ProbeValidator.BurnInstance(), payouts, OWNER, d);
                int i = tx.payoutOutputs.get(0);
                TxOut change = new TxOut(tx.outputs.get(i).address(), Value.lovelace(ADA.multiply(BigInteger.TWO)), datum, java.util.Optional.empty());
                tx.outputs.add(after ? i + 1 : i, change);
                if (!after) tx.payoutOutputs.replaceAll(k -> k >= i ? k + 1 : k);
                h.assertAccepted(tx);
            }
        }
    }

    @Test
    void theStateOutput_atAnotherAddressWithThePolicysBytesOrAnotherScript_isRefused() {
        // instance.is_state_address, conjunct by conjunct, on ledger-legal outputs (M3 credential audit): a key address
        // whose hash is the policy's bytes (anyone can pay to it) fails is_script_address; another script's address fails
        // the hash. A create is decided by is_state_address alone (an action's continues also compares the address).
        Ctx c0 = h.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        TxModel base = h.create(new ProbeValidator.CreateInstance(h.seed(), DEADLINE, c0), Probe.init(DEADLINE, c0), c0);
        TxOut o = base.outputs.get(base.stateOutput);
        var script = (org.julclang.ledger.Credential.ScriptCredential) o.address().credential();
        byte[] policy = script.hash().hash();
        var keyed = new org.julclang.ledger.Address(new org.julclang.ledger.Credential.PubKeyCredential(
                new org.julclang.ledger.PubKeyHash(policy)), java.util.Optional.empty());
        var other = new org.julclang.ledger.Address(new org.julclang.ledger.Credential.ScriptCredential(
                new org.julclang.ledger.ScriptHash(StateHarness.fill(28, 0x5C))), java.util.Optional.empty());
        for (var address : java.util.List.of(keyed, other)) {
            TxModel tx = h.create(new ProbeValidator.CreateInstance(h.seed(), DEADLINE, c0), Probe.init(DEADLINE, c0), c0);
            TxOut s0 = tx.outputs.get(tx.stateOutput);
            tx.outputs.set(tx.stateOutput, new TxOut(address, s0.value(), s0.datum(), s0.referenceScript()));
            h.assertRejected(tx, address == keyed ? "the carrier at a key address with the policy's bytes"
                    : "the carrier at another script's address");
        }
    }

    @Test
    void aDestroyThatLeavesFundsUnallocated_isRefused() {
        // The destroy arm's allocated check: the payouts total the input's lovelace plus what was received.
        Ctx d = destroyCtx();
        BigInteger part = ADA;
        JulcList<Payout> payouts = Probe.split(s, part, BigInteger.ONE, d);   // the method returns: only the validator refuses
        h.assertRejected(h.destroy(live, new ProbeValidator.Split(part, BigInteger.ONE, d), new ProbeValidator.BurnInstance(), payouts, OWNER, d),
                "1 lovelace unallocated");
    }

    @Test
    void theBeforeModifier_refusesAWindowEndingAfterTheDeadline() {
        // context.ends_at_or_before (before deadline): validTo <= deadline.
        Ctx c = ctx(BigInteger.ZERO);
        Probe.State due = new Probe.State(OWNER, BigInteger.ZERO, BigInteger.ZERO, new byte[0], c.validTo().subtract(BigInteger.ONE));
        var dueLive = h.live(due, FUNDS);
        h.assertRejected(h.act(dueLive, new ProbeValidator.Late(c), Probe.late(due, c), OWNER, c), "the window ends 1 ms after the deadline");
        Probe.State exact = new Probe.State(OWNER, BigInteger.ZERO, BigInteger.ZERO, new byte[0], c.validTo());
        h.assertAccepted(h.act(h.live(exact, FUNDS), new ProbeValidator.Late(c), Probe.late(exact, c), OWNER, c));
    }

    @Test
    void theAfterModifier_atItsBound() {
        // context.starts_at_or_after (after deadline): validFrom >= deadline. Exactly at the deadline is accepted.
        Ctx c = ctx(BigInteger.ZERO);
        Probe.State at = new Probe.State(OWNER, BigInteger.ZERO, BigInteger.ZERO, new byte[0], c.validFrom());
        var atLive = h.live(at, FUNDS);
        accepted(h.act(atLive, new ProbeValidator.Early(c), Probe.early(at, c), OWNER, c), Probe.early(at, c));
        Probe.State ahead = new Probe.State(OWNER, BigInteger.ZERO, BigInteger.ZERO, new byte[0], c.validFrom().add(BigInteger.ONE));
        h.assertRejected(h.act(h.live(ahead, FUNDS), new ProbeValidator.Early(c), Probe.early(ahead, c), OWNER, c),
                "the window starts 1 ms before the deadline");
    }

    @Test
    void theTimePredicatesInARequire_atTheirBounds() {
        // time.after(t): validFrom >= t; time.before(t): validTo <= t. Each accepted at its bound; 1 ms past it the JVM
        // refuses, and so does each validator, also with the state the body would return without the require.
        Ctx c = ctx(BigInteger.ZERO);
        BigInteger from = c.validFrom(), to = c.validTo();
        accepted(h.act(live, new ProbeValidator.Opens(from, c), Probe.opens(s, from, c), OWNER, c), Probe.opens(s, from, c));
        accepted(h.act(live, new ProbeValidator.Closes(to, c), Probe.closes(s, to, c), OWNER, c), Probe.closes(s, to, c));
        Probe.State bumped = new Probe.State(OWNER, BigInteger.ONE, BigInteger.ZERO, new byte[0], DEADLINE);
        BigInteger late = from.add(BigInteger.ONE), early = to.subtract(BigInteger.ONE);
        assertEquals("not open yet", assertThrows(org.julclang.state.api.RequireException.class, () -> Probe.opens(s, late, c)).getMessage());
        assertEquals("closed", assertThrows(org.julclang.state.api.RequireException.class, () -> Probe.closes(s, early, c)).getMessage());
        AikenLegs.expecting("not open yet", () ->
                h.assertRejected(h.act(live, new ProbeValidator.Opens(late, c), bumped, OWNER, c), "after(validFrom + 1)"));
        AikenLegs.expecting("closed", () ->
                h.assertRejected(h.act(live, new ProbeValidator.Closes(early, c), bumped, OWNER, c), "before(validTo - 1)"));
    }

    @Test
    void aStateOfExactlyMaxDatumBytes_isAccepted_andOneByteMoreIsRefused() {
        // instance.datum_fits: serialised size <= maxDatumBytes (128), decided at the limit.
        int fits = -1;
        for (int n = 0; n < 200 && fits < 0; n++) {
            Probe.State st = new Probe.State(OWNER, BigInteger.ZERO, BigInteger.ZERO, new byte[n], DEADLINE);
            if (org.julclang.core.cbor.PlutusDataCborEncoder.encode(StateHarness.data(st)).length == 128) fits = n;
        }
        assertTrue(fits > 0, "a blob length giving a 128-byte state");
        byte[] exact = new byte[fits], over = new byte[fits + 1];
        accepted(h.act(live, new ProbeValidator.Store(exact), Probe.store(s, exact), null, null), Probe.store(s, exact));
        h.assertRejected(h.act(live, new ProbeValidator.Store(over), Probe.store(s, over), null, null), "a state of 129 bytes");
    }

    @Test
    void boundsOfAnotherShape_areRefused() {
        // context.starts_at / ends_at: a closed lower and an open upper bound, as the ledger builds them. Other shapes are
        // not on a Conway ledger, but the JuLC validator refuses them, so the Aiken one must (I2 on any data).
        Ctx c = ctx(BigInteger.ZERO);
        TxModel open = h.act(live, new ProbeValidator.Bump(c), Probe.bump(s, c), OWNER, c);
        open.range = new Interval(new IntervalBound(new IntervalBoundType.Finite(c.validFrom()), false), open.range.to());
        h.assertRejected(open, "an open lower bound");
        TxModel closed = h.act(live, new ProbeValidator.Bump(c), Probe.bump(s, c), OWNER, c);
        closed.range = new Interval(closed.range.from(), new IntervalBound(new IntervalBoundType.Finite(c.validTo()), true));
        h.assertRejected(closed, "a closed upper bound");
        // An upper bound 1 ms off the Ctx's validTo, the lower bound unchanged (the width stays within the maximum).
        for (long delta : new long[]{-1, 1}) {
            TxModel off = h.act(live, new ProbeValidator.Bump(c), Probe.bump(s, c), OWNER, c);
            off.range = new Interval(off.range.from(), new IntervalBound(new IntervalBoundType.Finite(c.validTo().add(BigInteger.valueOf(delta))), false));
            h.assertRejected(off, "an upper bound " + delta + " ms off validTo");
        }
    }

    @Test
    void anInitialStateOverMaxDatumBytes_isRefused() {
        // The mint arm's datum_fits: init(deadline) stores any Int.
        BigInteger huge = BigInteger.TWO.pow(1000);
        Ctx c0 = h.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        h.assertRejected(h.create(new ProbeValidator.CreateInstance(h.seed(), huge, c0), Probe.init(huge, c0), c0), "an initial state over 128 bytes");
    }

    @Test
    void aStrangerIsRefused() {
        Ctx c = h.ctx(OTHER, BigInteger.ZERO, live.lovelace());   // a destroy's
        var take = Probe.take(s, ADA);
        h.assertRejected(h.act(live, new ProbeValidator.Take(ADA), take.state(), take.payouts(), OTHER, null), "take, signed by a stranger");
        // The requires: the JVM refuses a stranger's bump, give and note, and so does each validator, also with the state
        // the body would return without the require (what a validator missing it would accept).
        Ctx a = h.ctx(OTHER, BigInteger.ZERO, FUNDS), paid = h.ctx(OTHER, ADA, FUNDS);
        for (Object call : java.util.List.<Object>of(new ProbeValidator.Bump(a), new ProbeValidator.Give(paid), new ProbeValidator.Note(a))) {
            Ctx cx = call instanceof ProbeValidator.Give g ? g.ctx() : a;
            String key = call instanceof ProbeValidator.Bump ? "only the owner bumps" : call instanceof ProbeValidator.Give ? "only the owner gives" : "only the owner notes";
            var refused = assertThrows(org.julclang.state.api.RequireException.class, () -> {
                if (call instanceof ProbeValidator.Bump) Probe.bump(s, cx);
                else if (call instanceof ProbeValidator.Give) Probe.give(s, cx);
                else Probe.note(s, cx);
            });
            assertEquals(key, refused.getMessage());
            Probe.State unchecked = call instanceof ProbeValidator.Note
                    ? new Probe.State(OWNER, s.n(), cx.balance(), s.blob(), s.deadline())
                    : new Probe.State(OWNER, s.n().add(BigInteger.ONE), s.seen(), s.blob(), s.deadline());
            AikenLegs.expecting(key, () -> {
                h.assertRejected(h.act(live, call, s, OTHER, cx), key);
                h.assertRejected(h.act(live, call, unchecked, OTHER, cx), key + ", with the body's result");
            });
        }
        h.assertRejected(h.destroy(live, new ProbeValidator.Split(ADA, BigInteger.ZERO, c), new ProbeValidator.BurnInstance(),
                Probe.split(s, ADA, BigInteger.ZERO, c), OTHER, c),
                "split, signed by a stranger");
    }
}
