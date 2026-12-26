package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.julclang.state.toolchain.FourWay.rec;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 r28 (decision 5 on M4b's refusals): two contracts named {@code Counter} in two packages of one build. The
 * toolchain's JuLC build ({@link Toolchain#build}) builds both; the Aiken backend refused the second ("two contracts of this
 * build have the Aiken validator name counter"), its validator module being the module path's last segment
 * ({@code validators/counter.ak}). The validator module is now derived from the qualified path
 * ({@code validators/org/julclang/state/fuzz/a/counter/script.ak}), so the toolchain's Aiken build builds both too, in one
 * Aiken project, and every leg of each agrees. (One javac compilation with JuLC's processor refuses two validators of one
 * simple name itself, as JuLC writes each script under its simple name too: the Gradle-path legs compile each Counter on
 * its own, {@link GeneratedContracts#build(JscGen.Plan, String)}.)
 */
class AikenSameNameContractsFourWayTest {

    static final String A = "org.julclang.state.fuzz.a", B = "org.julclang.state.fuzz.b";
    static final byte[] OWNER = fill(0x0A), OTHER = fill(0xB1);
    static final BigInteger T0 = BigInteger.valueOf(1_800_000_000_000L);

    static String counter(String pkg, int step) {
        return """
                jsc 1
                package %s

                contract Counter {
                  state { owner: Key, n: Int }

                  init() {
                    return { owner: caller, n: 0 }
                  }

                  action bump() only owner {
                    require(n < 10, "at most ten")
                    return { ...state, n: n + %d }
                  }
                }
                """.formatted(pkg, step);
    }

    static byte[] fill(int b) {
        byte[] x = new byte[28];
        Arrays.fill(x, (byte) b);
        return x;
    }

    static org.julclang.state.dsl.v2.Interpreter.Tx at(byte[] caller) {
        return FourWay.tx(caller, 0, 0, T0, T0.add(BigInteger.valueOf(120_000)));
    }

    static Rec state(long n) {
        return rec("State", Bytes.of(OWNER), BigInteger.valueOf(n));
    }

    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void twoCountersInTwoPackages_buildInOneBuild_andEveryLegOfEachAgrees(boolean traces) throws Exception {
        assumeTrue(AikenTestCompiler.find() != null, "no pinned Aiken compiler (a failure under joust.aiken.required)");
        Map<String, String> options = traces ? Map.of("joust.traces", "true") : Map.of();
        var files = new LinkedHashMap<String, String>();
        String a = A.replace('.', '/') + "/Counter.jsc", b = B.replace('.', '/') + "/Counter.jsc";
        files.put(a, counter(A, 1));
        files.put(b, counter(B, 3));
        var scripts = new ArrayList<String>();
        for (String[] c : new String[][]{{A, a, "1"}, {B, b, "3"}}) {
            var plan = new JscGen.Plan("Counter", files, c[1], null, List.of(), List.of("two contracts of one name"),
                    Map.of("init", "init", "bump", "action"));
            var built = GeneratedContracts.build(plan, c[0], options);
            String program = built.aikenProgram();
            assertNotNull(program, "the Aiken backend builds " + c[0] + ".Counter beside the other Counter");
            FourWay legs = built.legs();
            var outcomes = new ArrayList<String>();
            AikenLeg.record(legs);
            try {
                outcomes.add(legs.check("init", null, List.of(), at(OWNER), OWNER));
                for (long n : List.of(0L, 9L, 10L)) {
                    outcomes.add(legs.check("bump", state(n), List.of(), at(OWNER), OWNER));
                    outcomes.add(legs.check("bump", state(n), List.of(), at(OTHER), OTHER));
                }
                // #262 C310: every context's whole trace list equal on both validators.
                AikenActionlessFourWayTest.sameTraces(c[0] + ".Counter", legs, AikenLeg.SEEN.get(legs));
            } finally {
                AikenLeg.SEEN.remove(legs);
            }
            long step = Long.parseLong(c[2]);
            assertTrue(outcomes.get(1).startsWith("ok:") && outcomes.get(1).contains(String.valueOf(step)), c[0] + ": " + outcomes);
            assertEquals("refused", outcomes.get(2), "only the owner: " + outcomes);
            assertEquals("refused", outcomes.get(5), "at most ten: " + outcomes);
            int[] tally = AikenLeg.BY_PROGRAM.get(program);
            assertNotNull(tally, "the Aiken validator ran");
            assertTrue(tally[0] > 0 && tally[1] > 0 && tally[2] > 0, "contexts " + tally[0] + ", accepted " + tally[1] + ", refused " + tally[2]);
            scripts.add(program);
            System.out.println("[aiken same name] " + c[0] + ".Counter " + program + ": " + tally[0] + " contexts on both validators ("
                    + tally[1] + " accepted, " + tally[2] + " refused)");
        }
        assertEquals(2, scripts.size());
        assertNotEquals(scripts.get(0), scripts.get(1));
        assertEquals(List.of(), AikenLeg.MISMATCHES, "an Aiken validator disagrees with its JuLC validator");
    }

    /**
     * #262 C311: the two Counters of one toolchain build each get their qualified script resource and no simple-name alias
     * (the runtime reads the alias; one would overwrite the other). Loaded through the runtime's pin-checked path
     * ({@code ValidatorScripts.checkAikenPin}) from one class directory, each holder is refused (two classes of one simple
     * name), never served the other's script. A build of one Counter keeps its alias, and the pin check passes with the
     * script the toolchain built.
     */
    @Test
    void sameSimpleNames_getNoAlias_andThePinCheckedLoadRefuses_whileALoneCounterLoads() throws Exception {
        assumeTrue(AikenTestCompiler.find() != null, "no pinned Aiken compiler (a failure under joust.aiken.required)");
        String a = A.replace('.', '/') + "/Counter.jsc", b = B.replace('.', '/') + "/Counter.jsc";
        var both = new LinkedHashMap<String, String>();
        both.put(a, counter(A, 1));
        both.put(b, counter(B, 3));
        var two = classes(both, "two");
        assertTrue(two.resources().containsKey("META-INF/plutus/" + A.replace('.', '/') + "/CounterValidator.plutus.json"), two.resources().keySet().toString());
        assertTrue(two.resources().containsKey("META-INF/plutus/" + B.replace('.', '/') + "/CounterValidator.plutus.json"), two.resources().keySet().toString());
        assertFalse(two.resources().containsKey("META-INF/plutus/CounterValidator.plutus.json"), "no alias for an ambiguous simple name");
        for (String pkg : List.of(A, B)) {
            Class<?> holder = Class.forName(pkg + ".CounterValidator", false, two.loader());
            var e = assertThrows(org.julclang.state.runtime.JoustException.class, () -> org.julclang.state.runtime.ValidatorScripts.checkAikenPin(holder));
            assertTrue(e.getMessage().contains("classes named CounterValidator"), e.getMessage());
        }
        var one = classes(Map.of(a, counter(A, 1)), "one");
        assertTrue(one.resources().containsKey("META-INF/plutus/CounterValidator.plutus.json"), "the alias of a lone Counter");
        Class<?> holder = Class.forName(A + ".CounterValidator", false, one.loader());
        org.julclang.state.runtime.ValidatorScripts.checkAikenPin(holder);
        assertEquals(one.cborHex(), org.julclang.state.runtime.ValidatorScripts.output(holder).cborHex(), "the script the toolchain built");
    }

    record Loaded(Map<String, String> resources, ClassLoader loader, String cborHex) {}

    /** The toolchain's Aiken build of {@code files}: its classes (javac, no processor), resources and pins in one directory. */
    static Loaded classes(Map<String, String> files, String tag) throws Exception {
        var built = AikenToolchain.buildGeneratedForTests(files, Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        var dir = java.nio.file.Files.createTempDirectory(java.nio.file.Files.createDirectories(GeneratedContracts.OUT.resolve("aiken")), "c311-" + tag);
        var attached = AikenToolchain.compileAndAttach(built, AikenTestCompiler.find(), dir.resolve("project"));
        assertTrue(attached.result().ok(), attached.result().diagnostics().toString());
        var units = new ArrayList<javax.tools.JavaFileObject>();
        var sources = new LinkedHashMap<String, String>();
        for (var g : attached.result().generated()) sources.put(g.javaFile(), g.java());
        for (var c : attached.result().contracts()) sources.put(c.packageName().replace('.', '/') + "/" + c.validatorName().substring(c.validatorName().lastIndexOf('.') + 1) + ".java", c.validatorSource());
        sources.putAll(attached.sources());
        sources.forEach((path, text) -> units.add(new javax.tools.SimpleJavaFileObject(java.net.URI.create("string:///" + path), javax.tools.JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignore) {
                return text;
            }
        }));
        var out = dir.resolve("classes");
        java.nio.file.Files.createDirectories(out);
        var diags = new javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>();
        boolean ok = javax.tools.ToolProvider.getSystemJavaCompiler().getTask(null, null, diags, List.of("-d", out.toString(), "-proc:none",
                "-classpath", System.getProperty("java.class.path")), null, units).call();
        assertTrue(ok, diags.getDiagnostics().toString());
        for (var r : attached.resources().entrySet()) {
            var f = out.resolve(r.getKey());
            java.nio.file.Files.createDirectories(f.getParent());
            java.nio.file.Files.writeString(f, r.getValue());
        }
        var loader = new java.net.URLClassLoader(new java.net.URL[]{out.toUri().toURL()}, AikenSameNameContractsFourWayTest.class.getClassLoader());
        return new Loaded(attached.resources(), loader, attached.result().contracts().get(0).scriptCborHex());
    }
}
