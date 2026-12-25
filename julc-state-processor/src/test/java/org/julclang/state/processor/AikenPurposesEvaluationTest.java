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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M3, the purpose handlers evaluated (ADR-0010): the Staked fixture (examples/staking's StakedVault, staked to
 * its own script) built by both backends (traces on), each handler run on the same contexts with the same verdict and
 * traces: a withdrawal (marker, amount, quorum, allocation, sends claimed), certificates (allowed, refused by the
 * handler, refused before it), votes (every vote of the voter allowed, an abstention failing the handler), proposals
 * (the treasury cap), and the staked state address at create (I36).
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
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

    /** D10: every generated conjunct of Staked's validator is killed by a vector here, but the listed DEAD ones. */
    @AfterAll
    @org.junit.jupiter.api.Timeout(value = AikenMutants.MUTATION_RUN_MINUTES, unit = java.util.concurrent.TimeUnit.MINUTES)
    static void noSurvivingMutant() throws Exception {
        var listed = new java.util.HashSet<>(java.util.Set.of(
                // DEAD-tautology (a contract constant; JuLC computes the same): collect returns Sends.none() for 0 (the
                // empty value on both sides) and Sends.of(payee, lovelace(amount)) otherwise, whose total is
                // lovelace(amount) (boundary: withdraw_toThePayee_isAccepted's zero withdrawal).
                "purpose:WITHDRAW: ok__4"));
        AikenMutants.assertNoSurvivor(built, "Staked", true, AikenMutants.vectors(aiken), p -> true, listed);
        // ADR r12: the spend's instance kind, killed by a deposit with its state token 29 bytes long (aTokenOfAnotherKind_isRefused).
        AikenMutants.assertKinds(built, "Staked", true, AikenMutants.vectors(aiken), java.util.Map.of(), List.of());
        // The create's datumFits is one conjunct with the datum's equality since #238 r9 (C29: JuLC's one datumOk local),
        // killed alone by any wrong datum; its size half is no separate mutation point (it was DEAD, F24).
        // F33: the contract code mutated: collect leaving a lovelace unallocated is refused by allocated, accepted without it.
        String lib = "lib/t/aiken/staked/transitions.ak";
        AikenMutants.assertMaskBroken(built, "Staked", true, java.util.Set.of("purpose:WITHDRAW: ok__4"),
                lib, AikenMutants.inFn("collect", "value: value.lovelace(amount)", "value: value.lovelace(amount - 1)"),
                List.of(new AikenMutants.Vector(PARAMS, withdrawal(rewards(74, REWARDS), REWARDS, true, paid(PAYEE, REWARDS - 1),
                        registry(rewardRef(), 0)))));
    }

    @BeforeAll
    static void build() throws Exception {
        built = AikenBackendEndToEndTest.build("staked", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(built, "Staked", true);
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.StakedValidator");
        String ak = Files.readString(AikenTestSupport.validatorFile(built.project(), "staked"));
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
        EvalResult j = AikenRawContextGate.evaluate(julc, PARAMS, ctx), a = AikenRawContextGate.evaluate(aiken, PARAMS, ctx);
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

    /**
     * #253 r8 C347 (Codex): the class-4 handler keys are the executable {@code fail} sites of the resolved handler only.
     * Through the extractor itself, on Staked's emitted sources: vote's keys are [no abstention]; with Codex's comment
     * {@code // Compare with fail @"deposit some ADA"} inside vote (a key of deposit, present in the JuLC program) and the
     * same text inside a string literal, still [no abstention], and RawI8.exception admits no deposit key as a crossed vote.
     */
    @Test
    void c347_handlerKeys_areExecutableFailSitesOnly_aCommentedForeignKeyIsNone() throws Exception {
        String lib = Files.readString(built.project().resolve("lib/t/aiken/staked/transitions.ak"));
        assertEquals(java.util.Set.of("no abstention"), AikenRawContextGate.handlerKeysIn(List.of(lib), "vote"));
        int at = lib.indexOf("pub fn vote(");
        assertTrue(at >= 0);
        int line = lib.indexOf('\n', at) + 1;
        String commented = lib.substring(0, line) + "  // Compare with fail @\"deposit some ADA\"\n  let _s = @\"fail @\\\"deposit some ADA\\\"\"\n" + lib.substring(line);
        assertEquals(java.util.Set.of("no abstention"), AikenRawContextGate.handlerKeysIn(List.of(commented), "vote"), "a comment or a string is no site");
        assertTrue(org.julclang.state.testkit.RawI8.strings(julc).contains("deposit some ADA"), "the foreign key is in the JuLC program");
        // The admission itself: with the keys the extractor returns, a JuLC refusal naming deposit's key is no crossed vote.
        var p = new org.julclang.state.testkit.RawI8.Position("4", "D12 class 4: this voter's action ids and votes, decoded at entry", "vote0", null, 0);
        var inv = new org.julclang.state.testkit.RawI8.Inventory(java.util.Set.of()).withHandlerKeys(
                AikenRawContextGate.handlerKeysIn(List.of(commented), "vote"), org.julclang.state.testkit.RawI8.strings(julc));
        assertNull(org.julclang.state.testkit.RawI8.exception(p, inv, List.of(), List.of("deposit some ADA")), "a foreign key admitted");
        // Without the fix's blanking (the extractor on the raw text would take it): the sanitised code has no such site.
        assertFalse(AikenRawContextGate.code(commented).contains("deposit some ADA"));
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

    /**
     * #244 r4 V111 (ADR-0026 r15, class 4 covers each vote of this voter's entries): a vote with a field more ({@code Constr 1
     * [I 0]}), first or second. The ledger builds every vote as a bare constructor (transVote), so the shape is unreachable
     * on-chain. JuLC reads the vote's tag only and accepts; Aiken decodes it with its type and refuses, untraced (refuse-more,
     * class 4). The control (the same votes well formed) is accepted by both.
     */
    @Test
    void vote_aVoteWithAFieldMore_firstOrSecond_isRefusedByAikenAlone() {
        PlutusData more = PlutusData.constr(1, i(0));
        same(voting(drep(), true, actionId(1), YES, actionId(2), YES), true);
        var rows = new java.util.LinkedHashMap<String, PlutusData>();
        rows.put("the first vote with a field more", voting(drep(), true, actionId(1), more, actionId(2), YES));
        rows.put("the second vote with a field more", voting(drep(), true, actionId(1), YES, actionId(2), more));
        for (var e : rows.entrySet()) {
            EvalResult j = AikenRawContextGate.evaluate(julc, PARAMS, e.getValue()), a = AikenRawContextGate.evaluate(aiken, PARAMS, e.getValue());
            assertTrue(j.isSuccess(), e.getKey() + ": JuLC " + j);
            assertTrue(!a.isSuccess() && a.traces().isEmpty(), e.getKey() + ": Aiken " + a);
            System.out.println("[V111] " + e.getKey() + ": JuLC accepts, Aiken refuses untraced (refuse-more, class 4)");
        }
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

    /**
     * #244 Fable r5 V112: a withdrawal key repeated, 60 and 40 under one key, cap 100 (the ledger never writes it). The Java
     * twin's totalOf sums {@code get(k)} per key, the first match: 2 x the first entry's amount. With 60 first (120) JuLC
     * refuses; with 40 first (80) it accepts. The fixture's Aiken body reads each key's first match too (before r6 it summed
     * every entry, 100, and accepted both). Both orders: the same verdicts and traces, one refused, one accepted.
     */
    @Test
    void propose_aRepeatedWithdrawalKey_readsEachKeysFirstMatch() {
        byte[] k0 = AikenEvaluationOrderTest.fill(28, 0x20), k1 = AikenEvaluationOrderTest.fill(28, 0x21);
        same(proposing(treasury(60, 40)), true);
        int refusedRows = 0;
        for (PlutusData ctx : List.of(AikenMutants.swap(proposing(treasury(60, 40)), k1, k0), AikenMutants.swap(proposing(treasury(40, 60)), k1, k0))) {
            boolean julcAccepts = AikenRawContextGate.evaluate(julc, PARAMS, ctx).isSuccess();
            same(ctx, julcAccepts);
            if (!julcAccepts) refusedRows++;
        }
        assertEquals(1, refusedRows, "one order puts 60 first (refused), the other 40 (accepted)");
    }

    /**
     * Review r3 V103 (Fable): Staked has all six handlers, so Aiken's dispatch would run the last one (propose) for a script
     * info tag no ledger writes; JuLC's entry switch has no arm for it. Propose is a branch of the fallback, whose other
     * branches fail: tags 6, 7 and 8 (the accepted context's fields unchanged) are refused by both, untraced.
     */
    @Test
    void propose_aScriptInfoTagAboveFive_isRefusedByBoth() {
        PlutusData ok = proposing(new GovernanceAction.InfoAction());
        same(ok, true);
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) ok).fields().get(2);
        for (int tag = 6; tag <= 8; tag++) {
            PlutusData odd = AikenPurposeGovernorsEvaluationTest.withScriptInfo(ok, PlutusData.constr(tag, info.fields().toArray(PlutusData[]::new)));
            refused(odd, null);
        }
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

    // ------------------------------------------------------------------ D10: the instance's arms, each check alone

    static EvalResult sameWith(PlutusData params, PlutusData ctx, boolean accepted, String trace) {
        EvalResult j = AikenRawContextGate.evaluate(julc, params, ctx), a = AikenRawContextGate.evaluate(aiken, params, ctx);
        AikenMutants.record(aiken, params, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
        return j;
    }

    static Address stakedAddress() {
        return new Address(script(), Optional.of(new StakingCredential.StakingHash(script())));
    }

    static final byte[] ID = AikenEvaluationOrderTest.seededId();

    static Value thread(long q) {
        return Value.singleton(new PolicyId(SCRIPT), new TokenName(ID), BigInteger.valueOf(q));
    }

    static TxOut stateOut(long deposits, long lovelace) {
        return new TxOut(stakedAddress(), Value.lovelace(BigInteger.valueOf(lovelace)).merge(thread(1)),
                new OutputDatum.OutputDatumInline(PlutusData.constr(0, i(deposits))), Optional.empty());
    }

    static PlutusData ctxOf(byte[] caller, long received, long balance, boolean off) {
        return PlutusData.constr(0, b(caller), i(received), i(balance), PlutusData.integer(off ? T0.add(BigInteger.ONE) : T0),
                PlutusData.integer(T0.add(WINDOW)));
    }

    static Interval range() {
        return new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true), new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false));
    }

    static PlutusData createWith(boolean seeded, Value mint, TxOut out, byte[] signer, PlutusData ctx) {
        var seed = AikenEvaluationOrderTest.SEED;
        var sb = ScriptContextTestBuilder.minting(new PolicyId(SCRIPT)).redeemer(PlutusData.constr(0, ref(seed), ctx)).validRange(range());
        if (seeded) sb.input(new TxInInfo(seed, new TxOut(wallet(K1), Value.lovelace(BigInteger.valueOf(50_000_000)), new OutputDatum.NoOutputDatum(),
                Optional.empty())));
        if (mint != null) sb.mint(mint);
        if (out != null) sb.output(out);
        if (signer != null) sb.signer(new PubKeyHash(signer));
        return sb.buildPlutusData();
    }

    static PlutusData hugeCtx(BigInteger received) {
        return PlutusData.constr(0, b(K1), PlutusData.integer(received), i(0), PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
    }

    /** The created state for {@code received}: its datum State(received), holding min ADA plus {@code extra}. */
    static TxOut hugeOut(BigInteger received, long lovelace) {
        return new TxOut(stakedAddress(), Value.lovelace(received.add(BigInteger.valueOf(lovelace - minAda)).add(BigInteger.valueOf(minAda)))
                .merge(thread(1)), new OutputDatum.OutputDatumInline(PlutusData.constr(0, PlutusData.integer(received))), Optional.empty());
    }

    @Test
    void create_andBurn_eachCheckAlone() {
        PlutusData c = ctxOf(K1, 5_000_000, 0, false);
        TxOut out = stateOut(5_000_000, minAda + 5_000_000);
        sameWith(PARAMS, createWith(true, thread(1), out, K1, c), true, null);
        sameWith(PARAMS, createWith(false, thread(1), out, K1, c), false, "create: seedSpent");
        sameWith(PARAMS, createWith(true, thread(1).merge(Value.singleton(new PolicyId(SCRIPT), new TokenName(new byte[] {0x01}), BigInteger.ONE)), out,
                K1, c), false, "create: mintOk");
        sameWith(PARAMS, createWith(true, thread(1), new TxOut(out.address(), out.value(), out.datum(),
                Optional.of(new ScriptHash(AikenEvaluationOrderTest.fill(28, 0x99)))), K1, c), false, "create: shapeOk");
        sameWith(PARAMS, createWith(true, thread(1), out, K2, c), false, "create: ctxOk");
        sameWith(PARAMS, createWith(true, thread(1), out, K1, ctxOf(K1, 5_000_000, 0, true)), false, "create: ctxOk");
        sameWith(PARAMS, createWith(true, thread(1), stateOut(5_000_001, minAda + 5_000_000), K1, c), false, "create: datumOk");
        sameWith(PARAMS, createWith(true, thread(1), stateOut(5_000_000, minAda + 5_000_001), K1, c), false, "create: valueOk");
        // params whose quorum is unreachable (3 of 2 keys): paramsQuorum
        PlutusData bad = PlutusData.constr(0, PlutusData.list(b(K1), b(K2)), i(3), b(POOL), b(PAYEE), i(CAP));
        sameWith(bad, createWith(true, thread(1), out, K1, c), false, "create: paramsQuorum_0");
        // datumFits (DEAD, F24): a datum over maxDatumBytes needs received >= 2^127, where the create's exact value fails first,
        // untraced in both (boundary vectors); its group with the value made not to fail is killed (noSurvivingMutant).
        {
            BigInteger q = BigInteger.ONE.shiftLeft(8 * 600);
            TxOut small = new TxOut(stakedAddress(), Value.lovelace(BigInteger.valueOf(minAda)).merge(thread(1)),
                    new OutputDatum.OutputDatumInline(PlutusData.constr(0, PlutusData.integer(q))), Optional.empty());
            EvalResult r = sameWith(PARAMS, createWith(true, thread(1), small, K1, hugeCtx(q)), false, null);
            assertEquals(List.of(), r.traces());
        }
        for (int bits : new int[] {126, 127, 8 * 600}) {
            BigInteger q = BigInteger.ONE.shiftLeft(bits);
            for (boolean seeded : new boolean[] {true, false}) {
                EvalResult r = sameWith(PARAMS, createWith(seeded, thread(1), hugeOut(q, minAda), K1, hugeCtx(q)), bits == 126 && seeded, null);
                if (bits > 126) assertEquals(List.of(), r.traces(), "untraced at 2^" + bits);
            }
        }
        PlutusData burn = ScriptContextTestBuilder.minting(new PolicyId(SCRIPT)).redeemer(PlutusData.constr(1)).mint(thread(-1)).buildPlutusData();
        sameWith(PARAMS, burn, true, null);
        sameWith(PARAMS, ScriptContextTestBuilder.minting(new PolicyId(SCRIPT)).redeemer(PlutusData.constr(1)).mint(thread(1)).buildPlutusData(), false, null);
    }

    static final TxOutRef OWN = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2B)), BigInteger.ZERO);

    static PlutusData spendState(PlutusData call, long deposits, long in, boolean quorum, Value mint, TxOut... outs) {
        PlutusData d = PlutusData.constr(0, i(deposits));
        var sb = council(ScriptContextTestBuilder.spending(OWN, d).redeemer(call).validRange(range()).input(new TxInInfo(OWN, stateOut(deposits, in))), quorum);
        for (TxOut o : outs) sb.output(o);
        if (mint != null) sb.mint(mint);
        return sb.buildPlutusData();
    }

    /** ADR r12 (review r3 C20): a deposit whose state token is 29 bytes long wherever it is named: not an instance. */
    @Test
    void aTokenOfAnotherKind_isRefused() {
        long in = minAda + 5_000_000;
        PlutusData dep = PlutusData.constr(0, ctxOf(K1, 1_000_000, 5_000_000, false));
        PlutusData ok = spendState(dep, 5_000_000, in, false, null, stateOut(6_000_000, in + 1_000_000));
        sameWith(PARAMS, ok, true, null);
        sameWith(PARAMS, AikenMutants.swap(ok, ID, AikenEvaluationOrderTest.fill(29, 0x4F)), false, null);
    }

    @Test
    void deposit_andClose_eachCheckAlone() {
        long in = minAda + 5_000_000;
        PlutusData dep = PlutusData.constr(0, ctxOf(K1, 1_000_000, 5_000_000, false));
        sameWith(PARAMS, spendState(dep, 5_000_000, in, false, null, stateOut(6_000_000, in + 1_000_000)), true, null);
        sameWith(PARAMS, spendState(PlutusData.constr(0, ctxOf(K1, 1_000_000, 5_000_000, true)), 5_000_000, in, false, null,
                stateOut(6_000_000, in + 1_000_000)), false, "Deposit: ctxOk");
        sameWith(PARAMS, spendState(dep, 5_000_000, in, false, null, stateOut(5_000_000, in + 1_000_000)), false, null);
        sameWith(PARAMS, spendState(dep, 5_000_000, in, false, null, stateOut(6_000_000, in)), false, null);

        PlutusData close = PlutusData.constr(1, ctxOf(K1, 0, in, false));
        TxOut pay = new TxOut(wallet(PAYEE), Value.lovelace(BigInteger.valueOf(in)), new OutputDatum.OutputDatumInline(ref(OWN)), Optional.empty());
        sameWith(PARAMS, spendState(close, 5_000_000, in, true, thread(-1), pay), true, null);
        sameWith(PARAMS, spendState(PlutusData.constr(1, ctxOf(K1, 0, in, true)), 5_000_000, in, true, thread(-1), pay), false, "Close: ctxOk");
        sameWith(PARAMS, spendState(close, 5_000_000, in, false, thread(-1), pay), false, "Close: quorum");
        sameWith(PARAMS, spendState(close, 5_000_000, in, true, null, pay), false, null);
        sameWith(PARAMS, spendState(close, 5_000_000, in, true, thread(-1)), false, null);
    }

    // ------------------------------------------------------------------ F24: withdraw's allocated value, where JuLC computes it

    /** Staked whose collect sends nothing for any amount <= 0 (so the sends do not fail first on an amount out of range). */
    static String noneBelowOne(String text) {
        return text.replace("amount.signum() == 0 ? Sends.none()", "amount.signum() <= 0 ? Sends.none()").replace("  if amount == 0 {\n", "  if amount <= 0 {\n");
    }

    /**
     * F24: JuLC computes allocated (sendsTotal(sends) against lovelaceValue(r.amount())) as a statement before its
     * conjunction, and lovelaceValue fails at |amount| >= 2^127: there it fails untraced, though marked/amountOk are
     * false too. The Aiken withdraw computes it at the same place. A variant whose sends are empty for such amounts.
     */
    @Test
    void withdraw_anAmountInsertCoinRefuses_failsUntraced_asJuLC() throws Exception {
        var variant = AikenDenyWarningsTest.build("staked", true, AikenPurposesEvaluationTest::noneBelowOne);
        assertTrue(variant.result().success(), variant.result().errors().toString());
        assertTrue(Files.readString(AikenTestSupport.validatorFile(variant.project(), "staked")).contains("let allocated_v__: Value = value.lovelace(r.amount)"));
        var a = AikenEvaluationOrderTest.loadAiken(variant.result().out(), "t.aiken.StakedValidator");
        var j = AikenDenyWarningsTest.julcOf("staked", AikenPurposesEvaluationTest::noneBelowOne);
        BigInteger big = BigInteger.ONE.shiftLeft(127);
        for (BigInteger amount : List.of(BigInteger.valueOf(-1), big.negate(), big.negate().subtract(BigInteger.ONE), big.shiftLeft(9).negate())) {
            for (long marker : new long[] {74, 75}) {
                PlutusData ctx = withdrawal(PlutusData.constr(0, i(marker), PlutusData.integer(amount)), REWARDS, true, null, null);
                EvalResult jr = AikenRawContextGate.evaluate(j, PARAMS, ctx), ar = AikenRawContextGate.evaluate(a, PARAMS, ctx);
                assertFalse(jr.isSuccess(), "JuLC: " + jr);
                assertFalse(ar.isSuccess(), "Aiken: " + ar);
                assertEquals(jr.traces(), ar.traces(), amount + "/" + marker + ": " + ar);
                if (amount.compareTo(big.negate()) < 0) assertEquals(List.of(), jr.traces(), "JuLC fails at lovelaceValue, untraced");
                else assertFalse(jr.traces().isEmpty(), amount + ": " + jr.traces());
            }
        }
    }
}
