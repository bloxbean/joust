package org.julclang.state.dsl.v2;

import org.julclang.compiler.CompilerOptions;
import org.julclang.compiler.CompilerTarget;
import org.julclang.compiler.JulcCompiler;
import org.julclang.compiler.LibrarySource;
import org.julclang.compiler.LibrarySourceResolver;
import org.julclang.compiler.OptimizationConfiguration;
import org.julclang.compiler.OptimizationLevel;
import org.julclang.core.Constant;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.state.aiken.Json;
import org.julclang.stdlib.StdlibRegistry;
import org.julclang.vm.EvalResult;
import org.julclang.vm.JulcVm;
import org.julclang.vm.LedgerEvaluationTarget;
import org.julclang.vm.PlutusLanguage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review r7 on #238 (Codex C19): an init checks the params it is made under (#params:), and those params are data nothing
 * decoded (Aiken validates no validator parameter). The Aiken init against the Java lowering's init compiled by JuLC
 * (PV11), on raw params: the same verdict and result at the silent, compact and verbose trace levels. Traces are compared
 * where a validator is built, in the processor's composed differential (AikenStateEvidenceParamsTest): {@code aiken
 * export} keeps no {@code fail @"key"} of an {@code expect or} at any level (it traces the expect's source text at
 * verbose instead), while {@code aiken build -t compact} keeps the keys.
 * <p>
 * JuLC's switch over an enum dispatches on the constructor tag (another tag fails), and binds the taken variant's fields,
 * all of them, whether the arm reads them or not: an Int is decoded as an integer, the bytes as bytes, a Bool as a
 * constructor, a list and a map as theirs; a record, an enum, an optional or a ledger type is kept as data; a missing
 * field fails, a trailing one is never read. Before, the check was a typed {@code when} binding only the checked fields
 * ({@code Plain { .. } -> True}): {@code Constr 1 [B h]}, {@code Constr 1 []} and {@code Constr 7 [I 1]} passed where JuLC
 * fails. Every value is mutated at every position (another kind, another tag, a field less or more), and at random.
 */
class JscV2AikenEnumCheckTest {

    /** Codex's contract: the init never reads the params. */
    static final String D = """
            jsc 1
            package t.enumck

            enum Kind { Named { key: Key }, Plain { factor: Int } }

            contract D {
              params { kind: Kind }
              state { n: Int }
              init() { return { n: 0 } }
              action bump() open { return { ...state, n: n + 1 } }
            }
            """;

    /** Every kind of variant field, nested checked enums, and the containers around them; the init reads nothing. */
    static final String X = """
            jsc 1
            package t.enumck

            type Pt = { a: Int, k: Key }
            enum Inner { IA { n: Int }, IB { k: Key } }
            enum Shape {
              Named { key: Key },
              Plain { factor: Int },
              Many { i: Int, b: Bytes, f: Bool, xs: List<Int>, m: Map<Bytes, Int>, o: Option<Int>, p: Pt, e: Inner, k: Key },
              Empty,
              Odd { e2: Inner, ok: Option<Key>, a: Address, c: Credential, ks: List<Key>, mk: Map<Key, Inner>, h: Hash }
            }

            contract X {
              params { shape: Shape, inner: Option<Inner>, list: List<Inner>, pt: Pt }
              state { n: Int }
              init() { return { n: 0 } }
              action bump() open { return { ...state, n: n + 1 } }
            }
            """;

    static final TraceLevel[] LEVELS = {TraceLevel.SILENT, TraceLevel.COMPACT, TraceLevel.VERBOSE};

    @TempDir
    static Path tmp;
    static Path dir;
    static final JulcVm VM = JulcVm.create();
    static final Map<String, Program> JULC = new HashMap<>();
    static final Map<String, String> MODULES = new HashMap<>();
    static final Map<String, Program> AIKEN = new HashMap<>();
    static int cases, failing, refusedByCheck;

