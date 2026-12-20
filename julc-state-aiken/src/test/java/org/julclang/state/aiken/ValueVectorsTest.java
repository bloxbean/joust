package org.julclang.state.aiken;

import org.julclang.core.Constant;
import org.julclang.core.DefaultFun;
import org.julclang.core.NativeValueSemantics;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.vm.EvalResult;
import org.julclang.vm.LedgerEvaluationTarget;
import org.julclang.vm.PlutusLanguage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The support library's {@code joust/value} against the protocol-version-11 native Value builtins (CIP-153) that JuLC's
 * on-chain {@code ValueAdapter} calls (ADR-0026 D4, D10; M2). Aiken v1.1.23 has none of those builtins, so
 * {@code joust/value} implements them over data; here every function is exported ({@code aiken export}) and run on
 * JuLC's VM, and its outcome (the same data, or a failure on both sides) is compared with:
 * <ul>
 *   <li>for the functions whose JuLC twin calls the builtins: the same composition of builtins
 *       ({@code ValueData(UnionValue(UnValueData(a), UnValueData(b)))}, …) evaluated by JuLC's VM under the PV11 target,
 *       which implements julc-core's pinned {@code NativeValueSemantics};</li>
 *   <li>for the functions whose JuLC twin walks the data itself ({@code sendable}, {@code acceptable},
 *       {@code depositable}, {@code fromWire}, {@code toWire}, {@code fromData}): a transcription of the on-chain body
 *       (julc-state-api/src/onchain/java/…/ValueAdapter.java), its builtins taken from {@code NativeValueSemantics}.</li>
 * </ul>
 * Inputs are canonical values and non-canonical ones (keys out of order or repeated, a zero quantity, an empty token
 * map, a key over 32 bytes, a quantity out of the 128-bit range), so that each function succeeds or fails on exactly the
 * inputs its JuLC twin does. Every value given has a value's shape (a map of byte strings to maps of byte strings to
 * integers): the transitions receive values decoded by their validator, which refuses any other shape.
 */
class ValueVectorsTest {

    @TempDir
    static Path tmp;
    static Path dir;
    static final Map<String, Program> PROGRAMS = new HashMap<>();
    static int cases, failures;

    @BeforeAll
    static void project() {
        TestAiken.compiler();
        dir = AikenProject.builder("joust/probes").files(TestAiken.fixture("probes", "lib/probe/values.ak")).build()
                .writeTo(tmp.resolve("probes"));
    }

    @AfterAll
    static void report() {
        System.out.println("[aiken] value vectors: " + cases + " cases agree with JuLC's native Value builtins (" + failures
                + " fail on both sides)");
    }

    static Program fn(String name) {
        return PROGRAMS.computeIfAbsent(name, k -> TestAiken.exported(TestAiken.compiler().export(dir, "probe/values", name, TraceLevel.SILENT)));
    }

    // ---- data ------------------------------------------------------------------------------------------------------

    static final HexFormat HEX = HexFormat.of();
    static final BigInteger MAX = BigInteger.ONE.shiftLeft(127).subtract(BigInteger.ONE), MIN = BigInteger.ONE.shiftLeft(127).negate();

    static byte[] filled(int n, int v) {
        byte[] b = new byte[n];
        Arrays.fill(b, (byte) v);
        return b;
    }

    static byte[] reserved(int first) {
        byte[] b = filled(29, 0x11);
        b[0] = (byte) first;
        return b;
    }

    static final List<byte[]> POLICIES = List.of(new byte[0], filled(28, 0x01), filled(28, 0xA0), filled(28, 0xff), filled(32, 0x07),
            HEX.parseHex("01"));
    static final List<byte[]> NAMES = List.of(new byte[0], HEX.parseHex("00"), HEX.parseHex("01"), HEX.parseHex("00ff"), HEX.parseHex("ff"),
            HEX.parseHex("0100"), reserved(0x4F), reserved(0x49), filled(32, 0x33), filled(31, 0x44));
    static final List<BigInteger> QTYS = List.of(BigInteger.ONE, BigInteger.TWO, BigInteger.valueOf(-1), BigInteger.valueOf(5_000_000),
            BigInteger.valueOf(-7), MAX, MIN, BigInteger.ONE.shiftLeft(100), BigInteger.ONE.shiftLeft(126).negate());

