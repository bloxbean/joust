package org.julclang.state.processor;

import org.julclang.processor.JulcAnnotationProcessor;
import org.junit.jupiter.api.Test;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.Processor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import javax.tools.JavaFileObject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #230 review round 6 (Codex), D23-D27 and the build round: the processor refuses a class JuLC would compile by what its
 * references resolve to (javac's resolution, not names), through the on-chain classes it uses, whatever its own mark and
 * whichever rounds the processor saw; only a direct mark selects the Aiken backend; a marked contract that appears after
 * the Aiken build is refused.
 */
class OnchainBindingResolutionTest {

    static final String NO_COMPILER = AikenBackendTest.NO_COMPILER;
    static final String SHA = "ab".repeat(32);

    static List<List<Processor>> bothOrders() {
        return List.of(List.of(new JoustProcessor(), new JulcAnnotationProcessor()), List.of(new JulcAnnotationProcessor(), new JoustProcessor()));
    }

    static String order(List<Processor> ps) {
        return ps.get(0) instanceof JoustProcessor ? "JOUST, JuLC: " : "JuLC, JOUST: ";
    }

    static List<String> realAiken(Path emitted) {
        return OnchainBindingTest.realAiken(emitted);
    }

    static List<String> jsc1405(AikenTestSupport.Result r) {
        return r.errors().stream().filter(e -> e.contains("JSC1405")).toList();
    }

    // ------------------------------------------------------------------ D23: a validator's own mark exempts nothing

    static final String MARKED_VALIDATOR = """
            package t.aiken;
            import java.math.BigInteger;
            import org.julclang.stdlib.annotation.Entrypoint;
            import org.julclang.stdlib.annotation.SpendingValidator;
            @SpendingValidator
            @org.julclang.state.api.OnchainBinding(backend = "aiken", sha256 = "%s")
            public class W {
                @Entrypoint public static boolean validate(Counter2.State r, BigInteger c) { return Counter2.current(r).signum() >= 0; }
            }
            """.formatted(SHA);

    @Test
    void aMarkedValidator_isRefusedForItsMark_inBothOrders() {
        // The mark is read from the annotations during the rounds (no attribution there: #230 r7 D32), so the build fails
        // there, before the check after analysis would see what the validator uses.
        for (var ps : bothOrders()) {
            Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
            var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(emitted)),
                    AikenTestSupport.source("t/aiken/W.java", MARKED_VALIDATOR)), List.of("-Ajoust.aiken.emitted=" + emitted, NO_COMPILER), ps);
            assertFalse(r.success());
            assertTrue(r.hasError("error[JSC1405]: t.aiken.W carries @OnchainBinding, which only a top-level @StateContract"), order(ps) + r.errors());
        }
    }
    // ------------------------------------------------------------------ D25: a static import does not hide a type

    static final String NAMES = """
            package other;
            import java.math.BigInteger;
            import org.julclang.stdlib.annotation.OnchainLibrary;
            @OnchainLibrary
            public class Names {
                public static BigInteger Counter2() { return BigInteger.ONE; }
            }
            """;

    static final String STATIC_IMPORT_VALIDATOR = """
            package t.aiken;
            import java.math.BigInteger;
            import org.julclang.stdlib.annotation.Entrypoint;
            import org.julclang.stdlib.annotation.SpendingValidator;
            import other.Names;
            import static other.Names.Counter2;
            @SpendingValidator
            public class V {
                @Entrypoint public static boolean validate(Counter2.State r, BigInteger c) { return Counter2.current(r).signum() >= 0; }
            }
            """;

    @Test
    void aStaticMethodImport_namedAfterTheContract_doesNotHideIt() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(emitted)),
                AikenTestSupport.source("other/Names.java", NAMES), AikenTestSupport.source("t/aiken/V.java", STATIC_IMPORT_VALIDATOR)),
                realAiken(emitted));
        assertTrue(r.hasError("error[JSC1405]: t.aiken.V would be compiled by JuLC, but it uses [t.aiken.Counter2]"), r.errors().toString());
        assertFalse(r.hasError("other.Names would be compiled"), r.errors().toString());
        // With JuLC on the path, in either order, the build fails too (JuLC's own error may come first).
        for (var ps : bothOrders()) {
            Path e2 = AikenTestSupport.tempDir("joust-aiken-emitted-");
            var j = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(e2)),
                    AikenTestSupport.source("other/Names.java", NAMES), AikenTestSupport.source("t/aiken/V.java", STATIC_IMPORT_VALIDATOR)),
                    realAiken(e2), ps);
            assertFalse(j.success(), order(ps) + "the build fails");
        }
    }
    // ------------------------------------------------------------------ D26: what javac resolves, not what a name resembles

    static final String OTHER_COUNTER2 = """
            package other;
            import java.math.BigInteger;
            import org.julclang.stdlib.annotation.OnchainLibrary;
            @OnchainLibrary
            public class Counter2 {
                public static BigInteger one() { return BigInteger.ONE; }
            }
            """;

    /** Unmarked libraries that mention the marked t.aiken.Counter2's name without using it (Codex's table, and two more). */
    static final Map<String, String> UNRELATED = new LinkedHashMap<>();

    static {
        UNRELATED.put("t/aiken/InComment.java", """
                package t.aiken;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.OnchainLibrary;
                // t.aiken.Counter2 is only named here, and in a string below.
                @OnchainLibrary
                public class InComment {
                    public static boolean f() { return "t.aiken.Counter2".isEmpty(); }
                }
                """);
        UNRELATED.put("t/aiken/Qualified.java", """
                package t.aiken;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.OnchainLibrary;
                @OnchainLibrary
                public class Qualified {
                    public static BigInteger f() { return other.Counter2.one(); }
                }
                """);
        UNRELATED.put("other/OwnPackage.java", """
                package other;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.OnchainLibrary;
                import t.aiken.*;
                @OnchainLibrary
                public class OwnPackage {
                    public static BigInteger f() { return Counter2.one(); }
                }
                """);
        UNRELATED.put("t/aiken/MethodNamed.java", """
                package t.aiken;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.OnchainLibrary;
                import other.Names;
                @OnchainLibrary
                public class MethodNamed {
                    public static BigInteger f() { return Names.Counter2(); }
                }
                """);
        UNRELATED.put("q/Imported.java", """
                package q;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.OnchainLibrary;
                import other.Counter2;
                @OnchainLibrary
                public class Imported {
                    public static BigInteger f() { return Counter2.one(); }
                }
                """);
        UNRELATED.put("t/aiken/WithSibling.java", """
                package t.aiken;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.OnchainLibrary;
                @OnchainLibrary
                public class WithSibling {
                    public static BigInteger f() { return BigInteger.ONE; }
                }
                class OffChain {
                    static BigInteger g(Counter2.State s) { return Counter2.current(s); }
                }
                """);
    }

    @Test
    void namesThatOnlyResembleTheMarkedContract_areNotRefused() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var sources = new ArrayList<JavaFileObject>(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(emitted)),
                AikenTestSupport.source("other/Counter2.java", OTHER_COUNTER2), AikenTestSupport.source("other/Names.java", NAMES)));
        UNRELATED.forEach((path, src) -> sources.add(AikenTestSupport.source(path, src)));
        var r = AikenTestSupport.compile(sources, realAiken(emitted));
        assertTrue(r.success(), "the build reaches analysis and passes: " + r.errors());
        assertTrue(Files.exists(r.out().resolve("META-INF/plutus/Counter2Validator.plutus.json")), "Counter2 was built");
    }
    // ------------------------------------------------------------------ D24: a library from a round JOUST never saw

    /** A source generator (Codex's): universal, claims nothing, writes its sources in its first round. */
    static final class Generator extends AbstractProcessor {
        final Map<Integer, Map<String, String>> byRound;
        int round;

        Generator(Map<Integer, Map<String, String>> byRound) {
            this.byRound = byRound;
        }

        @Override
        public Set<String> getSupportedAnnotationTypes() {
            return Set.of("*");
        }

        @Override
        public SourceVersion getSupportedSourceVersion() {
            return SourceVersion.latestSupported();
        }

        @Override
        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
            round++;
            // Key -1: the sources it writes while processing is over (which no annotation-processing round sees).
            for (var e : byRound.getOrDefault(roundEnv.processingOver() ? -1 : round, Map.of()).entrySet()) {
                try (Writer w = processingEnv.getFiler().createSourceFile(e.getKey()).openWriter()) {
                    w.write(e.getValue());
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }
            return false;
        }
    }

    static final String LIBRARY_L = """
            package t.aiken;
            import java.math.BigInteger;
            import org.julclang.stdlib.annotation.OnchainLibrary;
            @OnchainLibrary
            public class L {
                public static boolean valid(BigInteger r) { return r.signum() >= 0; }
                public static BigInteger now(Counter2.State s) { return Counter2.current(s); }
            }
            """;

    static final String VALIDATOR_USING_L = """
            package t.aiken;
            import java.math.BigInteger;
            import org.julclang.stdlib.annotation.Entrypoint;
            import org.julclang.stdlib.annotation.SpendingValidator;
            @SpendingValidator
            public class V {
                @Entrypoint public static boolean validate(BigInteger r, BigInteger c) { return L.valid(r); }
            }
            """;

    @Test
    void aLibraryOfAnEarlierRound_isCaughtThroughTheValidatorUsingIt() {
        // Round 1: L only. Round 2: the generator's Aiken-lowered Counter2 and a validator that calls L, which calls Counter2.
        // The check runs after analysis, over every class, whichever rounds JOUST saw.
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var gen = new Generator(Map.of(1, Map.of("t.aiken.Counter2", AikenTestSupport.counter2(emitted), "t.aiken.V", VALIDATOR_USING_L)));
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/L.java", LIBRARY_L)), realAiken(emitted),
                List.of(gen, new JoustProcessor()));
        assertFalse(r.success());
        assertTrue(r.hasError("error[JSC1405]: t.aiken.L would be compiled by JuLC, but it uses [t.aiken.Counter2]"), r.errors().toString());
        assertTrue(r.hasError("error[JSC1405]: t.aiken.V would be compiled by JuLC, but it uses [t.aiken.Counter2 (through"
                + " t.aiken.V -> t.aiken.L -> t.aiken.Counter2)]"), r.errors().toString());
        // With JuLC on the path, in either order, the build fails too.
        for (boolean joustFirst : List.of(true, false)) {
            Path e2 = AikenTestSupport.tempDir("joust-aiken-emitted-");
            var g2 = new Generator(Map.of(1, Map.of("t.aiken.Counter2", AikenTestSupport.counter2(e2), "t.aiken.V", VALIDATOR_USING_L)));
            List<Processor> ps = joustFirst ? List.of(g2, new JoustProcessor(), new JulcAnnotationProcessor())
                    : List.of(g2, new JulcAnnotationProcessor(), new JoustProcessor());
            var j = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/L.java", LIBRARY_L)), realAiken(e2), ps);
            assertFalse(j.success(), (joustFirst ? "JOUST, JuLC: " : "JuLC, JOUST: ") + j.errors());
        }
    }
    @Test
    void aLibraryOfARoundJoustNeverSaw_andNothingUsesIt_isCaughtAfterAnalysis_inBothOrders() {
        // With JuLC first, round 1 (L only) is never shown to JOUST, and no validator leads to L: the check after analysis
        // catches it, as the round checks do when JOUST sees round 1. A real Aiken build, so that analysis runs.
        Path aiken = AikenTestSupport.aiken();
        for (boolean joustFirst : List.of(true, false)) {
            Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-"), work = AikenTestSupport.tempDir("joust-aiken-work-");
            var gen = new Generator(Map.of(1, Map.of("t.aiken.Counter2", AikenTestSupport.counter2(emitted))));
            List<Processor> ps = joustFirst ? List.of(gen, new JoustProcessor(), new JulcAnnotationProcessor())
                    : List.of(gen, new JulcAnnotationProcessor(), new JoustProcessor());
            var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/L.java", LIBRARY_L)),
                    List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work), ps);
            String which = joustFirst ? "JOUST, JuLC: " : "JuLC, JOUST: ";
            assertFalse(r.success(), which + "the build fails");
            assertTrue(r.hasError("error[JSC1405]: t.aiken.L would be compiled by JuLC, but it uses [t.aiken.Counter2]"), which + r.errors());
        }
    }

    // ------------------------------------------------------------------ D27: only a direct mark selects Aiken

    @Test
    void aMarkInsideAnOrdinaryAnnotationArray_isNotAMark() {
        String metadata = """
                package t.aiken;
                public @interface Metadata { org.julclang.state.api.OnchainBinding[] value(); }
                """;
        String java = AikenTestSupport.counter2Java(null).replace("\n@StateContract",
                "\n@Metadata({@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + SHA + "\")})\n@StateContract");
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java),
                AikenTestSupport.source("t/aiken/Metadata.java", metadata)), List.of());
        assertTrue(r.success(), r.errors().toString());
        String validator = assertExists(r.out().resolve("t/aiken/Counter2Validator.java"));
        assertTrue(validator.contains("@MultiValidator"), "not selected for Aiken: the JuLC validator");
    }

    static String assertExists(Path p) {
        assertTrue(Files.exists(p), p.toString());
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------ the build round: a late marked contract

    @Test
    void aMarkedContractThatAppearsAfterTheAikenBuild_isRefused() {
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-"), work = AikenTestSupport.tempDir("joust-aiken-work-");
        String counter2 = AikenTestSupport.counter2(emitted);
        String late = AikenTestSupport.fixture("single", emitted, b -> b);
        // Counter2 is queued in round 1 and built at the start of round 2; the generator writes Single in round 2.
        var gen = new Generator(Map.of(2, Map.of("t.aiken.Single", late)));
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", counter2)),
                List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work),
                List.of(gen, new JoustProcessor()));
        assertFalse(r.success());
        assertTrue(r.hasError("error[JSC1404]") && r.hasError("t.aiken.Single is annotated @OnchainBinding but first appeared in round 3,"
                + " after the Aiken validators were built (round 2)"), r.errors().toString());
        assertTrue(Files.exists(r.out().resolve("META-INF/plutus/Counter2Validator.plutus.json")), "Counter2 was built");
        assertFalse(Files.exists(r.out().resolve("META-INF/plutus/SingleValidator.plutus.json")), "Single was not");
    }

    // ------------------------------------------------------------------ #230 r7 D32: no attribution during the rounds

    static final String USES_LATE = """
            package t.aiken;
            import java.math.BigInteger;
            import org.julclang.stdlib.annotation.OnchainLibrary;
            @OnchainLibrary
            public class UsesLate {
                public static BigInteger test() {
                    var f = Late.foo();
                    return f;
                }
            }
            """;

    static final String LATE = """
            package t.aiken;
            import java.math.BigInteger;
            import org.julclang.stdlib.annotation.OnchainLibrary;
            @OnchainLibrary
            public class Late {
                public static BigInteger foo() { return BigInteger.ONE; }
            }
            """;

    @Test
    void aLocalInferredFromAGeneratedClass_compiles_withoutAndWithAMarkedContract() {
        // Codex's case: forcing attribution of UsesLate in round 1, before the generator's Late exists, crashed javac
        // (AssertionError: typecode ERROR). The check now runs only after analysis, and only when a mark is present.
        var plain = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/UsesLate.java", USES_LATE)), List.of(),
                List.of(new Generator(Map.of(1, Map.of("t.aiken.Late", LATE))), new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(plain.success(), "no marked type: " + plain.errors());
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var marked = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/UsesLate.java", USES_LATE),
                        AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(emitted))), realAiken(emitted),
                List.of(new Generator(Map.of(1, Map.of("t.aiken.Late", LATE))), new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(marked.success(), "a marked type in the compilation: " + marked.errors());
        assertTrue(Files.exists(marked.out().resolve("META-INF/plutus/Counter2Validator.plutus.json")), "Counter2 was built");
    }

    // ------------------------------------------------------------------ #230 r7 D33: final resolution; imports where used

    static final String APP_LIBRARY = """
            package app;
            import java.math.BigInteger;
            import org.julclang.stdlib.annotation.OnchainLibrary;
            import t.aiken.*;
            @OnchainLibrary
            public class AppLib {
                public static BigInteger f(Counter2.State s) { return BigInteger.ONE; }
            }
            """;

    static final String APP_COUNTER2 = """
            package app;
            import java.math.BigInteger;
            public class Counter2 {
                public record State(BigInteger n) {}
            }
            """;

    static final String SIBLING = """
            package app;
            import java.math.BigInteger;
            import org.julclang.stdlib.annotation.OnchainLibrary;
            import static t.aiken.Counter2.current;
            @OnchainLibrary
            public class Lone {
                public static BigInteger one() { return BigInteger.ONE; }
            }
            class OffChain {
                static BigInteger g(Object s) { return current((t.aiken.Counter2.State) s); }
            }
            """;

    @Test
    void aReferenceIsJudgedByItsFinalResolution_andAnImportWhereItIsUsed() {
        // app.AppLib's Counter2.State first resolves to the marked t.aiken.Counter2's (the on-demand import), then, once the
        // generator's app.Counter2 exists, to that one (same package first). And app.Lone's unit imports t.aiken.Counter2's
        // current statically, for its off-chain sibling only.
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(emitted)),
                        AikenTestSupport.source("app/AppLib.java", APP_LIBRARY), AikenTestSupport.source("app/Lone.java", SIBLING)),
                realAiken(emitted), List.of(new Generator(Map.of(1, Map.of("app.Counter2", APP_COUNTER2))), new JoustProcessor()));
        assertTrue(r.success(), r.errors().toString());
        assertTrue(jsc1405(r).isEmpty(), jsc1405(r).toString());
    }

    // ------------------------------------------------------------------ #230 r7 D34: a marked contract no round saw

    @Test
    void aMarkedContractWrittenWhileProcessingIsOver_isJsc1404() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String counter2 = AikenTestSupport.counter2(emitted);
        String plain = "package app;\npublic class Plain {}\n";
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("app/Plain.java", plain)), realAiken(emitted),
                List.of(new Generator(Map.of(-1, Map.of("t.aiken.Counter2", counter2))), new JoustProcessor()));
        assertFalse(r.success());
        assertTrue(r.hasError("error[JSC1404]: t.aiken.Counter2 is annotated @OnchainBinding but was never built by the Aiken backend"),
                r.errors().toString());
        assertFalse(Files.exists(r.out().resolve("META-INF/plutus/Counter2Validator.plutus.json")), "no script");
    }

    // ------------------------------------------------------------------ #230 r7 D35: method references

    static final String BRIDGE = """
            package t.aiken;
            public class Bridge {
                public static Counter2.State state() { return null; }
            }
            """;

    static final String REFS = """
            package u;
            import java.math.BigInteger;
            import java.util.function.Supplier;
            import org.julclang.stdlib.annotation.OnchainLibrary;
            import t.aiken.Bridge;
            @OnchainLibrary
            public class Refs {
                public static Supplier<BigInteger> count() { return Bridge.state()::count; }
            }
            """;

    @Test
    void aMethodReference_isResolvedToItsTarget() {
        // Nothing in Refs names Counter2: only the reference's target, Counter2.State's count, belongs to it.
        assertFalse(REFS.contains("Counter2"), REFS);
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(emitted)),
                AikenTestSupport.source("t/aiken/Bridge.java", BRIDGE), AikenTestSupport.source("u/Refs.java", REFS)), realAiken(emitted));
        assertFalse(r.success());
        assertTrue(r.hasError("error[JSC1405]: u.Refs would be compiled by JuLC, but it uses [t.aiken.Counter2]"), r.errors().toString());
    }

    // ------------------------------------------------------------------ #230 r7 D36, D52: a container's default value

    /**
     * #230 D52 (after r7 D36): a repeatable container whose default holds another type's {@code OnchainBinding} is not
     * JOUST's (julc-state-api's annotation is not repeatable, so a genuine mark is never inside one): Counter2 is generated
     * for JuLC with no JSC14xx. An ordinary annotation with such a default is no container either (D27).
     */
    @Test
    void aRepeatableContainersDefaultOfLookAlikes_isNotJousts() {
        String own = """
                package x;
                @java.lang.annotation.Repeatable(Marks.class)
                public @interface OnchainBinding {}
                """;
        String container = """
                package x;
                public @interface Marks { OnchainBinding[] value() default {@OnchainBinding}; }
                """;
        String java = AikenTestSupport.counter2Java(null).replace("\n@StateContract", "\n@x.Marks\n@StateContract");
        assertTrue(java.contains("@x.Marks\n@StateContract"), java);
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java),
                AikenTestSupport.source("x/OnchainBinding.java", own), AikenTestSupport.source("x/Marks.java", container)),
                List.of("-Ajoust.aiken.emitted=" + emitted, NO_COMPILER), List.of(new JoustProcessor()));
        assertTrue(r.success(), r.errors().toString());
        assertFalse(r.errors().stream().anyMatch(e -> e.contains("JSC14")), r.errors().toString());
        String metadata = """
                package x;
                public @interface Meta { org.julclang.state.api.OnchainBinding[] value() default {}; }
                """;
        var plain = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java",
                        AikenTestSupport.counter2Java(null).replace("\n@StateContract", "\n@x.Meta\n@StateContract")),
                AikenTestSupport.source("x/Meta.java", metadata)), List.of());
        assertTrue(plain.success(), plain.errors().toString());
    }

    // ------------------------------------------------------------------ #230 r7 D30: a nested type's mark

    @Test
    void aMarkOnANestedType_isJsc1405_whateverElseItIs() {
        for (String extra : List.of("", "@org.julclang.stdlib.annotation.OnchainLibrary\n    ", "@org.julclang.state.api.StateContract\n    ")) {
            String validator = """
                    package u;
                    import java.math.BigInteger;
                    import org.julclang.core.PlutusData;
                    import org.julclang.stdlib.annotation.Entrypoint;
                    import org.julclang.stdlib.annotation.SpendingValidator;
                    @SpendingValidator
                    public class NV {
                        %s@org.julclang.state.api.OnchainBinding(backend = "aiken", sha256 = "%s")
                        public record N(BigInteger n) {}
                        @Entrypoint public static boolean validate(N r, PlutusData c) { return r.n().signum() >= 0; }
                    }
                    """.formatted(extra, SHA);
            for (List<Processor> ps : List.of(List.<Processor>of(new JoustProcessor()), List.<Processor>of(new JoustProcessor(), new JulcAnnotationProcessor()))) {
                var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("u/NV.java", validator)), List.of(NO_COMPILER), ps);
                assertFalse(r.success(), extra + ps);
                assertTrue(r.hasError("error[JSC1405]: u.NV.N carries @OnchainBinding, which only a top-level @StateContract"),
                        extra + ps + r.errors());
            }
        }
    }
}
