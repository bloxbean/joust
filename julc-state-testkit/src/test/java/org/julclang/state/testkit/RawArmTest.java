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
        // #253 r7 (2b): the prior's payment credential as both validators read it (AikenMigrationEvaluationTest's
        // credentialsOfEveryShape: "priorOk script, extra field" is accepted by both): a ScriptCredential with an extra field
        // is the prior; a key credential (with or without one), another tag, or a hash that is not bytes is not.
        PlutusData base = ctx.apply(prior, honest);
        java.util.function.Function<PlutusData, PlutusData> cred = c -> withInputCredential(base, 0, c);
        assertEquals(prior.toPlutusData(), RawArm.of(j, params, cred.apply(PlutusData.constr(1, PlutusData.bytes(ORACLE), PlutusData.integer(0))), null).migrated(),
                "a script credential with an extra field");
        assertEquals(0, RawArm.of(j, params, cred.apply(PlutusData.constr(1, PlutusData.bytes(ORACLE), PlutusData.integer(0))), null).migratedAt());
        assertNull(RawArm.of(j, params, cred.apply(PlutusData.constr(0, PlutusData.bytes(ORACLE))), null).migrated(), "a key credential");
        assertNull(RawArm.of(j, params, cred.apply(PlutusData.constr(0, PlutusData.bytes(ORACLE), PlutusData.integer(0))), null).migrated(),
                "a key credential with an extra field");
        assertNull(RawArm.of(j, params, cred.apply(PlutusData.constr(2, PlutusData.bytes(ORACLE))), null).migrated(), "another tag");
        assertNull(RawArm.of(j, params, cred.apply(PlutusData.constr(1, PlutusData.integer(7))), null).migrated(), "a hash that is not bytes");
        assertNull(RawArm.of(j, params, cred.apply(PlutusData.constr(1, PlutusData.bytes(GOV), PlutusData.integer(0))), null).migrated(),
                "another script, with an extra field");
    }

    /** {@code ctx} with input {@code at}'s resolved address's payment credential replaced by {@code credential}. */
    static PlutusData withInputCredential(PlutusData ctx, int at, PlutusData credential) {
        var sc = (PlutusData.ConstrData) ctx;
        var info = (PlutusData.ConstrData) sc.fields().get(0);
        var ins = new java.util.ArrayList<>(((PlutusData.ListData) info.fields().get(0)).items());
        var in = (PlutusData.ConstrData) ins.get(at);
        var out = (PlutusData.ConstrData) in.fields().get(1);
        var addr = (PlutusData.ConstrData) out.fields().get(0);
        var af = new java.util.ArrayList<>(addr.fields());
        af.set(0, credential);
        var of = new java.util.ArrayList<>(out.fields());
        of.set(0, new PlutusData.ConstrData(addr.constructorTag(), af));
        ins.set(at, new PlutusData.ConstrData(in.constructorTag(), List.of(in.fields().get(0), new PlutusData.ConstrData(out.constructorTag(), of))));
        var fs = new java.util.ArrayList<>(info.fields());
        fs.set(0, new PlutusData.ListData(ins));
        var scf = new java.util.ArrayList<>(sc.fields());
        scf.set(0, new PlutusData.ConstrData(info.constructorTag(), fs));
        return new PlutusData.ConstrData(sc.constructorTag(), scf);
    }

    @Test
    void aMigrate_selectsTheLastInputUnderTheSeed_inEitherOrder() throws Exception {
        // #253 r5 C192 (Codex's case: CounterV2's seed input duplicated): JuLC's spentOutput and Aiken's spent_output keep the
        // last input under the seed's out-ref; that input alone is validated and is the position, never an earlier copy.
        String d = """
                {"definitions": {"C.P": {"anyOf": [{"dataType": "constructor", "index": 0, "fields": [{"title": "previous", "dataType": "bytes"}]}]}},
                 "x-joust": {"params": {"$ref": "#/definitions/C.P"}, "creations": [
                   {"name": "migrate", "kind": "migrate", "redeemer": {"purpose": "mint", "index": 2},
                    "recipe": {"redeemerFields": ["seed"], "reads": [{"name": "old", "params": "previous", "index": 0}]}}],
                 "actions": [], "views": []}}
                """;
        var j = new ObjectMapper().readTree(d);
        PlutusData params = PlutusData.constr(0, PlutusData.bytes(ORACLE));
        var seed = new TxOutRef(new TxId(StateHarness.fill(32, 0x01)), BigInteger.ZERO);
        var other = new TxOutRef(new TxId(StateHarness.fill(32, 0x02)), BigInteger.ZERO);
        PlutusData s = PlutusData.constr(0, PlutusData.integer(3));
        TxOut honest = at(ORACLE, ORACLE, ORACLE_ID, s), elsewhere = at(GOV, ORACLE, ORACLE_ID, s);
        java.util.function.BiFunction<TxOut, TxOut, RawArm> arm = (first, last) -> RawArm.of(j, params, ScriptContextTestBuilder.minting(new PolicyId(OWN))
                .redeemer(PlutusData.constr(2, seed.toPlutusData()))
                .input(new TxInInfo(seed, first))
                .input(new TxInInfo(other, at(GOV, GOV, ID, s)))
                .input(new TxInInfo(seed, last)).buildPlutusData(), null);
        assertEquals(2, arm.apply(honest, honest).migratedAt(), "two honest copies: the last");
        assertEquals(seed.toPlutusData(), arm.apply(honest, honest).migrated());
        assertEquals(2, arm.apply(elsewhere, honest).migratedAt(), "an invalid first copy, a valid last");
        assertEquals(-1, arm.apply(honest, elsewhere).migratedAt(), "a valid first copy, an invalid last: no position");
        assertNull(arm.apply(honest, elsewhere).migrated());
    }

    @Test
    void theSharedState_isTheReferenceInputSharedStateSelects() throws Exception {
        // #253 r5 C196 (Codex's case: a decoy instance's state at the same script): JuLC's sharedState(tx, policy, instance)
        // and Aiken's objects.shared_state read the first reference input holding exactly one token of the instance the held
        // object names (Holding field 0; a creation: the redeemer's instance), at the state address. Another instance at the
        // same script, a quantity of 2, a second match, another script or a stake credential is never the position.
        String d = """
                {"x-joust": {"stakeSelf": false, "creations": [
                   {"name": "open", "kind": "ownedInit", "redeemer": {"purpose": "mint", "index": 2}, "recipe": {"shared": true, "redeemerFields": ["seed", "instance"]}}],
                 "actions": [{"name": "use", "redeemer": {"purpose": "spend", "index": 1}, "policies": {"shared": true}}], "views": []}}
                """;
        var j = new ObjectMapper().readTree(d);
        byte[] decoyId = StateHarness.fill(32, 0x99), objectId = StateHarness.fill(29, 0x4F);
        PlutusData state = PlutusData.constr(0, PlutusData.integer(7));
        PlutusData holding = PlutusData.constr(0, PlutusData.bytes(ID), PlutusData.integer(1));
        var objRef = new TxOutRef(new TxId(StateHarness.fill(32, 0x30)), BigInteger.ZERO);
        TxOut real = at(OWN, OWN, ID, state), decoy = at(OWN, OWN, decoyId, state), foreign = at(GOV, OWN, ID, state);
        Value two = Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(OWN), new TokenName(ID), BigInteger.TWO));
        TxOut twice = new TxOut(real.address(), two, real.datum(), Optional.empty());
        TxOut staked = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(OWN)), Optional.of(
                new org.julclang.ledger.StakingCredential.StakingHash(new Credential.ScriptCredential(new ScriptHash(OWN))))),
                real.value(), real.datum(), Optional.empty());
        java.util.function.Function<List<TxOut>, Integer> spend = refs -> {
            var b = ScriptContextTestBuilder.spending(objRef, holding).redeemer(PlutusData.constr(1))
                    .input(new TxInInfo(objRef, at(OWN, OWN, objectId, holding)));
            int n = 0;
            for (TxOut o : refs) b = b.referenceInput(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x40 + n++)), BigInteger.ZERO), o));
            return RawArm.of(j, null, b.buildPlutusData(), null).sharedAt();
        };
        assertEquals(1, spend.apply(List.of(decoy, real)), "another instance at the same script first");
        assertEquals(0, spend.apply(List.of(real, decoy)));
        assertEquals(-1, spend.apply(List.of(decoy)), "only another instance");
        assertEquals(1, spend.apply(List.of(twice, real)), "a quantity of 2 is skipped");
        assertEquals(-1, spend.apply(List.of(twice)), "a quantity of 2 alone");
        assertEquals(0, spend.apply(List.of(real, real)), "a duplicate match: the first");
        assertEquals(1, spend.apply(List.of(foreign, real)), "another script's copy is skipped");
        assertEquals(-1, spend.apply(List.of(staked)), "a stake credential on a contract without stakeSelf");
        var withStake = new ObjectMapper().readTree(d.replace("\"stakeSelf\": false", "\"stakeSelf\": true"));
        assertEquals(0, RawArm.of(withStake, null, ScriptContextTestBuilder.spending(objRef, holding).redeemer(PlutusData.constr(1))
                .input(new TxInInfo(objRef, at(OWN, OWN, objectId, holding)))
                .referenceInput(new TxInInfo(objRef, staked)).buildPlutusData(), null).sharedAt(), "staked to the own script under stakeSelf");
        // A creation: the instance its redeemer names.
        java.util.function.BiFunction<byte[], List<TxOut>, Integer> create = (named, refs) -> {
            var b = ScriptContextTestBuilder.minting(new PolicyId(OWN)).redeemer(PlutusData.constr(2, objRef.toPlutusData(), PlutusData.bytes(named)));
            int n = 0;
            for (TxOut o : refs) b = b.referenceInput(new TxInInfo(new TxOutRef(new TxId(StateHarness.fill(32, 0x50 + n++)), BigInteger.ZERO), o));
            return RawArm.of(j, null, b.buildPlutusData(), null).sharedAt();
        };
        assertEquals(1, create.apply(ID, List.of(decoy, real)));
        assertEquals(0, create.apply(decoyId, List.of(decoy, real)), "the instance the redeemer names");
        assertEquals(-1, create.apply(StateHarness.fill(28, 0x11), List.of(real)), "a name not of 32 bytes");
        assertEquals(1, create.apply(ID, List.of(twice, real, real)));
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

    /** A TxOut at {@code script} holding 2 ada and {@code tokens} (name, quantity pairs) of {@code policy}. */
    static TxOut holding(byte[] script, byte[] policy, PlutusData datum, Object... tokens) {
        Value v = Value.lovelace(BigInteger.valueOf(2_000_000));
        for (int i = 0; i < tokens.length; i += 2) {
            v = v.merge(Value.singleton(new PolicyId(policy), new TokenName((byte[]) tokens[i]), BigInteger.valueOf((Integer) tokens[i + 1])));
        }
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(script)), Optional.empty()), v,
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    /**
     * #245 r8 C233 (Codex): a read state is the reference input whose token map under the read's policy is exactly the
     * instance token, quantity 1 ({@code foreignState}, {@code reads.ak}): in resolution ({@link RawArm#readInput}, the
     * arm's reads) and in the position check ({@link RawArm#readAt}) alike. Quantity two, a second name of the policy, or
     * a decoy before the real one (that holds the instance with another name): none is the read; the real one after the
     * decoy is.
     */
    @Test
    void aReadState_isTheExactSingletonInstanceMap_inResolutionAndPosition() throws Exception {
        var d = new ObjectMapper().readTree(DESCRIPTION);
        PlutusData keeper = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(28, 0x01)));
        PlutusData state = PlutusData.constr(0, PlutusData.bytes(new byte[28]), keeper);
        PlutusData params = PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(ORACLE), PlutusData.bytes(ORACLE_ID)),
                PlutusData.constr(1, PlutusData.bytes(GOV)));
        PlutusData oracleState = PlutusData.constr(0, PlutusData.integer(5));
        var ownRef = new TxOutRef(new TxId(new byte[32]), BigInteger.ZERO);
        var decoyRef = new TxOutRef(new TxId(StateHarness.fill(32, 0x03)), BigInteger.ZERO);
        var readRef = new TxOutRef(new TxId(StateHarness.fill(32, 0x01)), BigInteger.ONE);
        PlutusData readOut = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x01)), PlutusData.integer(1));
        byte[] other = StateHarness.fill(5, 0x77);
        java.util.function.Function<TxOut[], PlutusData> ctx = refs -> {
            var b = ScriptContextTestBuilder.spending(ownRef, state).redeemer(PlutusData.constr(0)).input(new TxInInfo(ownRef, at(OWN, OWN, ID, state)));
            if (refs.length == 2) b = b.referenceInput(new TxInInfo(decoyRef, refs[0]));
            return b.referenceInput(new TxInInfo(readRef, refs[refs.length - 1])).output(at(OWN, OWN, ID, state)).buildPlutusData();
        };
        TxOut exact = holding(ORACLE, ORACLE, oracleState, ORACLE_ID, 1);
        var cases = new java.util.LinkedHashMap<String, TxOut>();
        cases.put("quantity two", holding(ORACLE, ORACLE, oracleState, ORACLE_ID, 2));
        cases.put("two names", holding(ORACLE, ORACLE, oracleState, ORACLE_ID, 1, other, 1));
        cases.put("two instance names", holding(ORACLE, ORACLE, oracleState, ORACLE_ID, 1, StateHarness.fill(32, 0x23), 1));
        PlutusData good = ctx.apply(new TxOut[]{exact});
        RawArm armGood = RawArm.of(d, params, good, null);
        assertEquals(List.of(readOut), armGood.reads(), "the exact singleton is the read");
        assertEquals(1, RawArm.readAt(good, 0, armGood), "and its position");
        for (var c : cases.entrySet()) {
            PlutusData bad = ctx.apply(new TxOut[]{c.getValue()});
            assertEquals(java.util.Collections.singletonList(null), RawArm.of(d, params, bad, null).reads(), c.getKey() + ": no read state");
            assertEquals(0, RawArm.readAt(bad, 0, armGood), c.getKey() + ": no read position (even for an arm that reads its out-ref)");
            // A decoy before the real one: the real one is the read, at its own position; the decoy's position is none.
            PlutusData decoyed = ctx.apply(new TxOut[]{c.getValue(), exact});
            RawArm arm = RawArm.of(d, params, decoyed, null);
            assertEquals(List.of(readOut), arm.reads(), c.getKey() + ": the decoy is passed over");
            assertEquals(1, RawArm.readAt(decoyed, 1, arm), c.getKey() + ": the real read's position");
            assertEquals(0, RawArm.readAt(decoyed, 0, arm), c.getKey() + ": the decoy's position is none");
        }
    }

    /**
     * #245 r8 C237 (Codex): a 29-byte 0x4B name is a keyed object's only in a contract with a keyed type. Beside the
     * instance token it is an ordinary fungible name in a fungible contract without one ("own state"), and a reserved kind
     * in a keyed contract (no own state); a 0x4F or 0x49 name is reserved in both.
     */
    @Test
    void a0x4BName_isReservedOnlyInAKeyedContract() {
        byte[] k = StateHarness.fill(29, 0x5C);
        k[0] = 0x4B;
        var fungible = new LedgerShape.Mintable(false, false, false, true);
        var keyedFungible = new LedgerShape.Mintable(false, false, true, true);
        var o = (PlutusData.ConstrData) holding(OWN, OWN, PlutusData.constr(0), ID, 1, k, 3).toPlutusData();
        assertEquals("own state", RawArm.ownTokenKind(o, OWN, fungible), "a fungible 0x4B name beside the instance");
        assertNull(RawArm.ownTokenKind(o, OWN, keyedFungible), "a keyed object's name beside the instance");
        assertNull(RawArm.ownTokenKind(o, OWN, LedgerShape.Mintable.NONE), "no fungible kind: no other name");
        for (int first : new int[]{0x4F, 0x49}) {
            byte[] r = StateHarness.fill(29, 0x5C);
            r[0] = (byte) first;
            var x = (PlutusData.ConstrData) holding(OWN, OWN, PlutusData.constr(0), ID, 1, r, 3).toPlutusData();
            assertNull(RawArm.ownTokenKind(x, OWN, fungible), Integer.toHexString(first) + " is reserved");
        }
        assertTrue(TokenNames.mintable(k, fungible) && !TokenNames.reserved(k, false));
        assertTrue(TokenNames.mintable(k, keyedFungible) && TokenNames.reserved(k, true), "a keyed contract mints it as a keyed object");
        assertFalse(TokenNames.mintable(k, LedgerShape.Mintable.NONE));
    }
}