    record Entry(byte[] p, byte[] n, BigInteger q) {}

    static PlutusData valueData(List<Entry> es) {
        // Group in the given order of first appearance (a policy repeated later starts a new outer entry: non-canonical).
        var outer = new ArrayList<PlutusData.Pair>();
        byte[] cur = null;
        var inner = new ArrayList<PlutusData.Pair>();
        for (Entry e : es) {
            if (cur == null || !Arrays.equals(cur, e.p)) {
                if (cur != null) outer.add(new PlutusData.Pair(PlutusData.bytes(cur), new PlutusData.MapData(inner)));
                cur = e.p;
                inner = new ArrayList<>();
            }
            inner.add(new PlutusData.Pair(PlutusData.bytes(e.n), PlutusData.integer(e.q)));
        }
        if (cur != null) outer.add(new PlutusData.Pair(PlutusData.bytes(cur), new PlutusData.MapData(inner)));
        return new PlutusData.MapData(outer);
    }

    static int compare(byte[] a, byte[] b) {
        return Arrays.compareUnsigned(a, b);
    }

    /** A canonical value of up to {@code n} entries (ledger order, no zeros). */
    static List<Entry> canonical(Random r, int n) {
        var m = new java.util.TreeMap<String, Entry>();
        int k = r.nextInt(n + 1);
        for (int i = 0; i < k; i++) {
            byte[] p = POLICIES.get(r.nextInt(POLICIES.size()));
            byte[] nm = p.length == 0 && r.nextInt(3) > 0 ? new byte[0] : NAMES.get(r.nextInt(NAMES.size()));
            if (nm.length > 32) continue;
            BigInteger q = QTYS.get(r.nextInt(QTYS.size()));
            m.put(HEX.formatHex(p) + "/" + HEX.formatHex(nm), new Entry(p, nm, q));
        }
        var out = new ArrayList<>(m.values());
        out.sort((x, y) -> compare(x.p, y.p) != 0 ? compare(x.p, y.p) : compare(x.n, y.n));
        return out;
    }

    /** A value that may break one of the builtin's rules. */
    static PlutusData any(Random r) {
        var es = canonical(r, 5);
        switch (r.nextInt(9)) {
            case 0 -> Collections.shuffle(es, r);                                   // order
            case 1 -> { if (!es.isEmpty()) es.add(es.get(r.nextInt(es.size()))); } // a repeated entry
            case 2 -> { if (!es.isEmpty()) es.set(0, new Entry(es.get(0).p, es.get(0).n, BigInteger.ZERO)); } // a zero
            case 3 -> es.add(new Entry(filled(33, 0x02), HEX.parseHex("01"), BigInteger.ONE));                 // a long policy
            case 4 -> es.add(new Entry(filled(28, 0xfe), filled(33, 0x03), BigInteger.ONE));                   // a long name
            case 5 -> es.add(new Entry(filled(28, 0xfe), HEX.parseHex("09"), MAX.add(BigInteger.ONE)));        // out of range
            case 6 -> {
                // an empty token map
                PlutusData.MapData d = (PlutusData.MapData) valueData(es);
                var outer = new ArrayList<>(d.entries());
                outer.add(new PlutusData.Pair(PlutusData.bytes(filled(28, 0xfd)), new PlutusData.MapData(List.of())));
                return new PlutusData.MapData(outer);
            }
            default -> { }
        }
        return valueData(es);
    }

    static PlutusData canonicalData(Random r) {
        return valueData(canonical(r, 5));
    }

    // ---- the builtins, on JuLC's VM --------------------------------------------------------------------------------

    static Term c(PlutusData d) {
        return Term.const_(Constant.data(d));
    }

    static Term ci(BigInteger v) {
        return Term.const_(Constant.integer(v));
    }

    static Term cb(byte[] v) {
        return Term.const_(Constant.byteString(v));
    }

