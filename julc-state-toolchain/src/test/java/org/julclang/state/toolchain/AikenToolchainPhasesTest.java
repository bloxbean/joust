package org.julclang.state.toolchain;

import com.bloxbean.cardano.client.crypto.Blake2bUtil;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.dsl.JscMain;
import org.julclang.state.processor.AikenContracts;
import org.julclang.state.processor.ContractKey;
import org.julclang.state.dsl.v2.JscV2;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 M2c: the toolchain's builds refuse what the processor refuses, and phase two attaches only what was compiled
 * from phase one's own project (reviews r1 and r2 on #242):
 * <ul>
 *   <li>C1/R3: dsl-generated Java given to {@link AikenToolchain#build} as a {@code .java} file, marked or not, is refused
 *   (JSC1405) and never built with JuLC;</li>
 *   <li>C11/R14: Aiken-marked Java given to the JuLC build ({@link Toolchain#build}), by default or under
 *   {@code onchain = julc}, is refused (JSC1405);</li>
 *   <li>C15: only the contract's own documentation decides (a comment elsewhere, a string literal or another
 *   declaration's Javadoc does not);</li>
 *   <li>C8/R9, C12/R13: {@link AikenToolchain#attachScripts} takes only a {@link AikenToolchain.Compiled} and refuses
 *   one of another project or trace level (JSC1404); a compiled result is captured once, so a directory reused later
 *   changes nothing;</li>
 *   <li>C14: the committed ABI manifests are checked as generateJsc checks them (JSC0003, JSC0002), on both paths;</li>
 *   <li>R5: a script over the runtime's limit is warned (JSC9015), measured on the Aiken script.</li>
 *   <li>Round r3: C18 (phase one's result is its own and immutable), C19 (a reflowed marker or provenance line is still
 *   one), C20 (the compiler reads a fresh snapshot; the blueprint is captured once and its digest checked at attach), C21
 *   (exactly one well-formed marker), C22 (ABI paths with either separator), C23 (nested contracts are refused), C24
 *   (javac's own association of a comment with the declaration).</li>
 * </ul>
 */
class AikenToolchainPhasesTest {

    static final String PKG = "org/julclang/state/examples/dsl/";
    static final Path EXAMPLES = Path.of("../examples/dsl/src/main/jsc/" + PKG);

    /** Counter2's {@code .jsc} file and its committed ABI manifest. */
    static Map<String, String> counter2() throws Exception {
        return Map.of(PKG + "Counter2.jsc", Files.readString(EXAMPLES.resolve("Counter2.jsc")),
                PKG + "Counter2.abi.json", Files.readString(EXAMPLES.resolve("Counter2.abi.json")));
    }

    static AikenCompiler compiler() {
        AikenCompiler c = AikenTestCompiler.find();
        assumeTrue(c != null, "Aiken " + AikenPins.COMPILER_VERSION + " is not available: " + AikenTestCompiler.missing());
        return c;
    }

    /** Asserts {@code built} is refused with JSC1405 naming {@code fragment}, and prepared nothing. */
    static void assertRefused(AikenToolchain.Built built, String fragment) {
        assertFalse(built.ok(), built.result().diagnostics().toString());
        assertTrue(built.pending().isEmpty(), "nothing waits for an Aiken script");
        assertNull(built.project());
        assertRefused(built.result(), fragment);
    }

    static void assertRefused(Toolchain.Result r, String fragment) {
        assertFalse(r.ok(), r.diagnostics().toString());
        var d = r.diagnostics().stream().filter(x -> "JSC1405".equals(x.code())).findFirst()
                .orElseThrow(() -> new AssertionError("no JSC1405: " + r.diagnostics()));
        assertEquals(Toolchain.Severity.ERROR, d.severity());
        assertTrue(d.message().contains(fragment), d.message());
        assertTrue(d.message().contains("org.julclang.state.examples.dsl.Counter2"), d.message());
        for (Toolchain.Contract c : r.contracts()) assertEquals("", c.scriptCborHex(), c.name() + ": no script for a refused contract");
    }

    /** The Java generateJsc writes for Counter2 under {@code aiken} (marked) or {@code julc} (provenance only). */
    static Toolchain.Generated lowered(boolean aiken) throws Exception {
        Toolchain.Result r = aiken ? AikenToolchain.build(counter2(), Map.of()).result() : Toolchain.build(counter2(), Map.of());
        assertTrue(r.ok(), r.diagnostics().toString());
        return r.generated().stream().filter(x -> x.javaFile().endsWith("Counter2.java")).findFirst().orElseThrow();
    }

    /**
     * #254 C140: the Aiken build's transition programs (D2, D3: the runtime runs them, whatever compiled the validator) are
     * the JuLC build's, program for program. JuLC admits no {@code @OnchainBinding} (JULC0085), so the transition compile is
     * given each verified contract without its mark; a transition that does not compile is an error under aiken, never a
     * warning with an empty map.
     */
    @Test
    void theTransitionPrograms_areTheJulcBuilds() throws Exception {
        Toolchain.Result aiken = AikenToolchain.build(counter2AndVault(), Map.of()).result();
        var plain = new java.util.HashMap<String, String>();
        counter2AndVault().forEach((p, t) -> {
            if (!p.endsWith(".abi.json")) plain.put(p, t);
        });
        Toolchain.Result julc = Toolchain.build(plain, Map.of());
        assertTrue(aiken.ok(), aiken.diagnostics().toString());
        assertTrue(julc.ok(), julc.diagnostics().toString());
        assertTrue(aiken.diagnostics().stream().noneMatch(d -> d.message().contains("not compiled")), aiken.diagnostics().toString());
        assertEquals(2, julc.contracts().size());
        for (Toolchain.Contract j : julc.contracts()) {
            Toolchain.Contract a = aiken.contracts().stream().filter(x -> x.name().equals(j.name())).findFirst().orElseThrow();
            assertFalse(j.transitions().isEmpty(), j.name());
            assertEquals(j.transitions(), a.transitions(), j.name() + ": the transition programs");
        }
        // The validator's own compile is not given the stripped source: a generated contract is still marked in the result.
        assertTrue(aiken.generated().stream().filter(g -> g.javaFile().endsWith("Counter2.java")).findFirst().orElseThrow().java()
                .contains(MARK));
    }

    /**
     * #254 C140: a transition that does not compile under aiken fails the build with an error (here: the transition compile
     * given the marked source, as before the fix), where JuLC's build warns.
     */
    @Test
    void aTransitionThatDoesNotCompile_isAnErrorUnderAiken() throws Exception {
        var aiken = new AikenToolchain.AikenOnchain();
        Toolchain.Onchain unstripped = new Toolchain.Onchain() {
            @Override
            public org.julclang.state.dsl.JscMain.Lowered lower(String text, String base, String id, org.julclang.state.dsl.v2.JscModules modules,
                                                                org.julclang.state.dsl.v2.JavaLibraries javaLibraries) {
                return aiken.lower(text, base, id, modules, javaLibraries);
            }

            @Override
            public java.util.Optional<org.julclang.state.processor.JoustGenerators.Generated> generate(
                    AttributedEnvironment env, javax.lang.model.element.TypeElement type,
                    org.julclang.state.processor.JoustGenerators.Options options) {
                return aiken.generate(env, type, options);
            }

            @Override
            public boolean julcValidator(org.julclang.state.processor.JoustGenerators.Generated g) {
                return aiken.julcValidator(g);
            }

            @Override
            public void pending(org.julclang.state.processor.JoustGenerators.Generated g, java.util.function.BiFunction<String, String, String> m) {
                aiken.pending(g, m);
            }

            @Override
            public boolean buildsMarked() {
                return true;
            }

            @Override
            public boolean requiresPrograms() {
                return aiken.requiresPrograms();
            }
        };
        var sources = new java.util.HashMap<String, String>();
        counter2().forEach((p, t) -> {
            if (!p.endsWith(".abi.json")) sources.put(p, t);
        });
        Toolchain.Result r = Toolchain.build(sources, Map.of(Toolchain.ONCHAIN, "aiken"), Map.of(), Map.of(), null, unstripped);
        assertFalse(r.ok(), r.diagnostics().toString());
        var d = r.diagnostics().stream().filter(x -> x.message().contains("not compiled")).findFirst().orElseThrow(() -> new AssertionError(r.diagnostics().toString()));
        assertEquals(Toolchain.Severity.ERROR, d.severity());
    }

    /** #254 C140: only a verified mark, exactly as the lowering wrote it, is removed for the transition compile. */
    @Test
    void theMark_isRemovedForTheTransitionCompile_onlyAsVerified() {
        var onchain = new AikenToolchain.AikenOnchain();
        onchain.verifiedMarks.put("a.C", "0".repeat(64));
        String marked = "class C {}\n@" + org.julclang.state.dsl.v2.JscV2.ONCHAIN_BINDING + "(backend = \"aiken\", sha256 = \"" + "0".repeat(64)
                + "\")\n@StateContract\nrecord C() {}\n";
        String stripped = onchain.transitionSource("a.C", marked);
        // #242 r8 C162: exactly the line, emptied: the whole source.
        assertEquals("class C {}\n\n@StateContract\nrecord C() {}\n", stripped);
        assertEquals(marked.lines().count(), stripped.lines().count(), "line numbers kept");
        assertEquals("x", onchain.transitionSource("a.Other", "x"), "an unverified source is left as it is");
        // Another SHA, or the mark twice: refused, never stripped loosely.
        assertThrows(IllegalStateException.class, () -> onchain.transitionSource("a.C", marked.replace("0".repeat(64), "1".repeat(64))));
        assertThrows(IllegalStateException.class, () -> onchain.transitionSource("a.C", marked + marked));
        // #242 r8 C162: only a complete line: anything before it on its line, or after it, is refused.
        String line = "@" + org.julclang.state.dsl.v2.JscV2.ONCHAIN_BINDING + "(backend = \"aiken\", sha256 = \"" + "0".repeat(64) + "\")";
        for (String prefix : List.of(" ", "\t", "// ", "@Deprecated ", "/* */")) {
            assertThrows(IllegalStateException.class, () -> onchain.transitionSource("a.C", marked.replace("\n" + line, "\n" + prefix + line)), prefix);
        }
        assertThrows(IllegalStateException.class, () -> onchain.transitionSource("a.C", marked.replace(line + "\n", line + " // x\n")));
        assertThrows(IllegalStateException.class, () -> onchain.transitionSource("a.C", "class C {}\n" + line));   // no line end
        assertEquals("\n@StateContract\nrecord C() {}\n", onchain.transitionSource("a.C", line + "\n@StateContract\nrecord C() {}\n"),
                "a line at the start of the file");
    }

    /**
     * #242 r8 C160: the program manifest names the contract's generated Java as written, with its mark (ProgramManifest:
     * a library's source as written), never the form only JuLC's transition compile was given.
     */
    @Test
    void theManifest_hashesTheMarkedJava(@TempDir Path work) throws Exception {
        AikenToolchain.Built built = AikenToolchain.build(counter2(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Attached a = AikenToolchain.compileAndAttach(built, compiler(), work.resolve("p"));
        assertTrue(a.result().ok(), a.result().diagnostics().toString());
        Toolchain.Generated g = built.result().generated().stream().filter(x -> x.javaFile().endsWith("Counter2.java")).findFirst().orElseThrow();
        assertTrue(g.java().contains(MARK));
        Toolchain.Contract c = a.result().contracts().get(0);
        String fqcn = c.packageName() + "." + c.name();
        com.fasterxml.jackson.databind.JsonNode m = new com.fasterxml.jackson.databind.ObjectMapper().readTree(c.manifestJson());
        assertEquals(Manifests.hash(g.java()), m.path("libraries").path(fqcn).asText(), "the marked Java's hash");
        assertFalse(m.path("substituted").toString().contains(fqcn));
    }

    /**
     * ADR-0026 M4 (the coordinator's rule, as #242 r8 C160 for sources): a .jsc library's file is part of the recorded
     * identity of every contract that imports it. Editing fees.jsc (a comment only, so the code is the same) changes Shop's
     * binding (it names the file's SHA-256), so its @OnchainBinding mark, the program manifest's hash of its Java as
     * written, and its build record's library entry; the hashes recorded are those of the files as written.
     */
    @Test
    void aLibraryFilesEdit_changesTheRecordedIdentityOfItsImporter(@TempDir Path work) throws Exception {
        String fees = Files.readString(EXAMPLES.resolve("fees.jsc"));
        String edited = fees + "\n// an edit that changes no code\n";
        record Run(String mark, String javaHash, BuildRecord record) {}
        var runs = new java.util.ArrayList<Run>();
        for (String text : List.of(fees, edited)) {
            Map<String, String> files = Map.of(PKG + "fees.jsc", text, PKG + "Shop.jsc", Files.readString(EXAMPLES.resolve("Shop.jsc")),
                    PKG + "Shop.abi.json", Files.readString(EXAMPLES.resolve("Shop.abi.json")));
            AikenToolchain.Built built = AikenToolchain.build(files, Map.of());
            assertTrue(built.ok(), built.result().diagnostics().toString());
            AikenToolchain.Attached a = AikenToolchain.compileAndAttach(built, compiler(), work.resolve("p" + runs.size()));
            assertTrue(a.result().ok(), a.result().diagnostics().toString());
            Toolchain.Generated g = built.result().generated().stream().filter(x -> x.javaFile().endsWith("Shop.java")).findFirst().orElseThrow();
            var m = java.util.regex.Pattern.compile("sha256 = \"([0-9a-f]{64})\"").matcher(g.java());
            assertTrue(m.find(), g.java());
            Toolchain.Contract c = a.result().contracts().stream().filter(x -> x.name().equals("Shop")).findFirst().orElseThrow();
            String fqcn = c.packageName() + "." + c.name();
            com.fasterxml.jackson.databind.JsonNode manifest = new com.fasterxml.jackson.databind.ObjectMapper().readTree(c.manifestJson());
            assertEquals(Manifests.hash(g.java()), manifest.path("libraries").path(fqcn).asText(), "the marked Java's hash");
            BuildRecord r = BuildRecord.parse(a.resources().get("META-INF/joust/onchain/" + fqcn + ".json"));
            assertEquals(AikenToolchainCorpusParityTest.sha256(text), r.libraries().get(c.packageName() + ".Fees").sha256(), "fees.jsc as written");
            assertEquals("fees.jsc", r.libraries().get(c.packageName() + ".Fees").source());
            runs.add(new Run(m.group(1), Manifests.hash(g.java()), r));
        }
        assertNotEquals(runs.get(0).mark(), runs.get(1).mark(), "the binding's SHA-256 in Shop's mark");
        assertNotEquals(runs.get(0).javaHash(), runs.get(1).javaHash(), "the manifest's hash of Shop's Java as written");
        assertNotEquals(runs.get(0).record().libraries(), runs.get(1).record().libraries(), "the build record's library entry");
        // The code is the same: so is the script.
        assertEquals(runs.get(0).record().scriptHash(), runs.get(1).record().scriptHash(), "a comment changes no script");
    }

    /**
     * #242 r8 V411: a diagnostic at the contract's type (Stash's "no @Destroy" warning) has the same .jsc position in the
     * Aiken build as in the JuLC build: the mark, the type's first annotation, maps where its @StateContract line does.
     */
    @Test
    void aTypeLevelDiagnostic_keepsItsJscPositionUnderAiken() throws Exception {
        Map<String, String> files = Map.of(PKG + "Stash.jsc", Files.readString(EXAMPLES.resolve("Stash.jsc")),
                PKG + "Stash.abi.json", Files.readString(EXAMPLES.resolve("Stash.abi.json")));
        var plain = new java.util.HashMap<String, String>();
        files.forEach((p, t) -> {
            if (!p.endsWith(".abi.json")) plain.put(p, t);
        });
        Toolchain.Result julc = Toolchain.build(plain, Map.of());
        Toolchain.Result aiken = AikenToolchain.build(files, Map.of()).result();
        assertTrue(julc.ok(), julc.diagnostics().toString());
        assertTrue(aiken.ok(), aiken.diagnostics().toString());
        java.util.function.Function<Toolchain.Result, List<String>> typeLevel = r -> r.diagnostics().stream()
                .filter(d -> d.message().contains("@Destroy")).map(d -> d.file() + ":" + d.line() + ":" + d.col()).toList();
        assertFalse(typeLevel.apply(julc).isEmpty(), julc.diagnostics().toString());
        assertFalse(typeLevel.apply(julc).get(0).contains(":-1:"), typeLevel.apply(julc).toString());
        assertEquals(typeLevel.apply(julc), typeLevel.apply(aiken));
    }

    /**
     * #242 r8 C161: under aiken a transition that does not compile fails the build for every contract, hand-written Java
     * included (here Step1, whose generated nested record shadows it, beside the .jsc Counter2); a JuLC build of the same
     * Java keeps its warning.
     */
    @Test
    void aJavaContractsTransitionFailure_isAnErrorInAnAikenBuild_aWarningInJulcs() throws Exception {
        String step1 = bareJava().replace("Counter2", "Step1");
        String file = PKG + "Step1.java";
        Toolchain.Result julc = Toolchain.build(Map.of(file, step1), Map.of());
        var warned = julc.diagnostics().stream().filter(d -> d.message().contains("not compiled")).toList();
        assumeTrue(!warned.isEmpty(), "Step1's transitions compile (the case needs one that does not): " + julc.diagnostics());
        assertTrue(julc.ok(), julc.diagnostics().toString());
        assertTrue(warned.stream().allMatch(d -> d.severity() == Toolchain.Severity.WARNING), warned.toString());

        var mixed = new java.util.HashMap<>(counter2());
        mixed.put(file, step1);
        Toolchain.Result aiken = AikenToolchain.build(mixed, Map.of()).result();
        assertFalse(aiken.ok(), aiken.diagnostics().toString());
        var failed = aiken.diagnostics().stream().filter(d -> d.message().contains("not compiled")).toList();
        assertFalse(failed.isEmpty(), aiken.diagnostics().toString());
        assertTrue(failed.stream().allMatch(d -> d.severity() == Toolchain.Severity.ERROR), failed.toString());
    }

    // ------------------------------------------------------------------ the mark (C1/R3, C11/R14, C15; r9: @OnchainBinding)

    static final String MARK = "OnchainBinding(backend = \"aiken\"";
    static final String ANNOTATED = "is annotated @OnchainBinding";

    @Test
    void markedDslJava_givenAsJava_isJsc1405() throws Exception {
        Toolchain.Generated g = lowered(true);
        assertTrue(g.java().contains(MARK), "the lowered Java carries @OnchainBinding");
        assertRefused(AikenToolchain.build(Map.of(g.javaFile(), g.java()), Map.of()), ANNOTATED);
    }

    @Test
    void markedJava_inTheJulcBuild_isJsc1405_byDefaultAndUnderOnchainJulc() throws Exception {
        Toolchain.Generated g = lowered(true);
        assertRefused(Toolchain.build(Map.of(g.javaFile(), g.java()), Map.of()), ANNOTATED);
        assertRefused(Toolchain.build(Map.of(g.javaFile(), g.java()), Map.of(Toolchain.ONCHAIN, "julc")), ANNOTATED);
        // The JuLC lowering's Java (no mark) builds there.
        Toolchain.Generated julc = lowered(false);
        Toolchain.Result r = Toolchain.build(Map.of(julc.javaFile(), julc.java()), Map.of(Toolchain.ONCHAIN, "julc"));
        assertTrue(r.ok(), r.diagnostics().toString());
        assertFalse(r.contracts().get(0).scriptCborHex().isEmpty());
    }

    @Test
    void unmarkedDslJava_givenAsJava_isJsc1405() throws Exception {
        Toolchain.Generated g = lowered(false);
        assertFalse(g.java().contains("OnchainBinding"));
        assertTrue(g.java().contains("GENERATED from Counter2.jsc by julc-state-dsl"), "the provenance line");
        assertRefused(AikenToolchain.build(Map.of(g.javaFile(), g.java()), Map.of()), "without @OnchainBinding");
        // The same Java with its provenance line edited away is hand-written Java: JuLC's validator, as in the processor.
        String handWritten = g.java().replace("GENERATED from Counter2.jsc by julc-state-dsl", "Written by hand");
        assertHandWrittenBuilds(g.javaFile(), handWritten);
    }

    /**
     * Review C15 and ADR-0026 r9: the provenance line counts only in the contract's own Javadoc (refuse-only, under
     * {@code aiken}); the old text marker counts nowhere. Counter2's Java without its class Javadoc (hand-written) builds
     * with JuLC, with the provenance line or the text marker in a comment after the class, in a string literal, in a
     * nested declaration's Javadoc, in a line comment before the class, and the text marker in its own Javadoc.
     */
    @Test
    void onlyTheContractsOwnJavadocDecides() throws Exception {
        Toolchain.Generated g = lowered(false);
        String java = g.java();
        int doc = java.indexOf("/**\n * GENERATED from");
        assertTrue(doc >= 0, "the class Javadoc");
        int end = java.indexOf("*/", doc) + 2;
        String bare = java.substring(0, doc) + java.substring(end);
        assertFalse(bare.contains("GENERATED from"), "the class Javadoc removed");
        String provenance = "GENERATED from Other.jsc by julc-state-dsl";
        String marker = OLD_MARKER + " " + "ab".repeat(32);
        int close = bare.lastIndexOf('}');
        int classStart = bare.indexOf("@StateContract");
        assertTrue(classStart > 0, "the contract's annotation");
        assertHandWrittenBuilds(g.javaFile(), bare);
        assertHandWrittenBuilds(g.javaFile(), bare + "\n// " + provenance + "\n");
        assertHandWrittenBuilds(g.javaFile(), bare + "\n/** " + marker + " */\n");
        assertHandWrittenBuilds(g.javaFile(), bare.substring(0, close) + "    static final String NOTE = \"" + provenance + "\";\n"
                + "    /** " + provenance + " " + marker + " */\n    public record Note(java.math.BigInteger n) {}\n}\n");
        assertHandWrittenBuilds(g.javaFile(), bare.substring(0, classStart) + "// " + provenance + "\n" + bare.substring(classStart));
        // In the contract's own Javadoc the provenance line refuses; the text marker is just text.
        String own = bare.substring(0, classStart) + "/** " + provenance + " */\n" + bare.substring(classStart);
        assertRefused(AikenToolchain.build(Map.of(g.javaFile(), own), Map.of()), "without @OnchainBinding");
        assertHandWrittenBuilds(g.javaFile(), bare.substring(0, classStart) + "/**\n * " + marker + "\n */\n" + bare.substring(classStart));
    }

    /** The text marker of ADR-0026 before r9 (no longer read anywhere). */
    static final String OLD_MARKER = "Built with the Aiken on-chain backend (ADR-0026 D3a), binding sha256:";

    static void assertHandWrittenBuilds(String file, String java) {
        AikenToolchain.Built hand = AikenToolchain.build(Map.of(file, java), Map.of());
        assertTrue(hand.ok(), hand.result().diagnostics().toString());
        assertTrue(hand.pending().isEmpty());
        assertFalse(hand.result().contracts().get(0).scriptCborHex().isEmpty(), "hand-written Java keeps JuLC's validator");
        Toolchain.Result julc = Toolchain.build(Map.of(file, java), Map.of());
        assertTrue(julc.ok(), julc.diagnostics().toString());
    }

    /** Counter2's Julc-lowered Java without its class Javadoc (hand-written Java), and where its class starts. */
    static String bareJava() throws Exception {
        String java = lowered(false).java();
        int doc = java.indexOf("/**\n * GENERATED from");
        int end = java.indexOf("*/", doc) + 2;
        return java.substring(0, doc) + java.substring(end);
    }

    /** Review C24: a Javadoc inside another comment is not the contract's (the provenance line there refuses nothing). */
    @Test
    void aJavadocInsideAnotherComment_isNotTheContracts() throws Exception {
        String file = lowered(false).javaFile();
        String bare = bareJava();
        int classStart = bare.indexOf("@StateContract");
        assertHandWrittenBuilds(file, bare.substring(0, classStart) + "// /** GENERATED from Other.jsc by julc-state-dsl */\n" + bare.substring(classStart));
        assertHandWrittenBuilds(file, bare.substring(0, classStart) + "/* GENERATED from Other.jsc by julc-state-dsl */\n"
                + bare.substring(classStart));
    }

    /**
     * Review C26 (ADR-0026 r9): the mark is the annotation, so Javadoc formatting has no effect either way. The lowered
     * Java with its Javadoc's text marker spelled with HTML entities, inline tags or a zero-width space, or removed, is
     * still marked (refused by both JuLC entry points and by the Aiken build given the Java); hand-written Java with any
     * of those texts in its own Javadoc is not marked, and builds with JuLC.
     */
    @Test
    void javadocFormatting_hasNoEffect_theAnnotationDecides() throws Exception {
        Toolchain.Generated g = lowered(true);
        String java = g.java();
        int doc = java.indexOf("/**\n * GENERATED from");
        int end = java.indexOf("*/", doc) + 2;
        String head = java.substring(0, doc), tail = java.substring(end);
        String sha = "ab".repeat(32);
        var texts = List.of(OLD_MARKER + " " + sha,
                OLD_MARKER.replace("Built with", "Built&#32;with").replace("binding sha256", "binding&#32;sha256") + " " + sha,
                OLD_MARKER.replace("Built with", "{@code Built} with").replace("binding sha256", "{@code binding} sha256") + " " + sha,
                OLD_MARKER.replace("Built with", "Built\u200b with").replace("binding sha256", "binding\u200b sha256") + " " + sha,
                "GENERATED&#32;from Counter2.jsc by julc-state-dsl");
        for (String text : texts) {
            String annotated = head + "/**\n * " + text + "\n */" + tail;
            assertTrue(annotated.contains(MARK));
            assertRefused(Toolchain.build(Map.of(g.javaFile(), annotated), Map.of()), ANNOTATED);
            assertRefused(Toolchain.build(Map.of(g.javaFile(), annotated), Map.of(Toolchain.ONCHAIN, "julc")), ANNOTATED);
            assertRefused(AikenToolchain.build(Map.of(g.javaFile(), annotated), Map.of()), ANNOTATED);
            String bare = bareJava();
            int classStart = bare.indexOf("@StateContract");
            assertHandWrittenBuilds(g.javaFile(), bare.substring(0, classStart) + "/**\n * " + text + "\n */\n" + bare.substring(classStart));
        }
        assertRefused(Toolchain.build(Map.of(g.javaFile(), head + tail), Map.of()), ANNOTATED);
    }

    /**
     * Reviews C21/C27 (fail closed): an @OnchainBinding whose digest is not exactly 64 lower-case hex characters (something
     * glued to it, short, upper case, an accented or invisible character), or that names another backend, is still a
     * mark: refused everywhere (JSC1405), never built with JuLC.
     */
    @Test
    void aMalformedMark_isRefused() throws Exception {
        String file = lowered(false).javaFile();
        String bare = bareJava();
        int classStart = bare.indexOf("@StateContract");
        String a = "ab".repeat(32);
        for (String value : new String[]{"backend = \"aiken\", sha256 = \"" + a + "x\"", "backend = \"aiken\", sha256 = \"" + a.substring(1) + "\"",
                "backend = \"aiken\", sha256 = \"" + a.toUpperCase(java.util.Locale.ROOT) + "\"",
                "backend = \"aiken\", sha256 = \"" + a + "\u00e9\"", "backend = \"aiken\", sha256 = \"" + a + "\u200bx\"",
                "backend = \"aiken\", sha256 = \"" + a + "-extra\"", "backend = \"julc\", sha256 = \"" + a + "\""}) {
            String java = bare.substring(0, classStart) + "@org.julclang.state.api.OnchainBinding(" + value + ")\n" + bare.substring(classStart);
            assertRefused(Toolchain.build(Map.of(file, java), Map.of()), ANNOTATED);
            assertRefused(AikenToolchain.build(Map.of(file, java), Map.of()), ANNOTATED);
        }
    }

    /**
     * M1 round 6, D18: a class annotated @OnchainBinding is checked before the plain validators are dispatched. A plain
     * validator (a withdraw-zero governor) or a class that is not a contract carrying the mark is refused (JSC1405) by
     * both toolchain hosts, never compiled by JuLC; the same validator unmarked compiles.
     */
    @Test
    void aMarkedPlainValidator_isRefused_beforeDispatch() throws Exception {
        String guardian = Files.readString(Path.of("../examples/dsl/src/main/java/" + PKG + "TreasuryGuardian.java"));
        String file = PKG + "TreasuryGuardian.java";
        Toolchain.Result plain = Toolchain.build(Map.of(file, guardian), Map.of());
        assertTrue(plain.ok(), plain.diagnostics().toString());
        assertEquals(1, plain.validators().size());
        String marked = guardian.replace("@WithdrawValidator\n", "@WithdrawValidator\n@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \""
                + "ab".repeat(32) + "\")\n");
        assertNotEquals(guardian, marked);
        for (Toolchain.Result r : new Toolchain.Result[]{Toolchain.build(Map.of(file, marked), Map.of()), AikenToolchain.build(Map.of(file, marked), Map.of()).result()}) {
            assertFalse(r.ok(), r.diagnostics().toString());
            assertTrue(r.validators().isEmpty(), r.validators().toString());
            assertTrue(r.diagnostics().stream().anyMatch(d -> "JSC1405".equals(d.code()) && d.message().contains("carries @OnchainBinding, which only a") && d.message().contains("@StateContract that is neither a validator nor an on-chain library may carry")),
                    r.diagnostics().toString());
        }
        String note = "package org.julclang.state.examples.dsl;\n\n@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \""
                + "ab".repeat(32) + "\")\npublic class Note {\n}\n";
        for (Toolchain.Result r : new Toolchain.Result[]{Toolchain.build(Map.of(PKG + "Note.java", note), Map.of()),
                AikenToolchain.build(Map.of(PKG + "Note.java", note), Map.of()).result()}) {
            assertFalse(r.ok(), r.diagnostics().toString());
            assertTrue(r.diagnostics().stream().anyMatch(d -> "JSC1405".equals(d.code()) && d.message().contains("carries @OnchainBinding, which only a") && d.message().contains("@StateContract that is neither a validator nor an on-chain library may carry")),
                    r.diagnostics().toString());
        }
    }

    /**
     * Review C23: a @StateContract nested in another class is refused (the processor's top-level rule), marked or not,
     * alone or beside a valid top-level contract in another file; never left out of a build that succeeds.
     */
    @Test
    void aNestedContract_isRefused() throws Exception {
        for (boolean marked : new boolean[]{true, false}) {
            Toolchain.Generated g = lowered(marked);
            String java = g.java();
            int doc = java.indexOf("/**\n * GENERATED from");
            String wrapper = java.substring(0, doc) + "public class Wrapper {\n"
                    + java.substring(doc).replace("public class Counter2", "public static class Counter2") + "\n}\n";
            String file = PKG + "Wrapper.java";
            Map<String, String> alone = Map.of(file, wrapper);
            Map<String, String> beside = Map.of(file, wrapper, PKG + "Other.java", bareJava().replace("public class Counter2", "public class Other"));
            for (Map<String, String> files : List.of(alone, beside)) {
                for (Toolchain.Result r : new Toolchain.Result[]{Toolchain.build(files, Map.of()), AikenToolchain.build(files, Map.of()).result()}) {
                    assertFalse(r.ok(), r.diagnostics().toString());
                    assertTrue(r.diagnostics().stream().anyMatch(d -> d.severity() == Toolchain.Severity.ERROR
                            && d.message().contains("@StateContract must be on a top-level class")
                            && d.message().contains("Wrapper.Counter2")), r.diagnostics().toString());
                }
            }
        }
    }

    /**
     * Review C30: a @StateContract declared inside a method (a local class, marked or not; Codex's case) is refused on both
     * paths as a member is, alone and beside a top-level contract, never a build that succeeds without it.
     */
    @Test
    void aLocalContract_isRefused() throws Exception {
        for (boolean marked : new boolean[]{true, false}) {
            Toolchain.Generated g = lowered(marked);
            String java = g.java();
            int doc = java.indexOf("/**\n * GENERATED from");
            String local = java.substring(doc).replace("public class Counter2", "class Counter2");
            for (String body : List.of("    void m() {\n" + local + "\n    }\n", "    static {\n" + local + "\n    }\n",
                    "    Object o = new Object() {\n        void m() {\n" + local + "\n        }\n    };\n")) {
                String wrapper = java.substring(0, doc) + "public class Wrapper {\n" + body + "}\n";
                String file = PKG + "Wrapper.java";
                Map<String, String> alone = Map.of(file, wrapper);
                Map<String, String> beside = Map.of(file, wrapper, PKG + "Other.java", bareJava().replace("public class Counter2", "public class Other"));
                for (Map<String, String> files : List.of(alone, beside)) {
                    for (Toolchain.Result r : new Toolchain.Result[]{Toolchain.build(files, Map.of()), AikenToolchain.build(files, Map.of()).result()}) {
                        assertFalse(r.ok(), r.diagnostics().toString());
                        assertTrue(r.diagnostics().stream().anyMatch(d -> d.severity() == Toolchain.Severity.ERROR
                                && d.message().contains("@StateContract must be on a top-level class: Counter2 is a local class")
                                && (!marked || "JSC1405".equals(d.code()))), marked + " " + body + ": " + r.diagnostics());
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ the committed ABI (C14)

    @Test
    void theCommittedAbi_isChecked_asGenerateJscChecksIt(@TempDir Path work) throws Exception {
        String jsc = Files.readString(EXAMPLES.resolve("Counter2.jsc"));
        String counter2Abi = Files.readString(EXAMPLES.resolve("Counter2.abi.json"));
        // Missing: JSC0003 on both paths.
        assertAbiRefused(AikenToolchain.build(Map.of(PKG + "Counter2.jsc", jsc), Map.of()), "JSC0003");
        assertEquals(1, jscMain(work.resolve("missing"), jsc, null), "generateJsc refuses a missing manifest");
        // Another contract's manifest: JSC0002 on both paths.
        String vault = Files.readString(EXAMPLES.resolve("Vault.abi.json"));
        assertAbiRefused(AikenToolchain.build(Map.of(PKG + "Counter2.jsc", jsc, PKG + "Counter2.abi.json", vault), Map.of()), "JSC0002");
        assertEquals(1, jscMain(work.resolve("stale"), jsc, vault), "generateJsc refuses a different manifest");
        // A manifest beside another file is not this contract's.
        assertAbiRefused(AikenToolchain.build(Map.of(PKG + "Counter2.jsc", jsc, "other/Counter2.abi.json", counter2Abi), Map.of()), "JSC0003");
        // The committed one: accepted on both paths.
        AikenToolchain.Built good = AikenToolchain.build(counter2(), Map.of());
        assertTrue(good.ok(), good.result().diagnostics().toString());
        assertEquals(1, good.pending().size());
        assertEquals(0, jscMain(work.resolve("good"), jsc, counter2Abi));
        // Review C22: either separator, in the .jsc path or the manifest's; the stale sibling is the one checked, whatever
        // else is given; one path given twice is refused.
        String back = PKG.replace('/', '\\');
        assertTrue(AikenToolchain.build(Map.of(back + "Counter2.jsc", jsc, back + "Counter2.abi.json", counter2Abi), Map.of()).ok());
        assertTrue(AikenToolchain.build(Map.of(back + "Counter2.jsc", jsc, PKG + "Counter2.abi.json", counter2Abi), Map.of()).ok());
        assertTrue(AikenToolchain.build(Map.of(PKG + "Counter2.jsc", jsc, back + "Counter2.abi.json", counter2Abi), Map.of()).ok());
        assertAbiRefused(AikenToolchain.build(Map.of(back + "Counter2.jsc", jsc, "Counter2.abi.json", counter2Abi), Map.of()), "JSC0003");
        assertAbiRefused(AikenToolchain.build(Map.of(back + "Counter2.jsc", jsc, back + "Counter2.abi.json", vault, "Counter2.abi.json",
                counter2Abi), Map.of()), "JSC0002");
        assertAbiRefused(AikenToolchain.build(Map.of(PKG + "Counter2.jsc", jsc, PKG + "Counter2.abi.json", counter2Abi,
                back + "Counter2.abi.json", counter2Abi), Map.of()), "JSC0002");
        // Review C28: one lexical identity for sources and manifests (dot segments, doubled separators, backslashes). Codex's
        // aliases: the source's directory spelled x/./, x//, x/t/../ (and x\.\), with the right manifest at that spelling
        // and a stale one at x/Counter2.abi.json, is two manifests for one contract; the alias alone finds x's manifest.
        for (String dir : List.of("x/./", "x//", "x/t/../", "x\\.\\", "./x/")) {
            assertAbiRefused(AikenToolchain.build(Map.of(dir + "Counter2.jsc", jsc, dir + "Counter2.abi.json", counter2Abi,
                    "x/Counter2.abi.json", vault), Map.of()), "JSC0002");
            AikenToolchain.Built alias = AikenToolchain.build(Map.of(dir + "Counter2.jsc", jsc, "x/Counter2.abi.json", counter2Abi), Map.of());
            assertTrue(alias.ok(), dir + ": " + alias.result().diagnostics());
            assertEquals(1, alias.pending().size(), dir);
            assertAbiRefused(AikenToolchain.build(Map.of(dir + "Counter2.jsc", jsc, "x/Counter2.abi.json", vault), Map.of()), "JSC0002");
        }
        assertEquals("x/Counter2.jsc", Toolchain.canonicalPath("/x//t/..\\./Counter2.jsc"));
        assertNull(Toolchain.canonicalPath("../x/Counter2.jsc"));
        assertNull(Toolchain.canonicalPath("x/../../Counter2.jsc"));
        assertNull(Toolchain.canonicalPath("./"));
        // The same source under two spellings is one source given twice; a path out of the build is refused.
        for (Toolchain.Result r : new Toolchain.Result[]{
                Toolchain.build(Map.of("x/Counter2.jsc", jsc, "x/./Counter2.jsc", jsc), Map.of()),
                AikenToolchain.build(Map.of("x/Counter2.jsc", jsc, "x//Counter2.jsc", jsc, "x/Counter2.abi.json", counter2Abi), Map.of()).result()}) {
            assertFalse(r.ok(), r.diagnostics().toString());
            assertTrue(r.diagnostics().stream().anyMatch(d -> d.message().contains("both produce x/Counter2.java")), r.diagnostics().toString());
        }
        for (Toolchain.Result r : new Toolchain.Result[]{Toolchain.build(Map.of("../Counter2.jsc", jsc), Map.of()),
                AikenToolchain.build(Map.of("x/../../Counter2.jsc", jsc), Map.of()).result()}) {
            assertFalse(r.ok(), r.diagnostics().toString());
            assertTrue(r.diagnostics().stream().anyMatch(d -> d.message().contains("is not a relative path inside the build")), r.diagnostics().toString());
        }
        assertAbiRefused(AikenToolchain.build(Map.of(PKG + "Counter2.jsc", jsc, PKG + "Counter2.abi.json", counter2Abi,
                "../" + PKG + "Counter2.abi.json", counter2Abi), Map.of()), "JSC0002");
        // Generation only (the fuzzer's programs) checks none, and takes no manifest.
        assertTrue(AikenToolchain.buildGeneratedForTests(Map.of(PKG + "Counter2.jsc", jsc), Map.of()).ok());
        assertThrows(IllegalArgumentException.class, () -> AikenToolchain.buildGeneratedForTests(counter2(), Map.of()));
    }

    static void assertAbiRefused(AikenToolchain.Built b, String code) {
        assertFalse(b.ok());
        assertTrue(b.pending().isEmpty());
        assertNull(b.project());
        var d = b.result().diagnostics().stream().filter(x -> code.equals(x.code())).findFirst()
                .orElseThrow(() -> new AssertionError("no " + code + ": " + b.result().diagnostics()));
        assertTrue(d.message().contains("error[" + code + "]") && d.message().contains("Counter2.abi.json"), d.message());
    }

    /** {@code JscMain --onchain aiken} over Counter2 with {@code abi} committed beside it (null: none); its exit code. */
    static int jscMain(Path dir, String jsc, String abi) throws Exception {
        Path src = dir.resolve("src/" + PKG);
        Files.createDirectories(src);
        Files.writeString(src.resolve("Counter2.jsc"), jsc);
        if (abi != null) Files.writeString(src.resolve("Counter2.abi.json"), abi);
        return JscMain.run(new String[]{dir.resolve("src").toString(), dir.resolve("java").toString(), "--onchain", "aiken", "--aiken-out",
                dir.resolve("aiken").toString()});
    }

    // ------------------------------------------------------------------ phase two's provenance (C8/R9, C12/R13, C18, C20)

    @Test
    void phaseTwo_attachesOnlyWhatWasCompiledFromPhaseOnesOwnProject(@TempDir Path work) throws Exception {
        AikenCompiler compiler = compiler();
        AikenToolchain.Built built = AikenToolchain.build(counter2(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Compiled own = AikenToolchain.compile(built, compiler, work.resolve("own"));
        assertEquals(built.projectTreeHash(), own.projectTreeHash());
        AikenToolchain.Attached ok = AikenToolchain.attachScripts(built, own);
        assertTrue(ok.result().ok(), ok.result().diagnostics().toString());
        assertFalse(ok.resources().isEmpty());
        String ownHash = ok.result().contracts().get(0).scriptHash();
        // #230 r6 (item 1): the script's pin is handed off with it, naming its hash.
        assertEquals(java.util.Set.of(PKG + "Counter2ValidatorAiken.java"), ok.sources().keySet());
        assertTrue(ok.sources().get(PKG + "Counter2ValidatorAiken.java").contains("public static final String SCRIPT_HASH = \"" + ownHash + "\";"),
                ok.sources().toString());
        AikenToolchain.Built another = edited();
        AikenToolchain.Attached anotherAttached = AikenToolchain.attachScripts(another, AikenToolchain.compile(another, compiler, work.resolve("other")));
        assertTrue(anotherAttached.result().ok(), anotherAttached.result().diagnostics().toString());
        assertDescriptionsPairOnlyWithTheirScripts(built, ok, anotherAttached);

        // Codex's mixed input: Counter2 with another guard (by > 1000: the same name, the same wire types). Its phase one
        // with the original's compiled result, and the original with the edited one's: refused, nothing attached.
        Map<String, String> editedFiles = new HashMap<>(counter2());
        editedFiles.put(PKG + "Counter2.jsc", editedFiles.get(PKG + "Counter2.jsc").replace("require(by > 0,", "require(by > 1000,"));
        AikenToolchain.Built edited = AikenToolchain.build(editedFiles, Map.of());
        assertTrue(edited.ok(), edited.result().diagnostics().toString());
        assertNotEquals(built.projectTreeHash(), edited.projectTreeHash());
        assertMismatch(AikenToolchain.attachScripts(edited, own), "another phase one");
        AikenToolchain.Compiled theirs = AikenToolchain.compile(edited, compiler, work.resolve("edited"));
        assertNotEquals(own.blueprintSha256(), theirs.blueprintSha256());
        assertMismatch(AikenToolchain.attachScripts(built, theirs), "another phase one");
        assertTrue(AikenToolchain.attachScripts(edited, theirs).result().ok());
        assertMismatch(AikenToolchain.attachScripts(built, null), "nothing was compiled");

        // Review C18: a result is bound to the very Built it was compiled for. Phase one run again over the same files has
        // the same project (the same tree hash), and still does not take the first one's result.
        AikenToolchain.Built again = AikenToolchain.build(counter2(), Map.of());
        assertEquals(built.projectTreeHash(), again.projectTreeHash());
        assertMismatch(AikenToolchain.attachScripts(again, own), "another phase one");

        // A default compiled result on a traced phase one, and the reverse: refused (both compact, D7; the traced project's
        // validators differ).
        AikenToolchain.Built traced = AikenToolchain.build(counter2(), Map.of("joust.traces", "true"));
        AikenToolchain.Compiled tracedCompiled = AikenToolchain.compile(traced, compiler, work.resolve("traced"));
        assertEquals(AikenCompiler.TraceLevel.COMPACT, tracedCompiled.traceLevel());
        assertEquals(AikenCompiler.TraceLevel.COMPACT.flag(), tracedCompiled.record().traceLevel());
        assertMismatch(AikenToolchain.attachScripts(traced, own), "another phase one");
        assertMismatch(AikenToolchain.attachScripts(built, tracedCompiled), "another phase one");
        assertTrue(AikenToolchain.attachScripts(traced, tracedCompiled).result().ok());

        // Review C20, a directory modified after the build: every compile gets a fresh directory of its own under the
        // parent; the parent's directories emptied, rewritten with the edited project's files, and filled with junk change
        // nothing a result captured: it attaches the original's script, as before.
        Path shared = work.resolve("shared");
        AikenToolchain.Compiled first = AikenToolchain.compile(built, compiler, shared);
        AikenToolchain.Compiled second = AikenToolchain.compile(edited, compiler, shared);
        java.util.List<Path> dirs;
        try (Stream<Path> l = Files.list(shared)) {
            dirs = l.toList();
        }
        assertEquals(2, dirs.size(), "a fresh directory per compile: " + dirs);
        if (java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            for (Path d : dirs) assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(d)));
        }
        for (Path d : dirs) {
            deleteContents(d);
            edited.project().writeTo(d);
            Files.writeString(d.resolve("plutus.json"), "{}");
            Files.writeString(d.resolve("validators/junk.ak"), "junk");
        }
        AikenToolchain.Attached kept = AikenToolchain.attachScripts(built, first);
        assertTrue(kept.result().ok(), kept.result().diagnostics().toString());
        assertEquals(ownHash, kept.result().contracts().get(0).scriptHash(), "the retained result is the original's");
        assertEquals(ok.resources(), kept.resources());
        assertTrue(AikenToolchain.attachScripts(edited, second).result().ok());

        // compileAndAttach, and compile in a temporary directory of its own: the same resources.
        assertEquals(ok.resources(), AikenToolchain.compileAndAttach(built, compiler, work.resolve("both")).resources());
        assertEquals(ok.resources(), AikenToolchain.attachScripts(built, AikenToolchain.compile(built, compiler)).resources());
    }

    /**
     * Reviews C20, C25, C31: phase two's compile is the shared one (AikenContracts.compile, whose checks of the project
     * directory are AikenContractsCompileTest's), its blueprint digest is the bytes the compiler integration read once
     * (the plutus.json in the kept directory), and a compilation of another phase one's project is refused at attach
     * even when it is placed inside this phase one's Compiled (only reflection can).
     */
    @Test
    void compile_isTheSharedCompile_ofPhaseOnesOwnProject(@TempDir Path work) throws Exception {
        AikenCompiler compiler = compiler();
        AikenToolchain.Built built = AikenToolchain.build(counter2(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Compiled compiled = AikenToolchain.compile(built, compiler, work.resolve("own"));
        Path ownDir;
        try (Stream<Path> l = Files.list(work.resolve("own"))) {
            ownDir = l.findFirst().orElseThrow();
        }
        assertEquals(org.julclang.state.aiken.AikenResources.sha256Hex(Files.readAllBytes(ownDir.resolve("plutus.json"))), compiled.blueprintSha256());
        assertTrue(AikenToolchain.attachScripts(built, compiled).result().ok());

        Map<String, String> editedFiles = new HashMap<>(counter2());
        editedFiles.put(PKG + "Counter2.jsc", editedFiles.get(PKG + "Counter2.jsc").replace("require(by > 0,", "require(by > 1000,"));
        AikenToolchain.Built edited = AikenToolchain.build(editedFiles, Map.of());
        AikenToolchain.Compiled editedCompiled = AikenToolchain.compile(edited, compiler, work.resolve("edited"));
        var field = AikenToolchain.Compiled.class.getDeclaredField("compilation");
        field.setAccessible(true);
        field.set(compiled, field.get(editedCompiled));
        assertMismatch(AikenToolchain.attachScripts(built, compiled), "another Aiken project");
    }

    static void deleteContents(Path dir) throws Exception {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) if (!p.equals(dir)) Files.delete(p);
        }
    }

    /** Writes {@code text} to {@code file} (appended or new), writable first: the staging sources are read-only. */
    static void write(Path file, String text, boolean append) {
        try {
            if (Files.exists(file)) file.toFile().setWritable(true, true);
            else file.getParent().toFile().setWritable(true, true);
            if (append) Files.writeString(file, text, java.nio.file.StandardOpenOption.APPEND);
            else Files.writeString(file, text);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /**
     * Review C18: phase one's result, its pending contracts and a compiled result are made only by the toolchain, and
     * what they return cannot be changed.
     */
    @Test
    void phaseOnesResult_isItsOwn_andImmutable() throws Exception {
        for (Class<?> k : new Class<?>[]{AikenToolchain.Built.class, AikenToolchain.Pending.class, AikenToolchain.Compiled.class}) {
            for (var c : k.getDeclaredConstructors()) {
                assertTrue(java.lang.reflect.Modifier.isPrivate(c.getModifiers()), k.getSimpleName() + ": " + c);
            }
            assertFalse(k.isRecord(), k.getSimpleName());
        }
        assertFalse(java.lang.reflect.Modifier.isPublic(AikenToolchain.class.getDeclaredMethod("buildGeneratedForTests", Map.class,
                Map.class).getModifiers()));
        AikenToolchain.Built built = AikenToolchain.build(counter2(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        Toolchain.Result r = built.result();
        Toolchain.Contract c = r.contracts().get(0);
        assertThrows(UnsupportedOperationException.class, () -> r.contracts().add(c));
        assertThrows(UnsupportedOperationException.class, () -> r.contracts().set(0, c));
        assertThrows(UnsupportedOperationException.class, () -> r.diagnostics().clear());
        assertThrows(UnsupportedOperationException.class, () -> r.generated().clear());
        assertThrows(UnsupportedOperationException.class, () -> r.validators().clear());
        assertThrows(UnsupportedOperationException.class, () -> built.pending().clear());
        if (c.transitions() != null) assertThrows(UnsupportedOperationException.class, () -> c.transitions().clear());
        // The project returns copies.
        built.project().sources().clear();
        assertFalse(built.project().sources().isEmpty());
    }

    /** Counter2 and Vault (two M1 contracts) in one build, with their committed ABI manifests. */
    static Map<String, String> counter2AndVault() throws Exception {
        Map<String, String> files = new HashMap<>(counter2());
        files.put(PKG + "Vault.jsc", Files.readString(EXAMPLES.resolve("Vault.jsc")));
        files.put(PKG + "Vault.abi.json", Files.readString(EXAMPLES.resolve("Vault.abi.json")));
        return files;
    }

    static AikenToolchain.Pending pending(AikenToolchain.Built b, String simpleName) {
        return b.pending().stream().filter(p -> p.fqcn().endsWith("." + simpleName)).findFirst().orElseThrow();
    }

    /**
     * Review C53 on #242: a final description comes only out of its own verified attachment. The shared
     * AikenContracts.description refuses (JSC1404) an attachment of another contract of the same build (Vault's for
     * Counter2), of the same contract in another build (a changed guard: the same names), and of an equal contract prepared
     * again; and AikenContracts.Attached is no record, with no constructor outside AikenContracts.
     */
    @Test
    void theFinalDescription_comesOnlyFromItsOwnAttachment(@TempDir Path work) throws Exception {
        AikenCompiler compiler = compiler();
        AikenToolchain.Built built = AikenToolchain.build(counter2AndVault(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Compiled compiled = AikenToolchain.compile(built, compiler, work.resolve("both"));
        AikenContracts.Prepared counter = pending(built, "Counter2").prepared(), vault = pending(built, "Vault").prepared();
        AikenContracts.Attached counterA = AikenContracts.attach(counter, compiled.compilation());
        AikenContracts.Attached vaultA = AikenContracts.attach(vault, compiled.compilation());
        assertNotEquals(counterA.handOff().scriptHash(), vaultA.handOff().scriptHash());
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals(counterA.handOff().scriptHash(), json.readTree(AikenContracts.description(counter, counterA))
                .path("x-joust").path("onchain").path("scriptHash").asText());
        assertEquals(vaultA.handOff().scriptHash(), json.readTree(AikenContracts.description(vault, vaultA))
                .path("x-joust").path("onchain").path("scriptHash").asText());
        // Cross-contract: Vault's attachment never describes Counter2, nor Counter2's Vault.
        assertNotOwn(counter, vaultA);
        assertNotOwn(vault, counterA);
        // The same contract with a changed guard, another build: the same holder and validator names, another script.
        AikenToolchain.Built other = edited();
        AikenToolchain.Compiled otherCompiled = AikenToolchain.compile(other, compiler, work.resolve("other"));
        AikenContracts.Prepared changed = pending(other, "Counter2").prepared();
        AikenContracts.Attached changedA = AikenContracts.attach(changed, otherCompiled.compilation());
        assertEquals(counterA.handOff().validatorClass(), changedA.handOff().validatorClass());
        assertNotEquals(counterA.handOff().scriptHash(), changedA.handOff().scriptHash());
        assertNotOwn(counter, changedA);
        assertNotOwn(changed, counterA);
        // An equal contract prepared again (another phase one of the same files): attachment is by identity, not by name.
        AikenToolchain.Built again = AikenToolchain.build(counter2AndVault(), Map.of());
        assertNotOwn(pending(again, "Counter2").prepared(), counterA);
        assertNotOwn(null, counterA);
        assertThrows(AikenException.class, () -> AikenContracts.description(counter, null));
        // No other way to make an attachment: no record, no public or protected constructor.
        assertFalse(AikenContracts.Attached.class.isRecord());
        assertTrue(java.lang.reflect.Modifier.isFinal(AikenContracts.Attached.class.getModifiers()));
        for (var c : AikenContracts.Attached.class.getDeclaredConstructors()) {
            assertTrue(java.lang.reflect.Modifier.isPrivate(c.getModifiers()), c.toString());
        }
    }

    static void assertNotOwn(AikenContracts.Prepared p, AikenContracts.Attached a) {
        var e = assertThrows(AikenException.class, () -> AikenContracts.description(p, a));
        assertEquals(AikenException.BUILD, e.code(), e.getMessage());
        assertTrue(e.getMessage().contains("the attachment is not"), e.getMessage());
    }

    /**
     * Review C54 on #242: a phase two that refuses any one contract hands nothing off, whichever contract fails and
     * whether it comes first or last: no resource, no pin, and phase one's contracts (no script, no script hash in the
     * description, no manifest), never the contracts that did attach.
     */
    @Test
    void aRefusedPhaseTwo_returnsNoAttachedContract_inEitherOrder(@TempDir Path work) throws Exception {
        AikenCompiler compiler = compiler();
        AikenToolchain.Built built = AikenToolchain.build(counter2AndVault(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Compiled compiled = AikenToolchain.compile(built, compiler, work.resolve("both"));
        List<String> order = built.result().contracts().stream().map(Toolchain.Contract::name).toList();
        assertEquals(java.util.Set.of("Counter2", "Vault"), java.util.Set.copyOf(order));
        // Unrefused, both attach (the baseline).
        AikenToolchain.Attached all = AikenToolchain.attachScripts(built, compiled);
        assertTrue(all.result().ok(), all.result().diagnostics().toString());
        assertEquals(2, all.result().contracts().stream().filter(c -> c.descriptionJson().contains("\"scriptHash\"")).count());
        // The first contract refused, then the last: the other always attached before or after it.
        for (String refused : order) {
            AikenToolchain.Attached a = AikenToolchain.attachScripts(built, compiled, fqcn -> fqcn.endsWith("." + refused)
                    ? new AikenException(AikenException.BUILD, "injected refusal of " + refused) : null);
            assertFalse(a.result().ok(), refused);
            assertTrue(a.resources().isEmpty(), refused + ": " + a.resources().keySet());
            assertTrue(a.sources().isEmpty(), refused + ": " + a.sources().keySet());
            assertTrue(a.result().diagnostics().stream().anyMatch(d -> AikenException.BUILD.equals(d.code())
                    && d.message().contains("injected refusal of " + refused)), a.result().diagnostics().toString());
            assertEquals(built.result().contracts(), a.result().contracts(), refused + ": phase one's contracts, unchanged");
            for (Toolchain.Contract c : a.result().contracts()) {
                assertEquals("", c.scriptCborHex(), refused + ": " + c.name());
                assertNull(c.manifestJson(), refused + ": " + c.name());
                assertFalse(c.descriptionJson().contains("scriptHash"), refused + ": " + c.name());
            }
        }
    }

    /**
     * Issue #250 V402: an unchecked exception at any stage of one contract's attachment (AikenContracts.attach, where
     * ScriptHandOff.of may throw IllegalArgumentException; the pin; the description; the manifest writer) is a JSC1404
     * diagnostic, never an exception out of attachScripts, and nothing is handed off.
     */
    @Test
    void anUncheckedFailureInPhaseTwo_isJsc1404_andHandsNothingOff(@TempDir Path work) throws Exception {
        AikenCompiler compiler = compiler();
        AikenToolchain.Built built = AikenToolchain.build(counter2AndVault(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Compiled compiled = AikenToolchain.compile(built, compiler, work.resolve("both"));
        for (String stage : List.of("attach", "pin", "description", "manifest")) {
            for (RuntimeException thrown : List.of(new IllegalArgumentException("injected " + stage), new IllegalStateException("injected " + stage),
                    new NullPointerException("injected " + stage))) {
                AikenToolchain.Attached a = assertDoesNotThrow(() -> AikenToolchain.attachScripts(built, compiled,
                        (fqcn, at) -> fqcn.endsWith(".Vault") && at.equals(stage) ? thrown : null), stage);
                assertFalse(a.result().ok(), stage);
                assertTrue(a.resources().isEmpty(), stage + ": " + a.resources().keySet());
                assertTrue(a.sources().isEmpty(), stage + ": " + a.sources().keySet());
                var d = a.result().diagnostics().stream().filter(x -> AikenException.BUILD.equals(x.code())).findFirst()
                        .orElseThrow(() -> new AssertionError(stage + ": no JSC1404: " + a.result().diagnostics()));
                assertEquals(Toolchain.Severity.ERROR, d.severity());
                assertTrue(d.message().contains("injected " + stage) && d.message().contains("Vault"), d.message());
                assertEquals(built.result().contracts(), a.result().contracts(), stage + ": phase one's contracts, unchanged");
            }
        }
    }

    /**
     * Issue #250 V401: one key for a contract in every map of the Aiken backend, the default package included (where the
     * key has no leading dot). A contract prepared for Aiken in the default package is never given JuLC's validator, and its
     * manifest writer is found under the key it was prepared with.
     */
    @Test
    void theContractKey_isOne_inTheDefaultPackageToo() {
        assertEquals("Counter2", ContractKey.of("", "Counter2"));
        assertEquals("Counter2", ContractKey.of(null, "Counter2"));
        assertEquals("a.b.Counter2", ContractKey.of("a.b", "Counter2"));
        for (String pkg : List.of("", "a.b")) {
            var onchain = new AikenToolchain.AikenOnchain();
            String key = ContractKey.of(pkg, "Counter2");
            onchain.prepared.put(key, null);
            var g = new org.julclang.state.processor.JoustGenerators.Generated(pkg, "Counter2", "Counter2Validator", null, null, null, null, null);
            assertFalse(onchain.julcValidator(g), pkg + ": a contract prepared for Aiken gets no JuLC validator");
            onchain.pending(g, (cbor, description) -> "manifest");
            assertEquals(java.util.Set.of(key), onchain.manifests.keySet(), pkg);
            var other = new org.julclang.state.processor.JoustGenerators.Generated(pkg, "Other", "OtherValidator", null, null, null, null, null);
            assertTrue(onchain.julcValidator(other), pkg + ": a contract not prepared for Aiken keeps JuLC's validator");
        }
    }

    /** Counter2 with another guard (by > 1000): another script of the same contract. */
    static AikenToolchain.Built edited() throws Exception {
        Map<String, String> files = new HashMap<>(counter2());
        files.put(PKG + "Counter2.jsc", files.get(PKG + "Counter2.jsc").replace("require(by > 0,", "require(by > 1000,"));
        AikenToolchain.Built b = AikenToolchain.build(files, Map.of());
        assertTrue(b.ok(), b.result().diagnostics().toString());
        return b;
    }

    /**
     * ADR-0026 r13 D6 (#230 D51): phase one's description of an Aiken contract carries no script hash, and the runtime's
     * pairing check refuses it. Phase two's has x-joust.onchain.scriptHash = the unapplied script's hash = the pin's, and loads
     * through the runtime's consumers (DescribedContract, ScriptPairing) with its own script, never with {@code other}'s.
     */
    static void assertDescriptionsPairOnlyWithTheirScripts(AikenToolchain.Built built, AikenToolchain.Attached attached,
                                                         AikenToolchain.Attached other) throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (Toolchain.Contract c : built.result().contracts()) {
            var d = json.readTree(c.descriptionJson());
            var onchain = d.path("x-joust").path("onchain");
            assertEquals("aiken", onchain.path("backend").asText(), c.name());
            assertFalse(onchain.has("scriptHash"), c.name() + ": phase one's description names no script: " + onchain);
            assertFalse(c.descriptionJson().contains("scriptHash"), c.name());
            var e = assertThrows(org.julclang.state.runtime.JoustException.class,
                    () -> org.julclang.state.runtime.ScriptPairing.onchain(c.name(), d.path("x-joust")));
            assertTrue(e.getMessage().contains("gives no script hash"), e.getMessage());
        }
        assertFalse(attached.result().contracts().isEmpty());
        for (Toolchain.Contract c : attached.result().contracts()) {
            var d = json.readTree(c.descriptionJson());
            String hash = d.path("x-joust").path("onchain").path("scriptHash").asText();
            String unapplied = com.bloxbean.cardano.client.util.HexUtil.encodeHexString(
                    com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder().cborHex(c.scriptCborHex()).build().getScriptHash());
            assertEquals(unapplied, hash, c.name() + ": the description's hash is the unapplied script's");
            String pin = attached.sources().get((c.packageName() + "." + c.validatorName()).replace('.', '/') + "Aiken.java");
            assertTrue(pin != null && pin.contains("SCRIPT_HASH = \"" + hash + "\";"), c.name() + ": the pin names the description's hash");
            // The runtime's consumers take the pair: DescribedContract (the runtime's description-driven contract) and
            // the catalogue's check, with the script built with it.
            var described = new org.julclang.state.runtime.described.DescribedContract(d, c.scriptCborHex(), null);
            assertEquals("aiken", described.spec().onchain(), c.name());
            org.julclang.state.runtime.ScriptPairing.check(c.name(), d.path("x-joust"), c.scriptCborHex());
            // ... and never with another build's script of the same contract.
            Toolchain.Contract theirs = other.result().contracts().stream().filter(o -> o.name().equals(c.name())).findFirst().orElseThrow();
            assertNotEquals(c.scriptCborHex(), theirs.scriptCborHex());
            var refused = assertThrows(org.julclang.state.runtime.JoustException.class,
                    () -> new org.julclang.state.runtime.described.DescribedContract(d, theirs.scriptCborHex(), null));
            assertTrue(refused.getMessage().contains(hash) && refused.getMessage().contains("refused"), refused.getMessage());
            assertThrows(org.julclang.state.runtime.JoustException.class,
                    () -> org.julclang.state.runtime.ScriptPairing.check(c.name(), d.path("x-joust"), theirs.scriptCborHex()));
            // The manifest names this description (ADR-0020 D8).
            assertEquals(List.of(), AikenToolchainParityTest.manifestProblems(c), c.name());
        }
    }

    static void assertMismatch(AikenToolchain.Attached a, String fragment) {
        assertFalse(a.result().ok());
        assertTrue(a.resources().isEmpty(), "no resources from a result of another build");
        assertTrue(a.sources().isEmpty(), "no pin from a result of another build");
        for (Toolchain.Contract c : a.result().contracts()) {
            assertFalse(c.descriptionJson() != null && c.descriptionJson().contains("scriptHash"), c.name() + ": a refused build emits no final description");
        }
        var d = a.result().diagnostics().stream().filter(x -> AikenException.BUILD.equals(x.code())).findFirst()
                .orElseThrow(() -> new AssertionError("no JSC1404: " + a.result().diagnostics()));
        assertTrue(d.message().contains(fragment), d.message());
        for (Toolchain.Contract c : a.result().contracts()) assertEquals("", c.scriptCborHex(), "no script attached");
    }

    @Test
    void compile_refusesWhatPhaseOneDidNotBuild() throws Exception {
        AikenToolchain.Built refused = AikenToolchain.build(Map.of(PKG + "Counter2.jsc", Files.readString(EXAMPLES.resolve("Counter2.jsc"))), Map.of());
        assertFalse(refused.ok());
        assertThrows(IllegalArgumentException.class, () -> AikenToolchain.compile(refused, null, Path.of("unused")));
    }

    // ------------------------------------------------------------------ the size refusal (#262 C305), test-only bound

    /**
     * D7, r28's measured limits (#262 C305): a script the runtime could never deploy is refused with JSC1400 (an error,
     * nothing handed off), measured as StateContractHandle measures it: the double CBOR byte string of the hand-off's
     * {@code cborHex}, never the flat program. No admitted .jsc contract reaches 15,000 bytes, so the bound is lowered on
     * this thread to Counter2's own deployed size: at it, phase two attaches; one byte under it, phase two refuses with
     * the size and the bound, and hands off no resource, pin or script.
     */
    @Test
    void anAikenScriptOverTheRuntimesLimit_isRefusedWithJsc1400_measuredAsDeployed(@TempDir Path work) throws Exception {
        AikenCompiler compiler = compiler();
        AikenToolchain.Built built = AikenToolchain.build(counter2(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Attached small = AikenToolchain.attachScripts(built, AikenToolchain.compile(built, compiler, work.resolve("own")));
        assertTrue(small.result().ok(), small.result().diagnostics().toString());
        var c = small.result().contracts().get(0);
        // The deployed measure: what the runtime decodes from PlutusV3Script.getCborHex() (StateContractHandle), the flat
        // program plus two CBOR heads.
        int deployed = HexFormat.of().parseHex(c.scriptCborHex()).length;
        assertEquals(c.scriptSizeBytes() + 6, deployed, "a flat program of 256..65535 bytes: two 3-byte heads");
        assertEquals(15_000, org.julclang.state.aiken.ScriptHandOff.DEPLOY_LIMIT);
        assertTrue(deployed < org.julclang.state.aiken.ScriptHandOff.DEPLOY_LIMIT, String.valueOf(deployed));
        for (int limit : List.of(deployed, deployed - 1)) {
            org.julclang.state.processor.AikenContracts.DEPLOY_LIMIT_FOR_TESTS.set(limit);
            AikenToolchain.Attached a;
            try {
                AikenToolchain.Built again = AikenToolchain.build(counter2(), Map.of());
                a = AikenToolchain.attachScripts(again, AikenToolchain.compile(again, compiler, work.resolve("limit-" + limit)));
            } finally {
                org.julclang.state.processor.AikenContracts.DEPLOY_LIMIT_FOR_TESTS.remove();
            }
            if (limit == deployed) {
                assertTrue(a.result().ok(), "at the bound: " + a.result().diagnostics());
                continue;
            }
            assertFalse(a.result().ok(), "over the bound by one byte");
            var errors = a.result().diagnostics().stream().filter(d -> d.severity() == Toolchain.Severity.ERROR).toList();
            assertEquals(1, errors.size(), errors.toString());
            assertEquals("JSC1400", errors.get(0).code());
            assertTrue(errors.get(0).message().contains(deployed + " bytes as deployed") && errors.get(0).message().contains(limit
                    + "-byte"), errors.get(0).message());
            assertTrue(a.resources().isEmpty() && a.sources().isEmpty(), "nothing handed off");
            assertTrue(a.result().contracts().stream().allMatch(x -> x.scriptCborHex().isEmpty()), "no script attached");
        }
        // The traced build is for evaluation (the harness, the four-way legs) and is never the deployable one: over the bound
        // it attaches with a JSC9015 warning naming its size and that a default build of that size is refused (the runtime refuses to deploy
        // it, as it refuses any script over its limit). Measured at its own size, one byte under.
        AikenToolchain.Built tracedBuilt = AikenToolchain.build(counter2(), Map.of("joust.traces", "true"));
        AikenToolchain.Attached tracedAt = AikenToolchain.attachScripts(tracedBuilt, AikenToolchain.compile(tracedBuilt, compiler,
                work.resolve("traced")));
        assertTrue(tracedAt.result().ok() && tracedAt.result().diagnostics().isEmpty(), tracedAt.result().diagnostics().toString());
        int tracedSize = HexFormat.of().parseHex(tracedAt.result().contracts().get(0).scriptCborHex()).length;
        org.julclang.state.processor.AikenContracts.DEPLOY_LIMIT_FOR_TESTS.set(tracedSize - 1);
        AikenToolchain.Attached over;
        try {
            AikenToolchain.Built again = AikenToolchain.build(counter2(), Map.of("joust.traces", "true"));
            over = AikenToolchain.attachScripts(again, AikenToolchain.compile(again, compiler, work.resolve("traced-over")));
        } finally {
            org.julclang.state.processor.AikenContracts.DEPLOY_LIMIT_FOR_TESTS.remove();
        }
        assertTrue(over.result().ok(), over.result().diagnostics().toString());
        assertEquals(List.of("JSC9015"), over.result().diagnostics().stream().map(Toolchain.Diagnostic::code).toList());
        var warning = over.result().diagnostics().get(0);
        assertEquals(Toolchain.Severity.WARNING, warning.severity());
        assertTrue(warning.message().contains(tracedSize + " bytes as deployed") && warning.message().contains("JSC1400"), warning.message());
        assertFalse(over.result().contracts().get(0).scriptCborHex().isEmpty(), "the traced script is attached");
    }

    /** The content of one CBOR byte string. */
    static byte[] flat(byte[] cbor) {
        int ai = cbor[0] & 0x1f, at;
        long n;
        if ((cbor[0] & 0xe0) != 0x40) throw new IllegalArgumentException("not a CBOR byte string");
        if (ai < 24) {
            n = ai;
            at = 1;
        } else if (ai == 24) {
            n = cbor[1] & 0xff;
            at = 2;
        } else if (ai == 25) {
            n = ((cbor[1] & 0xff) << 8) | (cbor[2] & 0xff);
            at = 3;
        } else if (ai == 26) {
            n = ((long) (cbor[1] & 0xff) << 24) | ((cbor[2] & 0xff) << 16) | ((cbor[3] & 0xff) << 8) | (cbor[4] & 0xff);
            at = 5;
        } else {
            throw new IllegalArgumentException("an unexpected CBOR length");
        }
        return java.util.Arrays.copyOfRange(cbor, at, at + (int) n);
    }
}
