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
    void aMarkedValidator_isRefusedForItsMark_andForWhatItUses_inBothOrders() {
        for (var ps : bothOrders()) {
            Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
            var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(emitted)),
                    AikenTestSupport.source("t/aiken/W.java", MARKED_VALIDATOR)), List.of("-Ajoust.aiken.emitted=" + emitted, NO_COMPILER), ps);
            assertFalse(r.success());
            assertTrue(r.hasError("error[JSC1405]: t.aiken.W carries @OnchainBinding, which only a @StateContract"), order(ps) + r.errors());
            assertTrue(r.hasError("error[JSC1405]: t.aiken.W would be compiled by JuLC, but it uses [t.aiken.Counter2]"), order(ps) + r.errors());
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
    void aStaticMethodImport_namedAfterTheContract_doesNotHideIt_inBothOrders() {
        for (var ps : bothOrders()) {
            Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
            var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(emitted)),
                    AikenTestSupport.source("other/Names.java", NAMES), AikenTestSupport.source("t/aiken/V.java", STATIC_IMPORT_VALIDATOR)),
                    List.of("-Ajoust.aiken.emitted=" + emitted, NO_COMPILER), ps);
            assertTrue(r.hasError("error[JSC1405]: t.aiken.V would be compiled by JuLC, but it uses [t.aiken.Counter2]"), order(ps) + r.errors());
            assertFalse(r.hasError("other.Names would be compiled"), order(ps) + r.errors());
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
        var r = AikenTestSupport.compile(sources, List.of("-Ajoust.aiken.emitted=" + emitted, NO_COMPILER));
        assertTrue(r.hasError("JSC1401"), "the build reached the Aiken stage: " + r.errors());
        assertTrue(jsc1405(r).isEmpty(), jsc1405(r).toString());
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
            for (var e : byRound.getOrDefault(round, Map.of()).entrySet()) {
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
    void aLibraryOfAnEarlierRound_isCaughtThroughTheValidatorUsingIt_inBothOrders() {
        // Round 1: L only (with JuLC first, JuLC claims @OnchainLibrary and JOUST is not called). Round 2: the generator's
        // Aiken-lowered Counter2 and a validator that calls L, which calls Counter2.
        for (boolean joustFirst : List.of(true, false)) {
            Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
            String counter2 = AikenTestSupport.counter2(emitted);
            var gen = new Generator(Map.of(1, Map.of("t.aiken.Counter2", counter2, "t.aiken.V", VALIDATOR_USING_L)));
            List<Processor> ps = joustFirst ? List.of(gen, new JoustProcessor(), new JulcAnnotationProcessor())
                    : List.of(gen, new JulcAnnotationProcessor(), new JoustProcessor());
            var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/L.java", LIBRARY_L)),
                    List.of("-Ajoust.aiken.emitted=" + emitted, NO_COMPILER), ps);
            assertFalse(r.success());
            String which = joustFirst ? "JOUST, JuLC: " : "JuLC, JOUST: ";
            assertTrue(jsc1405(r).stream().anyMatch(e -> e.contains("t.aiken.L") && e.contains("t.aiken.Counter2")), which + r.errors());
            assertTrue(r.hasError("error[JSC1405]: t.aiken.V would be compiled by JuLC, but it uses [t.aiken.Counter2 (through"
                    + " t.aiken.V -> t.aiken.L -> t.aiken.Counter2)]"), which + r.errors());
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
}
