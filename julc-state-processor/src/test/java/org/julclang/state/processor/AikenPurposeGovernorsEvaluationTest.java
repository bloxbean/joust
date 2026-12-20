package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.Interval;
import org.julclang.ledger.IntervalBound;
import org.julclang.ledger.IntervalBoundType;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TxCert;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.ledger.Voter;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M3, purpose handlers with governors evaluated (ADR-0010 I33): the Rewarder fixture's withdrawal (its Ctx and
 * an argument) and votes, each approved by the params' auditor: a key that signs, or a governor script whose Approvals
 * name this script, the script info's hash as target and the purpose's action code (1002 withdraw, 1004 vote). Same
 * verdict and traces from both backends, including an approval bound to another script info.
 */
class AikenPurposeGovernorsEvaluationTest {

    static final byte[] SCRIPT = AikenEvaluationOrderTest.fill(28, 0x6D);
    static final byte[] AUDITOR = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] GOVERNOR = AikenEvaluationOrderTest.fill(28, 0x6A);
    static final byte[] PAYEE = AikenEvaluationOrderTest.fill(28, 0x0E);
    static final long REWARDS = 2_000_000;
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;

    static Program julc, aiken;
    static byte[] outputVerifier;

    static AikenBackendEndToEndTest.Built built;

    /** D10: every generated conjunct of Rewarder's validator is killed by a vector here, but the open ones (d10-pending.txt). */
    @AfterAll
    static void noSurvivingMutant() throws Exception {
        AikenMutants.assertNoSurvivor(built, "Rewarder", true, AikenMutants.vectors(aiken), p -> true, AikenMutants.pending("rewarder"));
    }

    @BeforeAll
    static void build() throws Exception {
        built = AikenBackendEndToEndTest.build("rewarder", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(built, "Rewarder", true);
        aiken = AikenEvaluationOrderTest.load(built.result().out(), "t.aiken.RewarderValidator");
        String ak = Files.readString(built.project().resolve("validators/rewarder.ak"));
        var v = java.util.regex.Pattern.compile("const output_verifier: ByteArray =\\s+#\"([0-9a-f]+)\"").matcher(ak);
        assertTrue(v.find());
        outputVerifier = HexFormat.of().parseHex(v.group(1));
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/rewarder/Rewarder.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Rewarder.java", java)),
                List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.RewarderValidator");
    }

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    static Credential script(byte[] h) {
        return new Credential.ScriptCredential(new ScriptHash(h));
    }

    static PlutusData params(Credential auditor) {
        return PlutusData.constr(0, auditor.toPlutusData(), b(PAYEE));
    }

    static final PlutusData KEY = params(new Credential.PubKeyCredential(new PubKeyHash(AUDITOR)));
    static final PlutusData GOV = params(script(GOVERNOR));

    static EvalResult same(PlutusData params, PlutusData ctx, boolean accepted) {
        EvalResult j = ValidatorTest.evaluate(julc, params, ctx), a = ValidatorTest.evaluate(aiken, params, ctx);
        AikenMutants.record(aiken, params, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    static void refused(PlutusData params, PlutusData ctx, String trace) {
        EvalResult j = same(params, ctx, false);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
    }

    static byte[] blake224(PlutusData d) {
        return com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash224(org.julclang.core.cbor.PlutusDataCborEncoder.encode(d));
    }

    static PlutusData approvals(byte[] target, long action) {
        return PlutusData.constr(0, PlutusData.list(PlutusData.constr(0, b(SCRIPT), b(target), i(action))));
    }

    // ------------------------------------------------------------------ withdraw

    static PlutusData ctx(byte[] caller, long balance, long to) {
        return PlutusData.constr(0, b(caller), i(0), i(balance), PlutusData.integer(T0), PlutusData.integer(T0.add(BigInteger.valueOf(to))));
    }

    static PlutusData withdrawal(PlutusData ctx, long memo, byte[] signer, PlutusData governorRedeemer) {
        var sb = ScriptContextTestBuilder.rewarding(script(SCRIPT)).redeemer(PlutusData.constr(0, i(74), i(REWARDS), i(memo), ctx))
                .withdrawal(script(SCRIPT), BigInteger.valueOf(REWARDS))
                .signer(new PubKeyHash(signer))
                .validRange(new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                        new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false)))
                .output(new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(PAYEE)), Optional.empty()),
                        Value.lovelace(BigInteger.valueOf(REWARDS)), new OutputDatum.NoOutputDatum(), Optional.empty()))
                .redeemerEntry(new ScriptPurpose.Rewarding(script(outputVerifier)), PlutusData.constr(0,
                        PlutusData.list(PlutusData.constr(0, i(0), PlutusData.constr(0,
                                b(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(SCRIPT)), i(-1)))), PlutusData.list()));
        if (governorRedeemer != null) {
            sb.withdrawal(script(GOVERNOR), BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(script(GOVERNOR)), governorRedeemer);
        }
        return sb.buildPlutusData();
    }

    static final byte[] WITHDRAW_TARGET = blake224(PlutusData.constr(2, script(SCRIPT).toPlutusData()));

    @Test
    void withdraw_approvedByTheAuditor_isAccepted() {
        same(KEY, withdrawal(ctx(AUDITOR, REWARDS, WINDOW.longValueExact()), 1, AUDITOR, null), true);
        same(GOV, withdrawal(ctx(AUDITOR, REWARDS, WINDOW.longValueExact()), 1, AUDITOR, approvals(WITHDRAW_TARGET, 1002)), true);
    }

    @Test
    void withdraw_eachCheck_refusesOnItsOwn() {
        // The payee calls and signs (its ctx is valid), but the auditor's key does not sign.
        refused(KEY, withdrawal(ctx(PAYEE, REWARDS, WINDOW.longValueExact()), 1, PAYEE, null), "withdraw: authorized_0");
        refused(GOV, withdrawal(ctx(AUDITOR, REWARDS, WINDOW.longValueExact()), 1, AUDITOR, approvals(WITHDRAW_TARGET, 1004)), "withdraw: authorized_0");
        refused(GOV, withdrawal(ctx(AUDITOR, REWARDS, WINDOW.longValueExact()), 1, AUDITOR, approvals(AikenEvaluationOrderTest.fill(28, 1), 1002)),
                "withdraw: authorized_0");
        refused(KEY, withdrawal(ctx(AUDITOR, REWARDS - 1, WINDOW.longValueExact()), 1, AUDITOR, null), "withdraw: ctxOk");
        refused(KEY, withdrawal(ctx(AUDITOR, REWARDS, WINDOW.longValueExact() + 1), 1, AUDITOR, null), "withdraw: ctxOk");
        refused(KEY, withdrawal(ctx(AUDITOR, REWARDS, WINDOW.longValueExact()), -1, AUDITOR, null), "memo must not be negative");
        // A malformed governor redeemer fails rather than answering False.
        refused(GOV, withdrawal(ctx(AUDITOR, REWARDS, WINDOW.longValueExact()), 1, AUDITOR, PlutusData.integer(42)), null);
    }

    // ------------------------------------------------------------------ certify (the fallback handler: its index is the target's)

    static PlutusData certifying(long index, byte[] signer, PlutusData governorRedeemer) {
        TxCert cert = new TxCert.RegStaking(script(SCRIPT), Optional.empty());
        var sb = ScriptContextTestBuilder.certifying(BigInteger.valueOf(index), cert).redeemer(PlutusData.UNIT).signer(new PubKeyHash(signer))
                .certificate(new TxCert.UpdateDRep(script(SCRIPT))).certificate(cert);
        if (governorRedeemer != null) {
            sb.withdrawal(script(GOVERNOR), BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(script(GOVERNOR)), governorRedeemer);
        }
        return sb.buildPlutusData();
    }

    static byte[] certTarget(long index) {
        return blake224(PlutusData.constr(3, i(index), new TxCert.RegStaking(script(SCRIPT), Optional.empty()).toPlutusData()));
    }

    /** The fallback handler (governor-approved certify) on certificates carrying a deposit or a refund (F19 on #226). */
    @Test
    void certify_withADepositOrRefund_inTheFallback() {
        var deposit = Optional.of(BigInteger.valueOf(2_000_000));
        TxCert reg = new TxCert.RegStaking(script(SCRIPT), deposit);
        PlutusData ctx = ScriptContextTestBuilder.certifying(BigInteger.ONE, reg).redeemer(PlutusData.UNIT).signer(new PubKeyHash(AUDITOR))
                .certificate(new TxCert.UnRegStaking(script(SCRIPT), deposit)).certificate(reg).buildPlutusData();
        same(KEY, ctx, true);
        refused(KEY, ScriptContextTestBuilder.certifying(BigInteger.ONE, reg).redeemer(PlutusData.UNIT).signer(new PubKeyHash(PAYEE))
                .certificate(new TxCert.UnRegStaking(script(SCRIPT), deposit)).certificate(reg).buildPlutusData(), "certify: authorized_0");
        // The unregistration itself, with its refund: not judged by either.
        TxCert unreg = new TxCert.UnRegStaking(script(SCRIPT), deposit);
        refused(KEY, ScriptContextTestBuilder.certifying(BigInteger.ZERO, unreg).redeemer(PlutusData.UNIT).signer(new PubKeyHash(AUDITOR))
                .certificate(unreg).buildPlutusData(), null);
    }

    @Test
    void certify_approvedForItsIndex_isAccepted_andForAnotherRefused() {
        same(KEY, certifying(1, AUDITOR, null), true);
        same(GOV, certifying(1, AUDITOR, approvals(certTarget(1), 1003)), true);
        refused(KEY, certifying(1, PAYEE, null), "certify: authorized_0");
        refused(GOV, certifying(1, AUDITOR, approvals(certTarget(0), 1003)), "certify: authorized_0");
        refused(GOV, certifying(1, AUDITOR, approvals(certTarget(1), 1004)), "certify: authorized_0");
    }

    @Test
    void anUnhandledPurpose_failsInTheFallback() {
        // Proposing: no handler in either validator; the fallback (which serves certify here) fails on it.
        var p = new org.julclang.ledger.ProposalProcedure(BigInteger.ONE, script(SCRIPT), new org.julclang.ledger.GovernanceAction.InfoAction());
        refused(KEY, ScriptContextTestBuilder.proposing(BigInteger.ZERO, p).redeemer(PlutusData.UNIT).signer(new PubKeyHash(AUDITOR))
                .buildPlutusData(), null);
    }

    // ------------------------------------------------------------------ vote

    static PlutusData voting(byte[] signer, PlutusData governorRedeemer) {
        Voter voter = new Voter.DRepVoter(script(SCRIPT));
        var sb = ScriptContextTestBuilder.voting(voter).redeemer(PlutusData.UNIT).signer(new PubKeyHash(signer));
        if (governorRedeemer != null) {
            sb.withdrawal(script(GOVERNOR), BigInteger.ZERO).redeemerEntry(new ScriptPurpose.Rewarding(script(GOVERNOR)), governorRedeemer);
        }
        PlutusData ctx = sb.buildPlutusData();
        PlutusData votes = PlutusData.map(new PlutusData.Pair(voter.toPlutusData(), PlutusData.map(new PlutusData.Pair(
                PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(32, 0x71)), i(0)), PlutusData.constr(1)))));
        return AikenPurposesEvaluationTest.withTxInfoField(ctx, 12, votes);
    }

    static final byte[] VOTE_TARGET = blake224(PlutusData.constr(4, new Voter.DRepVoter(script(SCRIPT)).toPlutusData()));

    @Test
    void vote_approvedByTheAuditor_isAccepted_andOtherwiseRefused() {
        same(KEY, voting(AUDITOR, null), true);
        same(GOV, voting(AUDITOR, approvals(VOTE_TARGET, 1004)), true);
        refused(KEY, voting(PAYEE, null), "vote: authorized_0");
        refused(GOV, voting(AUDITOR, approvals(WITHDRAW_TARGET, 1004)), "vote: authorized_0");
        refused(GOV, voting(AUDITOR, approvals(VOTE_TARGET, 1002)), "vote: authorized_0");
    }
}
