package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.types.JulcMap;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.Delegatee;
import org.julclang.ledger.GovernanceAction;
import org.julclang.ledger.Interval;
import org.julclang.ledger.IntervalBound;
import org.julclang.ledger.IntervalBoundType;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.ProposalProcedure;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.StakingCredential;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxCert;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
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
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M3, the purpose handlers evaluated (ADR-0010): the Staked fixture (examples/staking's StakedVault, staked to
 * its own script) built by both backends (traces on), each handler run on the same contexts with the same verdict and
 * traces: a withdrawal (marker, amount, quorum, allocation, sends claimed), certificates (allowed, refused by the
 * handler, refused before it), votes (every vote of the voter allowed, an abstention failing the handler), proposals
 * (the treasury cap), and the staked state address at create (I36).
 */
class AikenPurposesEvaluationTest {

    static final byte[] SCRIPT = AikenEvaluationOrderTest.fill(28, 0x5D);
    static final byte[] K1 = AikenEvaluationOrderTest.fill(28, 0x01);
    static final byte[] K2 = AikenEvaluationOrderTest.fill(28, 0x02);
    static final byte[] POOL = AikenEvaluationOrderTest.fill(28, 0x0F);
    static final byte[] PAYEE = AikenEvaluationOrderTest.fill(28, 0x0E);
    static final byte[] OTHER = AikenEvaluationOrderTest.fill(28, 0x0D);
    static final long CAP = 100;
    static final long REWARDS = 3_000_000;
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;

    static Program julc, aiken;
    static long minAda;
    static byte[] outputVerifier;

    static AikenBackendEndToEndTest.Built built;

    /** D10: every generated conjunct of Staked's validator is killed by a vector here, but the open ones (d10-pending.txt). */
    @AfterAll
    static void noSurvivingMutant() throws Exception {
        AikenMutants.assertNoSurvivor(built, "Staked", true, AikenMutants.vectors(aiken), p -> true, AikenMutants.pending("staked"));
    }