    static Term b(DefaultFun f, Term... args) {
        Term t = Term.builtin(f);
        for (Term a : args) t = Term.apply(t, a);
        return t;
    }

    static Term dec(PlutusData d) {
        return b(DefaultFun.UnValueData, c(d));
    }

    static Term vd(Term t) {
        return b(DefaultFun.ValueData, t);
    }

    static final PlutusData EMPTY = new PlutusData.MapData(List.of());

    /** The builtins' outcome: a constant as data, or null when the evaluation fails. */
    static PlutusData builtins(Term t) {
        EvalResult r = TestAiken.VM.evaluate(Program.plutusV3(t), LedgerEvaluationTarget.pv11(PlutusLanguage.PLUTUS_V3));
        if (r instanceof EvalResult.Success s && s.resultTerm() instanceof Term.Const k) return TestAiken.asData(k.value());
        if (r instanceof EvalResult.Success s) throw new IllegalStateException("not a constant: " + s.resultTerm());
        return null;
    }

    static void same(String what, PlutusData expected, String fn, PlutusData... args) {
        TestAiken.Outcome actual = TestAiken.apply(fn(fn), args);
        assertThat(TestAiken.show(actual.value())).as(what + " " + Arrays.stream(args).map(TestAiken::show).toList())
                .isEqualTo(TestAiken.show(expected));
        cases++;
        if (expected == null) failures++;
    }

    static PlutusData i(BigInteger v) {
        return PlutusData.integer(v);
    }

    static PlutusData by(byte[] v) {
        return PlutusData.bytes(v);
    }

    // ---- the transcribed walks (the on-chain ValueAdapter's own code) ----------------------------------------------

    static PlutusData bool(boolean v) {
        return PlutusData.constr(v ? 1 : 0);
    }

    static boolean reservedName(byte[] n) {
        return n.length == 32 || (n.length == 29 && (n[0] == 0x4F || n[0] == 0x49));
    }

    static PlutusData policiesOk(PlutusData v, byte[] policy, boolean accepting) {
        for (var e : ((PlutusData.MapData) v).entries()) {
            byte[] p = ((PlutusData.BytesData) e.key()).value();
            boolean own = Arrays.equals(p, policy), ada = p.length == 0;
            if (accepting && ada) return bool(false);
            for (var t : ((PlutusData.MapData) e.value()).entries()) {
                BigInteger q = ((PlutusData.IntData) t.value()).value();
                if (!(q.signum() > 0 && !(own && reservedName(((PlutusData.BytesData) t.key()).value())))) return bool(false);
            }
        }
        return bool(true);
    }

    static PlutusData depositable(PlutusData v) {
        var ps = ((PlutusData.MapData) v).entries();
        if (ps.isEmpty()) return bool(false);
        for (var e : ps) {
            boolean ada = ((PlutusData.BytesData) e.key()).value().length == 0;
            for (var t : ((PlutusData.MapData) e.value()).entries()) {
                BigInteger q = ((PlutusData.IntData) t.value()).value();
                if (!(q.signum() > 0 && (ada || !reservedName(((PlutusData.BytesData) t.key()).value())))) return bool(false);
            }
        }
        return bool(true);
    }

    static PlutusData attempt(Supplier<PlutusData> f) {
        try {
            return f.get();
        } catch (NativeValueSemantics.EvaluationFailure | Fails e) {
            return null;
        }
    }

    static final class Fails extends RuntimeException {}

    static PlutusData fromWire(PlutusData v) {
        return attempt(() -> {
            var acc = NativeValueSemantics.EMPTY;
            byte[] prev = new byte[0];
            boolean first = true;
            for (var e : ((PlutusData.MapData) v).entries()) {
                byte[] p = ((PlutusData.BytesData) e.key()).value();
                var ts = ((PlutusData.MapData) e.value()).entries();
                if (!((first || compare(prev, p) < 0) && !ts.isEmpty())) throw new Fails();
                for (var t : ts) {
                    byte[] n = ((PlutusData.BytesData) t.key()).value();
                    BigInteger q = ((PlutusData.IntData) t.value()).value();
                    if (!(q.signum() != 0 && NativeValueSemantics.lookupCoin(p, n, acc).signum() == 0)) throw new Fails();
                    acc = NativeValueSemantics.insertCoin(p, n, q, acc);
                }
                prev = p;
                first = false;
            }
            return NativeValueSemantics.valueData(acc);
        });
    }

