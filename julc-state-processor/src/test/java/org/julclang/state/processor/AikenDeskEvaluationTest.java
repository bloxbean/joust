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
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.julclang.ledger.ScriptPurpose;

/**
 * ADR-0026 M3, owned objects in an asset-aware contract (ADR-0003 with ADR-0007): the Desk fixture built by both backends
 * (traces on). A folder's creation that accepts tokens (I31 at an @OwnedInit), owned actions that accept more or read what
 * the folder holds, a move with its value to another desk that admits it, the folder's invariant, and its destroy; each
 * on the same contexts with the same verdict and traces.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenDeskEvaluationTest {

    static final byte[] POLICY = AikenEvaluationOrderTest.fill(28, 0x6D);
    static final byte[] CLERK = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] ALICE = AikenEvaluationOrderTest.fill(28, 0x0C);
    static final byte[] BOB = AikenEvaluationOrderTest.fill(28, 0x0B);
    static final byte[] TP = AikenEvaluationOrderTest.fill(28, 0x7A);
    static final byte[] TN = {0x74, 0x6b};
    static final byte[] DESK_A = AikenEvaluationOrderTest.fill(32, 0x1A);
    static final byte[] DESK_B = AikenEvaluationOrderTest.fill(32, 0x1B);
    static final TxOutRef SEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.ONE);
    static final TxOutRef A_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2A)), BigInteger.ZERO);
    static final TxOutRef B_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2B)), BigInteger.ZERO);
    static final TxOutRef FOLDER = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3C)), BigInteger.ZERO);
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;

    static Program julc, aiken, julcQuiet, aikenQuiet;
    static long minAda;
    static byte[] folderId;
    static AikenBackendEndToEndTest.Built built;

    @BeforeAll
    static void build() throws Exception {
        built = AikenBackendEndToEndTest.build("desk", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(built, "Desk", true);
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.DeskValidator");
        String v = Files.readString(AikenTestSupport.validatorFile(built.project(), "desk"));
        var m = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(v);
        assertTrue(m.find());
        minAda = Long.parseLong(m.group(1));
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/desk/Desk.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Desk.java", java)),
                List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.DeskValidator");
        folderId = AikenOwnedEvaluationTest.objectId(SEED);
        var quiet = AikenBackendEndToEndTest.build("desk", false);
        assertTrue(quiet.result().success(), quiet.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(quiet, "Desk");
        aikenQuiet = AikenEvaluationOrderTest.loadAiken(quiet.result().out(), "t.aiken.DeskValidator");
        var q = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Desk.java", java)), List.of("-Ajulc.blueprint=false"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(q.success(), q.errors().toString());
        julcQuiet = AikenEvaluationOrderTest.load(q.out(), "t.aiken.DeskValidator");
    }

    /** D10: every generated conjunct of Desk's validator is killed by a vector here (equivalents listed with reasons). */
    @AfterAll
    @org.junit.jupiter.api.Timeout(value = AikenMutants.MUTATION_RUN_MINUTES, unit = java.util.concurrent.TimeUnit.MINUTES)
    static void noSurvivingMutant() throws Exception {
        // Equivalents (pr-notes): Start's invariant (a contract property: start always makes one page; the invariant kind is
        // killed alone in Add, Tear and Pass); Start's underInstance (objects.shared_state, computed before the conjunction,
        // fails on any instance id that is not 32 bytes, as JuLC's sharedState does: underInstance can never be false alone).
        AikenMutants.assertNoSurvivor(built, "Desk", true, AikenMutants.vectors(aiken), p -> true, java.util.Set.of(
                "mint:Start: ok__7", "mint:Start: ok__3"));
        // ADR r12: the instance and object kinds, killed on File and Add (aTokenOfAnotherKind_isRefusedByTheKindGuard).
        AikenMutants.assertKinds(built, "Desk", true, AikenMutants.vectors(aiken), java.util.Map.of(), List.of());
        // underInstance is DEAD: its group (the check removed and objects.shared_state made lenient on the id's length,
        // mutant statement:mint:Start: objects.shared_state lenient) is killed by a verdict on the 31-byte boundary vector.
        AikenMutants.assertGroupKilled(built, "Desk", true, AikenMutants.vectors(aiken),
                java.util.Set.of("mint:Start: ok__3"), AikenMutants::lenientSharedState);
        // F33: Start's invariant is contract-masked (start makes one page): start making none is refused with the
        // invariant and accepted without it.
        AikenMutants.assertMaskBroken(built, "Desk", true, java.util.Set.of("mint:Start: ok__7"), "lib/t/aiken/desk/transitions.ak",
                AikenMutants.inFn("start", "pages: 1 }", "pages: 0 }"),
                List.of(new AikenMutants.Vector(null, build(new Start(5, 5, 0, ctx(ALICE, 0, 0), DESK_A, TP, true, 1, true,
                        folderOut(DESK_A, folder(ALICE, 0), minAda, 5), ALICE)))));
    }

    // ------------------------------------------------------------------ data

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    static PlutusData ref(TxOutRef r) {
        return PlutusData.constr(0, b(r.txId().hash()), PlutusData.integer(r.index()));
    }

    static PlutusData desk(long filed) {
        return PlutusData.constr(0, b(CLERK), i(filed));
    }

    static PlutusData folder(byte[] owner, long pages) {
        return PlutusData.constr(0, b(owner), b(TP), b(TN), i(pages));
    }

    static PlutusData holding(byte[] instance, PlutusData value) {
        return PlutusData.constr(0, b(instance), value);
    }

    static PlutusData ctx(byte[] caller, long received, long balance) {
        return PlutusData.constr(0, b(caller), i(received), i(balance), PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
    }

    /** A value on the wire (the redeemer's assetsIn): {@code q} of the token, or none. */
    static PlutusData offered(long q) {
        return q == 0 ? PlutusData.map() : PlutusData.map(new PlutusData.Pair(b(TP), PlutusData.map(new PlutusData.Pair(b(TN), i(q)))));
    }

    static Interval window() {
        return new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false));
    }

    static Address script() {
        return new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty());
    }

    static Address wallet(byte[] key) {
        return new Address(new Credential.PubKeyCredential(new PubKeyHash(key)), Optional.empty());
    }

    static Value token(byte[] policy, byte[] name, long q) {
        return Value.singleton(new PolicyId(policy), new TokenName(name), BigInteger.valueOf(q));
    }

    /** In the ledger's order (JulcMap.insert prepends): lovelace, the own policy, the user token's policy. */
    static Value value(long lovelace, byte[] own, long tokens) {
        Value v = tokens == 0 ? Value.zero() : token(TP, TN, tokens);
        if (own != null) v = v.merge(token(POLICY, own, 1));
        return v.merge(Value.lovelace(BigInteger.valueOf(lovelace)));
    }

    static TxOut at(byte[] name, PlutusData datum, long lovelace, long tokens) {
        return new TxOut(script(), value(lovelace, name, tokens), new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    static TxOut payout(byte[] to, long lovelace, TxOutRef tag) {
        return new TxOut(wallet(to), Value.lovelace(BigInteger.valueOf(lovelace)), new OutputDatum.OutputDatumInline(ref(tag)), Optional.empty());
    }

    static EvalResult same(PlutusData ctx, boolean accepted) {
        EvalResult j = AikenRawContextGate.evaluate(julc, ctx), a = AikenRawContextGate.evaluate(aiken, ctx);
        AikenMutants.record(aiken, null, ctx);
        assertEquals(accepted, j.isSuccess(), "JuLC: " + j);
        assertEquals(accepted, a.isSuccess(), "Aiken: " + a);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + a);
        return j;
    }

    static void refused(PlutusData ctx, String trace) {
        EvalResult j = same(ctx, false);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
    }

    // ------------------------------------------------------------------ Start: a folder accepting tokens (I31 at an @OwnedInit)

    record Start(long qty, long offered, long received, PlutusData ctx, byte[] instance, byte[] policy, boolean seeded, long mint,
                 boolean withDesk, TxOut out, byte[] signer) {
        Start with(java.util.function.UnaryOperator<Start> f) {
            return f.apply(this);
        }
    }

    static Start start(long qty, long received) {
        return new Start(qty, qty, received, ctx(ALICE, received, 0), DESK_A, TP, true, 1, true,
                at(folderIdOf(), holding(DESK_A, folder(ALICE, 1)), minAda + received, qty), ALICE);
    }

    static byte[] folderIdOf() {
        return AikenOwnedEvaluationTest.objectId(SEED);
    }

    static PlutusData build(Start s) {
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).validRange(window())
                .redeemer(PlutusData.constr(2, ref(SEED), b(s.instance()), b(s.policy()), b(TN), i(s.qty()), s.ctx(), offered(s.offered())));
        if (s.seeded()) {
            sb.input(new TxInInfo(SEED, new TxOut(wallet(ALICE), value(20_000_000, null, 10), new OutputDatum.NoOutputDatum(), Optional.empty())));
        }
        if (s.withDesk()) sb.referenceInput(new TxInInfo(A_REF, at(DESK_A, desk(0), minAda, 0)));
        if (s.mint() != 0) sb.mint(token(POLICY, folderIdOf(), s.mint()));
        if (s.out() != null) sb.output(s.out());
        if (s.signer() != null) sb.signer(new PubKeyHash(s.signer()));
        return sb.buildPlutusData();
    }

    static TxOut folderOut(byte[] instance, PlutusData f, long lovelace, long tokens) {
        return at(folderIdOf(), holding(instance, f), lovelace, tokens);
    }

    @Test
    void start_acceptsTheOfferedTokens() {
        same(build(start(5, 0)), true);
        same(build(start(0, 0)), true);
        same(build(start(5, 2_000_000)), true);
        // What it accepted differs from what the redeemer offers (I31).
        refused(build(start(5, 0).with(s -> new Start(4, 5, 0, s.ctx(), s.instance(), s.policy(), true, 1, true,
                folderOut(DESK_A, folder(ALICE, 1), minAda, 4), ALICE))), "createStart: acceptedOk");
        // The output keeps fewer tokens, more, or an extra one of the own policy, or more lovelace.
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), s.instance(), s.policy(), true, 1, true,
                folderOut(DESK_A, folder(ALICE, 1), minAda, 4), ALICE))), "createStart: valueOk");
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), s.instance(), s.policy(), true, 1, true,
                folderOut(DESK_A, folder(ALICE, 1), minAda + 1, 5), ALICE))), "createStart: valueOk");
        TxOut junk = new TxOut(script(), value(minAda, folderIdOf(), 5).merge(token(POLICY, new byte[]{0x01}, 1)),
                new OutputDatum.OutputDatumInline(holding(DESK_A, folder(ALICE, 1))), Optional.empty());
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), s.instance(), s.policy(), true, 1, true, junk, ALICE))), null);
        // The datum (another owner, pages, or instance).
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), s.instance(), s.policy(), true, 1, true,
                folderOut(DESK_A, folder(BOB, 1), minAda, 5), ALICE))), "createStart: datumOk");
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), s.instance(), s.policy(), true, 1, true,
                folderOut(DESK_B, folder(ALICE, 1), minAda, 5), ALICE))), "createStart: datumOk");
        // The ctx alone (another balance), and the method's require.
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, ctx(ALICE, 0, 1), s.instance(), s.policy(), true, 1, true, s.out(), ALICE))),
                "createStart: ctxOk");
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), s.instance(), AikenEvaluationOrderTest.fill(27, 0x7A), true, 1, true,
                s.out(), ALICE))), "token policy must be 28 bytes");
        refused(build(start(5, 0).with(s -> new Start(-1, 0, 0, s.ctx(), s.instance(), s.policy(), true, 1, true, s.out(), ALICE))),
                "a quantity is never negative");
        // The seed not spent, the token minted twice, an instance id of another length, no desk, the output at a wallet.
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), s.instance(), s.policy(), false, 1, true, s.out(), ALICE))),
                "createStart: seedSpent");
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), s.instance(), s.policy(), true, 2, true, s.out(), ALICE))),
                "createStart: mintOk");
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), AikenEvaluationOrderTest.fill(31, 0x1A), s.policy(), true, 1, true,
                folderOut(AikenEvaluationOrderTest.fill(31, 0x1A), folder(ALICE, 1), minAda, 5), ALICE))), null);
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), s.instance(), s.policy(), true, 1, false, s.out(), ALICE))), null);
        TxOut atWallet = new TxOut(wallet(ALICE), value(minAda, folderIdOf(), 5), new OutputDatum.OutputDatumInline(holding(DESK_A,
                folder(ALICE, 1))), Optional.empty());
        refused(build(start(5, 0).with(s -> new Start(5, 5, 0, s.ctx(), s.instance(), s.policy(), true, 1, true, atWallet, ALICE))),
                "createStart: shapeOk");
    }

    /**
     * Boundary vectors for underInstance (DEAD): a folder opened under an instance id of 31 or 33 bytes, with a reference
     * input holding that token at the state address and a well-formed desk datum. Both validators refuse (shared_state /
     * JuLC's sharedState fail on the length before the conjunction).
     */
    @Test
    void start_underAnInstanceIdOfAnotherLength_isRefusedByBoth() {
        for (int len : new int[] {31, 33}) {
            byte[] x = AikenEvaluationOrderTest.fill(len, 0x1A);
            PlutusData ctx = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).validRange(window())
                    .redeemer(PlutusData.constr(2, ref(SEED), b(x), b(TP), b(TN), i(5), ctx(ALICE, 0, 0), offered(5)))
                    .input(new TxInInfo(SEED, new TxOut(wallet(ALICE), value(20_000_000, null, 10), new OutputDatum.NoOutputDatum(), Optional.empty())))
                    .referenceInput(new TxInInfo(A_REF, at(x, desk(0), minAda, 0)))
                    .mint(token(POLICY, folderIdOf(), 1)).output(folderOut(x, folder(ALICE, 1), minAda, 5)).signer(new PubKeyHash(ALICE))
                    .buildPlutusData();
            refused(ctx, null);
        }
    }

    /**
     * F24: an object's creation computes its exact value (insertCoin of MIN_ADA + ctx.received) as JuLC does, before the
     * conjunction: where insertCoin refuses the quantity (|q| >= 2^127) both fail untraced, whatever else is wrong.
     */
    @Test
    void start_aQuantityInsertCoinRefuses_failsUntraced_asJuLC() {
        BigInteger big = BigInteger.ONE.shiftLeft(127);
        for (BigInteger q : List.of(big.subtract(BigInteger.valueOf(minAda + 1)), big.subtract(BigInteger.valueOf(minAda)), big.shiftLeft(40),
                big.negate().subtract(BigInteger.valueOf(minAda + 1)))) {
            BigInteger quantity = q.add(BigInteger.valueOf(minAda));
            boolean fails = quantity.compareTo(big) >= 0 || quantity.compareTo(big.negate()) < 0;
            PlutusData huge = PlutusData.constr(0, b(ALICE), PlutusData.integer(q), i(0), PlutusData.integer(AikenEvaluationOrderTest.T0),
                    PlutusData.integer(AikenEvaluationOrderTest.T0.add(AikenEvaluationOrderTest.WINDOW)));
            for (boolean seeded : new boolean[] {true, false}) {
                EvalResult j = same(build(start(5, 0).with(s -> new Start(5, 5, 0, huge, s.instance(), s.policy(), seeded, 1, true, s.out(), ALICE))),
                        false);
                if (fails) assertEquals(List.of(), j.traces(), "JuLC fails at insertCoin, untraced (" + q + ")");
                else assertFalse(j.traces().isEmpty(), q + ": " + j.traces());
            }
        }
    }

    // ------------------------------------------------------------------ the folder's actions and destroy

    static final long IN = 5_000_000;

    /** Spends the folder (in desk A, {@code tokens} held) with {@code call}; outputs and mint as given. */
    static ScriptContextTestBuilder spendFolder(PlutusData call, PlutusData held, long in, long tokens, byte[] signer) {
        var sb = ScriptContextTestBuilder.spending(FOLDER, holding(DESK_A, held)).redeemer(call).validRange(window())
                .input(new TxInInfo(FOLDER, at(folderIdOf(), holding(DESK_A, held), in, tokens)));
        if (signer != null) sb.signer(new PubKeyHash(signer));
        return sb;
    }

    static PlutusData add(long qty, long offered, long received, TxOut out, byte[] signer) {
        PlutusData call = PlutusData.constr(2, i(qty), ctx(ALICE, received, IN - minAda), offered(offered));
        return spendFolder(call, folder(ALICE, 1), IN, 5, signer).output(out).buildPlutusData();
    }

    @Test
    void add_acceptsMoreTokens() {
        same(add(3, 3, 0, folderOut(DESK_A, folder(ALICE, 2), IN, 8), ALICE), true);
        same(add(3, 3, 1_000_000, folderOut(DESK_A, folder(ALICE, 2), IN + 1_000_000, 8), ALICE), true);
        refused(add(3, 3, 0, folderOut(DESK_A, folder(ALICE, 2), IN, 8), BOB), "Add: signed_owner");
        // Accepted differs from offered, the output keeps fewer tokens, another instance, another value.
        refused(add(3, 2, 0, folderOut(DESK_A, folder(ALICE, 2), IN, 7), ALICE), null);
        // #244 r7: the redeemer's assetsIn alone differs from the accepted tokens (the output keeps them): acceptedOk alone.
        refused(add(3, 2, 0, folderOut(DESK_A, folder(ALICE, 2), IN, 8), ALICE), null);
        refused(add(3, 4, 0, folderOut(DESK_A, folder(ALICE, 2), IN, 8), ALICE), null);
        refused(add(3, 3, 0, folderOut(DESK_A, folder(ALICE, 2), IN, 7), ALICE), null);
        refused(add(3, 3, 0, folderOut(DESK_B, folder(ALICE, 2), IN, 8), ALICE), null);
        refused(add(3, 3, 0, folderOut(DESK_A, folder(ALICE, 3), IN, 8), ALICE), null);
        refused(add(0, 0, 0, folderOut(DESK_A, folder(ALICE, 2), IN, 5), ALICE), "add at least one token");
        // The ctx alone (another balance).
        PlutusData badCtx = PlutusData.constr(2, i(3), ctx(ALICE, 0, IN), offered(3));
        refused(spendFolder(badCtx, folder(ALICE, 1), IN, 5, ALICE).output(folderOut(DESK_A, folder(ALICE, 2), IN, 8)).buildPlutusData(),
                "Add: ctxOk");
    }

    static PlutusData tear(long pages, long tokens, TxOut out, byte[] signer) {
        PlutusData call = PlutusData.constr(3, ctx(ALICE, 0, IN - minAda));
        return spendFolder(call, folder(ALICE, pages), IN, tokens, signer).output(out).buildPlutusData();
    }

    @Test
    void tear_readsWhatTheFolderHolds_andKeepsItsInvariant() {
        same(tear(2, 5, folderOut(DESK_A, folder(ALICE, 1), IN, 5), ALICE), true);
        // The invariant (at least one page) on the continuing folder.
        refused(tear(1, 5, folderOut(DESK_A, folder(ALICE, 0), IN, 5), ALICE), "Tear: invariant_0");
        refused(tear(2, 0, folderOut(DESK_A, folder(ALICE, 1), IN, 0), ALICE), "the folder holds no token");
        refused(tear(2, 5, folderOut(DESK_A, folder(ALICE, 1), IN, 5), BOB), "Tear: signed_owner");
        // A token taken out with the page (the value equation).
        refused(tear(2, 5, folderOut(DESK_A, folder(ALICE, 1), IN, 4), ALICE), null);
        PlutusData badCtx = PlutusData.constr(3, ctx(ALICE, 0, IN));
        refused(spendFolder(badCtx, folder(ALICE, 2), IN, 5, ALICE).output(folderOut(DESK_A, folder(ALICE, 1), IN, 5)).buildPlutusData(),
                "Tear: ctxOk");
    }

    static PlutusData shred(long tokens, long burn, byte[] signer, long paid) {
        PlutusData call = PlutusData.constr(5, ctx(ALICE, 0, IN));
        var sb = spendFolder(call, folder(ALICE, 1), IN, tokens, signer).output(payout(ALICE, paid, FOLDER));
        if (burn != 0) sb.mint(token(POLICY, folderIdOf(), burn));
        return sb.buildPlutusData();
    }

    @Test
    void shred_settlesAnEmptyFolder() {
        same(shred(0, -1, ALICE, IN), true);
        refused(shred(5, -1, ALICE, IN), "empty the folder first");
        refused(shred(0, -1, BOB, IN), "Shred: signed_owner");
        refused(shred(0, 0, ALICE, IN), null);
        refused(shred(0, -1, ALICE, IN - 1), null);
        PlutusData badCtx = PlutusData.constr(5, ctx(ALICE, 0, IN - 1));
        refused(spendFolder(badCtx, folder(ALICE, 1), IN, 0, ALICE).output(payout(ALICE, IN, FOLDER)).mint(token(POLICY, folderIdOf(), -1))
                .buildPlutusData(), "Shred: ctxOk");
    }

    // ------------------------------------------------------------------ pass (a move, with its tokens) and shelve (the admit)

    static PlutusData move(boolean folderSide, PlutusData pass, PlutusData shelve, TxOut folderOut, TxOut deskOut, PlutusData deskIn) {
        var sb = (folderSide ? ScriptContextTestBuilder.spending(FOLDER, holding(DESK_A, folder(ALICE, 3))).redeemer(pass)
                : ScriptContextTestBuilder.spending(B_REF, deskIn).redeemer(shelve)).validRange(window())
                .input(new TxInInfo(FOLDER, at(folderIdOf(), holding(DESK_A, folder(ALICE, 3)), IN, 5)))
                .input(new TxInInfo(B_REF, at(DESK_B, deskIn, minAda, 0)))
                .output(folderOut).output(deskOut).signer(new PubKeyHash(ALICE)).signer(new PubKeyHash(CLERK));
        if (folderSide) sb.redeemerEntry(new ScriptPurpose.Spending(B_REF), shelve);
        else sb.redeemerEntry(new ScriptPurpose.Spending(FOLDER), pass);
        return sb.buildPlutusData();
    }

    static PlutusData pass(byte[] into) {
        return PlutusData.constr(4, b(into), ctx(ALICE, 0, IN - minAda));
    }

    static PlutusData shelve(byte[] object) {
        return PlutusData.constr(1, b(object));
    }

    @Test
    void pass_andShelve_acceptTheSameMove() {
        TxOut fOut = folderOut(DESK_B, folder(ALICE, 3), IN, 5);
        TxOut dOut = at(DESK_B, desk(3), minAda, 0);
        for (boolean side : new boolean[] {true, false}) same(move(side, pass(DESK_B), shelve(folderIdOf()), fOut, dOut, desk(0)), true);
        // The folder side: its continuing Holding names desk A; its tokens left behind; into its own desk.
        refused(move(true, pass(DESK_B), shelve(folderIdOf()), folderOut(DESK_A, folder(ALICE, 3), IN, 5), dOut, desk(0)), null);
        refused(move(true, pass(DESK_B), shelve(folderIdOf()), folderOut(DESK_B, folder(ALICE, 3), IN, 4), dOut, desk(0)), null);
        // No input of desk A admits it: admittedBy fails first (JuLC computes it before the conjunction), untraced.
        refused(move(true, pass(DESK_A), shelve(folderIdOf()), folderOut(DESK_A, folder(ALICE, 3), IN, 5), dOut, desk(0)), null);
        // Desk B admits another object, or is spent with File.
        refused(move(true, pass(DESK_B), shelve(DESK_A), fOut, dOut, desk(0)), null);
        refused(move(true, pass(DESK_B), PlutusData.constr(0, i(1)), fOut, dOut, desk(0)), null);
        // Desk B's side: the folder moves elsewhere; desk B counts other pages; the clerk does not sign.
        refused(move(false, pass(DESK_A), shelve(folderIdOf()), fOut, dOut, desk(0)), "Shelve: arrives");
        refused(move(false, pass(DESK_B), shelve(folderIdOf()), fOut, at(DESK_B, desk(2), minAda, 0), desk(0)), null);
        PlutusData noClerk = ScriptContextTestBuilder.spending(B_REF, desk(0)).redeemer(shelve(folderIdOf())).validRange(window())
                .input(new TxInInfo(FOLDER, at(folderIdOf(), holding(DESK_A, folder(ALICE, 3)), IN, 5)))
                .input(new TxInInfo(B_REF, at(DESK_B, desk(0), minAda, 0))).output(fOut).output(dOut).signer(new PubKeyHash(ALICE))
                .redeemerEntry(new ScriptPurpose.Spending(FOLDER), pass(DESK_B)).buildPlutusData();
        refused(noClerk, "Shelve: signed_clerk");
    }

    // ------------------------------------------------------------------ the instance: create, file, burn

    static PlutusData file(long n, TxOut out, byte[] signer, boolean onFolder) {
        TxOutRef r = onFolder ? FOLDER : A_REF;
        TxOut in = onFolder ? at(folderIdOf(), holding(DESK_A, folder(ALICE, 1)), IN, 0) : at(DESK_A, desk(0), minAda, 0);
        var sb = ScriptContextTestBuilder.spending(r, onFolder ? holding(DESK_A, folder(ALICE, 1)) : desk(0)).redeemer(PlutusData.constr(0, i(n)))
                .validRange(window()).input(new TxInInfo(r, in)).output(out);
        if (signer != null) sb.signer(new PubKeyHash(signer));
        return sb.buildPlutusData();
    }

    /**
     * ADR r12 (review r3 C20): a token of another kind where the right one was: the instance's token 29 bytes long under
     * File, the folder's 32 bytes long under Add. Both refuse; each kind guard's mutant accepts (noSurvivingMutant).
     */
    @Test
    void aTokenOfAnotherKind_isRefusedByTheKindGuard() {
        refused(AikenMutants.swap(file(2, at(DESK_A, desk(2), minAda, 0), CLERK, false), DESK_A, AikenEvaluationOrderTest.fill(29, 0x4F)), null);
        refused(AikenMutants.swap(add(3, 3, 0, folderOut(DESK_A, folder(ALICE, 2), IN, 8), ALICE), folderIdOf(),
                AikenEvaluationOrderTest.fill(32, 0x77)), null);
    }

    @Test
    void theInstance_besideItsFolders() {
        same(file(2, at(DESK_A, desk(2), minAda, 0), CLERK, false), true);
        refused(file(2, at(DESK_A, desk(2), minAda, 0), ALICE, false), "File: signed_clerk");
        refused(file(0, at(DESK_A, desk(0), minAda, 0), CLERK, false), "file at least one");
        refused(file(2, at(DESK_A, desk(3), minAda, 0), CLERK, false), null);
        // An instance call on a folder, and a folder call on the instance: false.
        refused(file(2, at(DESK_A, desk(2), minAda, 0), CLERK, true), null);
        PlutusData onDesk = ScriptContextTestBuilder.spending(A_REF, desk(0)).redeemer(PlutusData.constr(3, ctx(CLERK, 0, 0)))
                .validRange(window()).input(new TxInInfo(A_REF, at(DESK_A, desk(0), minAda, 0))).output(at(DESK_A, desk(0), minAda, 0))
                .signer(new PubKeyHash(CLERK)).buildPlutusData();
        refused(onDesk, null);
        // Create and burn.
        var seed = AikenEvaluationOrderTest.SEED;
        byte[] id = AikenEvaluationOrderTest.seededId();
        java.util.function.BiFunction<Long, Long, PlutusData> create = (mint, lovelace) -> ScriptContextTestBuilder.minting(new PolicyId(POLICY))
                .redeemer(PlutusData.constr(0, ref(seed), ctx(CLERK, 0, 0))).validRange(window())
                .input(new TxInInfo(seed, new TxOut(wallet(CLERK), value(50_000_000, null, 0), new OutputDatum.NoOutputDatum(), Optional.empty())))
                .mint(token(POLICY, id, mint)).output(at(id, desk(0), lovelace, 0)).signer(new PubKeyHash(CLERK)).buildPlutusData();
        same(create.apply(1L, minAda), true);
        refused(create.apply(1L, minAda + 1), null);
        refused(create.apply(2L, minAda), null);
        PlutusData burn = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1)).validRange(window())
                .mint(token(POLICY, DESK_A, -1)).buildPlutusData();
        same(burn, true);
        refused(ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1)).validRange(window())
                .mint(token(POLICY, new byte[]{0x01}, -1)).buildPlutusData(), null);
    }

    /** Budgets (traces off), the same accepted contexts for both: the asset-aware owned arms (ADR-0026 M3 notes' table). */
    @Test
    void budget_ownedArmsWithAssets() {
        var cases = new java.util.LinkedHashMap<String, PlutusData>();
        cases.put("Start (accepts 5 tokens)", build(start(5, 0)));
        cases.put("Add (accepts 3 more)", add(3, 3, 0, folderOut(DESK_A, folder(ALICE, 2), IN, 8), ALICE));
        cases.put("Tear (reads Funds.held)", tear(2, 5, folderOut(DESK_A, folder(ALICE, 1), IN, 5), ALICE));
        cases.put("Pass (folder side of a move)", move(true, pass(DESK_B), shelve(folderIdOf()), folderOut(DESK_B, folder(ALICE, 3), IN, 5),
                at(DESK_B, desk(3), minAda, 0), desk(0)));
        cases.put("Shelve (desk side, arriving value)", move(false, pass(DESK_B), shelve(folderIdOf()), folderOut(DESK_B, folder(ALICE, 3), IN, 5),
                at(DESK_B, desk(3), minAda, 0), desk(0)));
        cases.put("Shred (owned destroy)", shred(0, -1, ALICE, IN));
        var lines = new java.util.ArrayList<String>();
        for (var e : cases.entrySet()) {
            EvalResult j = AikenRawContextGate.evaluate(julcQuiet, e.getValue()), a = AikenRawContextGate.evaluate(aikenQuiet, e.getValue());
            assertTrue(j.isSuccess() && a.isSuccess(), e.getKey() + ": " + j + " / " + a);
            lines.add(String.format("| %s | %,d | %,d | %,d | %,d |", e.getKey(), j.budgetConsumed().cpuSteps(), j.budgetConsumed().memoryUnits(),
                    a.budgetConsumed().cpuSteps(), a.budgetConsumed().memoryUnits()));
        }
        System.out.println("budgets (Desk):\n" + String.join("\n", lines));
    }

    // ------------------------------------------------------------------ D10: each check failing alone

    /** A ctx whose window starts a millisecond late: only ctxOk fails (the caller signs, the balance is right). */
    static PlutusData lateCtx(byte[] caller, long received, long balance) {
        return PlutusData.constr(0, b(caller), i(received), i(balance), PlutusData.integer(T0.add(BigInteger.ONE)),
                PlutusData.integer(T0.add(WINDOW)));
    }

    static PlutusData spend(TxOutRef r, PlutusData datum, TxOut in, PlutusData call, List<TxOut> outs, Value mint, byte[]... signers) {
        var sb = ScriptContextTestBuilder.spending(r, datum).redeemer(call).validRange(window()).input(new TxInInfo(r, in));
        for (TxOut o : outs) sb.output(o);
        if (mint != null) sb.mint(mint);
        for (byte[] k : signers) sb.signer(new PubKeyHash(k));
        return sb.buildPlutusData();
    }

    static PlutusData onFolder(PlutusData f, long tokens, PlutusData call, List<TxOut> outs, Value mint, byte[]... signers) {
        return spend(FOLDER, holding(DESK_A, f), at(folderIdOf(), holding(DESK_A, f), IN, tokens), call, outs, mint, signers);
    }

    @Test
    void eachCheck_failsAlone() {
        // The owner's signature alone: Bob's folder, Alice the caller (she signs; the ctx holds).
        refused(onFolder(folder(BOB, 1), 5, PlutusData.constr(2, i(3), ctx(ALICE, 0, IN - minAda), offered(3)),
                List.of(folderOut(DESK_A, folder(BOB, 2), IN, 8)), null, ALICE), "Add: signed_owner");
        refused(onFolder(folder(BOB, 2), 5, PlutusData.constr(3, ctx(ALICE, 0, IN - minAda)),
                List.of(folderOut(DESK_A, folder(BOB, 1), IN, 5)), null, ALICE), "Tear: signed_owner");
        refused(onFolder(folder(BOB, 1), 0, PlutusData.constr(5, ctx(ALICE, 0, IN)), List.of(payout(BOB, IN, FOLDER)),
                token(POLICY, folderIdOf(), -1), ALICE), "Shred: signed_owner");
        // The ctx alone (its window).
        refused(onFolder(folder(ALICE, 1), 0, PlutusData.constr(5, lateCtx(ALICE, 0, IN)), List.of(payout(ALICE, IN, FOLDER)),
                token(POLICY, folderIdOf(), -1), ALICE), "Shred: ctxOk");
        // The invariant on a continuing folder that held a broken one: Add keeps it broken.
        refused(onFolder(folder(ALICE, -5), 5, PlutusData.constr(2, i(3), ctx(ALICE, 0, IN - minAda), offered(3)),
                List.of(folderOut(DESK_A, folder(ALICE, -4), IN, 8)), null, ALICE), "Add: invariant_0");
        // Pass: the owner's signature, the ctx, the invariant, and into (desk A admits it, but it is the folder's own desk).
        refused(passCtx(folder(BOB, 3), pass(DESK_B), DESK_B, false, ALICE, CLERK), "Pass: signed_owner");
        refused(passCtx(folder(ALICE, 3), PlutusData.constr(4, b(DESK_B), lateCtx(ALICE, 0, IN - minAda)), DESK_B, false, ALICE, CLERK),
                "Pass: ctxOk");
        refused(passCtx(folder(ALICE, 0), pass(DESK_B), DESK_B, false, ALICE, CLERK), "Pass: invariant_0");
        refused(passCtx(folder(ALICE, 3), pass(DESK_A), DESK_A, true, ALICE, CLERK), "Pass: intoOk");
        // CreateInstance: the ctx, the seed, the address, a reference script, the datum, and a datum too large (a long caller).
        var seed = AikenEvaluationOrderTest.SEED;
        byte[] id = AikenEvaluationOrderTest.seededId();
        TxOut ok = at(id, desk(0), minAda, 0);
        same(createCtx(ctx(CLERK, 0, 0), true, ok, CLERK), true);
        refused(createCtx(lateCtx(CLERK, 0, 0), true, ok, CLERK), null);
        refused(createCtx(ctx(CLERK, 0, 0), false, ok, CLERK), null);
        refused(createCtx(ctx(CLERK, 0, 0), true, new TxOut(wallet(CLERK), ok.value(), ok.datum(), Optional.empty()), CLERK), null);
        refused(createCtx(ctx(CLERK, 0, 0), true, new TxOut(ok.address(), ok.value(), ok.datum(), Optional.of(new ScriptHash(POLICY))), CLERK),
                null);
        refused(createCtx(ctx(CLERK, 0, 0), true, at(id, desk(1), minAda, 0), CLERK), null);
        byte[] longKey = AikenEvaluationOrderTest.fill(200, 0x0D);
        refused(createCtx(ctx(longKey, 0, 0), true, at(id, PlutusData.constr(0, b(longKey), i(0)), minAda, 0), longKey), null);
    }

    static PlutusData createCtx(PlutusData ctx, boolean seeded, TxOut out, byte[] signer) {
        var seed = AikenEvaluationOrderTest.SEED;
        byte[] id = AikenEvaluationOrderTest.seededId();
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(0, ref(seed), ctx)).validRange(window())
                .mint(token(POLICY, id, 1)).output(out).signer(new PubKeyHash(signer));
        if (seeded) sb.input(new TxInInfo(seed, new TxOut(wallet(signer), value(50_000_000, null, 0), new OutputDatum.NoOutputDatum(),
                Optional.empty())));
        return sb.buildPlutusData();
    }

    /** The folder's side of a move into {@code into} (desk A or B, which admits it with Shelve, its clerk signing). */
    static PlutusData passCtx(PlutusData f, PlutusData call, byte[] into, boolean intoA, byte[]... signers) {
        TxOutRef deskRef = intoA ? A_REF : B_REF;
        var sb = ScriptContextTestBuilder.spending(FOLDER, holding(DESK_A, f)).redeemer(call).validRange(window())
                .input(new TxInInfo(FOLDER, at(folderIdOf(), holding(DESK_A, f), IN, 5)))
                .input(new TxInInfo(deskRef, at(into, desk(0), minAda, 0)))
                .output(folderOut(into, f, IN, 5)).output(at(into, desk(1), minAda, 0))
                .redeemerEntry(new ScriptPurpose.Spending(deskRef), shelve(folderIdOf()));
        for (byte[] k : signers) sb.signer(new PubKeyHash(k));
        return sb.buildPlutusData();
    }
}
