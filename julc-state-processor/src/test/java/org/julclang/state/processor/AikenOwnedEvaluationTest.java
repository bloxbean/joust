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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M3, owned objects evaluated (ADR-0003): the Bank fixture (examples/bank) built by both backends (traces on).
 * An account's creation under an instance (the bank's state from a reference input), its actions (the object's kind,
 * its Holding, its continuing output under the same instance) and its destroy (allocated, burned, paid), each run on
 * the same contexts with the same verdict and traces, and the instance's own actions beside them.
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenOwnedEvaluationTest {

    static final byte[] POLICY = AikenEvaluationOrderTest.fill(28, 0x6B);
    static final byte[] ADMIN = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] ALICE = AikenEvaluationOrderTest.fill(28, 0x0C);
    static final byte[] BOB = AikenEvaluationOrderTest.fill(28, 0x0B);
    static final byte[] INSTANCE = AikenEvaluationOrderTest.fill(32, 0x1D);
    static final TxOutRef SEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.ONE);
    static final TxOutRef BANK_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x2B)), BigInteger.ZERO);
    static final TxOutRef ACCOUNT = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3C)), BigInteger.ZERO);
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;
    static final long LIMIT = 5_000_000;

    static Program julc, aiken, julcQuiet, aikenQuiet;
    static long minAda;
    static byte[] objectId;

    static AikenBackendEndToEndTest.Built built;

    /** D10: every generated conjunct of Bank's validator is killed by a vector here, but the listed DEAD/equivalent ones. */
    @AfterAll
    @org.junit.jupiter.api.Timeout(value = AikenMutants.MUTATION_RUN_MINUTES, unit = java.util.concurrent.TimeUnit.MINUTES)
    static void noSurvivingMutant() throws Exception {
        var dead = java.util.Set.of("mint:Open: ok__3");
        var listed = new java.util.HashSet<>(dead);
        // close pays ctx.balance to the owner, and ctxOk pins ctx.balance to the input's lovelace (received is 0), as
        // Registry's Release (group below).
        listed.add("spend:Close: ok__3");
        AikenMutants.assertNoSurvivor(built, "Bank", true, AikenMutants.vectors(aiken), p -> true, listed);
        // Review r3 C20, ADR r12: every kind Bank's guards check, killed on a designated arm by a token of the other kind.
        AikenMutants.assertKinds(built, "Bank", true, AikenMutants.vectors(aiken), java.util.Map.of(), List.of());
        AikenMutants.assertGroupKilled(built, "Bank", true, AikenMutants.vectors(aiken), java.util.Set.of(
                "spend:Close: ok__3",
                "spend:Close: ok__2"));
        // F33: the contract code that masks allocated (close pays ctx.balance), mutated to leave a lovelace unallocated.
        AikenMutants.assertMaskBroken(built, "Bank", true, java.util.Set.of("spend:Close: ok__3"),
                "lib/t/aiken/bank/transitions.ak", AikenMutants.inFn("close", "s__.owner, ctx.balance)", "s__.owner, ctx.balance - 1)"),
                AikenMutants.vectors(aiken));
        // underInstance is DEAD (pr-notes): its group with objects.shared_state made lenient on the id's length
        // (statement:mint:Open: objects.shared_state lenient) is killed by a verdict on a boundary vector.
        AikenMutants.assertGroupKilled(built, "Bank", true, AikenMutants.vectors(aiken), dead, AikenMutants::lenientSharedState);
    }

    @BeforeAll
    static void build() throws Exception {
        built = AikenBackendEndToEndTest.build("bank", true);
        assertTrue(built.result().success(), built.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(built, "Bank", true);
        aiken = AikenEvaluationOrderTest.loadAiken(built.result().out(), "t.aiken.BankValidator");
        var m = java.util.regex.Pattern.compile("const min_ada = (\\d+)").matcher(Files.readString(AikenTestSupport.validatorFile(built.project(), "bank")));
        assertTrue(m.find());
        minAda = Long.parseLong(m.group(1));
        String java = AikenTestSupport.marked(AikenTestSupport.resource("aiken/bank/Bank.java.txt"), null);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Bank.java", java)),
                List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.BankValidator");
        objectId = objectId(SEED);
        // The default builds (traces off), for the crossed regressions that must hold in both (#244 r4 C45).
        var quiet = AikenBackendEndToEndTest.build("bank", false);
        assertTrue(quiet.result().success(), quiet.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(quiet, "Bank");
        aikenQuiet = AikenEvaluationOrderTest.loadAiken(quiet.result().out(), "t.aiken.BankValidator");
        var q = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Bank.java", java)), List.of("-Ajulc.blueprint=false"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(q.success(), q.errors().toString());
        julcQuiet = AikenEvaluationOrderTest.load(q.out(), "t.aiken.BankValidator");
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

    /** 0x4F ++ blake2b_224(txid ++ I2OSP(index, 2)). */
    static byte[] objectId(TxOutRef seed) {
        byte[] ref = new byte[34];
        System.arraycopy(seed.txId().hash(), 0, ref, 0, 32);
        ref[32] = (byte) (seed.index().intValueExact() >> 8);
        ref[33] = (byte) seed.index().intValueExact();
        byte[] h = com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash224(ref);
        byte[] id = new byte[29];
        id[0] = 0x4F;
        System.arraycopy(h, 0, id, 1, 28);
        return id;
    }

    static PlutusData bankState(boolean paused, long limit) {
        return PlutusData.constr(0, b(ADMIN), PlutusData.constr(paused ? 1 : 0), i(limit));
    }

    static PlutusData account(byte[] owner, long balance) {
        return PlutusData.constr(0, b(owner), i(balance));
    }

    static PlutusData holding(byte[] instance, PlutusData value) {
        return PlutusData.constr(0, b(instance), value);
    }

    static PlutusData ctx(byte[] caller, long received, long balance) {
        return PlutusData.constr(0, b(caller), i(received), i(balance), PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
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

    static TxOut at(byte[] policy, byte[] name, PlutusData datum, long lovelace) {
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(policy)), Optional.empty()),
                Value.lovelace(BigInteger.valueOf(lovelace)).merge(token(policy, name, 1)), new OutputDatum.OutputDatumInline(datum),
                Optional.empty());
    }

    static Value token(byte[] name, long q) {
        return Value.singleton(new PolicyId(POLICY), new TokenName(name), BigInteger.valueOf(q));
    }

    static TxOut at(byte[] name, PlutusData datum, long lovelace) {
        return new TxOut(script(), Value.lovelace(BigInteger.valueOf(lovelace)).merge(token(name, 1)),
                new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    /** A payout to {@code to}, tagged with the account's input (I7). */
    static TxOut payout(byte[] to, long lovelace) {
        return new TxOut(wallet(to), Value.lovelace(BigInteger.valueOf(lovelace)), new OutputDatum.OutputDatumInline(ref(ACCOUNT)), Optional.empty());
    }

    static TxInInfo bank(PlutusData state) {
        return new TxInInfo(BANK_REF, at(INSTANCE, state, minAda));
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

    // ------------------------------------------------------------------ open (an object's creation)

    /** Lifecycle.Open (constructor 2): the seed, the instance, the ctx. */
    static PlutusData open(byte[] instance, long received) {
        return PlutusData.constr(2, ref(SEED), b(instance), ctx(ALICE, received, 0));
    }

    /**
     * Boundary vectors for underInstance (DEAD): an account opened under an instance id of 31 or 33 bytes, with a reference
     * input holding that token at the state address and an unpaused bank's datum. Both validators refuse.
     */
    @Test
    void open_underAnInstanceIdOfAnotherLength_isRefusedByBoth() {
        for (int len : new int[] {31, 33}) {
            byte[] x = AikenEvaluationOrderTest.fill(len, 0x1D);
            refused(ctx(new Opening(open(x, 2_000_000), true, true, List.of(new TxInInfo(BANK_REF, at(x, bankState(false, LIMIT), minAda))),
                    at(objectId, holding(x, account(ALICE, 2_000_000)), minAda + 2_000_000), ALICE)), null);
        }
    }

    record Opening(PlutusData redeemer, boolean seeded, boolean minted, List<TxInInfo> refs, TxOut out, byte[] signer) {}

    static Opening opening(long received) {
        return new Opening(open(INSTANCE, received), true, true, List.of(bank(bankState(false, LIMIT))),
                at(objectId, holding(INSTANCE, account(ALICE, received)), minAda + received), ALICE);
    }

    static PlutusData ctx(Opening o) {
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(o.redeemer()).validRange(window());
        if (o.seeded()) {
            sb.input(new TxInInfo(SEED, new TxOut(wallet(ALICE), Value.lovelace(BigInteger.valueOf(20_000_000)),
                    new OutputDatum.NoOutputDatum(), Optional.empty())));
        }
        for (var r : o.refs()) sb.referenceInput(r);
        if (o.minted()) sb.mint(token(objectId, 1));
        if (o.out() != null) sb.output(o.out());
        if (o.signer() != null) sb.signer(new PubKeyHash(o.signer()));
        return sb.buildPlutusData();
    }

    @Test
    void open_underAnInstance_isAccepted() {
        same(ctx(opening(3_000_000)), true);
    }

    @Test
    void open_eachCheck_refusesOnItsOwn() {
        var ok = opening(3_000_000);
        refused(ctx(new Opening(ok.redeemer(), false, true, ok.refs(), ok.out(), ok.signer())), "createOpen: seedSpent");
        refused(ctx(new Opening(ok.redeemer(), true, false, ok.refs(), ok.out(), ok.signer())), "createOpen: mintOk");
        refused(ctx(new Opening(ok.redeemer(), true, true, ok.refs(),
                new TxOut(wallet(ALICE), ok.out().value(), ok.out().datum(), Optional.empty()), ok.signer())), "createOpen: shapeOk");
        refused(ctx(new Opening(ok.redeemer(), true, true, ok.refs(), ok.out(), BOB)), "createOpen: ctxOk");
        refused(ctx(new Opening(ok.redeemer(), true, true, ok.refs(),
                at(objectId, holding(INSTANCE, account(BOB, 3_000_000)), minAda + 3_000_000), ok.signer())), "createOpen: datumOk");
        refused(ctx(new Opening(ok.redeemer(), true, true, ok.refs(),
                at(objectId, holding(INSTANCE, account(ALICE, 3_000_000)), minAda + 2_000_000), ok.signer())), "createOpen: valueOk");
    }

    @Test
    void open_withoutTheInstance_orUnderAPausedBank_fails() {
        var ok = opening(3_000_000);
        // No reference input holds the instance: the shared state lookup fails, untraced, before any check.
        refused(ctx(new Opening(ok.redeemer(), true, true, List.of(), ok.out(), ok.signer())), null);
        // The instance's state is read even by an init that ignores it; a paused bank fails the method's require.
        refused(ctx(new Opening(ok.redeemer(), true, true, List.of(bank(bankState(true, LIMIT))), ok.out(), ok.signer())),
                "the bank is paused");
        // An object id is no instance (only a 32-byte id names state).
        refused(ctx(new Opening(open(objectId, 3_000_000), true, true, ok.refs(), ok.out(), ok.signer())), null);
        // The reference input at another address is not the instance.
        var away = new TxInInfo(BANK_REF, new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(minAda)).merge(token(INSTANCE, 1)),
                new OutputDatum.OutputDatumInline(bankState(false, LIMIT)), Optional.empty()));
        refused(ctx(new Opening(ok.redeemer(), true, true, List.of(away), ok.out(), ok.signer())), null);
    }

    // ------------------------------------------------------------------ the account's actions and destroy

    /** Calls: SetPaused 0, SetLimit 1, Deposit 2, Withdraw 3, Close 4. */
    static PlutusData spendAccount(PlutusData call, PlutusData held, long in, TxOut out, boolean withBank, byte[] signer, long burn,
                                   TxOut... payouts) {
        var sb = ScriptContextTestBuilder.spending(ACCOUNT, held).redeemer(call).validRange(window())
                .input(new TxInInfo(ACCOUNT, at(objectId, held, in)));
        if (withBank) sb.referenceInput(bank(bankState(false, LIMIT)));
        if (out != null) sb.output(out);
        for (TxOut p : payouts) sb.output(p);
        if (burn != 0) sb.mint(token(objectId, burn));
        if (signer != null) sb.signer(new PubKeyHash(signer));
        return sb.buildPlutusData();
    }

    static final long BAL = 4_000_000;

    @Test
    void deposit_keepsTheObjectUnderItsInstance() {
        long in = minAda + BAL;
        PlutusData held = holding(INSTANCE, account(ALICE, BAL));
        PlutusData call = PlutusData.constr(2, ctx(ALICE, 1_000_000, BAL));
        same(spendAccount(call, held, in, at(objectId, holding(INSTANCE, account(ALICE, BAL + 1_000_000)), in + 1_000_000), false, ALICE, 0), true);
        // Another instance in the continuing Holding (I19).
        refused(spendAccount(call, held, in, at(objectId, holding(AikenEvaluationOrderTest.fill(32, 0x1E), account(ALICE, BAL + 1_000_000)),
                in + 1_000_000), false, ALICE, 0), "Deposit: continues");
        refused(spendAccount(call, held, in, at(objectId, holding(INSTANCE, account(ALICE, BAL + 1_000_000)), in + 1_000_000), false, BOB, 0),
                "Deposit: signed_owner");
        refused(spendAccount(PlutusData.constr(2, ctx(ALICE, 0, BAL)), held, in, at(objectId, holding(INSTANCE, account(ALICE, BAL)), in),
                false, ALICE, 0), "deposit must be positive");
    }

    @Test
    void withdraw_readsTheBankAndPays() {
        long in = minAda + BAL;
        PlutusData held = holding(INSTANCE, account(ALICE, BAL));
        PlutusData call = PlutusData.constr(3, i(1_000_000), ctx(ALICE, 0, BAL));
        TxOut next = at(objectId, holding(INSTANCE, account(ALICE, BAL - 1_000_000)), in - 1_000_000);
        TxOut paid = payout(ALICE, 1_000_000);
        same(spendAccount(call, held, in, next, true, ALICE, 0, paid), true);
        refused(spendAccount(call, held, in, next, false, ALICE, 0, paid), null);
        refused(spendAccount(call, held, in, next, true, ALICE, 0), "Withdraw: paid");
        refused(spendAccount(PlutusData.constr(3, i(LIMIT + 1), ctx(ALICE, 0, BAL)), held, in, next, true, ALICE, 0, paid),
                "amount outside the withdrawal limit");
    }

    @Test
    void close_burnsAndPaysEverything() {
        long in = minAda + BAL;
        PlutusData held = holding(INSTANCE, account(ALICE, BAL));
        PlutusData call = PlutusData.constr(4, ctx(ALICE, 0, in));
        TxOut all = payout(ALICE, in);
        same(spendAccount(call, held, in, null, false, ALICE, -1, all), true);
        refused(spendAccount(call, held, in, null, false, ALICE, 0, all), "Close: burned");
        refused(spendAccount(PlutusData.constr(4, ctx(ALICE, 0, in - 1)), held, in, null, false, ALICE, -1, all), "Close: ctxOk");
    }

    @Test
    void anObjectCallOnTheInstance_andAnInstanceCallOnAnObject_answerFalse() {
        long in = minAda + BAL;
        // Deposit (an owned call) on the bank's own UTxO: its token is an instance's, not an object's (I21).
        PlutusData state = bankState(false, LIMIT);
        var onInstance = ScriptContextTestBuilder.spending(BANK_REF, state).redeemer(PlutusData.constr(2, ctx(ADMIN, 1_000_000, 0)))
                .validRange(window()).input(new TxInInfo(BANK_REF, at(INSTANCE, state, minAda)))
                .output(at(INSTANCE, state, minAda + 1_000_000)).signer(new PubKeyHash(ADMIN)).buildPlutusData();
        refused(onInstance, null);
        // SetPaused (an instance call) on an account.
        PlutusData held = holding(INSTANCE, account(ADMIN, BAL));
        refused(spendAccount(PlutusData.constr(0, PlutusData.constr(1)), held, in, at(objectId, held, in), false, ADMIN, 0), null);
    }

    /**
     * Review r3 C20: an accepted deposit with the account's token 32 bytes long (an instance's length), and an accepted
     * setLimit with the bank's token 29 bytes long (an object's), each named the same wherever the context names it. Both
     * refuse (I21); each kind guard's mutant accepts (assertKilled above).
     */
    @Test
    void aTokenOfAnotherKind_isRefusedByTheKindGuard() {
        long in = minAda + BAL;
        PlutusData held = holding(INSTANCE, account(ALICE, BAL));
        PlutusData call = PlutusData.constr(2, ctx(ALICE, 1_000_000, BAL));
        PlutusData deposit = spendAccount(call, held, in, at(objectId, holding(INSTANCE, account(ALICE, BAL + 1_000_000)), in + 1_000_000),
                false, ALICE, 0);
        refused(AikenMutants.swap(deposit, objectId, AikenEvaluationOrderTest.fill(32, 0x4F)), null);
        PlutusData state = bankState(false, LIMIT);
        PlutusData limit = instanceCall(PlutusData.constr(1, i(7_000_000)), state, at(INSTANCE, bankState(false, 7_000_000), minAda), ADMIN);
        refused(AikenMutants.swap(limit, INSTANCE, AikenEvaluationOrderTest.fill(29, 0x4F)), null);
    }

    @Test
    void theInstanceActions_runBesideTheObjects() {
        PlutusData state = bankState(false, LIMIT);
        var ok = ScriptContextTestBuilder.spending(BANK_REF, state).redeemer(PlutusData.constr(0, PlutusData.constr(1)))
                .input(new TxInInfo(BANK_REF, at(INSTANCE, state, minAda)))
                .output(at(INSTANCE, bankState(true, LIMIT), minAda)).signer(new PubKeyHash(ADMIN)).buildPlutusData();
        same(ok, true);
        var notAdmin = ScriptContextTestBuilder.spending(BANK_REF, state).redeemer(PlutusData.constr(0, PlutusData.constr(1)))
                .input(new TxInInfo(BANK_REF, at(INSTANCE, state, minAda)))
                .output(at(INSTANCE, bankState(true, LIMIT), minAda)).signer(new PubKeyHash(BOB)).buildPlutusData();
        refused(notAdmin, "SetPaused: signed_admin");
    }

    // ------------------------------------------------------------------ D10: each remaining check alone

    /** A Ctx whose validFrom is not the range's: ctxOk alone fails. */
    static PlutusData ctxOff(byte[] caller, long received, long balance) {
        return PlutusData.constr(0, b(caller), i(received), i(balance), PlutusData.integer(T0.add(BigInteger.ONE)), PlutusData.integer(T0.add(WINDOW)));
    }

    static final TxOutRef CSEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5D)), BigInteger.ZERO);

    static PlutusData create(TxOut out, boolean seeded, Value mint, byte[] signer, PlutusData ctx) {
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(0, ref(CSEED), i(LIMIT), ctx)).validRange(window());
        if (seeded) sb.input(new TxInInfo(CSEED, new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(20_000_000)),
                new OutputDatum.NoOutputDatum(), Optional.empty())));
        if (mint != null) sb.mint(mint);
        if (out != null) sb.output(out);
        if (signer != null) sb.signer(new PubKeyHash(signer));
        return sb.buildPlutusData();
    }

    @Test
    void create_andBurn_eachCheckAlone() {
        byte[] id = AikenMigrationEvaluationTest.instanceId(CSEED);
        TxOut out = at(id, bankState(false, LIMIT), minAda);
        Value one = token(id, 1);
        PlutusData c = ctx(ADMIN, 0, 0);
        same(create(out, true, one, ADMIN, c), true);
        refused(create(out, false, one, ADMIN, c), "create: seedSpent");
        refused(create(out, true, token(id, 1).merge(token(new byte[] {0x01}, 1)), ADMIN, c), "create: mintOk");
        refused(create(new TxOut(wallet(ADMIN), out.value(), out.datum(), Optional.empty()), true, one, ADMIN, c), "create: shapeOk");
        refused(create(new TxOut(out.address(), out.value(), out.datum(), Optional.of(new ScriptHash(AikenEvaluationOrderTest.fill(28, 0x99)))),
                true, one, ADMIN, c), "create: shapeOk");
        refused(create(out, true, one, BOB, c), "create: ctxOk");
        refused(create(at(id, bankState(true, LIMIT), minAda), true, one, ADMIN, c), "create: datumOk");
        byte[] wide = AikenEvaluationOrderTest.fill(200, 0x0A);
        refused(create(at(id, PlutusData.constr(0, b(wide), PlutusData.constr(0), i(LIMIT)), minAda), true, one, wide, ctx(wide, 0, 0)),
                "create: datumOk");
        refused(create(at(id, bankState(false, LIMIT), minAda + 1), true, one, ADMIN, c), "create: valueOk");
        // burn: only burns
        var burn = ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1)).mint(token(INSTANCE, -1)).buildPlutusData();
        same(burn, true);
        refused(ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(PlutusData.constr(1)).mint(token(INSTANCE, 1)).buildPlutusData(), null);
    }

    static PlutusData instanceCall(PlutusData call, PlutusData state, TxOut out, byte[] signer) {
        var sb = ScriptContextTestBuilder.spending(BANK_REF, state).redeemer(call).input(new TxInInfo(BANK_REF, at(INSTANCE, state, minAda)));
        if (out != null) sb.output(out);
        if (signer != null) sb.signer(new PubKeyHash(signer));
        return sb.buildPlutusData();
    }

    @Test
    void setPaused_andSetLimit_eachCheckAlone() {
        PlutusData state = bankState(false, LIMIT);
        PlutusData pause = PlutusData.constr(0, PlutusData.constr(1));
        refused(instanceCall(pause, state, at(INSTANCE, bankState(false, LIMIT), minAda), ADMIN), "SetPaused: continues");
        PlutusData limit = PlutusData.constr(1, i(7_000_000));
        same(instanceCall(limit, state, at(INSTANCE, bankState(false, 7_000_000), minAda), ADMIN), true);
        refused(instanceCall(limit, state, at(INSTANCE, bankState(false, 7_000_000), minAda), BOB), "SetLimit: signed_admin");
        refused(instanceCall(limit, state, at(INSTANCE, bankState(false, LIMIT), minAda), ADMIN), "SetLimit: continues");
        refused(instanceCall(PlutusData.constr(1, i(0)), state, at(INSTANCE, bankState(false, 0), minAda), ADMIN), "limit must be positive");
    }

    @Test
    void accountCalls_eachCheckAlone() {
        long in = minAda + BAL;
        // BOB owns the account; ALICE calls and signs: signed_owner alone
        PlutusData bobs = holding(INSTANCE, account(BOB, BAL));
        PlutusData dep = PlutusData.constr(2, ctx(ALICE, 1_000_000, BAL));
        TxOut depOut = at(objectId, holding(INSTANCE, account(BOB, BAL + 1_000_000)), in + 1_000_000);
        refused(spendAccount(dep, bobs, in, depOut, false, ALICE, 0), "Deposit: signed_owner");
        PlutusData held = holding(INSTANCE, account(ALICE, BAL));
        TxOut aliceDep = at(objectId, holding(INSTANCE, account(ALICE, BAL + 1_000_000)), in + 1_000_000);
        refused(spendAccount(PlutusData.constr(2, ctxOff(ALICE, 1_000_000, BAL)), held, in, aliceDep, false, ALICE, 0), "Deposit: ctxOk");

        PlutusData wd = PlutusData.constr(3, i(1_000_000), ctx(ALICE, 0, BAL));
        refused(spendAccount(wd, bobs, in, at(objectId, holding(INSTANCE, account(BOB, BAL - 1_000_000)), in - 1_000_000), true, ALICE, 0,
                payout(BOB, 1_000_000)), "Withdraw: signed_owner");
        TxOut next = at(objectId, holding(INSTANCE, account(ALICE, BAL - 1_000_000)), in - 1_000_000);
        refused(spendAccount(PlutusData.constr(3, i(1_000_000), ctxOff(ALICE, 0, BAL)), held, in, next, true, ALICE, 0, payout(ALICE, 1_000_000)),
                "Withdraw: ctxOk");
        refused(spendAccount(wd, held, in, at(objectId, holding(INSTANCE, account(ALICE, BAL)), in - 1_000_000), true, ALICE, 0,
                payout(ALICE, 1_000_000)), "Withdraw: continues");

        PlutusData close = PlutusData.constr(4, ctx(ALICE, 0, in));
        refused(spendAccount(close, bobs, in, null, false, ALICE, -1, payout(BOB, in)), "Close: signed_owner");
        same(spendAccount(close, bobs, in, null, false, BOB, -1, payout(BOB, in)), false);
        refused(spendAccount(PlutusData.constr(4, ctxOff(ALICE, 0, in)), held, in, null, false, ALICE, -1, payout(ALICE, in)), "Close: ctxOk");
        refused(spendAccount(close, held, in, null, false, ALICE, -1), "Close: paid");
        refused(spendAccount(close, held, in, null, false, ALICE, -1, payout(ALICE, in - 1)), "Close: paid");
    }
}