    static boolean wireBefore(byte[] a, byte[] b) {
        return a.length < b.length || (a.length == b.length && compare(a, b) < 0);
    }

    static PlutusData toWire(PlutusData v) {
        var outer = new ArrayList<PlutusData.Pair>();
        for (var e : ((PlutusData.MapData) v).entries()) {
            // insertToken(head, sortTokens(tail)), from the end: an insertion sort, a later equal key after an earlier one.
            var ts = ((PlutusData.MapData) e.value()).entries();
            var sorted = new ArrayList<PlutusData.Pair>();
            for (int i = ts.size() - 1; i >= 0; i--) {
                var t = ts.get(i);
                int at = 0;
                while (at < sorted.size() && !wireBefore(((PlutusData.BytesData) t.key()).value(), ((PlutusData.BytesData) sorted.get(at).key()).value())) at++;
                sorted.add(at, t);
            }
            outer.add(new PlutusData.Pair(e.key(), new PlutusData.MapData(sorted)));
        }
        return new PlutusData.MapData(outer);
    }

    static PlutusData fromData(PlutusData v) {
        for (var e : ((PlutusData.MapData) v).entries()) {
            int n = ((PlutusData.BytesData) e.key()).value().length;
            if (!(n == 0 || n == 28)) return null;
        }
        return fromWire(v);
    }

    // ---- the cases ---------------------------------------------------------------------------------------------------

    static final int N = 300;

    @Test
    void builtinCompositionsAgree() {
        var r = new Random(20261220L);
        for (int k = 0; k < N; k++) {
            PlutusData a = r.nextInt(3) == 0 ? canonicalData(r) : any(r), bb = r.nextInt(3) == 0 ? canonicalData(r) : any(r);
            BigInteger q = QTYS.get(r.nextInt(QTYS.size()));
            BigInteger kk = List.of(BigInteger.ZERO, BigInteger.ONE, BigInteger.valueOf(-1), BigInteger.valueOf(3), BigInteger.ONE.shiftLeft(64))
                    .get(r.nextInt(5));
            byte[] p = POLICIES.get(r.nextInt(POLICIES.size())), n = NAMES.get(r.nextInt(NAMES.size()));
            if (r.nextInt(8) == 0) n = filled(33, 0x05);
            if (r.nextInt(10) == 0) q = BigInteger.ZERO;
            same("checked", builtins(vd(dec(a))), "checked", a);
            same("add", builtins(vd(b(DefaultFun.UnionValue, dec(a), dec(bb)))), "add", a, bb);
            same("subtract", builtins(vd(b(DefaultFun.UnionValue, dec(a), b(DefaultFun.ScaleValue, ci(BigInteger.ONE.negate()), dec(bb))))),
                    "subtract", a, bb);
            same("scale", builtins(vd(b(DefaultFun.ScaleValue, ci(kk), dec(a)))), "scale", i(kk), a);
            same("quantity", builtins(b(DefaultFun.LookupCoin, cb(p), cb(n), dec(a))), "quantity", a, by(p), by(n));
            same("lovelace_of", builtins(b(DefaultFun.LookupCoin, cb(new byte[0]), cb(new byte[0]), dec(a))), "lovelace_of", a);
            same("covers", builtins(b(DefaultFun.ValueContains, dec(a), dec(bb))), "covers", a, bb);
            same("same", builtins(b(DefaultFun.EqualsData, c(a), c(bb))), "same", a, bb);
            same("same itself", builtins(b(DefaultFun.EqualsData, c(a), c(a))), "same", a, a);
            same("is_empty", builtins(Term.apply(Term.force(Term.builtin(DefaultFun.NullList)), b(DefaultFun.UnMapData, c(a)))), "is_empty", a);
            same("without_lovelace", builtins(vd(b(DefaultFun.InsertCoin, cb(new byte[0]), cb(new byte[0]), ci(BigInteger.ZERO), dec(a)))),
                    "without_lovelace", a);
            same("lovelace", builtins(vd(b(DefaultFun.InsertCoin, cb(new byte[0]), cb(new byte[0]), ci(q), dec(EMPTY)))), "lovelace", i(q));
            same("asset", builtins(vd(b(DefaultFun.InsertCoin, cb(p), cb(n), ci(q), dec(EMPTY)))), "asset", by(p), by(n), i(q));
            same("mint_add", builtins(vd(b(DefaultFun.InsertCoin, cb(p), cb(n),
                    b(DefaultFun.AddInteger, b(DefaultFun.LookupCoin, cb(p), cb(n), dec(a)), ci(q)), dec(a)))), "mint_add", a, by(p), by(n), i(q));
        }
    }

