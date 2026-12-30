package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2, the plain path of ADR-0009 evaluated: the Board fixture built by both backends (traces on, its params
 * applied to both) and run on the same script contexts. Every case must get the same verdict and the same traces from
 * the Aiken validator as from the JuLC one: quorum (of the params, of the state), quorum shapes (state and params, at
 * create), @AuthorizedBy (a key, a governor script and its Approvals, a malformed redeemer), invariants (one reading the
 * params), events and a settling destroy, and the I8 order (a failing require before a False check).
 */
class AikenPlainPathEvaluationTest {

    static final byte[] K1 = AikenEvaluationOrderTest.fill(28, 0x11);
    static final byte[] K2 = AikenEvaluationOrderTest.fill(28, 0x22);
    static final byte[] K3 = AikenEvaluationOrderTest.fill(28, 0x33);
    static final byte[] OWNER = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] GOVERNOR = AikenEvaluationOrderTest.fill(28, 0x99);
    static final byte[] POLICY = AikenEvaluationOrderTest.POLICY;
    static final byte[] ID = AikenEvaluationOrderTest.ID;
    static final TxOutRef OWN = AikenEvaluationOrderTest.OWN;
    static final long IN = 20_000_000;
    static final long CAP = 5_000_000;

    static Program julc;
    static Program aiken;

    @BeforeAll
    static void build() throws Exception {
        var built = AikenBackendEndToEndTest.build("board", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.BoardValidator");
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/board/Board.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Board.java", java)), List.of("-Ajoust.traces=true"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.BoardValidator");
    }

    // ------------------------------------------------------------------ data

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    static PlutusData keys(byte[]... ks) {
        var l = new ArrayList<PlutusData>();
        for (byte[] k : ks) l.add(b(k));
        return PlutusData.list(l.toArray(PlutusData[]::new));
    }

    static PlutusData key(byte[] h) {
        return PlutusData.constr(0, b(h));
    }

    static PlutusData script(byte[] h) {
        return PlutusData.constr(1, b(h));
    }

    static PlutusData state(PlutusData members, long need, long spent, PlutusData keeper) {
        return PlutusData.constr(0, b(OWNER), keeper, members, i(need), i(spent));
    }

    static PlutusData state(PlutusData members, long need, long spent) {
        return state(members, need, spent, key(K3));
    }

    static PlutusData params(long boardQuorum, PlutusData auditor) {
        return PlutusData.constr(0, keys(K1, K2), i(boardQuorum), auditor, i(CAP));
    }

    static final PlutusData PARAMS = params(1, key(K3));

    static TxOut stateOut(PlutusData datum, long lovelace) {
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(lovelace)).merge(Value.singleton(new PolicyId(POLICY), new TokenName(ID), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    static TxOut payout(byte[] to, long lovelace) {
        PlutusData tag = PlutusData.constr(0, b(OWN.txId().hash()), PlutusData.integer(OWN.index()));
        return new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(to)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(lovelace)), new OutputDatum.OutputDatumInline(tag), Optional.empty());
    }

    /** A spend of the instance (holding {@code datum}, {@code IN} lovelace) with {@code call}, signed by {@code signers}. */
    static ScriptContextTestBuilder spend(PlutusData datum, PlutusData call, byte[]... signers) {
        var sb = ScriptContextTestBuilder.spending(OWN, datum).redeemer(call).input(new TxInInfo(OWN, stateOut(datum, IN)));
        for (byte[] s : signers) sb.signer(new PubKeyHash(s));
        return sb;
    }

    /** Both validators on {@code ctx} with {@code params}: the same verdict and the same traces. */
    static EvalResult same(PlutusData params, PlutusData ctx, boolean accepted) {
        EvalResult j = ValidatorTest.evaluate(julc, params, ctx), a = ValidatorTest.evaluate(aiken, params, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does");
        return j;
    }

    static void sameFailure(PlutusData ctx, String trace) {
        EvalResult j = same(PARAMS, ctx, false);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
    }

    // ------------------------------------------------------------------ quorum, quorum shape, invariants (setMembers)

    static PlutusData setMembers(PlutusData members, long need) {
        return PlutusData.constr(1, members, i(need));
    }

    @Test
    void setMembers_byAQuorumOfTheMembers_isAccepted() {
        PlutusData s = state(keys(K1, K2), 2, 0);
        PlutusData next = state(keys(K1, K2, K3), 2, 0);
        same(PARAMS, spend(s, setMembers(keys(K1, K2, K3), 2), K1, K2).output(stateOut(next, IN)).buildPlutusData(), true);
    }

    @Test
    void setMembers_withoutAQuorum_isRefused() {
        PlutusData s = state(keys(K1, K2), 2, 0);
        PlutusData next = state(keys(K1, K2, K3), 2, 0);
        sameFailure(spend(s, setMembers(keys(K1, K2, K3), 2), K1).output(stateOut(next, IN)).buildPlutusData(), "SetMembers: quorum");
    }

    @Test
    void setMembers_leavingNoMember_breaksAnInvariantAndTheQuorumShape() {
        PlutusData s = state(keys(K1, K2), 2, 0);
        PlutusData next = state(keys(), 2, 0);
        sameFailure(spend(s, setMembers(keys(), 2), K1, K2).output(stateOut(next, IN)).buildPlutusData(), "SetMembers: invariant_1");
    }

    @Test
    void setMembers_outOfOrder_breaksTheQuorumShape() {
        PlutusData s = state(keys(K1, K2), 2, 0);
        PlutusData next = state(keys(K2, K1), 2, 0);
        sameFailure(spend(s, setMembers(keys(K2, K1), 2), K1, K2).output(stateOut(next, IN)).buildPlutusData(), "SetMembers: quorumShape_2");
    }

    // ------------------------------------------------------------------ the params quorum, events, an invariant on the params

    static PlutusData spendCall(byte[] to, long amount, PlutusData events) {
        return PlutusData.constr(0, b(to), i(amount), events);
    }

    static PlutusData spentEvents(byte[] to, long amount) {
        return PlutusData.list(PlutusData.constr(0, b(to), i(amount)));
    }

    @Test
    void spend_byTheBoard_paysWithItsEvents() {
        PlutusData s = state(keys(K1, K2), 2, 0);
        PlutusData next = state(keys(K1, K2), 2, 1_000_000);
        same(PARAMS, spend(s, spendCall(K3, 1_000_000, spentEvents(K3, 1_000_000)), K1)
                .output(stateOut(next, IN - 1_000_000)).output(payout(K3, 1_000_000)).buildPlutusData(), true);
    }

    @Test
    void spend_withoutTheBoard_isRefused() {
        PlutusData s = state(keys(K1, K2), 2, 0);
        PlutusData next = state(keys(K1, K2), 2, 1_000_000);
        sameFailure(spend(s, spendCall(K3, 1_000_000, spentEvents(K3, 1_000_000)), K3)
                .output(stateOut(next, IN - 1_000_000)).output(payout(K3, 1_000_000)).buildPlutusData(), "Spend: quorum");
    }

    @Test
    void spend_ofZero_withoutTheBoard_tracesTheRequire() {
        // I8 order: the transition runs before the conjunction, so its require wins over the False quorum.
        PlutusData s = state(keys(K1, K2), 2, 0);
        sameFailure(spend(s, spendCall(K3, 0, spentEvents(K3, 0)), K3).output(stateOut(s, IN)).buildPlutusData(),
                "amount must be positive");
    }

    @Test
    void spend_beyondTheCap_breaksTheParamsInvariant() {
        PlutusData s = state(keys(K1, K2), 2, 0);
        PlutusData next = state(keys(K1, K2), 2, CAP + 1);
        sameFailure(spend(s, spendCall(K3, CAP + 1, spentEvents(K3, CAP + 1)), K1)
                .output(stateOut(next, IN - CAP - 1)).output(payout(K3, CAP + 1)).buildPlutusData(), "Spend: invariant_0");
    }

    @Test
    void spend_withOtherEvents_isRefused() {
        PlutusData s = state(keys(K1, K2), 2, 0);
        PlutusData next = state(keys(K1, K2), 2, 1_000_000);
        sameFailure(spend(s, spendCall(K3, 1_000_000, spentEvents(K3, 999_999)), K1)
                .output(stateOut(next, IN - 1_000_000)).output(payout(K3, 1_000_000)).buildPlutusData(), "Spend: eventsOk");
    }

    // ------------------------------------------------------------------ @AuthorizedBy: a key, a governor script

    @Test
    void stamp_signedByTheKeeper_isAccepted_andByAnotherKeyRefused() {
        PlutusData s = state(keys(K1, K2), 2, 0);
        PlutusData call = PlutusData.constr(2, i(7), PlutusData.list(PlutusData.constr(1, i(7))));
        same(PARAMS, spend(s, call, K3).output(stateOut(s, IN)).buildPlutusData(), true);
        sameFailure(spend(s, call, K1).output(stateOut(s, IN)).buildPlutusData(), "Stamp: authorized_0");
    }

    static PlutusData approvals(long action) {
        return PlutusData.constr(0, PlutusData.list(PlutusData.constr(0, b(POLICY), b(ID), i(action))));
    }

    static PlutusData audit(PlutusData params, PlutusData governorRedeemer) {
        PlutusData s = state(keys(K1, K2), 2, 3);
        Credential gov = new Credential.ScriptCredential(new ScriptHash(GOVERNOR));
        var sb = spend(s, PlutusData.constr(3)).output(stateOut(state(keys(K1, K2), 2, 0), IN))
                .withdrawal(gov, BigInteger.ZERO);
        if (governorRedeemer != null) sb.redeemerEntry(new ScriptPurpose.Rewarding(gov), governorRedeemer);
        return sb.buildPlutusData();
    }

    @Test
    void audit_approvedByTheParamsGovernor_isAccepted() {
        PlutusData p = params(1, script(GOVERNOR));
        same(p, audit(p, approvals(3)), true);
        same(p, audit(p, null), true);   // a native script (no redeemer) approves what it is withdrawn for
    }

    @Test
    void audit_approvingAnotherAction_isRefused() {
        PlutusData p = params(1, script(GOVERNOR));
        EvalResult j = same(p, audit(p, approvals(2)), false);
        assertTrue(j.traces().contains("Audit: authorized_0"), j.traces().toString());
    }

    /**
     * A governor's Rewarding redeemer in 13 shapes around the approval {@code match} = (policy, target, action), with
     * JuLC's verdict for each (ValidatorGenerator's approves(): the cast checks nothing; field 0 is read as a list; every
     * element is read, its policy, then its target only if the policy matches, then its action). {@code other} is a
     * policy that is not {@code policy}. Shared by the contracts that use @AuthorizedBy (ADR-0026 F23).
     */
    static LinkedHashMap<String, Map.Entry<PlutusData, Boolean>> approvalShapes(byte[] policy, byte[] target, long action, byte[] other) {
        PlutusData match = PlutusData.constr(0, b(policy), b(target), i(action));
        PlutusData bad = PlutusData.integer(0);
        var cases = new LinkedHashMap<String, Map.Entry<PlutusData, Boolean>>();
        cases.put("malformed after the match", Map.entry(PlutusData.constr(0, PlutusData.list(match, bad)), false));
        cases.put("malformed before the match", Map.entry(PlutusData.constr(0, PlutusData.list(bad, match)), false));
        cases.put("other policy, int target, before", Map.entry(PlutusData.constr(0, PlutusData.list(PlutusData.constr(0, b(other), i(1), i(2)), match)), true));
        cases.put("other policy, int target, after", Map.entry(PlutusData.constr(0, PlutusData.list(match, PlutusData.constr(0, b(other), i(1), i(2)))), true));
        cases.put("same policy, int target, after", Map.entry(PlutusData.constr(0, PlutusData.list(match, PlutusData.constr(0, b(policy), i(1), i(2)))), false));
        cases.put("bytes action, after", Map.entry(PlutusData.constr(0, PlutusData.list(match, PlutusData.constr(0, b(policy), b(target), b(target)))), false));
        cases.put("approval with an extra field", Map.entry(PlutusData.constr(0, PlutusData.list(PlutusData.constr(0, b(policy), b(target), i(action), i(9)))), true));
        cases.put("approval with a missing field, after", Map.entry(PlutusData.constr(0, PlutusData.list(match, PlutusData.constr(0, b(other), b(target)))), true));
        cases.put("approval of tag 1", Map.entry(PlutusData.constr(0, PlutusData.list(PlutusData.constr(1, b(policy), b(target), i(action)))), true));
        cases.put("approvals with an extra field", Map.entry(PlutusData.constr(0, PlutusData.list(match), i(0)), true));
        cases.put("approvals of tag 1", Map.entry(PlutusData.constr(1, PlutusData.list(match)), true));
        cases.put("not a list", Map.entry(PlutusData.constr(0, i(0)), false));
        cases.put("an integer", Map.entry(bad, false));
        return cases;
    }

    /** The 13 shapes on Audit (the params governor approves Audit = 3 on the instance): JuLC's verdict and traces, both. */
    @Test
    void audit_governorRedeemerOfEveryShape_sameVerdictsAndTraces() {
        PlutusData p = params(1, script(GOVERNOR));
        for (var e : approvalShapes(POLICY, ID, 3, GOVERNOR).entrySet()) {
            PlutusData ctx = audit(p, e.getValue().getKey());
            EvalResult j = ValidatorTest.evaluate(julc, p, ctx), a = ValidatorTest.evaluate(aiken, p, ctx);
            assertEquals(e.getValue().getValue(), j.isSuccess(), e.getKey() + ", JuLC: " + j);
            assertEquals(j.isSuccess(), a.isSuccess(), e.getKey() + ", Aiken: " + a);
            assertEquals(j.traces(), a.traces(), e.getKey() + ": the Aiken validator traces as the JuLC one does");
        }
    }

    @Test
    void audit_withAMalformedGovernorRedeemer_failsAlike() {
        PlutusData p = params(1, script(GOVERNOR));
        EvalResult j = same(p, audit(p, PlutusData.integer(42)), false);
        assertFalse(j.traces().contains("Audit: authorized_0"), j.traces().toString());
    }

    @Test
    void audit_withAMalformedParamsCredential_getsTheSameVerdict() {
        // Raw data (ADR-0026 M2, #236 M1): the validator decides the params credential's constructor as JuLC does. An
        // unknown tag, a missing hash, or an extra field, in the params credential the arm authorises with.
        for (PlutusData cred : List.of(PlutusData.constr(2, b(GOVERNOR)), PlutusData.constr(1), PlutusData.constr(0),
                PlutusData.constr(1, b(GOVERNOR), b(GOVERNOR)), PlutusData.integer(1))) {
            PlutusData p = params(1, cred);
            EvalResult j = ValidatorTest.evaluate(julc, p, audit(p, approvals(3)));
            EvalResult a = ValidatorTest.evaluate(aiken, p, audit(p, approvals(3)));
            assertEquals(j.isSuccess(), a.isSuccess(), cred + ": JuLC " + j + " / Aiken " + a);
            assertEquals(j.traces(), a.traces(), cred + ": " + a);
        }
    }

    // ------------------------------------------------------------------ the settling destroy

    @Test
    void close_paysTheOwnerWithNoEvents() {
        PlutusData s = state(keys(K1, K2), 2, 0);
        PlutusData ctx = PlutusData.constr(0, b(OWNER), i(0), i(IN), i(AikenEvaluationOrderTest.T0.longValueExact()),
                i(AikenEvaluationOrderTest.T0.longValueExact() + 120_000));
        var interval = new org.julclang.ledger.Interval(
                new org.julclang.ledger.IntervalBound(new org.julclang.ledger.IntervalBoundType.Finite(AikenEvaluationOrderTest.T0), true),
                new org.julclang.ledger.IntervalBound(new org.julclang.ledger.IntervalBoundType.Finite(
                        AikenEvaluationOrderTest.T0.add(BigInteger.valueOf(120_000))), false));
        PlutusData ok = spend(s, PlutusData.constr(4, ctx, PlutusData.list()), OWNER).validRange(interval)
                .mint(Value.singleton(new PolicyId(POLICY), new TokenName(ID), BigInteger.ONE.negate()))
                .output(payout(OWNER, IN)).buildPlutusData();
        same(PARAMS, ok, true);
        PlutusData events = spend(s, PlutusData.constr(4, ctx, PlutusData.list(PlutusData.constr(1, i(1)))), OWNER).validRange(interval)
                .mint(Value.singleton(new PolicyId(POLICY), new TokenName(ID), BigInteger.ONE.negate()))
                .output(payout(OWNER, IN)).buildPlutusData();
        sameFailure(events, "Close: eventsOk");
    }

    // ------------------------------------------------------------------ create: params quorum, invariants, quorum shape

    static PlutusData create(PlutusData members, long need) {
        var seed = AikenEvaluationOrderTest.SEED;
        byte[] id = AikenEvaluationOrderTest.seededId();
        PlutusData seedData = PlutusData.constr(0, b(seed.txId().hash()), PlutusData.integer(seed.index()));
        PlutusData ctx = PlutusData.constr(0, b(OWNER), i(0), i(0), i(AikenEvaluationOrderTest.T0.longValueExact()),
                i(AikenEvaluationOrderTest.T0.longValueExact() + 120_000));
        var interval = new org.julclang.ledger.Interval(
                new org.julclang.ledger.IntervalBound(new org.julclang.ledger.IntervalBoundType.Finite(AikenEvaluationOrderTest.T0), true),
                new org.julclang.ledger.IntervalBound(new org.julclang.ledger.IntervalBoundType.Finite(
                        AikenEvaluationOrderTest.T0.add(BigInteger.valueOf(120_000))), false));
        Value token = Value.singleton(new PolicyId(POLICY), new TokenName(id), BigInteger.ONE);
        PlutusData initial = state(members, need, 0);
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY))
                .redeemer(PlutusData.constr(0, seedData, members, i(need), key(K3), ctx))
                .input(new TxInInfo(seed, new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(OWNER)), Optional.empty()),
                        Value.lovelace(BigInteger.valueOf(50_000_000)), new OutputDatum.NoOutputDatum(), Optional.empty())))
                .mint(token).signer(new PubKeyHash(OWNER)).validRange(interval)
                .output(new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty()),
                        Value.lovelace(BigInteger.valueOf(3_800_000)).merge(token), new OutputDatum.OutputDatumInline(initial), Optional.empty()))
                .buildPlutusData();
    }

    @Test
    void create_isAccepted_andAMalformedParamsQuorumRefused() {
        same(PARAMS, create(keys(K1, K2), 2), true);
        EvalResult j = same(params(3, key(K3)), create(keys(K1, K2), 2), false);
        assertTrue(j.traces().contains("create: paramsQuorum_0"), j.traces().toString());
    }

    @Test
    void create_withoutMembers_breaksAnInvariant() {
        EvalResult j = same(PARAMS, create(keys(), 1), false);
        assertTrue(j.traces().contains("create: invariant_1"), j.traces().toString());
    }
}
