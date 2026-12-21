package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.ledger.Credential;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TxInInfo;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Codex's review r10 on #238: two locals JuLC computes as statements, which the Aiken library left behind an earlier
 * answer of False, so a value JuLC cannot read failed untraced on JuLC and traced the earlier check on Aiken (D12: eager
 * where JuLC is eager).
 * <ul>
 *   <li>C31: a deposit's {@code claimed} (JuLC's loop over the registry's claims, before
 *   {@code ok && distinct && spent && claimed}). A claim whose value JuLC refuses (the contract's reserved token, a
 *   negative quantity, an integer), crossed with a missing deposit input (Stall sell) or a repeated destination
 *   (Twice give).</li>
 *   <li>C32: {@code authorized}'s {@code forbidden}, {@code withdrawn} and {@code bound} (JuLC's scriptApproves computes
 *   the three in that order). Withdrawals JuLC cannot read as a map, crossed with an approval for another action
 *   (Treasury freeze, Board audit) or a forbidden governor (Board audit).</li>
 * </ul>
 * Every row asserts the same verdict and the same traces from both validators.
 */
class AikenStrictLocalsTest {

    @BeforeAll
    static void build() throws Exception {
        AikenDepositsEvaluationTest.build();
        AikenDslReviewEvaluationTest.build();
        AikenPlainPathEvaluationTest.build();
    }

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    static List<String> traces(EvalResult r) {
        return r.traces() == null ? List.of() : r.traces();
    }

    static PlutusData ada(long q) {
        return PlutusData.map(new PlutusData.Pair(b(new byte[0]), PlutusData.map(new PlutusData.Pair(b(new byte[0]), i(q)))));
    }

    static PlutusData token(byte[] policy, byte[] name) {
        return PlutusData.map(new PlutusData.Pair(b(policy), PlutusData.map(new PlutusData.Pair(b(name), i(1)))));
    }

    // ================================================================== C31: the claim fold

    /** Claim values JuLC's methodValue refuses (the claimant's reserved token, a negative quantity, an integer). */
    static LinkedHashMap<String, PlutusData> badClaimValues(byte[] policy, byte[] id) {
        var m = new LinkedHashMap<String, PlutusData>();
        m.put("the reserved token", token(policy, id));
        m.put("a negative lovelace quantity", ada(-1));
        m.put("an integer", i(7));
        return m;
    }

    /** The Stall's registry, its one claim (by the stall's input, on output 1) holding {@code value}. */
    static PlutusData stallRegistry(PlutusData value) {
        return PlutusData.constr(0, PlutusData.list(), PlutusData.list(PlutusData.constr(0, i(1),
                AikenDepositsEvaluationTest.ref(AikenDepositsEvaluationTest.STALL_IN), value, AikenDepositsEvaluationTest.MEMO)));
    }

    static EvalResult stall(PlutusData ctx, boolean accepted) {
        return AikenDepositsEvaluationTest.same(AikenDepositsEvaluationTest.julcStall, AikenDepositsEvaluationTest.aikenStall,
                AikenDepositsEvaluationTest.PARAMS, ctx, accepted);
    }

    @Test
    void c31_aClaimJulcCannotRead_failsTheSale_evenWithoutThePotsInput() {
        PlutusData fee = ada(AikenDepositsEvaluationTest.FEE);
        // Controls: accepted; the Pot's input missing alone is `settle: deposited` on both.
        stall(AikenDepositsEvaluationTest.sale(stallRegistry(fee), true), true);
        assertTrue(traces(stall(AikenDepositsEvaluationTest.sale(stallRegistry(fee), false), false)).contains("settle: deposited"));
        for (var e : badClaimValues(AikenDepositsEvaluationTest.STALL, AikenDepositsEvaluationTest.STALL_ID).entrySet()) {
            // The claim alone: untraced on both. Crossed with the missing input: untraced too (JuLC's claimed is computed).
            assertEquals(List.of(), traces(stall(AikenDepositsEvaluationTest.sale(stallRegistry(e.getValue()), true), false)), e.getKey());
            assertEquals(List.of(), traces(stall(AikenDepositsEvaluationTest.sale(stallRegistry(e.getValue()), false), false)),
                    e.getKey() + ", the Pot's input missing");
        }
    }