    @Test
    void theBuiltinTwinsAgreeOnDecodedValues() {
        // insert_coin, union_value, scale_value, value_contains, lookup_coin are the native builtins applied to UnValueData
        // of their data (review r1 on #236, C6): canonical values, and non-canonical ones (a zero quantity, an empty token
        // map, keys out of order or repeated, a key over 32 bytes, a quantity out of range), on which both fail.
        var r = new Random(7L);
        for (int k = 0; k < N; k++) {
            PlutusData a = r.nextInt(2) == 0 ? canonicalData(r) : any(r), bb = r.nextInt(2) == 0 ? canonicalData(r) : any(r);
            BigInteger q = r.nextInt(6) == 0 ? BigInteger.ZERO : QTYS.get(r.nextInt(QTYS.size()));
            byte[] p = POLICIES.get(r.nextInt(POLICIES.size())), n = NAMES.get(r.nextInt(NAMES.size()));
            same("insert_coin", builtins(vd(b(DefaultFun.InsertCoin, cb(p), cb(n), ci(q), dec(a)))), "insert_coin", by(p), by(n), i(q), a);
            same("union_value", builtins(vd(b(DefaultFun.UnionValue, dec(a), dec(bb)))), "union_value", a, bb);
            same("value_contains", builtins(b(DefaultFun.ValueContains, dec(a), dec(bb))), "value_contains", a, bb);
            same("scale_value", builtins(vd(b(DefaultFun.ScaleValue, ci(q), dec(a)))), "scale_value", i(q), a);
            same("lookup_coin", builtins(b(DefaultFun.LookupCoin, cb(p), cb(n), dec(a))), "lookup_coin", by(p), by(n), a);
        }
    }

    @Test
    void theUncheckedTwinsEqualTheCheckedOnCanonicalValues() {
        // Review r2 on #236: insert_coin_unchecked, union_value_unchecked and lookup_coin_unchecked equal their checked
        // twins (the builtins on UnValueData) wherever their precondition holds: canonical values only.
        var r = new Random(13L);
        for (int k = 0; k < N; k++) {
            PlutusData a = canonicalData(r), bb = canonicalData(r);
            BigInteger q = r.nextInt(6) == 0 ? BigInteger.ZERO : QTYS.get(r.nextInt(QTYS.size()));
            byte[] p = POLICIES.get(r.nextInt(POLICIES.size())), n = NAMES.get(r.nextInt(NAMES.size()));
            same("insert_coin_unchecked", builtins(vd(b(DefaultFun.InsertCoin, cb(p), cb(n), ci(q), dec(a)))), "insert_coin_unchecked", by(p), by(n), i(q), a);
            same("union_value_unchecked", builtins(vd(b(DefaultFun.UnionValue, dec(a), dec(bb)))), "union_value_unchecked", a, bb);
            same("lookup_coin_unchecked", builtins(b(DefaultFun.LookupCoin, cb(p), cb(n), dec(a))), "lookup_coin_unchecked", by(p), by(n), a);
        }
    }

