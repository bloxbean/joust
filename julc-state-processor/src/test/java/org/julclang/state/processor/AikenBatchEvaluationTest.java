package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.julclang.state.processor.AikenMigrationEvaluationTest.same;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.at;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.b;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.ctx;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.i;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.ref;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.token;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.wallet;
import static org.julclang.state.processor.AikenOwnedEvaluationTest.window;

/**
 * ADR-0026 M3, batched intents evaluated (ADR-0004, I22–I25): the Pool fixture (examples/pool's Pool: a payable batched
 * donation and a payable batch-only purchase that pays change), built by both backends and run on the same contexts. The
 * batch arms are untraced conjunctions in JuLC, so a refusal compares the verdict and the traces (the batched actions'
 * requires). The budget of a batch is measured with traces off, up to the largest batch JuLC's tests use (8 intents).
 */
@org.junit.jupiter.api.extension.ExtendWith(AikenRawContextGate.Ran.class)
class AikenBatchEvaluationTest {

    static final byte[] POOL = AikenEvaluationOrderTest.fill(28, 0xB0);
    static final byte[] ADMIN = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] BOB = AikenEvaluationOrderTest.fill(28, 0x0B);
    static final byte[] ID = AikenEvaluationOrderTest.fill(32, 0x1D);
    static final byte[] OTHER = AikenEvaluationOrderTest.fill(32, 0x2D);
    static final TxOutRef OWN = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3C)), BigInteger.ZERO);
    static final TxOutRef SEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.ONE);
    static final long IN = 7_000_000;
    static final long DEPOSIT = 2_000_000;
    static final BigInteger FROM = AikenEvaluationOrderTest.T0;
    static final BigInteger TO = AikenEvaluationOrderTest.T0.add(AikenEvaluationOrderTest.WINDOW);

    /** Calls: Donate 0, Withdraw 1, Close 2 (buy is batch-only), then Batch 3, InBatch 4, CancelIntent 5. */
    static final int BATCH = 3, IN_BATCH = 4, CANCEL = 5;

    static Program julc, aiken, julcQuiet, aikenQuiet;
    static long minAda;
    static AikenBackendEndToEndTest.Built traced;

    /** D10: every generated conjunct of Pool's validator is killed by a vector here, but the listed equivalents. */
    @AfterAll
    @org.junit.jupiter.api.Timeout(value = AikenMutants.MUTATION_RUN_MINUTES, unit = java.util.concurrent.TimeUnit.MINUTES)
    static void noSurvivingMutant() throws Exception {
        // Review r3 C20: per kind, by stable id: cancellation's signature and burn, and each clause's kind guard.
        AikenMutants.assertKilled(traced, "Pool", true, AikenMutants.vectors(aiken), java.util.Set.of(
                "spend:CancelIntent: cancelIntent.signed", "spend:CancelIntent: cancelIntent.burned"));
        // ADR r12: every kind Pool's guards check (each clause's), killed by a token of another kind.
        AikenMutants.assertKinds(traced, "Pool", true, AikenMutants.vectors(aiken), java.util.Map.of(), List.of());
        AikenMutants.assertNoSurvivor(traced, "Pool", true, AikenMutants.vectors(aiken), AikenMutants.arms("mint:CreateIntent",
                "spend:Batch", "spend:InBatch", "spend:CancelIntent"), java.util.Set.of(
                // No batched Pool action pays out more than it receives (a purchase's change is received - price).
                "spend:Batch: next_balance >= 0"));
        // F33: buy paying a change one lovelace above the balance (the next balance -1): refused by next_balance >= 0,
        // accepted without it.
        long x = IN - minAda + 3_000_000 + 1;
        AikenMutants.assertMaskBroken(traced, "Pool", true, java.util.Set.of("spend:Batch: next_balance >= 0"), "lib/t/aiken/pool/transitions.ak",
                AikenMutants.inFn("buy", "let change = ctx.received - s.price\n", "let change = ctx.received - s.price + " + x + "\n"),
                AikenMutants.vectors(aiken));
        // #244 r7: the rest of Pool's points (the create, the burn and the direct spends Donate, Withdraw and Close). Close's
        // allocated is contract-masked (close pays exactly the balance, which ctxOk pins): close paying a lovelace less is
        // refused by allocated and accepted without it (F33).
        AikenMutants.assertNoSurvivor(traced, "Pool", true, AikenMutants.vectors(aiken), AikenMutants.rest("Pool"),
                java.util.Set.of("spend:Close: ok__3"));
        AikenMutants.assertMaskBroken(traced, "Pool", true, java.util.Set.of("spend:Close: ok__3"), "lib/t/aiken/pool/transitions.ak",
                AikenMutants.inFn("close", "s.admin, ctx.balance)", "s.admin, ctx.balance - 1)"),
                List.of(new AikenMutants.Vector(null, closePayingLess())));
    }

    @BeforeAll
    static void build() throws Exception {
        traced = AikenBackendEndToEndTest.build("pool", true);
        assertTrue(traced.result().success(), traced.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(traced, "Pool", true);
        aiken = AikenEvaluationOrderTest.loadAiken(traced.result().out(), "t.aiken.PoolValidator");
        minAda = AikenMigrationEvaluationTest.minAda(traced, "pool");
        var quiet = AikenBackendEndToEndTest.build("pool", false);
        assertTrue(quiet.result().success(), quiet.result().errors().toString());
        AikenBackendEndToEndTest.assertCheckParity(quiet, "Pool");
        aikenQuiet = AikenEvaluationOrderTest.loadAiken(quiet.result().out(), "t.aiken.PoolValidator");
        var src = List.of(AikenTestSupport.source("t/aiken/Pool.java", AikenTestSupport.marked(AikenTestSupport.resource("aiken/pool/Pool.java.txt"), null)));
        var r = AikenTestSupport.compile(src, List.of("-Ajoust.traces=true", "-Ajulc.blueprint=false"),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        julc = AikenEvaluationOrderTest.load(r.out(), "t.aiken.PoolValidator");
        var q = AikenTestSupport.compile(src, List.of("-Ajulc.blueprint=false"), List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(q.success(), q.errors().toString());
        julcQuiet = AikenEvaluationOrderTest.load(q.out(), "t.aiken.PoolValidator");
    }

    // ------------------------------------------------------------------ the model

    record PoolState(long donated, long sold, long price, long step) {
        PlutusData data() {
            return PlutusData.constr(0, b(ADMIN), i(donated), i(sold), i(price), i(step));
        }
    }

    /** An intent: its owner, payment, call (null maxPrice: a donation) and deadline, at its own input reference. */
    record Intent(int n, byte[] owner, long received, Long maxPrice, BigInteger deadline, byte[] instance) {
        TxOutRef ref() {
            return new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x80 + n)), BigInteger.valueOf(n));
        }

        byte[] id() {
            return intentId(ref());
        }

        PlutusData call() {
            return maxPrice == null ? PlutusData.constr(0) : PlutusData.constr(1, i(maxPrice));
        }

        PlutusData datum() {
            return PlutusData.constr(0, b(instance), b(owner), wallet(owner).toPlutusData(), PlutusData.integer(deadline), i(received), call());
        }

        long lovelace() {
            return received + DEPOSIT;
        }

        TxOut out() {
            return at(POOL, id(), datum(), lovelace());
        }
    }

    static Intent donation(int n, long received) {
        return new Intent(n, BOB, received, null, TO, ID);
    }

    static Intent purchase(int n, long received, long maxPrice) {
        return new Intent(n, BOB, received, maxPrice, TO, ID);
    }

    /** 0x49 ++ blake2b_224(txid ++ I2OSP(index, 2)). */
    static byte[] intentId(TxOutRef seed) {
        byte[] id = AikenOwnedEvaluationTest.objectId(seed);
        id[0] = 0x49;
        return id;
    }

    /** What applying {@code intents} to {@code s} gives: the next state and each intent's change (zero for none). */
    record Applied(PoolState state, long[] change, long balance) {}

    static Applied apply(PoolState s, List<Intent> intents, long balance) {
        long[] change = new long[intents.size()];
        for (int k = 0; k < intents.size(); k++) {
            Intent it = intents.get(k);
            if (it.maxPrice() == null) {
                s = new PoolState(s.donated() + it.received(), s.sold(), s.price(), s.step());
                balance += it.received();
            } else {
                change[k] = it.received() - s.price();
                balance += it.received() - change[k];
                s = new PoolState(s.donated(), s.sold() + 1, s.price() + s.step(), s.step());
            }
        }
        return new Applied(s, change, balance);
    }

    static final PoolState START = new PoolState(0, 0, 3_000_000, 500_000);

    /** A tampering of the honest batch transaction. */
    interface Edit {
        void apply(Batch b);
    }

    /** The honest batch over {@code intents}, editable before it is built. */
    static final class Batch {
        final List<Intent> intents;
        final List<TxOut> refunds = new ArrayList<>();
        final List<TxOut> changes = new ArrayList<>();
        final List<PlutusData> redeemers = new ArrayList<>();
        final List<TxInInfo> extraInputs = new ArrayList<>();
        TxOut next;
        Value mint = Value.zero();
        PlutusData batch = PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(TO));
        Interval range = window();

        Batch(List<Intent> intents) {
            this.intents = intents;
            Applied a = apply(START, intents.stream().filter(it -> java.util.Arrays.equals(it.instance(), ID)).toList(), IN - minAda);
            int k = 0;
            for (Intent it : intents) {
                refunds.add(new TxOut(wallet(it.owner()), Value.lovelace(BigInteger.valueOf(it.lovelace() - it.received())),
                        new OutputDatum.OutputDatumInline(PlutusData.constr(0, ref(it.ref()))), Optional.empty()));
                long c = java.util.Arrays.equals(it.instance(), ID) ? a.change()[k++] : 0;
                changes.add(c > 0 ? new TxOut(wallet(it.owner()), Value.lovelace(BigInteger.valueOf(c)),
                        new OutputDatum.OutputDatumInline(ref(it.ref())), Optional.empty()) : null);
                redeemers.add(PlutusData.constr(IN_BATCH));
            }
            mint = burns(intents);
            next = at(POOL, ID, a.state().data(), a.balance() + minAda);
        }

        PlutusData build() {
            var sb = ScriptContextTestBuilder.spending(OWN, START.data()).redeemer(batch).validRange(range).signer(new PubKeyHash(ADMIN))
                    .input(new TxInInfo(OWN, at(POOL, ID, START.data(), IN)));
            for (int k = 0; k < intents.size(); k++) {
                Intent it = intents.get(k);
                sb.input(new TxInInfo(it.ref(), it.out()));
                if (redeemers.get(k) != null) sb.redeemerEntry(new ScriptPurpose.Spending(it.ref()), redeemers.get(k));
            }
            for (TxInInfo x : extraInputs) sb.input(x);
            if (next != null) sb.output(next);
            for (TxOut o : refunds) if (o != null) sb.output(o);
            for (TxOut o : changes) if (o != null) sb.output(o);
            if (!mint.isEmpty()) sb.mint(mint);
            return sb.buildPlutusData();
        }
    }

    /**
     * Each intent's token burned, in the ledger's canonical order (token names ascending): JulcMap prepends, so they are
     * merged in descending order. The Aiken stdlib's dict lookups assume that order, as every ledger Value has it.
     */
    static Value burns(List<Intent> intents) {
        var ids = new ArrayList<byte[]>();
        for (Intent it : intents) ids.add(it.id());
        ids.sort((x, y) -> java.util.Arrays.compareUnsigned(y, x));
        Value v = Value.zero();
        for (byte[] id : ids) v = v.merge(token(POOL, id, -1));
        return v;
    }

    static List<Intent> mixed(int n) {
        var out = new ArrayList<Intent>();
        for (int k = 0; k < n; k++) {
            out.add(k % 2 == 0 ? donation(k, 1_500_000 + 100_000L * k) : purchase(k, 6_000_000, 5_000_000));
        }
        return out;
    }

    static EvalResult batch(List<Intent> intents, Edit edit, boolean ok) {
        Batch b = new Batch(intents);
        if (edit != null) edit.apply(b);
        return same(julc, aiken, null, b.build(), ok, true);
    }

    // ------------------------------------------------------------------ SPEND Batch

    @Test
    void batch_appliesEveryIntentInLedgerOrder() {
        for (int n = 1; n <= 8; n++) batch(mixed(n), null, true);
        // Only purchases, each paying change; an exact payment pays none.
        batch(List.of(purchase(0, 3_000_000, 3_000_000), purchase(1, 4_000_000, 4_000_000)), null, true);
        // An intent of another instance, or one at a wallet, is not applied (nor need it be).
        batch(mixed(2), b -> b.extraInputs.add(new TxInInfo(new Intent(9, BOB, 1_500_000, null, TO, OTHER).ref(),
                new Intent(9, BOB, 1_500_000, null, TO, OTHER).out())), true);
        Intent stray = donation(9, 1_500_000);
        batch(mixed(2), b -> b.extraInputs.add(new TxInInfo(stray.ref(), new TxOut(wallet(BOB), stray.out().value(), stray.out().datum(),
                Optional.empty()))), true);
    }

    /**
     * #244 r4 C45 (C13's regression): in a batch of eight intents, an output at the refund's address with the refund's value
     * and a malformed refund wrapper (a field more, another constructor, no field, the out-ref's fields only, not a
     * constructor, the out-ref an integer) placed just before, or just after, the valid refund of intent 3 or of intent 7.
     * JuLC's taggedWith reads the datum's constructor fields; Aiken's paid_to shares datum_tagged: the same verdicts and
     * traces from both on every placement.
     */
    @Test
    void malformedRefundWrappers_besideAValidRefund_inABatchOfEight_sameVerdicts() {
        var wrappers = new java.util.LinkedHashMap<String, java.util.function.Function<PlutusData, PlutusData>>();
        wrappers.put("a field more", r -> PlutusData.constr(0, r, i(0)));
        wrappers.put("constructor 1", r -> PlutusData.constr(1, r));
        wrappers.put("constructor 2 [r, I 0]", r -> PlutusData.constr(2, r, i(0)));
        wrappers.put("no field", r -> PlutusData.constr(0));
        wrappers.put("the out-ref's fields only", r -> r);
        wrappers.put("not a constructor", r -> i(0));
        wrappers.put("the out-ref an integer", r -> PlutusData.constr(0, i(0)));
        int accepted = 0, n = 0;
        for (int k : new int[] {3, 7}) {
            for (boolean before : new boolean[] {true, false}) {
                for (var w : wrappers.entrySet()) {
                    Batch b = new Batch(mixed(8));
                    TxOut valid = b.refunds.get(k);
                    TxOut junk = new TxOut(valid.address(), valid.value(),
                            new OutputDatum.OutputDatumInline(w.getValue().apply(ref(b.intents.get(k).ref()))), Optional.empty());
                    b.refunds.add(before ? k : k + 1, junk);
                    PlutusData ctx = b.build();
                    boolean ok = AikenRawContextGate.evaluate(julc, ctx).isSuccess();
                    same(julc, aiken, null, ctx, ok, true);
                    if (ok) accepted++;
                    n++;
                }
            }
        }
        System.out.println("[C45] malformed refund wrappers in a batch of 8: " + n + " placements, " + accepted + " accepted by both");
    }

    /** A direct spend of Pool's state (Calls 0..2: Donate, Withdraw, Close) with {@code outs} and {@code mint}. */
    static PlutusData direct(PlutusData call, byte[] signer, Value mint, TxOut... outs) {
        var sb = ScriptContextTestBuilder.spending(OWN, START.data()).redeemer(call).validRange(window()).signer(new PubKeyHash(signer))
                .input(new TxInInfo(OWN, at(POOL, ID, START.data(), IN)));
        for (TxOut o : outs) sb.output(o);
        if (mint != null) sb.mint(mint);
        return sb.buildPlutusData();
    }

    /**
     * The direct spends beside the batch (#244 r4 C42: each arm's kind guard needs an accepted context for the raw-context
     * gate's own-token edits): a donation, a withdrawal by the admin, and the admin's close, each accepted by both, each
     * refused by both with its signature or Ctx off.
     */
    @Test
    void directSpends_donateWithdrawClose() {
        long bal = IN - minAda;
        PlutusData donate = PlutusData.constr(0, ctx(BOB, 2_000_000, bal));
        TxOut donated = at(POOL, ID, new PoolState(2_000_000, 0, START.price(), START.step()).data(), IN + 2_000_000);
        same(julc, aiken, null, direct(donate, BOB, null, donated), true, true);
        same(julc, aiken, null, direct(PlutusData.constr(0, ctx(BOB, 2_000_000, bal - 1)), BOB, null, donated), false, true);
        PlutusData withdraw = PlutusData.constr(1, i(1_000_000), ctx(ADMIN, 0, bal));
        TxOut paid = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(1_000_000)), new OutputDatum.OutputDatumInline(ref(OWN)), Optional.empty());
        same(julc, aiken, null, direct(withdraw, ADMIN, null, at(POOL, ID, START.data(), IN - 1_000_000), paid), true, true);
        same(julc, aiken, null, direct(withdraw, BOB, null, at(POOL, ID, START.data(), IN - 1_000_000), paid), false, true);
        PlutusData close = PlutusData.constr(2, ctx(ADMIN, 0, IN));
        TxOut all = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(IN)), new OutputDatum.OutputDatumInline(ref(OWN)), Optional.empty());
        same(julc, aiken, null, direct(close, ADMIN, token(POOL, ID, -1), all), true, true);
        same(julc, aiken, null, direct(close, ADMIN, null, all), false, true);
    }

    /** Pool's CreateInstance { seed, price, step, ctx } at SEED, by {@code signer}; {@code mint} of the instance token. */
    static PlutusData createInstance(PlutusData ctx, byte[] signer, long mint, TxOut out, boolean seedSpent) {
        byte[] id = AikenMigrationEvaluationTest.instanceId(SEED);
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POOL))
                .redeemer(PlutusData.constr(0, ref(SEED), i(START.price()), i(START.step()), ctx)).validRange(window())
                .signer(new PubKeyHash(signer));
        if (seedSpent) sb.input(new TxInInfo(SEED, new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(20_000_000)),
                new OutputDatum.NoOutputDatum(), Optional.empty())));
        if (mint != 0) sb.mint(token(POOL, id, mint));
        if (out != null) sb.output(out);
        return sb.buildPlutusData();
    }

    /**
     * #244 r7 (the closing step's scope check): Pool's plain arms, each check refused alone. The create: the seed unspent,
     * two tokens minted, a reference script on the state output, another Ctx balance, another datum, a lovelace more. The
     * burn: a mint under BurnInstance. Withdraw and Close by a caller who is not the admin (signed, so ctxOk holds).
     */
    @Test
    void plainArms_eachCheckAlone() {
        byte[] id = AikenMigrationEvaluationTest.instanceId(SEED);
        TxOut out = at(POOL, id, START.data(), minAda);
        same(julc, aiken, null, createInstance(ctx(ADMIN, 0, 0), ADMIN, 1, out, true), true, true);
        same(julc, aiken, null, createInstance(ctx(ADMIN, 0, 0), ADMIN, 1, out, false), false, true);
        same(julc, aiken, null, createInstance(ctx(ADMIN, 0, 0), ADMIN, 2, out, true), false, true);
        same(julc, aiken, null, createInstance(ctx(ADMIN, 0, 0), ADMIN, 1, new TxOut(out.address(), out.value(), out.datum(),
                Optional.of(new ScriptHash(AikenEvaluationOrderTest.fill(28, 0x77)))), true), false, true);
        same(julc, aiken, null, createInstance(ctx(ADMIN, 0, 1), ADMIN, 1, out, true), false, true);
        same(julc, aiken, null, createInstance(ctx(ADMIN, 0, 0), ADMIN, 1,
                at(POOL, id, new PoolState(1, 0, START.price(), START.step()).data(), minAda), true), false, true);
        same(julc, aiken, null, createInstance(ctx(ADMIN, 0, 0), ADMIN, 1, at(POOL, id, START.data(), minAda + 1), true), false, true);
        // The burn.
        var burn = ScriptContextTestBuilder.minting(new PolicyId(POOL)).redeemer(PlutusData.constr(1)).validRange(window());
        same(julc, aiken, null, burn.mint(token(POOL, ID, -1)).buildPlutusData(), true, true);
        same(julc, aiken, null, ScriptContextTestBuilder.minting(new PolicyId(POOL)).redeemer(PlutusData.constr(1)).validRange(window())
                .mint(token(POOL, ID, 1)).buildPlutusData(), false, true);
        // Withdraw and Close by BOB, who signs as the caller: signed_admin alone.
        long bal = IN - minAda;
        TxOut paid = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(1_000_000)), new OutputDatum.OutputDatumInline(ref(OWN)), Optional.empty());
        same(julc, aiken, null, direct(PlutusData.constr(1, i(1_000_000), ctx(BOB, 0, bal)), BOB, null,
                at(POOL, ID, START.data(), IN - 1_000_000), paid), false, true);
        TxOut all = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(IN)), new OutputDatum.OutputDatumInline(ref(OWN)), Optional.empty());
        same(julc, aiken, null, direct(PlutusData.constr(2, ctx(BOB, 0, IN)), BOB, token(POOL, ID, -1), all), false, true);
    }

    /** Close paying the admin a lovelace less than the balance (allocated's mask, noSurvivingMutant). */
    static PlutusData closePayingLess() {
        TxOut less = new TxOut(wallet(ADMIN), Value.lovelace(BigInteger.valueOf(IN - 1)), new OutputDatum.OutputDatumInline(ref(OWN)), Optional.empty());
        return direct(PlutusData.constr(2, ctx(ADMIN, 0, IN)), ADMIN, token(POOL, ID, -1), less);
    }

    @Test
    void close_payingLessThanTheBalance_isRefused() {
        same(julc, aiken, null, closePayingLess(), false, true);
    }

    @Test
    void batch_refusesEveryTamperedStep() {
        // A batched action's require: traced alike.
        EvalResult r = batch(List.of(purchase(0, 6_000_000, 2_000_000)), null, false);
        assertTrue(r.traces().contains("price above the buyer's bound"), r.traces().toString());
        r = batch(List.of(donation(0, 500_000)), null, false);
        assertTrue(r.traces().contains("donate at least 1 ADA"), r.traces().toString());
        // Each step's checks.
        batch(mixed(3), b -> b.refunds.set(1, new TxOut(b.refunds.get(1).address(), Value.lovelace(BigInteger.valueOf(DEPOSIT - 1)),
                b.refunds.get(1).datum(), Optional.empty())), false);
        batch(mixed(3), b -> b.refunds.set(1, new TxOut(b.refunds.get(1).address(), b.refunds.get(1).value(),
                new OutputDatum.OutputDatumInline(ref(b.intents.get(1).ref())), Optional.empty())), false);
        batch(mixed(3), b -> b.refunds.set(2, new TxOut(wallet(ADMIN), b.refunds.get(2).value(), b.refunds.get(2).datum(), Optional.empty())), false);
        batch(mixed(3), b -> b.changes.set(1, null), false);
        batch(mixed(3), b -> b.redeemers.set(0, PlutusData.constr(CANCEL)), false);
        batch(mixed(3), b -> b.mint = burns(b.intents.subList(0, 2)), false);
        batch(List.of(new Intent(0, BOB, 1_500_000, null, TO.subtract(BigInteger.ONE), ID)), null, false);
        // No redeemer for an intent: both fail looking it up.
        batch(mixed(3), b -> b.redeemers.set(2, null), false);
        // The continuing output: another state, another balance, missing.
        batch(mixed(3), b -> b.next = at(POOL, ID, START.data(), b.next.value().lovelaceOf().longValueExact()), false);
        batch(mixed(3), b -> b.next = at(POOL, ID, apply(START, b.intents, 0).state().data(), b.next.value().lovelaceOf().longValueExact() + 1), false);
        batch(mixed(3), b -> b.next = null, false);
        // The batch's bounds: not the transaction's, or wider than the window allows.
        batch(mixed(2), b -> b.batch = PlutusData.constr(BATCH, PlutusData.integer(FROM.add(BigInteger.ONE)), PlutusData.integer(TO)), false);
        batch(mixed(2), b -> b.batch = PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(TO.add(BigInteger.ONE))), false);
        // A batch bound inside the transaction's (the end earlier): only toOk is false.
        batch(mixed(2), b -> b.batch = PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(TO.subtract(BigInteger.ONE))), false);
        BigInteger far = FROM.add(BigInteger.valueOf(10_000_000_000L));
        // Wider than the window allows, every intent in time: only narrow is false.
        batch(List.of(new Intent(0, BOB, 1_500_000, null, far, ID)), b -> {
            b.batch = PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(far));
            b.range = new Interval(new IntervalBound(new IntervalBoundType.Finite(FROM), true), new IntervalBound(new IntervalBoundType.Finite(far), false));
        }, false);
        batch(mixed(1), b -> {
            b.batch = PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(far));
            b.range = new Interval(new IntervalBound(new IntervalBoundType.Finite(FROM), true), new IntervalBound(new IntervalBoundType.Finite(far), false));
        }, false);
        // A purchase paid a change one lovelace above the balance (the balance -1 after it), then a donation that covers it
        // (the final balance 1.5 ADA - 1, so `continues` holds): next_balance >= 0's contract-code group (noSurvivingMutant).
        // The validators refuse it (the purchase pays no change, so the continuing balance is another).
        long over = IN - minAda + 3_000_000 + 1;
        batch(List.of(purchase(0, 3_000_000, 3_000_000), donation(1, 1_500_000)), b -> {
            Intent it = b.intents.get(0);
            b.changes.set(0, new TxOut(wallet(it.owner()), Value.lovelace(BigInteger.valueOf(over)), new OutputDatum.OutputDatumInline(ref(it.ref())),
                    Optional.empty()));
            b.next = at(POOL, ID, apply(START, b.intents, 0).state().data(), minAda + 1_500_000 - 1);
        }, false);
        // No intent of this instance at all.
        batch(List.of(), b -> b.extraInputs.add(new TxInInfo(new Intent(9, BOB, 1_500_000, null, TO, OTHER).ref(),
                new Intent(9, BOB, 1_500_000, null, TO, OTHER).out())), false);
    }

    @Test
    void batch_onlyOnAnInstance_inBatchAndCancelOnlyOnIntents() {
        Intent it = donation(0, 1_500_000);
        // Batch spending an intent; InBatch spending the instance.
        PlutusData onIntent = ScriptContextTestBuilder.spending(it.ref(), it.datum()).redeemer(PlutusData.constr(BATCH, PlutusData.integer(FROM),
                PlutusData.integer(TO))).validRange(window()).input(new TxInInfo(it.ref(), it.out())).buildPlutusData();
        same(julc, aiken, null, onIntent, false, true);
        PlutusData onInstance = ScriptContextTestBuilder.spending(OWN, START.data()).redeemer(PlutusData.constr(IN_BATCH)).validRange(window())
                .input(new TxInInfo(OWN, at(POOL, ID, START.data(), IN))).buildPlutusData();
        same(julc, aiken, null, onInstance, false, true);
    }

    // ------------------------------------------------------------------ SPEND InBatch and CancelIntent

    static PlutusData inBatch(Intent it, PlutusData instanceRedeemer, boolean instanceAtScript) {
        TxOut inst = at(POOL, ID, START.data(), IN);
        if (!instanceAtScript) inst = new TxOut(wallet(ADMIN), inst.value(), inst.datum(), Optional.empty());
        var sb = ScriptContextTestBuilder.spending(it.ref(), it.datum()).redeemer(PlutusData.constr(IN_BATCH)).validRange(window())
                .input(new TxInInfo(OWN, inst)).input(new TxInInfo(it.ref(), it.out()));
        if (instanceRedeemer != null) sb.redeemerEntry(new ScriptPurpose.Spending(OWN), instanceRedeemer);
        return sb.buildPlutusData();
    }

    @Test
    void inBatch_needsItsInstanceSpentWithBatch() {
        Intent it = donation(0, 1_500_000);
        PlutusData batch = PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(TO));
        same(julc, aiken, null, inBatch(it, batch, true), true, true);
        same(julc, aiken, null, inBatch(it, PlutusData.constr(0, ctx(BOB, 1_000_000, IN)), true), false, true);
        same(julc, aiken, null, inBatch(it, batch, false), false, true);
        // The instance spent without a redeemer: both fail looking it up.
        same(julc, aiken, null, inBatch(it, null, true), false, true);
        // An intent of another instance.
        Intent other = new Intent(1, BOB, 1_500_000, null, TO, OTHER);
        same(julc, aiken, null, inBatch(other, batch, true), false, true);
    }

    static PlutusData cancel(Intent it, byte[] signer, long burn) {
        var sb = ScriptContextTestBuilder.spending(it.ref(), it.datum()).redeemer(PlutusData.constr(CANCEL)).validRange(window())
                .input(new TxInInfo(it.ref(), it.out())).signer(new PubKeyHash(signer));
        if (burn != 0) sb.mint(token(POOL, it.id(), burn));
        return sb.buildPlutusData();
    }

    /**
     * Review r3 C20: each clause's kind guard, by a token of another kind standing where the right one was (named the same
     * everywhere in the context): an intent's token 32 bytes long (an instance's length) under InBatch and CancelIntent, the
     * instance's token 29 bytes long under Batch. Both refuse; each guard's mutant accepts (assertKilled above).
     */
    @Test
    void eachClause_checksItsTokensKindFirst() {
        Intent it = donation(0, 1_500_000);
        byte[] asInstance = AikenEvaluationOrderTest.fill(32, 0x49);
        PlutusData batch = PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(TO));
        same(julc, aiken, null, AikenMutants.swap(cancel(it, BOB, -1), it.id(), asInstance), false, true);
        same(julc, aiken, null, AikenMutants.swap(inBatch(it, batch, true), it.id(), asInstance), false, true);
        same(julc, aiken, null, AikenMutants.swap(new Batch(List.of(it)).build(), ID, AikenEvaluationOrderTest.fill(29, 0x4F)), false, true);
    }

    @Test
    void cancelIntent_byItsOwner_burningItsToken() {
        Intent it = donation(0, 1_500_000);
        same(julc, aiken, null, cancel(it, BOB, -1), true, true);
        same(julc, aiken, null, cancel(it, ADMIN, -1), false, true);
        same(julc, aiken, null, cancel(it, BOB, 0), false, true);
        same(julc, aiken, null, cancel(it, BOB, -2), false, true);
    }

    /**
     * Batched intents read ledger values by key, as JuLC does (#238 F20 / F9): the instance's token after a larger policy
     * (InBatch), a cancel's burn with a larger policy first, and a batch whose intent holds its token after a larger
     * policy. Same verdicts and traces from both.
     */
    @Test
    void intents_ledgerValuesOutOfOrder_sameVerdicts() {
        var high = AikenLedgerValueParityTest.policy(AikenLedgerValueParityTest.HIGH, AikenLedgerValueParityTest.token(new byte[]{0x68}, 1));
        Intent it = donation(0, 1_500_000);
        PlutusData batch = PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(TO));
        same(julc, aiken, null, AikenKeyedEvaluationTest.withInputValue(inBatch(it, batch, true), 0, 0, AikenLedgerValueParityTest.value(AikenLedgerValueParityTest.ada(IN), high,
                AikenLedgerValueParityTest.policy(POOL, AikenLedgerValueParityTest.token(ID, 1)))), true, true);
        same(julc, aiken, null, AikenLedgerValueParityTest.withMint(cancel(it, BOB, -1), AikenLedgerValueParityTest.value(high, AikenLedgerValueParityTest.policy(POOL, AikenLedgerValueParityTest.token(it.id(), -1)))), true, true);
        Batch one = new Batch(List.of(it));
        PlutusData ctx = AikenKeyedEvaluationTest.withInputValue(one.build(), 0, 1, AikenLedgerValueParityTest.value(AikenLedgerValueParityTest.ada(it.lovelace()), high,
                AikenLedgerValueParityTest.policy(POOL, AikenLedgerValueParityTest.token(it.id(), 1))));
        same(julc, aiken, null, ctx, true, true);
    }

    /** #238 review r5: InBatch reads every input's resolved output, as JuLC's inBatch loop does (after the match too). */
    @Test
    void inBatch_malformedInputs_beforeAndAfterTheMatch_sameVerdicts() {
        Intent it = donation(0, 1_500_000);
        PlutusData batch = PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(TO));
        PlutusData ctx = inBatch(it, batch, true);
        PlutusData odd = AikenKeyedEvaluationTest.oneField(ctx);
        same(julc, aiken, null, AikenKeyedEvaluationTest.insertInput(ctx, 0, -1, odd), false, true);
        same(julc, aiken, null, AikenKeyedEvaluationTest.insertInput(ctx, 0, 0, odd), false, true);
    }

    // ------------------------------------------------------------------ MINT CreateIntent (Lifecycle 2)

    static PlutusData create(PlutusData intent, byte[] signer, long mint, TxOut out, boolean seedSpent) {
        byte[] id = intentId(SEED);
        var sb = ScriptContextTestBuilder.minting(new PolicyId(POOL)).redeemer(PlutusData.constr(2, ref(SEED), intent)).validRange(window())
                .signer(new PubKeyHash(signer));
        if (seedSpent) sb.input(new TxInInfo(SEED, new TxOut(wallet(BOB), Value.lovelace(BigInteger.valueOf(20_000_000)),
                new OutputDatum.NoOutputDatum(), Optional.empty())));
        if (mint != 0) sb.mint(token(POOL, id, mint));
        if (out != null) sb.output(out);
        return sb.buildPlutusData();
    }

    static PlutusData intent(byte[] instance, byte[] owner, long received, PlutusData call) {
        return PlutusData.constr(0, b(instance), b(owner), wallet(owner).toPlutusData(), PlutusData.integer(TO), i(received), call);
    }

    static TxOut intentOut(PlutusData datum, long lovelace) {
        return at(POOL, intentId(SEED), datum, lovelace);
    }

    @Test
    void createIntent_signedByItsOwner_exactOutput() {
        PlutusData d = intent(ID, BOB, 1_500_000, PlutusData.constr(0));
        same(julc, aiken, null, create(d, BOB, 1, intentOut(d, 3_500_000), true), true, true);
        PlutusData buy = intent(ID, BOB, 6_000_000, PlutusData.constr(1, i(5_000_000)));
        same(julc, aiken, null, create(buy, BOB, 1, intentOut(buy, 8_000_000), true), true, true);
        same(julc, aiken, null, create(d, ADMIN, 1, intentOut(d, 3_500_000), true), false, true);
        same(julc, aiken, null, create(d, BOB, 1, intentOut(d, 3_499_999), true), false, true);
        same(julc, aiken, null, create(d, BOB, 2, intentOut(d, 3_500_000), true), false, true);
        same(julc, aiken, null, create(d, BOB, 1, intentOut(d, 3_500_000), false), false, true);
        same(julc, aiken, null, create(d, BOB, 1, intentOut(intent(ID, BOB, 1_500_001, PlutusData.constr(0)), 3_500_000), true), false, true);
        same(julc, aiken, null, create(d, BOB, 1, null, true), false, true);
        PlutusData negative = intent(ID, BOB, -1, PlutusData.constr(0));
        same(julc, aiken, null, create(negative, BOB, 1, intentOut(negative, 3_500_000), true), false, true);
        PlutusData object = intent(AikenEvaluationOrderTest.fill(29, 0x4F), BOB, 1_500_000, PlutusData.constr(0));
        same(julc, aiken, null, create(object, BOB, 1, intentOut(object, 3_500_000), true), false, true);
        PlutusData shortOwner = intent(ID, AikenEvaluationOrderTest.fill(27, 0x0B), 1_500_000, PlutusData.constr(0));
        same(julc, aiken, null, create(shortOwner, AikenEvaluationOrderTest.fill(27, 0x0B), 1, intentOut(shortOwner, 3_500_000), true), false, true);
        // At a wallet, or with no inline datum.
        TxOut good = intentOut(d, 3_500_000);
        same(julc, aiken, null, create(d, BOB, 1, new TxOut(wallet(BOB), good.value(), good.datum(), Optional.empty()), true), false, true);
        same(julc, aiken, null, create(d, BOB, 1, new TxOut(good.address(), good.value(), new OutputDatum.NoOutputDatum(), Optional.empty()), true),
                false, true);
    }

    // ------------------------------------------------------------------ budgets (traces off)

    @Test
    void budget_upToTheLargestBatch() {
        var lines = new ArrayList<String>();
        for (int n : new int[]{1, 2, 4, 8}) {
            PlutusData ctx = new Batch(mixed(n)).build();
            EvalResult j = AikenRawContextGate.evaluate(julcQuiet, ctx);
            EvalResult a = AikenRawContextGate.evaluate(aikenQuiet, ctx);
            assertTrue(j.isSuccess(), j.toString());
            assertTrue(a.isSuccess(), a.toString());
            lines.add(String.format("batch of %d: JuLC cpu %,d mem %,d | Aiken cpu %,d mem %,d", n, j.budgetConsumed().cpuSteps(),
                    j.budgetConsumed().memoryUnits(), a.budgetConsumed().cpuSteps(), a.budgetConsumed().memoryUnits()));
            // The Aiken validator stays within a transaction's budget where JuLC's does (Conway: 14,000,000 mem per tx).
            assertTrue(a.budgetConsumed().memoryUnits() <= Math.max(j.budgetConsumed().memoryUnits(), 14_000_000L), lines.toString());
        }
        PlutusData d = intent(ID, BOB, 1_500_000, PlutusData.constr(0));
        EvalResult j = AikenRawContextGate.evaluate(julcQuiet, create(d, BOB, 1, intentOut(d, 3_500_000), true));
        EvalResult a = AikenRawContextGate.evaluate(aikenQuiet, create(d, BOB, 1, intentOut(d, 3_500_000), true));
        lines.add(String.format("createIntent: JuLC cpu %,d mem %,d | Aiken cpu %,d mem %,d", j.budgetConsumed().cpuSteps(),
                j.budgetConsumed().memoryUnits(), a.budgetConsumed().cpuSteps(), a.budgetConsumed().memoryUnits()));
        Intent it = donation(0, 1_500_000);
        PlutusData ib = inBatch(it, PlutusData.constr(BATCH, PlutusData.integer(FROM), PlutusData.integer(TO)), true);
        j = AikenRawContextGate.evaluate(julcQuiet, ib);
        a = AikenRawContextGate.evaluate(aikenQuiet, ib);
        lines.add(String.format("inBatch: JuLC cpu %,d mem %,d | Aiken cpu %,d mem %,d", j.budgetConsumed().cpuSteps(),
                j.budgetConsumed().memoryUnits(), a.budgetConsumed().cpuSteps(), a.budgetConsumed().memoryUnits()));
        System.out.println("ADR-0026 M3 budgets (Pool):\n  " + String.join("\n  ", lines));
        assertEquals(6, lines.size());
    }
}
