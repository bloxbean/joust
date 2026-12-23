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
 * #262 C317, V1006: the D12 classifier every rule 8 gate shares ({@link RawContextsD12#position}, m3c's exact-position
 * classifier) decides by the evaluated arm's actual positions, never by shape. Codex's negative cases: a read state's UTxO
 * under the wrong policy, of the wrong instance, at a key address, or a later matching input; an arm without a read;
 * another instance's intent on the batch; and an instance token of another policy at the own address (V1006: the token's
 * policy must be the own script's). Each beside its positive control.
 */
class RawContextsD12Test {
    static final byte[] OWN = StateHarness.fill(28, 0xD0), ORACLE = StateHarness.fill(28, 0xBB), GOV = StateHarness.fill(28, 0x6A);
    static final byte[] ID = StateHarness.fill(32, 0x11), ORACLE_ID = StateHarness.fill(32, 0x22), OTHER_ID = StateHarness.fill(32, 0x33);

    /** An arm reading one state (the params' {@code oracle}), an arm reading none, an owned call reading the shared state, the batch. */
    static final String DESCRIPTION = """
            {"definitions": {
               "C.Config": {"anyOf": [{"dataType": "constructor", "index": 0, "fields": [{"title": "oracle"}]}]}},
             "x-joust": {"params": {"$ref": "#/definitions/C.Config"},
               "creations": [], "views": [],
               "actions": [
                 {"name": "buy", "redeemer": {"purpose": "spend", "index": 0}, "recipe": {"reads": [{"name": "price", "params": "oracle", "index": 0}]}},
                 {"name": "plain", "redeemer": {"purpose": "spend", "index": 1}, "recipe": {}},
                 {"name": "use", "redeemer": {"purpose": "spend", "index": 2}, "policies": {"shared": true}, "recipe": {}}],
               "intents": {"batch": {"index": 5}}}}
            """;
    static final PlutusData PARAMS = PlutusData.constr(0, PlutusData.constr(0, PlutusData.bytes(ORACLE), PlutusData.bytes(ORACLE_ID)));

