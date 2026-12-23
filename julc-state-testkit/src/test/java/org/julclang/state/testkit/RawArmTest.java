package org.julclang.state.testkit;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.core.PlutusData;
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
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #245 r4 C118-C120: the evaluated arm from a description, its params and the context: the reference input each read
 * resolves to (the read instance's address and token, never another reference input), the governors of authorizedBy (a
 * params field or a state field), the lists the arm reads, and the continuing output.
 */
class RawArmTest {
    static final byte[] OWN = StateHarness.fill(28, 0xD0), ORACLE = StateHarness.fill(28, 0xBB), GOV = StateHarness.fill(28, 0x6A);
    static final byte[] ID = StateHarness.fill(32, 0x11), ORACLE_ID = StateHarness.fill(32, 0x22), OV = StateHarness.fill(28, 0x7E);

    static final String DESCRIPTION = """
            {"definitions": {
               "C.Config": {"anyOf": [{"dataType": "constructor", "index": 0, "fields": [{"title": "oracle"}, {"title": "auditor"}]}]},
               "C.State": {"anyOf": [{"dataType": "constructor", "index": 0, "fields": [{"title": "owner"}, {"title": "keeper"}]}]}},
             "x-joust": {"params": {"$ref": "#/definitions/C.Config"}, "state": {"$ref": "#/definitions/C.State"},
               "creations": [], "views": [],
               "actions": [
                 {"name": "buy", "redeemer": {"purpose": "spend", "index": 0}, "policies": {"authorizedBy": ["params.auditor", "keeper"], "receives": true},
                  "returns": {"sends": false, "deposits": true}, "recipe": {"reads": [{"name": "price", "params": "oracle", "index": 0}]}}]}}
            """;

