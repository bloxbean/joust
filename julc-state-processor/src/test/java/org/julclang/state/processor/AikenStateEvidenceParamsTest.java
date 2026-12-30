package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PolicyId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.Value;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review r7 on #238 (Codex C19), composed: a create whose init never reads its params still checks them (#params:), as
 * JuLC's checks read the data. The two composed validators, JuLC's and Aiken's (built traced, as the differential builds
 * them), on one create transaction under raw params: the same verdict and the same traces. The emitter's unit
 * differential (JscV2AikenEnumCheckTest, on m2a) compares the init alone, at every trace level; this one compares traces,
 * which {@code aiken export} cannot (it keeps no {@code fail @"key"} of an {@code expect or}).
 * <p>
 * JuLC's switch over an enum dispatches on the tag (another fails) and binds every field of the taken variant: an Int
 * decoded, bytes decoded, a Bool read as a constructor, a list and a map as theirs, a record, enum, optional or ledger type
 * kept as data; a missing field fails, a trailing one is never read. Before, the Aiken check was a typed {@code when} over
 * the checked fields only, so {@code Plain(bytes)}, {@code Plain()} and a tag 7 passed.
 */
class AikenStateEvidenceParamsTest {

    static final String D = """
            jsc 1
            package t.pck

            enum Kind { Named { key: Key }, Plain { factor: Int } }

            contract Kinds {
              params { kind: Kind }
              state { n: Int }
              init() { return { n: 0 } }
              action bump() open { return { ...state, n: n + 1 } }
            }
            """;

    static final String X = """
            jsc 1
            package t.pck

            type Pt = { a: Int, k: Key }
            enum Inner { IA { n: Int }, IB { k: Key } }
            enum Shape {
              Named { key: Key },
              Plain { factor: Int },
              Many { i: Int, b: Bytes, f: Bool, xs: List<Int>, m: Map<Bytes, Int>, o: Option<Int>, p: Pt, e: Inner, k: Key },
              Empty,
              Odd { e2: Inner, ok: Option<Key>, a: Address, c: Credential, ks: List<Key>, mk: Map<Key, Inner>, h: Hash }
            }

            contract Shapes {
              params { shape: Shape, inner: Option<Inner>, list: List<Inner>, pt: Pt }
              state { n: Int }
              init() { return { n: 0 } }
              action bump() open { return { ...state, n: n + 1 } }
            }
            """;

    static AikenDslDifferential.Built built;
    static int cases, failing, byKey;

    @BeforeAll
    static void build() throws Exception {
        var sources = new LinkedHashMap<String, String>();
        sources.put("t/pck/Kinds.jsc", D);
        sources.put("t/pck/Shapes.jsc", X);
        built = AikenDslDifferential.build(sources, List.of("t.pck.Kinds", "t.pck.Shapes"));
    }

    @AfterAll
    static void report() {
        System.out.println("[aiken] composed params checks: " + cases + " creates agree, verdicts and traces (" + failing
                + " refused on both, " + byKey + " of them by the #params: key)");
    }

    /** Creates the instance (init() takes nothing: the redeemer is the seed alone). */
    static PlutusData create(String contract) {
        byte[] id = AikenEvaluationOrderTest.seededId();
        Value thread = AikenDslReviewEvaluationTest.token(AikenDslReviewEvaluationTest.POLICY, id, 1);
        long minAda = built.irs().get(contract).minAda();
        return ScriptContextTestBuilder.minting(new PolicyId(AikenDslReviewEvaluationTest.POLICY))
                .redeemer(PlutusData.constr(0, AikenDslReviewEvaluationTest.ref(AikenDslReviewEvaluationTest.SEED)))
                .input(new TxInInfo(AikenDslReviewEvaluationTest.SEED, new TxOut(AikenDslReviewEvaluationTest.wallet(AikenDslReviewEvaluationTest.OWNER),
                        AikenDslReviewEvaluationTest.lovelace(50_000_000), new OutputDatum.NoOutputDatum(), Optional.empty())))
                .mint(thread)
                .output(new TxOut(AikenDslReviewEvaluationTest.script(), AikenDslReviewEvaluationTest.lovelace(minAda).merge(thread),
                        new OutputDatum.OutputDatumInline(PlutusData.constr(0, i(0))), Optional.empty()))
                .buildPlutusData();
    }

