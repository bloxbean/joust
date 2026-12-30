package org.julclang.state.toolchain;

import org.julclang.clientlib.JulcScriptAdapter;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.aiken.AikenProject;
import org.julclang.state.api.Ctx;
import org.julclang.state.api.RequireException;
import org.julclang.state.dsl.v2.JscV2;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationTargetException;
import java.math.BigInteger;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 r13, I8's exception for spread lists (#230 D40, issue #231): a list literal with a spread whose items can fail
 * is refused with the same {@code require} key by the two validators' code, JuLC's (the transition program the toolchain
 * compiles from the Java lowering, run on JuLC's VM, in the default and the traced build) and Aiken's (the emitted
 * transition, run by the pinned compiler at the {@code compact} trace level every Aiken build uses; the transitions are
 * the same code in the default and the traced build, which differ only in the validator's check names, D7): both run the
 * items in source order. The JVM's run of the same generated Java evaluates the receiver of {@code right(b).prepend(left(a))}
 * first, so it reports another key. That JVM key is recorded here as it is today: when #231 is fixed (a change to the Java
 * lowering, which moves JuLC script hashes), the JVM assertion fails, and the exception is withdrawn from the ADR.
 */
class AikenSpreadOrderTest {

    static final String SOURCE = """
            jsc 1
            package t
            fn left(i: Int): Int {
              require(i >= 0, "left")
              i
            }
            fn mid(i: Int): Int {
              require(i >= 0, "mid")
              i
            }
            fn right(i: Int): List<Int> {
              require(i >= 0, "right")
              [i]
            }
            fn none(i: Int): List<Int> = i == i ? [] : [i]
            contract Spread {
              state { n: Int }
              init() { return { n: 0 } }
              action two(a: Int, b: Int) open {
                const xs = [left(a), ...right(b)]
                return { ...state, n: xs.length }
              }
              action three(a: Int, c: Int, b: Int) open {
                const xs = [left(a), mid(c), ...right(b)]
                return { ...state, n: xs.length }
              }
              action outer(x: Int) open {
                require([left(x), mid(x), ...none(x)].length > 0, "outer")
                return state
              }
            }
            """;

    /** A call, and the key each side refuses it with: the validators' (source order) and the JVM's today (#231). */
    record Case(String action, List<Long> args, String validators, String jvm) {}

    static final List<Case> CASES = List.of(
            // Every item fails: the validators name the first in source order; the JVM the spread, then the items right to left.
            new Case("two", List.of(-1L, -1L), "left", "right"),
            new Case("three", List.of(-1L, -1L, -1L), "left", "right"),
            new Case("three", List.of(-1L, -1L, 0L), "left", "mid"),
            new Case("three", List.of(0L, -1L, -1L), "mid", "right"),
            // Inside a require's condition, before a spread that cannot fail (Fable's V207 case on #229).
            new Case("outer", List.of(-1L), "left", "mid"),
            // One failing operand: every side names it (the exception is about the order, never about the verdict).
            new Case("two", List.of(-1L, 0L), "left", "left"),
            new Case("two", List.of(0L, -1L), "right", "right"),
            new Case("three", List.of(0L, 0L, -1L), "right", "right"));

    static final boolean REQUIRED = Boolean.getBoolean("joust.aiken.required");
    static AikenCompiler aiken;

    /** The pinned compiler, found as julc-state-dsl's Aiken tests find it (skipped without it, unless required). */
    @BeforeAll
    static void compiler() {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
        // -Pjoust.quick (gradle/joust-quick.gradle): the backend is off, whatever compiler is installed.
        if (Boolean.getBoolean("joust.aiken.off")) {
            if (REQUIRED) fail("the pinned Aiken compiler is required (joust.aiken.required=true), but joust.aiken.off is set");
            System.out.println("[aiken] SKIPPED: the Aiken backend is off (-Pjoust.quick)");
            assumeTrue(false, "the Aiken backend is off (-Pjoust.quick)");
        }
        String explicit = System.getProperty("joust.aiken");
        AikenException missing;
        try {
            aiken = AikenCompiler.locate(explicit == null || explicit.isBlank() ? null : Path.of(explicit));
            return;
        } catch (AikenException e) {
            missing = e;
        }
        Path aikup = Path.of(System.getProperty("user.home"), ".aiken", "bin", "aiken");
        String env = System.getenv("JOUST_AIKEN");
        if (explicit == null && (env == null || env.isBlank()) && Files.isExecutable(aikup)) {
            try {
                aiken = AikenCompiler.at(aikup);
                return;
            } catch (AikenException e) {
                missing = e;
            }
        }
        if (REQUIRED) fail("the pinned Aiken compiler is required (joust.aiken.required=true): " + missing.getMessage(), missing);
        assumeTrue(false, "Aiken " + AikenPins.COMPILER_VERSION + " is not available: " + missing.getMessage());
    }

    @Test
    void aSpreadListsFailingItems_julcEqualsAiken_andTheJvmKeyIsRecorded(@TempDir Path dir) throws Exception {
        var aikenKeys = aiken(dir.resolve("aiken"));
        var jvm = new Jvm(dir.resolve("jvm"));
        for (boolean traced : new boolean[]{false, true}) {
            var built = Toolchain.build(Map.of("t/Spread.jsc", SOURCE), traced ? Map.of("joust.traces", "true") : Map.of());
            assertTrue(built.ok(), built.diagnostics().toString());
            var transitions = built.contracts().stream().filter(c -> c.name().equals("Spread")).findFirst().orElseThrow().transitions();
            for (int i = 0; i < CASES.size(); i++) {
                var c = CASES.get(i);
                String at = c.action() + c.args() + (traced ? " (traced)" : " (default)");
                String julc = julc(transitions.get(c.action()), jvm.state(), c.args());
                assertEquals(c.validators(), julc, "JuLC, " + at);
                assertEquals(julc, aikenKeys.get(i), "JuLC = Aiken, " + at);
            }
        }
        for (var c : CASES) {
            // ADR-0026 r13 I8 exception, issue #231: the JVM's key for these calls, recorded as it is today. When #231 is
            // fixed this fails (the JVM then names c.validators()): withdraw the exception from the ADR and this pin.
            assertEquals(c.jvm(), jvm.refusal(c.action(), c.args()), "the JVM (#231), " + c.action() + c.args());
        }
        assertTrue(CASES.stream().anyMatch(c -> !c.jvm().equals(c.validators())), "the cases include the #231 disagreement");
    }

    /** The key a transition program refuses with on JuLC's VM: its last {@code joust:require} trace. */
    static String julc(String program, Object state, List<Long> args) {
        var in = new ArrayList<org.julclang.core.PlutusData>();
        in.add(TransitionParityTest.julc(TransitionParityTest.data(state)));
        in.add(TransitionParityTest.julc(TransitionParityTest.NONE));
        in.add(TransitionParityTest.julc(TransitionParityTest.args(args.stream().map(BigInteger::valueOf).toArray())));
        Ctx ctx = new Ctx(new byte[28], BigInteger.ZERO, BigInteger.valueOf(500_000_000), BigInteger.valueOf(1_800_000_000_000L),
                BigInteger.valueOf(1_800_000_120_000L));
        in.add(TransitionParityTest.julc(TransitionParityTest.data(ctx)));
        EvalResult r = TransitionParityTest.VM.evaluateWithArgs(JulcScriptAdapter.toProgram(program),
                org.julclang.vm.LedgerEvaluationTarget.pv11(org.julclang.vm.PlutusLanguage.PLUTUS_V3), in,
                new org.julclang.vm.ExBudget(10_000_000_000L, 14_000_000L), org.julclang.vm.EvalOptions.DEFAULT);
        assertInstanceOf(EvalResult.Failure.class, r, "refused");
        String tag = org.julclang.state.runtime.described.UplcTransitions.REQUIRE_TAG, required = null;
        for (String t : ((EvalResult.Failure) r).traces()) if (t.startsWith(tag)) required = t.substring(tag.length());
        assertNotNull(required, "a refusal is a tagged require: " + ((EvalResult.Failure) r).traces());
        return required;
    }

    /** Each case's key on the emitted Aiken transition: a {@code fail} test per case, run at the {@code compact} level. */
    static List<String> aiken(Path dir) throws Exception {
        var lowered = JscV2.lowerAiken(SOURCE, "Spread.jsc");
        var tests = new StringBuilder("use ").append(lowered.modulePath()).append("/transitions as t\nuse ")
                .append(lowered.modulePath()).append("/types.{State}\n\n")
                // o(x): x out of reach of Aiken's constant folding, as a validator's runtime values are.
                .append("fn o(x: a) -> a {\n  if x == x {\n    x\n  } else {\n    o(x)\n  }\n}\n\n");
        for (int i = 0; i < CASES.size(); i++) {
            var c = CASES.get(i);
            String args = String.join(", ", c.args().stream().map(a -> "o(" + a + ")").toList());
            tests.append("test c").append(i).append("() fail {\n  let r = t.").append(c.action()).append("(o(State { n: 0 }), ")
                    .append(args).append(")\n  r == r\n}\n\n");
        }
        AikenProject.builder("joust/emitted").file(lowered.typesPath(), lowered.typesAk()).file(lowered.transitionsPath(), lowered.transitionsAk())
                .file("lib/spreadtest.ak", tests.toString()).build().writeTo(dir);
        var r = aiken.run(dir, List.of("check", "-t", "compact"));
        assertEquals(0, r.exitCode(), r.stderr() + "\n" + r.stdout());
        @SuppressWarnings("unchecked")
        var report = (Map<String, Object>) org.julclang.state.dsl.v2.AbiCheck.Json.parse(r.stdout());
        var keys = new LinkedHashMap<String, String>();
        @SuppressWarnings("unchecked")
        var modules = (List<Map<String, Object>>) report.get("modules");
        for (var m : modules) {
            if (!"spreadtest".equals(m.get("name"))) continue;
            @SuppressWarnings("unchecked")
            var ts = (List<Map<String, Object>>) m.get("tests");
            for (var t : ts) {
                assertEquals("pass", t.get("status"), "a fail test refuses: " + t);
                @SuppressWarnings("unchecked")
                var traces = (List<String>) t.get("traces");
                assertEquals(1, traces.size(), t.toString());
                keys.put((String) t.get("title"), traces.get(0));
            }
        }
        var out = new ArrayList<String>();
        for (int i = 0; i < CASES.size(); i++) out.add(keys.get("c" + i));
        return out;
    }

    /** The generated Java, compiled as it is and run on the JVM (the off-chain runtime's step). */
    static final class Jvm {
        final Class<?> spread, state;

        Jvm(Path dir) throws Exception {
            var lowered = JscV2.lower(SOURCE, "Spread.jsc");
            Path src = dir.resolve("src/t/Spread.java");
            Files.createDirectories(src.getParent());
            Files.writeString(src, lowered.java());
            Path classes = Files.createDirectories(dir.resolve("classes"));
            var javac = javax.tools.ToolProvider.getSystemJavaCompiler();
            assertEquals(0, javac.run(null, null, null, "-proc:none", "-d", classes.toString(), "-classpath",
                    System.getProperty("java.class.path"), src.toString()));
            var loader = new URLClassLoader(new java.net.URL[]{classes.toUri().toURL()}, getClass().getClassLoader());
            spread = loader.loadClass("t.Spread");
            state = loader.loadClass("t.Spread$State");
        }

        Object state() throws Exception {
            return state.getConstructor(BigInteger.class).newInstance(BigInteger.ZERO);
        }

        String refusal(String action, List<Long> args) throws Exception {
            var types = new ArrayList<Class<?>>(List.of(state));
            var values = new ArrayList<Object>(List.of(state()));
            for (long a : args) {
                types.add(BigInteger.class);
                values.add(BigInteger.valueOf(a));
            }
            try {
                spread.getMethod(action, types.toArray(Class[]::new)).invoke(null, values.toArray());
            } catch (InvocationTargetException e) {
                if (e.getCause() instanceof RequireException r) return r.getMessage();
                throw e;
            }
            return fail("the JVM accepted " + action + args);
        }
    }
}
