package org.julclang.state.examples.dsl;

import org.julclang.core.types.JulcList;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.Payout;
import org.julclang.state.api.Payouts;
import org.julclang.state.api.RequireException;
import org.julclang.state.testkit.Attacks;
import org.julclang.state.testkit.StateHarness;
import org.julclang.state.testkit.TxModel;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 D10 for the M1 contracts that have no harness scenario of their own (Vectors and Branches are checked by the
 * toolchain's four-way tests, Oracle by examples/oracle's DevKit test): their calls as transactions, on both scripts
 * ({@link AikenLegs}). The call vectors are the four-way tests' (JscV2FourWayTest, JscV2M1eR2BuildTest). Each call runs on
 * the JVM first: what it accepts is built as the runtime would build it and must be accepted (with the attack suite
 * refused); what it refuses is built with the unchanged state and must be refused; and every accepted call is also tried
 * with a wrong next state, which must be refused. Every one of these transactions is evaluated by both scripts with equal
 * verdicts.
 */
class M1VectorsAikenTest {
    static final byte[] OWNER = StateHarness.fill(28, 0x0A);
    static final byte[] ANN = StateHarness.fill(28, 0xA1);
    static final BigInteger T0 = StateHarness.T0;
    static final BigInteger ADA = BigInteger.valueOf(1_000_000);

    static BigInteger n(long v) {
        return BigInteger.valueOf(v);
    }

