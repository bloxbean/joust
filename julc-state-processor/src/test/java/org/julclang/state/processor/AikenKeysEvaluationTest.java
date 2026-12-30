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
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.processor.JulcAnnotationProcessor;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import java.math.BigInteger;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.julclang.ledger.ScriptPurpose;

import org.julclang.state.processor.AikenKeyedEvaluationTest.Tx;
import static org.julclang.state.processor.AikenKeyedEvaluationTest.*;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.b;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.i;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.ref;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.wallet;

/**
 * ADR-0026 M3, keyed objects, the second shape (Keys): a keyed type whose key is its second field (keyIndex 1), relinked
 * without a cooldown, beside a plain owned type (one sealed Holding of both); events in keyed actions, an owned
 * {@code @AuthorizedBy} on the keyed type, and a key-changing action that the keyed continuation always refuses
 * (key_kept). Built by both backends (traces on) and run on the same contexts: same verdict, same traces.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenKeysEvaluationTest {

    static Program julc, aiken;
    static long minAda;
    static AikenBackendEndToEndTest.Built built;

    static final byte[] T_HANDLE = typeId("Handle");
    static final byte[] HEAD_TOK = keyId(INSTANCE, T_HANDLE, new byte[0]);
    static final int H_HEAD = 0, H_NODE = 1, H_RETIRED = 2, NOTE = 3;
    static final int K_CREATE = 0, K_BURN = 1, K_REGISTER = 2, K_JOT = 3;
    static final int K_SET_OPEN = 0, K_TOUCH = 1, K_RESET = 2, K_RENAME = 3, K_BUMP = 4, K_RETIRE = 5, K_TEAR = 6, K_LINK = 7;
    static final byte[] BOBH = utf8("bob");
    static final byte[] BOB_TOK = keyId(INSTANCE, T_HANDLE, BOBH);
    static final byte[] KEEPER = AikenEvaluationOrderTest.fill(28, 0x6B);
    /** MapVerifier's script hash under JuLC 0.1.0-pre24 (COMPACT); checked against the generated validator's constant below. */
    static final byte[] VERIFIER = java.util.HexFormat.of().parseHex("0a889be2a2c8e37a45cda8cf796455b6c30b3dba5fd18040c296bda6");
    static final TxOutRef JSEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5F)), BigInteger.TWO);
    static final byte[] NOTE_ID = AikenOwnedEvaluationTest.objectId(JSEED);
    /** An owner that sorts after every handle: a key read from field 0 instead of field 1 would misplace every insert. */
    static final byte[] ZED = AikenEvaluationOrderTest.fill(28, 0xFE);

    @BeforeAll
    static void build() throws Exception {
        built = AikenBackendEndToEndTest.build("keys", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(built, "Keys", true);
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.KeysValidator");
        String v = Files.readString(AikenTestSupport.validatorFile(built.project(), "keys"));
        // The pinned verifier is the one this build's validators refuse (a JuLC upgrade moves MapVerifier's hash).
        assertTrue(v.contains("#\"" + java.util.HexFormat.of().formatHex(VERIFIER) + "\""), "VERIFIER is not this build's MapVerifier hash");
        var m = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(v);
        assertTrue(m.find());
        minAda = Long.parseLong(m.group(1));
        String src = AikenTestSupport.marked(AikenTestSupport.resource("aiken/keys/Keys.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Keys.java", src)),
                List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.KeysValidator");
    }

    // ------------------------------------------------------------------ data

    static PlutusData vk(byte[] h) {
        return PlutusData.constr(0, b(h));
    }

    static PlutusData sc(byte[] h) {
        return PlutusData.constr(1, b(h));
    }

    static PlutusData handle(byte[] owner, byte[] name, PlutusData keeper, long uses) {
        return PlutusData.constr(0, b(owner), b(name), keeper, i(uses));
    }

    static PlutusData note(byte[] owner, long n) {
        return PlutusData.constr(NOTE, b(INSTANCE), PlutusData.constr(0, b(owner), i(n)));
    }

    static PlutusData used(byte[] h, long uses) {
        return PlutusData.constr(0, b(h), i(uses));
    }

    static PlutusData renamed(byte[] from, byte[] to) {
        return PlutusData.constr(1, b(from), b(to));
    }

    static TxOut keysState(boolean open) {
        return at(INSTANCE, state(open), minAda);
    }

    static TxOut handleHead(byte[] next, long linkedAt) {
        return at(HEAD_TOK, head(H_HEAD, next, linkedAt), minAda);
    }

    static TxOut handleOut(byte[] next, long linkedAt, PlutusData value, byte[] key, long lovelace) {
        return at(keyId(INSTANCE, T_HANDLE, key), node(H_NODE, next, linkedAt, value), lovelace);
    }

    static TxOut bobIn(PlutusData keeper, long uses, long lovelace) {
        return handleOut(new byte[0], 0, handle(ALICE, BOBH, keeper, uses), BOBH, lovelace);
    }

    static TxOut noteAt(PlutusData datum, long lovelace) {
        return at(NOTE_ID, datum, lovelace);
    }

    // ------------------------------------------------------------------ evaluation

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = AikenRawContextGate.evaluate(julc, ctx), a = AikenRawContextGate.evaluate(aiken, ctx);
        AikenMutants.record(aiken, null, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    /** Both validators give the same verdict and traces, whichever it is (JuLC's is the spec); returns JuLC's. */
    static boolean agree(PlutusData ctx) {
        EvalResult j = AikenRawContextGate.evaluate(julc, ctx), a = AikenRawContextGate.evaluate(aiken, ctx);
        AikenMutants.record(aiken, null, ctx);
        assertEquals(j.isSuccess(), a.isSuccess(), "JuLC " + j + " / Aiken " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j.isSuccess();
    }

    static void refused(PlutusData ctx, String... traces) {
        EvalResult j = same(ctx, false);
        if (traces != null) assertEquals(List.of(traces), j.traces(), "JuLC traces " + j.traces());
    }

    static void accepted(PlutusData ctx) {
        same(ctx, true);
    }

    // ------------------------------------------------------------------ CreateInstance: the state and the Handle head

    static PlutusData createK() {
        return PlutusData.constr(K_CREATE, ref(SEED), ctx(ADMIN, 0, 0));
    }

    static Tx createKTx() {
        Tx t = new Tx();
        t.inputs.add(new TxInInfo(SEED, new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(20_000_000)),
                new OutputDatum.NoOutputDatum(), Optional.empty())));
        t.mint = mint(INSTANCE, 1, HEAD_TOK, 1);
        t.outputs.add(keysState(true));
        t.outputs.add(handleHead(new byte[0], 0));
        t.signers.add(ADMIN);
        return t;
    }

    @Test
    void create_withOneHead_andEachCheckAlone() {
        accepted(createKTx().minting(createK()));
        accepted(createKTx().with(t -> t.outputs.set(1, at(HEAD_TOK, head(H_HEAD, new byte[0], 0), minAda + 7))).minting(createK()));
        refused(createKTx().with(t -> t.inputs.clear()).minting(createK()), "create: seedSpent");
        refused(createKTx().with(t -> t.mint = mint(INSTANCE, 1, HEAD_TOK, 1, utf8("x"), 1)).minting(createK()), "create: mintOk");
        refused(createKTx().with(t -> t.mint = mint(HEAD_TOK, 1, utf8("x"), 1)).minting(createK()), "create: mintOk");
        refused(createKTx().with(t -> t.outputs.set(0, toWallet(keysState(true)))).minting(createK()), "create: shapeOk");
        refused(createKTx().with(t -> t.outputs.set(0, withRefScript(keysState(true)))).minting(createK()), "create: shapeOk");
        refused(createKTx().with(t -> t.signers.clear()).minting(createK()), "create: ctxOk");
        refused(createKTx().with(t -> t.outputs.set(0, keysState(false))).minting(createK()), "create: datumOk");
        byte[] wide = AikenEvaluationOrderTest.fill(400, 0x0A);
        refused(createKTx().with(t -> {
            t.outputs.set(0, at(INSTANCE, PlutusData.constr(0, b(wide), PlutusData.constr(1)), minAda));
            t.signers.add(wide);
        }).minting(PlutusData.constr(K_CREATE, ref(SEED), ctx(wide, 0, 0))), "create: datumOk");
        refused(createKTx().with(t -> t.outputs.set(0, plus(keysState(true), 1))).minting(createK()), "create: valueOk");
        // the head: missing or doubled (fails), at a wallet, with a reference script, another tag, next or linkedAt,
        // under the deposit, a stray token
        refused(createKTx().with(t -> t.outputs.remove(1)).minting(createK()), (String[]) null);
        refused(createKTx().with(t -> t.outputs.add(handleHead(new byte[0], 0))).minting(createK()), (String[]) null);
        refused(createKTx().with(t -> t.outputs.set(1, toWallet(handleHead(new byte[0], 0)))).minting(createK()), "create: head_Handle");
        refused(createKTx().with(t -> t.outputs.set(1, withRefScript(handleHead(new byte[0], 0)))).minting(createK()), "create: head_Handle");
        refused(createKTx().with(t -> t.outputs.set(1, at(HEAD_TOK, head(H_NODE, new byte[0], 0), minAda))).minting(createK()), "create: head_Handle");
        refused(createKTx().with(t -> t.outputs.set(1, handleHead(utf8("a"), 0))).minting(createK()), "create: head_Handle");
        refused(createKTx().with(t -> t.outputs.set(1, handleHead(new byte[0], 1))).minting(createK()), "create: head_Handle");
        refused(createKTx().with(t -> t.outputs.set(1, at(HEAD_TOK, head(H_HEAD, new byte[0], 0), minAda - 1))).minting(createK()), "create: head_Handle");
        refused(createKTx().with(t -> t.outputs.set(1, stray(handleHead(new byte[0], 0), HEAD_TOK))).minting(createK()), "create: head_Handle");
    }

    @Test
    void burn_takesNoKeyedToken() {
        accepted(new Tx().with(t -> t.mint = mint(INSTANCE, -1)).minting(PlutusData.constr(K_BURN)));
        accepted(new Tx().with(t -> t.mint = mint(INSTANCE, -1, NOTE_ID, -1)).minting(PlutusData.constr(K_BURN)));
        refused(new Tx().with(t -> t.mint = mint(INSTANCE, -1, BOB_TOK, -1)).minting(PlutusData.constr(K_BURN)), (String[]) null);
        refused(new Tx().with(t -> t.mint = mint(INSTANCE, 1)).minting(PlutusData.constr(K_BURN)), (String[]) null);
    }

    // ------------------------------------------------------------------ Insert_register: a handle, keyed by field 1

    static PlutusData register(byte[] name, PlutusData keeper, PlutusData ctx) {
        return PlutusData.constr(K_REGISTER, b(INSTANCE), ref(ANCHOR), b(name), keeper, ctx);
    }

    static PlutusData registerOk() {
        return register(BOBH, vk(CAROL), ctx(ALICE, 0, 0));
    }

    /** ALICE registers "bob" after the head (linked at {@code headLinkedAt}): the head is relinked, the node takes "". */
    static Tx registerTx(long headLinkedAt) {
        Tx t = new Tx();
        t.inputs.add(new TxInInfo(ANCHOR, handleHead(new byte[0], headLinkedAt)));
        t.refs.add(new TxInInfo(STATE_REF, keysState(true)));
        t.redeemers.put(new ScriptPurpose.Spending(ANCHOR), PlutusData.constr(K_LINK));
        t.mint = mint(BOB_TOK, 1);
        t.outputs.add(handleHead(BOBH, LATE));
        t.outputs.add(handleOut(new byte[0], LATE, handle(ALICE, BOBH, vk(CAROL), 0), BOBH, minAda));
        t.signers.add(ALICE);
        return t;
    }

    /** "carol" after a "bob" node whose owner sorts after both names (keyIndex 1: the key is the handle, not the owner). */
    static Tx afterBobTx(byte[] name) {
        PlutusData bob = handle(ZED, BOBH, vk(CAROL), 4);
        Tx t = new Tx();
        t.inputs.add(new TxInInfo(ANCHOR, handleOut(new byte[0], 0, bob, BOBH, minAda + 9)));
        t.refs.add(new TxInInfo(STATE_REF, keysState(true)));
        t.redeemers.put(new ScriptPurpose.Spending(ANCHOR), PlutusData.constr(K_LINK));
        t.mint = mint(keyId(INSTANCE, T_HANDLE, name), 1);
        t.outputs.add(handleOut(name, LATE, bob, BOBH, minAda + 9));
        t.outputs.add(handleOut(new byte[0], LATE, handle(ALICE, name, vk(CAROL), 0), name, minAda));
        t.signers.add(ALICE);
        return t;
    }

    @Test
    void register_afterTheHead_andAfterANode_byTheSecondField() {
        accepted(registerTx(0).minting(registerOk()));
        // no cooldown: an anchor relinked in this very window is relinked again (Registry's 60 s cooldown refuses it)
        accepted(registerTx(LATE).minting(registerOk()));
        accepted(registerTx(FROM.longValueExact() + 1).minting(registerOk()));
        byte[] carol = utf8("carol");
        accepted(afterBobTx(carol).minting(register(carol, vk(CAROL), ctx(ALICE, 0, 0))));
        // a key at the bounds: 16 bytes (accepted), 17 (placeOk), empty (placeOk), equal to the anchor's (placeOk)
        byte[] k16 = utf8("cccccccccccccccc"), k17 = utf8("ccccccccccccccccc");
        accepted(afterBobTx(k16).minting(register(k16, vk(CAROL), ctx(ALICE, 0, 0))));
        refused(afterBobTx(k17).minting(register(k17, vk(CAROL), ctx(ALICE, 0, 0))), "inserted: placeOk", "createInsert_register: insertOk");
        refused(afterBobTx(BOBH).minting(register(BOBH, vk(CAROL), ctx(ALICE, 0, 0))), (String[]) null);
        byte[] a = utf8("a");
        refused(afterBobTx(a).minting(register(a, vk(CAROL), ctx(ALICE, 0, 0))), "inserted: placeOk", "createInsert_register: insertOk");
        refused(registerTx(0).with(t -> {
            t.mint = mint(keyId(INSTANCE, T_HANDLE, new byte[0]), 1);
            t.outputs.set(0, handleHead(new byte[0], LATE));
            t.outputs.set(1, handleOut(new byte[0], LATE, handle(ALICE, new byte[0], vk(CAROL), 0), new byte[0], minAda));
        }).minting(register(new byte[0], vk(CAROL), ctx(ALICE, 0, 0))), (String[]) null);
    }

    @Test
    void register_refusesEachCheckAlone() {
        Tx ok = registerTx(0);
        String c = "createInsert_register: insertOk";
        refused(ok.with(t -> t.mint = mint(BOB_TOK, 1, utf8("x"), 1)).minting(registerOk()), "inserted: mintOk", c);
        refused(ok.with(t -> t.outputs.set(0, handleHead(utf8("bo"), LATE))).minting(registerOk()), "inserted: relinkOk", c);
        refused(ok.with(t -> t.outputs.set(1, toWallet(t.outputs.get(1)))).minting(registerOk()), "inserted: shapeOk", c);
        refused(ok.with(t -> t.outputs.set(1, withRefScript(t.outputs.get(1)))).minting(registerOk()), "inserted: shapeOk", c);
        refused(ok.with(t -> t.outputs.set(1, handleOut(new byte[0], LATE, handle(ALICE, BOBH, vk(BOB), 0), BOBH, minAda))).minting(registerOk()),
                "inserted: datumOk", c);
        refused(ok.with(t -> t.outputs.set(1, handleOut(new byte[0], LATE, handle(ALICE, BOBH, vk(CAROL), 0), BOBH, minAda + 1))).minting(registerOk()),
                "inserted: valueOk", c);
        refused(ok.minting(register(BOBH, vk(CAROL), ctxOff(ALICE, 0, 0))), "createInsert_register: ctxOk");
        refused(ok.with(t -> t.signers.clear()).minting(registerOk()), "createInsert_register: ctxOk");
        refused(ok.with(t -> t.refs.set(0, new TxInInfo(STATE_REF, keysState(false)))).minting(registerOk()), "registration is closed");
        // a window over 2 minutes, or with an open end: link_upper fails (JuLC's linkUpper)
        refused(ok.with(t -> t.range = range(FROM.subtract(BigInteger.ONE), TO)).minting(registerOk()), (String[]) null);
        // a datum over maxDatumBytes (a 400-byte keeper key)
        PlutusData wide = vk(AikenEvaluationOrderTest.fill(400, 0x0C));
        refused(ok.with(t -> t.outputs.set(1, handleOut(new byte[0], LATE, handle(ALICE, BOBH, wide, 0), BOBH, minAda)))
                .minting(register(BOBH, wide, ctx(ALICE, 0, 0))), "inserted: datumOk", c);
        // the anchor not spent with Link / missing
        refused(ok.with(t -> t.redeemers.clear()).minting(registerOk()), (String[]) null);
        refused(ok.with(t -> t.inputs.clear()).minting(registerOk()), (String[]) null);
    }

    // ------------------------------------------------------------------ Link: only for the register that names it

    @Test
    void link_onlyUnderARegisterNamingTheAnchor() {
        Tx tx = registerTx(0).with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), registerOk()));
        TxOut head = tx.inputs.get(0).resolved();
        accepted(spendAt(ANCHOR, tx, head, PlutusData.constr(K_LINK)));
        refused(spendAt(ANCHOR, tx.with(t -> t.redeemers.remove(new ScriptPurpose.Minting(PID))), head, PlutusData.constr(K_LINK)), (String[]) null);
        Tx other = tx.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID),
                PlutusData.constr(K_REGISTER, b(INSTANCE), ref(NODE), b(BOBH), vk(CAROL), ctx(ALICE, 0, 0))));
        refused(spendAt(ANCHOR, other, head, PlutusData.constr(K_LINK)), (String[]) null);
        Tx jot = tx.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), jot(5, ctx(ALICE, 0, 0))));
        refused(spendAt(ANCHOR, jot, head, PlutusData.constr(K_LINK)), (String[]) null);
        // a keyed node and a retired node may anchor; a note and the instance never link
        TxOut node = bobIn(vk(CAROL), 0, minAda);
        accepted(spendAt(ANCHOR, tx.with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, node))), node, PlutusData.constr(K_LINK)));
        TxOut ret = at(BOB_TOK, retired(H_RETIRED, new byte[0], 0, BOBH), minAda);
        accepted(spendAt(ANCHOR, tx.with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, ret))), ret, PlutusData.constr(K_LINK)));
        TxOut n = noteAt(note(ALICE, 5), minAda);
        refused(spendAt(ANCHOR, tx.with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, n))), n, PlutusData.constr(K_LINK)), (String[]) null);
        TxOut st = keysState(true);
        refused(spendAt(ANCHOR, tx.with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, st))), st, PlutusData.constr(K_LINK)), (String[]) null);
        // a key token over a note datum (tag 3): not a head, node or retired node of Handle
        TxOut odd = at(BOB_TOK, note(ALICE, 5), minAda);
        refused(spendAt(ANCHOR, tx.with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, odd))), odd, PlutusData.constr(K_LINK)), (String[]) null);
    }

    // ------------------------------------------------------------------ Jot: a plain owned note beside the keyed type

    static PlutusData jot(long n, PlutusData ctx) {
        return PlutusData.constr(K_JOT, ref(JSEED), b(INSTANCE), i(n), ctx);
    }

    static Tx jotTx() {
        Tx t = new Tx();
        t.inputs.add(new TxInInfo(JSEED, new TxOut(wallet(ALICE), Value.lovelace(BigInteger.valueOf(20_000_000)),
                new OutputDatum.NoOutputDatum(), Optional.empty())));
        t.refs.add(new TxInInfo(STATE_REF, keysState(true)));
        t.mint = mint(NOTE_ID, 1);
        t.outputs.add(noteAt(note(ALICE, 5), minAda));
        t.signers.add(ALICE);
        return t;
    }

    @Test
    void jot_makesANote_andEachCheckAlone() {
        PlutusData r = jot(5, ctx(ALICE, 0, 0));
        accepted(jotTx().minting(r));
        refused(jotTx().with(t -> t.inputs.clear()).minting(r), "createJot: seedSpent");
        refused(jotTx().with(t -> t.mint = mint(NOTE_ID, 1, utf8("x"), 1)).minting(r), "createJot: mintOk");
        refused(jotTx().with(t -> t.outputs.set(0, toWallet(t.outputs.get(0)))).minting(r), "createJot: shapeOk");
        refused(jotTx().with(t -> t.outputs.set(0, withRefScript(t.outputs.get(0)))).minting(r), "createJot: shapeOk");
        refused(jotTx().minting(jot(5, ctxOff(ALICE, 0, 0))), "createJot: ctxOk");
        refused(jotTx().with(t -> t.outputs.set(0, noteAt(note(ALICE, 6), minAda))).minting(r), "createJot: datumOk");
        refused(jotTx().with(t -> t.outputs.set(0, noteAt(note(ALICE, 5), minAda + 1))).minting(r), "createJot: valueOk");
        byte[] wide = AikenEvaluationOrderTest.fill(400, 0x0C);
        refused(jotTx().with(t -> {
            t.outputs.set(0, noteAt(note(wide, 5), minAda));
            t.signers.add(wide);
        }).minting(jot(5, ctx(wide, 0, 0))), "createJot: datumOk");
        refused(jotTx().with(t -> t.refs.set(0, new TxInInfo(STATE_REF, keysState(false)))).minting(r), "registration is closed");
    }

    /** underInstance (DEAD) boundary vectors: a note under an instance id of 31 or 33 bytes; both refuse. */
    @Test
    void jot_underAnInstanceIdOfAnotherLength_isRefusedByBoth() {
        for (int len : new int[] {31, 33}) {
            byte[] x = AikenEvaluationOrderTest.fill(len, 0x1A);
            refused(jotTx().with(t -> {
                t.refs.set(0, new TxInInfo(STATE_REF, at(x, state(true), minAda)));
                t.outputs.set(0, noteAt(PlutusData.constr(NOTE, b(x), PlutusData.constr(0, b(ALICE), i(5))), minAda));
            }).minting(PlutusData.constr(K_JOT, ref(JSEED), b(x), i(5), ctx(ALICE, 0, 0))), (String[]) null);
        }
    }

    // ------------------------------------------------------------------ Touch and Rename: events in keyed actions

    static PlutusData touch(PlutusData... events) {
        return PlutusData.constr(K_TOUCH, PlutusData.list(events));
    }

    static Tx touchTx(TxOut in, PlutusData r, TxOut out) {
        return nodeTx(in, r).with(t -> {
            t.outputs.add(out);
            t.signers.add(ALICE);
        });
    }

    @Test
    void touch_countsAUse_andSaysSo() {
        TxOut in = bobIn(vk(CAROL), 2, minAda + 2);
        PlutusData r = touch(used(BOBH, 3));
        TxOut out = bobIn(vk(CAROL), 3, minAda + 2);
        Tx ok = touchTx(in, r, out);
        String c = "Touch: continues";
        accepted(spend(ok, in, r));
        refused(spend(ok.with(t -> t.signers.clear()), in, r), "Touch: signed_owner");
        // paid([]) (DEAD, a tautology): a tagged payout beside the node changes nothing
        accepted(spend(ok.with(t -> t.outputs.add(payout(ALICE, 2_000_000, NODE))), in, r));
        refused(spend(ok, in, touch(used(BOBH, 4))), "Touch: eventsOk");
        refused(spend(ok, in, touch()), "Touch: eventsOk");
        refused(spend(ok, in, touch(used(BOBH, 3), used(BOBH, 3))), "Touch: eventsOk");
        refused(spend(ok, in, touch(renamed(BOBH, BOBH))), "Touch: eventsOk");
        refused(spend(ok.with(t -> t.outputs.set(0, toWallet(out))), in, r), "keyedContinues: sameAddress", c);
        refused(spend(ok.with(t -> t.outputs.set(0, bobIn(vk(CAROL), 4, minAda + 2))), in, r), "keyedContinues: datumOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, withRefScript(out))), in, r), "keyedContinues: noRefScript", c);
        refused(spend(ok.with(t -> t.outputs.set(0, bobIn(vk(CAROL), 3, minAda + 1))), in, r), "keyedContinues: valueOk", c);
        refused(spend(ok.with(t -> t.outputs.clear()), in, r), (String[]) null);
        // a node under another key's token: keyBound
        byte[] other = keyId(INSTANCE, T_HANDLE, utf8("eve"));
        TxOut wrong = at(other, node(H_NODE, new byte[0], 0, handle(ALICE, BOBH, vk(CAROL), 2)), minAda + 2);
        refused(spend(touchTx(wrong, r, at(other, node(H_NODE, new byte[0], 0, handle(ALICE, BOBH, vk(CAROL), 3)), minAda + 2)), wrong, r),
                "keyedContinues: keyBound(id, typeId, held, keyIndex)", c);
        // under the deposit: valueOk
        TxOut poor = bobIn(vk(CAROL), 2, minAda - 1);
        refused(spend(touchTx(poor, r, bobIn(vk(CAROL), 3, minAda - 1)), poor, r), "keyedContinues: valueOk", c);
        // a datum over maxDatumBytes (a held node with a 400-byte keeper key continues): fits
        PlutusData wideK = vk(AikenEvaluationOrderTest.fill(400, 0x0C));
        TxOut big = handleOut(new byte[0], 0, handle(ALICE, BOBH, wideK, 2), BOBH, minAda);
        refused(spend(touchTx(big, r, handleOut(new byte[0], 0, handle(ALICE, BOBH, wideK, 3), BOBH, minAda)), big, r),
                "keyedContinues: fits", c);
        // not dispatched: the head, a retired node, a note, the instance
        TxOut head = handleHead(new byte[0], 0);
        refused(spend(touchTx(head, r, head), head, r), (String[]) null);
        TxOut ret = at(BOB_TOK, retired(H_RETIRED, new byte[0], 0, BOBH), minAda);
        refused(spend(touchTx(ret, r, ret), ret, r), (String[]) null);
        TxOut n = noteAt(note(ALICE, 5), minAda);
        refused(spend(touchTx(n, r, n), n, r), (String[]) null);
        refused(spend(touchTx(keysState(true), r, keysState(true)), keysState(true), r), (String[]) null);
    }

    @Test
    void rename_isAlwaysRefused_butToTheSameName() {
        TxOut in = bobIn(vk(CAROL), 2, minAda);
        byte[] eve = utf8("eve");
        PlutusData r = PlutusData.constr(K_RENAME, b(eve), PlutusData.list(renamed(BOBH, eve)));
        // the output carries exactly the renamed node: only keyKept fails (its solo kill)
        TxOut renamedOut = handleOut(new byte[0], 0, handle(ALICE, eve, vk(CAROL), 2), BOBH, minAda);
        refused(spend(touchTx(in, r, renamedOut), in, r), "keyedContinues: keyKept", "Rename: continues");
        // the old node kept as it was: keyKept first as well
        refused(spend(touchTx(in, r, in), in, r), "keyedContinues: keyKept", "Rename: continues");
        // to the same name: the key is kept, and the action goes through with its event
        PlutusData same = PlutusData.constr(K_RENAME, b(BOBH), PlutusData.list(renamed(BOBH, BOBH)));
        Tx ok = touchTx(in, same, in);
        accepted(spend(ok, in, same));
        refused(spend(ok.with(t -> t.signers.clear()), in, same), "Rename: signed_owner");
        refused(spend(ok, in, PlutusData.constr(K_RENAME, b(BOBH), PlutusData.list())), "Rename: eventsOk");
        refused(spend(ok, in, PlutusData.constr(K_RENAME, b(BOBH), PlutusData.list(renamed(BOBH, eve)))), "Rename: eventsOk");
        refused(spend(ok.with(t -> t.outputs.set(0, bobIn(vk(CAROL), 3, minAda))), in, same), "keyedContinues: datumOk", "Rename: continues");
    }

    // ------------------------------------------------------------------ Reset: an owned @AuthorizedBy on the keyed type

    static PlutusData approvals(PlutusData... as) {
        return PlutusData.constr(0, PlutusData.list(as));
    }

    static PlutusData approval(byte[] policy, byte[] target, long action) {
        return PlutusData.constr(0, b(policy), b(target), i(action));
    }

    static final PlutusData RESET = PlutusData.constr(K_RESET);
    static final Credential KEEPER_CRED = new Credential.ScriptCredential(new ScriptHash(KEEPER));

    /** Bob's handle reset by its keeper's script: a withdrawal from it, its Rewarding redeemer {@code rd} (none: native). */
    static PlutusData resetBy(PlutusData keeper, PlutusData rd, boolean withdrawn) {
        TxOut in = bobIn(keeper, 5, minAda);
        Tx t = nodeTx(in, RESET).with(x -> {
            x.outputs.add(bobIn(keeper, 0, minAda));
            if (withdrawn) x.withdrawals.put(KEEPER_CRED, BigInteger.ZERO);
            if (rd != null) x.redeemers.put(new ScriptPurpose.Rewarding(KEEPER_CRED), rd);
        });
        return spend(t, in, RESET);
    }

    @Test
    void reset_byTheKeepersKeyOrScript() {
        // a key: its signature
        TxOut in = bobIn(vk(CAROL), 5, minAda);
        Tx byKey = nodeTx(in, RESET).with(t -> {
            t.outputs.add(bobIn(vk(CAROL), 0, minAda));
            t.signers.add(CAROL);
        });
        accepted(spend(byKey, in, RESET));
        refused(spend(byKey.with(t -> { t.signers.clear(); t.signers.add(ALICE); }), in, RESET), "Reset: authorized_0");
        refused(spend(byKey.with(t -> t.outputs.set(0, bobIn(vk(CAROL), 1, minAda))), in, RESET), "keyedContinues: datumOk", "Reset: continues");
        // a script: withdrawn from, and its redeemer names (policy, this node's token, Reset = 2)
        PlutusData ok = approvals(approval(POLICY, BOB_TOK, 2));
        accepted(resetBy(sc(KEEPER), ok, true));
        accepted(resetBy(sc(KEEPER), null, true));
        accepted(resetBy(sc(KEEPER), approvals(approval(POLICY, HEAD_TOK, 2), approval(POLICY, BOB_TOK, 2)), true));
        refused(resetBy(sc(KEEPER), ok, false), "Reset: authorized_0");
        refused(resetBy(sc(KEEPER), approvals(approval(POLICY, BOB_TOK, 3)), true), "Reset: authorized_0");
        refused(resetBy(sc(KEEPER), approvals(approval(POLICY, HEAD_TOK, 2)), true), "Reset: authorized_0");
        refused(resetBy(sc(KEEPER), approvals(approval(KEEPER, BOB_TOK, 2)), true), "Reset: authorized_0");
        refused(resetBy(sc(KEEPER), approvals(), true), "Reset: authorized_0");
        // never this contract's own script or a JOUST verifier (they approve anything)
        for (byte[] h : new byte[][] {POLICY, VERIFIER}) {
            Credential cr = new Credential.ScriptCredential(new ScriptHash(h));
            TxOut hin = bobIn(sc(h), 5, minAda);
            refused(spend(nodeTx(hin, RESET).with(t -> {
                t.outputs.add(bobIn(sc(h), 0, minAda));
                t.withdrawals.put(cr, BigInteger.ZERO);
            }), hin, RESET), "Reset: authorized_0");
        }
        // a credential of another constructor fails
        refused(resetBy(PlutusData.constr(2, b(KEEPER)), ok, true), (String[]) null);
    }

    /**
     * Review r10 on #238 (Codex C32) on a keyed @AuthorizedBy: JuLC's scriptApproves computes forbidden, withdrawn and
     * bound before its {@code &&}, so unreadable withdrawals (transaction-info field 6 an integer) fail untraced even with
     * an approval for another action, without the withdrawal, or with a forbidden governor; with their controls.
     */
    @Test
    void reset_readsTheWithdrawalsWhereJulcReadsThem() {
        PlutusData ok = approvals(approval(POLICY, BOB_TOK, 2)), other = approvals(approval(POLICY, BOB_TOK, 3));
        java.util.function.UnaryOperator<PlutusData> bad = ctx -> AikenPurposesEvaluationTest.withTxInfoField(ctx, 6, PlutusData.integer(7));
        accepted(resetBy(sc(KEEPER), ok, true));
        refused(bad.apply(resetBy(sc(KEEPER), ok, true)));
        refused(resetBy(sc(KEEPER), other, true), "Reset: authorized_0");
        refused(bad.apply(resetBy(sc(KEEPER), other, true)));
        refused(resetBy(sc(KEEPER), ok, false), "Reset: authorized_0");
        refused(bad.apply(resetBy(sc(KEEPER), ok, false)));
        // A forbidden governor (this contract's own script): refused, traced; untraced with unreadable withdrawals.
        Credential own = new Credential.ScriptCredential(new ScriptHash(POLICY));
        TxOut hin = bobIn(sc(POLICY), 5, minAda);
        PlutusData forbidden = spend(nodeTx(hin, RESET).with(t -> {
            t.outputs.add(bobIn(sc(POLICY), 0, minAda));
            t.withdrawals.put(own, BigInteger.ZERO);
        }), hin, RESET);
        refused(forbidden, "Reset: authorized_0");
        refused(bad.apply(forbidden));
    }

    /** The keeper's Rewarding redeemer in the 13 shapes of the approval list (F23): JuLC's verdict pinned, both equal. */
    @Test
    void reset_approvalsOfEveryShape_sameVerdictsAndTraces() {
        for (var e : AikenPlainPathEvaluationTest.approvalShapes(POLICY, BOB_TOK, 2, KEEPER).entrySet()) {
            assertEquals(e.getValue().getValue(), agree(resetBy(sc(KEEPER), e.getValue().getKey(), true)), e.getKey());
        }
    }

    /**
     * Raw credentials (JuLC's switch decides them): the keeper of an @AuthorizedBy (a key's signature, a script's
     * withdrawal) and a note's state address (Jot's shapeOk). Printed for the M1/M2 helpers they reach (auth.authorized,
     * instance.is_state_address); asserted equal where the helper is M3's.
     */
    @Test
    void credentialsOfEveryShape_report() {
        var lines = new java.util.ArrayList<String>();
        for (var e : AikenKeyedEvaluationTest.credentialShapes(CAROL).entrySet()) {
            TxOut in = bobIn(e.getValue(), 5, minAda);
            PlutusData ctx = spend(nodeTx(in, RESET).with(t -> { t.outputs.add(bobIn(e.getValue(), 0, minAda)); t.signers.add(CAROL); }), in, RESET);
            EvalResult j = AikenRawContextGate.evaluate(julc, ctx), a = AikenRawContextGate.evaluate(aiken, ctx);
            lines.add("keeper " + e.getKey() + ": JuLC " + j.isSuccess() + j.traces() + " / Aiken " + a.isSuccess() + a.traces());
            PlutusData nosig = spend(nodeTx(in, RESET).with(t -> t.outputs.add(bobIn(e.getValue(), 0, minAda))), in, RESET);
            j = AikenRawContextGate.evaluate(julc, nosig);
            a = AikenRawContextGate.evaluate(aiken, nosig);
            lines.add("keeper, no signer " + e.getKey() + ": JuLC " + j.isSuccess() + j.traces() + " / Aiken " + a.isSuccess() + a.traces());
        }
        for (var e : AikenKeyedEvaluationTest.credentialShapes(POLICY).entrySet()) {
            PlutusData ctx = AikenKeyedEvaluationTest.withOutputCredential(jotTx().minting(jot(5, ctx(ALICE, 0, 0))), 0, e.getValue());
            EvalResult j = AikenRawContextGate.evaluate(julc, ctx), a = AikenRawContextGate.evaluate(aiken, ctx);
            lines.add("jot output " + e.getKey() + ": JuLC " + j.isSuccess() + j.traces() + " / Aiken " + a.isSuccess() + a.traces());
        }
        System.out.println("KEYSCRED\n" + String.join("\n", lines));
    }

    // ------------------------------------------------------------------ Bump and Tear: the plain note

    @Test
    void bump_andTear_theNote() {
        TxOut in = noteAt(note(ALICE, 5), minAda + 2);
        PlutusData bump = PlutusData.constr(K_BUMP);
        Tx ok = nodeTx(in, bump).with(t -> {
            t.outputs.add(noteAt(note(ALICE, 6), minAda + 2));
            t.signers.add(ALICE);
        });
        accepted(spend(ok, in, bump));
        refused(spend(ok.with(t -> t.signers.clear()), in, bump), "Bump: signed_owner");
        refused(spend(ok.with(t -> t.outputs.set(0, noteAt(note(ALICE, 7), minAda + 2))), in, bump), "Bump: continues");
        // a note token over a keyed datum, a keyed token over a note datum: not dispatched
        TxOut odd = at(NOTE_ID, node(H_NODE, new byte[0], 0, handle(ALICE, BOBH, vk(CAROL), 0)), minAda);
        refused(spend(nodeTx(odd, bump).with(t -> t.signers.add(ALICE)), odd, bump), (String[]) null);
        TxOut odd2 = at(BOB_TOK, note(ALICE, 5), minAda);
        refused(spend(nodeTx(odd2, bump).with(t -> { t.outputs.add(at(BOB_TOK, note(ALICE, 6), minAda)); t.signers.add(ALICE); }), odd2, bump),
                (String[]) null);
        PlutusData touchOnNote = touch(used(BOBH, 1));
        refused(spend(nodeTx(odd, touchOnNote).with(t -> t.signers.add(ALICE)), odd, touchOnNote), (String[]) null);

        long bal = minAda + 2;
        PlutusData tear = PlutusData.constr(K_TEAR, ctx(ALICE, 0, bal));
        Tx torn = nodeTx(in, tear).with(t -> {
            t.mint = mint(NOTE_ID, -1);
            t.outputs.add(payout(ALICE, bal, NODE));
            t.signers.add(ALICE);
        });
        accepted(spend(torn, in, tear));
        refused(spend(torn.with(t -> t.signers.clear()), in, tear), "Tear: signed_owner");
        // the owner (BOB) does not sign, the caller (ALICE) does: signed_owner alone
        TxOut bobs = noteAt(note(BOB, 5), bal);
        Tx byAlice = nodeTx(bobs, tear).with(t -> {
            t.mint = mint(NOTE_ID, -1);
            t.outputs.add(payout(BOB, bal, NODE));
            t.signers.add(ALICE);
        });
        refused(spend(byAlice, bobs, tear), "Tear: signed_owner");
        accepted(spend(byAlice.with(t -> t.signers.add(BOB)), bobs, tear));
        refused(spend(torn, in, PlutusData.constr(K_TEAR, ctxOff(ALICE, 0, bal))), "Tear: ctxOk");
        refused(spend(torn, in, PlutusData.constr(K_TEAR, ctx(ALICE, 0, bal - 1))), "Tear: ctxOk");
        refused(spend(torn.with(t -> t.mint = Value.zero()), in, tear), "Tear: burned");
        refused(spend(torn.with(t -> t.outputs.set(0, payout(ALICE, bal - 1, NODE))), in, tear), "Tear: paid");
        // received > 0: the ctx says the call pays, the payout is the balance only (allocated)
        PlutusData paying = PlutusData.constr(K_TEAR, ctx(ALICE, 1, bal));
        refused(spend(torn, in, paying), (String[]) null);
    }

    // ------------------------------------------------------------------ Retire: the escape hatch, key from field 1

    @Test
    void retire_leavesTheKeyTaken() {
        TxOut in = bobIn(vk(CAROL), 0, minAda + 1_000_000);
        PlutusData r = PlutusData.constr(K_RETIRE, ctx(ALICE, 0, 1_000_000));
        TxOut ret = at(BOB_TOK, retired(H_RETIRED, new byte[0], 0, BOBH), minAda);
        Tx ok = nodeTx(in, r).with(t -> {
            t.outputs.add(ret);
            t.outputs.add(payout(ALICE, 1_000_000, NODE));
            t.signers.add(ALICE);
        });
        String c = "Retire: continues";
        accepted(spend(ok, in, r));
        TxOut bare = bobIn(vk(CAROL), 0, minAda);
        PlutusData r0 = PlutusData.constr(K_RETIRE, ctx(ALICE, 0, 0));
        accepted(spend(nodeTx(bare, r0).with(t -> { t.outputs.add(plus(ret, 3)); t.signers.add(ALICE); }), bare, r0));
        refused(spend(ok.with(t -> t.signers.clear()), in, r), "Retire: signed_owner");
        // the owner (BOB) does not sign, the caller (ALICE) does: signed_owner alone
        TxOut bobs = handleOut(new byte[0], 0, handle(BOB, BOBH, vk(CAROL), 0), BOBH, minAda + 1_000_000);
        Tx byAlice = nodeTx(bobs, r).with(t -> {
            t.outputs.add(ret);
            t.outputs.add(payout(BOB, 1_000_000, NODE));
            t.signers.add(ALICE);
        });
        refused(spend(byAlice, bobs, r), "Retire: signed_owner");
        accepted(spend(byAlice.with(t -> t.signers.add(BOB)), bobs, r));
        refused(spend(ok, in, PlutusData.constr(K_RETIRE, ctxOff(ALICE, 0, 1_000_000))), "Retire: ctxOk");
        refused(spend(ok, in, PlutusData.constr(K_RETIRE, ctx(ALICE, 0, 1_000_001))), "Retire: ctxOk");
        refused(spend(ok.with(t -> t.outputs.remove(1)), in, r), "Retire: paid");
        refused(spend(ok.with(t -> t.outputs.set(1, payout(ALICE, 999_999, NODE))), in, r), "Retire: paid");
        TxOut poor = bobIn(vk(CAROL), 0, minAda - 1);
        PlutusData rp = PlutusData.constr(K_RETIRE, ctx(ALICE, 0, -1));
        refused(spend(nodeTx(poor, rp).with(t -> { t.outputs.add(ret); t.signers.add(ALICE); }), poor, rp), "Retire: allocated");
        // the retired datum keeps the key (field 1), not the owner (field 0)
        refused(spend(ok.with(t -> t.outputs.set(0, at(BOB_TOK, retired(H_RETIRED, new byte[0], 0, ALICE), minAda))), in, r),
                "retires: datumOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, at(BOB_TOK, retired(H_NODE, new byte[0], 0, BOBH), minAda))), in, r), "retires: datumOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, toWallet(ret))), in, r), "retires: sameAddress", c);
        refused(spend(ok.with(t -> t.outputs.set(0, withRefScript(ret))), in, r), "retires: noRefScript", c);
        refused(spend(ok.with(t -> t.outputs.set(0, at(BOB_TOK, retired(H_RETIRED, new byte[0], 0, BOBH), minAda - 1))), in, r),
                "retires: valueOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, stray(ret, BOB_TOK))), in, r), "retires: valueOk", c);
        byte[] other = keyId(INSTANCE, T_HANDLE, utf8("eve"));
        TxOut wrong = at(other, node(H_NODE, new byte[0], 0, handle(ALICE, BOBH, vk(CAROL), 0)), minAda + 1_000_000);
        refused(spend(nodeTx(wrong, r).with(t -> {
            t.outputs.add(at(other, retired(H_RETIRED, new byte[0], 0, BOBH), minAda));
            t.outputs.add(payout(ALICE, 1_000_000, NODE));
            t.signers.add(ALICE);
        }), wrong, r), "retires: keyBound(id, typeId, held, keyIndex)", c);
    }

    // ------------------------------------------------------------------ SetOpen: the instance

    /**
     * ADR r12 (review r3 C20): a token of another kind where the right one was: the instance's token 29 bytes long under
     * SetOpen, the note's 32 bytes long under Bump, the head's 32 bytes long under Link. Both refuse; each kind guard's
     * mutant accepts (noSurvivingMutant).
     */
    @Test
    void aTokenOfAnotherKind_isRefusedByTheKindGuard() {
        TxOut st = keysState(true);
        PlutusData so = PlutusData.constr(K_SET_OPEN, PlutusData.constr(0));
        PlutusData setOpen = spend(nodeTx(st, so).with(t -> { t.outputs.add(keysState(false)); t.signers.add(ADMIN); }), st, so);
        refused(AikenMutants.swap(setOpen, INSTANCE, AikenEvaluationOrderTest.fill(29, 0x4F)), (String[]) null);
        TxOut in = noteAt(note(ALICE, 5), minAda + 2);
        PlutusData bump = PlutusData.constr(K_BUMP);
        PlutusData bumped = spend(nodeTx(in, bump).with(t -> { t.outputs.add(noteAt(note(ALICE, 6), minAda + 2)); t.signers.add(ALICE); }), in, bump);
        refused(AikenMutants.swap(bumped, NOTE_ID, AikenEvaluationOrderTest.fill(32, 0x77)), (String[]) null);
        Tx tx = registerTx(0).with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), registerOk()));
        TxOut head = tx.inputs.get(0).resolved();
        refused(AikenMutants.swap(spendAt(ANCHOR, tx, head, PlutusData.constr(K_LINK)), HEAD_TOK, AikenEvaluationOrderTest.fill(32, 0x77)),
                (String[]) null);
    }

    @Test
    void setOpen_byTheAdmin() {
        TxOut in = keysState(true);
        PlutusData r = PlutusData.constr(K_SET_OPEN, PlutusData.constr(0));
        Tx ok = nodeTx(in, r).with(t -> { t.outputs.add(keysState(false)); t.signers.add(ADMIN); });
        accepted(spend(ok, in, r));
        refused(spend(ok.with(t -> t.signers.clear()), in, r), "SetOpen: signed_admin");
        refused(spend(ok.with(t -> t.outputs.set(0, keysState(true))), in, r), "SetOpen: continues");
        // the instance redeemer on a keyed node and on a note: not dispatched
        TxOut node = bobIn(vk(CAROL), 0, minAda);
        refused(spend(nodeTx(node, r).with(t -> { t.outputs.add(node); t.signers.add(ADMIN); }), node, r), (String[]) null);
    }

    /** Budgets (traces off), the same accepted contexts for both: the Keys arms (ADR-0026 M3 notes' table). */
    @Test
    void budget_keysArms() throws Exception {
        AikenBackendEndToEndTest.Built quiet = AikenBackendEndToEndTest.build("keys", false);
        Program aq = AikenEvaluationOrderTest.loadAiken(quiet.result().out(), "t.aiken.KeysValidator");
        String src = AikenTestSupport.marked(AikenTestSupport.resource("aiken/keys/Keys.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Keys.java", src)),
                List.of("-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        Program jq = AikenEvaluationOrderTest.load(r.out(), "t.aiken.KeysValidator");
        var cases = new LinkedHashMap<String, PlutusData>();
        cases.put("CreateInstance (1 head)", createKTx().minting(createK()));
        cases.put("Insert_register (after a node)", afterBobTx(utf8("carol")).minting(register(utf8("carol"), vk(CAROL), ctx(ALICE, 0, 0))));
        cases.put("Jot (plain owned)", jotTx().minting(jot(5, ctx(ALICE, 0, 0))));
        TxOut tin = bobIn(vk(CAROL), 2, minAda + 2);
        PlutusData tr = touch(used(BOBH, 3));
        cases.put("Touch (keyed, event)", spend(touchTx(tin, tr, bobIn(vk(CAROL), 3, minAda + 2)), tin, tr));
        cases.put("Reset (keyed, @AuthorizedBy script)", resetBy(sc(KEEPER), approvals(approval(POLICY, BOB_TOK, 2)), true));
        TxOut nin = noteAt(note(ALICE, 5), minAda);
        cases.put("Bump (plain owned)", spend(nodeTx(nin, PlutusData.constr(K_BUMP)).with(t -> {
            t.outputs.add(noteAt(note(ALICE, 6), minAda));
            t.signers.add(ALICE);
        }), nin, PlutusData.constr(K_BUMP)));
        TxOut rin = bobIn(vk(CAROL), 0, minAda + 1_000_000);
        PlutusData rr = PlutusData.constr(K_RETIRE, ctx(ALICE, 0, 1_000_000));
        cases.put("Retire (keyed)", spend(nodeTx(rin, rr).with(t -> {
            t.outputs.add(at(BOB_TOK, retired(H_RETIRED, new byte[0], 0, BOBH), minAda));
            t.outputs.add(payout(ALICE, 1_000_000, NODE));
            t.signers.add(ALICE);
        }), rin, rr));
        for (var e : cases.entrySet()) {
            EvalResult j = AikenRawContextGate.evaluate(jq, e.getValue()), a = AikenRawContextGate.evaluate(aq, e.getValue());
            assertTrue(j.isSuccess() && a.isSuccess(), e.getKey() + ": " + j + " / " + a);
            System.out.println("KEYS budget " + e.getKey() + ": JuLC " + j.budgetConsumed() + " / Aiken " + a.budgetConsumed());
        }
    }

    /** D10: every generated conjunct of Keys' validator is killed by a vector here, but the listed DEAD checks. */
    @AfterAll
    @org.junit.jupiter.api.Timeout(value = AikenMutants.MUTATION_RUN_MINUTES, unit = java.util.concurrent.TimeUnit.MINUTES)
    static void noSurvivingMutant() throws Exception {
        AikenMutants.assertNoSurvivor(built, "Keys", true, AikenMutants.vectors(aiken), p -> true, java.util.Set.of(
                // DEAD: objects.shared_state fails on an instance id that is not 32 bytes before the conjunction (group
                // below; boundary vectors jot_underAnInstanceIdOfAnotherLength_isRefusedByBoth).
                "mint:Jot: ok__3",
                // DEAD (tautology): Touched has no payouts component, so the payouts are the literal [] and paid([]) holds
                // for every context, in JuLC too (payoutsPaid over an empty list); as Elder's and Drifter's Upgrade.
                "spend:Touch: ok__3",
                "spend:Rename: ok__3",
                // tear pays ctx.balance to the owner, and ctxOk pins ctx.balance to the input's lovelace (received is 0),
                // as Registry's Release (group below).
                "spend:Tear: ok__3"));
        AikenMutants.assertGroupKilled(built, "Keys", true, AikenMutants.vectors(aiken),
                java.util.Set.of("mint:Jot: ok__3"), AikenMutants.lenientSharedStateIn("InitJot {"));
        // ADR r12: the instance, object and key kinds, killed on SetOpen, Bump and Link (aTokenOfAnotherKind_isRefusedByTheKindGuard);
        // the node and Holding tags are REDECODE: dropped, Touch's and Bump's sealed expects still refuse a head, a retired
        // node and a note token over a keyed node.
        TxOut head = handleHead(new byte[0], 0);
        TxOut ret = at(BOB_TOK, retired(H_RETIRED, new byte[0], 0, BOBH), minAda);
        TxOut odd = at(NOTE_ID, node(H_NODE, new byte[0], 0, handle(ALICE, BOBH, vk(CAROL), 0)), minAda);
        PlutusData r = touch(used(BOBH, 3));
        PlutusData bump = PlutusData.constr(K_BUMP);
        // Exempt (#244 r4 C42): a keyed action's key-kind guard is implied by the key's binding. key_bound recomputes the id
        // as 0x4B ++ blake2b_224(instance ++ type ++ key), 29 bytes, so is_key_token holds whenever bound does: each guard is
        // a D10 group with its arm's bound (keyed_continues', retires' or the release's), killed by a verdict (a token of
        // another kind) and confirmed member by member. Link has no bound: its guard is killed alone.
        var continues = java.util.Set.of("keyed:keyedContinues: bound");
        AikenMutants.assertKinds(built, "Keys", true, AikenMutants.vectors(aiken), java.util.Map.of(
                "kind:spend:Rename: kind.keyed", continues, "kind:spend:Reset: kind.keyed", continues,
                "kind:spend:Touch: kind.keyed", continues, "kind:spend:Retire: kind.keyed", java.util.Set.of("keyed:retires: bound")), List.of(
                        new AikenMutants.Vector(null, spend(touchTx(head, r, head), head, r)),
                        new AikenMutants.Vector(null, spend(touchTx(ret, r, ret), ret, r)),
                        new AikenMutants.Vector(null, spend(nodeTx(odd, bump).with(t -> t.signers.add(ALICE)), odd, bump))));
        AikenMutants.assertGroupKilled(built, "Keys", true, AikenMutants.vectors(aiken), java.util.Set.of(
                "spend:Tear: ok__3",
                "spend:Tear: ok__2"));
        // F33: the contract code that masks allocated (tear pays ctx.balance), mutated to leave a lovelace unallocated.
        AikenMutants.assertMaskBroken(built, "Keys", true, java.util.Set.of("spend:Tear: ok__3"),
                "lib/t/aiken/keys/transitions.ak", AikenMutants.inFn("tear", "s__.owner, ctx.balance)", "s__.owner, ctx.balance - 1)"),
                AikenMutants.vectors(aiken));
    }
}
