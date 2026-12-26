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
import java.nio.file.Files;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2, deposits evaluated (ADR-0011 D3, I40): the Stall and Pot fixtures built by both backends (traces on) and
 * run on one transaction in which a sale deposits its fee into the pot, which collects it. Each validator runs on its
 * own spend of that transaction; every case gets the same verdict and traces from both backends: the sale and the
 * collection accepted; a claim with another memo, no registry, or no pot input refused for the stall; a pot keeping too
 * little, and a non-receiving action with a claim on its output, refused for the pot. Malformed deployment inputs are
 * the exception (ADR-0026 D12): an ill-typed {@code params.pot} of another tag is accepted by JuLC and refused by Aiken
 * at its {@code #params:} key ({@code sell_underIllTypedPotParams_isRefusedAtTheParamsKey}).
 */
class AikenDepositsEvaluationTest {

    static final byte[] BUYER = AikenEvaluationOrderTest.fill(28, 0x5A);
    static final byte[] OWNER = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] STALL = AikenEvaluationOrderTest.fill(28, 0x53);
    static final byte[] POT = AikenEvaluationOrderTest.fill(28, 0x50);
    static final byte[] STALL_ID = AikenEvaluationOrderTest.fill(32, 0x1D);
    static final byte[] POT_ID = AikenEvaluationOrderTest.fill(32, 0x2D);
    static final TxOutRef STALL_IN = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3C)), BigInteger.ZERO);
    static final TxOutRef POT_IN = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3D)), BigInteger.ONE);
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;
    static final long IN = 10_000_000;
    static final long PRICE = 5_000_000;
    static final long FEE = PRICE * 100 / 10_000;

    static Program julcStall, aikenStall, julcPot, aikenPot;
    static long minAda;
    static byte[] outputVerifier;

    @BeforeAll
    static void build() throws Exception {
        var stall = AikenBackendEndToEndTest.build("stall", true);
        assertTrue(stall.result().success(), stall.result().errors().toString());
        aikenStall = AikenEvaluationOrderTest.loadAiken(stall.result().out(), "t.aiken.StallValidator");
        var pot = AikenBackendEndToEndTest.build("pot", true);
        assertTrue(pot.result().success(), pot.result().errors().toString());
        aikenPot = AikenEvaluationOrderTest.loadAiken(pot.result().out(), "t.aiken.PotValidator");
        String ak = Files.readString(AikenTestSupport.validatorFile(pot.project(), "pot"));
        var m = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(ak);
        assertTrue(m.find());
        minAda = Long.parseLong(m.group(1));
        var v = java.util.regex.Pattern.compile("const output_verifier: ByteArray =\\s+#\"([0-9a-f]+)\"").matcher(ak);
        assertTrue(v.find());
        outputVerifier = HexFormat.of().parseHex(v.group(1));
        julcStall = julc("Stall");
        julcPot = julc("Pot");
    }

    static Program julc(String contract) throws Exception {
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/" + contract.toLowerCase() + "/" + contract + ".java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/" + contract + ".java", java)), List.of("-Ajoust.traces=true"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        return AikenEvaluationOrderTest.load(r.out(), "t.aiken." + contract + "Validator");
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

    static PlutusData ctx(long received, long balance) {
        return PlutusData.constr(0, b(BUYER), i(received), i(balance), PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
    }

    static PlutusData lovelaceData(long q) {
        return PlutusData.map(new PlutusData.Pair(b(new byte[0]), PlutusData.map(new PlutusData.Pair(b(new byte[0]), i(q)))));
    }

    static final PlutusData PARAMS = PlutusData.constr(0, PlutusData.constr(0, b(POT), b(POT_ID)), i(100));

    static PlutusData stallState(long sales) {
        return PlutusData.constr(0, b(OWNER), i(sales));
    }

    static PlutusData potState(long collected, long deposits) {
        return PlutusData.constr(0, b(OWNER), i(collected), i(deposits));
    }

    static TxOut at(byte[] script, byte[] id, PlutusData datum, long lovelace) {
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(script)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(lovelace)).merge(Value.singleton(new PolicyId(script), new TokenName(id), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    /** The registry's deposit claim by the stall's input on output 1 (the pot's), with {@code memo}. */
    static PlutusData registry(PlutusData memo) {
        return PlutusData.constr(0, PlutusData.list(),
                PlutusData.list(PlutusData.constr(0, i(1), ref(STALL_IN), lovelaceData(FEE), memo)));
    }

    /**
     * The sale-and-collect transaction, spent at {@code own} with {@code call}: the stall's and the pot's inputs (the pot's
     * only when {@code potIn}), the stall's continuing output and the pot's (holding {@code potKeeps} more), the registry.
     */
    static PlutusData tx(TxOutRef own, PlutusData ownDatum, PlutusData call, PlutusData potCall, boolean potIn, long potKeeps,
                         PlutusData registry, PlutusData potNext) {
        return tx(own, ownDatum, call, potCall, potIn, potKeeps, registry, potNext, POT_ID);
    }

    /** As above, with the pot's instance named {@code potId}. */
    static PlutusData tx(TxOutRef own, PlutusData ownDatum, PlutusData call, PlutusData potCall, boolean potIn, long potKeeps,
                         PlutusData registry, PlutusData potNext, byte[] potId) {
        var sb = ScriptContextTestBuilder.spending(own, ownDatum).redeemer(call)
                .input(new TxInInfo(STALL_IN, at(STALL, STALL_ID, stallState(0), IN)));
        if (potIn) sb.input(new TxInInfo(POT_IN, at(POT, potId, potState(0, 0), IN)));
        sb.output(at(STALL, STALL_ID, stallState(PRICE - FEE), IN + PRICE - FEE))
                .output(at(POT, potId, potNext, IN + potKeeps))
                .signer(new PubKeyHash(BUYER))
                .validRange(new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                        new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false)))
                .redeemerEntry(new ScriptPurpose.Spending(STALL_IN), PlutusData.constr(0, i(PRICE), ctx(PRICE, IN - minAda)));
        if (potIn) sb.redeemerEntry(new ScriptPurpose.Spending(POT_IN), potCall);
        if (registry != null) {
            sb.redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))), registry);
        }
        return sb.buildPlutusData();
    }

    static PlutusData sell() {
        return PlutusData.constr(0, i(PRICE), ctx(PRICE, IN - minAda));
    }

    static PlutusData collect() {
        return PlutusData.constr(0, ctx(0, IN - minAda));
    }
    static final PlutusData MEMO = b(BUYER);

    static PlutusData sale(PlutusData registry, boolean potIn) {
        return tx(STALL_IN, stallState(0), sell(), collect(), potIn, FEE, registry, potState(FEE, 1));
    }

    static PlutusData collection(PlutusData call, long keeps, PlutusData next) {
        return tx(POT_IN, potState(0, 0), call, call, true, keeps, registry(MEMO), next);
    }

    static EvalResult same(Program julc, Program aiken, PlutusData params, PlutusData ctx, boolean accepted) {
        EvalResult j = params == null ? ValidatorTest.evaluate(julc, ctx) : ValidatorTest.evaluate(julc, params, ctx);
        EvalResult a = params == null ? ValidatorTest.evaluate(aiken, ctx) : ValidatorTest.evaluate(aiken, params, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    static void stallRefused(PlutusData ctx, String trace) {
        EvalResult j = same(julcStall, aikenStall, PARAMS, ctx, false);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
    }

    static void potRefused(PlutusData ctx, String trace) {
        EvalResult j = same(julcPot, aikenPot, null, ctx, false);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
    }

    // ------------------------------------------------------------------ the stall: deposits made

    @Test
    void sell_depositingTheFee_isAccepted() {
        same(julcStall, aikenStall, PARAMS, sale(registry(MEMO), true), true);
    }

    @Test
    void sell_claimedWithAnotherMemo_isRefused() {
        stallRefused(sale(registry(b(OWNER)), true), "settle: deposited");
    }

    @Test
    void sell_withoutARegistry_isRefused() {
        stallRefused(sale(null, true), "settle: deposited");
    }

    @Test
    void sell_withoutThePotsInput_isRefused() {
        stallRefused(sale(registry(MEMO), false), "settle: deposited");
    }

    // Review V3 on #238: each deposit check refuses on its own (the rest of the context is right).

    static PlutusData claimOn(long output, PlutusData memo) {
        return PlutusData.constr(0, i(output), ref(STALL_IN), lovelaceData(FEE), memo);
    }

    @Test
    void sell_withASecondClaimByTheStall_isRefused() {
        // G: the stall's input claims one more deposit than it makes (the same claim twice, or another output).
        stallRefused(sale(PlutusData.constr(0, PlutusData.list(), PlutusData.list(claimOn(1, MEMO), claimOn(1, MEMO))), true), "settle: deposited");
        stallRefused(sale(PlutusData.constr(0, PlutusData.list(), PlutusData.list(claimOn(1, MEMO), claimOn(0, MEMO))), true), "settle: deposited");
        // A claim by another input beside the stall's is not the stall's business.
        same(julcStall, aikenStall, PARAMS, sale(PlutusData.constr(0, PlutusData.list(), PlutusData.list(claimOn(1, MEMO),
                PlutusData.constr(0, i(1), ref(POT_IN), lovelaceData(FEE), MEMO))), true), true);
    }

    @Test
    void sell_depositingIntoItself_isRefused() {
        // I: the params name the stall's own instance; the claim is on the stall's output, which the stall spends.
        PlutusData self = PlutusData.constr(0, PlutusData.constr(0, b(STALL), b(STALL_ID)), i(100));
        EvalResult j = same(julcStall, aikenStall, self, tx(STALL_IN, stallState(0), sell(), collect(), true, FEE,
                PlutusData.constr(0, PlutusData.list(), PlutusData.list(claimOn(0, MEMO))), potState(FEE, 1)), false);
        assertTrue(j.traces().contains("settle: deposited"), j.traces().toString());
    }

    @Test
    void sell_depositingIntoAnInstanceOfAnotherLength_isRefused() {
        // S: a 31-byte instance name, spent and receiving like a real one.
        byte[] shortId = AikenEvaluationOrderTest.fill(31, 0x2D);
        PlutusData params = PlutusData.constr(0, PlutusData.constr(0, b(POT), b(shortId)), i(100));
        EvalResult j = same(julcStall, aikenStall, params, tx(STALL_IN, stallState(0), sell(), collect(), true, FEE, registry(MEMO),
                potState(FEE, 1), shortId), false);
        assertTrue(j.traces().contains("settle: deposited"), j.traces().toString());
        // The same context with the 32-byte name is accepted.
        same(julcStall, aikenStall, PARAMS, tx(STALL_IN, stallState(0), sell(), collect(), true, FEE, registry(MEMO), potState(FEE, 1), POT_ID), true);
    }

    @Test
    void sell_claimingTheDepositOnAnotherOutput_isRefused() {
        // V5 (#238 r2, made_all): the only claim matching the deposit names output 0 (the stall's), not the pot's (1).
        stallRefused(sale(PlutusData.constr(0, PlutusData.list(), PlutusData.list(claimOn(0, MEMO))), true), "settle: deposited");
    }

    @Test
    void sell_intoAPotWhoseTokenSitsAwayFromItsScript_fails() {
        // V5 (#238 r2, index_with): the pot's token is in an output at a wallet (claimed there): it is no receiving output.
        TxOut away = new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(BUYER)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(IN + FEE)).merge(Value.singleton(new PolicyId(POT), new TokenName(POT_ID), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(potState(FEE, 1)), Optional.empty());
        var ctx = ScriptContextTestBuilder.spending(STALL_IN, stallState(0)).redeemer(sell())
                .input(new TxInInfo(STALL_IN, at(STALL, STALL_ID, stallState(0), IN)))
                .input(new TxInInfo(POT_IN, at(POT, POT_ID, potState(0, 0), IN)))
                .output(at(STALL, STALL_ID, stallState(PRICE - FEE), IN + PRICE - FEE))
                .output(away)
                .signer(new PubKeyHash(BUYER))
                .validRange(new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                        new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false)))
                .redeemerEntry(new ScriptPurpose.Spending(POT_IN), collect())
                .redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))), registry(MEMO))
                .buildPlutusData();
        stallRefused(ctx, null);
    }

    @Test
    void sell_underIllTypedPotParams_isRefusedAtTheParamsKey() {
        // Fable's V301 (#238 final pass): the fixture's sell checks the params it reads on entry, as the emitter's corpus
        // Stall does, never at a later check's key. Aiken's entry decode fails with #params:spend0.0 on a wrong tag or
        // arity and bare on a leaf of another kind, as the emitter's decoder does; JuLC's accessor fails bare where it
        // reads the fault, and does not read the tag (Aiken refusing more: the I8 exception for malformed deployment
        // inputs, deliberately stricter, ADR-0026 D12).
        String key = "#params:spend0.0";
        Object[][] rows = {
                {i(7), false, null},                                              // not a record: bare
                {PlutusData.constr(0, b(POT)), false, key},                       // no instance
                {PlutusData.constr(1, b(POT), b(POT_ID)), true, key},             // another tag: JuLC accepts
                {PlutusData.constr(0, b(POT), i(1)), false, null},                // an Int instance: bare
                {PlutusData.constr(0, i(1), b(POT_ID)), false, null},             // an Int policy: bare
        };
        for (Object[] row : rows) {
            PlutusData pot = (PlutusData) row[0];
            PlutusData params = PlutusData.constr(0, pot, i(100));
            PlutusData ctx = sale(registry(MEMO), true);
            EvalResult j = ValidatorTest.evaluate(julcStall, params, ctx);
            EvalResult a = ValidatorTest.evaluate(aikenStall, params, ctx);
            assertEquals(row[1], j.isSuccess(), "JuLC's verdict for pot " + pot + ": " + j);
            assertFalse(a.isSuccess(), "Aiken refuses pot " + pot + ": " + a);
            assertEquals(List.of(), j.traces(), "JuLC traces nothing for pot " + pot);
            assertEquals(row[2] == null ? List.of() : List.of(row[2]), a.traces(), "Aiken's entry check for pot " + pot);
        }
    }

    // ------------------------------------------------------------------ the pot: deposits received

    @Test
    void collect_takesTheDeposit() {
        same(julcPot, aikenPot, null, collection(collect(), FEE, potState(FEE, 1)), true);
    }

    @Test
    void collect_keepingLessThanTheDeposit_isRefused() {
        potRefused(collection(collect(), FEE - 1, potState(FEE, 1)), "settle: valueOk");
    }

    @Test
    void collect_ignoresAClaimOnAnotherOutput() {
        // V5 (#238 r2, keep_at): beside the deposit on the pot's output (1), a claim on output 0 is not the pot's.
        PlutusData reg = PlutusData.constr(0, PlutusData.list(), PlutusData.list(claimOn(1, MEMO), claimOn(0, MEMO)));
        same(julcPot, aikenPot, null, tx(POT_IN, potState(0, 0), collect(), collect(), true, FEE, reg, potState(FEE, 1)), true);
    }

    @Test
    void handOver_withAClaimOnAnotherOutputOnly_isAccepted() {
        // V5 (#238 r2, keep_at): a call that takes no deposits ignores a claim on another output (here 1, a wallet's).
        PlutusData handOver = PlutusData.constr(1, b(BUYER));
        PlutusData next = PlutusData.constr(0, b(BUYER), i(0), i(0));
        var ctx = ScriptContextTestBuilder.spending(POT_IN, potState(0, 0)).redeemer(handOver)
                .input(new TxInInfo(POT_IN, at(POT, POT_ID, potState(0, 0), IN)))
                .output(at(POT, POT_ID, next, IN))
                .output(new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(BUYER)), Optional.empty()),
                        Value.lovelace(BigInteger.valueOf(FEE)), new OutputDatum.NoOutputDatum(), Optional.empty()))
                .signer(new PubKeyHash(OWNER))
                .redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))),
                        PlutusData.constr(0, PlutusData.list(), PlutusData.list(PlutusData.constr(0, i(1), ref(STALL_IN), lovelaceData(FEE), MEMO))))
                .buildPlutusData();
        same(julcPot, aikenPot, null, ctx, true);
    }

    @Test
    void handOver_withAClaimOnItsOutput_isRefused() {
        PlutusData handOver = PlutusData.constr(1, b(BUYER));
        PlutusData next = PlutusData.constr(0, b(BUYER), i(0), i(0));
        var ctx = ScriptContextTestBuilder.spending(POT_IN, potState(0, 0)).redeemer(handOver)
                .input(new TxInInfo(POT_IN, at(POT, POT_ID, potState(0, 0), IN)))
                .output(at(POT, POT_ID, next, IN))
                .signer(new PubKeyHash(OWNER))
                .redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))),
                        PlutusData.constr(0, PlutusData.list(), PlutusData.list(PlutusData.constr(0, i(0), ref(STALL_IN), lovelaceData(FEE), MEMO))))
                .buildPlutusData();
        potRefused(ctx, "settle: refuses");
    }

    @Test
    void collect_withNothingDeposited_tracesTheRequire() {
        var ctx = ScriptContextTestBuilder.spending(POT_IN, potState(0, 0)).redeemer(collect())
                .input(new TxInInfo(POT_IN, at(POT, POT_ID, potState(0, 0), IN)))
                .output(at(POT, POT_ID, potState(0, 0), IN))
                .signer(new PubKeyHash(BUYER))
                .validRange(new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                        new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false)))
                .buildPlutusData();
        potRefused(ctx, "nothing deposited");
    }
}
