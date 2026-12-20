package org.julclang.state.processor;

import org.julclang.processor.JulcAnnotationProcessor;
import org.junit.jupiter.api.Test;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 D3a (r9; #242 r4 C26, C27, C29): the Aiken mark is {@code @OnchainBinding(backend = "aiken", sha256 = ...)},
 * read through javac's model. It alone selects the Aiken backend; a malformed or repeated mark is refused; JuLC refuses
 * an annotated contract at every public entry point; the Javadoc no longer matters in either direction.
 */
class OnchainBindingTest {

    static final String NO_COMPILER = AikenBackendTest.NO_COMPILER;
    static final String SHA = "ab".repeat(32);

    static AikenTestSupport.Result compile(String java, String... options) {
        return AikenBackendTest.compileCounter2(java, options);
    }

    static String withMark(String annotation) {
        return AikenTestSupport.annotated(AikenTestSupport.counter2Java(null), annotation);
    }

    static String mark(String backend, String sha) {
        return "@OnchainBinding(backend = \"" + backend + "\", sha256 = \"" + sha + "\")";
    }

    // ------------------------------------------------------------------ JuLC refuses an annotated contract

    /** A host's processor that calls the public JuLC generation entry point for every @StateContract (as the toolchain). */
    static final class PublicGeneration extends AbstractProcessor {
        final List<String> generated = new ArrayList<>();

        @Override
        public Set<String> getSupportedAnnotationTypes() {
            return Set.of(ContractReader.STATE_CONTRACT);
        }

        @Override
        public SourceVersion getSupportedSourceVersion() {
            return SourceVersion.latestSupported();
        }

        @Override
        public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
            for (TypeElement a : annotations) {
                for (Element e : round.getElementsAnnotatedWith(a)) {
                    if (e instanceof TypeElement t) {
                        JoustGenerators.generate(processingEnv, t, new JoustGenerators.Options(false, true, false))
                                .ifPresent(g -> generated.add(g.validatorSource()));
                    }
                }
            }
            return false;
        }
    }

    static PublicGeneration publicGeneration(String java, AikenTestSupport.Result[] result) {
        var p = new PublicGeneration();
        result[0] = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java)), List.of(), List.of(p));
        return p;
    }

    @Test
    void thePublicJulcGeneration_refusesAnAnnotatedContract_wellFormedOrNot() {
        // Codex C29: JoustGenerators.generate(env, type, options) is the toolchain's entry point.
        for (String java : List.of(AikenTestSupport.counter2Java(SHA), withMark(mark("aiken", "AB".repeat(32))),
                withMark(mark("julc", SHA)))) {
            var r = new AikenTestSupport.Result[1];
            var p = publicGeneration(java, r);
            assertTrue(r[0].hasError("error[JSC1405]") && r[0].hasError("is annotated @OnchainBinding"), r[0].errors().toString());
            assertTrue(p.generated.isEmpty(), "no JuLC validator: " + p.generated);
        }
        // The unannotated contract is generated as always.
        var r = new AikenTestSupport.Result[1];
        var p = publicGeneration(AikenTestSupport.counter2Java(null), r);
        assertTrue(r[0].success(), r[0].errors().toString());
        assertEquals(1, p.generated.size());
        assertTrue(p.generated.get(0).contains("@MultiValidator"));
    }

    @Test
    void anAnnotatedContract_inAJulcBuild_isRefused_withJulcsProcessorOnThePath() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java)),
                List.of("-Ajoust.onchain=julc", "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("chose -Ajoust.onchain=julc"), r.errors().toString());
        assertFalse(Files.exists(r.out().resolve("META-INF/plutus/Counter2Validator.plutus.json")), "no JuLC script");
    }

    // ------------------------------------------------------------------ a malformed or repeated mark

    @Test
    void aMalformedDigest_isRefused() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String good = "0123456789abcdef".repeat(4);
        for (String sha : List.of(good.substring(1), good + "0", good.toUpperCase(), "A" + good.substring(1), good + "x",
                good + " ", " " + good, good + "\\u200b", good + "-extra", "", "&#120;" + good.substring(6))) {
            var r = compile(withMark(mark("aiken", sha)), "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
            assertTrue(r.hasError("error[JSC1405]") && r.hasError("not a SHA-256 of exactly 64 lower-case hex characters"),
                    sha + ": " + r.errors());
        }
    }

    @Test
    void anotherBackend_isRefused() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        for (String backend : List.of("julc", "Aiken", "aiken ", "", "aiken\\u200b")) {
            var r = compile(withMark(mark(backend, SHA)), "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
            assertTrue(r.hasError("error[JSC1405]") && r.hasError("names the backend"), backend + ": " + r.errors());
        }
    }

    @Test
    void aRepeatedMark_isRefused() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = withMark(mark("aiken", SHA) + "\n" + mark("aiken", "cd".repeat(32)));
        var r = compile(java, "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertFalse(r.success(), "javac refuses a second non-repeatable annotation, and the processor counts it: " + r.errors());
        assertFalse(Files.exists(r.out().resolve("META-INF/plutus/Counter2Validator.plutus.json")));
    }

    @Test
    void anotherAnnotationNamedOnchainBinding_isRefused_notIgnored() {
        String own = """
                package t.x;
                public @interface OnchainBinding { String backend(); String sha256(); }
                """;
        String java = AikenTestSupport.counter2Java(null).replace("\n@StateContract",
                "\n@t.x.OnchainBinding(backend = \"aiken\", sha256 = \"" + SHA + "\")\n@StateContract");
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java),
                AikenTestSupport.source("t/x/OnchainBinding.java", own)), List.of("-Ajoust.aiken.emitted=" + emitted, NO_COMPILER));
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("not org.julclang.state.api.OnchainBinding"), r.errors().toString());
    }

    @Test
    void aStaleDigest_isRefused() {
        // The digest of an earlier binding: the binding file changed since the Java was generated.
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted);
        AikenTestSupport.counter2(emitted, b -> b.replace("\"function\": \"reset\"", "\"function\": \"reset2\""));
        var r = compile(java, "-Ajoust.aiken.emitted=" + emitted, NO_COMPILER);
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("stale output of an earlier generateJsc"), r.errors().toString());
    }

    // ------------------------------------------------------------------ the Javadoc does not matter

    static String withoutJavadoc(String java) {
        int a = java.indexOf("/**"), b = java.indexOf("*/", a);
        return java.substring(0, a) + java.substring(b + 2);
    }

    @Test
    void anAnnotatedContract_withNoJavadocAtAll_buildsWithAiken() throws Exception {
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-"), work = AikenTestSupport.tempDir("joust-aiken-work-");
        String java = withoutJavadoc(AikenTestSupport.counter2(emitted));
        assertFalse(java.contains("/**") || java.contains("GENERATED"), java);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java)),
                List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        assertTrue(r.success(), r.errors().toString());
        assertTrue(Files.exists(r.out().resolve("META-INF/plutus/Counter2Validator.plutus.json")), "the Aiken script");
        assertTrue(Files.readString(r.out().resolve("META-INF/joust/onchain/t.aiken.Counter2.json")).contains("\"aiken\""));
        assertFalse(Files.readString(r.out().resolve("t/aiken/Counter2Validator.java")).contains("@MultiValidator"), "the holder");
    }

    @Test
    void theOldJavadocMarker_withoutTheAnnotation_selectsNothing() throws Exception {
        // The r2-r8 marker text, verbatim, in the Javadoc of an unannotated contract: a JuLC contract, as any other.
        String java = AikenTestSupport.counter2Java(null).replace(" * GENERATED from",
                " * Built with the Aiken on-chain backend (ADR-0026 D3a), binding sha256: " + SHA + "\n * GENERATED from");
        var r = compile(java);
        assertTrue(r.success(), r.errors().toString());
        assertTrue(Files.readString(r.out().resolve("t/aiken/Counter2Validator.java")).contains("@MultiValidator"), "the JuLC validator");
    }

    static final String HELPER = """
            package t;
            import java.math.BigInteger;
            import org.julclang.state.api.OnchainBinding;
            import org.julclang.stdlib.annotation.OnchainLibrary;
            @OnchainLibrary
            @OnchainBinding(backend = "aiken", sha256 = "%s")
            public class Helper {
                public static BigInteger one() { return BigInteger.ONE; }
            }
            """.formatted(SHA);

    static final String JULC_CONTRACT = """
            package t;
            import java.math.BigInteger;
            import org.julclang.core.types.JulcList;
            import org.julclang.state.api.Action;
            import org.julclang.state.api.Ctx;
            import org.julclang.state.api.Destroy;
            import org.julclang.state.api.Init;
            import org.julclang.state.api.Payout;
            import org.julclang.state.api.Payouts;
            import org.julclang.state.api.StateContract;
            import org.julclang.state.api.View;
            import t.Helper;
            @StateContract
            public class C {
                public record S(BigInteger n, byte[] owner) {}
                @Init public static S init(Ctx ctx) { return new S(BigInteger.ZERO, ctx.caller()); }
                @Action public static S bump(S s, BigInteger by) { return new S(s.n().add(by).add(Helper.one()), s.owner()); }
                @Destroy public static JulcList<Payout> close(S s, Ctx ctx) { return Payouts.of(s.owner(), ctx.balance()); }
                @View public static BigInteger n(S s) { return s.n(); }
            }
            """;

    @Test
    void julcsFrontEnd_resolvesTheAnnotation_onAnOnchainClass() throws Exception {
        // The annotation ships as a JuLC library source (index.txt), so JuLC's frontend resolves it on a class it compiles:
        // a JuLC contract calls an @OnchainLibrary class that carries it (JuLC reads a @StateContract exactly as an
        // @OnchainLibrary), in one compilation with an annotated Aiken contract, both processors on the path.
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-"), work = AikenTestSupport.tempDir("joust-aiken-work-");
        String java = AikenTestSupport.counter2(emitted);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java),
                        AikenTestSupport.source("t/C.java", JULC_CONTRACT), AikenTestSupport.source("t/Helper.java", HELPER)),
                List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        assertTrue(Files.exists(r.out().resolve("META-INF/plutus/Counter2Validator.plutus.json")), "Counter2's Aiken script");
        try (var s = Files.walk(r.out())) {
            assertTrue(s.anyMatch(f -> f.getFileName().toString().endsWith("CValidator.plutus.json")), "C's JuLC script");
        }
    }
}