    @BeforeAll
    static void build() {
        JscV2AikenCompileTest.compiler();
        var d = JscV2.lowerAiken(D, "D.jsc");
        var x = JscV2.lowerAiken(X, "X.jsc");
        dir = tmp.resolve("enumck");
        JscV2AikenCompileTest.project(dir, List.of(d, x), Map.of());
        MODULES.put("D", d.modulePath() + "/transitions");
        MODULES.put("X", x.modulePath() + "/transitions");
        Map<String, LibrarySource> pool = LibrarySourceResolver.scanClasspathSources(JscV2AikenEnumCheckTest.class.getClassLoader(), problem -> { });
        var options = OptimizationConfiguration.apply(new CompilerOptions().setTarget(CompilerTarget.PLUTUS_V3_PV11),
                OptimizationLevel.DEFAULT_PROFILE_ID, null);
        options.setJarLibrarySources(LibrarySourceResolver.jarSourceTexts(pool, pool));
        var compiler = new JulcCompiler(StdlibRegistry.defaultRegistry(), options);
        // JuLC builds the JuLC lowering, never the Aiken one's marked Java (ADR-0026 D3a; JuLC cannot even resolve the fully
        // qualified mark, #230 r5 D19); the two differ only by the mark (JscV2AikenEmitterTest).
        for (var e : Map.of("D", JscV2.lower(D, "D.jsc"), "X", JscV2.lower(X, "X.jsc")).entrySet()) {
            String java = probe(e.getValue().java());
            var libs = LibrarySourceResolver.resolveLibrarySources(java, pool).stream().map(LibrarySource::source).toList();
            var r = compiler.compileMethod(java, "probe__", libs);
            assertFalse(r.hasErrors(), e.getKey() + ": " + r.diagnostics());
            JULC.put(e.getKey(), r.program());
        }
    }

    /** The generated Java with an entry that applies the init to raw params: the init's own code, as the validator runs it. */
    static String probe(String java) {
        int end = java.lastIndexOf('}');
        String withProbe = java.substring(0, end) + "\n    public static PlutusData probe__(PlutusData d) {\n        Config c = (Config) (Object) d;\n"
                + "        return (PlutusData) (Object) init(c);\n    }\n}\n";
        if (withProbe.contains("import org.julclang.core.PlutusData;")) return withProbe;
        int nl = withProbe.indexOf('\n', withProbe.indexOf("package "));
        return withProbe.substring(0, nl + 1) + "\nimport org.julclang.core.PlutusData;\n" + withProbe.substring(nl + 1);
    }

    @AfterAll
    static void report() {
        System.out.println("[aiken] enum checks: " + cases + " raw params agree with the Java lowering's init compiled by JuLC (" + failing
                + " fail on both sides, " + refusedByCheck + " of them by the check's #params: key on the JuLC side), at silent, compact and verbose");
    }

    record Outcome(PlutusData result, List<String> traces) {
        boolean ok() {
            return result != null;
        }
    }

    static Outcome eval(Program p, PlutusData arg) {
        Term t = Term.apply(p.term(), Term.const_(Constant.data(arg)));
        EvalResult r = VM.evaluate(Program.plutusV3(t), LedgerEvaluationTarget.pv11(PlutusLanguage.PLUTUS_V3));
        if (r instanceof EvalResult.Success s && s.resultTerm() instanceof Term.Const c && c.value() instanceof Constant.DataConst dc) {
            return new Outcome(dc.value(), s.traces());
        }
        if (r instanceof EvalResult.Success s) throw new IllegalStateException("not data: " + s.resultTerm());
        return new Outcome(null, r instanceof EvalResult.Failure f ? f.traces() : List.of());
    }

    static Program aiken(String contract, TraceLevel level) {
        return AIKEN.computeIfAbsent(contract + "/" + level, k -> {
            String code = (String) Json.object(JscV2AikenCompileTest.aiken.export(dir, MODULES.get(contract), "init", level)).get("compiledCode");
            byte[] cbor = HexFormat.of().parseHex(code);
            int head = switch (cbor[0] & 0xFF) {
                case 0x58 -> 2;
                case 0x59 -> 3;
                case 0x5A -> 5;
                default -> throw new IllegalStateException("not a CBOR byte string: " + code.substring(0, 8));
            };
            byte[] flat = new byte[cbor.length - head];
            System.arraycopy(cbor, head, flat, 0, flat.length);
            return UplcFlatDecoder.decodeProgram(flat);
        });
    }

    /** The same verdict and result at every level (traces: see the class comment). */
    static Outcome same(String contract, PlutusData params, String what) {
        Outcome j = eval(JULC.get(contract), params);
        for (TraceLevel level : LEVELS) {
            Outcome a = eval(aiken(contract, level), params);
            String at = contract + " " + what + " " + params + " at " + level + ": JuLC " + j + ", Aiken " + a;
            assertEquals(j.ok(), a.ok(), at);
            assertEquals(j.result(), a.result(), at);
        }
        cases++;
        if (!j.ok()) failing++;
        if (!j.ok() && j.traces().contains("#params:mint0.0")) refusedByCheck++;
        return j;
    }

