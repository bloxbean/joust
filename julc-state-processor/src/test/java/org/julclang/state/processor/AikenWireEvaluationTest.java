package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.Address;
import org.julclang.ledger.Credential;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.ScriptHash;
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
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2, the wire walk evaluated: the Payee fixture (an Address in the params, the state and a redeemer; Pairs in
 * the state) built by both backends and run on the same contexts. Every address form (enterprise, staked by hash, staked
 * by pointer, script) is accepted alike, a map update is accepted alike, and a continuing datum with another address,
 * or one out of shape, is refused alike.
 */
class AikenWireEvaluationTest {

    static final byte[] OWNER = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] K = AikenEvaluationOrderTest.fill(28, 0x3B);
    static final byte[] POLICY = AikenEvaluationOrderTest.POLICY;
    static final byte[] ID = AikenEvaluationOrderTest.ID;
    static final TxOutRef OWN = AikenEvaluationOrderTest.OWN;
    static final long IN = 10_000_000;

    static Program julc;
    static Program aiken;

    @BeforeAll
    static void build() throws Exception {
        var built = AikenBackendEndToEndTest.build("payee", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.PayeeValidator");
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/payee/Payee.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Payee.java", java)), List.of("-Ajoust.traces=true"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.PayeeValidator");
    }

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    static PlutusData key(byte[] h) {
        return PlutusData.constr(0, b(h));
    }

    static final PlutusData NONE = PlutusData.constr(1);

    static PlutusData some(PlutusData x) {
        return PlutusData.constr(0, x);
    }

    static final PlutusData ENTERPRISE = PlutusData.constr(0, key(K), NONE);
    static final PlutusData STAKED = PlutusData.constr(0, key(K), some(PlutusData.constr(0, key(OWNER))));
    static final PlutusData POINTER = PlutusData.constr(0, key(K), some(PlutusData.constr(1, i(42), i(3), i(1))));
    static final PlutusData SCRIPT = PlutusData.constr(0, PlutusData.constr(1, b(K)), some(PlutusData.constr(0, PlutusData.constr(1, b(OWNER)))));
    static final PlutusData PARAMS = PlutusData.constr(0, STAKED, i(100));

    static PlutusData credits(long... kv) {
        var pairs = new PlutusData.Pair[kv.length / 2];
        for (int j = 0; j < pairs.length; j++) {
            byte[] who = AikenEvaluationOrderTest.fill(28, (int) kv[2 * j]);
            pairs[j] = new PlutusData.Pair(b(who), i(kv[2 * j + 1]));
        }
        return PlutusData.map(pairs);
    }

    static PlutusData state(PlutusData to, PlutusData credits) {
        return PlutusData.constr(0, b(OWNER), to, credits);
    }

    static TxOut stateOut(PlutusData datum) {
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(IN)).merge(Value.singleton(new PolicyId(POLICY), new TokenName(ID), BigInteger.ONE)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    static PlutusData spend(PlutusData before, PlutusData call, PlutusData after) {
        return ScriptContextTestBuilder.spending(OWN, before).redeemer(call)
                .input(new TxInInfo(OWN, stateOut(before)))
                .output(stateOut(after))
                .signer(new PubKeyHash(OWNER))
                .buildPlutusData();
    }

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = ValidatorTest.evaluate(julc, PARAMS, ctx), a = ValidatorTest.evaluate(aiken, PARAMS, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    @Test
    void redirect_toEveryAddressForm_isAcceptedAlike() {
        PlutusData before = state(ENTERPRISE, credits());
        for (PlutusData to : List.of(ENTERPRISE, STAKED, POINTER, SCRIPT)) {
            same(spend(before, PlutusData.constr(0, to), state(to, credits())), true);
        }
    }

    @Test
    void redirect_continuingWithAnotherAddress_isRefusedAlike() {
        PlutusData before = state(ENTERPRISE, credits());
        same(spend(before, PlutusData.constr(0, STAKED), state(POINTER, credits())), false);
        // A stake part out of shape (Some with an unknown constructor) in the redeemer.
        PlutusData bad = PlutusData.constr(0, key(K), some(PlutusData.constr(2, i(1))));
        same(spend(before, PlutusData.constr(0, bad), state(bad, credits())), false);
    }

    @Test
    void credit_updatesTheMapAlike() {
        PlutusData before = state(STAKED, credits(0x11, 5, 0x22, 7));
        byte[] who = AikenEvaluationOrderTest.fill(28, 0x22);
        // JulcMap's update moves the key to the front (delete, then insert).
        same(spend(before, PlutusData.constr(1, b(who), i(9)), state(STAKED, credits(0x22, 9, 0x11, 5))), true);
        same(spend(before, PlutusData.constr(1, b(who), i(9)), state(STAKED, credits(0x11, 5, 0x22, 9))), false);
        same(spend(before, PlutusData.constr(1, b(who), i(101)), state(STAKED, credits(0x22, 101, 0x11, 5))), false);
    }
}