    @BeforeAll
    static void crypto() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
    }

    record Counts(int[] c) {
        Counts() {
            this(new int[3]);
        }

        @Override
        public String toString() {
            return c[0] + " accepted (" + c[2] + " attacks refused), " + c[1] + " refused";
        }
    }

    /** A JVM step: the next state and payouts, or a refusal. */
    record Step<S>(S next, JulcList<Payout> payouts) {}

    /**
     * One action call: accepted with the attack suite refused when the JVM accepts it (and refused with {@code wrong} as
     * the next state), refused with the state unchanged when the JVM refuses it.
     */
    static <S> void action(StateHarness<S> h, StateHarness.Live<S> live, Object redeemer, Supplier<Step<S>> jvm,
                           java.util.function.UnaryOperator<S> wrong, byte[] signer, Ctx ctx, Counts counts) {
        Step<S> step;
        try {
            step = jvm.get();
        } catch (RequireException refused) {   // a require: both validators refuse, naming its key (traced builds, I8)
            AikenLegs.expecting(refused.getMessage(), () -> h.assertRejected(h.act(live, redeemer, live.state(), JulcList.empty(), signer, ctx),
                    "the JVM refuses: " + refused.getMessage()));
            counts.c()[1]++;
            return;
        } catch (ArithmeticException refused) {   // a zero divisor: a builtin failure on chain, with no key (untraced on both)
            AikenLegs.expecting(AikenLegs.NO_KEY, () ->
                    h.assertRejected(h.act(live, redeemer, live.state(), JulcList.empty(), signer, ctx), "the JVM refuses: " + refused.getMessage()));
            counts.c()[1]++;
            return;
        }
        TxModel tx = h.act(live, redeemer, step.next(), step.payouts(), signer, ctx);
        h.assertAccepted(tx);
        counts.c()[0]++;
        counts.c()[2] += Attacks.assertAllRejected(h, tx);
        if (wrong != null) {
            h.assertRejected(h.act(live, redeemer, wrong.apply(step.next()), step.payouts(), signer, ctx), "a next state other than the method's");
        }
    }

    /**
     * A call a modifier forbids the signer (the validator's check, not the method's): built as the runtime would, refused.
     * When the JVM refuses the call too, the transaction keeps the state unchanged (still refused: no case is skipped).
     */
    static <S> void strangerAct(StateHarness<S> h, StateHarness.Live<S> live, Object redeemer, Supplier<Step<S>> jvm, byte[] signer,
                                Ctx ctx, Counts counts) {
        Step<S> step;
        try {
            step = jvm.get();
        } catch (RequireException refused) {
            // The JVM's key: both validators trace it (JuLC's order: the transition runs before the modifier's check).
            AikenLegs.expecting(refused.getMessage(), () ->
                    h.assertRejected(h.act(live, redeemer, live.state(), JulcList.empty(), signer, ctx), "a stranger's refused call: " + refused.getMessage()));
            counts.c()[1]++;
            return;
        }
        h.assertRejected(h.act(live, redeemer, step.next(), step.payouts(), signer, ctx), "signed by someone the modifier refuses");
        counts.c()[1]++;
    }

    // ------------------------------------------------------------------ Oracle

    final StateHarness<Oracle.State> oracle = AikenLegs.of(OracleClient.SPEC);

    @Test
    void oracle_initPostClose() {
        var counts = new Counts();
        for (BigInteger price : List.of(n(3_000_000), n(1), n(0), n(-5))) {
            Ctx c = oracle.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
            Oracle.State s;
            try {
                s = Oracle.init(price, c);
            } catch (RequireException refused) {
                AikenLegs.expecting(refused.getMessage(), () -> oracle.assertRejected(oracle.create(new OracleValidator.CreateInstance(oracle.seed(), price, c),
                        new Oracle.State(OWNER, price, T0), c), "a price that is not positive"));
                counts.c()[1]++;
                continue;
            }
            assertEquals(T0, s.updatedAt(), "stamped with the window's start");
            var create = oracle.create(new OracleValidator.CreateInstance(oracle.seed(), price, c), s, c);
            oracle.assertAccepted(create);
            counts.c()[0]++;
            counts.c()[2] += Attacks.assertAllRejected(oracle, create);
            oracle.assertRejected(oracle.create(new OracleValidator.CreateInstance(oracle.seed(), price, c),
                    new Oracle.State(OWNER, price, T0.subtract(BigInteger.ONE)), c), "another time stamp");
        }
        var s = new Oracle.State(OWNER, n(3_000_000), T0.subtract(n(600_000)));
        var live = oracle.live(s, BigInteger.ZERO);
        for (byte[] who : List.of(OWNER, ANN)) {
            for (BigInteger price : List.of(n(5_000_000), n(0))) {
                Ctx c = oracle.ctx(who, BigInteger.ZERO, BigInteger.ZERO);
                if (who == OWNER) {
                    action(oracle, live, new OracleValidator.Post(price, c), () -> new Step<>(Oracle.post(s, price, c), JulcList.empty()),
                            x -> new Oracle.State(x.publisher(), x.price(), x.updatedAt().add(BigInteger.ONE)), who, c, counts);
                } else {
                    // only publisher is the validator's check (@SignedBy): a stranger's call, built as the runtime would.
                    strangerAct(oracle, live, new OracleValidator.Post(price, c), () -> new Step<>(Oracle.post(s, price, c), JulcList.empty()), who, c, counts);
                }
            }
        }
        for (byte[] who : List.of(OWNER, ANN)) {
            Ctx c = oracle.ctx(who, BigInteger.ZERO, live.lovelace());
            JulcList<Payout> out = Oracle.close(s, c);
            var tx = oracle.destroy(live, new OracleValidator.Close(c), new OracleValidator.BurnInstance(), out, who, c);
            if (who == OWNER) {
                oracle.assertAccepted(tx);
                counts.c()[0]++;
                counts.c()[2] += Attacks.assertAllRejected(oracle, tx);
                oracle.assertRejected(oracle.destroy(live, new OracleValidator.Close(c), new OracleValidator.BurnInstance(),
                        Payouts.of(ANN, live.lovelace()), who, c), "paid to someone else");
            } else {
                oracle.assertRejected(tx, "a stranger closes");
                counts.c()[1]++;
            }
        }
        System.out.println("[aiken parity] Oracle: " + counts);
    }

    // ------------------------------------------------------------------ Vectors

    final StateHarness<Vectors.State> vectors = AikenLegs.of(VectorsClient.SPEC);

    static Vectors.State vs() {
        return new Vectors.State(OWNER, new byte[0], n(0), n(0), n(0), n(0), JulcList.empty(), Optional.empty());
    }

    /** A wrong next state: the same with octet + 1. */
    static Vectors.State off(Vectors.State s) {
        return new Vectors.State(s.owner(), s.cut(), s.octet().add(BigInteger.ONE), s.size(), s.q(), s.r(), s.flags(), s.seen());
    }

    @Test
    void vectors_bytesAtTheirDomainEdges() {
        var counts = new Counts();
        Ctx c0 = vectors.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        var create = vectors.create(new VectorsValidator.CreateInstance(vectors.seed(), c0), Vectors.init(c0), c0);
        vectors.assertAccepted(create);
        counts.c()[2] += Attacks.assertAllRejected(vectors, create);
        byte[] b70 = new byte[70];
        for (int i = 0; i < b70.length; i++) b70[i] = (byte) (i * 37 + 200);
        BigInteger two31 = BigInteger.ONE.shiftLeft(31), two64p1 = BigInteger.ONE.shiftLeft(64).add(BigInteger.ONE);
        var live = vectors.live(vs(), BigInteger.ZERO);
        // #234 review C8: the four-way vector pick([0xff], 0) = 255 (an unsigned octet) too.
        for (byte[] bs : List.of(new byte[0], new byte[]{1, 2, 3}, new byte[]{(byte) 0xff}, b70)) {
            long len = bs.length;
            var edges = new ArrayList<>(List.of(n(-1), n(0), n(len - 1), n(len), two31.subtract(BigInteger.ONE), two31, two64p1));
            for (BigInteger i : edges) {
                for (BigInteger k : edges) {
                    action(vectors, live, new VectorsValidator.Cut(bs, i, k), () -> new Step<>(Vectors.cut(vs(), bs, i, k), JulcList.empty()),
                            M1VectorsAikenTest::off, null, null, counts);
                }
                action(vectors, live, new VectorsValidator.Pick(bs, i), () -> new Step<>(Vectors.pick(vs(), bs, i), JulcList.empty()),
                        M1VectorsAikenTest::off, null, null, counts);
            }
        }
        System.out.println("[aiken parity] Vectors (bytes): " + counts);
        assertTrue(counts.c()[0] > 0 && counts.c()[1] > 0);
    }

    /**
     * #234 review C5: a call whose argument holds the script's own hash. The JuLC leg's context is retargeted only at the
     * typed script-hash positions, so the argument stays the Aiken policy's bytes on both legs and both accept the method's
     * next state (a blind byte rewrite changed the argument, and the legs disagreed).
     */
    @Test
    void vectors_anArgumentEqualToTheOwnPolicy_isNotRewritten() {
        var counts = new Counts();
        var live = vectors.live(vs(), BigInteger.ZERO);
        byte[] policy = vectors.policy();
        for (BigInteger i : List.of(n(0), n(27))) {
            action(vectors, live, new VectorsValidator.Pick(policy, i), () -> new Step<>(Vectors.pick(vs(), policy, i), JulcList.empty()),
                    M1VectorsAikenTest::off, null, null, counts);
        }
        assertEquals(2, counts.c()[0], counts.toString());
    }

    /**
     * #253 r7 (the coordinator's ruling (c) on C338): the same calls with a 28-byte argument equal to no script hash. The
     * own-policy argument's contexts are no rule-8 base (the renaming is not one to one on them: C338, b'); these are
     * translatable bases of the same arm, whose edits keep the arm's kill evidence (the byte guards of bytes.byte_at, the
     * payout requires). The own-policy test stays, as #234 C5's.
     */
    @Test
    void vectors_pickAtTheSameIndices_anArgumentEqualToNoScriptHash() {
        var counts = new Counts();
        var live = vectors.live(vs(), BigInteger.ZERO);
        byte[] arg = new byte[28];
        for (int i = 0; i < arg.length; i++) arg[i] = (byte) (0x3C + 7 * i);
        assertFalse(java.util.Arrays.equals(arg, vectors.policy()), "the argument is not the Aiken policy");
        assertFalse(java.util.Arrays.equals(arg, AikenLegs.julcPolicy(VectorsClient.SPEC)), "the argument is not the JuLC policy");
        for (BigInteger i : List.of(n(0), n(27))) {
            action(vectors, live, new VectorsValidator.Pick(arg, i), () -> new Step<>(Vectors.pick(vs(), arg, i), JulcList.empty()),
                    M1VectorsAikenTest::off, null, null, counts);
        }
        assertEquals(2, counts.c()[0], counts.toString());
    }

    @Test
    void vectors_integerSigns() {
        var counts = new Counts();
        var live = vectors.live(vs(), BigInteger.ZERO);
        BigInteger big = BigInteger.TWO.pow(130).add(n(12345));
        var pairs = new ArrayList<BigInteger[]>();
        for (long[] v : new long[][]{{7, 3}, {-7, 3}, {7, -3}, {-7, -3}, {0, 5}, {-1, 2}, {7, 0}}) pairs.add(new BigInteger[]{n(v[0]), n(v[1])});
        for (BigInteger a : List.of(big, big.negate(), n(1))) {
            for (BigInteger d : List.of(n(3), n(-3), big, big.negate().add(n(7)))) pairs.add(new BigInteger[]{a, d});
        }
        for (BigInteger[] p : pairs) {
            action(vectors, live, new VectorsValidator.Divide(p[0], p[1]), () -> new Step<>(Vectors.divide(vs(), p[0], p[1]), JulcList.empty()),
                    M1VectorsAikenTest::off, null, null, counts);
        }
        // By hand (the four-way test's): truncation toward zero.
        assertEquals(n(-2), Vectors.divide(vs(), n(-7), n(3)).q());
        assertEquals(n(-1), Vectors.divide(vs(), n(-7), n(3)).r());
        System.out.println("[aiken parity] Vectors (signs): " + counts);
    }

    @Test
    void vectors_booleanCollections_payments_andDestroy() {
        var counts = new Counts();
        for (List<Boolean> stored : List.<List<Boolean>>of(List.of(), List.of(true, false), List.of(false))) {
            for (Optional<Boolean> seen : List.of(Optional.<Boolean>empty(), Optional.of(true), Optional.of(false))) {
                var s = new Vectors.State(OWNER, new byte[0], n(0), n(0), n(0), n(0), JulcList.of(stored.toArray(Boolean[]::new)), seen);
                var live = vectors.live(s, n(5_000_000));
                for (List<Boolean> fs : List.<List<Boolean>>of(List.of(), List.of(true, false), List.of(false), List.of(true, true))) {
                    for (boolean x : List.of(true, false)) {
                        var list = JulcList.of(fs.toArray(Boolean[]::new));
                        action(vectors, live, new VectorsValidator.Flag(list, x), () -> new Step<>(Vectors.flag(s, list, x), JulcList.empty()),
                                M1VectorsAikenTest::off, null, null, counts);
                    }
                }
                Ctx c = vectors.ctx(ANN, BigInteger.ZERO, live.lovelace());
                var out = Vectors.close(s, c);
                var close = vectors.destroy(live, new VectorsValidator.Close(c), new VectorsValidator.BurnInstance(), out, ANN, c);
                vectors.assertAccepted(close);
                counts.c()[0]++;
                counts.c()[2] += Attacks.assertAllRejected(vectors, close);
            }
        }
        // give: a payout's recipient is evaluated even for a zero amount; a negative amount is refused.
        var live = vectors.live(vs(), n(10_000_000));
        for (byte[] key : List.of(new byte[]{0}, ANN)) {
            for (long amount : List.of(0L, 1_000_000L, -1L)) {
                action(vectors, live, new VectorsValidator.Give(key, n(amount)), () -> {
                    var o = Vectors.give(vs(), key, n(amount));
                    return new Step<>(o.state(), o.payouts());
                }, M1VectorsAikenTest::off, null, null, counts);
            }
        }
        System.out.println("[aiken parity] Vectors (Booleans, give, close): " + counts);
    }

    // ------------------------------------------------------------------ Branches

    final StateHarness<Branches.State> branches = AikenLegs.of(BranchesClient.SPEC);

    @Test
    void branches_elseIfChains() {
        var counts = new Counts();
        var s0 = new Branches.State(OWNER, n(0));
        Ctx c0 = branches.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        var create = branches.create(new BranchesValidator.CreateInstance(branches.seed(), c0), Branches.init(c0), c0);
        branches.assertAccepted(create);
        counts.c()[2] += Attacks.assertAllRejected(branches, create);
        var live = branches.live(s0, n(20_000_000));
        java.util.function.UnaryOperator<Branches.State> wrong = x -> new Branches.State(x.owner(), x.n().add(BigInteger.ONE));
        for (long x : new long[]{0, 1, 2, 5, 9, 10, 50, -3}) {
            action(branches, live, new BranchesValidator.Settle(ANN, n(x)), () -> {
                var o = Branches.settle(s0, ANN, n(x));
                return new Step<>(o.state(), o.payouts());
            }, wrong, OWNER, null, counts);
            strangerAct(branches, live, new BranchesValidator.Settle(ANN, n(x)), () -> {
                var o = Branches.settle(s0, ANN, n(x));
                return new Step<>(o.state(), o.payouts());
            }, ANN, null, counts);
        }
        for (long x = -5; x <= 125; x += 5) {
            long v = x;
            action(branches, live, new BranchesValidator.Grade(n(v)), () -> new Step<>(Branches.grade(s0, n(v)), JulcList.empty()), wrong, null, null, counts);
        }
        for (long x : new long[]{0, 1, 7, 8, 9, 10, 20, 40}) {
            action(branches, live, new BranchesValidator.Walk(n(x)), () -> new Step<>(Branches.walk(s0, n(x)), JulcList.empty()), wrong, null, null, counts);
        }
        for (long e : new long[]{0, 10, 1024, -1, 1025}) {
            action(branches, live, new BranchesValidator.Power(n(e)), () -> new Step<>(Branches.power(s0, n(e)), JulcList.empty()), wrong, null, null, counts);
        }
        // pow's exponent guard (#234 review r2, C12): refused also with the state pow would give without the guard (2^-1
        // comes out of the squaring as 1; 2^1025 fits the datum), so a validator missing the guard cannot pass.
        for (BigInteger[] bad : List.of(new BigInteger[]{n(-1), BigInteger.ONE}, new BigInteger[]{n(1025), BigInteger.TWO.pow(1025)})) {
            String key = assertThrows(RequireException.class, () -> Branches.power(s0, bad[0])).getMessage();
            AikenLegs.expecting(key, () -> branches.assertRejected(branches.act(live, new BranchesValidator.Power(bad[0]),
                    new Branches.State(OWNER, bad[1]), JulcList.empty(), null, null), "power(" + bad[0] + ") with the unguarded result"));
            counts.c()[1]++;
        }
        // By hand (the build test's): grade(65) is 65 (the branch with statements), walk(40) is 8.
        assertEquals(n(65), Branches.grade(s0, n(65)).n());
        assertEquals(n(8), Branches.walk(s0, n(40)).n());
        System.out.println("[aiken parity] Branches: " + counts);
    }
    // ------------------------------------------------------------------ Guards

    final StateHarness<Guards.State> guards = AikenLegs.of(GuardsClient.SPEC);

    /** DslTest's Guards cases widened: an untaken arm and the right side of a false || divide by zero. */
    @Test
    void guards_untakenArmsAndShortCircuits() {
        var counts = new Counts();
        Ctx c0 = guards.ctx(OWNER, BigInteger.ZERO, BigInteger.ZERO);
        var create = guards.create(new GuardsValidator.CreateInstance(guards.seed(), c0), Guards.init(c0), c0);
        guards.assertAccepted(create);
        counts.c()[2] += Attacks.assertAllRejected(guards, create);
        java.util.function.UnaryOperator<Guards.State> wrong = x -> new Guards.State(x.owner(), x.n().add(BigInteger.ONE));
        for (long n0 : new long[]{10, -4}) {
            var s = new Guards.State(OWNER, n(n0));
            var live = guards.live(s, BigInteger.ZERO);
            for (long d : new long[]{0, 1, 4, 50, 51, 100, 200, -3, -200}) {
                action(guards, live, new GuardsValidator.Set(n(d)), () -> new Step<>(Guards.set(s, n(d)), JulcList.empty()), wrong, null, null, counts);
                action(guards, live, new GuardsValidator.Check(n(d)), () -> new Step<>(Guards.check(s, n(d)), JulcList.empty()), wrong, null, null, counts);
            }
        }
        System.out.println("[aiken parity] Guards: " + counts);
    }
}