    static TxOut at(Credential payment, byte[] policy, byte[] token, PlutusData datum) {
        Value v = Value.lovelace(BigInteger.valueOf(2_000_000)).merge(Value.singleton(new PolicyId(policy), new TokenName(token), BigInteger.ONE));
        return new TxOut(new Address(payment, Optional.empty()), v, new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    static TxOut at(byte[] script, byte[] policy, byte[] token, PlutusData datum) {
        return at(new Credential.ScriptCredential(new ScriptHash(script)), policy, token, datum);
    }

    static TxOutRef ref(int b, int i) {
        return new TxOutRef(new TxId(StateHarness.fill(32, b)), BigInteger.valueOf(i));
    }

    static RawContexts.Variant datum(String list, int at) {
        return new RawContexts.Variant(list, list + " " + at + ": resolved datum tag 3", (c, k) -> c);
    }

    /** The index of the input (field 0) or reference input (field 1) {@code ref} in {@code ctx}. */
    static int indexOf(PlutusData ctx, int field, TxOutRef ref) {
        var info = (PlutusData.ConstrData) ((PlutusData.ConstrData) ctx).fields().get(0);
        var xs = ((PlutusData.ListData) info.fields().get(field)).items();
        for (int i = 0; i < xs.size(); i++) if (((PlutusData.ConstrData) xs.get(i)).fields().get(0).equals(ref.toPlutusData())) return i;
        throw new AssertionError("no " + ref);
    }

    static String klass(RawContexts.Variant v, PlutusData ctx, RawArm arm) {
        var p = RawContextsD12.position(v, ctx, arm);
        return p == null ? null : p.klass() + " " + p.description();
    }

    @Test
    void aReadState_isClass12_onlyAtTheReadsOwnUtxo() throws Exception {
        var d = new ObjectMapper().readTree(DESCRIPTION);
        PlutusData s = PlutusData.constr(0, PlutusData.integer(1)), o = PlutusData.constr(0, PlutusData.integer(5));
        TxOutRef own = ref(0x00, 0), wrongInstance = ref(0x01, 0), read = ref(0x02, 0), keyAddress = ref(0x03, 0), wrongPolicy = ref(0x04, 0),
                later = ref(0x05, 0);
        java.util.function.IntFunction<PlutusData> ctx = redeemer -> ScriptContextTestBuilder.spending(own, s).redeemer(PlutusData.constr(redeemer))
                .input(new TxInInfo(own, at(OWN, OWN, ID, s)))
                .referenceInput(new TxInInfo(wrongInstance, at(ORACLE, ORACLE, OTHER_ID, o)))   // the oracle's address, another instance
                .referenceInput(new TxInInfo(read, at(ORACLE, ORACLE, ORACLE_ID, o)))            // the read state's UTxO
                .referenceInput(new TxInInfo(keyAddress, at(new Credential.PubKeyCredential(new org.julclang.ledger.PubKeyHash(ORACLE)),
                        ORACLE, ORACLE_ID, o)))                                                     // the token, at a key address
                .referenceInput(new TxInInfo(wrongPolicy, at(ORACLE, GOV, ORACLE_ID, o)))       // the id under another policy
                .referenceInput(new TxInInfo(later, at(ORACLE, ORACLE, ORACLE_ID, o)))          // a later matching input
                .buildPlutusData();
        PlutusData c = ctx.apply(0);
        var arm = RawArm.of(d, PARAMS, c, null);
        assertEquals(List.of(read.toPlutusData()), arm.reads(), "the read resolves to the first matching UTxO");
        var p = RawContextsD12.position(datum("reference inputs", indexOf(c, 1, read)), c, arm);
        assertEquals("1/2", p.klass());
        assertEquals("#read:spend0.1", p.entryKey());
        for (TxOutRef x : List.of(wrongInstance, keyAddress, wrongPolicy, later)) {
            assertNull(klass(datum("reference inputs", indexOf(c, 1, x)), c, arm), "no read selects " + x);
        }
        // An arm without a read (plain), and an arm the description does not list: no reference datum has a position.
        PlutusData plain = ctx.apply(1), unlisted = ctx.apply(7);
        assertNull(klass(datum("reference inputs", indexOf(plain, 1, read)), plain, RawArm.of(d, PARAMS, plain, null)));
        assertNull(klass(datum("reference inputs", indexOf(unlisted, 1, read)), unlisted, RawArm.of(d, PARAMS, unlisted, null)));
        // Without the arm (no word), nothing.
        assertNull(RawContextsD12.position(datum("reference inputs", indexOf(c, 1, read)), c, null));
        // The own input's datum: class 2 on each of these arms.
        for (PlutusData x : List.of(c, plain, unlisted)) {
            assertEquals("2 D12 class 2: the own state's typed decode", klass(datum("inputs", indexOf(x, 0, own)), x, RawArm.of(d, PARAMS, x, null)));
        }
    }

    @Test
    void anotherInputAtTheOwnAddress_hasNoPosition_unlessTheArmSelectsIt() throws Exception {
        var d = new ObjectMapper().readTree(DESCRIPTION);
        PlutusData s = PlutusData.constr(0, PlutusData.integer(1));
        TxOutRef own = ref(0x00, 0), sibling = ref(0x01, 0);
        PlutusData c = ScriptContextTestBuilder.spending(own, s).redeemer(PlutusData.constr(1))
                .input(new TxInInfo(own, at(OWN, OWN, ID, s)))
                .input(new TxInInfo(sibling, at(OWN, OWN, OTHER_ID, s)))   // a later input at the own address with an own instance token
                .buildPlutusData();
        var arm = RawArm.of(d, PARAMS, c, null);
        assertNotNull(klass(datum("inputs", indexOf(c, 0, own)), c, arm));
        assertNull(klass(datum("inputs", indexOf(c, 0, sibling)), c, arm), "a later matching input is not the spent one");
        // RawContextsExtra's spent-datum edit is the own state's too.
        var inner = new RawContexts.Variant("inputs", "inputs " + indexOf(c, 0, own) + ": resolved datum inner constructor 1", (x, k) -> x);
        assertEquals("2 D12 class 2: the own state's typed decode", klass(inner, c, arm));
    }

    @Test
    void anIntentOnTheBatch_isClass2_onlyForTheBatchedInstance_underTheOwnPolicy() throws Exception {
        var d = new ObjectMapper().readTree(DESCRIPTION);
        PlutusData s = PlutusData.constr(0, PlutusData.integer(1));
        byte[] intentToken = new byte[29];
        intentToken[0] = 0x49;
        TxOutRef own = ref(0x00, 0), mine = ref(0x01, 0), anothers = ref(0x02, 0), foreign = ref(0x03, 0);
        PlutusData c = ScriptContextTestBuilder.spending(own, s).redeemer(PlutusData.constr(5))
                .input(new TxInInfo(own, at(OWN, OWN, ID, s)))
                .input(new TxInInfo(mine, at(OWN, OWN, intentToken, PlutusData.constr(0, PlutusData.bytes(ID)))))
                .input(new TxInInfo(anothers, at(OWN, OWN, intentToken, PlutusData.constr(0, PlutusData.bytes(OTHER_ID)))))   // another instance's intent
                .input(new TxInInfo(foreign, at(OWN, GOV, intentToken, PlutusData.constr(0, PlutusData.bytes(ID)))))         // the token under another policy
                .buildPlutusData();
        var arm = RawArm.of(d, PARAMS, c, null);
        assertTrue(arm.batch());
        assertEquals("2 D12 class 2: an intent on the batch (M3)", klass(datum("inputs", indexOf(c, 0, mine)), c, arm));
        assertNull(klass(datum("inputs", indexOf(c, 0, anothers)), c, arm), "another instance's intent");
        assertNull(klass(datum("inputs", indexOf(c, 0, foreign)), c, arm), "an intent token of another policy");
        // The same inputs on an arm that is not the batch: no intent position.
        PlutusData plain = ScriptContextTestBuilder.spending(own, s).redeemer(PlutusData.constr(1))
                .input(new TxInInfo(own, at(OWN, OWN, ID, s)))
                .input(new TxInInfo(mine, at(OWN, OWN, intentToken, PlutusData.constr(0, PlutusData.bytes(ID))))).buildPlutusData();
        assertNull(klass(datum("inputs", indexOf(plain, 0, mine)), plain, RawArm.of(d, PARAMS, plain, null)));
    }

    @Test
    void theSharedState_isClass2_onlyWithTheOwnPolicysInstanceToken() throws Exception {
        // V1006: holding "an instance token" is not enough: the token's policy must be the own script's (the script credential
        // of the spent input's address), and the reference input must be at that address.
        var d = new ObjectMapper().readTree(DESCRIPTION);
        PlutusData s = PlutusData.constr(0, PlutusData.integer(1));
        TxOutRef own = ref(0x00, 0), shared = ref(0x01, 0), foreignToken = ref(0x02, 0), elsewhere = ref(0x03, 0);
        PlutusData c = ScriptContextTestBuilder.spending(own, s).redeemer(PlutusData.constr(2))
                .input(new TxInInfo(own, at(OWN, OWN, StateHarness.fill(29, 0x4F), s)))
                .referenceInput(new TxInInfo(shared, at(OWN, OWN, ID, s)))
                .referenceInput(new TxInInfo(foreignToken, at(OWN, GOV, ID, s)))   // at the own address, a 32-byte token of another policy
                .referenceInput(new TxInInfo(elsewhere, at(GOV, OWN, ID, s)))      // the own token at another script's address
                .buildPlutusData();
        var arm = RawArm.of(d, PARAMS, c, null);
        assertTrue(arm.shared());
        assertEquals("2 D12 class 2: an owned call's shared state (M3)", klass(datum("reference inputs", indexOf(c, 1, shared)), c, arm));
        assertNull(klass(datum("reference inputs", indexOf(c, 1, foreignToken)), c, arm), "a token of another policy");
        assertNull(klass(datum("reference inputs", indexOf(c, 1, elsewhere)), c, arm), "at another address");
    }

    /** A context of purpose {@code tag} (fields {@code args}) whose redeemer is {@code redeemer}, with an empty transaction. */
    static PlutusData purpose(int tag, PlutusData redeemer, PlutusData... args) {
        var fields = new java.util.ArrayList<PlutusData>();
        for (int i = 0; i < 16; i++) fields.add(i == 12 ? PlutusData.map() : PlutusData.list());
        return PlutusData.constr(0, PlutusData.constr(0, fields.toArray(PlutusData[]::new)), redeemer, PlutusData.constr(tag, args));
    }

    @Test
    void class4_isThePurposesArgument_whateverTheRedeemer() {
        // MapVotes (M4): a quorum-governed purpose's redeemer is the approvals list, no constructor: its arm has no word, and
        // class 4 still names the purpose's argument, and only that field.
        PlutusData approvals = PlutusData.list(PlutusData.bytes(GOV));
        PlutusData cert = purpose(3, approvals, PlutusData.integer(0), PlutusData.constr(0)), vote = purpose(4, approvals, PlutusData.constr(0)),
                prop = purpose(5, PlutusData.integer(7), PlutusData.integer(0), PlutusData.constr(0));
        for (PlutusData c : List.of(cert, vote, prop)) {
            var arm = RawArm.of(null, null, c, null);
            assertNull(arm.word());
            int tag = ((PlutusData.ConstrData) ((PlutusData.ConstrData) c).fields().get(2)).constructorTag().intValueExact();
            int argument = tag == 4 ? 0 : 1;
            var p = RawContextsD12.position(new RawContexts.Variant("script info", "script info (purpose " + tag + "): field " + argument
                    + " with a field more", (x, k) -> x), c, arm);
            assertEquals("4", p.klass());
            assertEquals(RawArm.WORDS.get(tag), p.word());
            if (tag != 4) {
                assertNull(RawContextsD12.position(new RawContexts.Variant("script info", "script info (purpose " + tag + "): field 0 with a field more",
                        (x, k) -> x), c, arm), "the purpose's index is no argument");
            }
            // No datum or registry position without a word, and nothing without an arm.
            assertNull(RawContextsD12.position(datum("inputs", 0), c, arm));
            assertNull(RawContextsD12.position(new RawContexts.Variant("script info", "script info (purpose " + tag + "): field " + argument
                    + " with a field more", (x, k) -> x), c, null));
        }
        // The edit's purpose must be the context's.
        assertNull(RawContextsD12.position(new RawContexts.Variant("script info", "script info (purpose 5): field 1 with a field more", (x, k) -> x),
                cert, RawArm.of(null, null, cert, null)));
    }

    /**
     * The coordinator's check on #262 r2: a word-less arm (a quorum handler's approvals redeemer) changes only the arm lookup,
     * never class 4's positions. They stay D12's exactly, resolved from the context: the script info's argument (Publishing
     * and Proposing field 1, Voting field 0) and this voter's entry in the votes map. A neighbouring position is not
     * admitted: another voter's action ids, the purpose's index, an edit under another purpose's name, an edit of another
     * shape at the argument, a redeemer edit.
     */
    @Test
    void class4WithoutAWord_isExactlyD12sPositions_neverANeighbour() {
        PlutusData approvals = PlutusData.list(PlutusData.bytes(GOV));
        PlutusData me = PlutusData.constr(1, PlutusData.bytes(OWN)), other = PlutusData.constr(1, PlutusData.bytes(ORACLE));
        PlutusData action = PlutusData.constr(0, PlutusData.bytes(StateHarness.fill(32, 0x77)), PlutusData.integer(0));
        PlutusData ballot = PlutusData.map(new PlutusData.Pair(action, PlutusData.constr(1)));
        var fields = new java.util.ArrayList<PlutusData>();
        for (int i = 0; i < 16; i++) fields.add(i == 12 ? PlutusData.map(new PlutusData.Pair(other, ballot), new PlutusData.Pair(me, ballot)) : PlutusData.list());
        PlutusData vote = PlutusData.constr(0, PlutusData.constr(0, fields.toArray(PlutusData[]::new)), approvals, PlutusData.constr(4, me));
        var arm = RawArm.of(null, null, vote, null);
        assertNull(arm.word(), "a quorum handler's approvals: no constructor, no word");
        java.util.function.BiFunction<String, String, RawI8.Position> at = (list, name) ->
                RawContextsD12.position(new RawContexts.Variant(list, name, (x, k) -> x), vote, arm);
        // This voter (entry 1 of the votes map) and the Voting argument: class 4.
        assertEquals("4", at.apply("votes", "voter 1's action id 0 with a field more").klass());
        assertEquals("4", at.apply("script info", "script info (purpose 4): field 0 with a field more").klass());
        // Neighbours: another voter's entry, a field the Voting purpose does not have, another purpose's argument, another
        // shape of edit at the argument, a redeemer edit, a datum edit.
        assertNull(at.apply("votes", "voter 0's action id 0 with a field more"), "another voter's action ids");
        assertNull(at.apply("script info", "script info (purpose 4): field 1 with a field more"), "outside the Voting purpose's value");
        assertNull(at.apply("script info", "script info (purpose 3): field 1 with a field more"), "another purpose's argument");
        assertNull(at.apply("script info", "script info (purpose 4): field 0 replaced by an integer"), "another edit shape");
        assertNull(at.apply("redeemers", "redeemer 0 list [0]: element 0 field 1 replaced by an integer"), "a redeemer edit");
        assertNull(at.apply("inputs", "inputs 0: resolved datum tag 3"), "a datum edit without a word");
        // The same voter's entry when the context's purpose is not Voting (a certify handler beside it): not admitted.
        PlutusData cert = PlutusData.constr(0, PlutusData.constr(0, fields.toArray(PlutusData[]::new)), approvals,
                PlutusData.constr(3, PlutusData.integer(0), PlutusData.constr(0)));
        assertNull(RawContextsD12.position(new RawContexts.Variant("votes", "voter 1's action id 0 with a field more", (x, k) -> x), cert,
                RawArm.of(null, null, cert, null)), "a vote entry on a certify handler");
    }
}
