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
import org.julclang.ledger.TokenName;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 r17 (#238 final pass, Codex C46): the crossed cases of D12 class 3, pinned as I8 exceptions. A deposit claim's
 * {@code by} is decoded in full by the Aiken validator ({@code expect by: OutputReference}) before the transition runs;
 * JuLC copies it as it comes. So a claim with a malformed {@code by} on a transaction JuLC refuses with a transition key
 * is refused by Aiken first, untraced. Both rows of Codex's case, in the default and the traced builds of examples/dsl's
 * Pot and Inbox, each beside its controls (Fable's V300 adds the base refused at a check key, {@code Collect: ctxOk},
 * which only the traced builds trace):
 * <ul>
 *   <li>the crossed row: both refuse; JuLC traces the key, Aiken traces nothing (exactly that difference);</li>
 *   <li>the same transaction with {@code by} restored: both refuse with equal traces (JuLC's are the crossed row's);</li>
 *   <li>the malformed {@code by} alone (the deposit and memo valid): the documented class-3 refusal, JuLC accepting and
 *   Aiken refusing untraced;</li>
 *   <li>everything well formed: both accept.</li>
 * </ul>
 */
class AikenCrossedDepositClaimTest {

    static final byte[] OWNER = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] BUYER = AikenEvaluationOrderTest.fill(28, 0x5A);
    static final byte[] TOKEN = AikenEvaluationOrderTest.fill(28, 0x7E);
    static final byte[] POLICY = AikenEvaluationOrderTest.POLICY;
    static final byte[] ID = AikenEvaluationOrderTest.ID;
    static final TxOutRef OWN = AikenEvaluationOrderTest.OWN;
    static final TxOutRef BY = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3B)), BigInteger.TWO);
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;
    static final long IN = 20_000_000;
    static final long X = 1_000_000;

    /** The default (deployable) build, then the traced one. */
    static AikenDslDifferential.Built[] builds;

    @BeforeAll
    static void build() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.putAll(AikenDslDifferential.example("Pot"));
        sources.putAll(AikenDslDifferential.example("Inbox"));
        List<String> validators = List.of("org.julclang.state.examples.dsl.Pot", "org.julclang.state.examples.dsl.Inbox");
        builds = new AikenDslDifferential.Built[]{AikenDslDifferential.build(sources, validators, false),
                AikenDslDifferential.build(sources, validators, true)};
    }

    // ------------------------------------------------------------------ data

    static PlutusData b(byte[] x) {
        return PlutusData.bytes(x);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    /** {@code by} as the ledger writes it, {@code Constr 0 [B txId, I index]}. */
    static final PlutusData GOOD_BY = PlutusData.constr(0, b(BY.txId().hash()), PlutusData.integer(BY.index()));

    /** Codex's malformed {@code by}: a trailing field, {@code Constr 0 [B txId, I index, I 42]}. */
    static final PlutusData BAD_BY = PlutusData.constr(0, b(BY.txId().hash()), PlutusData.integer(BY.index()), i(42));

    static PlutusData lovelaceData(long q) {
        return PlutusData.map(new PlutusData.Pair(b(new byte[0]), PlutusData.map(new PlutusData.Pair(b(new byte[0]), i(q)))));
    }

    static PlutusData tokenData(long q) {
        return PlutusData.map(new PlutusData.Pair(b(TOKEN), PlutusData.map(new PlutusData.Pair(b(new byte[]{0x74}), i(q)))));
    }

    static Value lovelace(long q) {
        return Value.lovelace(BigInteger.valueOf(q));
    }

    static Value tokens(long q) {
        return Value.singleton(new PolicyId(TOKEN), new TokenName(new byte[]{0x74}), BigInteger.valueOf(q));
    }

    static PlutusData ctx(AikenDslDifferential.Built built, String contract) {
        return ctx(built, contract, 0);
    }

    /** The call's Ctx, its balance off by {@code off} (0: the right one). */
    static PlutusData ctx(AikenDslDifferential.Built built, String contract, long off) {
        return PlutusData.constr(0, b(BUYER), i(0), i(IN - built.irs().get(contract).minAda() + off), PlutusData.integer(T0),
                PlutusData.integer(T0.add(WINDOW)));
    }

    static TxOut stateOut(PlutusData datum, Value v) {
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty()),
                v.merge(Value.singleton(new PolicyId(POLICY), new TokenName(ID), BigInteger.ONE)), new OutputDatum.OutputDatumInline(datum),
                Optional.empty());
    }

    /**
     * A receiving call at the instance's input (state {@code before}) with one deposit claim (by {@code by}, worth
     * {@code claimed}, with {@code memo}) on its continuing output (state {@code after}, holding {@code added} more), the
     * depositor's wallet input at {@link #BY} beside it.
     */
    static PlutusData receive(AikenDslDifferential.Built built, PlutusData call, PlutusData before, PlutusData after, Value added,
                              PlutusData by, PlutusData claimed, PlutusData memo) throws Exception {
        PlutusData claim = PlutusData.constr(0, i(0), by, claimed, memo);
        return ScriptContextTestBuilder.spending(OWN, before).redeemer(call)
                .input(new TxInInfo(OWN, stateOut(before, lovelace(IN))))
                .input(new TxInInfo(BY, new TxOut(new Address(new Credential.PubKeyCredential(new PubKeyHash(BUYER)), Optional.empty()),
                        lovelace(IN).merge(tokens(5)), new OutputDatum.NoOutputDatum(), Optional.empty())))
                .output(stateOut(after, lovelace(IN).merge(added)))
                .signer(new PubKeyHash(BUYER))
                .validRange(new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                        new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false)))
                .redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(built.outputVerifier()))),
                        PlutusData.constr(0, PlutusData.list(), PlutusData.list(claim)))
                .buildPlutusData();
    }

    static EvalResult[] run(AikenDslDifferential.Built built, String contract, PlutusData ctx) {
        Program j = built.julc(contract), a = built.aiken(contract);
        return new EvalResult[]{ValidatorTest.evaluate(j, ctx), ValidatorTest.evaluate(a, ctx)};
    }

    static String name(int build, String contract) {
        return contract + (build == 0 ? " (default)" : " (traced)");
    }

    /**
     * The crossed row and its controls on one build: {@code crossed} (malformed {@code by} and the other fault) and
     * {@code restored} (the same with {@code by} restored), {@code classThree} (the malformed {@code by} alone) and
     * {@code valid} (nothing malformed). {@code key}: the trace JuLC refuses the restored row with; null where this build
     * traces none (then both refuse the crossed and restored rows untraced, and the crossed row is no difference; the
     * {@code classThree} row stays asymmetric in every build: JuLC accepts it, Aiken refuses it, D12 class 3).
     */
    static void pinned(int build, String contract, PlutusData crossed, PlutusData restored, PlutusData classThree, PlutusData valid,
                       String key) {
        String n = name(build, contract);
        AikenDslDifferential.Built built = builds[build];
        // Everything well formed: both accept, with equal traces.
        EvalResult[] ok = run(built, contract, valid);
        assertTrue(ok[0].isSuccess(), n + ": JuLC accepts the well-formed call: " + ok[0]);
        assertTrue(ok[1].isSuccess(), n + ": Aiken accepts the well-formed call: " + ok[1]);
        assertEquals(ok[0].traces(), ok[1].traces(), n + ": the well-formed call's traces");
        // `by` restored: both refuse, with equal traces naming the key.
        EvalResult[] r = run(built, contract, restored);
        assertFalse(r[0].isSuccess(), n + ": JuLC refuses with by restored: " + r[0]);
        assertFalse(r[1].isSuccess(), n + ": Aiken refuses with by restored: " + r[1]);
        assertEquals(r[0].traces(), r[1].traces(), n + ": with by restored the traces are equal");
        if (key != null) assertTrue(r[0].traces().contains(key), n + ": with by restored JuLC traces " + key + ": " + r[0].traces());
        else assertEquals(List.of(), r[0].traces(), n + ": this build traces no key for the fault");
        // The crossed row: both refuse; JuLC's traces are the restored row's (the key), Aiken's are empty. Nothing else differs.
        EvalResult[] c = run(built, contract, crossed);
        assertFalse(c[0].isSuccess(), n + ": JuLC refuses the crossed row: " + c[0]);
        assertFalse(c[1].isSuccess(), n + ": Aiken refuses the crossed row: " + c[1]);
        assertEquals(r[0].traces(), c[0].traces(), n + ": JuLC's crossed traces do not depend on by");
        assertEquals(List.of(), c[1].traces(), n + ": Aiken's typed decode of by refuses first, untraced (I8, r17)");
        // The malformed `by` alone: class 3, JuLC accepting and Aiken refusing untraced.
        EvalResult[] t = run(built, contract, classThree);
        assertTrue(t[0].isSuccess(), n + ": JuLC accepts the malformed by alone (class 3): " + t[0]);
        assertFalse(t[1].isSuccess(), n + ": Aiken refuses the malformed by alone (class 3): " + t[1]);
        assertEquals(List.of(), t[1].traces(), n + ": Aiken's class-3 refusal is untraced");
    }

    // ------------------------------------------------------------------ Pot.collect: a token-only deposit

    static PlutusData potState(long collected, long deposits) {
        return PlutusData.constr(0, b(OWNER), i(collected), i(deposits));
    }

    static PlutusData collect(int build, PlutusData by, boolean tokenOnly) throws Exception {
        return collect(build, by, tokenOnly, 0);
    }

    /** As above, the Ctx's balance off by {@code off}. */
    static PlutusData collect(int build, PlutusData by, boolean tokenOnly, long off) throws Exception {
        var built = builds[build];
        PlutusData call = PlutusData.constr(0, ctx(built, "Pot", off));
        return tokenOnly
                ? receive(built, call, potState(0, 0), potState(0, 1), tokens(5), by, tokenData(5), b(BUYER))
                : receive(built, call, potState(0, 0), potState(X, 1), lovelace(X), by, lovelaceData(X), b(BUYER));
    }

    @Test
    void potCollect_aMalformedByBesideATokenOnlyDeposit_isACrossedClassThreeCase() throws Exception {
        for (int build = 0; build < 2; build++) {
            pinned(build, "Pot", collect(build, BAD_BY, true), collect(build, GOOD_BY, true), collect(build, BAD_BY, false),
                    collect(build, GOOD_BY, false), "nothing deposited");
        }
    }

    @Test
    void potCollect_aMalformedByBesideAWrongCtx_isACrossedClassThreeCase() throws Exception {
        // Fable's V300 (#238 final pass): the base refused at `Collect: ctxOk`, a check key (traced builds only); JuLC
        // checks it after the transition, Aiken's decode of `by` refuses before it. The default build traces neither.
        for (int build = 0; build < 2; build++) {
            pinned(build, "Pot", collect(build, BAD_BY, false, -1), collect(build, GOOD_BY, false, -1), collect(build, BAD_BY, false),
                    collect(build, GOOD_BY, false), build == 1 ? "Collect: ctxOk" : null);
        }
    }

    // ------------------------------------------------------------------ Inbox.keyed: a 27-byte Key memo (memo-crossed)

    static PlutusData inboxState(long keys) {
        PlutusData none = PlutusData.constr(1), no = PlutusData.constr(0), plain = PlutusData.constr(0);
        return PlutusData.constr(0, b(OWNER), i(0), i(0), i(0), i(0), i(0), i(0), none, i(keys), i(0), no, none, plain);
    }

    static PlutusData keyed(int build, PlutusData by, int memoBytes) throws Exception {
        var built = builds[build];
        PlutusData call = PlutusData.constr(1, ctx(built, "Inbox"));
        return receive(built, call, inboxState(0), inboxState(1), lovelace(X), by, lovelaceData(X),
                b(AikenEvaluationOrderTest.fill(memoBytes, 0x6B)));
    }

    @Test
    void inboxKeyed_aMalformedByBesideAShortKeyMemo_isACrossedClassThreeCase() throws Exception {
        for (int build = 0; build < 2; build++) {
            pinned(build, "Inbox", keyed(build, BAD_BY, 27), keyed(build, GOOD_BY, 27), keyed(build, BAD_BY, 28),
                    keyed(build, GOOD_BY, 28), "#memo:spend1.1");
        }
    }
}