    @Test
    void withoutLovelaceFollowsOnchainJulcUnderTheEmptyPolicy() {
        // Issue #237: a token name other than "" under the empty policy (memo data only: no ledger value has one). On-chain
        // JuLC (Assets.withoutLovelace: insertCoin("", "", 0, unValueData(v))) removes only the lovelace entry; the JVM
        // adapter and the interpreter remove the whole policy. The Aiken twin must equal on-chain JuLC, whose verdict the
        // Aiken validator must equal (review r1 on #236, C2).
        byte[] none = new byte[0];
        PlutusData v = valueData(List.of(new Entry(none, none, BigInteger.valueOf(7)), new Entry(none, HEX.parseHex("01"), BigInteger.ONE)));
        same("without_lovelace", builtins(vd(b(DefaultFun.InsertCoin, cb(none), cb(none), ci(BigInteger.ZERO), dec(v)))), "without_lovelace", v);
        PlutusData only = valueData(List.of(new Entry(none, HEX.parseHex("01"), BigInteger.ONE)));
        same("without_lovelace", builtins(vd(b(DefaultFun.InsertCoin, cb(none), cb(none), ci(BigInteger.ZERO), dec(only)))), "without_lovelace", only);
    }

    @Test
    void theDataWalksAgreeWithTheOnchainAdapter() {
        var r = new Random(11L);
        for (int k = 0; k < N; k++) {
            PlutusData a = r.nextInt(3) == 0 ? canonicalData(r) : any(r);
            byte[] own = POLICIES.get(r.nextInt(POLICIES.size()));
            same("sendable", policiesOk(a, own, false), "sendable", a, by(own));
            same("acceptable", policiesOk(a, own, true), "acceptable", a, by(own));
            same("depositable", depositable(a), "depositable", a);
            same("from_wire", fromWire(a), "from_wire", a);
            same("to_wire", toWire(a), "to_wire", a);
            same("from_data", fromData(a), "from_data", a);
            byte[] p = POLICIES.get(r.nextInt(POLICIES.size())), n = NAMES.get(r.nextInt(NAMES.size()));
            BigInteger q = List.of(BigInteger.ZERO, BigInteger.ONE, BigInteger.valueOf(-3)).get(r.nextInt(3));
            same("acceptable_asset", bool(q.signum() == 0 || q.signum() > 0 && p.length != 0 && !(Arrays.equals(p, own) && reservedName(n))),
                    "acceptable_asset", by(p), by(n), i(q), by(own));
            same("mintable", bool(n.length <= 32 && !reservedName(n)), "mintable", by(n));
        }
        // A wire-ordered value comes back canonical; and the wire form of a canonical value is canonical CBOR's order.
        PlutusData wire = valueData(List.of(new Entry(filled(28, 1), HEX.parseHex("01"), BigInteger.ONE),
                new Entry(filled(28, 1), HEX.parseHex("00ff"), BigInteger.TWO)));
        PlutusData ledger = valueData(List.of(new Entry(filled(28, 1), HEX.parseHex("00ff"), BigInteger.TWO),
                new Entry(filled(28, 1), HEX.parseHex("01"), BigInteger.ONE)));
        same("from_wire reorders", ledger, "from_wire", wire);
        same("to_wire reorders", wire, "to_wire", ledger);
    }

    @Test
    void aMalformedShapeFailsOnBothSides() {
        // Not a value's shape at all: every builtin composition fails, and so does the decoding of the probe.
        List<PlutusData> bad = List.of(PlutusData.integer(BigInteger.ONE),
                new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.integer(BigInteger.ONE), EMPTY))),
                new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[0]),
                        new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[0]), PlutusData.bytes(new byte[0]))))))));
        for (PlutusData a : bad) {
            same("add bad", builtins(vd(b(DefaultFun.UnionValue, dec(a), dec(EMPTY)))), "add", a, EMPTY);
            same("quantity bad", builtins(b(DefaultFun.LookupCoin, cb(new byte[0]), cb(new byte[0]), dec(a))), "quantity", a, by(new byte[0]),
                    by(new byte[0]));
        }
    }
}
