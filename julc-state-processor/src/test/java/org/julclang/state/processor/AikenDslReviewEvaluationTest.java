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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M2, review r1 on #238 (Codex C1, C2, C9): real {@code .jsc} contracts built by both backends from the same
 * source and run on the same script contexts, with the same verdict and traces. Quorums: two thresholds over one key
 * list, in the state and in the params, at create and on a continuing output (C1). Treasury: a create whose params
 * credential is malformed (C2, Codex's counterexamples). Effects: a generated canonical map update (replacement,
 * unequal-length keys, duplicates and unsorted input), two sends with missing, surplus or reordered claims, and a user
 * burn next to the lifecycle burn (C9).
 */
class AikenDslReviewEvaluationTest {

    static final byte[] K1 = AikenEvaluationOrderTest.fill(28, 0x11);
    static final byte[] K2 = AikenEvaluationOrderTest.fill(28, 0x22);
    static final byte[] OWNER = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] POLICY = AikenEvaluationOrderTest.POLICY;
    static final byte[] ID = AikenEvaluationOrderTest.ID;
    static final TxOutRef OWN = AikenEvaluationOrderTest.OWN;
    static final TxOutRef SEED = AikenEvaluationOrderTest.SEED;
    static final BigInteger T0 = AikenEvaluationOrderTest.T0;
    static final BigInteger WINDOW = AikenEvaluationOrderTest.WINDOW;
    static final long IN = 20_000_000;
    static final byte[] LABEL = {0x6c};

    static final String QUORUMS = """
            jsc 1
            package t.dsl

            contract Quorums {
              params { board: List<Key>, low: Int, top: Int }
              state { members: List<Key>, need: Int, high: Int, n: Int }

              init(members: List<Key>, need: Int, high: Int) {
                return { members, need, high, n: 0 }
              }

              action bump() quorum members need {
                return { ...state, n: n + 1 }
              }

              action raise(h: Int) quorum members high {
                return { ...state, high: h }
              }

              action low() quorum params.board params.low {
                return state
              }

              action top() quorum params.board params.top {
                return state
              }
            }
            """;

    static final String EFFECTS = """
            jsc 1
            package t.dsl

            type Ref = { id: Bytes, index: Int }

            type Wrapped = { ref: Ref }

            contract Effects(maxDatumBytes = 512, assetSlots = 4) {
              state { owner: Key, m: Map<Bytes, Int>, label: Bytes }

              init() {
                return { owner: caller, m: Map.empty(), label: #6c }
              }

              action put(k: Bytes, v: Int) {
                return { ...state, m: m.set(k, v) }
              }

              action pay2(a: Key, b: Key, x: Int, y: Int) open {
                send(wallet(a), Value.lovelace(x))
                send(wallet(b), Value.lovelace(y))
                return state
              }

              action payTo(to: Address, x: Int) open {
                send(to, Value.lovelace(x))
                return state
              }

              action payTag(to: Address, x: Int, tag: Ref) open {
                send(to, Value.lovelace(x), tag)
                return state
              }

              destroy close(n: Int) only owner {
                burn(label, n)
                pay(owner, balance)
              }

              action payWrapped(to: Address, x: Int, tag: Wrapped) open {
                send(to, Value.lovelace(x), tag)
                return state
              }
            }
            """;

    /** A view reading the params (review C6 on #238) and an event declared but never emitted (C7). */
    static final String VIEWS = """
            jsc 1
            package t.dsl

            contract Views {
              params { cap: Int }
              state { n: Int }

              event Changed { n: Int }

              init() {
                return { n: 0 }
              }

              action bump() {
                require(n < params.cap, "at the cap")
                return { n: n + 1 }
              }

              view left(): Int = params.cap - n
            }
            """;

    /** A read state with top-level and nested Int and Bytes fields (Fable #236 r2 M5), and a reader that reads some. */
    static final String SRC = """
            jsc 1
            package t.dsl

            type Inner = { k: Int, b: Bytes }

            contract Src {
              state { tag: Bytes, n: Int, extra: Int, inner: Inner }

              init() {
                return { tag: #01, n: 1, extra: 0, inner: { k: 2, b: #02 } }
              }

              action bump() {
                return { ...state, n: n + 1 }
              }
            }
            """;

    static final String RDR = """
            jsc 1
            package t.dsl

            import contract { Src } from "./Src.jsc"

            contract Rdr {
              params { feed: Instance<Src> }
              state { seen: Int, tag: Bytes, k: Int }

              init() {
                return { seen: 0, tag: #00, k: 0 }
              }

              // Reads t.n, t.tag and t.inner.k (never t.extra or t.inner.b).
              action look(t: reads params.feed) {
                return { seen: t.n, tag: t.tag, k: t.inner.k }
              }

              // Reads no field of t.
              action peek(t: reads params.feed) {
                return { ...state, seen: seen + 1 }
              }
            }
            """;

    /** Two deposits into one instance in one call (review V3, the deposits' distinct check). */
    static final String TWICE = """
            jsc 1
            package org.julclang.state.examples.dsl

            import contract { Pot } from "./Pot.jsc"

            contract Twice {
              params { pot: Instance<Pot> }
              state { owner: Key, n: Int }

              init() {
                return { owner: caller, n: 0 }
              }

              action give(x: Int) payable open {
                require(received == 2 * x, "pay twice x")
                deposit(params.pot, Value.lovelace(x), caller)
                deposit(params.pot, Value.lovelace(x), caller)
                return { ...state, n: n + 1 }
              }
            }
            """;

    static AikenDslDifferential.Built built;
    static byte[] outputVerifier;

    @BeforeAll
    static void build() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("t/dsl/Quorums.jsc", QUORUMS);
        sources.put("t/dsl/Effects.jsc", EFFECTS);
        sources.put("t/dsl/Views.jsc", VIEWS);
        sources.put("t/dsl/Src.jsc", SRC);
        sources.put("t/dsl/Rdr.jsc", RDR);
        sources.putAll(AikenDslDifferential.example("Treasury"));
        sources.putAll(AikenDslDifferential.example("Pot"));
        sources.put("org/julclang/state/examples/dsl/Twice.jsc", TWICE);
        built = AikenDslDifferential.build(sources, List.of("t.dsl.Quorums", "t.dsl.Effects", "t.dsl.Views", "t.dsl.Rdr",
                "org.julclang.state.examples.dsl.Treasury", "org.julclang.state.examples.dsl.Twice"));
        outputVerifier = built.outputVerifier();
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

    static PlutusData keys(byte[]... ks) {
        var l = new ArrayList<PlutusData>();
        for (byte[] k : ks) l.add(b(k));
        return PlutusData.list(l.toArray(PlutusData[]::new));
    }

    static PlutusData ctx(byte[] caller, long received, long balance) {
        return PlutusData.constr(0, b(caller), i(received), i(balance), PlutusData.integer(T0), PlutusData.integer(T0.add(WINDOW)));
    }

    static Interval window() {
        return new Interval(new IntervalBound(new IntervalBoundType.Finite(T0), true),
                new IntervalBound(new IntervalBoundType.Finite(T0.add(WINDOW)), false));
    }

    static Value lovelace(long q) {
        return Value.lovelace(BigInteger.valueOf(q));
    }

    static Value token(byte[] policy, byte[] name, long q) {
        return Value.singleton(new PolicyId(policy), new TokenName(name), BigInteger.valueOf(q));
    }

    static Address script() {
        return new Address(new Credential.ScriptCredential(new ScriptHash(POLICY)), Optional.empty());
    }

    static Address wallet(byte[] key) {
        return new Address(new Credential.PubKeyCredential(new PubKeyHash(key)), Optional.empty());
    }

    static TxOut stateOut(PlutusData datum, Value v, byte[] id) {
        return new TxOut(script(), v.merge(token(POLICY, id, 1)), new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    static long minAda(String contract) {
        return built.irs().get(contract).minAda();
    }

    /** JuLC's and Aiken's verdicts and traces agree on {@code ctx}; returns JuLC's result. */
    static EvalResult agree(String contract, PlutusData params, PlutusData ctx) {
        Program j = built.julc(contract), a = built.aiken(contract);
        EvalResult rj = params == null ? ValidatorTest.evaluate(j, ctx) : ValidatorTest.evaluate(j, params, ctx);
        EvalResult ra = params == null ? ValidatorTest.evaluate(a, ctx) : ValidatorTest.evaluate(a, params, ctx);
        assertEquals(rj.isSuccess(), ra.isSuccess(), contract + ": JuLC " + rj + " / Aiken " + ra);
        assertEquals(rj.traces(), ra.traces(), contract + ": the Aiken validator traces as the JuLC one does: " + ra);
        return rj;
    }

    static EvalResult same(String contract, PlutusData params, PlutusData ctx, boolean accepted) {
        EvalResult j = agree(contract, params, ctx);
        assertEquals(accepted, j.isSuccess(), contract + ": " + j);
        return j;
    }

    static void refused(String contract, PlutusData params, PlutusData ctx, String trace) {
        EvalResult j = same(contract, params, ctx, false);
        if (trace != null) assertTrue(j.traces().contains(trace), "JuLC traces " + j.traces());
    }

    // ------------------------------------------------------------------ C1: two thresholds over one key list

    static PlutusData quorumParams(long low, long top) {
        return PlutusData.constr(0, keys(K1, K2), i(low), i(top));
    }

    static PlutusData quorumState(long need, long high, long n) {
        return PlutusData.constr(0, keys(K1, K2), i(need), i(high), i(n));
    }

    static PlutusData createQuorums(long need, long high) {
        byte[] id = AikenEvaluationOrderTest.seededId();
        Value thread = token(POLICY, id, 1);
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY))
                .redeemer(PlutusData.constr(0, ref(SEED), keys(K1, K2), i(need), i(high)))
                .input(new TxInInfo(SEED, new TxOut(wallet(OWNER), lovelace(50_000_000), new OutputDatum.NoOutputDatum(), Optional.empty())))
                .mint(thread)
                .output(new TxOut(script(), lovelace(minAda("Quorums")).merge(thread), new OutputDatum.OutputDatumInline(quorumState(need, high, 0)),
                        Optional.empty()))
                .buildPlutusData();
    }

    @Test
    void quorums_createWithAnUnreachableSecondThreshold_isRefusedAlike() {
        same("Quorums", quorumParams(1, 2), createQuorums(1, 2), true);
        refused("Quorums", quorumParams(1, 2), createQuorums(1, 3), "create: quorumShape_1");
        refused("Quorums", quorumParams(1, 2), createQuorums(3, 1), "create: quorumShape_0");
    }

    @Test
    void quorums_paramsWithAnUnreachableSecondThreshold_areRefusedAlike() {
        refused("Quorums", quorumParams(1, 3), createQuorums(1, 2), "create: paramsQuorum_1");
        refused("Quorums", quorumParams(0, 2), createQuorums(1, 2), "create: paramsQuorum_0");
    }

    @Test
    void quorums_paramsThatCannotBeRead_failBeforeTheConjunction() {
        // Review r8: the I8 exception the PR body listed (malformed params at create) is gone. JuLC computes every check
        // of its create as a local; its init checks the params it is made under, reading every key (C19); so params it
        // cannot read fail the create, untraced (or at the init's #params: check), whatever was False before. Aiken's
        // create now forces every check at its position (C20) and its params check reads what JuLC's reads (C19).
        PlutusData shortKey = b(AikenEvaluationOrderTest.fill(27, 0x11));
        EvalResult j = same("Quorums", PlutusData.constr(0, PlutusData.list(shortKey, i(5)), i(1), i(2)), createQuorums(1, 2), false);
        assertEquals(List.of("#params:mint0.0"), j.traces());
        for (PlutusData p : List.of(
                PlutusData.constr(0, PlutusData.list(b(K2), b(K1), i(5)), i(1), i(2)),   // misordered, then unreadable
                PlutusData.constr(0, PlutusData.list(b(K1), i(5)), i(1), i(2)),
                PlutusData.constr(0, keys(K1, K2), b(K1), i(2)),                        // a threshold that is not an integer
                PlutusData.constr(0, keys(K1, K2), i(1), b(K1)),
                PlutusData.constr(0, keys(K2, K1), b(K1), i(2)),
                PlutusData.constr(0, keys(K1, K2), i(3), b(K1)))) {                     // behind an unreachable threshold
            assertEquals(List.of(), same("Quorums", p, createQuorums(1, 2), false).traces(), p.toString());
        }
        // Controls: readable params, False alone, are traced alike.
        refused("Quorums", PlutusData.constr(0, PlutusData.list(shortKey, b(K2)), i(1), i(2)), createQuorums(1, 2), null);
        refused("Quorums", PlutusData.constr(0, keys(K2, K1), i(1), i(2)), createQuorums(1, 2), "create: paramsQuorum_0");
    }

    @Test
    void quorums_aContinuingStateWithAnUnreachableSecondThreshold_isRefusedAlike() {
        PlutusData before = quorumState(1, 2, 0);
        for (long h : new long[]{1, 2, 3}) {
            PlutusData ctx = ScriptContextTestBuilder.spending(OWN, before).redeemer(PlutusData.constr(1, i(h)))
                    .input(new TxInInfo(OWN, stateOut(before, lovelace(IN), ID)))
                    .output(stateOut(quorumState(1, h, 0), lovelace(IN), ID))
                    .signer(new PubKeyHash(K1)).signer(new PubKeyHash(K2)).buildPlutusData();
            if (h < 3) same("Quorums", quorumParams(1, 2), ctx, true);
            else refused("Quorums", quorumParams(1, 2), ctx, "Raise: quorumShape_1");
        }
    }

    // ------------------------------------------------------------------ C6, C7: a params-reading view, an unemitted event

    @Test
    void views_aViewReadingTheParamsAndAnUnemittedEvent_buildAndRunAlike() {
        // Built at all: the binding's view takes [s__, params__] and its events are null, as the IR says (C6, C7).
        assertTrue(built.irs().get("Views").views().get(0).takesParams());
        PlutusData params = PlutusData.constr(0, i(2));
        for (long n : new long[]{0, 1, 2}) {
            PlutusData before = PlutusData.constr(0, i(n));
            PlutusData ctx = ScriptContextTestBuilder.spending(OWN, before).redeemer(PlutusData.constr(0))
                    .input(new TxInInfo(OWN, stateOut(before, lovelace(IN), ID)))
                    .output(stateOut(PlutusData.constr(0, i(n + 1)), lovelace(IN), ID)).buildPlutusData();
            if (n < 2) same("Views", params, ctx, true);
            else refused("Views", params, ctx, "at the cap");
        }
    }

    // ------------------------------------------------------------------ read states of the wrong kind (Fable #236 r2 M5)

    static final byte[] SRC_POLICY = AikenEvaluationOrderTest.fill(28, 0xFE);
    static final byte[] SRC_ID = AikenEvaluationOrderTest.fill(32, 0xF1);
    static final PlutusData RDR_PARAMS = PlutusData.constr(0, PlutusData.constr(0, b(SRC_POLICY), b(SRC_ID)));

    static PlutusData src(PlutusData tag, PlutusData n, PlutusData extra, PlutusData k, PlutusData bb) {
        return PlutusData.constr(0, tag, n, extra, PlutusData.constr(0, k, bb));
    }

    static PlutusData goodSrc() {
        return src(b(new byte[]{7}), i(5), i(0), i(9), b(new byte[]{8}));
    }

    /** look (redeemer 0) or peek (1) with {@code read} as Src's state; the continuing state is what look or peek returns. */
    static PlutusData read(int action, PlutusData read, PlutusData after) {
        PlutusData before = PlutusData.constr(0, i(0), b(new byte[]{0}), i(0));
        TxOut feed = new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(SRC_POLICY)), Optional.empty()),
                lovelace(IN).merge(token(SRC_POLICY, SRC_ID, 1)), new OutputDatum.OutputDatumInline(read), Optional.empty());
        return ScriptContextTestBuilder.spending(OWN, before).redeemer(PlutusData.constr(action))
                .input(new TxInInfo(OWN, stateOut(before, lovelace(IN), ID))).output(stateOut(after, lovelace(IN), ID))
                .referenceInput(new TxInInfo(new TxOutRef(new org.julclang.ledger.TxId(AikenEvaluationOrderTest.fill(32, 0xAB)), BigInteger.ONE), feed))
                .buildPlutusData();
    }

    static final PlutusData LOOKED = PlutusData.constr(0, i(5), b(new byte[]{7}), i(9));
    static final PlutusData PEEKED = PlutusData.constr(0, i(1), b(new byte[]{0}), i(0));

    @Test
    void aReadStateOfTheRightKinds_isAcceptedByBoth() {
        same("Rdr", RDR_PARAMS, read(0, goodSrc(), LOOKED), true);
        same("Rdr", RDR_PARAMS, read(1, goodSrc(), PEEKED), true);
    }

    @Test
    void aReadFieldOfTheWrongKind_isRefusedByBoth() {
        // The dsl's transition reads t.n, t.tag and t.inner.k by typed field access, which Aiken's optimiser may compile
        // without the leaf's kind check: parity rests on the validator's typed `expect rd__t: Src_State`.
        PlutusData bs = b(new byte[]{5}), in = i(7);
        for (PlutusData bad : List.of(
                src(b(new byte[]{7}), bs, i(0), i(9), b(new byte[]{8})),            // n (Int) holds bytes
                src(in, i(5), i(0), i(9), b(new byte[]{8})),                        // tag (Bytes) holds an Int
                src(b(new byte[]{7}), i(5), i(0), bs, b(new byte[]{8})))) {         // inner.k (Int, nested) holds bytes
            EvalResult j = ValidatorTest.evaluate(built.julc("Rdr"), RDR_PARAMS, read(0, bad, LOOKED));
            EvalResult a = ValidatorTest.evaluate(built.aiken("Rdr"), RDR_PARAMS, read(0, bad, LOOKED));
            assertFalse(j.isSuccess(), "JuLC accepts a read field of the wrong kind: " + bad + " " + j);
            assertFalse(a.isSuccess(), "Aiken accepts a read field of the wrong kind (the expect was optimised away?): " + bad + " " + a);
            assertEquals(j.traces(), a.traces(), bad + ": the same trace class");
        }
    }

    @Test
    void anUnreadFieldOfTheWrongKind_isRefusedByAikenAndAcceptedByJulc() {
        // The accepted strict-Aiken direction (coordinator decision on #238 r1 and r2, F6: the strict read-state decode; m2a
        // r3 moves the read to a full decode at entry): a field the transition never reads, top level or nested, of the
        // wrong kind. Aiken's typed expect refuses; JuLC decodes only what it reads and accepts. Exactly this direction,
        // never the reverse (I2: Aiken accepts => JuLC accepts).
        PlutusData bs = b(new byte[]{5}), in = i(7);
        var cases = new LinkedHashMap<String, List<Object>>();
        cases.put("look: extra (Int) holds bytes", List.of(0, src(b(new byte[]{7}), i(5), bs, i(9), b(new byte[]{8})), LOOKED));
        cases.put("look: inner.b (Bytes, nested) holds an Int", List.of(0, src(b(new byte[]{7}), i(5), i(0), i(9), in), LOOKED));
        cases.put("peek: n (Int) holds bytes", List.of(1, src(b(new byte[]{7}), bs, i(0), i(9), b(new byte[]{8})), PEEKED));
        cases.put("peek: tag (Bytes) holds an Int", List.of(1, src(in, i(5), i(0), i(9), b(new byte[]{8})), PEEKED));
        cases.put("peek: inner.k (Int, nested) holds bytes", List.of(1, src(b(new byte[]{7}), i(5), i(0), bs, b(new byte[]{8})), PEEKED));
        cases.put("peek: inner.b (Bytes, nested) holds an Int", List.of(1, src(b(new byte[]{7}), i(5), i(0), i(9), in), PEEKED));
        for (var e : cases.entrySet()) {
            PlutusData ctx = read((Integer) e.getValue().get(0), (PlutusData) e.getValue().get(1), (PlutusData) e.getValue().get(2));
            EvalResult j = ValidatorTest.evaluate(built.julc("Rdr"), RDR_PARAMS, ctx);
            EvalResult a = ValidatorTest.evaluate(built.aiken("Rdr"), RDR_PARAMS, ctx);
            assertFalse(a.isSuccess(), e.getKey() + ": Aiken accepts " + a);
            assertTrue(j.isSuccess(), e.getKey() + ": JuLC refuses " + j);
        }
    }

    // ------------------------------------------------------------------ C2: a malformed params credential at create

    static PlutusData createTreasury() {
        byte[] id = AikenEvaluationOrderTest.seededId();
        Value thread = token(POLICY, id, 1);
        PlutusData state = PlutusData.constr(0, keys(K1), i(1), PlutusData.constr(0));
        return ScriptContextTestBuilder.minting(new PolicyId(POLICY))
                .redeemer(PlutusData.constr(0, ref(SEED), keys(K1), i(1), ctx(OWNER, 0, 0)))
                .input(new TxInInfo(SEED, new TxOut(wallet(OWNER), lovelace(50_000_000), new OutputDatum.NoOutputDatum(), Optional.empty())))
                .mint(thread).signer(new PubKeyHash(OWNER)).validRange(window())
                .output(new TxOut(script(), lovelace(minAda("Treasury")).merge(thread), new OutputDatum.OutputDatumInline(state), Optional.empty()))
                .buildPlutusData();
    }

    @Test
    void treasury_createWithAMalformedGuardianCredential_isRefusedAlike() {
        // Codex's counterexamples (review C2 on #238): an unknown constructor and an extra field are refused at create by
        // the init's params check (#params:mint0.0), by both backends; a short hash too; a well-formed one is accepted.
        byte[] g = AikenEvaluationOrderTest.fill(28, 0x99);
        same("Treasury", PlutusData.constr(0, PlutusData.constr(1, b(g)), i(1_000_000)), createTreasury(), true);
        same("Treasury", PlutusData.constr(0, PlutusData.constr(0, b(g)), i(1_000_000)), createTreasury(), true);
        for (PlutusData bad : List.of(PlutusData.constr(2, b(g)), PlutusData.constr(0, b(g), i(7)), PlutusData.constr(0, b(new byte[27])),
                PlutusData.constr(1), PlutusData.integer(3))) {
            EvalResult j = same("Treasury", PlutusData.constr(0, bad, i(1_000_000)), createTreasury(), false);
            if (!bad.equals(PlutusData.integer(3))) assertTrue(j.traces().contains("#params:mint0.0"), bad + ": " + j.traces());
        }
    }

    // ------------------------------------------------------------------ r9: C24 (the quorum count), C25/C26 (crossed decodes)

    /**
     * ADR-0026 r8's crossed I8 exception (classes 1 and 2: params, read states, own states): both refuse, Aiken first at
     * its entry check or typed decode (untraced, or with a prefix of JuLC's traces), JuLC later with a key.
     */
    static void crossed(String contract, PlutusData params, PlutusData ctx, String julcKey) {
        EvalResult j = params == null ? ValidatorTest.evaluate(built.julc(contract), ctx) : ValidatorTest.evaluate(built.julc(contract), params, ctx);
        EvalResult a = params == null ? ValidatorTest.evaluate(built.aiken(contract), ctx) : ValidatorTest.evaluate(built.aiken(contract), params, ctx);
        assertFalse(j.isSuccess(), "JuLC: " + j);
        assertFalse(a.isSuccess(), "Aiken: " + a);
        assertTrue(j.traces().contains(julcKey), "JuLC traces " + j.traces());
        assertTrue(a.traces().size() < j.traces().size() && j.traces().subList(0, a.traces().size()).equals(a.traces()),
                "Aiken refuses first, untraced or with a prefix of JuLC's traces: Aiken " + a.traces() + ", JuLC " + j.traces());
    }

    static final PlutusData TREASURY_PARAMS = PlutusData.constr(0, PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(28, 0x99))), i(1_000_000));

    static PlutusData treasuryState(long quorum, boolean frozen) {
        return PlutusData.constr(0, keys(K1), i(quorum), PlutusData.constr(frozen ? 1 : 0));
    }

    /** rotate to the council [K1] with quorum 1, from a council [K1] with {@code quorum}, signed by K1 (then {@code extra}). */
    static PlutusData rotate(long quorum, PlutusData extra) {
        PlutusData before = treasuryState(quorum, true), after = treasuryState(1, true);
        PlutusData call = PlutusData.constr(2, keys(K1), i(1), PlutusData.list(PlutusData.constr(1, i(1), i(1))));
        PlutusData ctx = ScriptContextTestBuilder.spending(OWN, before).redeemer(call)
                .input(new TxInInfo(OWN, stateOut(before, lovelace(IN), ID))).output(stateOut(after, lovelace(IN), ID))
                .signer(new PubKeyHash(K1)).buildPlutusData();
        return extra == null ? ctx : AikenLedgerValueParityTest.inserted(ctx, 8, -1, extra);
    }

    @Test
    void c24_theQuorumCountsEverySignatory_evenUnderAThresholdBelowOne() {
        // Codex C24: JuLC's quorumOf computes the whole membership count before it tests `threshold >= 1`, so a
        // signatory it cannot read fails the call, untraced, even under a threshold of 0. Aiken's count sat in the second
        // operand of `threshold >= 1 && count >= threshold` and traced `Rotate: quorum`.
        same("Treasury", TREASURY_PARAMS, rotate(1, null), true);
        assertEquals(List.of(), same("Treasury", TREASURY_PARAMS, rotate(1, i(7)), false).traces());
        refused("Treasury", TREASURY_PARAMS, rotate(0, null), "Rotate: quorum");
        assertEquals(List.of(), same("Treasury", TREASURY_PARAMS, rotate(0, i(7)), false).traces());
    }

    /** pay(K2, 1) by K1 on a frozen treasury (its require fails first in JuLC's transition). */
    static PlutusData payFrozen() {
        PlutusData before = treasuryState(1, true);
        long minAda = minAda("Treasury");
        PlutusData call = PlutusData.constr(1, b(K2), i(1), ctx(K1, 0, IN - minAda), PlutusData.list(PlutusData.constr(0, b(K2), i(1))));
        return ScriptContextTestBuilder.spending(OWN, before).redeemer(call)
                .input(new TxInInfo(OWN, stateOut(before, lovelace(IN), ID))).output(stateOut(before, lovelace(IN - 1), ID))
                .output(new TxOut(wallet(K2), lovelace(1), new OutputDatum.NoOutputDatum(), Optional.empty()))
                .signer(new PubKeyHash(K1)).validRange(window()).buildPlutusData();
    }

    @Test
    void c25_aPrimitiveParamOfAnotherKind_isRefusedFirstByTheEntryDecode() {
        // Codex C25, kept as ADR-0026 r8's crossed class-1 exception: the entry decode reads every params field a method
        // references (maxPayout, an Int, holds bytes) and fails untraced; JuLC never reads it before its frozen require.
        crossed("Treasury", PlutusData.constr(0, PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(28, 0x99))), b(K1)), payFrozen(), "the treasury is frozen");
        // The well-typed control: both trace the require.
        refused("Treasury", TREASURY_PARAMS, payFrozen(), "the treasury is frozen");
    }

    @Test
    void c26_aReadStateOfAnotherKind_isRefusedFirstByItsTypedDecode() {
        // Codex C26, kept as ADR-0026 r8's crossed class-2 exception (read states): an unread field of another kind (the
        // tag, Bytes, holds an Int) and a wrong continuation. Aiken's typed `expect rd__t: Src_State` fails untraced;
        // JuLC never reads the tag and traces `Peek: continues`.
        crossed("Rdr", RDR_PARAMS, read(1, src(i(7), i(5), i(0), i(9), b(new byte[]{8})), LOOKED), "Peek: continues");
        // The well-typed control: both trace the continuation.
        refused("Rdr", RDR_PARAMS, read(1, goodSrc(), LOOKED), "Peek: continues");
    }

    // ------------------------------------------------------------------ C9: a generated canonical map update

    static PlutusData map(Object... kv) {
        var ps = new ArrayList<PlutusData.Pair>();
        for (int k = 0; k < kv.length; k += 2) ps.add(new PlutusData.Pair(b((byte[]) kv[k]), i((Long) kv[k + 1])));
        return PlutusData.map(ps.toArray(PlutusData.Pair[]::new));
    }

    static PlutusData effects(PlutusData m) {
        return PlutusData.constr(0, b(OWNER), m, b(LABEL));
    }

    static PlutusData put(PlutusData before, byte[] k, long v, PlutusData after) {
        return ScriptContextTestBuilder.spending(OWN, effects(before)).redeemer(PlutusData.constr(0, b(k), i(v)))
                .input(new TxInInfo(OWN, stateOut(effects(before), lovelace(IN), ID)))
                .output(stateOut(effects(after), lovelace(IN), ID)).buildPlutusData();
    }

    static final byte[] A = {0x01}, B = {0x02}, AB = {0x02, 0x03}, C = {0x03};

    /** put on a state UTxO holding {@code held} lovelace, continued with the same. */
    static PlutusData putHolding(long held) {
        PlutusData before = effects(map()), after = effects(map(A, 1L));
        return ScriptContextTestBuilder.spending(OWN, before).redeemer(PlutusData.constr(0, b(A), i(1)))
                .input(new TxInInfo(OWN, stateOut(before, lovelace(held), ID)))
                .output(stateOut(after, lovelace(held), ID)).buildPlutusData();
    }

    @Test
    void put_onAStateBelowTheMinAdaFloor_isRefused() {
        // V5 (#238 r2): the continuing output keeps at least min-ADA (continues_value), even when its value is otherwise
        // exactly what the settlement expects.
        same("Effects", null, putHolding(minAda("Effects")), true);
        refused("Effects", null, putHolding(minAda("Effects") - 1), "settle: valueOk");
    }

    @Test
    void put_replacesInPlace_andRefusesAnotherOrder() {
        same("Effects", null, put(map(A, 1L, AB, 2L), A, 9, map(A, 9L, AB, 2L)), true);
        refused("Effects", null, put(map(A, 1L, AB, 2L), A, 9, map(AB, 2L, A, 9L)), null);
        refused("Effects", null, put(map(A, 1L, AB, 2L), A, 9, map(A, 9L, A, 1L, AB, 2L)), null);
    }

    @Test
    void put_ofAKeyOfAnotherLength_goesWhereJulcPutsIt() {
        // Two candidate places for #02 beside #0203: both backends accept the same one (canonical order) and refuse the other.
        EvalResult first = agree("Effects", null, put(map(A, 1L, AB, 2L), B, 5, map(A, 1L, B, 5L, AB, 2L)));
        EvalResult last = agree("Effects", null, put(map(A, 1L, AB, 2L), B, 5, map(A, 1L, AB, 2L, B, 5L)));
        assertTrue(first.isSuccess() != last.isSuccess(), first + " / " + last);
        agree("Effects", null, put(map(), C, 1, map(C, 1L)));
    }

    @Test
    void put_onDuplicateOrUnsortedInput_getsTheSameVerdict() {
        for (PlutusData before : List.of(map(A, 1L, A, 2L), map(AB, 2L, A, 1L), map(C, 3L, B, 2L, A, 1L))) {
            for (PlutusData after : List.of(map(A, 9L), map(A, 9L, AB, 2L), map(AB, 2L, A, 9L), map(A, 9L, A, 2L), map(A, 9L, B, 2L, C, 3L),
                    map(C, 3L, B, 2L, A, 9L))) {
                agree("Effects", null, put(before, A, 9, after));
            }
        }
    }

    // ------------------------------------------------------------------ C9: two sends and their claims

    static final byte[] PA = AikenEvaluationOrderTest.fill(28, 0xA1), PB = AikenEvaluationOrderTest.fill(28, 0xB2);

    static PlutusData registry(long... outputs) {
        var cs = new ArrayList<PlutusData>();
        for (long o : outputs) cs.add(PlutusData.constr(0, i(o), ref(OWN)));
        return PlutusData.constr(0, PlutusData.list(cs.toArray(PlutusData[]::new)), PlutusData.list());
    }

    /** pay2(PA 3 ADA, PB 4 ADA); the second send's output holds {@code short} less (the continuing output stays exact). */
    static PlutusData pay2(PlutusData registry, long paidShort) {
        PlutusData s = effects(map());
        var sb = ScriptContextTestBuilder.spending(OWN, s).redeemer(PlutusData.constr(1, b(PA), b(PB), i(3_000_000), i(4_000_000)))
                .input(new TxInInfo(OWN, stateOut(s, lovelace(IN), ID)))
                .output(stateOut(s, lovelace(IN - 7_000_000), ID))
                .output(new TxOut(wallet(PA), lovelace(3_000_000), new OutputDatum.NoOutputDatum(), Optional.empty()))
                .output(new TxOut(wallet(PB), lovelace(4_000_000 - paidShort), new OutputDatum.NoOutputDatum(), Optional.empty()));
        if (registry != null) sb.redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))), registry);
        return sb.buildPlutusData();
    }

    @Test
    void pay2_withBothSendsClaimedInOrder_isAccepted() {
        same("Effects", null, pay2(registry(1, 2), 0), true);
    }

    @Test
    void pay2_withAMissingSurplusOrReorderedClaim_isRefusedAlike() {
        refused("Effects", null, pay2(registry(1), 0), "settle: sent");
        refused("Effects", null, pay2(registry(1, 2, 2), 0), "settle: sent");
        refused("Effects", null, pay2(registry(2, 1), 0), "settle: sent");
        refused("Effects", null, pay2(registry(1, 0), 0), "settle: sent");
        refused("Effects", null, pay2(registry(), 0), "settle: sent");
        refused("Effects", null, pay2(null, 0), null);
        // F8 (#238 r2): only the send's output varies, so the refusal is the delivery check's.
        refused("Effects", null, pay2(registry(1, 2), 1), "settle: sent");
    }

    // ------------------------------------------------------------------ V3: a send to a spent script's credential

    static final Address ELSEWHERE = new Address(new Credential.ScriptCredential(new ScriptHash(AikenEvaluationOrderTest.fill(28, 0x31))),
            Optional.empty());

    /** payTo(to, 3 ADA); {@code spentElsewhere}: an input at ELSEWHERE's script is spent too. */
    static PlutusData payTo(Address to, boolean spentElsewhere) {
        PlutusData s = effects(map());
        var sb = ScriptContextTestBuilder.spending(OWN, s).redeemer(PlutusData.constr(2, to.toPlutusData(), i(3_000_000)))
                .input(new TxInInfo(OWN, stateOut(s, lovelace(IN), ID)));
        if (spentElsewhere) {
            sb.input(new TxInInfo(SEED, new TxOut(ELSEWHERE, lovelace(5_000_000), new OutputDatum.OutputDatumInline(i(0)), Optional.empty())));
        }
        return sb.output(stateOut(s, lovelace(IN - 3_000_000), ID))
                .output(new TxOut(to, lovelace(3_000_000), new OutputDatum.NoOutputDatum(), Optional.empty()))
                .redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))), registry(1))
                .buildPlutusData();
    }

    @Test
    void payTo_aSpentScriptsCredential_isRefused() {
        // C (I30): never a send at a spent script's credential. A wallet or an unspent script is fine; the same script with
        // an input spent in the transaction is refused (settle: sent); the own script is refused by the method (#send:).
        same("Effects", null, payTo(wallet(PA), true), true);
        same("Effects", null, payTo(ELSEWHERE, false), true);
        refused("Effects", null, payTo(ELSEWHERE, true), "settle: sent");
        refused("Effects", null, payTo(new Address(ELSEWHERE.credential(),
                Optional.of(new org.julclang.ledger.StakingCredential.StakingHash(new Credential.PubKeyCredential(new PubKeyHash(PA))))), true),
                "settle: sent");
        refused("Effects", null, payTo(script(), false), null);
    }

    /** payTag(wallet(PA), 3 ADA, r): a send whose datum is the record {@code r}. */
    static PlutusData payTag(PlutusData r) {
        PlutusData s = effects(map());
        return ScriptContextTestBuilder.spending(OWN, s).redeemer(PlutusData.constr(3, wallet(PA).toPlutusData(), i(3_000_000), r))
                .input(new TxInInfo(OWN, stateOut(s, lovelace(IN), ID)))
                .output(stateOut(s, lovelace(IN - 3_000_000), ID))
                .output(new TxOut(wallet(PA), lovelace(3_000_000), new OutputDatum.OutputDatumInline(r), Optional.empty()))
                .redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))), registry(1))
                .buildPlutusData();
    }

    @Test
    void payTag_aDatumThatIsAJoustTag_isRefused() {
        // R (I30): a send never carries a JOUST tag, the own input's reference (a payout's tag), even when the method asks
        // for exactly that datum. Another reference is any datum.
        same("Effects", null, payTag(PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(32, 0x77)), i(0))), true);
        refused("Effects", null, payTag(ref(OWN)), "settle: sent");
    }

    /** payWrapped(wallet(PA), 3 ADA, w): a send whose datum is {@code Wrapped { ref }}, the output carrying exactly that datum. */
    static PlutusData payWrapped(PlutusData w) {
        PlutusData s = effects(map());
        return ScriptContextTestBuilder.spending(OWN, s).redeemer(PlutusData.constr(4, wallet(PA).toPlutusData(), i(3_000_000), w))
                .input(new TxInInfo(OWN, stateOut(s, lovelace(IN), ID)))
                .output(stateOut(s, lovelace(IN - 3_000_000), ID))
                .output(new TxOut(wallet(PA), lovelace(3_000_000), new OutputDatum.OutputDatumInline(w), Optional.empty()))
                .redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))), registry(1))
                .buildPlutusData();
    }

    @Test
    void payWrapped_aDatumThatIsAWrappedJoustTag_isRefused() {
        // R, F7 (#238 r2): the refund tag's shape, constr 0 [own input reference], asked for by the method and carried by the
        // output (the datum shape matches), is refused as a JOUST tag; the same wrapper around another reference is accepted.
        same("Effects", null, payWrapped(PlutusData.constr(0, PlutusData.constr(0, b(AikenEvaluationOrderTest.fill(32, 0x77)), i(0)))), true);
        refused("Effects", null, payWrapped(PlutusData.constr(0, ref(OWN))), "settle: sent");
    }

    // ------------------------------------------------------------------ V3: two deposits into one instance

    static final byte[] POT = AikenEvaluationOrderTest.fill(28, 0x50), POT_ID = AikenEvaluationOrderTest.fill(32, 0x2D);
    static final TxOutRef POT_IN = new TxOutRef(new org.julclang.ledger.TxId(AikenEvaluationOrderTest.fill(32, 0x3D)), BigInteger.ONE);

    static TxOut potAt(PlutusData datum, long l) {
        return new TxOut(new Address(new Credential.ScriptCredential(new ScriptHash(POT)), Optional.empty()),
                lovelace(l).merge(token(POT, POT_ID, 1)), new OutputDatum.OutputDatumInline(datum), Optional.empty());
    }

    static PlutusData lovelaceData(long q) {
        return PlutusData.map(new PlutusData.Pair(b(new byte[0]), PlutusData.map(new PlutusData.Pair(b(new byte[0]), i(q)))));
    }

    @Test
    void give_depositingTwiceIntoOnePot_isRefused() {
        long x = 1_000_000;
        PlutusData s = PlutusData.constr(0, b(OWNER), i(0));
        PlutusData pot = PlutusData.constr(0, b(OWNER), i(0), i(0));
        PlutusData claim = PlutusData.constr(0, i(1), ref(OWN), lovelaceData(x), b(OWNER));
        PlutusData ctx = ScriptContextTestBuilder.spending(OWN, s).redeemer(PlutusData.constr(0, i(x), ctx(OWNER, 2 * x, IN - minAda("Twice"))))
                .input(new TxInInfo(OWN, stateOut(s, lovelace(IN), ID)))
                .input(new TxInInfo(POT_IN, potAt(pot, IN)))
                .output(stateOut(PlutusData.constr(0, b(OWNER), i(1)), lovelace(IN), ID))
                .output(potAt(PlutusData.constr(0, b(OWNER), i(2 * x), i(2)), IN + 2 * x))
                .signer(new PubKeyHash(OWNER)).validRange(window())
                .redeemerEntry(new ScriptPurpose.Rewarding(new Credential.ScriptCredential(new ScriptHash(outputVerifier))),
                        PlutusData.constr(0, PlutusData.list(), PlutusData.list(claim, claim)))
                .buildPlutusData();
        refused("Twice", PlutusData.constr(0, PlutusData.constr(0, b(POT), b(POT_ID))), ctx, "settle: deposited");
    }

    // ------------------------------------------------------------------ C9: a user burn beside the lifecycle burn

    static PlutusData byAction() {
        return PlutusData.constr(2, ref(OWN));
    }

    static ScriptContextTestBuilder close(long n, Value mint, PlutusData mintRedeemer, ScriptContextTestBuilder sb) {
        PlutusData s = effects(map());
        PlutusData tag = ref(OWN);
        // In ledger order (names bytewise: the 32-byte id 0x1d… before the label 0x6c), as a real context has it.
        // (Value.merge puts the argument's names first; toPlutusData sorts only the policies.)
        Value held = lovelace(IN).merge(token(POLICY, LABEL, 3).merge(token(POLICY, ID, 1)));
        sb.input(new TxInInfo(OWN, new TxOut(script(), held, new OutputDatum.OutputDatumInline(s), Optional.empty())))
                .output(new TxOut(wallet(OWNER), lovelace(IN), new OutputDatum.OutputDatumInline(tag), Optional.empty()))
                .mint(mint).signer(new PubKeyHash(OWNER)).validRange(window())
                .redeemerEntry(new ScriptPurpose.Spending(OWN), PlutusData.constr(5, i(n), ctx(OWNER, 0, IN)));
        if (mintRedeemer != null) sb.redeemerEntry(new ScriptPurpose.Minting(new PolicyId(POLICY)), mintRedeemer);
        return sb;
    }

    static PlutusData closeSpend(long n, Value mint, PlutusData mintRedeemer) {
        PlutusData s = effects(map());
        return close(n, mint, mintRedeemer, ScriptContextTestBuilder.spending(OWN, s).redeemer(PlutusData.constr(5, i(n), ctx(OWNER, 0, IN))))
                .buildPlutusData();
    }

    static PlutusData closeMint(long n, Value mint, PlutusData mintRedeemer) {
        return close(n, mint, null, ScriptContextTestBuilder.minting(new PolicyId(POLICY)).redeemer(mintRedeemer)).buildPlutusData();
    }

    @Test
    void close_burningTheUserTokensBesideTheInstance_isAcceptedByBothPurposes() {
        Value both = token(POLICY, LABEL, -3).merge(token(POLICY, ID, -1));   // ledger order: the id, then the label
        same("Effects", null, closeSpend(3, both, byAction()), true);
        same("Effects", null, closeMint(3, both, byAction()), true);
    }

    @Test
    void close_withAWrongUserBurnOrRedeemer_isRefusedAlike() {
        Value both = token(POLICY, LABEL, -3).merge(token(POLICY, ID, -1));   // ledger order: the id, then the label
        // F8 (#238 r2): the declared burn stays 3 while the actual mint varies, so the refusal is the mint check's.
        refused("Effects", null, closeSpend(3, token(POLICY, ID, -1), byAction()), "settle: minted");           // the user burn missing
        refused("Effects", null, closeSpend(3, token(POLICY, LABEL, -2).merge(token(POLICY, ID, -1)), byAction()), "settle: minted");
        refused("Effects", null, closeSpend(3, both, PlutusData.constr(1)), "settle: minted");                  // BurnInstance
        // Declaring 2 while holding 3 leaves one label in the settlement: the value check's.
        refused("Effects", null, closeSpend(2, both, byAction()), "settle: valueOk");
        same("Effects", null, closeMint(3, both, PlutusData.constr(1)), false);                                 // a user burn is not reserved
        assertFalse(agree("Effects", null, closeMint(3, both, PlutusData.constr(2, ref(SEED)))).isSuccess());   // another input
    }
}