    static EvalResult same(String contract, PlutusData params) {
        var j = org.julclang.testkit.ValidatorTest.evaluate(built.julc(contract), params, create(contract));
        var a = org.julclang.testkit.ValidatorTest.evaluate(built.aiken(contract), params, create(contract));
        String at = contract + " " + params + ": JuLC " + j + " / Aiken " + a;
        assertEquals(j.isSuccess(), a.isSuccess(), at);
        assertEquals(j.traces(), a.traces(), "the Aiken validator traces as the JuLC one does: " + at);
        cases++;
        if (!j.isSuccess()) failing++;
        if (!j.isSuccess() && j.traces().stream().anyMatch(t -> t.startsWith("#params"))) byKey++;
        return j;
    }

    // ---- data

    static PlutusData c(int tag, PlutusData... fs) {
        return PlutusData.constr(tag, fs);
    }

    static PlutusData i(long v) {
        return PlutusData.integer(v);
    }

    static PlutusData b(int n) {
        return PlutusData.bytes(new byte[n]);
    }

    static PlutusData bn(int n, int fill) {
        var x = new byte[n];
        java.util.Arrays.fill(x, (byte) fill);
        return PlutusData.bytes(x);
    }

    static PlutusData list(PlutusData... xs) {
        return PlutusData.list(xs);
    }

    static PlutusData map(PlutusData... kv) {
        var ps = new PlutusData.Pair[kv.length / 2];
        for (int k = 0; k < ps.length; k++) ps[k] = new PlutusData.Pair(kv[2 * k], kv[2 * k + 1]);
        return PlutusData.map(ps);
    }

    static final PlutusData NONE = c(1), TRUE = c(1);
    static final PlutusData KEY = bn(28, 0x11), KEY2 = bn(28, 0x22);
    static final PlutusData ADDRESS = c(0, c(0, KEY), NONE), CREDENTIAL = c(1, KEY2);

    static List<PlutusData> shapes() {
        PlutusData pt = c(0, i(1), KEY), ia = c(0, i(5)), ib = c(1, KEY);
        return List.of(
                c(0, KEY),
                c(1, i(3)),
                c(2, i(1), b(3), TRUE, list(i(1), i(2)), map(bn(1, 1), i(1), bn(1, 2), i(2)), c(0, i(4)), pt, ib, KEY),
                c(3),
                c(4, ia, c(0, KEY), ADDRESS, CREDENTIAL, list(KEY, KEY2), map(KEY, ib, KEY2, ia), KEY2));
    }

    static PlutusData shapeParams(PlutusData shape) {
        return c(0, shape, c(0, c(1, KEY)), list(c(0, i(5)), c(1, KEY)), c(0, i(1), KEY));
    }