    // ---- data ------------------------------------------------------------------------------------------------------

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

    static PlutusData pt() {
        return c(0, i(1), KEY);
    }

    static PlutusData ia() {
        return c(0, i(5));
    }

    static PlutusData ib() {
        return c(1, KEY);
    }

    /** One honest value per variant of Shape. */
    static List<PlutusData> shapes() {
        return List.of(
                c(0, KEY),
                c(1, i(3)),
                c(2, i(1), b(3), TRUE, list(i(1), i(2)), map(bn(1, 1), i(1), bn(1, 2), i(2)), c(0, i(4)), pt(), ib(), KEY),
                c(3),
                c(4, ia(), c(0, KEY), ADDRESS, CREDENTIAL, list(KEY, KEY2), map(KEY, ib(), KEY2, ia()), KEY2));
    }

    static PlutusData xParams(PlutusData shape) {
        return c(0, shape, c(0, ib()), list(ia(), ib()), pt());
    }

    /**
     * Every mutation of {@code v} at one position: another kind of data in its place, and, where it is a constructor or a
     * list, another tag, a field less, a field more (each applied where the value sits in {@code root}).
     */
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
            var more = new ArrayList<>(xs);
            more.add(i(0));
            out.add(new PlutusData.ListData(more));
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
            if (ps.size() > 1) out.add(PlutusData.map(ps.get(1), ps.get(0)));
        }
        return out;
    }

    // ---- tests -----------------------------------------------------------------------------------------------------

    @Test
    void codexRows_anInitThatNeverReadsItsParams_checksThemAsJulcDoes() {
        // C19's table: Constr 0 [kind] applied to the init.
        assertTrue(same("D", c(0, c(1, i(1))), "Plain(1)").ok());
        assertFalse(same("D", c(0, c(1, KEY)), "Plain(bytes)").ok());
        assertFalse(same("D", c(0, c(1)), "Plain()").ok());
        assertFalse(same("D", c(0, c(7, i(1))), "tag 7").ok());
        assertTrue(same("D", c(0, c(1, i(1), KEY)), "Plain(1, trailing bytes)").ok());
        // The key's own rule: 28 bytes (refused by the check, with its key), and bytes (a failure first).
        assertTrue(same("D", c(0, c(0, KEY)), "Named(key)").ok());
        Outcome shortKey = same("D", c(0, c(0, b(5))), "Named(5 bytes)");
        assertTrue(!shortKey.ok() && shortKey.traces().contains("#params:mint0.0"), shortKey.toString());
        assertFalse(same("D", c(0, c(0, i(5))), "Named(I 5)").ok());
        // Config's own tag and trailing fields are never read (JuLC's accessor reads by position).
        assertTrue(same("D", c(5, c(1, i(1))), "Config of tag 5").ok());
        assertTrue(same("D", c(0, c(1, i(1)), i(3)), "Config with a trailing field").ok());
        assertFalse(same("D", c(0), "Config without fields").ok());
    }

    @Test
    void everyMutationOfEveryVariant_isCheckedAsJulcChecksIt() {
        for (PlutusData kind : List.of(c(0, KEY), c(1, i(3)))) {
            PlutusData honest = c(0, kind);
            assertTrue(same("D", honest, "honest").ok());
            for (PlutusData m : mutations(honest)) same("D", m, "mutated");
        }
        for (PlutusData shape : shapes()) {
            PlutusData honest = xParams(shape);
            assertTrue(same("X", honest, "honest").ok(), "the honest params are accepted");
            for (PlutusData m : mutations(honest)) same("X", m, "mutated");
        }
    }

    @Test
    void randomParams_agree() {
        var rnd = new Random(19);
        var pool = new ArrayList<PlutusData>();
        for (PlutusData shape : shapes()) pool.addAll(mutations(xParams(shape)));
        for (int n = 0; n < 400; n++) {
            PlutusData v = pool.get(rnd.nextInt(pool.size()));
            var ms = mutations(v);
            same("X", ms.isEmpty() ? v : ms.get(rnd.nextInt(ms.size())), "random");
        }
        assertTrue(Objects.nonNull(dir));
    }
}
