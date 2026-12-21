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
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 I2 over hand-built contexts: the Aiken validator gives the JuLC one's verdict whatever order the TxInfo's
 * ledger values are in (the port of #238's author follow-up on Fable's F20 to M1). JuLC reads a ledger value by key
 * ({@code ValuesLib.assetOf}, {@code _assetOf}, {@code lovelaceOf}, {@code ledgerTokensOf}: a linear search, the first entry
 * of a key wherever it is); the Aiken support library reads it the same way ({@code instance.ledger_tokens},
 * {@code ledger_quantity}, {@code ledger_lovelace}), never through the stdlib's sorted lookups, which stop at the first key
 * above the one they look for. Each case starts from a Feed transaction and rewrites one ledger value as raw data, in an
 * order the ledger never produces. Before the fix, Aiken:
 *
 * <ul>
 *   <li>missed a second thread-token carrier placed after a larger policy, and accepted (JuLC refuses), on an action and
 *       on a create;</li>
 *   <li>missed an own-policy mint or burn placed after a larger policy, and refused a create, a burn and a destroy that
 *       JuLC accepts;</li>
 *   <li>missed lovelace placed after a policy (a payout's, the own input's), and refused what JuLC accepts.</li>
 * </ul>
 *
 * The same holds for data JuLC reads that a ledger never writes (#238 review follow-up): JuLC's loops over the inputs,
 * outputs, signatories and burns read every element, and its by-key searches compare keys as data. A malformed element
 * (an integer where a constructor or a byte string is read) is placed after the match and before it. Before, Aiken stopped
 * at the match (list.any, list.has, transaction.find_input, which also took the first of two inputs with the own reference
 * where JuLC takes the last), compared an output's credential and datum whole as data, and decoded keys JuLC compares as
 * data.
 *
 * Every case asserts the same verdict and the same traces from both validators (traces on).
 */
class AikenLedgerValueParityM1Test {

    static final byte[] HIGH = AikenEvaluationOrderTest.fill(28, 0xFF);
    static final byte[] LOW = AikenEvaluationOrderTest.fill(28, 0x11);
    static final byte[] TN = {0x01};
    static final byte[] POLICY = AikenEvaluationOrderTest.POLICY;
    static final byte[] ID = AikenEvaluationOrderTest.ID;
    static final byte[] PUBLISHER = AikenEvaluationOrderTest.PUBLISHER;
    static final TxOutRef OWN = AikenEvaluationOrderTest.OWN;
    static final TxOutRef SEED = AikenEvaluationOrderTest.SEED;
    static final long LOVELACE = AikenEvaluationOrderTest.LOVELACE;
    static final long MIN_ADA = 3_800_000; // Feed's min_ada (FeedValidator.MIN_ADA)
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;

    static Program julc;
    static Program aiken;

    @BeforeAll
    static void build() throws Exception {
        AikenEvaluationOrderTest.build();
        julc = AikenEvaluationOrderTest.julc;
        aiken = AikenEvaluationOrderTest.aiken;
    }

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = ValidatorTest.evaluate(julc, ctx), a = ValidatorTest.evaluate(aiken, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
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

    /** The TxInfo of a V3 script context (field 0): its inputs (0), outputs (2) and mint (4). */
    static PlutusData.ConstrData txInfo(PlutusData ctx) {
        return constr(constr(ctx).fields().get(0));
    }

    static PlutusData withTxInfo(PlutusData ctx, PlutusData info) {
        return with(constr(ctx), 0, info);
    }

    static PlutusData outputValue(PlutusData ctx, int index) {
        var outputs = ((PlutusData.ListData) txInfo(ctx).fields().get(2)).items();
        return constr(outputs.get(index)).fields().get(1);
    }

    /** {@code ctx} with output {@code index}'s value replaced by {@code v} (raw data, as given). */
    static PlutusData withOutputValue(PlutusData ctx, int index, PlutusData v) {
        var info = txInfo(ctx);
        var outputs = new ArrayList<>(((PlutusData.ListData) info.fields().get(2)).items());
        outputs.set(index, with(constr(outputs.get(index)), 1, v));
        return withTxInfo(ctx, with(info, 2, new PlutusData.ListData(outputs)));
    }

    /** {@code ctx} with input {@code index}'s resolved value replaced by {@code v} (raw data, as given). */
    static PlutusData withInputValue(PlutusData ctx, int index, PlutusData v) {
        var info = txInfo(ctx);
        var inputs = new ArrayList<>(((PlutusData.ListData) info.fields().get(0)).items());
        var in = constr(inputs.get(index));
        inputs.set(index, with(in, 1, with(constr(in.fields().get(1)), 1, v)));
        return withTxInfo(ctx, with(info, 0, new PlutusData.ListData(inputs)));
    }

    /** {@code ctx} with the mint replaced by {@code v} (raw data, as given). */
    static PlutusData withMint(PlutusData ctx, PlutusData v) {
        return withTxInfo(ctx, with(txInfo(ctx), 4, v));
    }

    /** The TxInfo's list at {@code field} (0 inputs, 2 outputs, 8 signatories). */
    static ArrayList<PlutusData> list(PlutusData ctx, int field) {
        return new ArrayList<>(((PlutusData.ListData) txInfo(ctx).fields().get(field)).items());
    }

    /** {@code ctx} with the TxInfo's list at {@code field} replaced by {@code items} (raw data, as given). */
    static PlutusData withList(PlutusData ctx, int field, java.util.List<PlutusData> items) {
        return withTxInfo(ctx, with(txInfo(ctx), field, new PlutusData.ListData(items)));
    }

    /** {@code ctx} with {@code extra} inserted into the TxInfo's list at {@code field}, at {@code index}. */
    static PlutusData inserting(PlutusData ctx, int field, int index, PlutusData extra) {
        var items = list(ctx, field);
        items.add(index, extra);
        return withList(ctx, field, items);
    }

    static final int INPUTS = 0, OUTPUTS = 2, SIGNATORIES = 8;

    /** An element no list of a ledger transaction holds: an integer where a constructor or a byte string is read. */
    static final PlutusData MALFORMED = PlutusData.integer(7);

    // ------------------------------------------------------------------ Feed transactions (accepted as built)

    static PlutusData state(long price) {
        return AikenEvaluationOrderTest.state(BigInteger.valueOf(price));
    }

    static TxOut walletOut(byte[] key, long lovelace, OutputDatum datum) {
        return new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(key)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(lovelace)), datum, Optional.empty());
    }

    static TxOut walletOut() {
        return walletOut(PUBLISHER, 2_000_000, new OutputDatum.NoOutputDatum());
    }

    /** Post (price 10 to 5) signed by the publisher; outputs: the continuing state, then {@code more}. */
    static PlutusData post(TxOut... more) {
        PlutusData datum = state(10), next = state(5);
        var sb = ScriptContextTestBuilder.spending(OWN, datum).redeemer(PlutusData.constr(0, PlutusData.integer(5)))
                .input(new TxInInfo(OWN, AikenEvaluationOrderTest.stateOut(datum, LOVELACE)))
                .output(AikenEvaluationOrderTest.stateOut(next, LOVELACE))
                .signer(new PubKeyHash(PUBLISHER));
        for (TxOut o : more) sb.output(o);
        return sb.buildPlutusData();
    }

    /** Close (amount 1) by the publisher: the instance burned, its whole balance paid to the publisher (output 0). */
    static PlutusData close(long paid) {
        PlutusData datum = state(10);
        PlutusData ctx = PlutusData.constr(0, b(PUBLISHER), PlutusData.integer(0), PlutusData.integer(LOVELACE),
                PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
        PlutusData tag = PlutusData.constr(0, b(OWN.txId().hash()), PlutusData.integer(OWN.index()));
        return ScriptContextTestBuilder.spending(OWN, datum).redeemer(PlutusData.constr(1, PlutusData.integer(1), ctx))
                .input(new TxInInfo(OWN, AikenEvaluationOrderTest.stateOut(datum, LOVELACE)))
                .output(walletOut(PUBLISHER, paid, new OutputDatum.OutputDatumInline(tag)))
                .mint(Value.singleton(new PolicyId(POLICY), new TokenName(ID), BigInteger.ONE.negate()))
                .validRange(new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                        new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false)))
                .signer(new PubKeyHash(PUBLISHER))
                .buildPlutusData();
    }

    /** Create (price 5), the seed spent; outputs: the new state, then {@code more}. */
    static PlutusData create(TxOut... more) {
        byte[] id = AikenEvaluationOrderTest.seededId();
        PlutusData seed = PlutusData.constr(0, b(SEED.txId().hash()), PlutusData.integer(SEED.index()));
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POLICY))
                .redeemer(PlutusData.constr(0, seed, b(PUBLISHER), PlutusData.integer(5)))
                .input(new TxInInfo(SEED, walletOut(PUBLISHER, 10_000_000, new OutputDatum.NoOutputDatum())))
                .mint(Value.singleton(new PolicyId(POLICY), new TokenName(id), BigInteger.ONE))
                .output(new TxOut(AikenEvaluationOrderTest.stateAddress(), Value.lovelace(BigInteger.valueOf(MIN_ADA))
                        .merge(Value.singleton(new PolicyId(POLICY), new TokenName(id), BigInteger.ONE)),
                        new OutputDatum.OutputDatumInline(state(5)), Optional.empty()));
        for (TxOut o : more) sb.output(o);
        return sb.buildPlutusData();
    }

    /** Burns the instance (the mint purpose's BurnInstance). */
    static PlutusData burn() {
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1))
                .mint(Value.singleton(new PolicyId(POLICY), new TokenName(ID), BigInteger.ONE.negate()))
                .buildPlutusData();
    }

    @Test
    void theBaseTransactions_asTheLedgerWritesThem_areAcceptedByBoth() {
        same(post(walletOut()), true);
        same(close(LOVELACE), true);
        same(create(walletOut()), true);
        same(burn(), true);
        // The fixtures' values are canonical: rebuilt as raw data, nothing changes.
        assertEquals(value(ada(LOVELACE), policy(POLICY, token(ID, 1))), outputValue(post(), 0));
        same(withOutputValue(post(walletOut()), 1, value(ada(2_000_000))), true);
        same(withMint(close(LOVELACE), value(policy(POLICY, token(ID, -1)))), true);
    }

    // ------------------------------------------------------------------ thread-token carriers (uniqueOutputWith)

    @Test
    void aSecondThreadTokenCarrier_placedAfterALargerPolicy_isRefusedByBoth() {
        // uniqueOutputWith reads each output's thread token by key (ValuesLib._assetOf): JuLC counts two carriers and
        // fails. The stdlib's sorted lookup stopped at the larger policy, missed the second carrier, and Aiken accepted.
        same(withOutputValue(post(walletOut()), 1, value(ada(2_000_000), policy(HIGH, token(TN, 1)), policy(POLICY, token(ID, 1)))),
                false);
        // The same carrier in the ledger's order: both refuse.
        same(withOutputValue(post(walletOut()), 1, value(ada(2_000_000), policy(POLICY, token(ID, 1)), policy(HIGH, token(TN, 1)))),
                false);
        // An output out of order that carries no thread token changes nothing: both accept.
        same(withOutputValue(post(walletOut()), 1, value(ada(2_000_000), policy(HIGH, token(TN, 1)), policy(LOW, token(TN, 1)))),
                true);
    }

    @Test
    void aCreate_withASecondCarrierPlacedAfterALargerPolicy_isRefusedByBoth() {
        byte[] id = AikenEvaluationOrderTest.seededId();
        same(withOutputValue(create(walletOut()), 1, value(ada(2_000_000), policy(HIGH, token(TN, 1)), policy(POLICY, token(id, 1)))),
                false);
        same(withOutputValue(create(walletOut()), 1, value(ada(2_000_000), policy(POLICY, token(id, 1)), policy(HIGH, token(TN, 1)))),
                false);
    }

    // ------------------------------------------------------------------ own-policy mints (mintsExactlyOne, onlyBurns, burned)

    @Test
    void anOwnPolicyMint_placedAfterALargerPolicy_getsTheSameVerdictFromBoth() {
        byte[] id = AikenEvaluationOrderTest.seededId();
        // mintsExactlyOne reads the policy's mint by key (ledgerTokensOf): JuLC sees (id, 1) and accepts the create. The
        // stdlib's sorted lookup stopped at the larger policy, saw no own mint, and Aiken refused.
        same(withMint(create(), value(policy(HIGH, token(TN, 1)), policy(POLICY, token(id, 1)))), true);
        // A second own-policy token placed after the larger policy is seen by both (the same token map): both refuse.
        same(withMint(create(), value(policy(HIGH, token(TN, 1)), policy(POLICY, token(id, 1), token(TN, 1)))), false);
        // Nothing of the own policy minted: both refuse.
        EvalResult j = same(withMint(create(), value(policy(HIGH, token(TN, 1)), policy(LOW, token(id, 1)))), false);
        assertTrue(j.traces().contains("create: mintOk"), j.traces().toString());
    }

    @Test
    void anOwnPolicyBurn_placedAfterALargerPolicy_getsTheSameVerdictFromBoth() {
        // onlyBurns (the burn arm) and the destroy's burned check read the mint by key: JuLC sees the burn and accepts. The
        // stdlib's sorted lookups missed it, and Aiken refused both.
        same(withMint(burn(), value(policy(HIGH, token(TN, 1)), policy(POLICY, token(ID, -1)))), true);
        same(withMint(burn(), value(policy(HIGH, token(TN, 1)), policy(POLICY, token(ID, -1), token(TN, 1)))), false);
        same(withMint(close(LOVELACE), value(policy(HIGH, token(TN, 1)), policy(POLICY, token(ID, -1)))), true);
        // Not burned (only another policy's token): both refuse, tracing burned.
        EvalResult j = same(withMint(close(LOVELACE), value(policy(HIGH, token(ID, -1)))), false);
        assertTrue(j.traces().contains("Close: burned"), j.traces().toString());
    }

    // ------------------------------------------------------------------ lovelace (lovelaceOf)

    @Test
    void aPayoutsLovelace_placedAfterAPolicy_getsTheSameVerdictFromBoth() {
        // paidTo reads lovelace by key (ValuesLib.lovelaceOf): JuLC finds it and accepts. The stdlib's lovelace_of read
        // only the first entry, and Aiken refused.
        same(withOutputValue(close(LOVELACE), 0, value(policy(LOW, token(TN, 1)), ada(LOVELACE))), true);
        // Short by one lovelace: both refuse, tracing paid.
        EvalResult j = same(withOutputValue(close(LOVELACE), 0, value(policy(LOW, token(TN, 1)), ada(LOVELACE - 1))), false);
        assertTrue(j.traces().contains("Close: paid"), j.traces().toString());
    }

    @Test
    void theOwnInputsLovelace_placedAfterThePolicy_getsTheSameVerdictFromBoth() {
        // inLovelace reads the own input's lovelace by key: JuLC finds the balance the Ctx states and accepts the close.
        // The stdlib's lovelace_of read 0, and Aiken refused (the Ctx's balance is not 0).
        same(withInputValue(close(LOVELACE), 0, value(policy(POLICY, token(ID, 1)), ada(LOVELACE))), true);
        // The action continues from the lovelace read by key as well: both accept.
        same(withInputValue(post(), 0, value(policy(POLICY, token(ID, 1)), ada(LOVELACE))), true);
    }

    // ------------------------------------------------------------------ every element read where JuLC reads every element

    // JuLC's loops over the transaction's lists read every element (no early exit); the Aiken validator reads them the
    // same way (a fold, never list.any / list.has / list.find / transaction.find_input, which stop at the first match). An
    // element JuLC cannot read, after the match, made JuLC fail and Aiken accept; before the match, both failed.

    @Test
    void theSeed_withAMalformedInputAfterOrBeforeIt_isRefusedByBoth() {
        // seedConsumed: a loop over every input (EqualsData on each one's reference). Aiken's list.any stopped at the seed.
        same(inserting(create(), INPUTS, 1, MALFORMED), false);
        same(inserting(create(), INPUTS, 0, MALFORMED), false);
    }

    @Test
    void theOwnInput_withAMalformedInputAfterOrBeforeIt_isRefusedByBoth() {
        // ContextsLib.findOwnInput: a loop over every input. transaction.find_input stopped at the own input.
        same(inserting(post(), INPUTS, 1, MALFORMED), false);
        same(inserting(post(), INPUTS, 0, MALFORMED), false);
        same(inserting(close(LOVELACE), INPUTS, 1, MALFORMED), false);
    }

    @Test
    void theOwnInput_givenTwice_isTheLastOne_forBoth() {
        // findOwnInput keeps the last input with the own reference; transaction.find_input took the first. The other one
        // holds 1 ADA more: the continuing output's exact value is right for the first only.
        PlutusData datum = state(10);
        PlutusData other = AikenEvaluationOrderTest.stateOut(datum, LOVELACE + 1_000_000).toPlutusData();
        PlutusData dup = PlutusData.constr(0, PlutusData.constr(0, b(OWN.txId().hash()), PlutusData.integer(OWN.index())), other);
        // The other one last: JuLC reads it and refuses (Aiken accepted, reading the first).
        same(inserting(post(), INPUTS, 1, dup), false);
        // The other one first: JuLC reads the right one, last, and accepts (Aiken refused, reading the first).
        same(inserting(post(), INPUTS, 0, dup), true);
    }

    @Test
    void theSigner_withAMalformedSignatoryAfterOrBeforeIt_isRefusedByBoth() {
        // ContextsLib.signedBy: a loop over every signatory (EqualsByteString on each). list.has stopped at the signer.
        assertEquals(java.util.List.of(b(PUBLISHER)), list(post(), SIGNATORIES));
        same(inserting(post(), SIGNATORIES, 1, MALFORMED), false);
        same(inserting(post(), SIGNATORIES, 0, MALFORMED), false);
    }

    @Test
    void aBurn_withAMalformedQuantityAfterOrBeforeIt_isRefusedByBoth() {
        // onlyBurns: every quantity decoded. (Aiken's list.all read them all too while each was -1: both refused.)
        same(withMint(burn(), value(policy(POLICY, token(ID, -1), new PlutusData.Pair(b(TN), b(TN))))), false);
        same(withMint(burn(), value(policy(POLICY, new PlutusData.Pair(b(TN), b(TN)), token(ID, -1)))), false);
    }

    @Test
    void aPayout_withAnOutputWhoseKeyHashIsMalformed_isRefusedByBoth() {
        // payoutsTagged reads every output, and paysKey decodes a key credential's hash (ByteStringLib.equals). Aiken compared
        // the whole credential as data (no match: skipped) and accepted.
        PlutusData bad = PlutusData.constr(0, PlutusData.constr(0, PlutusData.constr(0, MALFORMED), PlutusData.constr(1)),
                value(ada(2_000_000)), PlutusData.constr(0), PlutusData.constr(1));
        same(inserting(close(LOVELACE), OUTPUTS, 1, bad), false);
        same(inserting(close(LOVELACE), OUTPUTS, 0, bad), false);
    }

    @Test
    void aPayout_withAnOutputWhoseInlineDatumIsMalformed_isRefusedByBoth() {
        // taggedWith reads an inline datum's field (an inline datum without one fails). Aiken compared the whole datum as
        // data (no match: skipped) and accepted.
        PlutusData address = PlutusData.constr(0, PlutusData.constr(0, b(PUBLISHER)), PlutusData.constr(1));
        PlutusData bad = PlutusData.constr(0, address, value(ada(2_000_000)), PlutusData.constr(2), PlutusData.constr(1));
        same(inserting(close(LOVELACE), OUTPUTS, 1, bad), false);
        same(inserting(close(LOVELACE), OUTPUTS, 0, bad), false);
    }

    // ------------------------------------------------------------------ keys compared as data (EqualsData), not decoded

    @Test
    void aMalformedKey_beforeOrAfterTheMatch_getsTheSameVerdictFromBoth() {
        // _assetOf compares each policy key and token name as data: a key that is not a byte string is passed over. Aiken
        // decoded it (UnBData) and failed, refusing what JuLC accepts.
        PlutusData.Pair badPolicy = new PlutusData.Pair(MALFORMED, PlutusData.map(token(TN, 1)));
        // An output without the thread token, a malformed policy key first: both accept.
        same(withOutputValue(post(walletOut()), 1, value(badPolicy, ada(2_000_000))), true);
        // A malformed token name before the thread token's name under the own policy... in an output: both count it.
        same(withOutputValue(post(walletOut()), 1, value(ada(2_000_000), policy(POLICY,
                new PlutusData.Pair(MALFORMED, PlutusData.integer(1)), token(ID, 1)))), false);
        // ... and in an output without it: both accept.
        same(withOutputValue(post(walletOut()), 1, value(ada(2_000_000), policy(POLICY,
                new PlutusData.Pair(MALFORMED, PlutusData.integer(1))))), true);
        // A second carrier with the malformed key before or after its policy: both count it, and refuse.
        same(withOutputValue(post(walletOut()), 1, value(badPolicy, ada(2_000_000), policy(POLICY, token(ID, 1)))), false);
        same(withOutputValue(post(walletOut()), 1, value(ada(2_000_000), policy(POLICY, token(ID, 1)), badPolicy)), false);
    }

    // ------------------------------------------------------------------ constructors dispatched as JuLC's switch does

    // JuLC's compiled switch (paysKey, taggedWith, AddressLib.credentialHash) decodes the field of whichever case it takes
    // and fails on a constructor none of its cases name. Aiken's `Script(_) -> False` / `_ -> False` read nothing, so it
    // skipped an output JuLC fails on (review R13 / V12, Codex D1 / D2 at 1762b226), and `expect Script(policy)` refused a
    // key credential on the own input, which credentialHash takes (V13 / D3).

    static final PlutusData OWN_REF = PlutusData.constr(0, b(OWN.txId().hash()), PlutusData.integer(OWN.index()));

    /** An output to {@code credential} (raw), 2 ADA, the datum {@code datum} (raw), no reference script. */
    static PlutusData rawOutput(PlutusData credential, PlutusData datum) {
        return PlutusData.constr(0, PlutusData.constr(0, credential, PlutusData.constr(1)), value(ada(2_000_000)), datum,
                PlutusData.constr(1));
    }

    static PlutusData keyCredential(byte[] key) {
        return PlutusData.constr(0, b(key));
    }

    /** Close with {@code extra} after the paying output (true) or before it (false). */
    static PlutusData closeWith(PlutusData extra, boolean after) {
        return inserting(close(LOVELACE), OUTPUTS, after ? 1 : 0, extra);
    }

    @Test
    void aPayout_withAnOutputWhoseCredentialIsMalformed_isRefusedByBoth() {
        byte[] key = PUBLISHER;
        for (PlutusData credential : java.util.List.of(
                PlutusData.constr(1),                              // a script credential without its hash
                PlutusData.constr(1, MALFORMED),                   // a script credential whose hash is an integer
                PlutusData.constr(2, b(key)),                      // a constructor paysKey has no case for
                PlutusData.constr(2))) {
            for (boolean after : new boolean[]{true, false}) {
                same(closeWith(rawOutput(credential, PlutusData.constr(0)), after), false);
            }
        }
    }

    @Test
    void aPayout_withAnOutputToThePayeeWhoseDatumIsMalformed_isRefusedByBoth() {
        // The output pays the payout's key, so taggedWith runs (JuLC's && skips it otherwise).
        for (PlutusData datum : java.util.List.of(
                PlutusData.constr(1),                                       // a datum hash without its hash
                PlutusData.constr(1, OWN_REF),                              // a datum hash that is a constructor
                PlutusData.constr(3),                                       // constructors taggedWith has no case for
                PlutusData.constr(3, OWN_REF),
                PlutusData.constr(7, OWN_REF))) {
            for (boolean after : new boolean[]{true, false}) {
                same(closeWith(rawOutput(keyCredential(PUBLISHER), datum), after), false);
            }
        }
    }

    @Test
    void aPayout_besideWellFormedOutputsOfEachKind_isAcceptedByBoth() {
        byte[] script = AikenEvaluationOrderTest.fill(28, 0x5C);
        byte[] hash = AikenEvaluationOrderTest.fill(32, 0x6D);
        for (PlutusData extra : java.util.List.of(
                rawOutput(PlutusData.constr(1, b(script)), PlutusData.constr(0)),          // a script output
                rawOutput(keyCredential(PUBLISHER), PlutusData.constr(1, b(hash))),       // the payee, a datum hash
                rawOutput(keyCredential(PUBLISHER), PlutusData.constr(0)),                 // the payee, no datum
                rawOutput(keyCredential(PUBLISHER), PlutusData.constr(2, b(hash))))) {    // the payee, another inline datum
            for (boolean after : new boolean[]{true, false}) {
                same(closeWith(extra, after), true);
            }
        }
    }

    /** {@code ctx} with the own input's (input 0) payment credential replaced by {@code credential} (raw). */
    static PlutusData withOwnCredential(PlutusData ctx, PlutusData credential) {
        var inputs = list(ctx, INPUTS);
        var in = constr(inputs.get(0));
        var out = constr(in.fields().get(1));
        var address = constr(out.fields().get(0));
        inputs.set(0, with(in, 1, with(out, 0, with(address, 0, credential))));
        return withList(ctx, INPUTS, inputs);
    }

    @Test
    void theOwnInput_underAKeyCredential_givesJulcsVerdictAndTrace() {
        // AddressLib.credentialHash takes either kind's hash: the same bytes under a key credential give the same policy.
        same(withOwnCredential(close(LOVELACE), keyCredential(POLICY)), true);
        // Post: the continuing output's address differs from the own input's, and both trace the same check.
        EvalResult j = same(withOwnCredential(post(), keyCredential(POLICY)), false);
        assertTrue(j.traces().contains("Post: continues"), j.traces().toString());
        // A constructor credentialHash has no case for, or a hash that is not bytes: both fail.
        same(withOwnCredential(close(LOVELACE), PlutusData.constr(2, b(POLICY))), false);
        same(withOwnCredential(close(LOVELACE), PlutusData.constr(1, MALFORMED)), false);
    }

    // ------------------------------------------------------------------ the state address, read as JuLC reads it

    // JuLC's isStateAddress is `isScriptAddress(a) && ByteStringLib.equals(credentialHash(a), policy) &&
    // a.stakingCredential().isEmpty()`: the credential's tag with its hash decoded (fields after it unread; another tag
    // fails), then the hash, then the stake optional's tag (== 1, fields unread). Aiken compared the whole address as
    // data (M3 credential-switch audit), so it refused an extra field JuLC ignores and refused, traced, what JuLC fails
    // on untraced.

    /** {@code ctx} with output {@code index}'s address field {@code field} (0 credential, 1 stake) replaced (raw). */
    static PlutusData withOutputAddress(PlutusData ctx, int index, int field, PlutusData replacement) {
        var outputs = list(ctx, OUTPUTS);
        var out = constr(outputs.get(index));
        outputs.set(index, with(out, 0, with(constr(out.fields().get(0)), field, replacement)));
        return withList(ctx, OUTPUTS, outputs);
    }

    static final byte[] OTHER = AikenEvaluationOrderTest.fill(28, 0x5C);

    /** Credential shapes and whether the state address holds under them ({@code null}: both validators fail untraced). */
    static java.util.Map<PlutusData, Boolean> credentialShapes() {
        var m = new java.util.LinkedHashMap<PlutusData, Boolean>();
        m.put(PlutusData.constr(1, b(POLICY)), true);                               // the state address
        m.put(PlutusData.constr(1, b(POLICY), PlutusData.integer(5)), true);        // an extra field, unread
        m.put(PlutusData.constr(1, b(OTHER)), false);                               // another script
        m.put(PlutusData.constr(0, b(POLICY)), false);                              // a key credential, same bytes
        m.put(PlutusData.constr(0, MALFORMED), false);                              // a key credential, an Int hash
        m.put(PlutusData.constr(0), false);                                         // a key credential, no hash
        m.put(PlutusData.constr(1), false);                                         // a script credential, no hash
        m.put(PlutusData.constr(1, MALFORMED), false);                              // a script credential, an Int hash
        m.put(PlutusData.constr(2, b(POLICY)), false);                              // tags no switch case names
        m.put(PlutusData.constr(7, b(POLICY)), false);
        m.put(PlutusData.integer(3), false);                                        // not a constructor
        return m;
    }

    /** Stake-credential shapes and whether the state address holds under them. */
    static java.util.Map<PlutusData, Boolean> stakeShapes() {
        var m = new java.util.LinkedHashMap<PlutusData, Boolean>();
        PlutusData inlineKey = PlutusData.constr(0, PlutusData.constr(0, b(PUBLISHER)));
        m.put(PlutusData.constr(1), true);                                          // None
        m.put(PlutusData.constr(1, PlutusData.integer(9)), true);                   // None's tag, a field unread
        m.put(PlutusData.constr(0, inlineKey), false);                              // Some(Inline(key))
        m.put(PlutusData.constr(0, PlutusData.constr(0, PlutusData.constr(1, b(POLICY)))), false);  // Some(Inline(this script))
        m.put(PlutusData.constr(0), false);                                         // Some without a field
        m.put(PlutusData.constr(2), false);                                         // another tag: not None
        m.put(PlutusData.integer(3), false);                                        // not a constructor
        m.put(b(new byte[0]), false);
        return m;
    }

    @Test
    void theCreatedCarrier_underEachCredentialShape_givesJulcsVerdictAndTrace() {
        for (var e : credentialShapes().entrySet()) {
            same(withOutputAddress(create(), 0, 0, e.getKey()), e.getValue());
        }
    }

    @Test
    void theContinuingOutput_underEachCredentialShape_givesJulcsVerdictAndTrace() {
        // `continues` also compares the output's address with the own input's, as data (in JuLC and Aiken alike): only
        // the exact state address continues, so an extra field the state-address check leaves unread is refused here.
        PlutusData exact = PlutusData.constr(1, b(POLICY));
        for (var e : credentialShapes().entrySet()) {
            same(withOutputAddress(post(), 0, 0, e.getKey()), e.getKey().equals(exact));
        }
    }

    @Test
    void theCreatedCarrierAndTheContinuingOutput_underEachStakeShape_giveJulcsVerdictAndTrace() {
        for (var e : stakeShapes().entrySet()) {
            same(withOutputAddress(create(), 0, 1, e.getKey()), e.getValue());
            same(withOutputAddress(post(), 0, 1, e.getKey()), e.getKey().equals(PlutusData.constr(1)));
        }
    }

    @Test
    void aRefusedShape_isNamedByTheSameCheck() {
        // A shape the state address refuses (not one that fails) is refused by the check JuLC names, on both.
        EvalResult j = same(withOutputAddress(create(), 0, 0, PlutusData.constr(1, b(OTHER))), false);
        assertTrue(!j.traces().isEmpty(), "a traced refusal: " + j);
        EvalResult k = same(withOutputAddress(post(), 0, 1, PlutusData.constr(2)), false);
        assertTrue(!k.traces().isEmpty(), "a traced refusal: " + k);
    }

    // ------------------------------------------------------------------ the entrypoint boundary (review round 3)

    /** {@code ctx} with the script context's field {@code field} (1 the redeemer, 2 the script info) replaced. */
    static PlutusData withContextField(PlutusData ctx, int field, PlutusData replacement) {
        return with(constr(ctx), field, replacement);
    }

    /** {@code ctx} with the spending script info's datum argument (field 1) replaced. */
    static PlutusData withDatumArgument(PlutusData ctx, PlutusData datum) {
        var info = constr(constr(ctx).fields().get(2));
        return withContextField(ctx, 2, with(info, 1, datum));
    }

    static final PlutusData I7 = PlutusData.integer(7);

    @Test
    void theSpendDatumArgument_isCheckedAsJulcsBoundaryChecksIt() {
        // Codex D4: JuLC's compiler checks the spend entrypoint's Optional<PlutusData> datum (Some with exactly one field,
        // or None with none) before the handler runs; the state is read from the own input either way.
        var refused = java.util.List.of(I7, PlutusData.constr(0), PlutusData.constr(1, I7), PlutusData.constr(2),
                PlutusData.constr(0, I7, I7), b(new byte[0]));
        var accepted = java.util.List.of(PlutusData.constr(0, I7), PlutusData.constr(1),
                // Some(data that is not the state): the field is never decoded (M3's objects, keyed nodes and intents).
                PlutusData.constr(0, PlutusData.constr(5, b(new byte[]{1, 2}))), PlutusData.constr(0, state(10)));
        for (PlutusData base : java.util.List.of(post(), close(LOVELACE))) {
            for (PlutusData d : refused) same(withDatumArgument(base, d), false);
            for (PlutusData d : accepted) same(withDatumArgument(base, d), true);
        }
    }

    /** {@code ctx} with output {@code index}'s reference-script field (3) replaced (raw). */
    static PlutusData withOutputRefScript(PlutusData ctx, int index, PlutusData replacement) {
        var outputs = list(ctx, OUTPUTS);
        outputs.set(index, with(constr(outputs.get(index)), 3, replacement));
        return withList(ctx, OUTPUTS, outputs);
    }

    @Test
    void theReferenceScriptAbsence_readsTheTagOnly() {
        // Codex D5 / Fable R15, V15: JuLC's referenceScript().isEmpty() reads the constructor tag (== 1), fields unread;
        // a non-constructor fails. On Post JuLC computes it as a local before the conjunction.
        for (PlutusData base : java.util.List.of(create(), post())) {
            same(withOutputRefScript(base, 0, PlutusData.constr(1, PlutusData.integer(9))), true);
            same(withOutputRefScript(base, 0, PlutusData.integer(3)), false);
            same(withOutputRefScript(base, 0, b(new byte[0])), false);
            same(withOutputRefScript(base, 0, PlutusData.constr(0, b(POLICY))), false);
            same(withOutputRefScript(base, 0, PlutusData.constr(2)), false);
        }
        // Post with the continuing output at another address: JuLC reads the reference script anyway (a local), so a
        // non-constructor fails untraced on both, and a well-formed one is refused by `Post: continues` on both.
        PlutusData moved = withOutputAddress(post(), 0, 0, PlutusData.constr(1, b(OTHER)));
        same(withOutputRefScript(moved, 0, PlutusData.integer(3)), false);
        EvalResult r = same(withOutputRefScript(moved, 0, PlutusData.constr(1)), false);
        assertTrue(r.traces().contains("Post: continues"), r.traces().toString());
    }

    /** {@code ctx} with output {@code index}'s datum replaced (raw). */
    static PlutusData withOutputDatum(PlutusData ctx, int index, PlutusData datum) {
        var outputs = list(ctx, OUTPUTS);
        outputs.set(index, with(constr(outputs.get(index)), 2, datum));
        return withList(ctx, OUTPUTS, outputs);
    }

    @Test
    void aFieldlessInlineDatum_onTheContinuingOutput_failsAsJulcsStrictLocalFails_crossedWithEachOtherRefusal() {
        // #238 r8 (Fable), V20: JuLC's continues computes datumOk = equalsData(getInlineDatum(out), next) as a strict local,
        // which reads the inline datum's field (HeadList on `Constr 2 []`) whatever else is wrong with the output; Aiken's
        // `expect InlineDatum(actual)` checked only the tag, so with another refusal ahead of the datum comparison traced
        // Aiken named `Post: continues` where JuLC failed untraced.
        PlutusData fieldless = PlutusData.constr(2);
        PlutusData cred = PlutusData.constr(1, b(POLICY));
        PlutusData restaked = PlutusData.constr(0, cred, PlutusData.constr(0, PlutusData.constr(0, PlutusData.constr(0, b(PUBLISHER)))));
        var crossed = java.util.List.of(
                withOutputDatum(post(), 0, fieldless),                                                       // alone
                withOutputAddress(withOutputDatum(post(), 0, fieldless), 0, 0, PlutusData.constr(1, b(OTHER))), // another address
                withOutputRefScript(withOutputDatum(post(), 0, fieldless), 0, PlutusData.constr(0, b(POLICY))), // a reference script
                withOwnAddressData(withOutputDatum(post(), 0, fieldless), restaked));                        // a restaked own input
        for (PlutusData ctx : crossed) {
            EvalResult r = same(ctx, false);
            assertTrue(r.traces() == null || r.traces().isEmpty(), "untraced on both: " + r);
        }
        // The controls: each other refusal with a well-formed datum is named `Post: continues` on both.
        for (PlutusData ctx : java.util.List.of(withOutputAddress(post(), 0, 0, PlutusData.constr(1, b(OTHER))),
                withOutputRefScript(post(), 0, PlutusData.constr(0, b(POLICY))), withOwnAddressData(post(), restaked))) {
            EvalResult r = same(ctx, false);
            assertTrue(r.traces().contains("Post: continues"), r.traces().toString());
        }
    }

    /** {@code ctx} with output {@code index}'s whole address replaced (raw). */
    static PlutusData withOutputAddressData(PlutusData ctx, int index, PlutusData address) {
        var outputs = list(ctx, OUTPUTS);
        outputs.set(index, with(constr(outputs.get(index)), 0, address));
        return withList(ctx, OUTPUTS, outputs);
    }

    /** {@code ctx} with the own input's (input 0) whole address replaced (raw). */
    static PlutusData withOwnAddressData(PlutusData ctx, PlutusData address) {
        var inputs = list(ctx, INPUTS);
        var in = constr(inputs.get(0));
        inputs.set(0, with(in, 1, with(constr(in.fields().get(1)), 0, address)));
        return withList(ctx, INPUTS, inputs);
    }

    @Test
    void anAddressWithAnotherTagOrATrailingField_isReadByPositionAsJulcReadsIt() {
        // The M2 rule-8 gate: JuLC's accessors read an Address's fields by position and never its tag.
        PlutusData cred = PlutusData.constr(1, b(POLICY)), none = PlutusData.constr(1);
        var shapes = java.util.List.of(PlutusData.constr(1, cred, none), PlutusData.constr(7, cred, none),
                PlutusData.constr(0, cred, none, I7));
        for (PlutusData address : shapes) {
            same(withOutputAddressData(create(), 0, address), true);                   // the created carrier
            same(withOwnAddressData(close(LOVELACE), address), true);                  // the preamble's policy
            // Post: continues compares the output's address with the own input's, as data, on both.
            same(withOutputAddressData(withOwnAddressData(post(), address), 0, address), true);
            same(withOwnAddressData(post(), address), false);
        }
    }

    @Test
    void theRedeemers_areCheckedAsJulcsBoundaryChecksThem() {
        // JuLC checks each entrypoint's redeemer against its declared type (StrictBoundaryGenerator) before the handler.
        PlutusData seed = PlutusData.constr(0, b(SEED.txId().hash()), PlutusData.integer(SEED.index()));
        PlutusData mintRedeemer = constr(create()).fields().get(1);
        var mint = java.util.List.of(
                PlutusData.constr(0, seed, b(PUBLISHER), PlutusData.integer(5), I7),
                PlutusData.constr(0, seed, b(PUBLISHER)),
                PlutusData.constr(0, seed, I7, PlutusData.integer(5)),
                PlutusData.constr(0, PlutusData.constr(0, b(SEED.txId().hash()), PlutusData.integer(SEED.index()), I7),
                        b(PUBLISHER), PlutusData.integer(5)),
                PlutusData.constr(0, PlutusData.constr(0, I7, PlutusData.integer(SEED.index())), b(PUBLISHER), PlutusData.integer(5)),
                PlutusData.constr(0, seed, b(PUBLISHER), b(new byte[0])),
                PlutusData.constr(9), I7);
        // Every malformed redeemer is refused by both, with the same traces (Aiken's typed redeemer is cast in full).
        for (PlutusData r : mint) same(withContextField(create(), 1, r), false);
        same(withContextField(burn(), 1, PlutusData.constr(1, I7)), false);
        PlutusData closeCtx = constr(constr(close(LOVELACE)).fields().get(1)).fields().get(1);
        var spend = java.util.List.of(
                PlutusData.constr(0, PlutusData.integer(5), I7),
                PlutusData.constr(0),
                PlutusData.constr(0, b(new byte[0])),
                PlutusData.constr(7), I7,
                PlutusData.constr(1, PlutusData.integer(1), with(constr(closeCtx), 1, b(new byte[0]))),
                PlutusData.constr(1, PlutusData.integer(1), new PlutusData.ConstrData(0,
                        java.util.stream.Stream.concat(constr(closeCtx).fields().stream(), java.util.stream.Stream.of(I7)).toList())));
        for (PlutusData r : spend) {
            PlutusData base = r instanceof PlutusData.ConstrData c && c.constructorTag().intValue() == 1 ? close(LOVELACE) : post();
            same(withContextField(base, 1, r), false);
        }
    }

    @Test
    void otherPurposes_failOnBoth() {
        // The validator has mint and spend entrypoints only: any other script info fails on both, untraced.
        PlutusData base = close(LOVELACE);
        for (PlutusData info : java.util.List.of(
                PlutusData.constr(2, PlutusData.constr(1, b(POLICY))),                  // rewarding
                PlutusData.constr(3, PlutusData.integer(0), PlutusData.constr(0)),      // certifying
                PlutusData.constr(0, I7),                                               // minting, a policy that is not bytes
                PlutusData.constr(9))) {
            same(withContextField(base, 2, info), false);
        }
    }
}
