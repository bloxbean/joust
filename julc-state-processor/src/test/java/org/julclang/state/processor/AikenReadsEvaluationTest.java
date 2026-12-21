package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.ScriptHash;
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
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2, @Reads evaluated (ADR-0011 D2, I39): the Reader fixture built by both backends and run on the same script
 * contexts, with Feed's instance as a reference input. The same verdict and traces: a good read, no reference input, the
 * token of another instance, another script address, a datum with another field count or constructor, a read state
 * that fails the transition's require, and that require before a False check (I8 order).
 */
class AikenReadsEvaluationTest {

    static final byte[] FEED = AikenEvaluationOrderTest.fill(28, 0xFE);
    static final byte[] FEED_ID = AikenEvaluationOrderTest.fill(32, 0xF1);
    static final byte[] POLICY = AikenEvaluationOrderTest.POLICY;
    static final byte[] ID = AikenEvaluationOrderTest.ID;
    static final TxOutRef OWN = AikenEvaluationOrderTest.OWN;
    static final TxOutRef FEED_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0xAB)), BigInteger.ONE);
    static final long IN = 5_000_000;

    static Program julc;
    static Program aiken;

    @BeforeAll
    static void build() throws Exception {
        var built = AikenBackendEndToEndTest.buildWith("reader", true, "feed");
        assertTrue(built.result().success(), built.result().errors().toString());
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.ReaderValidator");
        var sources = List.of(
                AikenTestSupport.source("t/aiken/Reader.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/reader/Reader.java.txt"), null)),
                AikenTestSupport.source("t/aiken/Feed.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/feed/Feed.java.txt"), null)));
        var r = AikenTestSupport.compile(sources, List.of("-Ajoust.traces=true"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.ReaderValidator");
    }

    static PlutusData fi(byte[] policy, byte[] instance) {
        return PlutusData.constr(0, PlutusData.bytes(policy), PlutusData.bytes(instance));
    }

    static final PlutusData PARAMS = PlutusData.constr(0, fi(FEED, FEED_ID));

    static PlutusData state(long last) {
        return PlutusData.constr(0, PlutusData.integer(last), fi(FEED, FEED_ID));
    }

    static PlutusData feedState(long price) {
        return PlutusData.constr(0, PlutusData.bytes(AikenEvaluationOrderTest.fill(28, 0x0A)), PlutusData.integer(price));
    }

    static TxOut at(byte[] script, byte[] token, byte[] name, PlutusData datum) {
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(script)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(IN)).merge(Value.singleton(new PolicyId(token), new TokenName(name), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    /** peek, with {@code feed} as the reference input (none: null), continuing with {@code last}. */
    static PlutusData peek(TxOut feed, long last) {
        PlutusData s = state(0);
        var sb = ScriptContextTestBuilder.spending(OWN, s).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(OWN, at(POLICY, POLICY, ID, s))).output(at(POLICY, POLICY, ID, state(last)));
        if (feed != null) sb.referenceInput(new TxInInfo(FEED_REF, feed));
        return sb.buildPlutusData();
    }

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = ValidatorTest.evaluate(julc, PARAMS, ctx), a = ValidatorTest.evaluate(aiken, PARAMS, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does");
        return j;
    }

    @Test
    void aGoodRead_isAccepted() {
        same(peek(at(FEED, FEED, FEED_ID, feedState(42)), 42), true);
    }

    @Test
    void aMissingOrWrongReferenceInput_failsAlike() {
        same(peek(null, 42), false);
        same(peek(at(FEED, FEED, AikenEvaluationOrderTest.fill(32, 0xF2), feedState(42)), 42), false);   // another instance
        same(peek(at(POLICY, FEED, FEED_ID, feedState(42)), 42), false);                               // another address
        same(peek(at(FEED, FEED, FEED_ID, PlutusData.constr(0, PlutusData.integer(42))), 42), false); // one field
        same(peek(at(FEED, FEED, FEED_ID, PlutusData.constr(1, PlutusData.bytes(new byte[28]), PlutusData.integer(42))), 42), false);
    }

    @Test
    void aReadStateWithFieldsOfAnotherType_failsAlike() {
        // Raw data (ADR-0026 M2, #236 M1): the read state's fields are decoded where they are read, by both backends.
        PlutusData bytesPrice = PlutusData.constr(0, PlutusData.bytes(new byte[28]), PlutusData.bytes(new byte[]{1}));
        same(peek(at(FEED, FEED, FEED_ID, bytesPrice), 42), false);
        // A field nobody reads (publisher, an Int): JuLC accepts and Aiken's expect refuses. That waits on the dsl's #236
        // M1 fix (the transition deciding on the read state's data, #read:).
        PlutusData listDatum = PlutusData.list(PlutusData.integer(1), PlutusData.integer(42));
        same(peek(at(FEED, FEED, FEED_ID, listDatum), 42), false);
    }

    @Test
    void c26_aReadStateWithAnUnreadFieldOfAnotherKind_isRefusedFirstByItsTypedDecode() {
        // Codex C26 (ADR-0026 r8's crossed class-2 exception, read states): the publisher, never read, holds an Int, and
        // the price is 0. Aiken's typed decode of the Feed state fails untraced; JuLC reads only the price and traces its
        // require. The well-typed control (feedState(0)) traces the require on both, below.
        PlutusData ctx = peek(at(FEED, FEED, FEED_ID, PlutusData.constr(0, PlutusData.integer(1), PlutusData.integer(0))), 7);
        EvalResult j = ValidatorTest.evaluate(julc, PARAMS, ctx), a = ValidatorTest.evaluate(aiken, PARAMS, ctx);
        assertTrue(!j.isSuccess() && j.traces().contains("a positive price"), "JuLC: " + j);
        assertTrue(!a.isSuccess() && a.traces().isEmpty(), "Aiken refuses first, untraced: " + a);
        EvalResult control = same(peek(at(FEED, FEED, FEED_ID, feedState(0)), 7), false);
        assertTrue(control.traces().contains("a positive price"), control.traces().toString());
    }

    @Test
    void aReadStateTheTransitionRefuses_tracesItsRequire_evenBeforeAFalseCheck() {
        EvalResult j = same(peek(at(FEED, FEED, FEED_ID, feedState(0)), 7), false);
        assertTrue(j.traces().contains("a positive price"), j.traces().toString());
    }

    @Test
    void aWrongContinuingState_isRefused() {
        EvalResult j = same(peek(at(FEED, FEED, FEED_ID, feedState(42)), 41), false);
        assertTrue(j.traces().contains("Peek: continues"), j.traces().toString());
    }
}
