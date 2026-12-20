package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptPurpose;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.PolicyId;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * ADR-0026 I2 over hand-built contexts: the Aiken validator never accepts what the JuLC one refuses, whatever the ledger
 * values of the TxInfo hold (#238, the author follow-up on Fable's ADR review F20 and Codex r2 F9). Each case starts from
 * an accepted Dex or Stall transaction and rewrites one ledger value as raw data, into a form the ledger never produces:
 *
 * <ul>
 *   <li>a send's output holding an unrelated negative quantity: JuLC's {@code valueContains} refuses it (both operands'
 *       signs are checked), so Aiken refuses it too;</li>
 *   <li>a send's output whose policies are out of order: JuLC's {@code unValueData} refuses it, so Aiken refuses it too;</li>
 *   <li>a value out of order where JuLC reads by key ({@code ValuesLib.assetOf}, {@code _tokensOf}, {@code lovelaceOf}: a
 *       linear search, the first entry of a key wherever it is): the Aiken support library reads such values the same way
 *       (never the stdlib's sorted lookups, which stop at the first key above the one they look for), so both validators
 *       see the same quantities. Before, Aiken missed an own-policy mint, a second thread-token carrier and a pot token
 *       placed after a larger policy (and accepted), and missed lovelace placed after a policy (and refused).</li>
 * </ul>
 *
 * Every case asserts the same verdict and the same traces from both validators.
 */
class AikenLedgerValueParityTest {

    static final byte[] HIGH = AikenEvaluationOrderTest.fill(28, 0xFF);
    static final byte[] LOW = AikenEvaluationOrderTest.fill(28, 0x11);

    @BeforeAll
    static void build() throws Exception {
        AikenAssetsEvaluationTest.build();
        AikenDepositsEvaluationTest.build();
    }

    // ------------------------------------------------------------------ raw ledger values

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData.Pair token(byte[] name, long q) {
        return new PlutusData.Pair(b(name), PlutusData.integer(q));
    }

    static PlutusData.Pair policy(byte[] p, PlutusData.Pair... tokens) {
        return new PlutusData.Pair(b(p), PlutusData.map(tokens));
    }

    static PlutusData.Pair ada(long q) {
        return policy(new byte[0], token(new byte[0], q));
    }

    /** A value as data, its entries in the order given (canonical or not). */
    static PlutusData value(PlutusData.Pair... policies) {
        return PlutusData.map(policies);
    }

    static PlutusData.ConstrData constr(PlutusData d) {
        return (PlutusData.ConstrData) d;
    }

    static PlutusData with(PlutusData.ConstrData c, int field, PlutusData replacement) {
        var fields = new ArrayList<>(c.fields());
        fields.set(field, replacement);
        return new PlutusData.ConstrData(c.constructorTag(), fields);
    }

    /** The TxInfo of a V3 script context (field 0), its outputs (2) and mint (4). */
    static PlutusData.ConstrData txInfo(PlutusData ctx) {
        return constr(constr(ctx).fields().get(0));
    }

    static PlutusData withTxInfo(PlutusData ctx, PlutusData info) {
        return with(constr(ctx), 0, info);
    }

    /** {@code ctx} with output {@code index}'s value replaced by {@code v} (raw data, as given). */
    static PlutusData withOutputValue(PlutusData ctx, int index, PlutusData v) {
        var info = txInfo(ctx);
        var outputs = new ArrayList<>(((PlutusData.ListData) info.fields().get(2)).items());
        outputs.set(index, with(constr(outputs.get(index)), 1, v));
        return withTxInfo(ctx, with(info, 2, new PlutusData.ListData(outputs)));
    }

    static PlutusData outputValue(PlutusData ctx, int index) {
        var outputs = ((PlutusData.ListData) txInfo(ctx).fields().get(2)).items();
        return constr(outputs.get(index)).fields().get(1);
    }

    /** {@code ctx} with the mint replaced by {@code v} (raw data, as given). */
    static PlutusData withMint(PlutusData ctx, PlutusData v) {
        return withTxInfo(ctx, with(txInfo(ctx), 4, v));
    }

    static EvalResult dex(PlutusData ctx, boolean accepted) {
        return AikenAssetsEvaluationTest.same(ctx, accepted);
    }

    static EvalResult stall(PlutusData ctx, boolean accepted) {
        return AikenDepositsEvaluationTest.same(AikenDepositsEvaluationTest.julcStall, AikenDepositsEvaluationTest.aikenStall,
                AikenDepositsEvaluationTest.PARAMS, ctx, accepted);
    }

    // ------------------------------------------------------------------ Dex: the send's delivery check (valueContains)

    static final byte[] POLICY = AikenAssetsEvaluationTest.POLICY;
    static final byte[] ID = AikenAssetsEvaluationTest.ID;
    static final byte[] LP = AikenAssetsEvaluationTest.LP;
    static final byte[] TP = AikenAssetsEvaluationTest.TP;
    static final byte[] TN = AikenAssetsEvaluationTest.TN;
    static final byte[] USER = AikenAssetsEvaluationTest.USER;

    static PlutusData addLiquidity() {
        return AikenAssetsEvaluationTest.add(50, AikenAssetsEvaluationTest.token(TP, TN, 50), AikenAssetsEvaluationTest.registry(1),
                AikenAssetsEvaluationTest.byAction());
    }

    @Test
    void theSendsOutput_asTheLedgerWritesIt_isAccepted() {
        PlutusData ok = addLiquidity();
        // The fixture's send output is canonical: the same value rebuilt as raw data changes nothing.
        assertEquals(value(ada(2_000_000), policy(POLICY, token(LP, 2_000_000))), outputValue(ok, 1));
        dex(withOutputValue(ok, 1, value(ada(2_000_000), policy(POLICY, token(LP, 2_000_000)))), true);
    }

    @Test
    void theSendsOutput_holdingAnUnrelatedNegativeQuantity_isRefusedByBoth() {
        // F20 / F9: the send's asset is there in full; another asset (sorted after it) is -1. JuLC's valueContains refuses
        // a negative quantity in either operand; Aiken accepted (it looked up only the sent asset) and now refuses.
        dex(withOutputValue(addLiquidity(), 1, value(ada(2_000_000), policy(POLICY, token(LP, 2_000_000)), policy(TP, token(TN, -1)))),
                false);
        // A negative lovelace quantity as well.
        dex(withOutputValue(addLiquidity(), 1, value(ada(-1), policy(POLICY, token(LP, 2_000_000)))), false);
        // A negative quantity under the sent asset's own policy, beside it.
        dex(withOutputValue(addLiquidity(), 1, value(ada(2_000_000), policy(POLICY, token(LP, 2_000_000), token(TN, -1)))), false);
    }

    @Test
    void theSendsOutput_notCanonical_isRefusedByBoth() {
        // JuLC decodes the output's value with unValueData, which refuses any value out of the ledger's form; Aiken found
        // the sent asset before the misplaced entry (and accepted) and now decodes the value as unValueData does.
        dex(withOutputValue(addLiquidity(), 1, value(ada(2_000_000), policy(POLICY, token(LP, 2_000_000)), policy(LOW, token(TN, 1)))),
                false);
        // A repeated policy, a token name out of order, a zero quantity, an empty token map.
        dex(withOutputValue(addLiquidity(), 1, value(ada(2_000_000), policy(POLICY, token(LP, 2_000_000)), policy(POLICY, token(TN, 1)))),
                false);
        dex(withOutputValue(addLiquidity(), 1, value(ada(2_000_000), policy(POLICY, token(TN, 1), token(LP, 2_000_000)))), false);
        dex(withOutputValue(addLiquidity(), 1, value(ada(2_000_000), policy(POLICY, token(LP, 2_000_000)), policy(TP, token(TN, 0)))),
                false);
        dex(withOutputValue(addLiquidity(), 1, value(ada(2_000_000), policy(POLICY, token(LP, 2_000_000)), policy(TP))), false);
    }

    // ------------------------------------------------------------------ Dex: values JuLC reads by key

    static final long IN = AikenAssetsEvaluationTest.IN;

    /** The swap of AikenAssetsEvaluationTest (a payout, no mint, no registry), with outputs added by {@code more}. */
    static PlutusData swap(TxOut... more) {
        long balance = IN - AikenAssetsEvaluationTest.minAda;
        long out = (balance * 99_700) / (1000 * 1000 + 99_700);
        PlutusData call = PlutusData.constr(2, PlutusData.integer(100), PlutusData.integer(1),
                AikenAssetsEvaluationTest.ctx(USER, 0, balance), AikenAssetsEvaluationTest.assets(TP, TN, 100));
        PlutusData before = AikenAssetsEvaluationTest.pool(LP, 7);
        var sb = AikenAssetsEvaluationTest.spend(before, AikenAssetsEvaluationTest.token(TP, TN, 1000), call, USER)
                .output(AikenAssetsEvaluationTest.stateOut(before, AikenAssetsEvaluationTest.lovelace(IN - out)
                        .merge(AikenAssetsEvaluationTest.token(TP, TN, 1100))))
                .output(AikenAssetsEvaluationTest.payout(USER, out));
        for (TxOut o : more) sb.output(o);
        return sb.buildPlutusData();
    }

    static long swapOut() {
        long balance = IN - AikenAssetsEvaluationTest.minAda;
        return (balance * 99_700) / (1000 * 1000 + 99_700);
    }

    @Test
    void anOwnPolicyMint_placedAfterALargerPolicy_isRefusedByBoth() {
        // mintMatches reads the policy's mint by key (ValuesLib._tokensOf): JuLC sees LP minted under ByAction(own) by a
        // swap that declares no mint, and refuses. The stdlib's sorted lookup stopped at the larger policy, saw no own mint,
        // and accepted.
        PlutusData ctx = withMint(swapWithMintRedeemer(), value(policy(HIGH, token(TN, 1)), policy(POLICY, token(LP, 5))));
        EvalResult j = dex(ctx, false);
        assertEquals(true, j.traces().contains("settle: minted"), j.traces().toString());
        // In the ledger's order both refuse alike.
        dex(withMint(swapWithMintRedeemer(), value(policy(POLICY, token(LP, 5)), policy(HIGH, token(TN, 1)))), false);
    }

    static PlutusData swapWithMintRedeemer() {
        // The swap with a Mint(POLICY) redeemer ByAction(own) and a placeholder mint (replaced by each case).
        long balance = IN - AikenAssetsEvaluationTest.minAda;
        long out = swapOut();
        PlutusData call = PlutusData.constr(2, PlutusData.integer(100), PlutusData.integer(1),
                AikenAssetsEvaluationTest.ctx(USER, 0, balance), AikenAssetsEvaluationTest.assets(TP, TN, 100));
        PlutusData before = AikenAssetsEvaluationTest.pool(LP, 7);
        return AikenAssetsEvaluationTest.spend(before, AikenAssetsEvaluationTest.token(TP, TN, 1000), call, USER)
                .output(AikenAssetsEvaluationTest.stateOut(before, AikenAssetsEvaluationTest.lovelace(IN - out)
                        .merge(AikenAssetsEvaluationTest.token(TP, TN, 1100))))
                .output(AikenAssetsEvaluationTest.payout(USER, out))
                .mint(AikenAssetsEvaluationTest.token(POLICY, LP, 5))
                .redeemerEntry(new ScriptPurpose.Minting(new PolicyId(POLICY)), AikenAssetsEvaluationTest.byAction())
                .buildPlutusData();
    }

    static TxOut walletOut() {
        return new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(USER)), Optional.empty()),
                AikenAssetsEvaluationTest.lovelace(2_000_000), new OutputDatum.NoOutputDatum(), Optional.empty());
    }

    @Test
    void aSecondThreadTokenCarrier_placedAfterALargerPolicy_isRefusedByBoth() {
        // uniqueOutputWith reads each output's thread token by key (ValuesLib._assetOf): JuLC counts two carriers and
        // fails. The stdlib's sorted lookup missed the second one and accepted.
        dex(withOutputValue(swap(walletOut()), 2, value(ada(2_000_000), policy(HIGH, token(TN, 1)), policy(POLICY, token(ID, 1)))), false);
        // The same carrier in the ledger's order: both refuse.
        dex(withOutputValue(swap(walletOut()), 2, value(ada(2_000_000), policy(POLICY, token(ID, 1)), policy(HIGH, token(TN, 1)))), false);
        // An output out of order that carries no thread token changes nothing: both accept.
        dex(withOutputValue(swap(walletOut()), 2, value(ada(2_000_000), policy(HIGH, token(TN, 1)), policy(LOW, token(TN, 1)))), true);
    }

    @Test
    void aPayoutsLovelace_placedAfterAPolicy_isAcceptedByBoth() {
        // paidTo reads lovelace by key (Value.lovelaceOf): JuLC finds it and accepts. The stdlib's lovelace_of reads only
        // the first entry and refused (Aiken refusing more): both validators now read it alike.
        long out = swapOut();
        dex(withOutputValue(swap(), 1, value(policy(TP, token(TN, 1)), ada(out))), true);
        // Short by one lovelace: both refuse.
        EvalResult j = dex(withOutputValue(swap(), 1, value(policy(TP, token(TN, 1)), ada(out - 1))), false);
        assertEquals(true, j.traces().contains("settle: paid"), j.traces().toString());
    }

    // ------------------------------------------------------------------ Stall: the pot's receiving output (indexWith)

    @Test
    void aSecondPotTokenCarrier_placedAfterALargerPolicy_isRefusedByBoth() {
        // indexWith reads each output's token by key (ValuesLib.assetOf): JuLC counts the pot's output and a wallet output
        // holding the pot's token (count 3) and fails. The stdlib's sorted lookup missed the wallet's and accepted.
        PlutusData ok = AikenDepositsEvaluationTest.sale(AikenDepositsEvaluationTest.registry(AikenDepositsEvaluationTest.MEMO), true);
        stall(ok, true);
        PlutusData extra = withExtraOutput(ok);
        stall(extra, true);
        byte[] pot = AikenDepositsEvaluationTest.POT, potId = AikenDepositsEvaluationTest.POT_ID;
        stall(withOutputValue(extra, 2, value(ada(2_000_000), policy(HIGH, token(TN, 1)), policy(pot, token(potId, 1)))), false);
        stall(withOutputValue(extra, 2, value(ada(2_000_000), policy(pot, token(potId, 1)), policy(HIGH, token(TN, 1)))), false);
    }

    /** {@code ctx} with a wallet output appended (lovelace only). */
    static PlutusData withExtraOutput(PlutusData ctx) {
        var info = txInfo(ctx);
        var outputs = new ArrayList<>(((PlutusData.ListData) info.fields().get(2)).items());
        PlutusData address = PlutusData.constr(0, PlutusData.constr(0, b(USER)), PlutusData.constr(1));
        outputs.add(PlutusData.constr(0, address, value(ada(2_000_000)), PlutusData.constr(0), PlutusData.constr(1)));
        return withTxInfo(ctx, with(info, 2, new PlutusData.ListData(outputs)));
    }
}