    static TxOut at(byte[] script, byte[] policy, byte[] token, PlutusData datum) {
        Value v = Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(policy), new TokenName(token), BigInteger.ONE));
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(script)), Optional.empty()), v,
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    @Test
    void aCreation_isOneOnlyWhenItReadsTheInstance_namedByItsRedeemer() throws Exception {
        // Review F48: an owned or keyed creation is a creation position only with recipe.shared and a redeemer field named
        // "instance" (its index); the batch arm is the description's intents.batch.
        String d = """
                {"x-joust": {"creations": [
                   {"name": "open", "kind": "ownedInit", "redeemer": {"purpose": "mint", "index": 2}, "recipe": {"shared": true, "redeemerFields": ["seed", "instance", "ctx"]}},
                   {"name": "mint", "kind": "ownedInit", "redeemer": {"purpose": "mint", "index": 3}, "recipe": {"shared": false, "redeemerFields": ["seed", "instance", "ctx"]}},
                   {"name": "cast", "kind": "keyedInit", "redeemer": {"purpose": "mint", "index": 4}, "recipe": {"shared": true, "redeemerFields": ["instance", "anchor"]}},
                   {"name": "init", "kind": "init", "redeemer": {"purpose": "mint", "index": 0}, "recipe": {"shared": true, "redeemerFields": ["seed", "instance"]}}],
                 "actions": [], "views": [], "intents": {"batch": {"index": 5}}}}
                """;
        var j = new ObjectMapper().readTree(d);
        java.util.function.Function<Integer, RawArm> mint = n -> RawArm.of(j, null,
                ScriptContextTestBuilder.minting(new PolicyId(OWN)).redeemer(PlutusData.constr(n)).buildPlutusData(), null);
        assertTrue(mint.apply(2).creation());
        assertEquals(1, mint.apply(2).instanceField());
        assertFalse(mint.apply(3).creation(), "recipe.shared false");
        assertEquals(-1, mint.apply(3).instanceField());
        assertEquals(0, mint.apply(4).instanceField());
        assertFalse(mint.apply(0).creation(), "an instance's init is no owned or keyed creation");
        var ref = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        PlutusData s = PlutusData.constr(0);
        assertTrue(RawArm.of(j, null, ScriptContextTestBuilder.spending(ref, s).redeemer(PlutusData.constr(5)).input(new TxInInfo(ref, at(OWN, OWN, ID, s)))
                .buildPlutusData(), null).batch());
        assertFalse(RawArm.of(j, null, ScriptContextTestBuilder.spending(ref, s).redeemer(PlutusData.constr(4)).input(new TxInInfo(ref, at(OWN, OWN, ID, s)))
                .buildPlutusData(), null).batch());
    }

    @Test
    void aMigrate_adoptsThePriorInstance_namedByItsSeed() throws Exception {
        // #253 (D12 class 2, a migrate's prior state): the seed's input, as JuLC's adopt reads it (priorOk): at the script
        // address of the previous version's policy (the params field the read names: bytes, as CounterV2's `previous`),
        // holding exactly one token of that policy, 32 bytes, quantity 1.
        String d = """
                {"definitions": {"C.P": {"anyOf": [{"dataType": "constructor", "index": 0, "fields": [{"title": "previous", "dataType": "bytes"}]}]}},
                 "x-joust": {"params": {"$ref": "#/definitions/C.P"}, "creations": [
                   {"name": "migrate", "kind": "migrate", "redeemer": {"purpose": "mint", "index": 2},
                    "recipe": {"redeemerFields": ["seed"], "reads": [{"name": "old", "params": "previous", "index": 0}]}}],
                 "actions": [], "views": []}}
                """;
        var j = new ObjectMapper().readTree(d);
        PlutusData params = PlutusData.constr(0, PlutusData.bytes(ORACLE));
        var prior = new TxOutRef(new TxId(StateHarness.fill(32, 0x01)), BigInteger.ZERO);
        var other = new TxOutRef(new TxId(StateHarness.fill(32, 0x02)), BigInteger.ZERO);
        PlutusData s = PlutusData.constr(0, PlutusData.integer(3));
        java.util.function.BiFunction<TxOutRef, TxOut, PlutusData> ctx = (seed, priorOut) -> ScriptContextTestBuilder.minting(new PolicyId(OWN))
                .redeemer(PlutusData.constr(2, seed.toPlutusData()))
                .input(new TxInInfo(prior, priorOut))
                .input(new TxInInfo(other, at(GOV, GOV, ID, s))).buildPlutusData();
        TxOut honest = at(ORACLE, ORACLE, ORACLE_ID, s);
        assertEquals(prior.toPlutusData(), RawArm.of(j, params, ctx.apply(prior, honest), null).migrated());
        assertNull(RawArm.of(j, params, ctx.apply(other, honest), null).migrated(), "a seed naming another input");
        assertNull(RawArm.of(j, params, ctx.apply(prior, at(GOV, ORACLE, ORACLE_ID, s)), null).migrated(), "the seed at another script");
        assertNull(RawArm.of(j, params, ctx.apply(prior, at(ORACLE, GOV, ORACLE_ID, s)), null).migrated(), "no token of the previous policy");
        assertNull(RawArm.of(j, params, ctx.apply(prior, at(ORACLE, ORACLE, StateHarness.fill(28, 0x22), s)), null).migrated(), "a 28-byte token");
        Value two = Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(ORACLE), new TokenName(ORACLE_ID), BigInteger.TWO));
        assertNull(RawArm.of(j, params, ctx.apply(prior, new TxOut(honest.address(), two, honest.datum(), Optional.empty())), null).migrated(),
                "quantity 2");
        Value pair = honest.value().merge(Value.singleton(new PolicyId(ORACLE), new TokenName(ID), BigInteger.ONE));
        assertNull(RawArm.of(j, params, ctx.apply(prior, new TxOut(honest.address(), pair, honest.datum(), Optional.empty())), null).migrated(),
                "two tokens of the previous policy");
        assertNull(RawArm.of(j, PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(ORACLE), PlutusData.bytes(ORACLE_ID))),
                ctx.apply(prior, honest), null).migrated(), "a params field that is not a policy's bytes");
    }

    @Test
    void theContinuingOutput_holdsTheSpentInstancesOwnToken_inEitherOrder() throws Exception {
        // #245 r5 C124 (Codex's case: a second instance under the own policy, at the own address): the continuing output is
        // effects.index_with's, the unique output holding the spent input's own instance name; another instance's output,
        // before or after it, is never taken, and two holders (or one elsewhere) resolve to none.
        var d = new ObjectMapper().readTree(DESCRIPTION);
        byte[] other = StateHarness.fill(32, 0x12);
        PlutusData state = PlutusData.constr(0, PlutusData.bytes(new byte[28]), PlutusData.constr(0, PlutusData.bytes(new byte[28])));
        var ownRef = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        java.util.function.Function<List<TxOut>, Integer> continuing = outs -> {
            var b = ScriptContextTestBuilder.spending(ownRef, state).redeemer(PlutusData.constr(0))
                    .input(new TxInInfo(ownRef, at(OWN, OWN, ID, state)));
            for (TxOut o : outs) b = b.output(o);
            return RawArm.of(d, null, b.buildPlutusData(), OV).continuing();
        };
        assertEquals(0, continuing.apply(List.of(at(OWN, OWN, ID, state), at(OWN, OWN, other, state))));
        assertEquals(1, continuing.apply(List.of(at(OWN, OWN, other, state), at(OWN, OWN, ID, state))));
        assertEquals(-1, continuing.apply(List.of(at(OWN, OWN, other, state))), "only another instance's output");
        assertEquals(-1, continuing.apply(List.of(at(OWN, OWN, ID, state), at(OWN, OWN, ID, state))), "two holders");
        assertEquals(-1, continuing.apply(List.of(at(OWN, OWN, ID, state), at(GOV, OWN, ID, state))), "a holder elsewhere counts as two");
    }

    @Test
    void theArm_readsItsInstance_andItsGovernors() throws Exception {
        var d = new ObjectMapper().readTree(DESCRIPTION);
        PlutusData keeper = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(28, 0x01)));
        PlutusData auditor = PlutusData.constr(1, PlutusData.bytes(GOV));
        PlutusData state = PlutusData.constr(0, PlutusData.bytes(new byte[28]), keeper);
        PlutusData params = PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(ORACLE), PlutusData.bytes(ORACLE_ID)), auditor);
        var ownRef = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        var decoyRef = new TxOutRef(new TxId(StateHarness.fill(32, 0x03)), BigInteger.ZERO);
        var readRef = new TxOutRef(new TxId(StateHarness.fill(32, 0x01)), BigInteger.ONE);
        PlutusData oracleState = PlutusData.constr(0, PlutusData.integer(5));
        PlutusData ctx = ScriptContextTestBuilder.spending(ownRef, state).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(ownRef, at(OWN, OWN, ID, state)))
                // A decoy first: at the oracle's address, another token; then the instance's.
                .referenceInput(new TxInInfo(decoyRef, at(ORACLE, ORACLE, StateHarness.fill(32, 0x99), oracleState)))
                .referenceInput(new TxInInfo(readRef, at(ORACLE, ORACLE, ORACLE_ID, oracleState)))
                .output(at(GOV, GOV, ID, state)).output(at(OWN, OWN, ID, state)).buildPlutusData();
        var arm = RawArm.of(d, params, ctx, OV);
        assertEquals("spend0", arm.word());
        assertEquals(List.of(PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x01)), PlutusData.integer(1))), arm.reads());
        assertEquals(List.of(auditor, keeper), arm.governors());
        assertEquals(PlutusData.constr(1, PlutusData.bytes(OV)), arm.outputVerifier());
        assertTrue(arm.receives() && arm.depositsOut() && !arm.sends() && arm.readsRegistry());
        assertEquals(1, arm.continuing(), "the output at the own address holding the instance");
        // Another redeemer constructor: an arm the description does not list reads nothing.
        PlutusData other = ScriptContextTestBuilder.spending(ownRef, state).redeemer(PlutusData.constr(4))
                .input(new TxInInfo(ownRef, at(OWN, OWN, ID, state))).buildPlutusData();
        var none = RawArm.of(d, params, other, null);
        assertEquals("spend4", none.word());
        assertEquals(List.of(), none.reads());
        assertEquals(List.of(), none.governors());
        assertFalse(none.readsRegistry());
        // No reference input holds the instance: the read resolves to nothing (null), never to the decoy.
        PlutusData missing = ScriptContextTestBuilder.spending(ownRef, state).redeemer(PlutusData.constr(0))
                .input(new TxInInfo(ownRef, at(OWN, OWN, ID, state)))
                .referenceInput(new TxInInfo(decoyRef, at(ORACLE, ORACLE, StateHarness.fill(32, 0x99), oracleState))).buildPlutusData();
        assertEquals(java.util.Collections.singletonList(null), RawArm.of(d, params, missing, null).reads());
    }
}
