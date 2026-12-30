package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.Interval;
import org.julclang.ledger.IntervalBound;
import org.julclang.ledger.IntervalBoundType;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TokenName;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2, the asset path of ADR-0007 evaluated: the Dex fixture built by both backends (traces on) and run on the
 * same script contexts. Every case gets the same verdict and the same traces from the Aiken validator as from the JuLC
 * one: a create with funds and its exact value; liquidity added (accepted assets, an LP mint through ByAction, a send
 * through the output registry), removed (a burn, a payout and a send), a swap (a payout, no registry); the destroy (a
 * send of what is held, the burn); the burn and ByAction arms. And the refusals of each settlement part.
 */
class AikenAssetsEvaluationTest {

    static final byte[] ADMIN = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] USER = AikenEvaluationOrderTest.fill(28, 0x5A);
    static final byte[] POLICY = AikenEvaluationOrderTest.POLICY;
    static final byte[] ID = AikenEvaluationOrderTest.ID;
    static final byte[] TP = AikenEvaluationOrderTest.fill(28, 0x99);
    static final byte[] TN = "tok".getBytes(StandardCharsets.UTF_8);
    static final byte[] LP = AikenEvaluationOrderTest.fill(28, 0x4C);
    static final TxOutRef OWN = AikenEvaluationOrderTest.OWN;
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;
    static final long IN = 10_000_000;

    static Program julc;
    static Program aiken;
    static long minAda;
    static byte[] outputVerifier;

    @BeforeAll
    static void build() throws Exception {
        var built = AikenBackendEndToEndTest.build("dex", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.DexValidator");
        String ak = Files.readString(AikenTestSupport.validatorFile(built.project(), "dex"));
        var m = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(ak);
        assertTrue(m.find());
        minAda = Long.parseLong(m.group(1));
        var v = java.util.regex.Pattern.compile("const output_verifier: ByteArray =\\s+#\"([0-9a-f]+)\"").matcher(ak);
        assertTrue(v.find());
        outputVerifier = HexFormat.of().parseHex(v.group(1));
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/dex/Dex.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Dex.java", java)), List.of("-Ajoust.traces=true"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.DexValidator");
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

    static PlutusData pool(byte[] lpName, long supply) {
        return PlutusData.constr(0, b(ADMIN), b(TP), b(TN), b(lpName), i(supply));
    }

    static PlutusData ctx(byte[] caller, long received, long balance) {
        return PlutusData.constr(0, b(caller), i(received), i(balance), PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
    }

    /** A value as data, policy -> name -> quantity, in the given order. */
    static PlutusData assets(byte[] policy, byte[] name, long q) {
        return PlutusData.map(new PlutusData.Pair(b(policy), PlutusData.map(new PlutusData.Pair(b(name), i(q)))));
    }

    static Value lovelace(long q) {
        return Value.lovelace(BigInteger.valueOf(q));
    }

    static Value token(byte[] policy, byte[] name, long q) {
        return Value.singleton(new PolicyId(policy), new TokenName(name), BigInteger.valueOf(q));
    }

    static Address script() {
        return new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty());
    }

    static Address wallet(byte[] key) {
        return new Address(new Credential.PubKeyCredential(new PubKeyHash(key)), Optional.empty());
    }

    static TxOut stateOut(PlutusData datum, Value v) {
        return new TxOut(script(), v.merge(token(POLICY, ID, 1)), new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    static TxOut payout(byte[] to, long lovelace) {
        return new TxOut(wallet(to), lovelace(lovelace), new OutputDatum.OutputDatumInline(ref(OWN)), Optional.empty());
    }

    static TxOut send(byte[] to, Value v) {
        return new TxOut(wallet(to), lovelace(2_000_000).merge(v), new OutputDatum.NoOutputDatum(), Optional.empty());
    }

    static Interval window() {
        return new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false));
    }

    /** The output registry claiming output {@code index} for the own input's sends. */
    static PlutusData registry(long index) {
        return PlutusData.constr(0, PlutusData.list(PlutusData.constr(0, i(index), ref(OWN))), PlutusData.list());
    }

    static ScriptPurpose verifier() {
        return new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier)));
    }

    static PlutusData byAction() {
        return PlutusData.constr(2, ref(OWN));
    }

    /** Spends the pool (holding {@code held}) with {@code call}, signed by {@code signer}. */
    static ScriptContextTestBuilder spend(PlutusData datum, Value held, PlutusData call, byte[] signer) {
        return ScriptContextTestBuilder.spending(OWN, datum).redeemer(call)
                .input(new TxInInfo(OWN, stateOut(datum, lovelace(IN).merge(held))))
                .validRange(window()).signer(new PubKeyHash(signer));
    }

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = ValidatorTest.evaluate(julc, ctx), a = ValidatorTest.evaluate(aiken, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    static void refused(PlutusData ctx, String trace) {
        EvalResult j = same(ctx, false);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
    }

    // ------------------------------------------------------------------ create

    static PlutusData create(Value extra) {
        var seed = AikenEvaluationOrderTest.SEED;
        byte[] id = AikenEvaluationOrderTest.seededId();
        byte[] lpName = com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash224(id);
        Value thread = token(POLICY, id, 1);
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY))
                .redeemer(PlutusData.constr(0, ref(seed), b(TP), b(TN), ctx(ADMIN, 0, 0)))
                .input(new TxInInfo(seed, new TxOut(wallet(ADMIN), lovelace(50_000_000), new OutputDatum.NoOutputDatum(), Optional.empty())))
                .mint(thread).signer(new PubKeyHash(ADMIN)).validRange(window())
                // Value.merge puts the merged policies first: the thread token last keeps the ledger's (sorted) order here.
                .output(new TxOut(script(), lovelace(minAda).merge(extra).merge(thread), new OutputDatum.OutputDatumInline(pool(lpName, 0)),
                        Optional.empty()))
                .buildPlutusData();
    }

    @Test
    void create_withFunds_isAccepted_andAnExtraTokenRefused() {
        same(create(Value.lovelace(BigInteger.ZERO)), true);
        refused(create(token(TP, TN, 1)), "create: valueOk");
        // An instance create never accepts assets (the state type is the @Init's return type, so its record cannot add
        // 'accepted'; .jsc: JSC0426): the tokens the caller brings are refused, an own-policy token as well (review C9).
        refused(create(token(TP, TN, 40)), "create: valueOk");
        refused(create(token(TP, TN, 1).merge(token(TP, new byte[]{0x01}, 1))), "create: valueOk");
        refused(create(token(POLICY, new byte[]{0x01}, 1)), "create: valueOk");
    }

    /** A create whose ctx says {@code received} (Dex's init takes no payment: only 0 passes ctxOk). */
    static PlutusData createReceiving(BigInteger received, boolean seeded) {
        var seed = AikenEvaluationOrderTest.SEED;
        byte[] id = AikenEvaluationOrderTest.seededId();
        byte[] lpName = com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash224(id);
        Value thread = token(POLICY, id, 1);
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POLICY))
                .redeemer(PlutusData.constr(0, ref(seed), b(TP), b(TN), PlutusData.constr(0, b(ADMIN), PlutusData.integer(received), i(0),
                        PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)))));
        if (seeded) {
            sb.input(new TxInInfo(seed, new TxOut(wallet(ADMIN), lovelace(50_000_000), new OutputDatum.NoOutputDatum(), Optional.empty())));
        }
        return sb.mint(thread).signer(new PubKeyHash(ADMIN)).validRange(window())
                .output(new TxOut(script(), lovelace(minAda).merge(thread), new OutputDatum.OutputDatumInline(pool(lpName, 0)), Optional.empty()))
                .buildPlutusData();
    }

    /**
     * F24: JuLC computes the create's exact value (insertCoin of MIN_ADA + ctx.received) as a statement before its
     * conjunction, and insertCoin fails at |quantity| >= 2^127: there it fails untraced, whatever else is wrong (here the
     * seed unspent, or ctxOk). The Aiken create computes it at the same place: the same verdicts and traces.
     */
    @Test
    void create_aQuantityInsertCoinRefuses_failsUntraced_asJuLC() {
        BigInteger big = BigInteger.ONE.shiftLeft(127);
        for (BigInteger q : List.of(big.subtract(BigInteger.valueOf(minAda + 1)), big.subtract(BigInteger.valueOf(minAda)), big, big.shiftLeft(73),
                big.negate().subtract(BigInteger.valueOf(minAda)), big.negate().subtract(BigInteger.valueOf(minAda + 1)), big.shiftLeft(73).negate())) {
            BigInteger quantity = q.add(BigInteger.valueOf(minAda));
            boolean fails = quantity.compareTo(big) >= 0 || quantity.compareTo(big.negate()) < 0;
            for (boolean seeded : new boolean[] {true, false}) {
                EvalResult j = same(createReceiving(q, seeded), false);
                if (fails) {
                    assertEquals(List.of(), j.traces(), "JuLC fails at insertCoin, untraced (" + q + ")");
                } else {
                    assertTrue(j.traces().contains(seeded ? "create: ctxOk" : "create: seedSpent"), q + ": " + j.traces());
                }
            }
        }
    }

    // ------------------------------------------------------------------ addLiquidity: accepted, mint, send

    static PlutusData add(long offered, Value kept, PlutusData registry, PlutusData mintRedeemer) {
        PlutusData before = pool(LP, 0);
        PlutusData call = PlutusData.constr(0, i(50), ctx(USER, 2_000_000, IN - minAda), assets(TP, TN, offered));
        var sb = spend(before, Value.lovelace(BigInteger.ZERO), call, USER)
                .output(stateOut(pool(LP, 2_000_000), lovelace(IN + 2_000_000).merge(kept)))
                .output(send(USER, token(POLICY, LP, 2_000_000)))
                .mint(token(POLICY, LP, 2_000_000));
        if (mintRedeemer != null) sb.redeemerEntry(new ScriptPurpose.Minting(new PolicyId(POLICY)), mintRedeemer);
        if (registry != null) sb.redeemerEntry(verifier(), registry);
        return sb.buildPlutusData();
    }

    @Test
    void addLiquidity_acceptedMintedAndSent_isAccepted() {
        same(add(50, token(TP, TN, 50), registry(1), byAction()), true);
    }

    @Test
    void addLiquidity_keepingTooLittle_isRefusedByTheValueEquation() {
        refused(add(50, token(TP, TN, 49), registry(1), byAction()), "settle: valueOk");
    }

    @Test
    void addLiquidity_offeringOtherThanItAccepts_isRefused() {
        refused(add(40, token(TP, TN, 50), registry(1), byAction()), "settle: acceptedOk");
    }

    @Test
    void addLiquidity_claimingTheContinuingOutput_isRefusedAsUnsent() {
        refused(add(50, token(TP, TN, 50), registry(0), byAction()), "settle: sent");
    }

    @Test
    void addLiquidity_withoutARegistry_failsAlike() {
        refused(add(50, token(TP, TN, 50), null, byAction()), null);
    }

    @Test
    void addLiquidity_mintedUnderAnotherRedeemer_isRefused() {
        refused(add(50, token(TP, TN, 50), registry(1), PlutusData.constr(1)), "settle: minted");
    }

    @Test
    void addLiquidity_ofZero_tracesTheRequire() {
        PlutusData call = PlutusData.constr(0, i(0), ctx(USER, 2_000_000, IN - minAda), assets(TP, TN, 1));
        refused(spend(pool(LP, 0), Value.lovelace(BigInteger.ZERO), call, USER).buildPlutusData(), "add both ADA and tokens");
    }

    // ------------------------------------------------------------------ removeLiquidity: burn, payout, send

    @Test
    void removeLiquidity_burnsPaysAndSends() {
        // Supply 1000, holding 600 tokens: removing 500 pays half the lovelace balance and sends 300 tokens.
        PlutusData before = pool(LP, 1000);
        long balance = IN - minAda;
        PlutusData call = PlutusData.constr(1, i(500), ctx(USER, 0, balance), assets(POLICY, LP, 500));
        Value held = token(TP, TN, 600);
        PlutusData ok = spend(before, held, call, USER)
                .output(stateOut(pool(LP, 500), lovelace(IN - balance / 2).merge(token(TP, TN, 300))))
                .output(send(USER, token(TP, TN, 300)))
                .output(payout(USER, balance / 2))
                .mint(token(POLICY, LP, -500))
                .redeemerEntry(new ScriptPurpose.Minting(new PolicyId(POLICY)), byAction())
                .redeemerEntry(verifier(), registry(1))
                .buildPlutusData();
        same(ok, true);
        PlutusData unpaid = spend(before, held, call, USER)
                .output(stateOut(pool(LP, 500), lovelace(IN - balance / 2).merge(token(TP, TN, 300))))
                .output(send(USER, token(TP, TN, 300)))
                .mint(token(POLICY, LP, -500))
                .redeemerEntry(new ScriptPurpose.Minting(new PolicyId(POLICY)), byAction())
                .redeemerEntry(verifier(), registry(1))
                .buildPlutusData();
        refused(unpaid, "settle: paid");
    }

    // ------------------------------------------------------------------ swap: a payout, no registry, no mint

    @Test
    void swapTokenForAda_paysOut_withoutARegistry() {
        long balance = IN - minAda;
        long out = (balance * 99_700) / (1000 * 1000 + 99_700);
        PlutusData call = PlutusData.constr(2, i(100), i(1), ctx(USER, 0, balance), assets(TP, TN, 100));
        PlutusData before = pool(LP, 7);
        same(spend(before, token(TP, TN, 1000), call, USER)
                .output(stateOut(before, lovelace(IN - out).merge(token(TP, TN, 1100))))
                .output(payout(USER, out))
                .buildPlutusData(), true);
        // A slippage bound above the output: the transition's require.
        PlutusData greedy = PlutusData.constr(2, i(100), i(out + 1), ctx(USER, 0, balance), assets(TP, TN, 100));
        refused(spend(before, token(TP, TN, 1000), greedy, USER).buildPlutusData(), "slippage: output below minOut");
    }

    // ------------------------------------------------------------------ close: payouts, a send of what is held, the burn

    static PlutusData close(byte[] signer, boolean burn) {
        PlutusData before = pool(LP, 0);
        var sb = spend(before, token(TP, TN, 5), PlutusData.constr(3, ctx(ADMIN, 0, IN)), signer)
                .output(payout(ADMIN, IN))
                .output(send(ADMIN, token(TP, TN, 5)))
                .redeemerEntry(verifier(), registry(1));
        if (burn) sb.mint(token(POLICY, ID, -1));
        return sb.buildPlutusData();
    }

    @Test
    void close_sendsWhatIsHeld_andBurns() {
        same(close(ADMIN, true), true);
        refused(close(ADMIN, false), "settle: valueOk");
        refused(close(USER, true), "Close: signed_admin");
    }

    // ------------------------------------------------------------------ the mint arms

    @Test
    void burn_takesOnlyReservedNames() {
        var burn = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1));
        same(burn.mint(token(POLICY, ID, -1)).buildPlutusData(), true);
        var user = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1));
        same(user.mint(token(POLICY, LP, -1)).buildPlutusData(), false);
        // V5 (#238 r2): a reserved name moves by exactly -1; minting one (+1), or burning two, is refused.
        var plus = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1));
        same(plus.mint(token(POLICY, ID, 1)).buildPlutusData(), false);
        var two = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1));
        same(two.mint(token(POLICY, ID, -2)).buildPlutusData(), false);
    }

    static PlutusData mintFor(PlutusData spendCall) {
        PlutusData datum = pool(LP, 0);
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(byAction())
                .input(new TxInInfo(OWN, stateOut(datum, lovelace(IN))))
                .redeemerEntry(new ScriptPurpose.Spending(OWN), spendCall)
                .mint(token(POLICY, LP, 10))
                .buildPlutusData();
    }

    @Test
    void byAction_namesAStateInputSpentWithAMintingMethod() {
        same(mintFor(PlutusData.constr(0, i(1), ctx(USER, 1, 1), assets(TP, TN, 1))), true);
        same(mintFor(PlutusData.constr(3, ctx(ADMIN, 0, IN))), false);
    }
}
