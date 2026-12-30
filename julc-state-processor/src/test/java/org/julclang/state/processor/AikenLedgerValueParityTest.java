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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        AikenReadsEvaluationTest.build();
        AikenEvaluationOrderTest.build();
        AikenPlainPathEvaluationTest.build();
        AikenDslReviewEvaluationTest.build();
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

    // ================================================================== #238 r5: every element JuLC reads, Aiken reads

    // A JuLC loop over a transaction list reads every element (findOwnInput, seedConsumed, signedBy, the deposit's spent
    // input, payoutsTagged's paysKey/taggedWith); Aiken's twins read every element too, so a malformed element after the
    // one that decides makes both refuse. The TxInfo fields: 0 inputs, 1 reference inputs, 2 outputs, 4 mint, 8 signatories.

    static List<PlutusData> items(PlutusData ctx, int field) {
        return ((PlutusData.ListData) txInfo(ctx).fields().get(field)).items();
    }

    static PlutusData withItems(PlutusData ctx, int field, List<PlutusData> items) {
        return withTxInfo(ctx, with(txInfo(ctx), field, new PlutusData.ListData(items)));
    }

    /** {@code ctx} with {@code element} inserted into TxInfo list {@code field} at {@code index} (-1: last). */
    static PlutusData inserted(PlutusData ctx, int field, int index, PlutusData element) {
        var xs = new ArrayList<>(items(ctx, field));
        xs.add(index < 0 ? xs.size() : index, element);
        return withItems(ctx, field, xs);
    }

    static PlutusData outRef(int fill, long index) {
        return PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(32, fill)), PlutusData.integer(index));
    }

    static PlutusData walletAddress(PlutusData credential) {
        return PlutusData.constr(0, credential, PlutusData.constr(1));
    }

    static PlutusData txOut(PlutusData address, PlutusData value, PlutusData datum) {
        return PlutusData.constr(0, address, value, datum, PlutusData.constr(1));
    }

    /** An input at a wallet holding {@code value} (raw data). */
    static PlutusData walletInput(PlutusData value) {
        return PlutusData.constr(0, outRef(0x6E, 3), txOut(walletAddress(PlutusData.constr(0, b(USER))), value, PlutusData.constr(0)));
    }

    static final PlutusData JUNK = PlutusData.integer(0);

    static EvalResult reads(PlutusData ctx, boolean accepted) {
        return AikenReadsEvaluationTest.same(ctx, accepted);
    }

    // ------------------------------------------------------------------ V8 / C14: the deposit's spent input (Stall)

    @Test
    void aMalformedInputBesideThePots_isRefusedByBoth() {
        PlutusData ok = AikenDepositsEvaluationTest.sale(AikenDepositsEvaluationTest.registry(AikenDepositsEvaluationTest.MEMO), true);
        byte[] pot = AikenDepositsEvaluationTest.POT, potId = AikenDepositsEvaluationTest.POT_ID;
        // JuLC's madeAll reads every input's value (ValuesLib.assetOf): a quantity that is bytes, a token map that is an
        // integer, a value that is an integer. Aiken stopped at the pot's input and accepted when the malformed one came after.
        PlutusData bytesQuantity = value(new PlutusData.Pair(b(pot), PlutusData.map(new PlutusData.Pair(b(potId), b(new byte[0])))));
        PlutusData intTokens = value(new PlutusData.Pair(b(pot), PlutusData.integer(5)));
        for (PlutusData v : List.of(bytesQuantity, intTokens, JUNK)) {
            stall(inserted(ok, 0, -1, walletInput(v)), false);
            stall(inserted(ok, 0, 0, walletInput(v)), false);
        }
        // Control: the pot's input with its value out of order (the pot token after a larger policy) is read by key.
        List<PlutusData> ins = new ArrayList<>(items(ok, 0));
        var potIn = constr(ins.get(1));
        ins.set(1, with(potIn, 1, with(constr(potIn.fields().get(1)), 1,
                value(ada(AikenDepositsEvaluationTest.IN), policy(HIGH, token(TN, 1)), policy(pot, token(potId, 1))))));
        stall(withItems(ok, 0, ins), true);
    }

    // ------------------------------------------------------------------ the own input (every spend arm's preamble)

    @Test
    void theOwnInput_isFoundAsFindOwnInputFindsIt() {
        PlutusData ok = swap();
        dex(ok, true);
        // findOwnInput reads every input's reference: a malformed input after the own one or before it is refused.
        dex(inserted(ok, 0, -1, JUNK), false);
        dex(inserted(ok, 0, 0, JUNK), false);
        // A repeated reference (no ledger makes one): JuLC keeps the last match, and so does Aiken.
        PlutusData own = items(ok, 0).get(0);
        var ownIn = constr(own);
        PlutusData copy = with(ownIn, 1, with(constr(ownIn.fields().get(1)), 1,
                value(ada(IN + 1), policy(POLICY, token(ID, 1)), policy(TP, token(TN, 1000)))));
        dex(withItems(ok, 0, List.of(copy, own)), true);     // the real one last: accepted
        dex(withItems(ok, 0, List.of(own, copy)), false);    // the copy last: its value is not the one continued
    }

    // ------------------------------------------------------------------ the seed (create)

    @Test
    void aMalformedInputBesideTheSeed_isRefusedByBoth() {
        PlutusData ok = AikenAssetsEvaluationTest.create(org.julclang.ledger.Value.lovelace(java.math.BigInteger.ZERO));
        dex(ok, true);
        dex(inserted(ok, 0, -1, JUNK), false);
        dex(inserted(ok, 0, 0, JUNK), false);
    }

    // ------------------------------------------------------------------ signatories (signedBy)

    @Test
    void aMalformedSignatoryBesideTheCaller_isRefusedByBoth() {
        PlutusData ok = swap();
        dex(inserted(ok, 8, -1, PlutusData.integer(5)), false);
        dex(inserted(ok, 8, 0, PlutusData.integer(5)), false);
        // A well-formed other signatory changes nothing.
        dex(inserted(ok, 8, -1, b(AikenEvaluationOrderTest.fill(28, 0x33))), true);
    }

    // ------------------------------------------------------------------ payouts (paysKey, taggedWith on every output)

    @Test
    void anOutputPayoutsCannotRead_isRefusedByBoth() {
        PlutusData ok = swap();
        PlutusData lovelace = value(ada(2_000_000));
        // A key credential whose hash is not bytes, a credential of constructor 7: JuLC's paysKey fails on either.
        dex(inserted(ok, 2, -1, txOut(walletAddress(PlutusData.constr(0, PlutusData.integer(5))), lovelace, PlutusData.constr(0))), false);
        dex(inserted(ok, 2, -1, txOut(walletAddress(PlutusData.constr(7, b(USER))), lovelace, PlutusData.constr(0))), false);
        // A script credential whose hash is not bytes: JuLC's switch decodes the hash of the case it binds, and fails.
        dex(inserted(ok, 2, -1, txOut(walletAddress(PlutusData.constr(1, PlutusData.integer(5))), lovelace, PlutusData.constr(0))), false);
        // An output to the payee whose datum is constructor 7, a datum hash that is not bytes, a datum hash with no field:
        // JuLC's taggedWith fails on each.
        PlutusData payee = walletAddress(PlutusData.constr(0, b(USER)));
        dex(inserted(ok, 2, -1, txOut(payee, lovelace, PlutusData.constr(7))), false);
        dex(inserted(ok, 2, -1, txOut(payee, lovelace, PlutusData.constr(1, PlutusData.integer(5)))), false);
        dex(inserted(ok, 2, -1, txOut(payee, lovelace, PlutusData.constr(1))), false);
        // Controls: a script credential, another payee, the payee with no datum or with a datum hash.
        dex(inserted(ok, 2, -1, txOut(walletAddress(PlutusData.constr(1, b(HIGH))), lovelace, PlutusData.constr(0))), true);
        dex(inserted(ok, 2, -1, txOut(walletAddress(PlutusData.constr(0, b(HIGH))), lovelace, PlutusData.constr(0))), true);
        dex(inserted(ok, 2, -1, txOut(payee, lovelace, PlutusData.constr(0))), true);
        dex(inserted(ok, 2, -1, txOut(payee, lovelace, PlutusData.constr(1, b(AikenEvaluationOrderTest.fill(32, 0x44))))), true);
    }

    // ------------------------------------------------------------------ reads (foreignState's condition)

    @Test
    void aReferenceInputBeforeTheReadsThatJulcCannotRead_isRefusedByBoth() {
        PlutusData ok = AikenReadsEvaluationTest.peek(AikenReadsEvaluationTest.at(AikenReadsEvaluationTest.FEED,
                AikenReadsEvaluationTest.FEED, AikenReadsEvaluationTest.FEED_ID, AikenReadsEvaluationTest.feedState(42)), 42);
        reads(ok, true);
        PlutusData lovelace = value(ada(2_000_000));
        PlutusData scriptOfInt = PlutusData.constr(0, outRef(0x6F, 0),
                txOut(walletAddress(PlutusData.constr(1, PlutusData.integer(5))), lovelace, PlutusData.constr(0)));
        PlutusData tag7 = PlutusData.constr(0, outRef(0x6F, 0),
                txOut(walletAddress(PlutusData.constr(7, b(HIGH))), lovelace, PlutusData.constr(0)));
        // Before the read instance: JuLC's isScriptAddress / credentialHash fail on it.
        reads(inserted(ok, 1, 0, scriptOfInt), false);
        reads(inserted(ok, 1, 0, tag7), false);
        // After it: JuLC's `!found` skips it, as Aiken's find does.
        reads(inserted(ok, 1, -1, scriptOfInt), true);
        reads(inserted(ok, 1, -1, tag7), true);
        // A key credential whose hash is not bytes, before it: JuLC's isScriptAddress switch decodes the hash of the case
        // it binds, and fails. A key credential with a bytes hash before it is skipped by both.
        PlutusData keyOfInt = PlutusData.constr(0, outRef(0x6F, 0),
                txOut(walletAddress(PlutusData.constr(0, PlutusData.integer(5))), lovelace, PlutusData.constr(0)));
        reads(inserted(ok, 1, 0, keyOfInt), false);
        PlutusData key = PlutusData.constr(0, outRef(0x6F, 0),
                txOut(walletAddress(PlutusData.constr(0, b(USER))), lovelace, PlutusData.constr(0)));
        reads(inserted(ok, 1, 0, key), true);
    }

    // ================================================================== V10 / C15: the first-match rule of the by-key reads

    @Test
    void aWalletOutput_readsTheFirstEntryOfAKey() {
        // uniqueOutputWith (ValuesLib._assetOf): the first POLICY entry, then the first ID entry.
        PlutusData ok = swap(walletOut());
        dex(withOutputValue(ok, 2, value(ada(2_000_000), policy(POLICY), policy(POLICY, token(ID, 1)))), true);
        dex(withOutputValue(ok, 2, value(ada(2_000_000), policy(POLICY, token(ID, 1)), policy(POLICY))), false);
        dex(withOutputValue(ok, 2, value(ada(2_000_000), policy(POLICY, token(ID, 0), token(ID, 1)))), true);
        dex(withOutputValue(ok, 2, value(ada(2_000_000), policy(POLICY, token(ID, 1), token(ID, 0)))), false);
        dex(withOutputValue(ok, 2, value(ada(2_000_000), policy(POLICY, token(ID, 0)))), true);
        dex(withOutputValue(ok, 2, value(ada(2_000_000), policy(POLICY, token(ID, -1)))), true);
    }

    @Test
    void aPayout_readsTheFirstLovelaceEntry() {
        // payoutsTagged (Value.lovelaceOf): the first empty policy, then its first empty name.
        long out = swapOut();
        PlutusData ok = swap();
        dex(withOutputValue(ok, 1, value(ada(out - 1), ada(1))), false);
        dex(withOutputValue(ok, 1, value(ada(out), ada(-5))), true);
        PlutusData.Pair zeroThenOut = policy(new byte[0], token(new byte[0], 0), token(new byte[0], out));
        PlutusData.Pair outThenZero = policy(new byte[0], token(new byte[0], out), token(new byte[0], 0));
        dex(withOutputValue(ok, 1, value(zeroThenOut)), false);
        dex(withOutputValue(ok, 1, value(outThenZero)), true);
        dex(withOutputValue(ok, 1, value(policy(new byte[0]), ada(out))), false);
        dex(withOutputValue(ok, 1, value(ada(out), policy(new byte[0]))), true);
    }

    @Test
    void theMint_readsTheFirstEntryOfThePolicy() {
        // mintMatches (ValuesLib._tokensOf) under ByAction(own), on a swap that declares no mint.
        dex(withMint(swapWithMintRedeemer(), value(policy(POLICY), policy(POLICY, token(LP, 5)))), true);
        dex(withMint(swapWithMintRedeemer(), value(policy(POLICY, token(LP, 5)), policy(POLICY))), false);
        dex(withMint(swapWithMintRedeemer(), value(policy(POLICY, token(LP, 0)))), false);
    }

    // ------------------------------------------------------------------ the burn arm reads every quantity (#238 r5)

    /** A burn (BurnInstance) under {@code policy} with the mint replaced by {@code mint} (raw data). */
    static PlutusData burn(byte[] policy, PlutusData mint) {
        return withMint(ScriptContextTestBuilder.minting(new PolicyId(policy)).redeemer(PlutusData.constr(1)).buildPlutusData(), mint);
    }

    static final PlutusData.Pair BAD_Q = new PlutusData.Pair(b(TN), b(TN));

    @Test
    void aBurnWithAMalformedQuantity_isRefusedAlikeWherever() {
        // onlyBurns (ValidatorGenerator) reads every pair's quantity: a malformed one after the first entry that is not a
        // burn of a reserved name still fails JuLC, in UnIData. The burn arm traces nothing on either side, so the traces
        // match either way; what a `list.all` changed was where Aiken stopped (an early False, then the error term). The
        // strict fold reads on and fails in the same builtin as JuLC (I8), which `onTheQuantity` pins.
        onTheQuantity(dex(burn(POLICY, value(policy(POLICY, token(LP, -1), BAD_Q))), false), aikenDex(burn(POLICY,
                value(policy(POLICY, token(LP, -1), BAD_Q)))));                                       // a non-reserved burn first
        onTheQuantity(dex(burn(POLICY, value(policy(POLICY, token(ID, 1), BAD_Q))), false), aikenDex(burn(POLICY,
                value(policy(POLICY, token(ID, 1), BAD_Q)))));                                        // a reserved mint first
        onTheQuantity(dex(burn(POLICY, value(policy(POLICY, BAD_Q, token(LP, -1)))), false), aikenDex(burn(POLICY,
                value(policy(POLICY, BAD_Q, token(LP, -1))))));                                       // the malformed one first
        onTheQuantity(dex(burn(POLICY, value(policy(POLICY, token(ID, -1), BAD_Q))), false), aikenDex(burn(POLICY,
                value(policy(POLICY, token(ID, -1), BAD_Q)))));                                       // after a good burn
        dex(burn(POLICY, value(policy(POLICY, token(ID, -1)))), true);                                // the control
        // The non-asset twin (instance.only_burns, the feed): the same shapes, every quantity read.
        byte[] feed = AikenEvaluationOrderTest.POLICY;
        byte[] id = AikenEvaluationOrderTest.seededId();
        feed(burn(feed, value(policy(feed, token(id, 1), BAD_Q))), false);
        feed(burn(feed, value(policy(feed, BAD_Q, token(id, 1)))), false);
        feed(burn(feed, value(policy(feed, token(id, -1), BAD_Q))), false);
        feed(burn(feed, value(policy(feed, token(id, -1)))), true);
    }

    static EvalResult aikenDex(PlutusData ctx) {
        return org.julclang.testkit.ValidatorTest.evaluate(AikenAssetsEvaluationTest.aiken, ctx);
    }

    /** Both validators failed in the quantity's UnIData, not at an earlier answer. */
    static void onTheQuantity(EvalResult julc, EvalResult aiken) {
        for (EvalResult r : List.of(julc, aiken)) {
            assertEquals(true, r instanceof EvalResult.Failure f && f.error().startsWith("UnIData"), r.toString());
        }
    }

    static EvalResult feed(PlutusData ctx, boolean accepted) {
        EvalResult j = AikenEvaluationOrderTest.eval(AikenEvaluationOrderTest.julc, ctx);
        EvalResult a = AikenEvaluationOrderTest.eval(AikenEvaluationOrderTest.aiken, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        if (!accepted) onTheQuantity(j, a);
        return j;
    }

    // ------------------------------------------------------------------ r6: foreign reads, quorum keys, the mint's entry

    @Test
    void aReferenceInputAfterTheReadThatJulcCannotResolve_isRefusedByBoth() {
        // C16 / V11: JuLC's foreignState loop reads `ref.resolved()` of every reference input before its `!found &&`
        // (VG:1211), so a reference input without a readable field 1 fails it, after the match as well as before.
        PlutusData ok = AikenReadsEvaluationTest.peek(AikenReadsEvaluationTest.at(AikenReadsEvaluationTest.FEED,
                AikenReadsEvaluationTest.FEED, AikenReadsEvaluationTest.FEED_ID, AikenReadsEvaluationTest.feedState(42)), 42);
        for (PlutusData junk : List.of(JUNK, PlutusData.constr(0), PlutusData.constr(0, outRef(0x6F, 0)))) {
            reads(inserted(ok, 1, -1, junk), false);
            reads(inserted(ok, 1, 0, junk), false);
        }
        // Controls: a resolved output that is present but unreadable, after the match, is passed over by both (only the
        // field is read there, as JuLC reads it; the condition runs only until the match).
        reads(inserted(ok, 1, -1, PlutusData.constr(0, outRef(0x6F, 0), JUNK)), true);
        reads(inserted(ok, 1, -1, PlutusData.constr(0, outRef(0x6F, 0), txOut(JUNK, value(ada(1)), PlutusData.constr(0)))), true);
    }

    @Test
    void aMalformedQuorumKeyBesideTheSigner_isRefusedByBoth() {
        // C17: quorumOf compares every key with every signatory (VG:1428–1432, ByteStringLib.equals): a key that is not
        // bytes fails it, after the matching key as well as before. The params quorum is checked at creation only.
        byte[] k1 = AikenPlainPathEvaluationTest.K1, k2 = AikenPlainPathEvaluationTest.K2, k3 = AikenPlainPathEvaluationTest.K3;
        PlutusData s = AikenPlainPathEvaluationTest.state(AikenPlainPathEvaluationTest.keys(k1, k2), 2, 0);
        PlutusData next = AikenPlainPathEvaluationTest.state(AikenPlainPathEvaluationTest.keys(k1, k2), 2, 1_000_000);
        PlutusData ctx = AikenPlainPathEvaluationTest.spend(s, AikenPlainPathEvaluationTest.spendCall(k3, 1_000_000,
                        AikenPlainPathEvaluationTest.spentEvents(k3, 1_000_000)), k1)
                .output(AikenPlainPathEvaluationTest.stateOut(next, AikenPlainPathEvaluationTest.IN - 1_000_000))
                .output(AikenPlainPathEvaluationTest.payout(k3, 1_000_000)).buildPlutusData();
        PlutusData base = AikenPlainPathEvaluationTest.PARAMS;
        board(base, ctx, true);
        board(with(constr(base), 0, PlutusData.list(b(k1), JUNK)), ctx, false);   // after the match
        board(with(constr(base), 0, PlutusData.list(JUNK, b(k1))), ctx, false);   // before it
        board(with(constr(base), 0, PlutusData.list(b(k1), b(k3))), ctx, true);   // control: bytes keys
    }

    static EvalResult board(PlutusData params, PlutusData ctx, boolean accepted) {
        return AikenPlainPathEvaluationTest.same(params, ctx, accepted);
    }

    /** {@code ctx} with the Minting(_) redeemer replaced by {@code rd} (TxInfo field 9). */
    static PlutusData withMintRedeemer(PlutusData ctx, PlutusData rd) {
        var info = txInfo(ctx);
        var es = new ArrayList<PlutusData.Pair>();
        for (var e : ((PlutusData.MapData) info.fields().get(9)).entries()) {
            boolean mint = e.key() instanceof PlutusData.ConstrData c && c.constructorTag().signum() == 0;
            es.add(mint ? new PlutusData.Pair(e.key(), rd) : e);
        }
        return withTxInfo(ctx, with(info, 9, PlutusData.map(es.toArray(new PlutusData.Pair[0]))));
    }

    @Test
    void aMintEntryThatIsNotAMap_isRefusedByBoth() {
        // V13: mintMatches decodes the policy's entry (`!nullList(unMapData(minted))`, VG:2121) whatever the redeemer.
        // `un_map_data(m) != []` compiled to a comparison of data, and the optimiser dropped the decode, so Aiken accepted.
        PlutusData base = swapWithMintRedeemer();
        PlutusData otherRef = PlutusData.constr(2, outRef(0x6E, 1));
        for (PlutusData x : List.of(PlutusData.integer(5), b(TN), PlutusData.list(), PlutusData.list(PlutusData.integer(1)),
                PlutusData.constr(0))) {
            PlutusData mint = value(new PlutusData.Pair(b(POLICY), x));
            // ByAction(own): both refuse, no trace (before: Aiken traced `settle: minted`).
            EvalResult j = dex(withMint(base, mint), false);
            assertEquals(List.of(), j.traces());
            for (PlutusData rd : List.of(otherRef, PlutusData.constr(1), PlutusData.integer(0))) {
                dex(withMintRedeemer(withMint(base, mint), rd), false);
            }
            dex(withMint(swap(), mint), false);   // no Mint redeemer at all
        }
        // Controls: a map entry, empty or not, and another policy's entry that is not a map.
        for (PlutusData.Pair p : List.of(policy(POLICY), policy(POLICY, token(LP, 5)), new PlutusData.Pair(b(HIGH), PlutusData.integer(5)))) {
            for (PlutusData rd : List.of(otherRef, PlutusData.constr(1), PlutusData.integer(0))) {
                PlutusData c = withMintRedeemer(withMint(base, value(p)), rd);
                dex(c, org.julclang.testkit.ValidatorTest.evaluate(AikenAssetsEvaluationTest.julc, c).isSuccess());
            }
        }
    }

    // ================================================================== refused by Aiken alone (documented, safe for I2)

    /** JuLC accepts, Aiken refuses: the direction ADR-0026 I2 allows, each listed in the PR body. */
    static void refusedByAikenAlone(org.julclang.core.Program julc, org.julclang.core.Program aiken, PlutusData params, PlutusData ctx) {
        EvalResult j = params == null ? org.julclang.testkit.ValidatorTest.evaluate(julc, ctx) : org.julclang.testkit.ValidatorTest.evaluate(julc, params, ctx);
        EvalResult a = params == null ? org.julclang.testkit.ValidatorTest.evaluate(aiken, ctx) : org.julclang.testkit.ValidatorTest.evaluate(aiken, params, ctx);
        assertEquals(true, j.isSuccess(), "JuLC: " + j);
        assertEquals(false, a.isSuccess(), "Aiken: " + a);
    }

    @Test
    void aForeignStateWithAMalformedUnreadField_isRefusedByAikenAlone() {
        // C18: the typed decode of a read state checks every field; JuLC reads only the fields the transition uses (the
        // price here, not the publisher). Kept under the trusted-writer assumption: a state is written only by a JOUST
        // validator holding the instance token, and that validator writes well-typed states.
        PlutusData ok = AikenReadsEvaluationTest.peek(AikenReadsEvaluationTest.at(AikenReadsEvaluationTest.FEED,
                AikenReadsEvaluationTest.FEED, AikenReadsEvaluationTest.FEED_ID, AikenReadsEvaluationTest.feedState(42)), 42);
        PlutusData real = items(ok, 1).get(0);
        PlutusData realOut = constr(real).fields().get(1);
        PlutusData bad = PlutusData.constr(2, PlutusData.constr(0, PlutusData.integer(1), PlutusData.integer(42)));
        refusedByAikenAlone(AikenReadsEvaluationTest.julc, AikenReadsEvaluationTest.aiken, AikenReadsEvaluationTest.PARAMS,
                withItems(ok, 1, List.of(with(constr(real), 1, with(constr(realOut), 2, bad)))));
    }

    // ================================================================== V12: by_action reads an address as isStateAddress does

    /** The ByAction mint of a minting method (AikenAssetsEvaluationTest.mintFor), accepted by both. */
    static PlutusData byActionMint() {
        return AikenAssetsEvaluationTest.mintFor(PlutusData.constr(0, PlutusData.integer(1),
                AikenAssetsEvaluationTest.ctx(USER, 1, 1), AikenAssetsEvaluationTest.assets(TP, TN, 1)));
    }

    /** {@code ctx}'s first input (the state input ByAction names) with its address replaced by {@code address}. */
    static PlutusData stateInputAt(PlutusData ctx, PlutusData address) {
        PlutusData own = items(ctx, 0).get(0);
        return PlutusData.constr(0, constr(own).fields().get(0), with(constr(constr(own).fields().get(1)), 0, address));
    }

    @Test
    void byAction_anInputRepeatingTheReference_whoseAddressJulcCannotRead_isRefusedByBoth() {
        // Fable's V12 rows: a second input before the state input repeats its out-ref, at an address JuLC's isStateAddress
        // cannot read (isScriptAddress's switch, credentialHash, stakingCredential().isEmpty() fail). In by_action a False
        // moves on to the next input, so Aiken's whole-address comparison passed it over and accepted; is_state_address
        // now reads it as JuLC does (m1a 6b2fd4e0: the credential dispatched and its hash decoded, the stake credential's
        // constructor read when the credential is this script's), and fails alike.
        PlutusData ok = byActionMint();
        dex(ok, true);
        PlutusData none = PlutusData.constr(1);
        var shapes = new LinkedHashMap<String, PlutusData>();
        shapes.put("a key credential whose hash is I 5", PlutusData.constr(0, PlutusData.constr(0, PlutusData.integer(5)), none));
        shapes.put("a script credential whose hash is I 5", PlutusData.constr(0, PlutusData.constr(1, PlutusData.integer(5)), none));
        shapes.put("a credential of constructor 7", PlutusData.constr(0, PlutusData.constr(7, b(POLICY)), none));
        shapes.put("a credential I 5", PlutusData.constr(0, PlutusData.integer(5), none));
        shapes.put("an address I 0", PlutusData.integer(0));
        shapes.put("the own script with a stake credential I 0", PlutusData.constr(0, PlutusData.constr(1, b(POLICY)), PlutusData.integer(0)));
        for (var e : shapes.entrySet()) {
            PlutusData dup = stateInputAt(ok, e.getValue());
            var before = new ArrayList<PlutusData>();
            before.add(dup);
            before.addAll(items(ok, 0));
            EvalResult j = dex(withItems(ok, 0, before), false);
            assertTrue(j.traces().isEmpty(), e.getKey() + ": JuLC fails untraced, " + j.traces());
            // After the state input it is never read (`!found` first), by either.
            var after = new ArrayList<>(items(ok, 0));
            after.add(dup);
            dex(withItems(ok, 0, after), true);
        }
        // Controls: a well-formed wallet or other-script address repeating the reference, before: passed over by both.
        for (PlutusData address : List.of(walletAddress(PlutusData.constr(0, b(USER))), walletAddress(PlutusData.constr(1, b(TP))))) {
            var before = new ArrayList<PlutusData>();
            before.add(stateInputAt(ok, address));
            before.addAll(items(ok, 0));
            dex(withItems(ok, 0, before), true);
        }
    }

    @Test
    void byAction_aStateAddressWithAnotherTagOrExtraFields_isAcceptedByBoth() {
        // Formerly refused by Aiken alone (V12's other direction, withdrawn in ADR r5): JuLC's isStateAddress reads the
        // address's fields by position, never its tag or a trailing field, and the optional's tag only; so does
        // is_state_address now. The M2 rule-8 gate's vectors: the address's constructor 1 or 7 with this script's
        // credential and None; a third address field; None with a field; a credential with a second field.
        PlutusData ok = byActionMint();
        PlutusData script = PlutusData.constr(1, b(POLICY)), none = PlutusData.constr(1);
        for (PlutusData address : List.of(PlutusData.constr(1, script, none), PlutusData.constr(7, script, none),
                PlutusData.constr(0, script, none, PlutusData.integer(0)), PlutusData.constr(0, script, PlutusData.constr(1, PlutusData.integer(0))),
                PlutusData.constr(0, PlutusData.constr(1, b(POLICY), PlutusData.integer(9)), none))) {
            var ins = new ArrayList<>(items(ok, 0));
            ins.set(0, stateInputAt(ok, address));
            dex(withItems(ok, 0, ins), true);
        }
    }

    @Test
    void create_aCarrierAddressWithAnotherTagOrExtraFields_isAcceptedByBoth() {
        // The create's stateAddress check on output 0 (every contract's CreateInstance), the M2 rule-8 gate's vectors: the
        // address's constructor 1 or 7, a trailing address field, None with a field, a credential with a second field. JuLC
        // reads by position and accepts; so does Aiken (before m1a 6b2fd4e0's merge it compared the whole address and refused).
        PlutusData ok = AikenAssetsEvaluationTest.create(org.julclang.ledger.Value.lovelace(java.math.BigInteger.ZERO));
        dex(ok, true);
        PlutusData script = PlutusData.constr(1, b(POLICY)), none = PlutusData.constr(1);
        for (PlutusData address : List.of(PlutusData.constr(1, script, none), PlutusData.constr(7, script, none),
                PlutusData.constr(0, script, none, PlutusData.integer(0)), PlutusData.constr(0, script, PlutusData.constr(1, PlutusData.integer(0))),
                PlutusData.constr(0, PlutusData.constr(1, b(POLICY), PlutusData.integer(9)), none))) {
            dex(withOutputAddress(ok, 0, address), true);
        }
        // Another script's credential, or a stake credential, at output 0: refused by both, by the same check.
        AikenAssetsEvaluationTest.refused(withOutputAddress(ok, 0, PlutusData.constr(0, PlutusData.constr(1, b(TP)), none)), null);
        AikenAssetsEvaluationTest.refused(withOutputAddress(ok, 0, PlutusData.constr(0, script, PlutusData.constr(0,
                PlutusData.constr(0, PlutusData.constr(0, b(USER)))))), null);
    }

    // ================================================================== C20: the create's shape, read before the initializer

    /** {@code ctx} with output {@code index}'s reference script replaced by {@code script} (raw data). */
    static PlutusData withOutputRefScript(PlutusData ctx, int index, PlutusData script) {
        var outputs = new ArrayList<>(items(ctx, 2));
        outputs.set(index, with(constr(outputs.get(index)), 3, script));
        return withItems(ctx, 2, outputs);
    }

    static void sameEvaluationOrder(PlutusData ctx, boolean accepted, String trace) {
        EvalResult j = AikenEvaluationOrderTest.eval(AikenEvaluationOrderTest.julc, ctx), a = AikenEvaluationOrderTest.eval(AikenEvaluationOrderTest.aiken, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
        else assertEquals(List.of(), j.traces(), "JuLC fails untraced");
    }

    @Test
    void create_aShapeThatCannotBeRead_failsBeforeTheInitializer() throws Exception {
        // Codex C20 (plain create, Feed): JuLC computes shapeOk = isStateAddress(out) && out.referenceScript().isEmpty() as
        // a local before it calls the initializer. A carrier whose credential has constructor 7, or a reference script
        // that is not a constructor, fails there, untraced; Aiken checked the shape lazily, after the initializer, whose
        // require (a price of 0) traced first.
        PlutusData zero = AikenEvaluationOrderTest.create(0, true,
                new OutputDatum.OutputDatumInline(AikenEvaluationOrderTest.state(java.math.BigInteger.ZERO)));
        sameEvaluationOrder(zero, false, "price must be positive");
        PlutusData feed = PlutusData.bytes(AikenEvaluationOrderTest.POLICY);
        PlutusData none = PlutusData.constr(1);
        sameEvaluationOrder(withOutputAddress(zero, 0, PlutusData.constr(0, PlutusData.constr(7, feed), none)), false, null);
        sameEvaluationOrder(withOutputRefScript(zero, 0, PlutusData.integer(0)), false, null);
        // Control (JuLC's short circuit inside shapeOk): another script's address, well formed, with a reference script
        // that cannot be read: the script is never read, and the initializer's require traces on both.
        PlutusData other = PlutusData.constr(0, PlutusData.constr(1, PlutusData.bytes(AikenEvaluationOrderTest.fill(28, 0x99))), none);
        sameEvaluationOrder(withOutputRefScript(withOutputAddress(zero, 0, other), 0, PlutusData.integer(0)), false, "price must be positive");
        // The asset-aware create (Dex): the same shapes, refused alike and untraced.
        PlutusData dex = AikenAssetsEvaluationTest.create(org.julclang.ledger.Value.lovelace(java.math.BigInteger.ZERO));
        PlutusData policy = PlutusData.bytes(POLICY);
        EvalResult j = dex(withOutputAddress(dex, 0, PlutusData.constr(0, PlutusData.constr(7, policy), none)), false);
        assertEquals(List.of(), j.traces());
        j = dex(withOutputRefScript(dex, 0, PlutusData.integer(0)), false);
        assertEquals(List.of(), j.traces());
        dex(withOutputRefScript(dex, 0, PlutusData.constr(1, PlutusData.integer(9))), true);
    }

    // ================================================================== C21: a send's freshness reads every input

    static EvalResult effects(PlutusData ctx, boolean accepted) {
        return AikenDslReviewEvaluationTest.same("Effects", null, ctx, accepted);
    }

    @Test
    void sendFreshness_visitsEveryInput_andReadsTheDatumAsIsTagDoes() {
        // Codex C21, case 1: JuLC's sendMatches loop visits every input; after the spent script's input (which already
        // makes the send stale) an input with no resolved output fails JuLC, untraced. Aiken's list.all stopped there and
        // traced `settle: sent`.
        PlutusData stale = AikenDslReviewEvaluationTest.payTo(AikenDslReviewEvaluationTest.ELSEWHERE, true);
        AikenDslReviewEvaluationTest.refused("Effects", null, stale, "settle: sent");
        PlutusData bare = PlutusData.constr(0, outRef(0x5C, 7));
        EvalResult j = effects(inserted(stale, 0, -1, bare), false);
        assertEquals(List.of(), j.traces(), "JuLC fails untraced");
        // Case 2: the claimed output's datum of another constructor, or a datum hash that is not bytes: JuLC's isTag switch
        // fails on it (the hash decoded though the arm answers False), whatever the shape says.
        PlutusData fresh = AikenDslReviewEvaluationTest.payTo(AikenDslReviewEvaluationTest.wallet(AikenDslReviewEvaluationTest.PA), false);
        effects(fresh, true);
        for (PlutusData datum : List.of(PlutusData.constr(7), PlutusData.constr(1, PlutusData.integer(5)))) {
            var outputs = new ArrayList<>(items(fresh, 2));
            outputs.set(1, with(constr(outputs.get(1)), 2, datum));
            j = effects(withItems(fresh, 2, outputs), false);
            assertEquals(List.of(), j.traces(), "JuLC fails untraced on " + datum);
        }
        // Controls: a datum hash of bytes, or an inline datum, is read and answers no tag: the shape refuses (traced alike).
        for (PlutusData datum : List.of(PlutusData.constr(1, PlutusData.bytes(new byte[32])), PlutusData.constr(2, PlutusData.integer(1)))) {
            var outputs = new ArrayList<>(items(fresh, 2));
            outputs.set(1, with(constr(outputs.get(1)), 2, datum));
            effects(withItems(fresh, 2, outputs), false);
        }
    }

    // ================================================================== Fable V15/V18: the arm's locals forced where JuLC computes them

    /** {@code ctx} with the input spending {@code ref} given the value {@code v} (raw data). */
    static PlutusData withInputValue(PlutusData ctx, org.julclang.ledger.TxOutRef ref, PlutusData v) {
        PlutusData r = PlutusData.constr(0, b(ref.txId().hash()), PlutusData.integer(ref.index()));
        var inputs = new ArrayList<PlutusData>();
        for (PlutusData in : items(ctx, 0)) {
            var c = constr(in);
            inputs.add(c.fields().get(0).equals(r) ? with(c, 1, with(constr(c.fields().get(1)), 1, v)) : in);
        }
        return withItems(ctx, 0, inputs);
    }

    static void untraced(EvalResult j) {
        assertEquals(List.of(), j.traces(), "JuLC fails untraced, before its conjunction");
    }

    @Test
    void v15_theOwnValue_isDecodedBeforeTheConjunction() {
        // Fable V15 rows 1 and 2 (Stall sell, an arm that does not read its funds): JuLC's `inValue = unValueData(..)` is a
        // statement, so an own value it cannot decode fails untraced, though ctxOk (computed before it) is already False.
        // Aiken left in_value lazy and traced `Sell: ctxOk`.
        PlutusData ok = AikenDepositsEvaluationTest.sale(AikenDepositsEvaluationTest.registry(AikenDepositsEvaluationTest.MEMO), true);
        stall(ok, true);
        var stallIn = AikenDepositsEvaluationTest.STALL_IN;
        PlutusData.Pair stallToken = policy(AikenDepositsEvaluationTest.STALL, token(AikenDepositsEvaluationTest.STALL_ID, 1));
        PlutusData.Pair emptied = new PlutusData.Pair(b(new byte[0]), PlutusData.map());
        untraced(stall(withInputValue(ok, stallIn, value(emptied, stallToken)), false));
        long in = AikenDepositsEvaluationTest.IN;
        untraced(stall(withInputValue(ok, stallIn, value(ada(in + 1), ada(in), stallToken)), false));
        // Control: the value well formed with another quantity (ctxOk False alone): both trace it.
        EvalResult j = stall(withInputValue(ok, stallIn, value(ada(in + 1), stallToken)), false);
        assertTrue(j.traces().contains("Sell: ctxOk"), j.traces().toString());
    }

    @Test
    void v15_paid_isComputedBeforeTheConjunction() {
        // Fable V15 row 3: the continuing output's address unreadable (credential tag 7, a hash that is an integer, an
        // address that is an integer). JuLC computes `paid` (paysKey reads every output's credential) before its
        // conjunction and fails, untraced; Aiken left it lazy and traced the earlier false check (settle: valueOk in the
        // asset-aware Dex swap; continues in the plain Board spend).
        PlutusData h = b(POLICY);
        List<PlutusData> broken = List.of(
                PlutusData.constr(0, PlutusData.constr(7, h), PlutusData.constr(1)),
                PlutusData.constr(0, PlutusData.constr(1, PlutusData.integer(5)), PlutusData.constr(1)),
                PlutusData.integer(0));
        PlutusData swap = swap();
        dex(swap, true);
        for (PlutusData address : broken) untraced(dex(withOutputAddress(swap, 0, address), false));
        // Control: a readable address that is not the state address: valueOk is False and traced alike.
        EvalResult j = dex(withOutputAddress(swap, 0, PlutusData.constr(0, PlutusData.constr(1, b(HIGH)), PlutusData.constr(1))), false);
        assertTrue(j.traces().contains("settle: valueOk"), j.traces().toString());
        // The plain path (Board): the same, through `continues` then `paid`.
        PlutusData s = AikenPlainPathEvaluationTest.state(AikenPlainPathEvaluationTest.keys(AikenPlainPathEvaluationTest.K1,
                AikenPlainPathEvaluationTest.K2), 2, 0);
        PlutusData next = AikenPlainPathEvaluationTest.state(AikenPlainPathEvaluationTest.keys(AikenPlainPathEvaluationTest.K1,
                AikenPlainPathEvaluationTest.K2), 2, 1_000_000);
        PlutusData spend = AikenPlainPathEvaluationTest.spend(s, AikenPlainPathEvaluationTest.spendCall(AikenPlainPathEvaluationTest.K3,
                        1_000_000, AikenPlainPathEvaluationTest.spentEvents(AikenPlainPathEvaluationTest.K3, 1_000_000)), AikenPlainPathEvaluationTest.K1)
                .output(AikenPlainPathEvaluationTest.stateOut(next, AikenPlainPathEvaluationTest.IN - 1_000_000))
                .output(AikenPlainPathEvaluationTest.payout(AikenPlainPathEvaluationTest.K3, 1_000_000)).buildPlutusData();
        PlutusData params = AikenPlainPathEvaluationTest.PARAMS;
        board(params, spend, true);
        for (PlutusData address : broken) untraced(board(params, withOutputAddress(spend, 0, address), false));
        j = board(params, withOutputAddress(spend, 0, PlutusData.constr(0, PlutusData.constr(1, b(HIGH)), PlutusData.constr(1))), false);
        assertTrue(j.traces().stream().anyMatch(t -> t.endsWith(": continues")), j.traces().toString());
    }

    @Test
    void v15_minted_isComputedBeforeTheConjunction() {
        // Fable V15 row 4: Dex addLiquidity without its Mint(policy) redeemer, and the send's output carrying a datum. JuLC
        // computes `minted` (mintMatches reads the mint redeemer: HeadList of an empty list) before its conjunction and
        // fails, untraced; Aiken left it lazy and traced `settle: sent`.
        PlutusData add = addLiquidity();
        dex(add, true);
        var info = txInfo(add);
        var es = new ArrayList<PlutusData.Pair>();
        for (var e : ((PlutusData.MapData) info.fields().get(9)).entries()) {
            boolean mint = e.key() instanceof PlutusData.ConstrData c && c.constructorTag().signum() == 0;
            if (!mint) es.add(e);
        }
        PlutusData noRedeemer = withTxInfo(add, with(info, 9, PlutusData.map(es.toArray(new PlutusData.Pair[0]))));
        var outputs = new ArrayList<>(items(noRedeemer, 2));
        outputs.set(1, with(constr(outputs.get(1)), 2, PlutusData.constr(2, PlutusData.integer(1))));
        untraced(dex(withItems(noRedeemer, 2, outputs), false));
        // Controls, each fault alone: the datum alone traces `settle: sent`; the missing redeemer alone fails untraced.
        EvalResult j = dex(withItems(add, 2, outputs), false);
        assertTrue(j.traces().contains("settle: sent"), j.traces().toString());
        untraced(dex(noRedeemer, false));
    }

    @Test
    void v18_anIntervalBoundOfAnotherConstructor_failsAtCtxOk() {
        // Fable V18 (m1a 9b25323b, merged through m2a ad0ccd18): the lower bound's type Constr 3 [] or Constr 7 []. JuLC's
        // switch fails (`tag 7 out of range`) where it computes ctxOk, untraced; Aiken answered False and traced ctxOk.
        PlutusData ok = AikenDepositsEvaluationTest.sale(AikenDepositsEvaluationTest.registry(AikenDepositsEvaluationTest.MEMO), true);
        var info = txInfo(ok);
        var range = constr(info.fields().get(7));
        var lower = constr(range.fields().get(0));
        for (int tag : List.of(3, 7)) {
            PlutusData bad = with(range, 0, with(lower, 0, PlutusData.constr(tag)));
            untraced(stall(withTxInfo(ok, with(info, 7, bad)), false));
            PlutusData swapBad = withTxInfo(swap(), with(txInfo(swap()), 7, with(constr(txInfo(swap()).fields().get(7)), 0,
                    with(constr(constr(txInfo(swap()).fields().get(7)).fields().get(0)), 0, PlutusData.constr(tag)))));
            untraced(dex(swapBad, false));
        }
    }

    /** {@code ctx} with output {@code index}'s address replaced by {@code address} (raw data, as given). */
    static PlutusData withOutputAddress(PlutusData ctx, int index, PlutusData address) {
        var outputs = new ArrayList<>(items(ctx, 2));
        outputs.set(index, with(constr(outputs.get(index)), 0, address));
        return withItems(ctx, 2, outputs);
    }

    // ================================================================== V9: keys that are not bytes (now passed over alike)

    @Test
    void aKeyThatIsNotBytes_isPassedOverByBoth() {
        // JuLC compares keys as data (equalsData) and passes such an entry over. Since the merge of m1a's by-key searches
        // (keys compared as data, only the matching quantity decoded) Aiken does the same, so V9's refusal is gone.
        PlutusData ok = swap(walletOut());
        PlutusData.Pair intPolicy = new PlutusData.Pair(PlutusData.integer(1), PlutusData.map());
        dex(withOutputValue(ok, 2, value(ada(2_000_000), intPolicy)), true);
        dex(withMint(swap(), value(intPolicy)), true);
        // A name that is not bytes beside the thread token, in a wallet output: passed over by both.
        dex(withOutputValue(ok, 2, value(ada(2_000_000), policy(POLICY, new PlutusData.Pair(PlutusData.integer(1),
                PlutusData.integer(1))))), true);
    }

    // ------------------------------------------------------------------ token maps read as their JuLC twins read them

    @Test
    void aTokenMapIsDecodedOnlyWhereJulcDecodesIt() {
        // mintMatches compares the policy's mint as data (equalsData), never decoded: a quantity that is not an integer
        // is refused as a mismatch, with JuLC's trace, not by a decoding failure.
        EvalResult j = dex(withMint(swapWithMintRedeemer(), value(policy(POLICY, new PlutusData.Pair(b(LP), b(LP))))), false);
        assertEquals(true, j.traces().contains("settle: minted"), j.traces().toString());
        // foreignState compares the token map as data: a decoy at the feed's address whose map holds a malformed entry
        // beside the instance token is passed over (no match), and the real one is read after it.
        PlutusData ok = AikenReadsEvaluationTest.peek(AikenReadsEvaluationTest.at(AikenReadsEvaluationTest.FEED,
                AikenReadsEvaluationTest.FEED, AikenReadsEvaluationTest.FEED_ID, AikenReadsEvaluationTest.feedState(42)), 42);
        PlutusData decoyValue = value(ada(2_000_000), policy(AikenReadsEvaluationTest.FEED,
                token(AikenReadsEvaluationTest.FEED_ID, 1), new PlutusData.Pair(b(TN), b(TN))));
        PlutusData decoy = PlutusData.constr(0, outRef(0x6F, 0), txOut(walletAddress(PlutusData.constr(1, b(AikenReadsEvaluationTest.FEED))),
                decoyValue, PlutusData.constr(2, AikenReadsEvaluationTest.feedState(7))));
        reads(inserted(ok, 1, 0, decoy), true);
        // lifecycleTokenOf decodes every name, and a quantity only for a reserved name: a user token whose quantity is
        // not an integer in the state input does not fail that read on either side (both give the same verdict).
        PlutusData spend = swap(walletOut());
        PlutusData own = items(spend, 0).get(0);
        PlutusData ownOut = constr(own).fields().get(1);
        PlutusData ownValue = constr(ownOut).fields().get(1);
        var entries = new ArrayList<PlutusData.Pair>(((PlutusData.MapData) ownValue).entries());
        for (int k = 0; k < entries.size(); k++) {
            var e = entries.get(k);
            if (e.key().equals(b(POLICY))) {
                var ts = new ArrayList<>(((PlutusData.MapData) e.value()).entries());
                ts.add(new PlutusData.Pair(b(TN), b(TN)));
                entries.set(k, new PlutusData.Pair(e.key(), PlutusData.map(ts.toArray(new PlutusData.Pair[0]))));
            }
        }
        PlutusData badOwn = with(constr(own), 1, with(constr(ownOut), 1, PlutusData.map(entries.toArray(new PlutusData.Pair[0]))));
        var ins = new ArrayList<>(items(spend, 0));
        ins.set(0, badOwn);
        // Refused by both, with the same (empty) traces: lifecycleTokenOf passes the user token over, and a later read of
        // the state value (heldOf's unValueData) fails on its quantity on both sides (#238 r6, V14).
        dex(withItems(spend, 0, ins), false);
    }
}