    /** Twice give(1 ADA): two deposits into one Pot (distinct is False), both claims holding {@code value}. */
    static PlutusData give(PlutusData value) {
        long x = 1_000_000;
        PlutusData s = PlutusData.constr(0, b(AikenDslReviewEvaluationTest.OWNER), i(0));
        PlutusData pot = PlutusData.constr(0, b(AikenDslReviewEvaluationTest.OWNER), i(0), i(0));
        PlutusData claim = PlutusData.constr(0, i(1), AikenDslReviewEvaluationTest.ref(AikenDslReviewEvaluationTest.OWN), value,
                b(AikenDslReviewEvaluationTest.OWNER));
        long in = AikenDslReviewEvaluationTest.IN;
        return ScriptContextTestBuilder.spending(AikenDslReviewEvaluationTest.OWN, s)
                .redeemer(PlutusData.constr(0, i(x), AikenDslReviewEvaluationTest.ctx(AikenDslReviewEvaluationTest.OWNER, 2 * x,
                        in - AikenDslReviewEvaluationTest.minAda("Twice"))))
                .input(new TxInInfo(AikenDslReviewEvaluationTest.OWN, AikenDslReviewEvaluationTest.stateOut(s,
                        AikenDslReviewEvaluationTest.lovelace(in), AikenDslReviewEvaluationTest.ID)))
                .input(new TxInInfo(AikenDslReviewEvaluationTest.POT_IN, AikenDslReviewEvaluationTest.potAt(pot, in)))
                .output(AikenDslReviewEvaluationTest.stateOut(PlutusData.constr(0, b(AikenDslReviewEvaluationTest.OWNER), i(1)),
                        AikenDslReviewEvaluationTest.lovelace(in), AikenDslReviewEvaluationTest.ID))
                .output(AikenDslReviewEvaluationTest.potAt(PlutusData.constr(0, b(AikenDslReviewEvaluationTest.OWNER), i(2 * x), i(2)), in + 2 * x))
                .signer(new PubKeyHash(AikenDslReviewEvaluationTest.OWNER)).validRange(AikenDslReviewEvaluationTest.window())
                .redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(AikenDslReviewEvaluationTest.outputVerifier))),
                        PlutusData.constr(0, PlutusData.list(), PlutusData.list(claim, claim)))
                .buildPlutusData();
    }

    static final PlutusData TWICE_PARAMS = PlutusData.constr(0, PlutusData.constr(0, b(AikenDslReviewEvaluationTest.POT),
            b(AikenDslReviewEvaluationTest.POT_ID)));

    @Test
    void c31_aClaimJulcCannotRead_failsTheGive_evenWithARepeatedDestination() {
        // The control: the repeated destination alone (honest claims) is `settle: deposited` on both.
        AikenDslReviewEvaluationTest.refused("Twice", TWICE_PARAMS, give(ada(1_000_000)), "settle: deposited");
        for (var e : badClaimValues(AikenDslReviewEvaluationTest.POLICY, AikenDslReviewEvaluationTest.ID).entrySet()) {
            assertEquals(List.of(), AikenDslReviewEvaluationTest.same("Twice", TWICE_PARAMS, give(e.getValue()), false).traces(),
                    e.getKey() + ", crossed with the repeated destination");
        }
    }

    // ================================================================== C32: authorized's three locals

    /** {@code ctx} with transaction-info field 6 (the withdrawals) replaced by {@code w} (raw). */
    static PlutusData withWithdrawals(PlutusData ctx, PlutusData w) {
        var info = AikenLedgerValueParityTest.txInfo(ctx);
        return AikenLedgerValueParityTest.withTxInfo(ctx, AikenLedgerValueParityTest.with(info, 6, w));
    }

    static final byte[] GUARDIAN = AikenEvaluationOrderTest.fill(28, 0x9A);
    static final PlutusData GUARDED = PlutusData.constr(0, PlutusData.constr(1, b(GUARDIAN)), i(1_000_000));

    /** Treasury freeze(True) by the guardian script, withdrawn from, its redeemer approving {@code action} on the instance. */
    static PlutusData freeze(long action) {
        PlutusData before = AikenDslReviewEvaluationTest.treasuryState(1, false), after = AikenDslReviewEvaluationTest.treasuryState(1, true);
        Credential g = new Credential.ScriptCredential(new ScriptHash(GUARDIAN));
        PlutusData call = PlutusData.constr(3, PlutusData.constr(1), PlutusData.list(PlutusData.constr(2, PlutusData.constr(1))));
        PlutusData approval = PlutusData.constr(0, PlutusData.list(PlutusData.constr(0, b(AikenDslReviewEvaluationTest.POLICY),
                b(AikenDslReviewEvaluationTest.ID), i(action))));
        long in = AikenDslReviewEvaluationTest.IN;
        return ScriptContextTestBuilder.spending(AikenDslReviewEvaluationTest.OWN, before).redeemer(call)
                .input(new TxInInfo(AikenDslReviewEvaluationTest.OWN, AikenDslReviewEvaluationTest.stateOut(before,
                        AikenDslReviewEvaluationTest.lovelace(in), AikenDslReviewEvaluationTest.ID)))
                .output(AikenDslReviewEvaluationTest.stateOut(after, AikenDslReviewEvaluationTest.lovelace(in), AikenDslReviewEvaluationTest.ID))
                .withdrawal(g, java.math.BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(g), approval)
                .buildPlutusData();
    }

    @Test
    void c32_withdrawalsJulcCannotRead_failTheFreeze_evenWithAnApprovalForAnotherAction() {
        AikenDslReviewEvaluationTest.same("Treasury", GUARDED, freeze(3), true);
        assertEquals(List.of(), AikenDslReviewEvaluationTest.same("Treasury", GUARDED, withWithdrawals(freeze(3), i(7)), false).traces());
        AikenDslReviewEvaluationTest.refused("Treasury", GUARDED, freeze(2), "Freeze: authorized_0");
        assertEquals(List.of(), AikenDslReviewEvaluationTest.same("Treasury", GUARDED, withWithdrawals(freeze(2), i(7)), false).traces(),
                "crossed: JuLC reads the withdrawals before bound");
    }

    @Test
    void c32_withdrawalsJulcCannotRead_failTheAudit_whetherTheGovernorApprovesAnotherActionOrIsForbidden() {
        PlutusData p = AikenPlainPathEvaluationTest.params(1, AikenPlainPathEvaluationTest.script(AikenPlainPathEvaluationTest.GOVERNOR));
        // Board audit: approved; another action; unreadable withdrawals alone; crossed.
        AikenPlainPathEvaluationTest.same(p, AikenPlainPathEvaluationTest.audit(p, AikenPlainPathEvaluationTest.approvals(3)), true);
        PlutusData other = AikenPlainPathEvaluationTest.audit(p, AikenPlainPathEvaluationTest.approvals(2));
        assertTrue(traces(AikenPlainPathEvaluationTest.same(p, other, false)).contains("Audit: authorized_0"));
        assertEquals(List.of(), traces(AikenPlainPathEvaluationTest.same(p, withWithdrawals(
                AikenPlainPathEvaluationTest.audit(p, AikenPlainPathEvaluationTest.approvals(3)), i(7)), false)));
        assertEquals(List.of(), traces(AikenPlainPathEvaluationTest.same(p, withWithdrawals(other, i(7)), false)));
        // A forbidden governor (the contract's own script): refused with the key alone, untraced with the withdrawals.
        PlutusData own = AikenPlainPathEvaluationTest.params(1, AikenPlainPathEvaluationTest.script(AikenPlainPathEvaluationTest.POLICY));
        PlutusData forbidden = auditBy(AikenPlainPathEvaluationTest.POLICY);
        assertTrue(traces(AikenPlainPathEvaluationTest.same(own, forbidden, false)).contains("Audit: authorized_0"));
        assertEquals(List.of(), traces(AikenPlainPathEvaluationTest.same(own, withWithdrawals(forbidden, i(7)), false)),
                "a forbidden governor crossed with unreadable withdrawals: JuLC reads them after forbidden");
    }

    /** Board audit withdrawn from the governor script {@code h}, its redeemer approving the audit (action 3). */
    static PlutusData auditBy(byte[] h) {
        PlutusData s = AikenPlainPathEvaluationTest.state(AikenPlainPathEvaluationTest.keys(AikenPlainPathEvaluationTest.K1,
                AikenPlainPathEvaluationTest.K2), 2, 3);
        Credential gov = new Credential.ScriptCredential(new ScriptHash(h));
        return AikenPlainPathEvaluationTest.spend(s, PlutusData.constr(3))
                .output(AikenPlainPathEvaluationTest.stateOut(AikenPlainPathEvaluationTest.state(AikenPlainPathEvaluationTest.keys(
                        AikenPlainPathEvaluationTest.K1, AikenPlainPathEvaluationTest.K2), 2, 0), AikenPlainPathEvaluationTest.IN))
                .withdrawal(gov, java.math.BigInteger.ZERO)
                .redeemerEntry(new ScriptPurpose.Rewarding(gov), AikenPlainPathEvaluationTest.approvals(3))
                .buildPlutusData();
    }
}
