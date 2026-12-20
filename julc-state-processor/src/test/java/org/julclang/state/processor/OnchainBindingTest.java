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
        return "@org.julclang.state.api.OnchainBinding(backend = \"" + backend + "\", sha256 = \"" + sha + "\")";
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

    /**
     * #230 final pass V203: a look-alike annotation simple-named {@code OnchainBinding} counts only on a
     * {@code @StateContract}, where it would read as selecting the backend (refused, as above, in a build without the Aiken
     * backend too). On any other class (a plain class, its nested record, a class beside the contract) it is not JOUST's,
     * and a build without the Aiken backend sees no new diagnostic. (On a class JuLC compiles, JuLC itself refuses an
     * annotation it cannot see, as it does any.)
     */
    @Test
    void aLookAlikeOnchainBinding_countsOnlyOnAStateContract() {
        String own = """
                package t.x;
                public @interface OnchainBinding { String backend(); String sha256(); }
                """;
        String look = "@t.x.OnchainBinding(backend = \"aiken\", sha256 = \"" + SHA + "\")\n";
        String plain = "package t;\n" + look + "public class Plain {\n    " + look + "    public record N(int n) {}\n}\n"
                + look + "class Beside {}\n";
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/C.java", JULC_CONTRACT), AikenTestSupport.source("t/Helper.java", PLAIN_HELPER),
                AikenTestSupport.source("t/Plain.java", plain), AikenTestSupport.source("t/x/OnchainBinding.java", own)),
                List.of(), List.of(new JoustProcessor(), new org.julclang.processor.JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        assertFalse(r.errors().stream().anyMatch(e -> e.contains("JSC14")) || r.warnings().stream().anyMatch(w -> w.contains("JSC14")),
                r.errors() + " " + r.warnings());
        // On the @StateContract itself it is refused, with no Aiken option given.
        var onContract = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/C.java", JULC_CONTRACT.replace("@StateContract\n", look + "@StateContract\n")),
                AikenTestSupport.source("t/Helper.java", PLAIN_HELPER), AikenTestSupport.source("t/x/OnchainBinding.java", own)),
                List.of(), List.of(new JoustProcessor(), new org.julclang.processor.JulcAnnotationProcessor()));
        assertTrue(onContract.hasError("error[JSC1405]") && onContract.hasError("of t.C is \"t.x.OnchainBinding\", not org.julclang.state.api.OnchainBinding"),
                onContract.errors().toString());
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

    /** {@link #HELPER} without its mark: an ordinary on-chain library. */
    static final String PLAIN_HELPER = HELPER.replace("import org.julclang.state.api.OnchainBinding;\n", "")
            .replace("@OnchainBinding(backend = \"aiken\", sha256 = \"" + SHA + "\")\n", "");

    @Test
    void aMixedBuild_aJulcContractBesideAnAikenOne_buildsBoth() throws Exception {
        // A JuLC contract calling an ordinary on-chain library, in one compilation with an annotated Aiken contract, both
        // processors on the path: each contract gets its own backend's script.
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-"), work = AikenTestSupport.tempDir("joust-aiken-work-");
        String java = AikenTestSupport.counter2(emitted);
        assertFalse(PLAIN_HELPER.contains("OnchainBinding"), PLAIN_HELPER);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java),
                        AikenTestSupport.source("t/C.java", JULC_CONTRACT), AikenTestSupport.source("t/Helper.java", PLAIN_HELPER)),
                List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work),
                List.of(new JoustProcessor(), new JulcAnnotationProcessor()));
        assertTrue(r.success(), r.errors().toString());
        assertTrue(Files.exists(r.out().resolve("META-INF/plutus/Counter2Validator.plutus.json")), "Counter2's Aiken script");
        try (var s = Files.walk(r.out())) {
            assertTrue(s.anyMatch(f -> f.getFileName().toString().endsWith("CValidator.plutus.json")), "C's JuLC script");
        }
    }

    @Test
    void aMarkOnALibrary_isJsc1405_inBothProcessorOrders() {
        // #230 r6 D23: only a top-level @StateContract may carry the mark; a marked library is still a class JuLC compiles.
        // The refusal is read from the annotations during the rounds, so the build fails there (before analysis).
        for (boolean joustFirst : List.of(true, false)) {
            var processors = joustFirst ? List.<javax.annotation.processing.Processor>of(new JoustProcessor(), new JulcAnnotationProcessor())
                    : List.<javax.annotation.processing.Processor>of(new JulcAnnotationProcessor(), new JoustProcessor());
            var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/C.java", JULC_CONTRACT), AikenTestSupport.source("t/Helper.java", HELPER)),
                    List.of(NO_COMPILER), processors);
            assertFalse(r.success());
            assertTrue(r.hasError("error[JSC1405]: t.Helper carries @OnchainBinding, which only a top-level @StateContract"),
                    (joustFirst ? "JOUST, JuLC: " : "JuLC, JOUST: ") + r.errors());
        }
    }

    // ------------------------------------------------------------------ #230 r5 D16: no JuLC class refers to a marked contract

    /** Counter2's JuLC validator, generated from its unmarked lowering: what a stale build directory would still hold. */
    static String staleValidator() {
        var ir = AikenTestSupport.ir("t/aiken/Counter2.java", AikenTestSupport.counter2Java(null));
        return org.julclang.state.processor.gen.ValidatorGenerator.generate(ir);
    }

    /** The options of a real Aiken build (the compile-side check runs after analysis, which a failed build never reaches). */
    static List<String> realAiken(Path emitted) {
        return List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + AikenTestSupport.aiken(),
                "-Ajoust.aiken.work=" + AikenTestSupport.tempDir("joust-aiken-work-"));
    }

    @Test
    void aStaleJulcValidator_besideTheAikenLoweredContract_failsTheBuild_inBothProcessorOrders() {
        // The stale Counter2Validator.java clashes with the holder JOUST writes under that name, so the build fails while
        // processing (before the check after analysis); with JuLC on the path it fails there too. Never a JuLC script for it.
        String stale = staleValidator();
        assertTrue(stale.contains("@MultiValidator") && stale.contains("Counter2"), stale);
        for (boolean joustFirst : List.of(true, false)) {
            Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
            String java = AikenTestSupport.counter2(emitted);
            var processors = joustFirst ? List.of(new JoustProcessor(), new JulcAnnotationProcessor())
                    : List.of(new JulcAnnotationProcessor(), new JoustProcessor());
            var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java),
                    AikenTestSupport.source("t/aiken/Counter2Validator.java", stale)), realAiken(emitted), processors);
            String which = joustFirst ? "JOUST, JuLC: " : "JuLC, JOUST: ";
            assertFalse(r.success(), which + "the build fails");
            assertTrue(r.errors().stream().anyMatch(e -> e.contains("Counter2Validator")), which + r.errors());
        }
    }

    @Test
    void aHandWrittenValidatorOrLibrary_referringToAMarkedContract_isJsc1405_anUnrelatedOneIsNot() {
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        String java = AikenTestSupport.counter2(emitted);
        String validator = """
                package u;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.SpendingValidator;
                import org.julclang.stdlib.annotation.Entrypoint;
                import t.aiken.Counter2;
                @SpendingValidator
                public class V {
                    @Entrypoint public static boolean validate(BigInteger r, BigInteger c) { return true; }
                    static BigInteger count(Counter2.State s) { return s.count(); }
                }
                """;
        String library = """
                package t.aiken;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.OnchainLibrary;
                @OnchainLibrary
                public class L {
                    public static BigInteger count(t.aiken.Counter2.State s) { return s.count(); }
                }
                """;
        String unrelated = """
                package u;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.OnchainLibrary;
                @OnchainLibrary
                public class Other {
                    public static BigInteger one() { return BigInteger.ONE; }
                }
                """;
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", java),
                AikenTestSupport.source("u/V.java", validator), AikenTestSupport.source("t/aiken/L.java", library),
                AikenTestSupport.source("u/Other.java", unrelated)), realAiken(emitted));
        assertFalse(r.success());
        assertTrue(r.hasError("error[JSC1405]: u.V would be compiled by JuLC"), r.errors().toString());
        assertTrue(r.hasError("error[JSC1405]: t.aiken.L would be compiled by JuLC"), r.errors().toString());
        assertFalse(r.hasError("u.Other"), r.errors().toString());
    }

    // ------------------------------------------------------------------ #230 r5 D17: only from source

    @Test
    void aContractReadFromAClassFile_isJsc1405_atBothGenerationBoundaries() throws Exception {
        // Codex's flow: the Aiken-lowered Counter2 compiled with -proc:none, then its class file processed with -proc:only.
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var compiled = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", AikenTestSupport.counter2(emitted))),
                List.of(), List.of());
        assertTrue(compiled.success(), compiled.errors().toString());
        var gen = new PublicGeneration();
        for (var processors : List.of(List.<javax.annotation.processing.Processor>of(new JoustProcessor()), List.<javax.annotation.processing.Processor>of(gen))) {
            var diags = new javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>();
            Path out = AikenTestSupport.tempDir("joust-binary-out-");
            var task = javax.tools.ToolProvider.getSystemJavaCompiler().getTask(null, null, diags, List.of("-proc:only", "-d", out.toString(),
                    "-s", out.toString(), "-classpath", compiled.out() + java.io.File.pathSeparator + System.getProperty("java.class.path"),
                    "-Ajoust.onchain=julc"), List.of("t.aiken.Counter2"), null);
            task.setProcessors(processors);
            task.call();
            var errors = diags.getDiagnostics().stream().filter(d -> d.getKind() == javax.tools.Diagnostic.Kind.ERROR).map(d -> d.getMessage(null)).toList();
            assertTrue(errors.stream().anyMatch(e -> e.contains("error[JSC1405]") && e.contains("was read from a class file")), errors.toString());
            assertFalse(Files.exists(out.resolve("t/aiken/Counter2Validator.java")), "no validator generated from a class file");
        }
        assertTrue(gen.generated.isEmpty(), "the public generation generated nothing");
    }

    // ------------------------------------------------------------------ #230 r5 D19: any contract name

    @Test
    void aContractNamedOnchainBinding_buildsWithAiken() throws Exception {
        // The mark is written fully qualified with no import, so the contract name OnchainBinding stays legal.
        Path aiken = AikenTestSupport.aiken();
        String jsc = Files.readString(Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Counter2.jsc"))
                .replace("Counter2", "OnchainBinding");
        var lowered = org.julclang.state.dsl.v2.JscV2.lowerAiken(jsc, "OnchainBinding.jsc");
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-"), work = AikenTestSupport.tempDir("joust-aiken-work-");
        AikenTestSupport.write(emitted.resolve(lowered.typesPath()), lowered.typesAk());
        AikenTestSupport.write(emitted.resolve(lowered.transitionsPath()), lowered.transitionsAk());
        AikenTestSupport.write(emitted.resolve(lowered.bindingPath()), lowered.bindingJson());
        String java = lowered.lowered().java();
        assertTrue(java.contains("public class OnchainBinding") && !java.contains("import org.julclang.state.api.OnchainBinding"), java);
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source(lowered.lowered().javaPath(), java)),
                List.of("-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        assertTrue(r.success(), r.errors().toString());
        assertTrue(Files.exists(r.out().resolve("META-INF/plutus/OnchainBindingValidator.plutus.json")), "its Aiken script");
    }

    // ------------------------------------------------------------------ #230 r6 D28: names that would shadow the mark

    static final Path COUNTER2_JSC = Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Counter2.jsc");

    static String counter2As(String pkg, String name) throws Exception {
        return Files.readString(COUNTER2_JSC).replace("package org.julclang.state.examples.dsl", "package " + pkg).replace("Counter2", name);
    }

    /** javac without annotation processing over {@code java} (at {@code path}): its errors. */
    static List<String> javacErrors(String path, String java) {
        var diags = new javax.tools.DiagnosticCollector<javax.tools.JavaFileObject>();
        Path out = AikenTestSupport.tempDir("joust-shadow-out-");
        javax.tools.ToolProvider.getSystemJavaCompiler().getTask(null, null, diags, List.of("-proc:none", "-d", out.toString(),
                "-classpath", System.getProperty("java.class.path")), null, List.of(AikenTestSupport.source(path, java))).call();
        return diags.getDiagnostics().stream().filter(d -> d.getKind() == javax.tools.Diagnostic.Kind.ERROR).map(d -> d.getMessage(null)).toList();
    }

    @Test
    void aContractThatWouldShadowTheMark_isRefusedByTheGate_becauseItsMarkedJavaCannotCompile() throws Exception {
        // The Aiken lowering of an accepted name compiles with its mark; the same Java renamed to a shadowing name does not
        // (javac resolves `org` in `@org.julclang...` to the class), which is why the gate refuses those names (D28).
        for (String[] ok : new String[][] {{"ex", "orgs"}, {"org.foo", "Counter2"}, {"org.julclang", "Api"}, {"x.org", "state"}}) {
            var lowered = org.julclang.state.dsl.v2.JscV2.lowerAiken(counter2As(ok[0], ok[1]), ok[1] + ".jsc");
            String java = lowered.lowered().java();
            assertTrue(java.contains("@org.julclang.state.api.OnchainBinding("), java);
            assertEquals(List.of(), javacErrors(lowered.lowered().javaPath(), java), ok[0] + "." + ok[1]);
        }
        var accepted = org.julclang.state.dsl.v2.JscV2.lowerAiken(counter2As("x", "Counter2"), "Counter2.jsc").lowered().java();
        for (String[] bad : new String[][] {{"x", "org"}, {"org", "julclang"}, {"org.julclang", "state"}, {"org.julclang.state", "api"},
                {"org.julclang.state.api", "OnchainBinding"}}) {
            String marked = accepted.replace("package x;", "package " + bad[0] + ";").replace("Counter2", bad[1]);
            String path = bad[0].replace('.', '/') + "/" + bad[1] + ".java";
            assertFalse(javacErrors(path, marked).isEmpty(), "the marked Java of " + bad[0] + "." + bad[1] + " does not compile");
            var e = org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                    () -> org.julclang.state.dsl.v2.JscV2.lowerAiken(counter2As(bad[0], bad[1]), bad[1] + ".jsc"));
            assertTrue(String.valueOf(e.getMessage()).contains("cannot be built by the Aiken backend"), String.valueOf(e.getMessage()));
            var julc = org.julclang.state.dsl.v2.JscV2.lower(counter2As(bad[0], bad[1]), bad[1] + ".jsc");
            // A class named like one of the API's packages clashes with it under JuLC too (the gate then offers only renaming).
            boolean apiPackage = List.of("org.julclang", "org.julclang.state", "org.julclang.state.api").contains(bad[0] + "." + bad[1]);
            assertEquals(apiPackage, !javacErrors(julc.javaPath(), julc.java()).isEmpty(), "the JuLC lowering of " + bad[0] + "." + bad[1]);
            assertEquals(apiPackage, e.getMessage().contains("would also clash with the package"), e.getMessage());
        }
    }

    // ------------------------------------------------------------------ #230 r5 D21: repeatable containers

    @Test
    void marksInsideARepeatableContainer_areCounted() {
        String own = """
                package x;
                @java.lang.annotation.Repeatable(Marks.class)
                public @interface OnchainBinding { String backend(); String sha256(); }
                """;
        String container = """
                package x;
                public @interface Marks { OnchainBinding[] value(); }
                """;
        String java = AikenTestSupport.counter2Java(null).replace("\n@StateContract",
                "\n@x.OnchainBinding(backend = \"aiken\", sha256 = \"" + SHA + "\")\n@x.OnchainBinding(backend = \"aiken\", sha256 = \""
                        + SHA + "\")\n@StateContract");
        var sources = List.of(AikenTestSupport.source("t/aiken/Counter2.java", java), AikenTestSupport.source("x/OnchainBinding.java", own),
                AikenTestSupport.source("x/Marks.java", container));
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-");
        var r = AikenTestSupport.compile(sources, List.of("-Ajoust.aiken.emitted=" + emitted, NO_COMPILER));
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("is inside the repeatable container @\"x.Marks\""), r.errors().toString());
        var gen = new PublicGeneration();
        var p = AikenTestSupport.compile(sources, List.of(), List.of(gen));
        assertTrue(p.hasError("error[JSC1405]") && p.hasError("is annotated @OnchainBinding"), p.errors().toString());
        assertTrue(gen.generated.isEmpty());
    }
}
