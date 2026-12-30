package org.julclang.state.aiken;

import org.julclang.core.Constant;
import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.core.Term;
import org.julclang.core.flat.UplcFlatDecoder;
import org.julclang.vm.EvalResult;
import org.julclang.vm.JulcVm;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Test support: the pinned compiler (or a skip with a notice, or a failure under {@code joust.aiken.required=true}), the
 * fixture projects, and evaluation of {@code aiken export}ed programs on JuLC's VM.
 */
final class TestAiken {
    private TestAiken() {}

    static final boolean REQUIRED = Boolean.getBoolean("joust.aiken.required");
    private static AikenCompiler compiler;
    private static AikenException missing;

    /**
     * The pinned compiler: {@code -Pjoust.aiken} (system property {@code joust.aiken}), else {@code JOUST_AIKEN}, else
     * {@code aiken} on PATH; only when none of these is configured, (tests only) aikup's {@code ~/.aiken/bin/aiken}. A
     * configured compiler that is absent or wrong is never replaced by the fallback. Absent or wrong: the test is
     * skipped with a notice, or fails under {@code joust.aiken.required=true}.
     */
    static synchronized AikenCompiler compiler() {
        // -Pjoust.quick (gradle/joust-quick.gradle): the backend is off, whatever compiler is installed.
        if (compiler == null && Boolean.getBoolean("joust.aiken.off")) {
            if (REQUIRED) Assertions.fail("the pinned Aiken compiler is required (joust.aiken.required=true), but joust.aiken.off is set");
            System.out.println("[aiken] SKIPPED: the Aiken backend is off (-Pjoust.quick)");
            Assumptions.abort("the Aiken backend is off (-Pjoust.quick)");
        }
        if (compiler == null && missing == null) {
            String explicit = System.getProperty("joust.aiken");
            try {
                compiler = AikenCompiler.locate(explicit == null || explicit.isBlank() ? null : Path.of(explicit));
            } catch (AikenException e) {
                Path aikup = Path.of(System.getProperty("user.home"), ".aiken", "bin", "aiken");
                if (nothingConfigured(explicit, System.getenv()) && Files.isExecutable(aikup)) {
                    try {
                        compiler = AikenCompiler.at(aikup);
                    } catch (AikenException e2) {
                        missing = e2;
                    }
                } else {
                    missing = e;
                }
            }
        }
        if (compiler != null) return compiler;
        if (REQUIRED) Assertions.fail("the pinned Aiken compiler is required (joust.aiken.required=true): " + missing.getMessage(), missing);
        System.out.println("[aiken] SKIPPED: " + missing.getMessage() + " (set -Pjoust.aiken.required=true to fail instead)");
        Assumptions.abort("Aiken " + AikenPins.COMPILER_VERSION + " is not available: " + missing.getMessage());
        throw new IllegalStateException("unreachable");
    }

    /** No compiler is configured: no {@code joust.aiken} property, no {@code JOUST_AIKEN}, no {@code aiken} on PATH. */
    static boolean nothingConfigured(String explicit, Map<String, String> env) {
        if (explicit != null) return false;
        String fromEnv = env.get("JOUST_AIKEN");
        if (fromEnv != null && !fromEnv.isBlank()) return false;
        try {
            AikenCompiler.find(null, env.get("PATH") == null ? Map.of() : Map.of("PATH", env.get("PATH")));
            return false;
        } catch (AikenException none) {
            return true;
        }
    }

    /** The fixture files under {@code fixtures/<name>/} (test resources), by project path. */
    static Map<String, byte[]> fixture(String name, String... paths) {
        var out = new TreeMap<String, byte[]>();
        for (String p : paths) out.put(p, resource("fixtures/" + name + "/" + p));
        return out;
    }

    /** Counter2's generated files, as the emitter would write them (from the spike). */
    static Map<String, byte[]> counter2() {
        return fixture("counter2", "lib/counter2/types.ak", "lib/counter2/transitions.ak", "lib/counter2/programs.ak",
                "validators/counter2.ak");
    }

    static byte[] resource(String name) {
        try (InputStream in = TestAiken.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) throw new IllegalStateException("no test resource " + name);
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String text(String name) {
        return new String(resource(name), StandardCharsets.UTF_8);
    }

    // ---- exported programs on JuLC's VM ----------------------------------------------------------------------------

    static final JulcVm VM = JulcVm.create();

    /** The program of an {@code aiken export} JSON. */
    static Program exported(String exportJson) {
        String code = (String) Json.object(exportJson).get("compiledCode");
        byte[] cbor = HexFormat.of().parseHex(code);
        int flat = ScriptHandOff.flatSize(code);
        byte[] bytes = new byte[flat];
        System.arraycopy(cbor, cbor.length - flat, bytes, 0, flat);
        return UplcFlatDecoder.decodeProgram(bytes);
    }

    /** The outcome of applying a program to Data arguments: its result as data, or null when it fails. */
    record Outcome(PlutusData value, List<String> traces) {
        boolean failed() {
            return value == null;
        }
    }

    static Outcome apply(Program p, PlutusData... args) {
        Term t = p.term();
        for (PlutusData a : args) t = Term.apply(t, Term.const_(Constant.data(a)));
        EvalResult r = VM.evaluate(Program.plutusV3(t));
        if (r instanceof EvalResult.Success s && s.resultTerm() instanceof Term.Const c) return new Outcome(asData(c.value()), s.traces());
        if (r instanceof EvalResult.Success s) throw new IllegalStateException("not a constant: " + s.resultTerm());
        return new Outcome(null, r instanceof EvalResult.Failure f ? f.traces() : List.of());
    }

    /** Plutus data as comparable text; null (a failure) as {@code FAILS}. */
    static String show(PlutusData d) {
        return switch (d) {
            case null -> "FAILS";
            case PlutusData.ConstrData c -> "C" + c.tag() + c.fields().stream().map(TestAiken::show).toList();
            case PlutusData.IntData i -> i.value().toString();
            case PlutusData.BytesData b -> "#" + HexFormat.of().formatHex(b.value());
            case PlutusData.ListData l -> l.items().stream().map(TestAiken::show).toList().toString();
            case PlutusData.MapData m -> m.entries().stream().map(e -> show(e.key()) + "=" + show(e.value())).toList().toString();
        };
    }

    /** A result in Aiken's internal representation, as data (Int, ByteArray, Bool as Constr 0/1, lists, Data). */
    static PlutusData asData(Constant c) {
        return switch (c) {
            case Constant.DataConst d -> d.value();
            case Constant.IntegerConst i -> PlutusData.integer(i.value());
            case Constant.ByteStringConst b -> PlutusData.bytes(b.value());
            case Constant.BoolConst b -> PlutusData.constr(b.value() ? 1 : 0);
            case Constant.ListConst l -> PlutusData.list(l.values().stream().map(TestAiken::asData).toArray(PlutusData[]::new));
            default -> throw new IllegalStateException("unexpected result " + c);
        };
    }
}
