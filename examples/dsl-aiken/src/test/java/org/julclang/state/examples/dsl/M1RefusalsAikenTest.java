package org.julclang.state.examples.dsl;

import org.julclang.core.types.JulcList;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.Value;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.Payout;
import org.julclang.state.testkit.Attacks;
import org.julclang.state.testkit.StateHarness;
import org.julclang.state.testkit.TxModel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 I7: transactions that only a validator missing one of its checks would accept, each refused (on both scripts,
 * {@link AikenLegs}). They were written for the mutants the other scenarios did not kill ({@link AikenMutationTest}):
 * <ul>
 *   <li>a state UTxO holding a token of the policy that is not an instance token (the kind check of every spend arm;
 *       unreachable on a ledger, since the policy mints only instance tokens, but the JuLC validator checks it);</li>
 *   <li>an initial state over the contract's datum limit (an init whose arguments are unbounded);</li>
 *   <li>a mint under the burn redeemer that mints (contracts without a destroy never burn);</li>
 *   <li>every Counter2 action under the attack suite (reset had none);</li>
 *   <li>the transaction a call would build without one of its requires or checked inputs (Vault, Escrow, Oracle, Pledges,
 *       Branches), and the payouts a negative amount (Vectors' give) or an ill-formed share (Pledges) would make.</li>
 * </ul>
 */
class M1RefusalsAikenTest {
    static final byte[] OWNER = StateHarness.fill(28, 0x0A);
    static final byte[] ANN = StateHarness.fill(28, 0xA1);
    static final byte[] BEN = StateHarness.fill(28, 0xB1);
    static final byte[] CAT = StateHarness.fill(28, 0xC1);
    static final BigInteger T0 = StateHarness.T0;
    static final BigInteger ADA = BigInteger.valueOf(1_000_000);
    /** A token name of the policy that is not an instance's (29 bytes, as an owned object's). */
    static final byte[] OTHER_KIND = StateHarness.fill(29, 0x4F);

    static BigInteger n(long v) {
        return BigInteger.valueOf(v);
    }

    @BeforeAll
    static void crypto() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
    }

    /**
     * {@code tx} (an accepted call) with the instance token replaced by one of another kind, in the spent state UTxO, the
     * continuing output and the burn: everything else is the accepted transaction.
     */
    static <S> TxModel otherKind(StateHarness<S> h, TxModel tx, StateHarness.Live<S> live, S next) {
        TxModel t = tx.copy();
        t.inputs.set(0, new TxInInfo(live.ref(), h.instanceOut(OTHER_KIND, live.state(), live.lovelace())));
        if (t.stateOutput >= 0) {
            var out = t.outputs.get(t.stateOutput);
            t.outputs.set(t.stateOutput, h.instanceOut(OTHER_KIND, next, out.value().lovelaceOf()));
        }
        if (tx.kind == TxModel.Kind.DESTROY) t.mint = Value.singleton(new PolicyId(h.policy()), new TokenName(OTHER_KIND), BigInteger.ONE.negate());
        return t;
    }

    /**
     * Accepted as built, refused once its state UTxO holds a token of another kind, and refused in each transaction a
     * ledger never admits ({@link #ledgerImpossible}).
     */
    static <S> void kinds(StateHarness<S> h, TxModel tx, StateHarness.Live<S> live, S next, String what) {
        h.assertAccepted(tx);
        // #245 r7: its evaluations are attributed (LedgerShape.ATTACK) in an off-ledger base's pin row.
        org.julclang.state.testkit.LedgerShape.underAttack("otherKind", () -> {
            h.assertRejected(otherKind(h, tx, live, next), what + ": a token of the policy that is not an instance token");
            return null;
        });
        // #245 r8: an off-ledger base a ledger-impossible vector yields is attributed to it too.
        ledgerImpossible(h, tx).forEach((how, t) -> org.julclang.state.testkit.LedgerShape.underAttack("ledgerImpossible (" + how + ")", () -> {
            h.assertRejected(t, what + ": " + how);
            return null;
        }));
    }

    /**
     * A mint under the burn redeemer that mints one more token of the policy (no spend, no burn); and the create's
     * transactions a ledger never admits ({@link #ledgerImpossible}).
     */
    static void mintUnderTheBurnRedeemer(StateHarness<?> h, TxModel create, Object burn) {
        TxModel t = create.copy();
        t.mintRedeemer = StateHarness.data(burn);
        h.assertRejected(t, "the burn redeemer mints");
        ledgerImpossible(h, create).forEach((how, x) -> org.julclang.state.testkit.LedgerShape.underAttack("ledgerImpossible (" + how + ")", () -> {
            h.assertRejected(x, "the create: " + how);
            return null;
        }));
    }

    /**
     * ADR-0026 D10 (#226 F21, the ledger-rule conjuncts): {@code tx} (an accepted call) changed as no ledger admits, each
     * change deciding one instance-token rule at its boundary: the instance token renamed to 30 bytes (is_instance_token),
     * the state input holding 2 of it (id_of), the create minting 2 (mints_exactly_one), the destroy burning 2
     * (only_burns), a second output holding it (unique_output_with).
     */
    static java.util.Map<String, TxModel> ledgerImpossible(StateHarness<?> h, TxModel tx) {
        var out = new java.util.LinkedHashMap<String, TxModel>();
        byte[] p = h.policy();
        byte[] id = tx.token != null ? tx.token : h.instanceId();
        if (id == null || id.length != 32) return out;
        byte[] token = id, thirty = java.util.Arrays.copyOf(id, 30);
        java.util.function.UnaryOperator<Value> rename = v -> {
            BigInteger q = org.julclang.state.api.Assets.quantity(v, p, token);
            return q.signum() == 0 ? v : org.julclang.state.api.Assets.add(org.julclang.state.api.Assets.subtract(v,
                    org.julclang.state.api.Assets.of(p, token, q)), org.julclang.state.api.Assets.of(p, thirty, q));
        };
        TxModel r = tx.copy();
        for (int i = 0; i < r.inputs.size(); i++) {
            var in = r.inputs.get(i);
            var o = in.resolved();
            r.inputs.set(i, new TxInInfo(in.outRef(), new org.julclang.ledger.TxOut(o.address(), rename.apply(o.value()), o.datum(), o.referenceScript())));
        }
        for (int i = 0; i < r.outputs.size(); i++) {
            var o = r.outputs.get(i);
            r.outputs.set(i, new org.julclang.ledger.TxOut(o.address(), rename.apply(o.value()), o.datum(), o.referenceScript()));
        }
        r.mint = rename.apply(r.mint);
        out.put("the instance token renamed to 30 bytes", r);
        var one = org.julclang.state.api.Assets.of(p, token, BigInteger.ONE);
        org.julclang.ledger.TxOut holder = null;
        for (var o : tx.outputs) if (holder == null && org.julclang.state.api.Assets.quantity(o.value(), p, token).signum() > 0) holder = o;
        if (tx.kind == TxModel.Kind.CREATE) {
            TxModel t = tx.copy();
            t.mint = org.julclang.state.api.Assets.add(t.mint, one);
            out.put("the create minting 2 of the instance token", t);
        } else if (!tx.inputs.isEmpty()) {
            TxModel t = tx.copy();
            for (int i = 0; i < t.inputs.size(); i++) {
                var in = t.inputs.get(i);
                var o = in.resolved();
                if (org.julclang.state.api.Assets.quantity(o.value(), p, token).signum() > 0) {
                    t.inputs.set(i, new TxInInfo(in.outRef(), new org.julclang.ledger.TxOut(o.address(),
                            org.julclang.state.api.Assets.add(o.value(), one), o.datum(), o.referenceScript())));
                }
            }
            out.put("the state input holding 2 of the instance token", t);
            if (tx.kind == TxModel.Kind.DESTROY) {
                TxModel u = t.copy();
                u.mint = org.julclang.state.api.Assets.subtract(u.mint, one);
                out.put("the destroy burning 2 of the instance token", u);
            }
        }
        if (holder != null && tx.kind != TxModel.Kind.DESTROY) {
            TxModel u = tx.copy();
            u.outputs.add(holder);
            out.put("two outputs holding the instance token", u);
        }
        return out;
    }


    // ------------------------------------------------------------------ Counter2

    final StateHarness<Counter2.State> counter = AikenLegs.of(Counter2Client.SPEC);

    @Test
    void counter2_everyActionUnderTheAttackSuite_andTheKindCheck() {
        var s = new Counter2.State(n(4), OWNER);
        var live = counter.live(s, n(3_000_000));
        var inc = counter.act(live, new Counter2Validator.Increment(n(5)), Counter2.increment(s, n(5)), null, null);
        var reset = counter.act(live, new Counter2Validator.Reset(), Counter2.reset(s), OWNER, null);
        System.out.println("[counter2 reset] attacks rejected: " + Attacks.assertAllRejected(counter, reset));
        Ctx cl = counter.ctx(OWNER, BigInteger.ZERO, live.lovelace());
        var close = counter.destroy(live, new Counter2Validator.Close(cl), new Counter2Validator.BurnInstance(), Counter2.close(s, cl), OWNER, cl);
        kinds(counter, inc, live, Counter2.increment(s, n(5)), "increment");
        kinds(counter, reset, live, Counter2.reset(s), "reset");
        kinds(counter, close, live, null, "close");
    }

    // ------------------------------------------------------------------ Vault

    final StateHarness<Vault.State> vault = AikenLegs.of(VaultClient.SPEC);
    static final BigInteger LATER = T0.add(n(3_600_000)), UNLOCKED = T0.subtract(n(60_000));

    @Test
    void vault_kinds_datumLimit_andRequires() {
        var s = new Vault.State(OWNER, UNLOCKED, ADA.multiply(BigInteger.TEN));
        var live = vault.live(s, s.total());
        Ctx dep = vault.ctx(BEN, ADA, live.lovelace().subtract(n(vault.minAda())));
        kinds(vault, vault.act(live, new VaultValidator.Deposit(dep), Vault.deposit(s, dep), BEN, dep), live, Vault.deposit(s, dep), "deposit");
        Ctx w = vault.ctx(OWNER, BigInteger.ZERO, s.total());
        var r = Vault.withdraw(s, ADA, w);
        kinds(vault, vault.act(live, new VaultValidator.Withdraw(ADA, w), r.state(), r.payouts(), OWNER, w), live, r.state(), "withdraw");
        Ctx cl = vault.ctx(OWNER, BigInteger.ZERO, live.lovelace());
        kinds(vault, vault.destroy(live, new VaultValidator.Close(cl), new VaultValidator.BurnInstance(), Vault.close(s, cl), OWNER, cl), live, null, "close");

        // An unlock time so large that the initial state is over the 128-byte datum limit.
        BigInteger huge = BigInteger.TWO.pow(1100);
        Ctx c0 = vault.ctx(OWNER, ADA, BigInteger.ZERO);
        vault.assertRejected(vault.create(new VaultValidator.CreateInstance(vault.seed(), huge, c0), Vault.init(huge, c0), c0),
                "an initial state over maxDatumBytes");
        // require(before(unlockAt)): an unlock time in the past, with the state init would return without the require.
        vault.assertRejected(vault.create(new VaultValidator.CreateInstance(vault.seed(), UNLOCKED, c0), new Vault.State(OWNER, UNLOCKED, ADA), c0),
                "unlockAt in the past");
        // require(received > 0): a deposit of nothing.
        var locked = new Vault.State(OWNER, LATER, ADA);
        var live2 = vault.live(locked, ADA);
        Ctx zero = vault.ctx(BEN, BigInteger.ZERO, ADA);
        vault.assertRejected(vault.act(live2, new VaultValidator.Deposit(zero), locked, BEN, zero), "a deposit of nothing");
        // require(amount > 0): a withdrawal of nothing (no payout, the state unchanged).
        vault.assertRejected(vault.act(live, new VaultValidator.Withdraw(BigInteger.ZERO, w), s, JulcList.empty(), OWNER, w), "a withdrawal of 0");
        // require(amount <= total): more than the vault's total (its UTxO holds more: the deposit, and lovelace sent to it).
        var low = new Vault.State(OWNER, UNLOCKED, ADA);
        var liveLow = vault.live(low, ADA.multiply(BigInteger.TEN));
        Ctx wl = vault.ctx(OWNER, BigInteger.ZERO, ADA.multiply(BigInteger.TEN));
        BigInteger five = ADA.multiply(n(5));
        vault.assertRejected(vault.act(liveLow, new VaultValidator.Withdraw(five, wl), new Vault.State(OWNER, UNLOCKED, ADA.subtract(five)),
                JulcList.of(new Payout(OWNER, five)), OWNER, wl), "more than the total");
    }

    // ------------------------------------------------------------------ Escrow

    final StateHarness<Escrow.State> escrow = AikenLegs.of(EscrowClient.SPEC);

    @Test
    void escrow_kinds_andDatumLimit() {
        BigInteger price = n(25_000_000);
        var s = new Escrow.State(BEN, CAT, ANN, price, T0.add(n(3_600_000)));
        var live = escrow.live(s, price);
        Ctx rel = escrow.ctx(BEN, BigInteger.ZERO, live.lovelace());
        kinds(escrow, escrow.destroy(live, new EscrowValidator.Release(rel), new EscrowValidator.BurnInstance(), Escrow.release(s, rel), BEN, rel),
                live, null, "release");
        Ctx ref = escrow.ctx(CAT, BigInteger.ZERO, live.lovelace());
        kinds(escrow, escrow.destroy(live, new EscrowValidator.Refund(ref), new EscrowValidator.BurnInstance(), Escrow.refund(s, ref), CAT, ref),
                live, null, "refund");
        BigInteger huge = BigInteger.TWO.pow(1700);
        Ctx c0 = escrow.ctx(BEN, price, BigInteger.ZERO);
        escrow.assertRejected(escrow.create(new EscrowValidator.CreateInstance(escrow.seed(), CAT, ANN, huge, c0),
                Escrow.init(CAT, ANN, huge, c0), c0), "an initial state over maxDatumBytes");
        // The states init would return without each of its checks: a 27-byte seller or arbiter (checked inputs), no
        // funds, a deadline in the past.
        BigInteger later = T0.add(n(3_600_000));
        byte[] k27 = new byte[27];
        escrow.assertRejected(escrow.create(new EscrowValidator.CreateInstance(escrow.seed(), k27, ANN, later, c0),
                new Escrow.State(BEN, k27, ANN, price, later), c0), "a 27-byte seller");
        escrow.assertRejected(escrow.create(new EscrowValidator.CreateInstance(escrow.seed(), CAT, k27, later, c0),
                new Escrow.State(BEN, CAT, k27, price, later), c0), "a 27-byte arbiter");
        Ctx unfunded = escrow.ctx(BEN, BigInteger.ZERO, BigInteger.ZERO);
        escrow.assertRejected(escrow.create(new EscrowValidator.CreateInstance(escrow.seed(), CAT, ANN, later, unfunded),
                new Escrow.State(BEN, CAT, ANN, BigInteger.ZERO, later), unfunded), "an unfunded escrow");
        BigInteger past = T0.subtract(BigInteger.ONE);
        escrow.assertRejected(escrow.create(new EscrowValidator.CreateInstance(escrow.seed(), CAT, ANN, past, c0),
                new Escrow.State(BEN, CAT, ANN, price, past), c0), "a deadline in the past");
    }

    // ------------------------------------------------------------------ Oracle

    final StateHarness<Oracle.State> oracle = AikenLegs.of(OracleClient.SPEC);

    @Test
    void oracle_kinds_andDatumLimit() {
        var s = new Oracle.State(OWNER, n(3_000_000), T0.subtract(n(600_000)));
        var live = oracle.live(s, BigInteger.ZERO);
        Ctx c = oracle.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        kinds(oracle, oracle.act(live, new OracleValidator.Post(n(5), c), Oracle.post(s, n(5), c), OWNER, c), live, Oracle.post(s, n(5), c), "post");
        Ctx cl = oracle.ctx(OWNER, BigInteger.ZERO, live.lovelace());
        kinds(oracle, oracle.destroy(live, new OracleValidator.Close(cl), new OracleValidator.BurnInstance(), Oracle.close(s, cl), OWNER, cl),
                live, null, "close");
        BigInteger huge = BigInteger.TWO.pow(4200);
        oracle.assertRejected(oracle.create(new OracleValidator.CreateInstance(oracle.seed(), huge, c), Oracle.init(huge, c), c),
                "an initial state over maxDatumBytes");
        // post(0), with the state post would return without its require.
        oracle.assertRejected(oracle.act(live, new OracleValidator.Post(BigInteger.ZERO, c), new Oracle.State(OWNER, BigInteger.ZERO, T0), OWNER, c),
                "a price of 0");
    }

    // ------------------------------------------------------------------ Pledges

    final StateHarness<Pledges.State> pl = AikenLegs.of(PledgesClient.SPEC);

    static JulcList<Pledges.Share> shares(long a, long b) {
        return JulcList.of(new Pledges.Share(ANN, n(a)), new Pledges.Share(BEN, n(b)));
    }

    static byte[] tag(byte[] label) {
        return Arrays.copyOf(com.bloxbean.cardano.client.crypto.Blake2bUtil.blake2bHash224(label), 8);
    }

    Pledges.State pledges(BigInteger deadline, BigInteger raised, JulcList<Pledges.Share> shares) {
        return new Pledges.State(OWNER, ADA.multiply(BigInteger.TEN), deadline, raised, shares, tag(new byte[]{1}), Optional.empty());
    }

    @Test
    void pledges_kinds_datumLimit_andRequires() {
        var open = pledges(T0.add(n(3_600_000)), BigInteger.ZERO, shares(6_000, 4_000));
        var live = pl.live(open, BigInteger.ZERO);
        Ctx pc = pl.ctx(ANN, n(3_000_000), BigInteger.ZERO);
        kinds(pl, pl.act(live, new PledgesValidator.Pledge(pc), Pledges.pledge(open, pc), ANN, pc), live, Pledges.pledge(open, pc), "pledge");
        var from = new Pledges.Share(ANN, n(6_000));
        kinds(pl, pl.act(live, new PledgesValidator.Reassign(from, CAT), Pledges.reassign(open, from, CAT), OWNER, null), live,
                Pledges.reassign(open, from, CAT), "reassign");
        kinds(pl, pl.act(live, new PledgesValidator.SetBacker(Optional.of(BEN)), Pledges.setBacker(open, Optional.of(BEN)), OWNER, null), live,
                Pledges.setBacker(open, Optional.of(BEN)), "setBacker");
        var done = pledges(T0.subtract(BigInteger.ONE), ADA.multiply(n(20)), shares(6_000, 4_000));
        var liveDone = pl.live(done, n(25_000_003).subtract(n(pl.minAda())));
        Ctx dc = pl.ctx(OWNER, BigInteger.ZERO, liveDone.lovelace());
        kinds(pl, pl.destroy(liveDone, new PledgesValidator.Distribute(dc), new PledgesValidator.BurnInstance(), Pledges.distribute(done, dc), OWNER, dc),
                liveDone, null, "distribute");

        // init: the states init would return without each require, and one over the 1,024-byte datum limit (40 shares).
        Ctx c0 = pl.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        byte[] label = {1};
        record Init(BigInteger goal, JulcList<Pledges.Share> shares, byte[] label, String what) {}
        var many = new ArrayList<Pledges.Share>();
        for (int i = 0; i < 40; i++) many.add(new Pledges.Share(StateHarness.fill(28, i + 1), n(250)));
        for (var bad : List.of(new Init(BigInteger.ZERO, shares(6_000, 4_000), label, "a goal of 0"),
                new Init(ADA, JulcList.of(new Pledges.Share(ANN, n(10_000)), new Pledges.Share(BEN, BigInteger.ZERO)), label, "a share of 0"),
                new Init(ADA, shares(6_000, 3_999), label, "shares that do not total 100%"),
                new Init(ADA, shares(6_000, 4_000), new byte[65], "a 65-byte label"),
                new Init(ADA, JulcList.of(many.toArray(Pledges.Share[]::new)), label, "an initial state over maxDatumBytes"))) {
            var state = new Pledges.State(OWNER, bad.goal(), T0, BigInteger.ZERO, bad.shares(), tag(bad.label()), Optional.empty());
            pl.assertRejected(pl.create(new PledgesValidator.CreateInstance(pl.seed(), bad.goal(), T0, bad.shares(), bad.label(), c0), state, c0),
                    bad.what());
        }
        // pledge less than 1 ADA, as pledge would record it.
        Ctx small = pl.ctx(ANN, n(999_999), BigInteger.ZERO);
        pl.assertRejected(pl.act(live, new PledgesValidator.Pledge(small), new Pledges.State(OWNER, open.goal(), open.deadline(), n(999_999),
                open.shares(), open.tag(), Optional.of(ANN)), ANN, small), "a pledge under 1 ADA");
        // reassign a share that is not there: the shares unchanged.
        var absent = new Pledges.Share(CAT, n(6_000));
        pl.assertRejected(pl.act(live, new PledgesValidator.Reassign(absent, OWNER), open, OWNER, null), "no such share");
        // distribute before the deadline with pledges: the payouts distribute would make after it.
        var early = pledges(T0.add(n(3_600_000)), ADA.multiply(n(20)), shares(6_000, 4_000));
        var liveEarly = pl.live(early, n(25_000_003).subtract(n(pl.minAda())));
        Ctx ec = pl.ctx(OWNER, BigInteger.ZERO, liveEarly.lovelace());
        pl.assertRejected(pl.destroy(liveEarly, new PledgesValidator.Distribute(ec), new PledgesValidator.BurnInstance(),
                Pledges.distribute(done, ec), OWNER, ec), "too early");

        // Ill-formed states (init refuses them, so a ledger never holds them): a share with a 27-byte key, reassigned; and
        // shares that make a payout negative (the generated #pay checks).
        var shortKey = new Pledges.Share(new byte[27], n(6_000));
        var bad = pledges(T0, BigInteger.ZERO, JulcList.of(shortKey, new Pledges.Share(BEN, n(4_000))));
        pl.assertRejected(pl.act(pl.live(bad, BigInteger.ZERO), new PledgesValidator.Reassign(shortKey, CAT),
                pledges(T0, BigInteger.ZERO, JulcList.of(new Pledges.Share(CAT, n(6_000)), new Pledges.Share(BEN, n(4_000)))), OWNER, null),
                "a checked input (from) with a 27-byte key");
        BigInteger balance = n(25_000_000);
        for (var sh : List.of(shares(-2_000, 12_000), shares(6_000, 6_000))) {
            var st = pledges(T0.subtract(BigInteger.ONE), ADA.multiply(n(20)), sh);
            var lv = pl.live(st, balance.subtract(n(pl.minAda())));
            Ctx c = pl.ctx(OWNER, BigInteger.ZERO, lv.lovelace());
            // The payouts without the #pay checks: each share's part, the remainder to the owner; the negative ones are
            // what the continuing balance owes (no output pays a negative amount), so only the positive ones are paid.
            var pays = new ArrayList<Payout>();
            BigInteger sum = BigInteger.ZERO;
            for (var s : sh) {
                BigInteger a = balance.multiply(s.bps()).divide(n(10_000));
                sum = sum.add(a);
                if (a.signum() > 0) pays.add(new Payout(s.to(), a));
            }
            BigInteger rest = balance.subtract(sum);
            if (rest.signum() > 0) pays.add(new Payout(OWNER, rest));
            pl.assertRejected(pl.destroy(lv, new PledgesValidator.Distribute(c), new PledgesValidator.BurnInstance(),
                    JulcList.of(pays.toArray(Payout[]::new)), OWNER, c), "a negative payout (" + sh + ")");
        }
    }

    // ------------------------------------------------------------------ Vectors

    final StateHarness<Vectors.State> vectors = AikenLegs.of(VectorsClient.SPEC);

    @Test
    void vectors_kinds_andANegativePayout() {
        var s = new Vectors.State(OWNER, new byte[0], n(0), n(0), n(0), n(0), JulcList.empty(), Optional.empty());
        var live = vectors.live(s, n(10_000_000));
        byte[] b = {1, 2, 3};
        kinds(vectors, vectors.act(live, new VectorsValidator.Cut(b, n(1), n(1)), Vectors.cut(s, b, n(1), n(1)), null, null), live,
                Vectors.cut(s, b, n(1), n(1)), "cut");
        kinds(vectors, vectors.act(live, new VectorsValidator.Pick(b, n(2)), Vectors.pick(s, b, n(2)), null, null), live, Vectors.pick(s, b, n(2)), "pick");
        kinds(vectors, vectors.act(live, new VectorsValidator.Divide(n(7), n(2)), Vectors.divide(s, n(7), n(2)), null, null), live,
                Vectors.divide(s, n(7), n(2)), "divide");
        var fs = JulcList.of(true);
        kinds(vectors, vectors.act(live, new VectorsValidator.Flag(fs, true), Vectors.flag(s, fs, true), null, null), live, Vectors.flag(s, fs, true), "flag");
        var g = Vectors.give(s, ANN, ADA);
        kinds(vectors, vectors.act(live, new VectorsValidator.Give(ANN, ADA), g.state(), g.payouts(), null, null), live, g.state(), "give");
        Ctx cl = vectors.ctx(ANN, BigInteger.ZERO, live.lovelace());
        kinds(vectors, vectors.destroy(live, new VectorsValidator.Close(cl), new VectorsValidator.BurnInstance(), Vectors.close(s, cl), ANN, cl),
                live, null, "close");
    }

    /**
     * give(b, -1) (#234 final pass D42): without the #pay check the call pays -1, which the continuing output owes: it keeps
     * one lovelace more. In a method of its own: a group mutant killed by an earlier vector of a method ends that method, so
     * the vector that confirms the group's #pay member must not follow one.
     */
    @Test
    void vectors_aNegativePayout_isRefused() {
        var s = new Vectors.State(OWNER, new byte[0], n(0), n(0), n(0), n(0), JulcList.empty(), Optional.empty());
        var live = vectors.live(s, n(10_000_000));
        TxModel t = vectors.act(live, new VectorsValidator.Give(ANN, n(-1)), s, JulcList.empty(), null, null);
        t.outputs.set(t.stateOutput, vectors.stateOut(s, live.lovelace().add(BigInteger.ONE)));
        vectors.assertRejected(t, "a negative payout");
    }

    // ------------------------------------------------------------------ Guards and Branches: no destroy

    /**
     * #253 r6 C219 (V616's all-constructor inventory): BurnInstance (onlyBurns) on a contract with no destroy. The MINT
     * script accepts a context burning the instance token (-1) while the state input's spend (any redeemer: no arm continues
     * nothing) is refused; rule 8 edits each script evaluation both validators accept, so the MINT arm is edited. Burning
     * two under BurnInstance is refused by the MINT script.
     */
    static <S> void burnTheInstance(StateHarness<S> h, S state, Object burnInstance) {
        var live = h.live(state, n(3_000_000));
        var tx = new org.julclang.state.testkit.TxModel(org.julclang.state.testkit.TxModel.Kind.DESTROY);
        tx.token = h.instanceId();
        tx.inputs.add(new org.julclang.ledger.TxInInfo(live.ref(), h.stateOut(state, live.lovelace())));
        tx.spendRedeemers.put(live.ref(), org.julclang.core.PlutusData.constr(0));
        var policy = new org.julclang.ledger.PolicyId(h.policy());
        tx.mint = org.julclang.ledger.Value.singleton(policy, new org.julclang.ledger.TokenName(h.instanceId()), BigInteger.ONE.negate());
        tx.mintRedeemer = StateHarness.data(burnInstance);
        tx.outputs.add(new org.julclang.ledger.TxOut(StateHarness.pkhAddress(OWNER), org.julclang.ledger.Value.lovelace(live.lovelace()),
                new org.julclang.ledger.OutputDatum.NoOutputDatum(), java.util.Optional.empty()));
        tx.signers.add(OWNER);
        var v = h.evaluate(tx);
        assertTrue(v.results().get("MINT").isSuccess(), "the burn alone: " + v);
        assertFalse(v.spend(live.ref()).isSuccess(), "the spend: " + v);
        var two = tx.copy();
        two.mint = org.julclang.ledger.Value.singleton(policy, new org.julclang.ledger.TokenName(h.instanceId()), BigInteger.TWO.negate());
        assertFalse(h.evaluate(two).results().get("MINT").isSuccess(), "burning two");
    }

    final StateHarness<Guards.State> guards = AikenLegs.of(GuardsClient.SPEC);

    @Test
    void guards_kinds_andTheBurnRedeemerNeverMints() {
        Ctx c0 = guards.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        var create = guards.create(new GuardsValidator.CreateInstance(guards.seed(), c0), Guards.init(c0), c0);
        guards.assertAccepted(create);
        mintUnderTheBurnRedeemer(guards, create, new GuardsValidator.BurnInstance());
        burnTheInstance(guards, new Guards.State(OWNER, n(10)), new GuardsValidator.BurnInstance());   // #253 r6 C219
        var s = new Guards.State(OWNER, n(10));
        var live = guards.live(s, BigInteger.ZERO);
        kinds(guards, guards.act(live, new GuardsValidator.Set(n(4)), Guards.set(s, n(4)), null, null), live, Guards.set(s, n(4)), "set");
        kinds(guards, guards.act(live, new GuardsValidator.Check(n(0)), Guards.check(s, n(0)), null, null), live, Guards.check(s, n(0)), "check");
    }

    final StateHarness<Branches.State> branches = AikenLegs.of(BranchesClient.SPEC);

    @Test
    void branches_kinds_andTheBurnRedeemerNeverMints() {
        Ctx c0 = branches.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        var create = branches.create(new BranchesValidator.CreateInstance(branches.seed(), c0), Branches.init(c0), c0);
        branches.assertAccepted(create);
        mintUnderTheBurnRedeemer(branches, create, new BranchesValidator.BurnInstance());
        burnTheInstance(branches, new Branches.State(OWNER, n(0)), new BranchesValidator.BurnInstance());   // #253 r6 C219
        var s = new Branches.State(OWNER, n(0));
        var live = branches.live(s, n(20_000_000));
        var o = Branches.settle(s, ANN, n(1));
        kinds(branches, branches.act(live, new BranchesValidator.Settle(ANN, n(1)), o.state(), o.payouts(), OWNER, null), live, o.state(), "settle");
        kinds(branches, branches.act(live, new BranchesValidator.Grade(n(65)), Branches.grade(s, n(65)), null, null), live, Branches.grade(s, n(65)), "grade");
        kinds(branches, branches.act(live, new BranchesValidator.Walk(n(40)), Branches.walk(s, n(40)), null, null), live, Branches.walk(s, n(40)), "walk");
        kinds(branches, branches.act(live, new BranchesValidator.Power(n(10)), Branches.power(s, n(10)), null, null), live, Branches.power(s, n(10)), "power");
        // settle(to, 50) pays only the owner: a 27-byte to is refused by its check alone (a checked input).
        var next = new Branches.State(OWNER, n(1));
        branches.assertRejected(branches.act(live, new BranchesValidator.Settle(new byte[27], n(50)), next,
                JulcList.of(new Payout(OWNER, n(3_000_000))), OWNER, null), "a 27-byte to");
        // settle(ANN, 5), as it would pay without its require.
        branches.assertRejected(branches.act(live, new BranchesValidator.Settle(ANN, n(5)), next, JulcList.of(new Payout(ANN, n(5_000_000))), OWNER, null),
                "five is refused");
    }

    /**
     * settle(ANN, -1) (#234 final pass D42): without the #pay check the call pays -1 ADA, which the continuing output owes:
     * it keeps 1 ADA more. In a method of its own, for the reason {@link #vectors_aNegativePayout_isRefused} gives.
     */
    @Test
    void branches_aNegativePayout_isRefused() {
        var s = new Branches.State(OWNER, n(0));
        var live = branches.live(s, n(20_000_000));
        var next = new Branches.State(OWNER, n(1));
        TxModel t = branches.act(live, new BranchesValidator.Settle(ANN, n(-1)), next, JulcList.empty(), OWNER, null);
        t.outputs.set(t.stateOutput, branches.stateOut(next, live.lovelace().add(n(1_000_000))));
        branches.assertRejected(t, "a negative payout");
    }

    // ------------------------------------------------------------------ each #pay instance with the check that masks it
    //
    // #234 final pass V208 (ADR-0026 r14): #pay is a DEAD kind, payout.paid's positive-amount check masking every
    // instance, and each instance is still a confirmed member of a group killed by a verdict. One vector per group, each in
    // a method of its own (a group mutant killed by an earlier vector of a method ends that method), named after the
    // contract's scenario methods (each arm's first accepted context, rule 8's base and the budget input, stays theirs:
    // a refused destroy's burn can be accepted by the policy). A destroy that pays
    // the balance is refused with it negative: the state input holds negative lovelace, a context the ledger refuses and
    // the harness allows; a build without #pay and payout.paid's check pays -B, which the outputs cover. A payout of a
    // literal amount or one a require guards also needs the transition rewritten or the require gone (the group's third
    // member): the continuing output then keeps what the payout owes.

    /** A live instance holding -5 ADA in all (the deposit included). */
    static <S> StateHarness.Live<S> negative(StateHarness<S> h, S state) {
        return h.live(state, n(-(h.minAda() + 5_000_000)));
    }

    @Test
    void counter2_payPair_close_aNegativeBalance_isRefused() {
        var s = new Counter2.State(n(4), OWNER);
        var live = negative(counter, s);
        Ctx cl = counter.ctx(OWNER, BigInteger.ZERO, live.lovelace());
        counter.assertRejected(counter.destroy(live, new Counter2Validator.Close(cl), new Counter2Validator.BurnInstance(), JulcList.empty(), OWNER, cl),
                "close with a negative balance");
    }

    @Test
    void vault_payPair_close_aNegativeBalance_isRefused() {
        var s = new Vault.State(OWNER, UNLOCKED, BigInteger.ZERO);
        var live = negative(vault, s);
        Ctx cl = vault.ctx(OWNER, BigInteger.ZERO, live.lovelace());
        vault.assertRejected(vault.destroy(live, new VaultValidator.Close(cl), new VaultValidator.BurnInstance(), JulcList.empty(), OWNER, cl),
                "close with a negative balance");
    }

    @Test
    void vault_payPair_withdraw_aNegativeAmount_isRefused() {
        // Without #pay, payout.paid's check and the positive-amount require: withdraw(-5) pays -5, the output keeps 5 more.
        var s = new Vault.State(OWNER, UNLOCKED, ADA.multiply(BigInteger.TEN));
        var live = vault.live(s, s.total());
        Ctx w = vault.ctx(OWNER, BigInteger.ZERO, s.total());
        var next = new Vault.State(OWNER, UNLOCKED, s.total().add(n(5)));
        TxModel t = vault.act(live, new VaultValidator.Withdraw(n(-5), w), next, JulcList.empty(), OWNER, w);
        t.outputs.set(t.stateOutput, vault.stateOut(next, live.lovelace().add(n(5))));
        vault.assertRejected(t, "withdraw(-5)");
    }

    @Test
    void escrow_payPair_release_aNegativeBalance_isRefused() {
        var s = new Escrow.State(BEN, CAT, ANN, n(25_000_000), T0.add(n(3_600_000)));
        var live = negative(escrow, s);
        Ctx rel = escrow.ctx(BEN, BigInteger.ZERO, live.lovelace());
        escrow.assertRejected(escrow.destroy(live, new EscrowValidator.Release(rel), new EscrowValidator.BurnInstance(), JulcList.empty(), BEN, rel),
                "release with a negative balance");
    }

    @Test
    void escrow_payPair_refund_aNegativeBalance_isRefused() {
        var s = new Escrow.State(BEN, CAT, ANN, n(25_000_000), T0.add(n(3_600_000)));
        var live = negative(escrow, s);
        Ctx ref = escrow.ctx(CAT, BigInteger.ZERO, live.lovelace());
        escrow.assertRejected(escrow.destroy(live, new EscrowValidator.Refund(ref), new EscrowValidator.BurnInstance(), JulcList.empty(), CAT, ref),
                "refund with a negative balance");
    }

    @Test
    void oracle_payPair_close_aNegativeBalance_isRefused() {
        var s = new Oracle.State(OWNER, n(3_000_000), T0.subtract(n(600_000)));
        var live = negative(oracle, s);
        Ctx cl = oracle.ctx(OWNER, BigInteger.ZERO, live.lovelace());
        oracle.assertRejected(oracle.destroy(live, new OracleValidator.Close(cl), new OracleValidator.BurnInstance(), JulcList.empty(), OWNER, cl),
                "close with a negative balance");
    }

    @Test
    void pledges_payPair_distributeUnderTheGoal_aNegativeBalance_isRefused() {
        // raised 0 (under the goal, no deadline wait): distribute pays the owner the whole balance (#pay:spend3.3).
        var s = pledges(T0.add(n(3_600_000)), BigInteger.ZERO, shares(6_000, 4_000));
        var live = negative(pl, s);
        Ctx dc = pl.ctx(OWNER, BigInteger.ZERO, live.lovelace());
        pl.assertRejected(pl.destroy(live, new PledgesValidator.Distribute(dc), new PledgesValidator.BurnInstance(), JulcList.empty(), OWNER, dc),
                "distribute with a negative balance");
    }

    @Test
    void vectors_payPair_close_aNegativeBalance_isRefused() {
        var s = new Vectors.State(OWNER, new byte[0], n(0), n(0), n(0), n(0), JulcList.empty(), Optional.empty());
        var live = negative(vectors, s);
        Ctx cl = vectors.ctx(ANN, BigInteger.ZERO, live.lovelace());
        vectors.assertRejected(vectors.destroy(live, new VectorsValidator.Close(cl), new VectorsValidator.BurnInstance(), JulcList.empty(), ANN, cl),
                "close with a negative balance");
    }

    /** settle(ANN, x), the next state n + 1, paying {@code payouts}, its continuing output holding {@code delta} more than live. */
    void branchesSettle(long x, JulcList<Payout> payouts, long delta, String what) {
        var s = new Branches.State(OWNER, n(0));
        var live = branches.live(s, n(20_000_000));
        var next = new Branches.State(OWNER, n(1));
        TxModel t = branches.act(live, new BranchesValidator.Settle(ANN, n(x)), next, payouts, OWNER, null);
        t.outputs.set(t.stateOutput, branches.stateOut(next, live.lovelace().add(n(delta))));
        branches.assertRejected(t, what);
    }

    @Test
    void branches_payPair_settle0_aPayoutTheTransitionMakesNegative_isRefused() {
        // pay(to, 1_000_000) rewritten to -1 ADA: nothing paid, the continuing output keeps 1 ADA more.
        branchesSettle(0, JulcList.empty(), 1_000_000, "settle(ANN, 0) unpaid, 1 ADA kept");
    }

    @Test
    void branches_payPair_settle1_aPayoutTheTransitionMakesNegative_isRefused() {
        // pay(to, 2_000_000) rewritten to -2 ADA, the owner's 1 ADA paid: the continuing output keeps 1 ADA more.
        branchesSettle(1, JulcList.of(new Payout(OWNER, ADA)), 1_000_000, "settle(ANN, 1) with ANN's payout unpaid, 1 ADA kept");
    }

    @Test
    void branches_payPair_settle1_theOwnersPayoutMadeNegative_isRefused() {
        // pay(owner, 1_000_000) rewritten to -1 ADA, ANN's 2 ADA paid: the continuing output keeps 1 ADA less.
        branchesSettle(1, JulcList.of(new Payout(ANN, ADA.multiply(BigInteger.TWO))), -1_000_000, "settle(ANN, 1) with the owner's payout unpaid");
    }

    @Test
    void branches_payPair_settleElse_aPayoutTheTransitionMakesNegative_isRefused() {
        // pay(owner, 3_000_000) rewritten to -3 ADA: nothing paid, the continuing output keeps 3 ADA more.
        branchesSettle(10, JulcList.empty(), 3_000_000, "settle(ANN, 10) unpaid, 3 ADA kept");
    }
}