    @BeforeAll
    static void build() throws Exception {
        built = AikenBackendEndToEndTest.build("staked", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(built, "Staked", true);
        aiken = AikenEvaluationOrderTest.load(built.result().out(), "t.aiken.StakedValidator");
        String ak = Files.readString(built.project().resolve("validators/staked.ak"));
        var m = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(ak);
        assertTrue(m.find());
        minAda = Long.parseLong(m.group(1));
        var v = java.util.regex.Pattern.compile("const output_verifier: ByteArray =\\s+#\"([0-9a-f]+)\"").matcher(ak);
        assertTrue(v.find());
        outputVerifier = HexFormat.of().parseHex(v.group(1));
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/staked/Staked.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Staked.java", java)),
                List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.StakedValidator");
    }

    // ------------------------------------------------------------------ data

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    static PlutusData ref(TxOutRef r) {
        return PlutusData.constr(0, b(r.txId().hash()), PlutusData.integer(r.index()));
    }

    static final PlutusData PARAMS = PlutusData.constr(0, PlutusData.list(b(K1), b(K2)), i(2), b(POOL), b(PAYEE), i(CAP));

    static Credential script() {
        return new Credential.ScriptCredential(new ScriptHash(SCRIPT));
    }

    static Address wallet(byte[] key) {
        return new Address(new Credential.PubKeyCredential(new PubKeyHash(key)), Optional.empty());
    }

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = ValidatorTest.evaluate(julc, PARAMS, ctx), a = ValidatorTest.evaluate(aiken, PARAMS, ctx);
        AikenMutants.record(aiken, PARAMS, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    static void refused(PlutusData ctx, String trace) {
        EvalResult j = same(ctx, false);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
    }

    static ScriptContextTestBuilder council(ScriptContextTestBuilder sb, boolean both) {
        sb.signer(new PubKeyHash(K1));
        if (both) sb.signer(new PubKeyHash(K2));
        return sb;
    }

    // ------------------------------------------------------------------ withdraw

    static PlutusData rewards(long marker, long amount) {
        return PlutusData.constr(0, i(marker), i(amount));
    }

    /** The claimant of reward sends (rewardRef): blake2b_256 of the script hash, index -1. */
    static TxOutRef rewardRef() {
        return new TxOutRef(new TxId(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash256(SCRIPT)), BigInteger.valueOf(-1));
    }

    static PlutusData registry(TxOutRef by, long... outputs) {
        var claims = new ArrayList<PlutusData>();
        for (long o : outputs) claims.add(PlutusData.constr(0, i(o), ref(by)));
        return PlutusData.constr(0, PlutusData.list(claims.toArray(PlutusData[]::new)), PlutusData.list());
    }

    static PlutusData withdrawal(PlutusData redeemer, long balance, boolean quorum, TxOut out, PlutusData registry) {
        var sb = council(ScriptContextTestBuilder.rewarding(script()).redeemer(redeemer), quorum)
                .withdrawal(script(), BigInteger.valueOf(balance));
        if (out != null) sb.output(out);
        if (registry != null) {
            sb.redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))), registry);
        }
        return sb.buildPlutusData();
    }

    static TxOut paid(byte[] to, long lovelace) {
        return new TxOut(wallet(to), Value.lovelace(BigInteger.valueOf(lovelace)), new OutputDatum.NoOutputDatum(), Optional.empty());
    }

    @Test
    void withdraw_toThePayee_isAccepted() {
        same(withdrawal(rewards(74, REWARDS), REWARDS, true, paid(PAYEE, REWARDS), registry(rewardRef(), 0)), true);
        // Nothing to withdraw: no sends, no registry needed (the zero allocation is the empty value on both sides).
        same(withdrawal(rewards(74, 0), 0, true, null, null), true);
    }

    @Test
    void withdraw_eachCheck_refusesOnItsOwn() {
        refused(withdrawal(rewards(75, REWARDS), REWARDS, true, paid(PAYEE, REWARDS), registry(rewardRef(), 0)), "withdraw: marked");
        refused(withdrawal(rewards(74, REWARDS - 1), REWARDS, true, paid(PAYEE, REWARDS), registry(rewardRef(), 0)), "withdraw: amountOk");
        refused(withdrawal(rewards(74, REWARDS), REWARDS, false, paid(PAYEE, REWARDS), registry(rewardRef(), 0)), "withdraw: quorum");
        refused(withdrawal(rewards(74, REWARDS), REWARDS, true, paid(OTHER, REWARDS), registry(rewardRef(), 0)), "withdraw: sent");
        refused(withdrawal(rewards(74, REWARDS), REWARDS, true, paid(PAYEE, REWARDS - 1), registry(rewardRef(), 0)), "withdraw: sent");
        // A claim left over (the same output claimed twice), or the send claimed by another reference.
        refused(withdrawal(rewards(74, REWARDS), REWARDS, true, paid(PAYEE, REWARDS), registry(rewardRef(), 0, 0)), "withdraw: sent");
        refused(withdrawal(rewards(74, REWARDS), REWARDS, true, paid(PAYEE, REWARDS),
                registry(AikenEvaluationOrderTest.SEED, 0)), "withdraw: sent");
    }

    @Test
    void withdraw_withoutARegistry_fails() {
        refused(withdrawal(rewards(74, REWARDS), REWARDS, true, paid(PAYEE, REWARDS), null), null);
    }

    // ------------------------------------------------------------------ certify

    static PlutusData certifying(TxCert cert, boolean quorum) {
        return council(ScriptContextTestBuilder.certifying(BigInteger.ZERO, cert).redeemer(PlutusData.UNIT), quorum)
                .certificate(cert).buildPlutusData();
    }

    @Test
    void certify_allowedCertificates_areAccepted() {
        same(certifying(new TxCert.RegStaking(script(), Optional.empty()), true), true);
        same(certifying(new TxCert.DelegStaking(script(), new Delegatee.Stake(new PubKeyHash(POOL))), true), true);
        same(certifying(new TxCert.RegDeleg(script(), new Delegatee.Stake(new PubKeyHash(POOL)), BigInteger.valueOf(2_000_000)), true), true);
        same(certifying(new TxCert.RegDRep(script(), BigInteger.valueOf(500_000_000)), true), true);
        same(certifying(new TxCert.UpdateDRep(script()), true), true);
    }

    @Test
    void certify_refusedByTheHandler_orWithoutQuorum() {
        refused(certifying(new TxCert.DelegStaking(script(), new Delegatee.Stake(new PubKeyHash(OTHER))), true), "certify: allowed");
        refused(certifying(new TxCert.RegStaking(script(), Optional.empty()), false), "certify: quorum");
    }

    @Test
    void certify_unjudgedCertificates_failBeforeTheHandler() {
        // Unregistration, a DRep's retirement, and a key credential: refused by certOwner (ADR-0010 r2), untraced.
        refused(certifying(new TxCert.UnRegStaking(script(), Optional.empty()), true), null);
        refused(certifying(new TxCert.UnRegDRep(script(), BigInteger.valueOf(500_000_000)), true), null);
        refused(certifying(new TxCert.UpdateDRep(new Credential.PubKeyCredential(new PubKeyHash(K1))), true), null);
    }

    /**
     * Conway certificates that carry their deposit or refund (review F19 on #226): from protocol version 10 the ledger's
     * {@code transTxCert} passes {@code Just deposit} for a deposit-carrying registration and {@code Just refund} for its
     * unregistration (Nothing was a v9-only bug). Aiken stdlib v3.0.0 types both as {@code Never}, so the validator reads
     * the certificate from its data and decodes it as JOUST's TxCert (joust/ledger, JuLC's layout). Both validators give
     * each the same verdict, in the certify handler and in any other handler whose transaction carries them.
     */
    @Test
    void certify_certificatesWithADepositOrRefund_getTheSameVerdict() {
        var deposit = Optional.of(BigInteger.valueOf(2_000_000));
        same(certifying(new TxCert.RegStaking(script(), deposit), true), true);
        refused(certifying(new TxCert.RegStaking(script(), deposit), false), "certify: quorum");
        // Unregistration is not judged (certOwner refuses it, ADR-0010 r2), with or without its refund.
        refused(certifying(new TxCert.UnRegStaking(script(), deposit), true), null);
        // The withdrawal of a transaction that also registers and unregisters with deposits (the stdlib's Never fields).
        PlutusData ctx = council(ScriptContextTestBuilder.rewarding(script()).redeemer(rewards(74, REWARDS)), true)
                .withdrawal(script(), BigInteger.valueOf(REWARDS)).output(paid(PAYEE, REWARDS))
                .redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))),
                        registry(rewardRef(), 0))
                .certificate(new TxCert.RegStaking(new Credential.PubKeyCredential(new PubKeyHash(K1)), deposit))
                .certificate(new TxCert.UnRegStaking(script(), deposit)).buildPlutusData();
        same(ctx, true);
        // A certify handler whose transaction carries an unregistration with its refund beside the judged certificate.
        TxCert reg = new TxCert.RegStaking(script(), deposit);
        same(council(ScriptContextTestBuilder.certifying(BigInteger.ONE, reg).redeemer(PlutusData.UNIT), true)
                .certificate(new TxCert.UnRegStaking(new Credential.PubKeyCredential(new PubKeyHash(K1)), deposit)).certificate(reg)
                .buildPlutusData(), true);
    }

    // ------------------------------------------------------------------ vote

    static PlutusData actionId(int n) {
        return PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(32, 0x70 + n)), i(n));
    }

    static final PlutusData NO = PlutusData.constr(0), YES = PlutusData.constr(1), ABSTAIN = PlutusData.constr(2);

    /**
     * The voting context, with {@code votes} (action id, vote pairs) for the voter; none: no entry for it; a single action
     * id: an entry without votes.
     */
    static PlutusData voting(Voter voter, boolean quorum, PlutusData... votes) {
        PlutusData ctx = council(ScriptContextTestBuilder.voting(voter).redeemer(PlutusData.UNIT), quorum).buildPlutusData();
        var pairs = new ArrayList<PlutusData.Pair>();
        for (int k = 0; k + 1 < votes.length; k += 2) pairs.add(new PlutusData.Pair(votes[k], votes[k + 1]));
        PlutusData entries = PlutusData.map(pairs.toArray(PlutusData.Pair[]::new));
        PlutusData all = votes.length == 0 ? PlutusData.map() : PlutusData.map(new PlutusData.Pair(voter.toPlutusData(), entries));
        return withTxInfoField(ctx, 12, all);
    }

    /** The context with TxInfo field {@code index} replaced (the test builder sets no votes). */
    static PlutusData withTxInfoField(PlutusData ctx, int index, PlutusData value) {
        var sc = (PlutusData.ConstrData) ctx;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var fs = new ArrayList<>(info.fields());
        fs.set(index, value);
        var top = new ArrayList<>(sc.fields());
        top.set(0, new PlutusData.ConstrData(info.tag(), fs));
        return new PlutusData.ConstrData(sc.tag(), top);
    }

    static Voter drep() {
        return new Voter.DRepVoter(script());
    }

    @Test
    void vote_yes_isAccepted() {
        same(voting(drep(), true, actionId(1), YES), true);
        same(voting(new Voter.CommitteeVoter(script()), true, actionId(1), YES, actionId(2), YES), true);
    }

    @Test
    void vote_eachCheck_refusesOnItsOwn() {
        refused(voting(drep(), true, actionId(1), NO), "vote: all");
        refused(voting(drep(), true, actionId(1), YES, actionId(2), NO), "vote: all");
        refused(voting(drep(), false, actionId(1), YES), "vote: quorum");
        refused(voting(drep(), true, actionId(0)), "vote: any");   // an entry for the voter without votes
    }

    @Test
    void vote_anAbstention_failsTheHandler_butNotAfterAFalseAnswer() {
        refused(voting(drep(), true, actionId(1), ABSTAIN), "no abstention");
        refused(voting(drep(), true, actionId(1), YES, actionId(2), ABSTAIN), "no abstention");
        // Whatever JuLC's loop does after a false answer, Aiken does the same: same verdict, same traces.
        same(voting(drep(), true, actionId(1), NO, actionId(2), ABSTAIN), false);
    }

    @Test
    void vote_unjudgedVoters_fail() {
        refused(voting(new Voter.StakePoolVoter(new PubKeyHash(K1)), true, actionId(1), YES), null);
        refused(voting(new Voter.DRepVoter(new Credential.PubKeyCredential(new PubKeyHash(K1))), true, actionId(1), YES), null);
        refused(voting(drep(), true), null);   // no entry for the voter at all
    }

    // ------------------------------------------------------------------ propose

    static PlutusData proposing(GovernanceAction action) {
        var p = new ProposalProcedure(BigInteger.valueOf(100_000_000_000L), new Credential.PubKeyCredential(new PubKeyHash(K1)), action);
        return ScriptContextTestBuilder.proposing(BigInteger.ZERO, p).redeemer(PlutusData.UNIT).buildPlutusData();
    }

    static GovernanceAction treasury(long... amounts) {
        JulcMap<Credential, BigInteger> m = JulcMap.empty();
        for (int k = 0; k < amounts.length; k++) {
            m = m.insert(new Credential.PubKeyCredential(new PubKeyHash(AikenEvaluationOrderTest.fill(28, 0x20 + k))),
                    BigInteger.valueOf(amounts[k]));
        }
        return new GovernanceAction.TreasuryWithdrawals(m, Optional.empty());
    }

    @Test
    void propose_withinTheCap_isAccepted_andAboveRefused() {
        same(proposing(treasury(60, 40)), true);
        same(proposing(new GovernanceAction.InfoAction()), true);
        refused(proposing(treasury(60, 41)), null);
    }

    // ------------------------------------------------------------------ the staked state address (I36)

    static PlutusData ctx(long received) {
        return PlutusData.constr(0, b(K1), i(received), i(0), PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
    }

    static PlutusData create(Optional<StakingCredential> stake) {
        var seed = AikenEvaluationOrderTest.SEED;
        byte[] id = AikenEvaluationOrderTest.seededId();
        Value thread = Value.singleton(new PolicyId(SCRIPT), new TokenName(id), BigInteger.ONE);
        return ScriptContextTestBuilder.minting(new PolicyId(SCRIPT))
                .redeemer(PlutusData.constr(0, ref(seed), ctx(5_000_000)))
                .input(new TxInInfo(seed, new TxOut(wallet(K1), Value.lovelace(BigInteger.valueOf(50_000_000)), new OutputDatum.NoOutputDatum(),
                        Optional.empty())))
                .mint(thread).signer(new PubKeyHash(K1))
                .validRange(new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                        new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false)))
                .output(new TxOut(new Address(script(), stake), Value.lovelace(BigInteger.valueOf(minAda + 5_000_000)).merge(thread),
                        new OutputDatum.OutputDatumInline(PlutusData.constr(0, i(5_000_000))), Optional.empty()))
                .buildPlutusData();
    }

    @Test
    void create_atTheStakedAddress_isAccepted_andElsewhereRefused() {
        same(create(Optional.of(new StakingCredential.StakingHash(script()))), true);
        refused(create(Optional.empty()), "create: shapeOk");
        refused(create(Optional.of(new StakingCredential.StakingHash(new Credential.PubKeyCredential(new PubKeyHash(K1))))), "create: shapeOk");
    }
}
