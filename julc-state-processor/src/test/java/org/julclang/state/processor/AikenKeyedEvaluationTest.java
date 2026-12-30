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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import static org.julclang.state.processor.AikenOwnedEvaluationTest.b;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.i;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.ref;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.token;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.wallet;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M3, keyed objects evaluated (ADR-0016): the Registry fixture (examples/registry) built by both backends (traces
 * on, and off for the budgets). The instance's creation with its list heads, each insert (after a head or a node; signed
 * key; payable; shared), the removal, the node actions (continuing, with a result, by quorum), the retiring and removing
 * destroys and Link, each run on the same contexts with the same verdict and traces, each check broken on its own.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenKeyedEvaluationTest {

    static final byte[] POLICY = AikenEvaluationOrderTest.fill(28, 0x7A);
    static final byte[] ADMIN = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] ALICE = AikenEvaluationOrderTest.fill(28, 0x0C);
    static final byte[] BOB = AikenEvaluationOrderTest.fill(28, 0x0B);
    static final byte[] CAROL = AikenEvaluationOrderTest.fill(28, 0x0D);
    static final TxOutRef SEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.ONE);
    static final byte[] INSTANCE = AikenMigrationEvaluationTest.instanceId(SEED);
    static final byte[] T_BALLOT = typeId("Ballot");
    static final byte[] T_ENTRY = typeId("Entry");
    static final TxOutRef STATE_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2B)), BigInteger.ZERO);
    static final TxOutRef ANCHOR = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x41)), BigInteger.ZERO);
    static final TxOutRef NODE = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x42)), BigInteger.ONE);
    static final TxOutRef FUNDS = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x43)), BigInteger.TWO);
    static final BigInteger FROM = AikenEvaluationOrderTest.T0;
    static final BigInteger TO = FROM.add(AikenEvaluationOrderTest.WINDOW);

    /** Holding tags: Ballot head 0, node 1, retired 2; Entry head 3, node 4, retired 5. */
    static final int B_HEAD = 0, B_NODE = 1, B_RETIRED = 2, E_HEAD = 3, E_NODE = 4, E_RETIRED = 5;
    /** Lifecycle: CreateInstance 0, BurnInstance 1, Insert_cast 2, Insert_claim 3, Insert_grant 4, Remove_Entry 5. */
    static final int CREATE = 0, BURN = 1, CAST = 2, CLAIM = 3, GRANT = 4, REMOVE = 5;
    /** Calls: SetOpen 0, Change 1, Upgrade 2, Withdraw 3, Recover 4, Leave 5, Release 6, Retire 7, Link 8. */
    static final int SET_OPEN = 0, CHANGE = 1, UPGRADE = 2, WITHDRAW = 3, RECOVER = 4, LEAVE = 5, RELEASE = 6, RETIRE = 7, LINK = 8;

    static Program julc, aiken, julcQuiet, aikenQuiet;
    static long minAda;
    static AikenBackendEndToEndTest.Built traced;

    @BeforeAll
    static void build() throws Exception {
        traced = AikenBackendEndToEndTest.build("registry", true);
        assertTrue(traced.result().success(), traced.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(traced, "Registry", true);
        aiken = AikenEvaluationOrderTest.loadAiken(traced.result().out(), "t.aiken.RegistryValidator");
        minAda = AikenMigrationEvaluationTest.minAda(traced, "registry");
        var quiet = AikenBackendEndToEndTest.build("registry", false);
        assertTrue(quiet.result().success(), quiet.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(quiet, "Registry");
        aikenQuiet = AikenEvaluationOrderTest.loadAiken(quiet.result().out(), "t.aiken.RegistryValidator");
        var src = List.of(AikenTestSupport.source("t/aiken/Registry.java",
                AikenTestSupport.marked(AikenTestSupport.resource("aiken/registry/Registry.java.txt"), null)));
        var r = AikenTestSupport.compile(src, List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.RegistryValidator");
        var q = AikenTestSupport.compile(src, List.of("-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(q.success(), q.errors().toString());
        julcQuiet = AikenEvaluationOrderTest.load(q.out(), "t.aiken.RegistryValidator");
    }

    // ------------------------------------------------------------------ data

    static byte[] typeId(String name) {
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[n.length + 1];
        out[0] = (byte) n.length;
        System.arraycopy(n, 0, out, 1, n.length);
        return out;
    }

    /** 0x4B ++ blake2b_224(instance ++ typeId ++ key). */
    static byte[] keyId(byte[] instance, byte[] typeId, byte[] key) {
        byte[] all = new byte[instance.length + typeId.length + key.length];
        System.arraycopy(instance, 0, all, 0, instance.length);
        System.arraycopy(typeId, 0, all, instance.length, typeId.length);
        System.arraycopy(key, 0, all, instance.length + typeId.length, key.length);
        byte[] h = com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash224(all);
        byte[] id = new byte[29];
        id[0] = 0x4B;
        System.arraycopy(h, 0, id, 1, 28);
        return id;
    }

    static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static PlutusData state(boolean open) {
        return PlutusData.constr(0, b(ADMIN), PlutusData.constr(open ? 1 : 0));
    }

    static PlutusData head(int tag, byte[] next, long linkedAt) {
        return PlutusData.constr(tag, b(INSTANCE), b(next), i(linkedAt));
    }

    static PlutusData node(int tag, byte[] next, long linkedAt, PlutusData value) {
        return PlutusData.constr(tag, b(INSTANCE), b(next), i(linkedAt), value);
    }

    static PlutusData retired(int tag, byte[] next, long linkedAt, byte[] key) {
        return PlutusData.constr(tag, b(INSTANCE), b(next), i(linkedAt), b(key));
    }

    static PlutusData ballot(byte[] voter, long choice) {
        return PlutusData.constr(0, b(voter), i(choice));
    }

    static PlutusData entry(byte[] name, byte[] owner, long stake, long tier, List<byte[]> guardians, long needed) {
        var gs = new ArrayList<PlutusData>();
        for (byte[] g : guardians) gs.add(b(g));
        return PlutusData.constr(0, b(name), b(owner), i(stake), i(tier), PlutusData.list(gs.toArray(new PlutusData[0])), i(needed));
    }

    /** A Ctx whose validFrom is not the range's (ctxOk alone fails). */
    static PlutusData ctxOff(byte[] caller, long received, long balance) {
        return PlutusData.constr(0, b(caller), i(received), i(balance), PlutusData.integer(FROM.add(BigInteger.ONE)), PlutusData.integer(TO));
    }

    static PlutusData ctx(byte[] caller, long received, long balance) {
        return PlutusData.constr(0, b(caller), i(received), i(balance), PlutusData.integer(FROM), PlutusData.integer(TO));
    }

    static Address script() {
        return new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty());
    }

    /** A UTxO at the script address holding {@code name} of the policy. */
    static TxOut at(byte[] name, PlutusData datum, long lovelace) {
        return AikenOwnedEvaluationTest.at(POLICY, name, datum, lovelace);
    }

    static Interval range(BigInteger from, BigInteger to) {
        return new Interval(new IntervalBound(new IntervalBoundType.Finite(from), true),
                new IntervalBound(new IntervalBoundType.Finite(to), false));
    }

    /** A canonical mint of this policy: names ascending (Value.merge prepends). */
    static Value mint(Object... nameQty) {
        var names = new ArrayList<byte[]>();
        var qty = new LinkedHashMap<String, Long>();
        for (int k = 0; k < nameQty.length; k += 2) {
            names.add((byte[]) nameQty[k]);
            qty.put(Arrays.toString((byte[]) nameQty[k]), ((Number) nameQty[k + 1]).longValue());
        }
        names.sort((x, y) -> Arrays.compareUnsigned(y, x));
        Value v = Value.zero();
        for (byte[] n : names) v = v.merge(token(POLICY, n, qty.get(Arrays.toString(n))));
        return v;
    }

    /** A payout to {@code to}, tagged with {@code tag} (I7). */
    static TxOut payout(byte[] to, long lovelace, TxOutRef tag) {
        return new TxOut(wallet(to), Value.lovelace(BigInteger.valueOf(lovelace)), new OutputDatum.OutputDatumInline(ref(tag)), Optional.empty());
    }

    static TxOut withRefScript(TxOut o) {
        return new TxOut(o.address(), o.value(), o.datum(), Optional.of(new ScriptHash(AikenEvaluationOrderTest.fill(28, 0x99))));
    }

    static TxOut toWallet(TxOut o) {
        return new TxOut(wallet(ALICE), o.value(), o.datum(), o.referenceScript());
    }

    static TxOut plus(TxOut o, long lovelace) {
        return new TxOut(o.address(), o.value().merge(Value.lovelace(BigInteger.valueOf(lovelace))), o.datum(), o.referenceScript());
    }

    /** A transaction, built for the mint or a spend; each vector changes a copy of a valid one. */
    static final class Tx {
        final List<TxInInfo> inputs = new ArrayList<>();
        final List<TxInInfo> refs = new ArrayList<>();
        final List<TxOut> outputs = new ArrayList<>();
        final List<byte[]> signers = new ArrayList<>();
        final Map<ScriptPurpose, PlutusData> redeemers = new LinkedHashMap<>();
        final Map<Credential, BigInteger> withdrawals = new LinkedHashMap<>();
        Value mint = Value.zero();
        Interval range = range(FROM, TO);

        Tx copy() {
            Tx t = new Tx();
            t.inputs.addAll(inputs);
            t.refs.addAll(refs);
            t.outputs.addAll(outputs);
            t.signers.addAll(signers);
            t.redeemers.putAll(redeemers);
            t.withdrawals.putAll(withdrawals);
            t.mint = mint;
            t.range = range;
            return t;
        }

        Tx with(Consumer<Tx> change) {
            Tx t = copy();
            change.accept(t);
            return t;
        }

        private ScriptContextTestBuilder fill(ScriptContextTestBuilder sb) {
            sb.validRange(range);
            for (var x : inputs) sb.input(x);
            for (var x : refs) sb.referenceInput(x);
            for (var x : outputs) sb.output(x);
            for (var s : signers) sb.signer(new PubKeyHash(s));
            for (var e : redeemers.entrySet()) sb.redeemerEntry(e.getKey(), e.getValue());
            for (var e : withdrawals.entrySet()) sb.withdrawal(e.getKey(), e.getValue());
            if (!mint.isEmpty()) sb.mint(mint);
            return sb;
        }

        PlutusData minting(PlutusData redeemer) {
            return fill(ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(redeemer)).buildPlutusData();
        }

        PlutusData spending(TxOutRef own, PlutusData datum, PlutusData redeemer) {
            return fill(ScriptContextTestBuilder.spending(own, datum).redeemer(redeemer)).buildPlutusData();
        }
    }

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = AikenRawContextGate.evaluate(julc, ctx), a = AikenRawContextGate.evaluate(aiken, ctx);
        AikenMutants.record(aiken, null, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    static void refused(PlutusData ctx, String... traces) {
        EvalResult j = same(ctx, false);
        assertEquals(List.of(traces), j.traces(), "JuLC traces " + j.traces());
    }

    static void accepted(PlutusData ctx) {
        same(ctx, true);
    }

    static PlutusData link() {
        return PlutusData.constr(LINK);
    }

    // ------------------------------------------------------------------ CreateInstance: the state and one head per type

    static TxOut stateOut(boolean open) {
        return at(INSTANCE, state(open), minAda);
    }

    static TxOut headOut(int tag, byte[] typeId, long lovelace) {
        return at(keyId(INSTANCE, typeId, new byte[0]), head(tag, new byte[0], 0), lovelace);
    }

    static TxOut noDatum(TxOut o) {
        return new TxOut(o.address(), o.value(), new OutputDatum.NoOutputDatum(), o.referenceScript());
    }

    /** {@code o} with a stray token "x" of the policy beside its own: canonical (names ascending; Value.merge prepends). */
    static TxOut stray(TxOut o, byte[] own) {
        Value v = Value.lovelace(o.value().lovelaceOf()).merge(token(POLICY, utf8("x"), 1)).merge(token(POLICY, own, 1));
        return new TxOut(o.address(), v, o.datum(), o.referenceScript());
    }

    static PlutusData create() {
        return PlutusData.constr(CREATE, ref(SEED), ctx(ADMIN, 0, 0));
    }

    static Tx createTx() {
        Tx t = new Tx();
        t.inputs.add(new TxInInfo(SEED, new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(20_000_000)),
                new OutputDatum.NoOutputDatum(), Optional.empty())));
        t.mint = mint(INSTANCE, 1, keyId(INSTANCE, T_BALLOT, new byte[0]), 1, keyId(INSTANCE, T_ENTRY, new byte[0]), 1);
        t.outputs.add(stateOut(true));
        t.outputs.add(headOut(B_HEAD, T_BALLOT, minAda));
        t.outputs.add(headOut(E_HEAD, T_ENTRY, minAda + 1));
        t.signers.add(ADMIN);
        return t;
    }

    @Test
    void create_withItsHeads() {
        accepted(createTx().minting(create()));
        accepted(createTx().with(t -> t.outputs.set(1, headOut(B_HEAD, T_BALLOT, minAda + 5))).minting(create()));
    }

    @Test
    void create_refusesEachCheckAlone() {
        byte[] bh = keyId(INSTANCE, T_BALLOT, new byte[0]), eh = keyId(INSTANCE, T_ENTRY, new byte[0]);
        refused(createTx().with(t -> t.inputs.clear()).minting(create()), "create: seedSpent");
        // mintOk: a fourth token, the instance minted twice (onesMinted fails), the instance missing
        refused(createTx().with(t -> t.mint = mint(INSTANCE, 1, bh, 1, eh, 1, utf8("x"), 1)).minting(create()), "create: mintOk");
        refused(createTx().with(t -> t.mint = mint(INSTANCE, 2, bh, 1, eh, 1)).minting(create()));
        refused(createTx().with(t -> t.mint = mint(bh, 1, eh, 1, utf8("x"), 1)).minting(create()), "create: mintOk");
        refused(createTx().with(t -> t.outputs.set(0, toWallet(stateOut(true)))).minting(create()), "create: shapeOk");
        refused(createTx().with(t -> t.outputs.set(0, withRefScript(stateOut(true)))).minting(create()), "create: shapeOk");
        refused(createTx().with(t -> t.signers.clear()).minting(create()), "create: ctxOk");
        refused(createTx().with(t -> t.outputs.set(0, stateOut(false))).minting(create()), "create: datumOk");
        refused(createTx().with(t -> t.outputs.set(0, plus(stateOut(true), 1))).minting(create()), "create: valueOk");
        // datumFits: an admin of 400 bytes (a hand-built signer; the state is over maxDatumBytes = 384)
        byte[] wide = AikenEvaluationOrderTest.fill(400, 0x0A);
        refused(createTx().with(t -> {
            t.outputs.set(0, at(INSTANCE, PlutusData.constr(0, b(wide), PlutusData.constr(1)), minAda));
            t.signers.add(wide);
        }).minting(PlutusData.constr(CREATE, ref(SEED), ctx(wide, 0, 0))), "create: datumOk");
        // the heads: no output (fails), two (fails), not inline (fails)
        refused(createTx().with(t -> t.outputs.remove(1)).minting(create()));
        refused(createTx().with(t -> t.outputs.add(headOut(B_HEAD, T_BALLOT, minAda))).minting(create()));
        refused(createTx().with(t -> t.outputs.set(2, noDatum(headOut(E_HEAD, T_ENTRY, minAda)))).minting(create()));
        // a head at a wallet, with a reference script, with another tag, next or linkedAt, under the deposit, a stray token
        refused(createTx().with(t -> t.outputs.set(1, toWallet(headOut(B_HEAD, T_BALLOT, minAda)))).minting(create()), "create: head_Ballot");
        refused(createTx().with(t -> t.outputs.set(2, withRefScript(headOut(E_HEAD, T_ENTRY, minAda)))).minting(create()), "create: head_Entry");
        refused(createTx().with(t -> t.outputs.set(1, at(bh, head(E_HEAD, new byte[0], 0), minAda))).minting(create()), "create: head_Ballot");
        refused(createTx().with(t -> t.outputs.set(1, at(bh, head(B_HEAD, utf8("a"), 0), minAda))).minting(create()), "create: head_Ballot");
        refused(createTx().with(t -> t.outputs.set(2, at(eh, head(E_HEAD, new byte[0], 1), minAda))).minting(create()), "create: head_Entry");
        refused(createTx().with(t -> t.outputs.set(1, headOut(B_HEAD, T_BALLOT, minAda - 1))).minting(create()), "create: head_Ballot");
        refused(createTx().with(t -> t.outputs.set(2, stray(headOut(E_HEAD, T_ENTRY, minAda), eh))).minting(create()), "create: head_Entry");
    }

    @Test
    void burn_takesNoKeyedToken() {
        accepted(new Tx().with(t -> t.mint = mint(INSTANCE, -1)).minting(PlutusData.constr(BURN)));
        refused(new Tx().with(t -> t.mint = mint(INSTANCE, -1, keyId(INSTANCE, T_ENTRY, utf8("alice")), -1)).minting(PlutusData.constr(BURN)));
        refused(new Tx().with(t -> t.mint = mint(INSTANCE, 1)).minting(PlutusData.constr(BURN)));
        refused(new Tx().minting(PlutusData.constr(BURN)));
    }

    // ------------------------------------------------------------------ Insert_cast: a ballot after the Ballot head

    static PlutusData cast(byte[] voter, long choice, PlutusData ctx) {
        return PlutusData.constr(CAST, b(INSTANCE), ref(ANCHOR), b(voter), i(choice), ctx);
    }

    static PlutusData castOk() {
        return cast(ALICE, 3, ctx(ALICE, 0, 0));
    }

    static final long LATE = AikenEvaluationOrderTest.T0.add(AikenEvaluationOrderTest.WINDOW).longValueExact();
    static final byte[] B_HEAD_TOK = keyId(INSTANCE, T_BALLOT, new byte[0]);
    static final byte[] E_HEAD_TOK = keyId(INSTANCE, T_ENTRY, new byte[0]);

    static TxOut ballotOut(byte[] next, long linkedAt, byte[] voter, long choice, long lovelace) {
        return at(keyId(INSTANCE, T_BALLOT, voter), node(B_NODE, next, linkedAt, ballot(voter, choice)), lovelace);
    }

    /** ALICE casts 3 after the Ballot head: the head is relinked to her key, her node takes the head's next (""). */
    static Tx castTx() {
        Tx t = new Tx();
        t.inputs.add(new TxInInfo(ANCHOR, at(B_HEAD_TOK, head(B_HEAD, new byte[0], 0), minAda)));
        t.refs.add(new TxInInfo(STATE_REF, stateOut(true)));
        t.redeemers.put(new ScriptPurpose.Spending(ANCHOR), link());
        t.mint = mint(keyId(INSTANCE, T_BALLOT, ALICE), 1);
        t.outputs.add(at(B_HEAD_TOK, head(B_HEAD, ALICE, LATE), minAda));
        t.outputs.add(ballotOut(new byte[0], LATE, ALICE, 3, minAda));
        t.signers.add(ALICE);
        return t;
    }

    static Interval bounds(boolean lowerFinite, boolean lowerIn, BigInteger upper, boolean upperIn) {
        return new Interval(new IntervalBound(lowerFinite ? new IntervalBoundType.Finite(FROM) : new IntervalBoundType.NegInf(), lowerIn),
                new IntervalBound(new IntervalBoundType.Finite(upper), upperIn));
    }

    @Test
    void cast_afterTheHead() {
        accepted(castTx().minting(castOk()));
        accepted(castTx().with(t -> t.outputs.set(0, plus(t.outputs.get(0), 7))).minting(castOk()));
    }

    @Test
    void cast_refusesEachCheckAlone() {
        byte[] tok = keyId(INSTANCE, T_BALLOT, ALICE);
        String ins = "createInsert_cast: insertOk";
        refused(castTx().with(t -> t.refs.set(0, new TxInInfo(STATE_REF, stateOut(false)))).minting(castOk()), "voting is closed");
        refused(castTx().minting(cast(ALICE, 10, ctx(ALICE, 0, 0))), "choose 0 to 9");
        refused(castTx().with(t -> t.refs.clear()).minting(castOk()));
        // The anchor: not spent, not spent with Link, at a wallet, of another instance, holding another token, not inline,
        // with another type's tag (key_of fails)
        refused(castTx().with(t -> t.inputs.clear()).minting(castOk()));
        refused(castTx().with(t -> t.redeemers.clear()).minting(castOk()));
        refused(castTx().with(t -> t.redeemers.put(new ScriptPurpose.Spending(ANCHOR), PlutusData.constr(CHANGE, i(1)))).minting(castOk()));
        refused(castTx().with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, toWallet(at(B_HEAD_TOK, head(B_HEAD, new byte[0], 0), minAda)))))
                .minting(castOk()));
        refused(castTx().with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, at(B_HEAD_TOK, PlutusData.constr(B_HEAD, b(utf8("other")),
                b(new byte[0]), i(0)), minAda)))).minting(castOk()));
        refused(castTx().with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, at(E_HEAD_TOK, head(B_HEAD, new byte[0], 0), minAda)))).minting(castOk()));
        refused(castTx().with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, noDatum(at(B_HEAD_TOK, head(B_HEAD, new byte[0], 0), minAda)))))
                .minting(castOk()));
        refused(castTx().with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, at(B_HEAD_TOK, head(E_HEAD, new byte[0], 0), minAda)))).minting(castOk()));
        // The link window (I54): wider than W, an open lower bound, a closed upper bound, no lower bound, an upper bound
        // below 2^32; the cooldown, and its end
        refused(castTx().with(t -> t.range = range(FROM.subtract(BigInteger.ONE), TO)).minting(castOk()));
        refused(castTx().with(t -> t.range = bounds(true, false, TO, false)).minting(castOk()));
        refused(castTx().with(t -> t.range = bounds(true, true, TO, true)).minting(castOk()));
        refused(castTx().with(t -> t.range = bounds(false, true, TO, false)).minting(castOk()));
        refused(castTx().with(t -> t.range = range(BigInteger.valueOf(4_294_000_000L), BigInteger.valueOf(4_294_967_295L))).minting(castOk()));
        refused(castTx().with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, at(B_HEAD_TOK, head(B_HEAD, new byte[0], FROM.longValueExact() - 59_999),
                minAda)))).minting(castOk()));
        accepted(castTx().with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, at(B_HEAD_TOK, head(B_HEAD, new byte[0], FROM.longValueExact() - 60_000),
                minAda)))).minting(castOk()));
        // placeOk: the key not below the anchor's next
        refused(castTx().with(t -> {
            t.inputs.set(0, new TxInInfo(ANCHOR, at(B_HEAD_TOK, head(B_HEAD, BOB, 0), minAda)));
            t.outputs.set(1, ballotOut(BOB, LATE, ALICE, 3, minAda));
        }).minting(castOk()), "inserted: placeOk", ins);
        refused(castTx().with(t -> t.mint = mint(tok, 1, utf8("x"), 1)).minting(castOk()), "inserted: mintOk", ins);
        // relinkOk: no relinked output (fails), another next or linkedAt, to a wallet, with a reference script, losing
        // lovelace, a stray token, not inline (fails)
        refused(castTx().with(t -> t.outputs.remove(0)).minting(castOk()));
        refused(castTx().with(t -> t.outputs.set(0, at(B_HEAD_TOK, head(B_HEAD, BOB, LATE), minAda))).minting(castOk()), "inserted: relinkOk", ins);
        refused(castTx().with(t -> t.outputs.set(0, at(B_HEAD_TOK, head(B_HEAD, ALICE, LATE - 1), minAda))).minting(castOk()),
                "inserted: relinkOk", ins);
        refused(castTx().with(t -> t.outputs.set(0, toWallet(t.outputs.get(0)))).minting(castOk()), "inserted: relinkOk", ins);
        refused(castTx().with(t -> t.outputs.set(0, withRefScript(t.outputs.get(0)))).minting(castOk()), "inserted: relinkOk", ins);
        refused(castTx().with(t -> t.outputs.set(0, at(B_HEAD_TOK, head(B_HEAD, ALICE, LATE), minAda - 1))).minting(castOk()),
                "inserted: relinkOk", ins);
        refused(castTx().with(t -> t.outputs.set(0, stray(t.outputs.get(0), B_HEAD_TOK))).minting(castOk()), "inserted: relinkOk", ins);
        refused(castTx().with(t -> t.outputs.set(0, noDatum(t.outputs.get(0)))).minting(castOk()));
        // The new node: none (fails), two (fails), not inline (fails), at a wallet, with a reference script, another next,
        // linkedAt or value, more lovelace
        refused(castTx().with(t -> t.outputs.remove(1)).minting(castOk()));
        refused(castTx().with(t -> t.outputs.add(t.outputs.get(1))).minting(castOk()));
        refused(castTx().with(t -> t.outputs.set(1, noDatum(t.outputs.get(1)))).minting(castOk()));
        refused(castTx().with(t -> t.outputs.set(1, toWallet(t.outputs.get(1)))).minting(castOk()), "inserted: shapeOk", ins);
        refused(castTx().with(t -> t.outputs.set(1, withRefScript(t.outputs.get(1)))).minting(castOk()), "inserted: shapeOk", ins);
        refused(castTx().with(t -> t.outputs.set(1, ballotOut(utf8("z"), LATE, ALICE, 3, minAda))).minting(castOk()), "inserted: datumOk", ins);
        refused(castTx().with(t -> t.outputs.set(1, ballotOut(new byte[0], 0, ALICE, 3, minAda))).minting(castOk()), "inserted: datumOk", ins);
        refused(castTx().with(t -> t.outputs.set(1, ballotOut(new byte[0], LATE, ALICE, 4, minAda))).minting(castOk()), "inserted: datumOk", ins);
        refused(castTx().with(t -> t.outputs.set(1, ballotOut(new byte[0], LATE, ALICE, 3, minAda + 1))).minting(castOk()), "inserted: valueOk", ins);
        // ctxOk: received on a non-payable insert; keySigned: the voter did not sign; a 27-byte key that signed
        refused(castTx().with(t -> t.outputs.set(1, ballotOut(new byte[0], LATE, ALICE, 3, minAda + 1))).minting(cast(ALICE, 3, ctx(ALICE, 1, 0))),
                "createInsert_cast: ctxOk");
        refused(castTx().with(t -> t.signers.set(0, BOB)).minting(cast(ALICE, 3, ctx(BOB, 0, 0))), "createInsert_cast: keySigned");
        byte[] short27 = Arrays.copyOf(ALICE, 27);
        refused(castTx().with(t -> {
            t.mint = mint(keyId(INSTANCE, T_BALLOT, short27), 1);
            t.outputs.set(0, at(B_HEAD_TOK, head(B_HEAD, short27, LATE), minAda));
            t.outputs.set(1, ballotOut(new byte[0], LATE, short27, 3, minAda));
            t.signers.add(short27);
        }).minting(cast(short27, 3, ctx(ALICE, 0, 0))), "createInsert_cast: keySigned");
    }

    @Test
    void cast_afterANode() {
        byte[] aTok = keyId(INSTANCE, T_BALLOT, ALICE);
        PlutusData carol = cast(CAROL, 1, ctx(CAROL, 0, 0));
        Tx t = new Tx();
        t.inputs.add(new TxInInfo(ANCHOR, ballotOut(new byte[0], 0, ALICE, 3, minAda)));
        t.refs.add(new TxInInfo(STATE_REF, stateOut(true)));
        t.redeemers.put(new ScriptPurpose.Spending(ANCHOR), link());
        t.mint = mint(keyId(INSTANCE, T_BALLOT, CAROL), 1);
        t.outputs.add(ballotOut(CAROL, LATE, ALICE, 3, minAda));
        t.outputs.add(ballotOut(new byte[0], LATE, CAROL, 1, minAda));
        t.signers.add(CAROL);
        accepted(t.minting(carol));
        refused(t.with(x -> {
            x.mint = mint(keyId(INSTANCE, T_BALLOT, BOB), 1);
            x.outputs.set(0, ballotOut(BOB, LATE, ALICE, 3, minAda));
            x.outputs.set(1, ballotOut(new byte[0], LATE, BOB, 1, minAda));
            x.signers.set(0, BOB);
        }).minting(cast(BOB, 1, ctx(BOB, 0, 0))), "inserted: placeOk", "createInsert_cast: insertOk");
        refused(t.with(x -> {
            x.mint = mint(aTok, 1);
            x.outputs.set(0, ballotOut(ALICE, LATE, ALICE, 3, minAda));
            x.outputs.set(1, ballotOut(new byte[0], LATE, ALICE, 1, minAda));
            x.signers.set(0, ALICE);
        }).minting(cast(ALICE, 1, ctx(ALICE, 0, 0))));   // ALICE again: her token in two outputs (the relink's uniqueOutput fails)
        Tx between = new Tx();
        between.inputs.add(new TxInInfo(ANCHOR, at(B_HEAD_TOK, head(B_HEAD, CAROL, 0), minAda)));
        between.refs.add(new TxInInfo(STATE_REF, stateOut(true)));
        between.redeemers.put(new ScriptPurpose.Spending(ANCHOR), link());
        between.mint = mint(keyId(INSTANCE, T_BALLOT, BOB), 1);
        between.outputs.add(at(B_HEAD_TOK, head(B_HEAD, BOB, LATE), minAda));
        between.outputs.add(ballotOut(CAROL, LATE, BOB, 2, minAda));
        between.signers.add(BOB);
        accepted(between.minting(cast(BOB, 2, ctx(BOB, 0, 0))));
        byte[] dave = AikenEvaluationOrderTest.fill(28, 0x0E);
        refused(between.with(x -> {
            x.mint = mint(keyId(INSTANCE, T_BALLOT, dave), 1);
            x.outputs.set(0, at(B_HEAD_TOK, head(B_HEAD, dave, LATE), minAda));
            x.outputs.set(1, ballotOut(CAROL, LATE, dave, 2, minAda));
            x.signers.set(0, dave);
        }).minting(cast(dave, 2, ctx(dave, 0, 0))), "inserted: placeOk", "createInsert_cast: insertOk");
        // The anchor node under another key's token (neighbour fails).
        refused(t.with(x -> x.inputs.set(0, new TxInInfo(ANCHOR, at(keyId(INSTANCE, T_BALLOT, BOB), node(B_NODE, new byte[0], 0, ballot(ALICE, 3)),
                minAda)))).minting(carol));
        // A retired anchor relinks too.
        accepted(t.with(x -> {
            x.inputs.set(0, new TxInInfo(ANCHOR, at(aTok, retired(B_RETIRED, new byte[0], 0, ALICE), minAda)));
            x.outputs.set(0, at(aTok, retired(B_RETIRED, CAROL, LATE, ALICE), minAda));
        }).minting(carol));
    }

    // ------------------------------------------------------------------ Insert_claim (payable, invariant, quorum shape)

    static final byte[] NAME = utf8("alice.ada");

    static PlutusData claim(byte[] name, long tier, List<byte[]> guardians, long needed, PlutusData ctx) {
        var gs = new ArrayList<PlutusData>();
        for (byte[] g : guardians) gs.add(b(g));
        return PlutusData.constr(CLAIM, b(INSTANCE), ref(ANCHOR), b(name), i(tier), PlutusData.list(gs.toArray(new PlutusData[0])), i(needed), ctx);
    }

    static TxOut entryOut(byte[] next, long linkedAt, PlutusData entry, byte[] name, long lovelace) {
        return at(keyId(INSTANCE, T_ENTRY, name), node(E_NODE, next, linkedAt, entry), lovelace);
    }

    static Tx claimTx(long tier, List<byte[]> guardians, long needed, long received) {
        Tx t = new Tx();
        t.inputs.add(new TxInInfo(ANCHOR, at(E_HEAD_TOK, head(E_HEAD, new byte[0], 0), minAda)));
        t.redeemers.put(new ScriptPurpose.Spending(ANCHOR), link());
        t.mint = mint(keyId(INSTANCE, T_ENTRY, NAME), 1);
        t.outputs.add(at(E_HEAD_TOK, head(E_HEAD, NAME, LATE), minAda));
        t.outputs.add(entryOut(new byte[0], LATE, entry(NAME, ALICE, received, tier, guardians, needed), NAME, minAda + received));
        t.signers.add(ALICE);
        return t;
    }

    @Test
    void claim_isPayable_andChecksTheNewEntry() {
        var gs = List.of(BOB, CAROL);
        accepted(claimTx(2, gs, 2, 4_000_000).minting(claim(NAME, 2, gs, 2, ctx(ALICE, 4_000_000, 0))));
        accepted(claimTx(0, gs, 1, 0).minting(claim(NAME, 0, gs, 1, ctx(ALICE, 0, 0))));
        refused(claimTx(2, gs, 2, -1).minting(claim(NAME, 2, gs, 2, ctx(ALICE, -1, 0))), "createInsert_claim: ctxOk");
        refused(claimTx(4, gs, 2, 0).minting(claim(NAME, 4, gs, 2, ctx(ALICE, 0, 0))), "createInsert_claim: invariant_0");
        refused(claimTx(1, List.of(CAROL, BOB), 1, 0).minting(claim(NAME, 1, List.of(CAROL, BOB), 1, ctx(ALICE, 0, 0))),
                "createInsert_claim: quorumShape_1");
        refused(claimTx(1, gs, 3, 0).minting(claim(NAME, 1, gs, 3, ctx(ALICE, 0, 0))), "createInsert_claim: quorumShape_1");
        byte[] empty = new byte[0];
        refused(claimTx(1, gs, 1, 0).with(t -> {
            t.mint = mint(keyId(INSTANCE, T_ENTRY, empty), 1);
            t.outputs.set(0, at(E_HEAD_TOK, head(E_HEAD, empty, LATE), minAda));
            t.outputs.set(1, entryOut(empty, LATE, entry(empty, ALICE, 0, 1, gs, 1), empty, minAda));
        }).minting(claim(empty, 1, gs, 1, ctx(ALICE, 0, 0))));
        byte[] long65 = AikenEvaluationOrderTest.fill(65, 0x61);
        refused(claimTx(1, gs, 1, 0).with(t -> {
            t.mint = mint(keyId(INSTANCE, T_ENTRY, long65), 1);
            t.outputs.set(0, at(E_HEAD_TOK, head(E_HEAD, long65, LATE), minAda));
            t.outputs.set(1, entryOut(new byte[0], LATE, entry(long65, ALICE, 0, 1, gs, 1), long65, minAda));
        }).minting(claim(long65, 1, gs, 1, ctx(ALICE, 0, 0))), "inserted: placeOk", "createInsert_claim: insertOk");
        refused(claimTx(1, gs, 1, 0).with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, at(E_HEAD_TOK, head(B_HEAD, new byte[0], 0), minAda))))
                .minting(claim(NAME, 1, gs, 1, ctx(ALICE, 0, 0))));
    }

    // ------------------------------------------------------------------ Insert_grant (shared, the admin's)

    static PlutusData grant(byte[] name, byte[] owner, PlutusData ctx) {
        return PlutusData.constr(GRANT, b(INSTANCE), ref(ANCHOR), b(name), b(owner), ctx);
    }

    static Tx grantTx() {
        Tx t = claimTx(0, List.of(BOB), 1, 0);
        t.refs.add(new TxInInfo(STATE_REF, stateOut(true)));
        t.outputs.set(1, entryOut(new byte[0], LATE, entry(NAME, BOB, 0, 0, List.of(BOB), 1), NAME, minAda));
        t.signers.set(0, ADMIN);
        return t;
    }

    @Test
    void grant_byTheAdmin() {
        accepted(grantTx().minting(grant(NAME, BOB, ctx(ADMIN, 0, 0))));
        refused(grantTx().with(t -> t.signers.set(0, ALICE)).minting(grant(NAME, BOB, ctx(ALICE, 0, 0))), "only the admin grants names");
        refused(grantTx().with(t -> t.refs.set(0, new TxInInfo(STATE_REF, stateOut(false)))).minting(grant(NAME, BOB, ctx(ADMIN, 0, 0))),
                "the registry is closed");
        refused(grantTx().with(t -> t.signers.clear()).minting(grant(NAME, BOB, ctx(ADMIN, 0, 0))), "createInsert_grant: ctxOk");
        refused(grantTx().with(t -> t.outputs.set(1, plus(t.outputs.get(1), 1))).minting(grant(NAME, BOB, ctx(ADMIN, 0, 0))), "inserted: valueOk",
                "createInsert_grant: insertOk");
        refused(grantTx().minting(PlutusData.constr(GRANT, b(utf8("other")), ref(ANCHOR), b(NAME), b(BOB), ctx(ADMIN, 0, 0))));
        byte[] short27 = Arrays.copyOf(BOB, 27);
        refused(grantTx().with(t -> t.outputs.set(1, entryOut(new byte[0], LATE, entry(NAME, short27, 0, 0, List.of(short27), 1), NAME, minAda)))
                .minting(grant(NAME, short27, ctx(ADMIN, 0, 0))), "createInsert_grant: quorumShape_1");
    }

    // ------------------------------------------------------------------ Remove_Entry, with Release spending the node

    static final byte[] E_TOK = keyId(INSTANCE, T_ENTRY, NAME);
    static final PlutusData ALICE_ENTRY = entry(NAME, ALICE, 1_000_000, 1, List.of(BOB, CAROL), 2);
    static final long NODE_ADA = 5_000_000;
    static final PolicyId PID = new PolicyId(POLICY);

    static PlutusData remove(TxOutRef anchor, TxOutRef removed) {
        return PlutusData.constr(REMOVE, ref(anchor), ref(removed));
    }

    static PlutusData release() {
        return PlutusData.constr(RELEASE, ctx(ALICE, 0, NODE_ADA));
    }

    static Tx removeTx() {
        Tx t = new Tx();
        t.inputs.add(new TxInInfo(ANCHOR, at(E_HEAD_TOK, head(E_HEAD, NAME, 0), minAda)));
        t.inputs.add(new TxInInfo(NODE, entryOut(new byte[0], 0, ALICE_ENTRY, NAME, NODE_ADA)));
        t.redeemers.put(new ScriptPurpose.Spending(ANCHOR), link());
        t.redeemers.put(new ScriptPurpose.Spending(NODE), release());
        t.redeemers.put(new ScriptPurpose.Minting(PID), remove(ANCHOR, NODE));
        t.mint = mint(E_TOK, -1);
        t.outputs.add(at(E_HEAD_TOK, head(E_HEAD, new byte[0], LATE), minAda));
        t.outputs.add(payout(ALICE, NODE_ADA, NODE));
        t.signers.add(ALICE);
        return t;
    }

    @Test
    void remove_relinksThePredecessor() {
        accepted(removeTx().minting(remove(ANCHOR, NODE)));
        byte[] other = utf8("aaa");
        PlutusData bobEntry = entry(other, BOB, 0, 0, List.of(BOB), 1);
        accepted(removeTx().with(x -> {
            x.inputs.set(0, new TxInInfo(ANCHOR, entryOut(NAME, 0, bobEntry, other, minAda)));
            x.inputs.set(1, new TxInInfo(NODE, entryOut(utf8("zzz"), 0, ALICE_ENTRY, NAME, NODE_ADA)));
            x.outputs.set(0, entryOut(utf8("zzz"), LATE, bobEntry, other, minAda));
        }).minting(remove(ANCHOR, NODE)));
    }

    @Test
    void remove_refusesEachCheckAlone() {
        PlutusData r = remove(ANCHOR, NODE);
        // distinct cannot fail alone (equivalent, see noSurvivingMutant): the same input as both fails neighbour (no Link).
        refused(removeTx().minting(remove(NODE, NODE)));
        refused(removeTx().with(t -> t.inputs.remove(1)).minting(r));
        refused(removeTx().with(t -> t.inputs.remove(0)).minting(r));
        refused(removeTx().with(t -> t.inputs.set(1, new TxInInfo(NODE, noDatum(entryOut(new byte[0], 0, ALICE_ENTRY, NAME, NODE_ADA))))).minting(r));
        // removedOk: a retired node, at a wallet, bound to another token, a head; no token of the policy (id_of fails)
        refused(removeTx().with(t -> t.inputs.set(1, new TxInInfo(NODE, at(E_TOK, retired(E_RETIRED, new byte[0], 0, NAME), NODE_ADA))))
                .minting(r), "remove_Entry: removedOk");
        refused(removeTx().with(t -> t.inputs.set(1, new TxInInfo(NODE, toWallet(entryOut(new byte[0], 0, ALICE_ENTRY, NAME, NODE_ADA)))))
                .minting(r), "remove_Entry: removedOk");
        refused(removeTx().with(t -> t.inputs.set(1, new TxInInfo(NODE, at(keyId(INSTANCE, T_ENTRY, utf8("bob")), node(E_NODE, new byte[0], 0,
                ALICE_ENTRY), NODE_ADA)))).minting(r), "remove_Entry: removedOk");
        refused(removeTx().with(t -> t.inputs.set(1, new TxInInfo(NODE, at(E_HEAD_TOK, head(E_HEAD, new byte[0], 0), NODE_ADA)))).minting(r),
                "remove_Entry: removedOk");
        refused(removeTx().with(t -> t.inputs.set(1, new TxInInfo(NODE, new TxOut(script(), Value.lovelace(BigInteger.valueOf(NODE_ADA)),
                new OutputDatum.OutputDatumInline(node(E_NODE, new byte[0], 0, ALICE_ENTRY)), Optional.empty())))).minting(r));
        refused(removeTx().with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, at(E_HEAD_TOK, head(E_HEAD, utf8("b"), 0), minAda)))).minting(r),
                "remove_Entry: adjacent");
        refused(removeTx().with(t -> t.redeemers.put(new ScriptPurpose.Spending(ANCHOR), release())).minting(r));
        refused(removeTx().with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, at(E_HEAD_TOK, head(E_HEAD, NAME, FROM.longValueExact() - 1), minAda))))
                .minting(r));
        refused(removeTx().with(t -> t.mint = Value.zero()).minting(r), "remove_Entry: burnOk");
        refused(removeTx().with(t -> t.mint = mint(E_TOK, -1, utf8("x"), 1)).minting(r), "remove_Entry: burnOk");
        refused(removeTx().with(t -> t.outputs.set(0, at(E_HEAD_TOK, head(E_HEAD, NAME, LATE), minAda))).minting(r), "remove_Entry: relinkOk");
        refused(removeTx().with(t -> t.outputs.set(0, at(E_HEAD_TOK, head(E_HEAD, new byte[0], 0), minAda))).minting(r), "remove_Entry: relinkOk");
        refused(removeTx().with(t -> t.outputs.set(0, at(E_HEAD_TOK, head(E_HEAD, new byte[0], LATE), minAda - 1))).minting(r),
                "remove_Entry: relinkOk");
        refused(removeTx().with(t -> t.outputs.remove(0)).minting(r));
        refused(removeTx().with(t -> t.outputs.add(entryOut(new byte[0], 0, ALICE_ENTRY, NAME, NODE_ADA))).minting(r), "remove_Entry: burned");
    }

    // ------------------------------------------------------------------ the node's spends

    static TxOut ballotIn(long lovelace) {
        return ballotOut(new byte[0], 0, ALICE, 3, lovelace);
    }

    static TxOut entryIn(long lovelace, PlutusData entry) {
        return entryOut(new byte[0], 0, entry, NAME, lovelace);
    }

    static Tx nodeTx(TxOut in, PlutusData redeemer) {
        Tx t = new Tx();
        t.inputs.add(new TxInInfo(NODE, in));
        if (redeemer != null) t.redeemers.put(new ScriptPurpose.Spending(NODE), redeemer);
        return t;
    }

    static PlutusData spend(Tx t, TxOut in, PlutusData redeemer) {
        return t.spending(NODE, ((OutputDatum.OutputDatumInline) in.datum()).datum(), redeemer);
    }

    static PlutusData spendAt(TxOutRef ref, Tx t, TxOut in, PlutusData redeemer) {
        return t.spending(ref, ((OutputDatum.OutputDatumInline) in.datum()).datum(), redeemer);
    }

    @Test
    void change_continuesTheBallot() {
        TxOut in = ballotIn(minAda + 2);
        PlutusData r = PlutusData.constr(CHANGE, i(7));
        String c = "Change: continues";
        Tx ok = nodeTx(in, r).with(t -> {
            t.outputs.add(ballotOut(new byte[0], 0, ALICE, 7, minAda + 2));
            t.signers.add(ALICE);
        });
        accepted(spend(ok, in, r));
        refused(spend(ok.with(t -> t.signers.clear()), in, r), "Change: signed_voter");
        refused(spend(ok, in, PlutusData.constr(CHANGE, i(-1))), "choose 0 to 9");
        refused(spend(ok.with(t -> t.outputs.clear()), in, r));
        refused(spend(ok.with(t -> t.outputs.add(t.outputs.get(0))), in, r));
        refused(spend(ok.with(t -> t.outputs.set(0, toWallet(t.outputs.get(0)))), in, r), "keyedContinues: sameAddress", c);
        refused(spend(ok.with(t -> t.outputs.set(0, ballotOut(new byte[0], 0, ALICE, 6, minAda + 2))), in, r), "keyedContinues: datumOk", c);
        // Another voter (the key) in the continuing ballot: datumOk alone (key_kept reads the method's result; its
        // contract-code group, noSurvivingMutant).
        refused(spend(ok.with(t -> t.outputs.set(0, at(keyId(INSTANCE, T_BALLOT, ALICE), node(B_NODE, new byte[0], 0, ballot(BOB, 7)), minAda + 2))),
                in, r), "keyedContinues: datumOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, ballotOut(utf8("z"), 0, ALICE, 7, minAda + 2))), in, r), "keyedContinues: datumOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, ballotOut(new byte[0], 1, ALICE, 7, minAda + 2))), in, r), "keyedContinues: datumOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, withRefScript(t.outputs.get(0)))), in, r), "keyedContinues: noRefScript", c);
        refused(spend(ok.with(t -> t.outputs.set(0, ballotOut(new byte[0], 0, ALICE, 7, minAda + 1))), in, r), "keyedContinues: valueOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, noDatum(t.outputs.get(0)))), in, r));
        TxOut wrong = at(keyId(INSTANCE, T_BALLOT, BOB), node(B_NODE, new byte[0], 0, ballot(ALICE, 3)), minAda + 2);
        refused(spend(nodeTx(wrong, r).with(t -> {
            t.outputs.add(at(keyId(INSTANCE, T_BALLOT, BOB), node(B_NODE, new byte[0], 0, ballot(ALICE, 7)), minAda + 2));
            t.signers.add(ALICE);
        }), wrong, r), "keyedContinues: keyBound(id, typeId, held, keyIndex)", c);
        TxOut poor = ballotIn(minAda - 1);
        refused(spend(nodeTx(poor, r).with(t -> {
            t.outputs.add(ballotOut(new byte[0], 0, ALICE, 7, minAda - 1));
            t.signers.add(ALICE);
        }), poor, r), "keyedContinues: valueOk", c);
        // Not dispatched: another type's redeemer, a head, a retired node, the instance.
        refused(spend(ok, in, PlutusData.constr(RECOVER, b(BOB))));
        TxOut head = at(B_HEAD_TOK, head(B_HEAD, new byte[0], 0), minAda);
        refused(spend(nodeTx(head, r).with(t -> t.signers.add(ALICE)), head, r));
        TxOut ret = at(keyId(INSTANCE, T_BALLOT, ALICE), retired(B_RETIRED, new byte[0], 0, ALICE), minAda);
        refused(spend(nodeTx(ret, r).with(t -> t.signers.add(ALICE)), ret, r));
        TxOut inst = at(INSTANCE, node(B_NODE, new byte[0], 0, ballot(ALICE, 3)), minAda);
        refused(spend(nodeTx(inst, r).with(t -> t.signers.add(ALICE)), inst, r));
    }

    @Test
    void upgrade_isPayable_andKeepsTheInvariant() {
        TxOut in = entryIn(NODE_ADA, ALICE_ENTRY);
        PlutusData r = PlutusData.constr(UPGRADE, i(3), ctx(ALICE, 2_000_000, NODE_ADA - minAda));
        Tx ok = nodeTx(in, r).with(t -> {
            t.outputs.add(entryIn(NODE_ADA + 2_000_000, entry(NAME, ALICE, 3_000_000, 3, List.of(BOB, CAROL), 2)));
            t.signers.add(ALICE);
        });
        accepted(spend(ok, in, r));
        refused(spend(ok.with(t -> t.signers.clear()), in, r), "Upgrade: signed_owner");
        refused(spend(ok, in, PlutusData.constr(UPGRADE, i(3), ctx(ALICE, 2_000_000, NODE_ADA))), "Upgrade: ctxOk");
        refused(spend(ok.with(t -> t.outputs.set(0, entryIn(NODE_ADA + 2_000_000, entry(NAME, ALICE, 3_000_000, 4, List.of(BOB, CAROL), 2)))),
                in, PlutusData.constr(UPGRADE, i(4), ctx(ALICE, 2_000_000, NODE_ADA - minAda))), "Upgrade: invariant_0");
        PlutusData bad = entry(NAME, ALICE, 1_000_000, 1, List.of(CAROL, BOB), 2);
        TxOut badIn = entryIn(NODE_ADA, bad);
        refused(spend(nodeTx(badIn, r).with(t -> {
            t.outputs.add(entryIn(NODE_ADA + 2_000_000, entry(NAME, ALICE, 3_000_000, 3, List.of(CAROL, BOB), 2)));
            t.signers.add(ALICE);
        }), badIn, r), "Upgrade: quorumShape_1");
    }

    @Test
    void withdraw_paysTheOwner() {
        TxOut in = entryIn(NODE_ADA, ALICE_ENTRY);
        PlutusData r = PlutusData.constr(WITHDRAW, i(400_000), ctx(ALICE, 0, NODE_ADA - minAda));
        Tx ok = nodeTx(in, r).with(t -> {
            t.outputs.add(entryIn(NODE_ADA - 400_000, entry(NAME, ALICE, 600_000, 1, List.of(BOB, CAROL), 2)));
            t.outputs.add(payout(ALICE, 400_000, NODE));
            t.signers.add(ALICE);
        });
        accepted(spend(ok, in, r));
        refused(spend(ok, in, PlutusData.constr(WITHDRAW, i(2_000_000), ctx(ALICE, 0, NODE_ADA - minAda))), "withdraw within the stake");
        refused(spend(ok.with(t -> t.outputs.remove(1)), in, r), "Withdraw: paid");
        refused(spend(ok.with(t -> t.outputs.set(0, plus(t.outputs.get(0), 1))), in, r), "keyedContinues: valueOk", "Withdraw: continues");
        refused(spend(ok.with(t -> t.outputs.set(0, plus(t.outputs.get(0), 1))), in, PlutusData.constr(WITHDRAW, i(400_000),
                ctx(ALICE, 1, NODE_ADA - minAda))), "Withdraw: ctxOk");
        refused(spend(ok.with(t -> t.signers.clear()), in, r), "Withdraw: signed_owner");
    }

    @Test
    void recover_byTheGuardians() {
        TxOut in = entryIn(NODE_ADA, ALICE_ENTRY);
        PlutusData r = PlutusData.constr(RECOVER, b(CAROL));
        Tx ok = nodeTx(in, r).with(t -> {
            t.outputs.add(entryIn(NODE_ADA, entry(NAME, CAROL, 1_000_000, 1, List.of(BOB, CAROL), 2)));
            t.signers.add(BOB);
            t.signers.add(CAROL);
        });
        accepted(spend(ok, in, r));
        refused(spend(ok.with(t -> t.signers.remove(1)), in, r), "Recover: quorum");
        refused(spend(ok.with(t -> t.outputs.set(0, entryIn(NODE_ADA, entry(NAME, ALICE, 1_000_000, 1, List.of(BOB, CAROL), 2)))), in, r),
                "keyedContinues: datumOk", "Recover: continues");
        refused(spend(ok.with(t -> t.outputs.set(0, entryIn(NODE_ADA, entry(NAME, CAROL, 1_000_000, 7, List.of(BOB, CAROL), 2)))), in, r),
                "keyedContinues: datumOk", "Recover: continues");
    }

    /** Each signature and Ctx check alone: the caller signs but is not the subject's key; a Ctx off the range. */
    @Test
    void nodeSpends_signatureAndCtxAlone() {
        TxOut b = ballotIn(minAda + 1_000_000);
        byte[] bt = keyId(INSTANCE, T_BALLOT, ALICE);
        Tx leave = nodeTx(b, null).with(t -> {
            t.outputs.add(at(bt, retired(B_RETIRED, new byte[0], 0, ALICE), minAda));
            t.outputs.add(payout(ALICE, 1_000_000, NODE));
            t.signers.add(BOB);
        });
        refused(spend(leave, b, PlutusData.constr(LEAVE, ctx(BOB, 0, 1_000_000))), "Leave: signed_voter");
        refused(spend(leave.with(t -> t.signers.set(0, ALICE)), b, PlutusData.constr(LEAVE, ctxOff(ALICE, 0, 1_000_000))), "Leave: ctxOk");
        TxOut e = entryIn(NODE_ADA, ALICE_ENTRY);
        Tx retire = nodeTx(e, null).with(t -> {
            t.outputs.add(at(E_TOK, retired(E_RETIRED, new byte[0], 0, NAME), minAda));
            t.outputs.add(payout(ALICE, NODE_ADA - minAda, NODE));
            t.signers.add(BOB);
        });
        refused(spend(retire, e, PlutusData.constr(RETIRE, ctx(BOB, 0, NODE_ADA - minAda))), "Retire: signed_owner");
        refused(spend(retire.with(t -> t.signers.set(0, ALICE)), e, PlutusData.constr(RETIRE, ctxOff(ALICE, 0, NODE_ADA - minAda))), "Retire: ctxOk");
        // Retire's allocation alone: an entry below the deposit leaves nothing to pay (balance -1, no payout), yet in - minAda != 0.
        TxOut poor = entryIn(minAda - 1, ALICE_ENTRY);
        PlutusData rp = PlutusData.constr(RETIRE, ctx(ALICE, 0, -1));
        refused(spend(nodeTx(poor, rp).with(t -> {
            t.outputs.add(at(E_TOK, retired(E_RETIRED, new byte[0], 0, NAME), minAda));
            t.signers.add(ALICE);
        }), poor, rp), "Retire: allocated");
        Tx release = removeTx().with(t -> t.signers.set(0, BOB));
        TxOut rin = release.inputs.get(1).resolved();
        refused(spend(release, rin, PlutusData.constr(RELEASE, ctx(BOB, 0, NODE_ADA))), "Release: signed_owner");
        refused(spend(removeTx(), rin, PlutusData.constr(RELEASE, ctxOff(ALICE, 0, NODE_ADA))), "Release: ctxOk");
        PlutusData up = PlutusData.constr(UPGRADE, i(3), ctx(BOB, 2_000_000, NODE_ADA - minAda));
        Tx upgrade = nodeTx(e, up).with(t -> {
            t.outputs.add(entryIn(NODE_ADA + 2_000_000, entry(NAME, ALICE, 3_000_000, 3, List.of(BOB, CAROL), 2)));
            t.signers.add(BOB);
        });
        refused(spend(upgrade, e, up), "Upgrade: signed_owner");
        PlutusData upOk = PlutusData.constr(UPGRADE, i(3), ctx(ALICE, 2_000_000, NODE_ADA - minAda));
        refused(spend(upgrade.with(t -> {
            t.signers.set(0, ALICE);
            t.outputs.set(0, plus(t.outputs.get(0), 1));
        }), e, upOk), "keyedContinues: valueOk", "Upgrade: continues");
        PlutusData wd = PlutusData.constr(WITHDRAW, i(400_000), ctx(BOB, 0, NODE_ADA - minAda));
        refused(spend(nodeTx(e, wd).with(t -> {
            t.outputs.add(entryIn(NODE_ADA - 400_000, entry(NAME, ALICE, 600_000, 1, List.of(BOB, CAROL), 2)));
            t.outputs.add(payout(ALICE, 400_000, NODE));
            t.signers.add(BOB);
        }), e, wd), "Withdraw: signed_owner");
    }

    /** The continuing entry's invariant, quorum shape and envelope alone, from hand-built nodes no insert writes. */
    @Test
    void nodeSpends_outputChecksAlone() {
        // tier 7 (invariant), guardians out of order (shape), 13 guardians (the envelope is over 384 bytes)
        PlutusData tier7 = entry(NAME, ALICE, 1_000_000, 7, List.of(BOB, CAROL), 2);
        PlutusData unsorted = entry(NAME, ALICE, 1_000_000, 1, List.of(CAROL, BOB), 2);
        var many = new ArrayList<byte[]>();
        for (int k = 1; k <= 13; k++) many.add(AikenEvaluationOrderTest.fill(28, 0x10 + k));
        PlutusData big = entry(NAME, ALICE, 1_000_000, 1, many, 1);
        for (PlutusData[] c : new PlutusData[][]{
                {tier7, entry(NAME, CAROL, 1_000_000, 7, List.of(BOB, CAROL), 2), PlutusData.bytes(utf8("Recover: invariant_0"))},
                {unsorted, entry(NAME, CAROL, 1_000_000, 1, List.of(CAROL, BOB), 2), PlutusData.bytes(utf8("Recover: quorumShape_1"))}}) {
            TxOut in = entryIn(NODE_ADA, c[0]);
            PlutusData r = PlutusData.constr(RECOVER, b(CAROL));
            refused(spend(nodeTx(in, r).with(t -> {
                t.outputs.add(entryIn(NODE_ADA, c[1]));
                t.signers.add(BOB);
                t.signers.add(CAROL);
            }), in, r), new String(((PlutusData.BytesData) c[2]).value(), java.nio.charset.StandardCharsets.UTF_8));
        }
        TxOut bigIn = entryIn(NODE_ADA, big);
        PlutusData r = PlutusData.constr(RECOVER, b(CAROL));
        refused(spend(nodeTx(bigIn, r).with(t -> {
            t.outputs.add(entryIn(NODE_ADA, entry(NAME, CAROL, 1_000_000, 1, many, 1)));
            t.signers.add(many.get(0));
        }), bigIn, r), "keyedContinues: fits", "Recover: continues");
        for (PlutusData[] c : new PlutusData[][]{
                {tier7, entry(NAME, ALICE, 600_000, 7, List.of(BOB, CAROL), 2), PlutusData.bytes(utf8("Withdraw: invariant_0"))},
                {unsorted, entry(NAME, ALICE, 600_000, 1, List.of(CAROL, BOB), 2), PlutusData.bytes(utf8("Withdraw: quorumShape_1"))}}) {
            TxOut in = entryIn(NODE_ADA, c[0]);
            PlutusData wd = PlutusData.constr(WITHDRAW, i(400_000), ctx(ALICE, 0, NODE_ADA - minAda));
            refused(spend(nodeTx(in, wd).with(t -> {
                t.outputs.add(entryIn(NODE_ADA - 400_000, c[1]));
                t.outputs.add(payout(ALICE, 400_000, NODE));
                t.signers.add(ALICE);
            }), in, wd), new String(((PlutusData.BytesData) c[2]).value(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    @Test
    void leave_retiresTheBallot() {
        TxOut in = ballotIn(minAda + 1_000_000);
        PlutusData r = PlutusData.constr(LEAVE, ctx(ALICE, 0, 1_000_000));
        byte[] tok = keyId(INSTANCE, T_BALLOT, ALICE);
        String c = "Leave: continues";
        Tx ok = nodeTx(in, r).with(t -> {
            t.outputs.add(at(tok, retired(B_RETIRED, new byte[0], 0, ALICE), minAda));
            t.outputs.add(payout(ALICE, 1_000_000, NODE));
            t.signers.add(ALICE);
        });
        accepted(spend(ok, in, r));
        TxOut bare = ballotIn(minAda);
        PlutusData r0 = PlutusData.constr(LEAVE, ctx(ALICE, 0, 0));
        accepted(spend(nodeTx(bare, r0).with(t -> {
            t.outputs.add(at(tok, retired(B_RETIRED, new byte[0], 0, ALICE), minAda + 3));
            t.signers.add(ALICE);
        }), bare, r0));
        refused(spend(ok.with(t -> t.signers.clear()), in, r), "Leave: signed_voter");
        refused(spend(ok, in, PlutusData.constr(LEAVE, ctx(ALICE, 0, 1_000_001))), "Leave: ctxOk");
        refused(spend(ok.with(t -> t.outputs.remove(1)), in, r), "Leave: paid");
        TxOut poor = ballotIn(minAda - 1);
        PlutusData rp = PlutusData.constr(LEAVE, ctx(ALICE, 0, -1));
        refused(spend(nodeTx(poor, rp).with(t -> {
            t.outputs.add(at(tok, retired(B_RETIRED, new byte[0], 0, ALICE), minAda));
            t.signers.add(ALICE);
        }), poor, rp), "Leave: allocated");
        refused(spend(ok.with(t -> t.outputs.remove(0)), in, r));
        refused(spend(ok.with(t -> t.outputs.set(0, toWallet(t.outputs.get(0)))), in, r), "retires: sameAddress", c);
        refused(spend(ok.with(t -> t.outputs.set(0, at(tok, retired(B_RETIRED, utf8("z"), 0, ALICE), minAda))), in, r), "retires: datumOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, at(tok, node(B_NODE, new byte[0], 0, ballot(ALICE, 3)), minAda))), in, r), "retires: datumOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, withRefScript(t.outputs.get(0)))), in, r), "retires: noRefScript", c);
        refused(spend(ok.with(t -> t.outputs.set(0, at(tok, retired(B_RETIRED, new byte[0], 0, ALICE), minAda - 1))), in, r), "retires: valueOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, stray(t.outputs.get(0), tok))), in, r), "retires: valueOk", c);
        refused(spend(ok.with(t -> t.outputs.set(0, noDatum(t.outputs.get(0)))), in, r));
        TxOut wrong = at(keyId(INSTANCE, T_BALLOT, BOB), node(B_NODE, new byte[0], 0, ballot(ALICE, 3)), minAda + 1_000_000);
        refused(spend(nodeTx(wrong, r).with(t -> {
            t.outputs.add(at(keyId(INSTANCE, T_BALLOT, BOB), retired(B_RETIRED, new byte[0], 0, ALICE), minAda));
            t.outputs.add(payout(ALICE, 1_000_000, NODE));
            t.signers.add(ALICE);
        }), wrong, r), "retires: keyBound(id, typeId, held, keyIndex)", c);
    }

    @Test
    void retire_retiresTheEntry() {
        TxOut in = entryIn(NODE_ADA, ALICE_ENTRY);
        PlutusData r = PlutusData.constr(RETIRE, ctx(ALICE, 0, NODE_ADA - minAda));
        Tx ok = nodeTx(in, r).with(t -> {
            t.outputs.add(at(E_TOK, retired(E_RETIRED, new byte[0], 0, NAME), minAda));
            t.outputs.add(payout(ALICE, NODE_ADA - minAda, NODE));
            t.signers.add(ALICE);
        });
        accepted(spend(ok, in, r));
        refused(spend(ok.with(t -> t.outputs.set(1, payout(ALICE, NODE_ADA - minAda - 1, NODE))), in, r), "Retire: paid");
        refused(spend(ok.with(t -> t.outputs.set(0, at(E_TOK, retired(B_RETIRED, new byte[0], 0, NAME), minAda))), in, r), "retires: datumOk",
                "Retire: continues");
        refused(spend(ok.with(t -> t.signers.clear()), in, r), "Retire: signed_owner");
    }

    @Test
    void release_onlyWithRemove() {
        Tx tx = removeTx();
        TxOut in = tx.inputs.get(1).resolved();
        PlutusData r = release();
        accepted(spend(tx, in, r));
        refused(spend(tx.with(t -> t.signers.clear()), in, r), "Release: signed_owner");
        refused(spend(tx, in, PlutusData.constr(RELEASE, ctx(ALICE, 0, NODE_ADA - minAda))), "Release: ctxOk");
        refused(spend(tx.with(t -> t.outputs.set(1, payout(ALICE, NODE_ADA - 1, NODE))), in, r), "Release: paid");
        refused(spend(tx.with(t -> t.mint = Value.zero()), in, r), "Release: burned");
        refused(spend(tx.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), remove(NODE, ANCHOR))), in, r), "Release: viaRemove");
        refused(spend(tx.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), PlutusData.constr(CREATE, ref(ANCHOR), ref(NODE)))), in, r),
                "Release: viaRemove");
        refused(spend(tx.with(t -> t.redeemers.remove(new ScriptPurpose.Minting(PID))), in, r));
        byte[] bobTok = keyId(INSTANCE, T_ENTRY, utf8("bob"));
        TxOut wrong = at(bobTok, node(E_NODE, new byte[0], 0, ALICE_ENTRY), NODE_ADA);
        refused(spend(tx.with(t -> {
            t.inputs.set(1, new TxInInfo(NODE, wrong));
            t.mint = mint(bobTok, -1);
        }), wrong, r), "Release: bound");
    }

    // ------------------------------------------------------------------ Link

    @Test
    void link_onlyForAStructuralOperationNamingIt() {
        Tx cast = castTx();
        TxOut head = cast.inputs.get(0).resolved();
        Tx withRd = cast.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), castOk()));
        accepted(spendAt(ANCHOR, withRd, head, link()));
        refused(spendAt(ANCHOR, withRd.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), PlutusData.constr(CAST, b(INSTANCE), ref(NODE),
                b(ALICE), i(3), ctx(ALICE, 0, 0)))), head, link()));
        refused(spendAt(ANCHOR, withRd.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), claim(NAME, 1, List.of(BOB), 1,
                ctx(ALICE, 0, 0)))), head, link()));
        refused(spendAt(ANCHOR, cast, head, link()));
        refused(spendAt(ANCHOR, cast.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), remove(ANCHOR, NODE))), head, link()));
        TxOut eHead = at(E_HEAD_TOK, head(E_HEAD, new byte[0], 0), minAda);
        Tx e = new Tx();
        e.inputs.add(new TxInInfo(ANCHOR, eHead));
        accepted(spendAt(ANCHOR, e.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), claim(NAME, 1, List.of(BOB), 1, ctx(ALICE, 0, 0)))),
                eHead, link()));
        accepted(spendAt(ANCHOR, e.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), grant(NAME, BOB, ctx(ADMIN, 0, 0)))), eHead, link()));
        accepted(spendAt(ANCHOR, e.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), remove(ANCHOR, NODE))), eHead, link()));
        refused(spendAt(ANCHOR, e.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), remove(NODE, ANCHOR))), eHead, link()));
        refused(spendAt(ANCHOR, e.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), castOk())), eHead, link()));
        // A mint redeemer that is not a constructor (op fails).
        refused(spendAt(ANCHOR, e.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), i(5))), eHead, link()));
        TxOut eNode = entryIn(NODE_ADA, ALICE_ENTRY);
        Tx en = new Tx().with(t -> {
            t.inputs.add(new TxInInfo(ANCHOR, eNode));
            t.redeemers.put(new ScriptPurpose.Minting(PID), remove(ANCHOR, NODE));
        });
        accepted(spendAt(ANCHOR, en, eNode, link()));
        TxOut eRet = at(E_TOK, retired(E_RETIRED, new byte[0], 0, NAME), minAda);
        accepted(spendAt(ANCHOR, en.with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, eRet))), eRet, link()));
        TxOut inst = stateOut(true);
        refused(spendAt(ANCHOR, en.with(t -> t.inputs.set(0, new TxInInfo(ANCHOR, inst))), inst, link()));
        TxOut bNode = ballotIn(minAda);
        accepted(spendAt(ANCHOR, new Tx().with(t -> {
            t.inputs.add(new TxInInfo(ANCHOR, bNode));
            t.redeemers.put(new ScriptPurpose.Minting(PID), castOk());
        }), bNode, link()));
        TxOut bRet = at(keyId(INSTANCE, T_BALLOT, ALICE), retired(B_RETIRED, new byte[0], 0, ALICE), minAda);
        accepted(spendAt(ANCHOR, new Tx().with(t -> {
            t.inputs.add(new TxInInfo(ANCHOR, bRet));
            t.redeemers.put(new ScriptPurpose.Minting(PID), castOk());
        }), bRet, link()));
    }

    /**
     * ADR r12 (review r3 C20): a token of another kind where the right one was: the instance's token 29 bytes long under
     * SetOpen, the head's 32 bytes long under Link. Both refuse; each kind guard's mutant accepts (noSurvivingMutant).
     */
    @Test
    void aTokenOfAnotherKind_isRefusedByTheKindGuard() {
        TxOut in = stateOut(true);
        PlutusData r = PlutusData.constr(SET_OPEN, PlutusData.constr(0));
        PlutusData setOpen = spend(nodeTx(in, r).with(t -> { t.outputs.add(stateOut(false)); t.signers.add(ADMIN); }), in, r);
        refused(AikenMutants.swap(setOpen, INSTANCE, AikenEvaluationOrderTest.fill(29, 0x4F)));
        TxOut eHead = at(E_HEAD_TOK, head(E_HEAD, new byte[0], 0), minAda);
        PlutusData link = spendAt(ANCHOR, new Tx().with(t -> {
            t.inputs.add(new TxInInfo(ANCHOR, eHead));
            t.redeemers.put(new ScriptPurpose.Minting(PID), claim(NAME, 1, List.of(BOB), 1, ctx(ALICE, 0, 0)));
        }), eHead, link());
        refused(AikenMutants.swap(link, E_HEAD_TOK, AikenEvaluationOrderTest.fill(32, 0x77)));
    }

    @Test
    void setOpen_byTheAdmin() {
        TxOut in = stateOut(true);
        PlutusData r = PlutusData.constr(SET_OPEN, PlutusData.constr(0));
        Tx ok = nodeTx(in, r).with(t -> {
            t.outputs.add(stateOut(false));
            t.signers.add(ADMIN);
        });
        accepted(spend(ok, in, r));
        refused(spend(ok.with(t -> t.signers.clear()), in, r), "SetOpen: signed_admin");
        refused(spend(ok.with(t -> t.outputs.set(0, stateOut(true))), in, r), "SetOpen: continues");
        TxOut node = ballotIn(minAda);
        refused(spend(nodeTx(node, r).with(t -> t.signers.add(ADMIN)), node, r));
    }

    // ------------------------------------------------------------------ ledger values out of order (#238 F20 / F9)

    /** {@code ctx} with {@code element} inserted into the inputs ({@code field} 0) or reference inputs (1) at {@code at}. */
    static PlutusData insertInput(PlutusData ctx, int field, int at, PlutusData element) {
        var info = AikenLedgerValueParityTest.txInfo(ctx);
        var ins = new ArrayList<>(((PlutusData.ListData) info.fields().get(field)).items());
        ins.add(at < 0 ? ins.size() : at, element);
        return AikenLedgerValueParityTest.withTxInfo(ctx, AikenLedgerValueParityTest.with(info, field, new PlutusData.ListData(ins)));
    }

    static int inputCount(PlutusData ctx, int field) {
        return ((PlutusData.ListData) AikenLedgerValueParityTest.txInfo(ctx).fields().get(field)).items().size();
    }

    /** A list element no ledger writes: JuLC's loops that read every element fail on it. */
    static final PlutusData MALFORMED = PlutusData.integer(0);

    /**
     * An input with its out-ref only (no resolved output), the out-ref another than any in {@code ctx}: it passes the reads
     * of {@code outRef} (the own-input search) and fails JuLC's {@code in.resolved()}, so it probes the loops over
     * outputs alone.
     */
    static PlutusData oneField(PlutusData ctx) {
        var info = AikenLedgerValueParityTest.txInfo(ctx);
        var in0 = AikenLedgerValueParityTest.constr(((PlutusData.ListData) info.fields().get(0)).items().get(0));
        var ref = AikenLedgerValueParityTest.with(AikenLedgerValueParityTest.constr(in0.fields().get(0)), 1, PlutusData.integer(99));
        return new PlutusData.ConstrData(0, List.of(ref));
    }

    /** An output whose value is not a map: JuLC's value reads fail on it. */
    static PlutusData malformedValueOutput(PlutusData ctx) {
        var outs = ((PlutusData.ListData) AikenLedgerValueParityTest.txInfo(ctx).fields().get(2)).items();
        return AikenLedgerValueParityTest.with(AikenLedgerValueParityTest.constr(outs.get(0)), 1, PlutusData.integer(0));
    }

    /** {@code ctx} with {@code element} inserted into its outputs at {@code at} (-1: last). */
    static PlutusData insertOutput(PlutusData ctx, int at, PlutusData element) {
        var info = AikenLedgerValueParityTest.txInfo(ctx);
        var outs = new ArrayList<>(((PlutusData.ListData) info.fields().get(2)).items());
        outs.add(at < 0 ? outs.size() : at, element);
        return AikenLedgerValueParityTest.withTxInfo(ctx, AikenLedgerValueParityTest.with(info, 2, new PlutusData.ListData(outs)));
    }

    /**
     * #238 review r5: where JuLC's loop reads every element, the Aiken twin does too, so a malformed element after the
     * match fails both (before, Aiken stopped at the match and accepted, or answered False where JuLC failed). Each probe
     * puts the malformed element after the match and before it.
     */
    @Test
    void malformedListElements_beforeAndAfterTheMatch_sameVerdicts() {
        // The spend preamble's own-input search (JuLC: ContextsLib.findOwnInput, every outRef read, the last match kept).
        TxOut bIn = ballotIn(minAda + 2);
        PlutusData change = PlutusData.constr(CHANGE, i(7));
        PlutusData chCtx = spend(nodeTx(bIn, change).with(t -> {
            t.outputs.add(ballotOut(new byte[0], 0, ALICE, 7, minAda + 2));
            t.signers.add(ALICE);
        }), bIn, change);
        accepted(chCtx);
        same(insertInput(chCtx, 0, -1, MALFORMED), false);
        same(insertInput(chCtx, 0, 0, MALFORMED), false);
        // objects.shared_state over the reference inputs (JuLC: sharedState reads every ref.resolved()).
        PlutusData castCtx = castTx().minting(castOk());
        accepted(castCtx);
        same(insertInput(castCtx, 1, -1, oneField(castCtx)), false);
        same(insertInput(castCtx, 1, 0, oneField(castCtx)), false);
        // keyed.no_output_with over the outputs (JuLC: noOutputWith reads every output's value).
        Tx rm = removeTx();
        PlutusData rmCtx = rm.minting(remove(ANCHOR, NODE));
        accepted(rmCtx);
        same(insertOutput(rmCtx, -1, malformedValueOutput(rmCtx)), false);
        same(insertOutput(rmCtx, 0, malformedValueOutput(rmCtx)), false);
        // keyed.only_burns over the policy's tokens (JuLC: onlyBurns reads every quantity): an offender (a mint) and a
        // quantity that is no integer, in both orders.
        PlutusData burnCtx = new Tx().with(t -> t.mint = mint(INSTANCE, -1)).minting(PlutusData.constr(BURN));
        accepted(burnCtx);
        var bad = new PlutusData.Pair(PlutusData.bytes(utf8("z")), PlutusData.bytes(utf8("q")));
        var offender = AikenLedgerValueParityTest.token(INSTANCE, 1);
        same(AikenLedgerValueParityTest.withMint(burnCtx, AikenLedgerValueParityTest.value(AikenLedgerValueParityTest.policy(POLICY, offender, bad))), false);
        same(AikenLedgerValueParityTest.withMint(burnCtx, AikenLedgerValueParityTest.value(AikenLedgerValueParityTest.policy(POLICY, bad, offender))), false);
    }


    /** {@code ctx} with input (or reference input) {@code index}'s value replaced by raw {@code v}. */
    /** {@code ctx} with the payment credential of input {@code index} of TxInfo field {@code field} (0 inputs, 1 references) replaced. */
    static PlutusData withInputCredential(PlutusData ctx, int field, int index, PlutusData credential) {
        var info = AikenLedgerValueParityTest.txInfo(ctx);
        var ins = new ArrayList<>(((PlutusData.ListData) info.fields().get(field)).items());
        var in = AikenLedgerValueParityTest.constr(ins.get(index));
        ins.set(index, AikenLedgerValueParityTest.with(in, 1, withCredential(in.fields().get(1), credential)));
        return AikenLedgerValueParityTest.withTxInfo(ctx, AikenLedgerValueParityTest.with(info, field, new PlutusData.ListData(ins)));
    }

    /** {@code ctx} with the payment credential of output {@code index} replaced. */
    static PlutusData withOutputCredential(PlutusData ctx, int index, PlutusData credential) {
        var info = AikenLedgerValueParityTest.txInfo(ctx);
        var outs = new ArrayList<>(((PlutusData.ListData) info.fields().get(2)).items());
        outs.set(index, withCredential(outs.get(index), credential));
        return AikenLedgerValueParityTest.withTxInfo(ctx, AikenLedgerValueParityTest.with(info, 2, new PlutusData.ListData(outs)));
    }

    private static PlutusData withCredential(PlutusData txOut, PlutusData credential) {
        var out = AikenLedgerValueParityTest.constr(txOut);
        var address = AikenLedgerValueParityTest.with(AikenLedgerValueParityTest.constr(out.fields().get(0)), 0, credential);
        return AikenLedgerValueParityTest.with(out, 0, address);
    }

    /**
     * A credential in every raw shape around {@code hash} (JuLC decodes a credential by switch, Aiken by `when`): the two
     * kinds, another tag, extra or missing fields, a non-bytes hash of each kind, a non-constructor.
     */
    static LinkedHashMap<String, PlutusData> credentialShapes(byte[] hash) {
        var m = new LinkedHashMap<String, PlutusData>();
        m.put("script", PlutusData.constr(1, b(hash)));
        m.put("key", PlutusData.constr(0, b(hash)));
        m.put("tag 2", PlutusData.constr(2, b(hash)));
        m.put("tag 7", PlutusData.constr(7, b(hash)));
        m.put("script, extra field", PlutusData.constr(1, b(hash), PlutusData.integer(0)));
        m.put("key, extra field", PlutusData.constr(0, b(hash), PlutusData.integer(0)));
        m.put("script, no field", PlutusData.constr(1));
        m.put("key, no field", PlutusData.constr(0));
        m.put("script, int hash", PlutusData.constr(1, PlutusData.integer(5)));
        m.put("key, int hash", PlutusData.constr(0, PlutusData.integer(5)));
        m.put("not a constructor", b(hash));
        return m;
    }

    static PlutusData withInputValue(PlutusData ctx, int field, int index, PlutusData v) {
        var info = AikenLedgerValueParityTest.txInfo(ctx);
        var ins = new ArrayList<>(((PlutusData.ListData) info.fields().get(field)).items());
        var in = AikenLedgerValueParityTest.constr(ins.get(index));
        var out = AikenLedgerValueParityTest.with(AikenLedgerValueParityTest.constr(in.fields().get(1)), 1, v);
        ins.set(index, AikenLedgerValueParityTest.with(in, 1, out));
        return AikenLedgerValueParityTest.withTxInfo(ctx, AikenLedgerValueParityTest.with(info, field, new PlutusData.ListData(ins)));
    }

    static PlutusData.Pair own(byte[] name, long q) {
        return AikenLedgerValueParityTest.policy(POLICY, AikenLedgerValueParityTest.token(name, q));
    }

    static final PlutusData.Pair HIGH_TOKEN = AikenLedgerValueParityTest.policy(AikenLedgerValueParityTest.HIGH,
            AikenLedgerValueParityTest.token(utf8("h"), 1));

    /**
     * Each M3 keyed and owned arm family reads ledger values by key, as JuLC does (never the stdlib's sorted lookups, which
     * stop at the first key above the one they look for). Every probe gives both validators the same verdict and traces.
     */
    @Test
    void ledgerValuesOutOfOrder_sameVerdicts() {
        // Keyed (Remove_Entry's burned): a second output holding the removed token after a larger policy. A sorted lookup
        // would miss it and accept; both refuse.
        Tx rm = removeTx().with(t -> t.outputs.add(payout(BOB, minAda, NODE)));
        PlutusData ctx = AikenLedgerValueParityTest.withOutputValue(rm.minting(remove(ANCHOR, NODE)), 2,
                AikenLedgerValueParityTest.value(AikenLedgerValueParityTest.ada(minAda), HIGH_TOKEN, own(E_TOK, 1)));
        refused(ctx, "remove_Entry: burned");
        // Keyed spend (Release's burned through the mint, Change's in_lovelace): the mint and the input's lovelace placed
        // after a larger policy; read by key, both accept.
        Tx rel = removeTx();
        PlutusData relCtx = AikenLedgerValueParityTest.withMint(spend(rel, rel.inputs.get(1).resolved(), release()),
                AikenLedgerValueParityTest.value(HIGH_TOKEN, own(E_TOK, -1)));
        accepted(relCtx);   // another policy's mint first: Release still sees its own burn
        TxOut bIn = ballotIn(minAda + 2);
        PlutusData change = PlutusData.constr(CHANGE, i(7));
        PlutusData chCtx = spend(nodeTx(bIn, change).with(t -> {
            t.outputs.add(ballotOut(new byte[0], 0, ALICE, 7, minAda + 2));
            t.signers.add(ALICE);
        }), bIn, change);
        accepted(withInputValue(chCtx, 0, 0, AikenLedgerValueParityTest.value(own(keyId(INSTANCE, T_BALLOT, ALICE), 1),
                AikenLedgerValueParityTest.ada(minAda + 2))));
        // Keyed insert (the anchor's token after a larger policy, the anchor's lovelace after its policy): read by key.
        PlutusData castCtx = castTx().minting(castOk());
        accepted(withInputValue(castCtx, 0, 0, AikenLedgerValueParityTest.value(own(B_HEAD_TOK, 1),
                AikenLedgerValueParityTest.ada(minAda))));
        same(withInputValue(castCtx, 0, 0, AikenLedgerValueParityTest.value(AikenLedgerValueParityTest.ada(minAda), HIGH_TOKEN,
                own(B_HEAD_TOK, 1))), true);
        // Owned (the @Shared state in a reference input, objects.shared_state): its thread token after a larger policy.
        same(withInputValue(castCtx, 1, 0, AikenLedgerValueParityTest.value(AikenLedgerValueParityTest.ada(minAda), HIGH_TOKEN,
                own(INSTANCE, 1))), true);
        // CreateInstance (onesMinted, the heads): the mint with a larger policy first.
        PlutusData cr = createTx().minting(create());
        same(AikenLedgerValueParityTest.withMint(cr, AikenLedgerValueParityTest.value(HIGH_TOKEN,
                AikenLedgerValueParityTest.policy(POLICY, AikenLedgerValueParityTest.token(INSTANCE, 1),
                        AikenLedgerValueParityTest.token(B_HEAD_TOK, 1), AikenLedgerValueParityTest.token(E_HEAD_TOK, 1)))), true);
    }

    // ------------------------------------------------------------------ D10 and budgets

    /**
     * Vectors for the group mutants behind the equivalents (review F21/F22): each group's checks removed together must
     * change a verdict. Remove_Entry naming one input as both anchor and removed (distinct, relinkOk, burned), and a
     * Release whose Ctx balance and payout are one lovelace short (ctxOk and allocated).
     */
    @Test
    void groupVectors_forTheEquivalents() {
        PlutusData self = entryOut(NAME, 0, ALICE_ENTRY, NAME, NODE_ADA).datum() instanceof OutputDatum.OutputDatumInline d ? d.datum() : null;
        Tx same = new Tx();
        same.inputs.add(new TxInInfo(NODE, at(E_TOK, self, NODE_ADA)));
        same.redeemers.put(new ScriptPurpose.Spending(NODE), link());
        same.mint = mint(E_TOK, -1);
        same.outputs.add(at(E_TOK, node(E_NODE, new byte[0], LATE, ALICE_ENTRY), NODE_ADA));
        // distinct is DEAD (pr-notes): this is its boundary vector, a remove whose anchor and removed node coincide (both
        // refuse); its group with relinkOk and burned is killed by a verdict (noSurvivingMutant).
        refused(same.minting(remove(NODE, NODE)), "remove_Entry: distinct");
        Tx rm = removeTx().with(t -> t.outputs.set(1, payout(ALICE, NODE_ADA - 1, NODE)));
        refused(spend(rm, rm.inputs.get(1).resolved(), PlutusData.constr(RELEASE, ctx(ALICE, 0, NODE_ADA - 1))), "Release: ctxOk");
    }

    /** Budgets (traces off), the same accepted contexts for both: the keyed arms (ADR-0026 M3 notes' table). */
    @Test
    void budget_keyedArms() {
        TxOut bIn = ballotIn(minAda + 2);
        PlutusData change = PlutusData.constr(CHANGE, i(7));
        TxOut lIn = ballotIn(minAda + 1_000_000);
        PlutusData leave = PlutusData.constr(LEAVE, ctx(ALICE, 0, 1_000_000));
        Tx rm = removeTx();
        Tx cast = castTx();
        var cases = new LinkedHashMap<String, PlutusData>();
        cases.put("CreateInstance (2 heads)", createTx().minting(create()));
        cases.put("Insert_cast (after the head)", cast.minting(castOk()));
        cases.put("Insert_claim (payable)", claimTx(2, List.of(BOB, CAROL), 2, 4_000_000).minting(claim(NAME, 2, List.of(BOB, CAROL), 2,
                ctx(ALICE, 4_000_000, 0))));
        cases.put("Remove_Entry", rm.minting(remove(ANCHOR, NODE)));
        cases.put("Link (anchor of Insert_cast)", spendAt(ANCHOR, cast.with(t -> t.redeemers.put(new ScriptPurpose.Minting(PID), castOk())),
                cast.inputs.get(0).resolved(), link()));
        cases.put("Change (keyed action)", spend(nodeTx(bIn, change).with(t -> {
            t.outputs.add(ballotOut(new byte[0], 0, ALICE, 7, minAda + 2));
            t.signers.add(ALICE);
        }), bIn, change));
        cases.put("Leave (retire)", spend(nodeTx(lIn, leave).with(t -> {
            t.outputs.add(at(keyId(INSTANCE, T_BALLOT, ALICE), retired(B_RETIRED, new byte[0], 0, ALICE), minAda));
            t.outputs.add(payout(ALICE, 1_000_000, NODE));
            t.signers.add(ALICE);
        }), lIn, leave));
        cases.put("Release (removing destroy)", spend(rm, rm.inputs.get(1).resolved(), release()));
        var lines = new ArrayList<String>();
        for (var e : cases.entrySet()) {
            EvalResult j = AikenRawContextGate.evaluate(julcQuiet, e.getValue()), a = AikenRawContextGate.evaluate(aikenQuiet, e.getValue());
            assertTrue(j.isSuccess() && a.isSuccess(), e.getKey() + ": " + j + " / " + a);
            lines.add(String.format("| %s | %,d | %,d | %,d | %,d |", e.getKey(), j.budgetConsumed().cpuSteps(), j.budgetConsumed().memoryUnits(),
                    a.budgetConsumed().cpuSteps(), a.budgetConsumed().memoryUnits()));
            assertTrue(a.budgetConsumed().memoryUnits() <= Math.max(j.budgetConsumed().memoryUnits(), 14_000_000L), e.getKey());
        }
        System.out.println("ADR-0026 M3 budgets (Registry):\n" + String.join("\n", lines));
    }


    /** D10: every generated conjunct of Registry's validator is killed by a vector here, but the listed equivalents. */
    @AfterAll
    @org.junit.jupiter.api.Timeout(value = AikenMutants.MUTATION_RUN_MINUTES, unit = java.util.concurrent.TimeUnit.MINUTES)
    static void noSurvivingMutant() throws Exception {
        AikenMutants.assertNoSurvivor(traced, "Registry", true, AikenMutants.vectors(aiken), p -> true, java.util.Set.of(
                // anchor == removed: prev and gone are one input, so relinked needs an output holding the removed token
                // (uniqueOutput fails without one) and burned refuses one: refused either way.
                "mint:Remove_Entry: ok__1",
                // Every Registry action copies its key field (change, upgrade, withdraw, recover keep voter / name).
                "keyed:keyedContinues: key_kept",
                // grant makes tier 0: its invariant (0 <= tier <= 3) always holds.
                "mint:Insert_grant: ok__3",
                // release pays ctx.balance to the owner, and ctxOk pins ctx.balance to the input's lovelace (received is 0).
                "spend:Release: ok__4"));
        // ADR r12: the instance and key kinds, killed on SetOpen and Link (aTokenOfAnotherKind_isRefusedByTheKindGuard); the
        // node tag is REDECODE: dropped, Change's sealed expect still refuses a retired ballot and a ballot head.
        PlutusData change = PlutusData.constr(CHANGE, i(7));
        TxOut bRet = at(keyId(INSTANCE, T_BALLOT, ALICE), retired(B_RETIRED, new byte[0], 0, ALICE), minAda);
        // Exempt (#244 r4 C42): a keyed action's key-kind guard is implied by the key's binding. key_bound recomputes the id
        // as 0x4B ++ blake2b_224(instance ++ type ++ key), 29 bytes, so is_key_token holds whenever bound does: each guard is
        // a D10 group with its arm's bound (keyed_continues', retires' or the release's), killed by a verdict (a token of
        // another kind) and confirmed member by member. Link has no bound: its guard is killed alone.
        var continues = java.util.Set.of("keyed:keyedContinues: bound");
        var retires = java.util.Set.of("keyed:retires: bound");
        AikenMutants.assertKinds(traced, "Registry", true, AikenMutants.vectors(aiken), java.util.Map.of(
                "kind:spend:Change: kind.keyed", continues, "kind:spend:Recover: kind.keyed", continues,
                "kind:spend:Upgrade: kind.keyed", continues, "kind:spend:Withdraw: kind.keyed", continues,
                "kind:spend:Leave: kind.keyed", retires, "kind:spend:Retire: kind.keyed", retires,
                "kind:spend:Release: kind.keyed", java.util.Set.of("spend:Release: check:bound")), List.of(
                        new AikenMutants.Vector(null, spend(nodeTx(bRet, change).with(t -> t.signers.add(ALICE)), bRet, change))));
        // The checks those reasons lean on, removed together, are killed (F21/F22).
        AikenMutants.assertGroupKilled(traced, "Registry", true, AikenMutants.vectors(aiken), java.util.Set.of(
                "mint:Remove_Entry: ok__1", "mint:Remove_Entry: ok__5",
                "mint:Remove_Entry: ok__6"));
        AikenMutants.assertGroupKilled(traced, "Registry", true, AikenMutants.vectors(aiken), java.util.Set.of(
                "spend:Release: ok__4",
                "spend:Release: ok__2"));
        // F33: the contract-masked entries, each with the contract code that masks it mutated (member by member).
        String lib = "lib/t/aiken/registry/transitions.ak";
        AikenMutants.assertMaskBroken(traced, "Registry", true, java.util.Set.of("spend:Release: ok__4"),
                lib, AikenMutants.inFn("release", "s__.owner, ctx.balance)", "s__.owner, ctx.balance - 1)"), AikenMutants.vectors(aiken));
        // grant makes tier 4 (its invariant: 0..3): refused with the invariant, accepted without it.
        AikenMutants.assertMaskBroken(traced, "Registry", true, java.util.Set.of("mint:Insert_grant: ok__3"), lib,
                AikenMutants.inFn("grant", "stake: 0, tier: 0,", "stake: 0, tier: 4,"),
                List.of(new AikenMutants.Vector(null, grantTx().with(t -> t.outputs.set(1, entryOut(new byte[0], LATE,
                        entry(NAME, BOB, 0, 4, List.of(BOB), 1), NAME, minAda))).minting(grant(NAME, BOB, ctx(ADMIN, 0, 0))))));
        // change rewrites the ballot's voter (its key): refused by key_kept, accepted without it (vector: a ballot naming BOB,
        // change_continuesTheBallot).
        AikenMutants.assertMaskBroken(traced, "Registry", true, java.util.Set.of("keyed:keyedContinues: key_kept"), lib,
                AikenMutants.inFn("change", "Ballot { ..s__, choice: choice }", "Ballot { voter: #\"" + java.util.HexFormat.of().formatHex(BOB)
                        + "\", choice: choice }"), AikenMutants.vectors(aiken));
    }
}
