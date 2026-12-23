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
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.ledger.Voter;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.testkit.ScriptContextTestBuilder;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M3, purpose handlers with governors evaluated (ADR-0010 I33): the Rewarder fixture's withdrawal (its Ctx and
 * an argument) and votes, each approved by the params' auditor: a key that signs, or a governor script whose Approvals
 * name this script, the script info's hash as target and the purpose's action code (1002 withdraw, 1004 vote). Same
 * verdict and traces from both backends, including an approval bound to another script info.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenPurposeGovernorsEvaluationTest {

    static final byte[] SCRIPT = AikenEvaluationOrderTest.fill(28, 0x6D);
    static final byte[] AUDITOR = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] GOVERNOR = AikenEvaluationOrderTest.fill(28, 0x6A);
    static final byte[] PAYEE = AikenEvaluationOrderTest.fill(28, 0x0E);
    static final long REWARDS = 2_000_000;
    static long minAda;
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;

    static Program julc, aiken;
    static byte[] outputVerifier;

    static AikenBackendEndToEndTest.Built built;

    /** D10: every generated conjunct of Rewarder's validator is killed by a vector here, but the listed DEAD ones. */
    @AfterAll
    @org.junit.jupiter.api.Timeout(value = AikenMutants.MUTATION_RUN_MINUTES, unit = java.util.concurrent.TimeUnit.MINUTES)
    static void noSurvivingMutant() throws Exception {
        // ADR r12: the spend's instance kind, killed by bump with its state token 29 bytes long (aTokenOfAnotherKind_isRefused).
        AikenMutants.assertKinds(built, "Rewarder", true, AikenMutants.vectors(aiken), java.util.Map.of(), List.of());
        AikenMutants.assertNoSurvivor(built, "Rewarder", true, AikenMutants.vectors(aiken), p -> true, java.util.Set.of(
                // collect returns Sends.of(payee, lovelace(amount)), whose total is lovelace(amount) for every amount
                // (boundary: withdraw_markerAmountAndSends_eachAlone's amounts 0 and -1, refused alike elsewhere).
                "purpose:WITHDRAW: ok__5",
                // vote returns true for every vote, so `all` holds whenever the votes are read (boundary: the accepted votes).
                "purpose:VOTE: ok__3",
                // #244 r7: every settlement call passes the literal [] as payouts (assertSettlePaysNothing): paid is True.
                "settle: paid"));
        AikenMutants.assertSettlePaysNothing(built, "rewarder");
        // F33: each is contract-masked; the contract code mutated, member by member. The create's datumFits is one
        // conjunct with the datum's equality since #238 r9 (C29: JuLC's one datumOk local), killed alone by any wrong
        // datum; its size half is no separate mutation point.
        String lib = "lib/t/aiken/rewarder/transitions.ak";
        AikenMutants.assertMaskBroken(built, "Rewarder", true, java.util.Set.of("purpose:WITHDRAW: ok__5"),
                lib, AikenMutants.inFn("collect", "value: value.lovelace(amount),", "value: value.lovelace(amount - 1),"), AikenMutants.vectors(aiken));
        // vote's answer has no reader but the check: the pair alone (Staked kills the same generated check alone).
        AikenMutants.assertMaskPair(built, "Rewarder", true, "purpose:VOTE: ok__3", lib, AikenMutants.inFn("vote", "  True", "  False"),
                List.of(new AikenMutants.Vector(KEY, voting(AUDITOR, null))));
    }

    @BeforeAll
    static void build() throws Exception {
        built = AikenBackendEndToEndTest.build("rewarder", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(built, "Rewarder", true);
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.RewarderValidator");
        String ak = Files.readString(AikenTestSupport.validatorFile(built.project(), "rewarder"));
        var v = java.util.regex.Pattern.compile("const output_verifier: ByteArray =\\s+#\"([0-9a-f]+)\"").matcher(ak);
        assertTrue(v.find());
        outputVerifier = HexFormat.of().parseHex(v.group(1));
        var ma = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(ak);
        assertTrue(ma.find());
        minAda = Long.parseLong(ma.group(1));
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
        EvalResult j = AikenRawContextGate.evaluate(julc, params, ctx), a = AikenRawContextGate.evaluate(aiken, params, ctx);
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

    // ------------------------------------------------------------------ authorized's three locals (#238 r10 C32)

    /**
     * Review r10 on #238 (Codex C32) on M3's governed purposes: JuLC's scriptApproves computes {@code forbidden},
     * {@code withdrawn} and {@code bound} as statements before its {@code &&}, so unreadable withdrawals (transaction-info
     * field 6 an integer) fail untraced even where the approval is for another action or the governor is forbidden.
     * Crossed rows on certify and vote (neither reads the withdrawals elsewhere), with their controls.
     */
    @Test
    void authorized_readsTheWithdrawalsWhereJulcReadsThem_onCertifyAndVote() {
        PlutusData bad = i(7);
        // certify: approved; the withdrawals alone; another action; crossed.
        same(GOV, certifying(1, AUDITOR, approvals(certTarget(1), 1003)), true);
        assertEquals(List.of(), same(GOV, AikenPurposesEvaluationTest.withTxInfoField(certifying(1, AUDITOR, approvals(certTarget(1), 1003)), 6, bad),
                false).traces());
        refused(GOV, certifying(1, AUDITOR, approvals(certTarget(1), 1004)), "certify: authorized_0");
        assertEquals(List.of(), same(GOV, AikenPurposesEvaluationTest.withTxInfoField(certifying(1, AUDITOR, approvals(certTarget(1), 1004)), 6, bad),
                false).traces(), "crossed: JuLC reads the withdrawals before bound");
        // vote: the same four.
        same(GOV, voting(AUDITOR, approvals(VOTE_TARGET, 1004)), true);
        assertEquals(List.of(), same(GOV, AikenPurposesEvaluationTest.withTxInfoField(voting(AUDITOR, approvals(VOTE_TARGET, 1004)), 6, bad),
                false).traces());
        refused(GOV, voting(AUDITOR, approvals(VOTE_TARGET, 1002)), "vote: authorized_0");
        assertEquals(List.of(), same(GOV, AikenPurposesEvaluationTest.withTxInfoField(voting(AUDITOR, approvals(VOTE_TARGET, 1002)), 6, bad),
                false).traces(), "crossed: JuLC reads the withdrawals before bound");
        // A forbidden governor (this script itself as the auditor): refused, traced; untraced with unreadable withdrawals.
        PlutusData own = params(script(SCRIPT));
        refused(own, voting(AUDITOR, approvals(VOTE_TARGET, 1004)), "vote: authorized_0");
        assertEquals(List.of(), same(own, AikenPurposesEvaluationTest.withTxInfoField(voting(AUDITOR, approvals(VOTE_TARGET, 1004)), 6, bad),
                false).traces(), "a forbidden governor crossed with unreadable withdrawals: JuLC reads them after forbidden");
        refused(own, certifying(1, AUDITOR, approvals(certTarget(1), 1003)), "certify: authorized_0");
        assertEquals(List.of(), same(own, AikenPurposesEvaluationTest.withTxInfoField(certifying(1, AUDITOR, approvals(certTarget(1), 1003)), 6, bad),
                false).traces());
    }

    // ------------------------------------------------------------------ raw shapes (JuLC decodes by switch and lazily)

    static PlutusData withScriptInfo(PlutusData ctx, PlutusData info) {
        var sc = (PlutusData.ConstrData) ctx;
        var top = new java.util.ArrayList<>(sc.fields());
        top.set(2, info);
        return new PlutusData.ConstrData(sc.tag(), top);
    }

    /** Both validators: the same verdict and traces; returns the line for the table. */
    static String agree(String name, PlutusData params, PlutusData ctx, java.util.Set<String> accepted) {
        EvalResult j = AikenRawContextGate.evaluate(julc, params, ctx), a = AikenRawContextGate.evaluate(aiken, params, ctx);
        AikenMutants.record(aiken, params, ctx);
        assertEquals(j.isSuccess(), a.isSuccess(), name + ": JuLC " + j + " / Aiken " + a);
        assertEquals(j.traces(), a.traces(), name + ": the Aiken validator traces as the JuLC one does");
        if (j.isSuccess()) accepted.add(name);
        return name + ": " + j.isSuccess() + j.traces();
    }

    /** The governor's redeemer in the 13 shapes of the approval list (F23), on withdraw: JuLC's verdict pinned, both equal. */
    @Test
    void withdraw_governorRedeemerOfEveryShape_sameVerdictsAndTraces() {
        PlutusData c = ctx(AUDITOR, REWARDS, WINDOW.longValueExact());
        for (var e : AikenPlainPathEvaluationTest.approvalShapes(SCRIPT, WITHDRAW_TARGET, 1002, GOVERNOR).entrySet()) {
            var acc = new java.util.TreeSet<String>();
            agree(e.getKey(), GOV, withdrawal(c, 1, AUDITOR, e.getValue().getKey()), acc);
            assertEquals(e.getValue().getValue(), !acc.isEmpty(), e.getKey() + ": JuLC's verdict");
        }
    }

    /**
     * The script info's certificate in raw shapes: every tag with a script credential, the credential in every shape
     * (AddressLib's switch: certOwner's scriptHashOf), and fields missing, extra or of another type. Same verdict and
     * traces from both.
     */
    @Test
    void certify_certificatesOfEveryShape_sameVerdictsAndTraces() {
        PlutusData base = certifying(1, AUDITOR, null);
        PlutusData cred = script(SCRIPT).toPlutusData();
        PlutusData none = PlutusData.constr(1);
        PlutusData pool = PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(28, 0x50)));
        var shapes = new java.util.LinkedHashMap<String, PlutusData>();
        for (int tag = 0; tag <= 11; tag++) shapes.put("tag " + tag + " [cred, None]", PlutusData.constr(tag, cred, none));
        for (var e : AikenKeyedEvaluationTest.credentialShapes(SCRIPT).entrySet()) {
            shapes.put("RegStaking, credential " + e.getKey(), PlutusData.constr(0, e.getValue(), none));
            shapes.put("UpdateDRep, credential " + e.getKey(), PlutusData.constr(5, e.getValue()));
        }
        shapes.put("RegStaking, no deposit field", PlutusData.constr(0, cred));
        shapes.put("RegStaking, deposit an int", PlutusData.constr(0, cred, i(5)));
        shapes.put("RegStaking, Some deposit", PlutusData.constr(0, cred, PlutusData.constr(0, i(2_000_000))));
        shapes.put("RegStaking, extra field", PlutusData.constr(0, cred, none, i(0)));
        shapes.put("DelegStaking, delegatee an int", PlutusData.constr(2, cred, i(0)));
        shapes.put("DelegStaking, no delegatee", PlutusData.constr(2, cred));
        shapes.put("RegDeleg, deposit bytes", PlutusData.constr(3, cred, pool, b(SCRIPT)));
        shapes.put("RegDeleg, no deposit", PlutusData.constr(3, cred, pool));
        shapes.put("RegDRep, deposit bytes", PlutusData.constr(4, cred, b(SCRIPT)));
        shapes.put("UpdateDRep, extra field", PlutusData.constr(5, cred, i(0)));
        shapes.put("UpdateDRep, no field", PlutusData.constr(5));
        shapes.put("not a constructor", i(0));
        var lines = new java.util.ArrayList<String>();
        var accepted = new java.util.TreeSet<String>();
        // The script info's certificate is built by the ledger (transTxCert), so its shape is always TxCert's. Aiken decodes
        // it as JOUST's TxCert with a typed expect (F19), which checks the field count and the nested Credential, Delegatee
        // and Option; JuLC decodes the arm's primitive fields only and keeps record-typed ones as data. Two kinds of shape
        // differ, kept apart (review r3 C19):
        // - refuseMore: JuLC accepts, Aiken refuses (refuse-more item 11, unreachable). JuLC's verdict pinned.
        // - tracesDiffer: both refuse, but JuLC runs the method on the lazily read certificate and traces `certify: allowed`
        //   where Aiken's decode fails untraced: class 4 crossed with a failing check (#244 r3 V105/C19: the I8 crossed
        //   exception extended to class 4 in the ADR's next revision). Pinned here so that any change to it is seen.
        var refuseMore = new java.util.LinkedHashSet<String>(List.of(
                "RegStaking, credential script, extra field",
                "RegStaking, deposit an int",
                "RegStaking, extra field"));
        var tracesDiffer = new java.util.LinkedHashSet<String>(List.of(
                "tag 2 [cred, None]",
                "tag 5 [cred, None]",
                "UpdateDRep, credential script, extra field",
                "DelegStaking, delegatee an int",
                "UpdateDRep, extra field"));
        for (var e : shapes.entrySet()) {
            PlutusData ctx = withScriptInfo(base, PlutusData.constr(3, i(1), e.getValue()));
            if (refuseMore.contains(e.getKey()) || tracesDiffer.contains(e.getKey())) {
                EvalResult j = AikenRawContextGate.evaluate(julc, KEY, ctx), a = AikenRawContextGate.evaluate(aiken, KEY, ctx);
                boolean more = refuseMore.contains(e.getKey());
                assertEquals(more, j.isSuccess(), e.getKey() + ": JuLC " + j);
                assertEquals(more ? List.of() : List.of("certify: allowed"), j.traces(), e.getKey() + ": JuLC's traces");
                assertTrue(!a.isSuccess() && a.traces().isEmpty(), e.getKey() + ": Aiken " + a);
                lines.add(e.getKey() + ": JuLC " + j.isSuccess() + j.traces() + " / Aiken refuses untraced ("
                        + (more ? "refuse-more 11" : "both refuse, crossed class 4") + ")");
            } else {
                lines.add(agree(e.getKey(), KEY, ctx, accepted));
            }
        }
        // Well-typed controls for each crossed family (#244 r4 C45): the same constructors with the ledger's fields, where
        // both decode the certificate and run the method. A DelegStaking and an UpdateDRep are not allowed by Rewarder:
        // both refuse with `certify: allowed`, as JuLC does on the malformed shapes above.
        var controls = new java.util.LinkedHashMap<String, PlutusData>();
        controls.put("DelegStaking, well formed (Stake pool)", PlutusData.constr(2, cred, pool));
        controls.put("DelegStaking, well formed (Vote AlwaysAbstain)", PlutusData.constr(2, cred, PlutusData.constr(1, PlutusData.constr(1))));
        controls.put("DelegStaking, well formed (StakeVote)", PlutusData.constr(2, cred, PlutusData.constr(2, b(AikenEvaluationOrderTest.fill(28, 0x50)),
                PlutusData.constr(2))));
        controls.put("UpdateDRep, well formed", PlutusData.constr(5, cred));
        for (var e : controls.entrySet()) {
            PlutusData ctx = withScriptInfo(base, PlutusData.constr(3, i(1), e.getValue()));
            EvalResult j = AikenRawContextGate.evaluate(julc, KEY, ctx), a = AikenRawContextGate.evaluate(aiken, KEY, ctx);
            AikenMutants.record(aiken, KEY, ctx);
            assertEquals(j.isSuccess(), a.isSuccess(), e.getKey() + ": JuLC " + j + " / Aiken " + a);
            assertEquals(j.traces(), a.traces(), e.getKey() + ": JuLC " + j + " / Aiken " + a);
            assertFalse(j.isSuccess(), e.getKey() + ": JuLC " + j);
            assertEquals(List.of("certify: allowed"), j.traces(), e.getKey() + ": JuLC " + j);
            lines.add(e.getKey() + " (control): both " + j.isSuccess() + j.traces());
        }
        System.out.println("CERTS\n" + String.join("\n", lines));
        assertTrue(accepted.contains("tag 0 [cred, None]") && accepted.contains("RegStaking, credential script"), accepted.toString());
    }

    /**
     * The voter (script info and votes key) in raw shapes: every tag, the credential in every shape. Same verdicts and
     * traces, except the shapes {@link #VOTER_REFUSE_MORE} names: Aiken binds the purpose's voter with let, unchecked, so the
     * validator decodes it as a Voter before the transition receives it (#243 r2, refuse-more 12; the ledger builds the voter
     * with transVoter). There JuLC's verdict and trace are pinned and Aiken refuses without a trace.
     */
    @Test
    void vote_votersOfEveryShape_sameVerdictsAndTraces() {
        PlutusData base = voting(AUDITOR, null);
        PlutusData cred = script(SCRIPT).toPlutusData();
        var shapes = new java.util.LinkedHashMap<String, PlutusData>();
        for (int tag = 0; tag <= 3; tag++) shapes.put("tag " + tag + " [cred]", PlutusData.constr(tag, cred));
        for (var e : AikenKeyedEvaluationTest.credentialShapes(SCRIPT).entrySet()) {
            shapes.put("DRep, credential " + e.getKey(), PlutusData.constr(1, e.getValue()));
            shapes.put("committee, credential " + e.getKey(), PlutusData.constr(0, e.getValue()));
        }
        shapes.put("DRep, extra field", PlutusData.constr(1, cred, i(0)));
        shapes.put("DRep, no field", PlutusData.constr(1));
        shapes.put("not a constructor", i(0));
        var lines = new java.util.ArrayList<String>();
        var accepted = new java.util.TreeSet<String>();
        for (var e : shapes.entrySet()) {
            PlutusData votes = PlutusData.map(new PlutusData.Pair(e.getValue(), PlutusData.map(new PlutusData.Pair(
                    PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(32, 0x71)), i(0)), PlutusData.constr(1)))));
            PlutusData ctx = AikenPurposesEvaluationTest.withTxInfoField(withScriptInfo(base, PlutusData.constr(4, e.getValue())), 12, votes);
            if (VOTER_REFUSE_MORE.containsKey(e.getKey())) {
                EvalResult j = AikenRawContextGate.evaluate(julc, KEY, ctx), a = AikenRawContextGate.evaluate(aiken, KEY, ctx);
                String t = VOTER_REFUSE_MORE.get(e.getKey());
                assertEquals(t == null, j.isSuccess(), e.getKey() + ": JuLC " + j);
                assertEquals(t == null ? List.of() : List.of(t), j.traces(), e.getKey() + ": JuLC's traces");
                assertTrue(!a.isSuccess() && a.traces().isEmpty(), e.getKey() + ": Aiken " + a);
                lines.add(e.getKey() + ": JuLC " + j.isSuccess() + j.traces() + " / Aiken refuses (unreachable)");
            } else {
                lines.add(agree(e.getKey(), KEY, ctx, accepted));
            }
        }
        System.out.println("VOTERS\n" + String.join("\n", lines));
        assertTrue(accepted.contains("tag 1 [cred]") && accepted.contains("DRep, credential script"), accepted.toString());
    }

    /** The voter shapes the decode refuses where JuLC's switches read on: each with JuLC's trace (null: JuLC accepts). */
    static final java.util.Map<String, String> VOTER_REFUSE_MORE = new java.util.LinkedHashMap<>();
    static {
        // JuLC's voterOwner reads the credential's hash by switch and accepts; Voter's typed expect refuses the field more.
        VOTER_REFUSE_MORE.put("DRep, credential script, extra field", null);
        VOTER_REFUSE_MORE.put("committee, credential script, extra field", null);
        VOTER_REFUSE_MORE.put("DRep, extra field", null);
    }

    // ------------------------------------------------------------------ D10: the instance and the withdraw, each check alone

    static final TxOutRef SEED = new TxOutRef(new org.julclang.ledger.TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.ONE);
    static final byte[] ID = AikenMigrationEvaluationTest.instanceId(SEED);

    static TxOut stateAt(long n, long lovelace) {
        return new TxOut(new Address(script(SCRIPT), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(lovelace)).merge(AikenOwnedEvaluationTest.token(SCRIPT, ID, 1)),
                new OutputDatum.OutputDatumInline(PlutusData.constr(0, i(n))), Optional.empty());
    }

    static PlutusData create(TxOut out, boolean seeded, Value mint) {
        var sb = ScriptContextTestBuilder.minting(new org.julclang.ledger.PolicyId(SCRIPT)).redeemer(PlutusData.constr(0, ref(SEED)));
        if (seeded) sb.input(new TxInInfo(SEED, new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(AUDITOR)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(20_000_000)), new OutputDatum.NoOutputDatum(), Optional.empty())));
        if (mint != null) sb.mint(mint);
        if (out != null) sb.output(out);
        return sb.buildPlutusData();
    }

    static PlutusData ref(TxOutRef r) {
        return PlutusData.constr(0, b(r.txId().hash()), i(r.index().longValueExact()));
    }

    @Test
    void create_burn_andBump_eachCheckAlone() {
        Value one = AikenOwnedEvaluationTest.token(SCRIPT, ID, 1);
        TxOut out = stateAt(0, minAda);
        same(KEY, create(out, true, one), true);
        refused(KEY, create(out, false, one), "create: seedSpent");
        refused(KEY, create(out, true, one.merge(AikenOwnedEvaluationTest.token(SCRIPT, new byte[] {0x01}, 1))), "create: mintOk");
        refused(KEY, create(new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(AUDITOR)), Optional.empty()), out.value(),
                out.datum(), Optional.empty()), true, one), "create: shapeOk");
        refused(KEY, create(new TxOut(out.address(), out.value(), out.datum(), Optional.of(new ScriptHash(AikenEvaluationOrderTest.fill(28, 0x99)))),
                true, one), "create: shapeOk");
        refused(KEY, create(stateAt(1, minAda), true, one), "create: datumOk");
        refused(KEY, create(stateAt(0, minAda + 1), true, one), "create: valueOk");
        PlutusData burn = ScriptContextTestBuilder.minting(new org.julclang.ledger.PolicyId(SCRIPT)).redeemer(PlutusData.constr(1))
                .mint(AikenOwnedEvaluationTest.token(SCRIPT, ID, -1)).buildPlutusData();
        same(KEY, burn, true);
        refused(KEY, ScriptContextTestBuilder.minting(new org.julclang.ledger.PolicyId(SCRIPT)).redeemer(PlutusData.constr(1))
                .mint(AikenOwnedEvaluationTest.token(SCRIPT, ID, 1)).buildPlutusData(), null);
        // bump: the state continues with n + 1
        TxOutRef own = new TxOutRef(new org.julclang.ledger.TxId(AikenEvaluationOrderTest.fill(32, 0x2B)), BigInteger.ZERO);
        TxOut in = stateAt(4, minAda);
        PlutusData d = PlutusData.constr(0, i(4));
        same(KEY, ScriptContextTestBuilder.spending(own, d).redeemer(PlutusData.constr(0)).input(new TxInInfo(own, in))
                .output(stateAt(5, minAda)).buildPlutusData(), true);
        refused(KEY, ScriptContextTestBuilder.spending(own, d).redeemer(PlutusData.constr(0)).input(new TxInInfo(own, in))
                .output(stateAt(4, minAda)).buildPlutusData(), (String) null);
    }

    /** ADR r12 (review r3 C20): bump with its state token 29 bytes long wherever it is named: not an instance. */
    @Test
    void aTokenOfAnotherKind_isRefused() {
        TxOutRef own = new TxOutRef(new org.julclang.ledger.TxId(AikenEvaluationOrderTest.fill(32, 0x2B)), BigInteger.ZERO);
        PlutusData d = PlutusData.constr(0, i(4));
        PlutusData bump = ScriptContextTestBuilder.spending(own, d).redeemer(PlutusData.constr(0)).input(new TxInInfo(own, stateAt(4, minAda)))
                .output(stateAt(5, minAda)).buildPlutusData();
        same(KEY, bump, true);
        refused(KEY, AikenMutants.swap(bump, ID, AikenEvaluationOrderTest.fill(29, 0x4F)), null);
    }

    /** A withdraw of {@code amount} with its marker, the withdrawn balance, the ctx's balance and the payee's output. */
    static PlutusData withdrawOf(long marker, long amount, long withdrawn, long ctxBalance, long paid) {
        var sb = ScriptContextTestBuilder.rewarding(script(SCRIPT)).redeemer(PlutusData.constr(0, i(marker), i(amount), i(1),
                        ctx(AUDITOR, ctxBalance, WINDOW.longValueExact())))
                .withdrawal(script(SCRIPT), BigInteger.valueOf(withdrawn))
                .signer(new PubKeyHash(AUDITOR))
                .validRange(new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                        new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false)))
                .output(new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(PAYEE)), Optional.empty()),
                        Value.lovelace(BigInteger.valueOf(paid)), new OutputDatum.NoOutputDatum(), Optional.empty()))
                .redeemerEntry(new ScriptPurpose.Rewarding(script(outputVerifier)), PlutusData.constr(0,
                        PlutusData.list(PlutusData.constr(0, i(0), PlutusData.constr(0,
                                b(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(SCRIPT)), i(-1)))), PlutusData.list()));
        return sb.buildPlutusData();
    }

    @Test
    void withdraw_markerAmountAndSends_eachAlone() {
        same(KEY, withdrawOf(74, REWARDS, REWARDS, REWARDS, REWARDS), true);
        refused(KEY, withdrawOf(75, REWARDS, REWARDS, REWARDS, REWARDS), "withdraw: marked");
        refused(KEY, withdrawOf(74, REWARDS - 1, REWARDS, REWARDS - 1, REWARDS - 1), "withdraw: amountOk");
        refused(KEY, withdrawOf(74, REWARDS, REWARDS, REWARDS, REWARDS - 1), "withdraw: sent");
        var lines = new java.util.ArrayList<String>();
        for (long[] c : new long[][] {{0, 0, 0, 0}, {0, 0, 0, 1}, {-1, -1, -1, 0}, {REWARDS, REWARDS, REWARDS, REWARDS + 1}}) {
            PlutusData ctx = withdrawOf(74, c[0], c[1], c[2], c[3]);
            EvalResult j = AikenRawContextGate.evaluate(julc, KEY, ctx), a = AikenRawContextGate.evaluate(aiken, KEY, ctx);
            AikenMutants.record(aiken, KEY, ctx);
            assertEquals(j.isSuccess(), a.isSuccess(), java.util.Arrays.toString(c));
            assertEquals(j.traces(), a.traces(), java.util.Arrays.toString(c));
            lines.add(java.util.Arrays.toString(c) + ": " + j.isSuccess() + j.traces());
        }
        System.out.println("WDRAW\n" + String.join("\n", lines));
    }

    @Test
    void vote_withNoVotes_failsAny() {
        PlutusData base = voting(AUDITOR, null);
        Voter voter = new Voter.DRepVoter(script(SCRIPT));
        PlutusData empty = AikenPurposesEvaluationTest.withTxInfoField(base, 12, PlutusData.map(new PlutusData.Pair(voter.toPlutusData(), PlutusData.map())));
        refused(KEY, empty, "vote: any");
    }

    // ------------------------------------------------------------------ the target is the context's script info (r3 C15)

    /** {@code info} with one field more at the end: the ledger never writes it; JuLC's target hashes it. */
    static PlutusData wider(PlutusData info) {
        var c = (PlutusData.ConstrData) info;
        var fs = new java.util.ArrayList<>(c.fields());
        fs.add(i(0));
        return new PlutusData.ConstrData(c.tag(), fs);
    }

    static PlutusData scriptInfo(PlutusData ctx) {
        return ((PlutusData.ConstrData) ctx).fields().get(2);
    }

    /**
     * Review r3 C15: a governor's approval is bound to {@code ctx.scriptInfo()} as JuLC serialises it, never to one rebuilt
     * from the handler's arguments. With a field more in the script info, an approval of the ledger's form is refused by
     * both, as JuLC's target is the wider data's hash (before, the Aiken validator rebuilt the canonical target and
     * accepted). An approval of the wider data's own hash is accepted by both.
     */
    @Test
    void theGovernorsTarget_isTheContextsScriptInfo_onEveryGovernedPurpose() {
        PlutusData c = ctx(AUDITOR, REWARDS, WINDOW.longValueExact());
        record Row(String name, java.util.function.Function<PlutusData, PlutusData> ctx, byte[] target, long action, String trace) {}
        var rows = List.of(
                new Row("withdraw", g -> withdrawal(c, 1, AUDITOR, g), WITHDRAW_TARGET, 1002, "withdraw: authorized_0"),
                new Row("certify", g -> certifying(1, AUDITOR, g), certTarget(1), 1003, "certify: authorized_0"),
                new Row("vote", g -> voting(AUDITOR, g), VOTE_TARGET, 1004, "vote: authorized_0"));
        for (Row r : rows) {
            PlutusData canonical = r.ctx().apply(approvals(r.target(), r.action()));
            same(GOV, canonical, true);
            PlutusData wide = wider(scriptInfo(canonical));
            refused(GOV, withScriptInfo(canonical, wide), r.trace());
            PlutusData approvedWide = withScriptInfo(r.ctx().apply(approvals(blake224(wide), r.action())), wide);
            // JuLC accepts it (its target is the wider data's hash, its fields read by position); so does the Aiken
            // validator, which hashes ctx.info as it is.
            same(GOV, approvedWide, true);
        }
    }
}