    /** Every mutation of {@code v} at one position: another kind of data, another tag, a field less or more. */
    static List<PlutusData> mutations(PlutusData v) {
        var out = new ArrayList<PlutusData>();
        for (PlutusData other : List.of(i(9), b(1), KEY, c(0), c(1), c(7), c(1, i(1)), list(), map())) {
            if (!other.equals(v)) out.add(other);
        }
        if (v instanceof PlutusData.ConstrData cd) {
            var fs = cd.fields();
            for (int tag : List.of((int) cd.tag() + 1, (int) cd.tag() - 1, 7)) {
                if (tag >= 0 && tag != cd.tag()) out.add(PlutusData.constr(tag, fs.toArray(PlutusData[]::new)));
            }
            if (!fs.isEmpty()) out.add(PlutusData.constr((int) cd.tag(), fs.subList(0, fs.size() - 1).toArray(PlutusData[]::new)));
            var more = new ArrayList<>(fs);
            more.add(i(0));
            out.add(PlutusData.constr((int) cd.tag(), more.toArray(PlutusData[]::new)));
            for (int k = 0; k < fs.size(); k++) {
                for (PlutusData m : mutations(fs.get(k))) {
                    var copy = new ArrayList<>(fs);
                    copy.set(k, m);
                    out.add(PlutusData.constr((int) cd.tag(), copy.toArray(PlutusData[]::new)));
                }
            }
        } else if (v instanceof PlutusData.ListData ld) {
            var xs = ld.items();
            if (!xs.isEmpty()) out.add(new PlutusData.ListData(xs.subList(1, xs.size())));
            for (int k = 0; k < xs.size(); k++) {
                for (PlutusData m : mutations(xs.get(k))) {
                    var copy = new ArrayList<>(xs);
                    copy.set(k, m);
                    out.add(new PlutusData.ListData(copy));
                }
            }
        } else if (v instanceof PlutusData.MapData md) {
            var ps = md.entries();
            for (int k = 0; k < ps.size(); k++) {
                for (PlutusData m : mutations(ps.get(k).key())) {
                    var copy = new ArrayList<>(ps);
                    copy.set(k, new PlutusData.Pair(m, ps.get(k).value()));
                    out.add(PlutusData.map(copy.toArray(PlutusData.Pair[]::new)));
                }
                for (PlutusData m : mutations(ps.get(k).value())) {
                    var copy = new ArrayList<>(ps);
                    copy.set(k, new PlutusData.Pair(ps.get(k).key(), m));
                    out.add(PlutusData.map(copy.toArray(PlutusData.Pair[]::new)));
                }
            }
        }
        return out;
    }

    // ---- tests

    @Test
    void codexRows_aCreateWhoseInitNeverReadsItsParams() {
        assertTrue(same("Kinds", c(0, c(1, i(1)))).isSuccess(), "Plain(1)");
        assertFalse(same("Kinds", c(0, c(1, KEY))).isSuccess(), "Plain(bytes)");
        assertFalse(same("Kinds", c(0, c(1))).isSuccess(), "Plain()");
        assertFalse(same("Kinds", c(0, c(7, i(1)))).isSuccess(), "tag 7");
        assertTrue(same("Kinds", c(0, c(1, i(1), KEY))).isSuccess(), "Plain(1, trailing)");
        assertTrue(same("Kinds", c(0, c(0, KEY))).isSuccess(), "Named(key)");
        EvalResult shortKey = same("Kinds", c(0, c(0, b(5))));
        assertFalse(shortKey.isSuccess(), "Named(5 bytes)");
        assertTrue(shortKey.traces().stream().anyMatch(t -> t.startsWith("#params")), "refused by the check, with its key: " + shortKey.traces());
        assertFalse(same("Kinds", c(0, c(0, i(5)))).isSuccess(), "Named(I 5)");
        assertTrue(same("Kinds", c(5, c(1, i(1)))).isSuccess(), "Config tag 5 (unread)");
        assertTrue(same("Kinds", c(0, c(1, i(1)), KEY)).isSuccess(), "Config trailing (unread)");
        assertFalse(same("Kinds", c(0)).isSuccess(), "Config []");
    }

    @Test
    void everyMutationOfEveryVariant_agrees() {
        PlutusData honest = c(0, c(1, i(1)));
        same("Kinds", honest);
        for (PlutusData m : mutations(honest)) same("Kinds", m);
        for (PlutusData shape : shapes()) {
            PlutusData p = shapeParams(shape);
            assertTrue(same("Shapes", p).isSuccess(), "honest " + p);
            for (PlutusData m : mutations(shape)) same("Shapes", shapeParams(m));
        }
    }

    @Test
    void randomParams_agree() {
        var pool = new ArrayList<PlutusData>();
        for (PlutusData shape : shapes()) pool.addAll(mutations(shapeParams(shape)));
        var rnd = new Random(23);
        for (int k = 0; k < 150; k++) same("Shapes", pool.get(rnd.nextInt(pool.size())));
    }
}
