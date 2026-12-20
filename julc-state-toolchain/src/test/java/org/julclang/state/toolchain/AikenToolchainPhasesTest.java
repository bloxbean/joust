package org.julclang.state.toolchain;

import com.bloxbean.cardano.client.crypto.Blake2bUtil;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.dsl.JscMain;
import org.julclang.state.dsl.v2.JscV2;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HexFormat;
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

    // ------------------------------------------------------------------ the marker rules (C1/R3, C11/R14, C15)

    @Test
    void markedDslJava_givenAsJava_isJsc1405() throws Exception {
        Toolchain.Generated g = lowered(true);
        assertTrue(org.julclang.state.processor.OnchainMarker.marked(g.java()), "the lowered Java carries the marker");
        assertRefused(AikenToolchain.build(Map.of(g.javaFile(), g.java()), Map.of()), "carries the Aiken marker");
    }

    @Test
    void markedJava_inTheJulcBuild_isJsc1405_byDefaultAndUnderOnchainJulc() throws Exception {
        Toolchain.Generated g = lowered(true);
        assertRefused(Toolchain.build(Map.of(g.javaFile(), g.java()), Map.of()), "carries the Aiken marker");
        assertRefused(Toolchain.build(Map.of(g.javaFile(), g.java()), Map.of(Toolchain.ONCHAIN, "julc")), "carries the Aiken marker");
        // The JuLC lowering's Java (no marker) builds there.
        Toolchain.Generated julc = lowered(false);
        Toolchain.Result r = Toolchain.build(Map.of(julc.javaFile(), julc.java()), Map.of(Toolchain.ONCHAIN, "julc"));
        assertTrue(r.ok(), r.diagnostics().toString());
        assertFalse(r.contracts().get(0).scriptCborHex().isEmpty());
    }

    @Test
    void unmarkedDslJava_givenAsJava_isJsc1405() throws Exception {
        Toolchain.Generated g = lowered(false);
        assertFalse(org.julclang.state.processor.OnchainMarker.marked(g.java()));
        assertTrue(g.java().contains("GENERATED from Counter2.jsc by julc-state-dsl"), "the provenance line");
        assertRefused(AikenToolchain.build(Map.of(g.javaFile(), g.java()), Map.of()), "without the Aiken marker");
        // The same Java with its provenance line edited away is hand-written Java: JuLC's validator, as in the processor.
        String handWritten = g.java().replace("GENERATED from Counter2.jsc by julc-state-dsl", "Written by hand");
        assertHandWrittenBuilds(g.javaFile(), handWritten);
    }

    /**
     * Review C15: only the contract's own documentation counts. Counter2's Java without its class Javadoc (hand-written)
     * builds with JuLC, under {@code aiken} and {@code julc}, with the provenance line or the marker in a comment after
     * the class, in a string literal, in a nested declaration's Javadoc, or in a line comment before the class; in the
     * class's own Javadoc it is refused.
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
        String marker = org.julclang.state.processor.OnchainMarker.AIKEN_MARKER + " " + "ab".repeat(32);
        int close = bare.lastIndexOf('}');
        int classStart = bare.indexOf("@StateContract");
        assertTrue(classStart > 0, "the contract's annotation");
        assertHandWrittenBuilds(g.javaFile(), bare);
        assertHandWrittenBuilds(g.javaFile(), bare + "\n// " + provenance + "\n");
        assertHandWrittenBuilds(g.javaFile(), bare + "\n/** " + marker + " */\n");
        assertHandWrittenBuilds(g.javaFile(), bare.substring(0, close) + "    static final String NOTE = \"" + provenance + "\";\n"
                + "    /** " + provenance + " " + marker + " */\n    public record Note(java.math.BigInteger n) {}\n}\n");
        assertHandWrittenBuilds(g.javaFile(), bare.substring(0, classStart) + "// " + provenance + "\n" + bare.substring(classStart));
        // In the contract's own Javadoc it decides.
        String own = bare.substring(0, classStart) + "/** " + provenance + " */\n" + bare.substring(classStart);
        assertRefused(AikenToolchain.build(Map.of(g.javaFile(), own), Map.of()), "without the Aiken marker");
        String ownMarked = bare.substring(0, classStart) + "/**\n * " + marker + "\n */\n" + bare.substring(classStart);
        assertRefused(Toolchain.build(Map.of(g.javaFile(), ownMarked), Map.of()), "carries the Aiken marker");
    }

    static void assertHandWrittenBuilds(String file, String java) {
        AikenToolchain.Built hand = AikenToolchain.build(Map.of(file, java), Map.of());
        assertTrue(hand.ok(), hand.result().diagnostics().toString());
        assertTrue(hand.pending().isEmpty());
        assertFalse(hand.result().contracts().get(0).scriptCborHex().isEmpty(), "hand-written Java keeps JuLC's validator");
        Toolchain.Result julc = Toolchain.build(Map.of(file, java), Map.of());
        assertTrue(julc.ok(), julc.diagnostics().toString());
    }

    @Test
    void leadingDocComments_readOnlyTheCommentsBeforeTheDeclaration() {
        String text = "package p;\n/** other */\nclass A {}\n\n/** one */\n// a line\n/* block */\n/** two */\n@X\nclass B {}";
        assertEquals("/** one */\n/** two */", AttributedEnvironment.leadingDocComments(text, text.indexOf("@X")));
        assertNull(AttributedEnvironment.leadingDocComments("class A {} class B {}", "class A {} ".length()));
        String literal = "String s = \"/** x */\"; class B {}";
        assertNull(AttributedEnvironment.leadingDocComments(literal, literal.indexOf("class B")));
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

    // ------------------------------------------------------------------ phase two's provenance (C8/R9, C12/R13)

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

        // Codex's mixed input: Counter2 with another guard (by > 1000: the same name, the same wire types). Its phase one
        // with the original's compiled result, and the original with the edited one's: refused, nothing attached.
        Map<String, String> editedFiles = new HashMap<>(counter2());
        editedFiles.put(PKG + "Counter2.jsc", editedFiles.get(PKG + "Counter2.jsc").replace("require(by > 0,", "require(by > 1000,"));
        AikenToolchain.Built edited = AikenToolchain.build(editedFiles, Map.of());
        assertTrue(edited.ok(), edited.result().diagnostics().toString());
        assertNotEquals(built.projectTreeHash(), edited.projectTreeHash());
        assertMismatch(AikenToolchain.attachScripts(edited, own), "another Aiken project");
        AikenToolchain.Compiled theirs = AikenToolchain.compile(edited, compiler, work.resolve("edited"));
        assertNotEquals(own.blueprintSha256(), theirs.blueprintSha256());
        assertMismatch(AikenToolchain.attachScripts(built, theirs), "another Aiken project");
        assertTrue(AikenToolchain.attachScripts(edited, theirs).result().ok());
        assertMismatch(AikenToolchain.attachScripts(built, null), "nothing was compiled");

        // A default compiled result on a traced phase one, and the reverse: refused (both compact, D7; the traced project's
        // validators differ).
        AikenToolchain.Built traced = AikenToolchain.build(counter2(), Map.of("joust.traces", "true"));
        AikenToolchain.Compiled tracedCompiled = AikenToolchain.compile(traced, compiler, work.resolve("traced"));
        assertEquals(AikenCompiler.TraceLevel.COMPACT, tracedCompiled.traceLevel());
        assertEquals(AikenCompiler.TraceLevel.COMPACT.flag(), tracedCompiled.record().traceLevel());
        assertMismatch(AikenToolchain.attachScripts(traced, own), "another Aiken project");
        assertMismatch(AikenToolchain.attachScripts(built, tracedCompiled), "another Aiken project");
        assertTrue(AikenToolchain.attachScripts(traced, tracedCompiled).result().ok());

        // A reused directory: the original compiled into a directory, which is then emptied and used for the edited
        // build. The retained result still attaches the original's script, and the edited one's never attaches to it.
        Path shared = work.resolve("shared");
        AikenToolchain.Compiled first = AikenToolchain.compile(built, compiler, shared);
        deleteContents(shared);
        AikenToolchain.Compiled second = AikenToolchain.compile(edited, compiler, shared);
        AikenToolchain.Attached again = AikenToolchain.attachScripts(built, first);
        assertTrue(again.result().ok(), again.result().diagnostics().toString());
        assertEquals(ownHash, again.result().contracts().get(0).scriptHash(), "the retained result is the original's");
        assertEquals(ok.resources(), again.resources());
        assertMismatch(AikenToolchain.attachScripts(built, second), "another Aiken project");

        // compileAndAttach: the same path.
        assertEquals(ok.resources(), AikenToolchain.compileAndAttach(built, compiler, work.resolve("both")).resources());
    }

    static void deleteContents(Path dir) throws Exception {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) if (!p.equals(dir)) Files.delete(p);
        }
    }

    static void assertMismatch(AikenToolchain.Attached a, String fragment) {
        assertFalse(a.result().ok());
        assertTrue(a.resources().isEmpty(), "no resources from a result of another build");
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

    // ------------------------------------------------------------------ the size warning (R5), test-only injection

    @Test
    void anAikenScriptOverTheRuntimesLimit_isWarnedAtBuildTime(@TempDir Path work) throws Exception {
        // No .jsc contract the Aiken backend admits compiles past 15,000 bytes, so phase two is handed, through the
        // package-private test-only boundary (attachUnchecked: no public caller can do this), Counter2's own blueprint with
        // its program padded past the limit and its hash recomputed. The project and the trace level are phase one's.
        AikenCompiler compiler = compiler();
        AikenToolchain.Built built = AikenToolchain.build(counter2(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Compiled own = AikenToolchain.compile(built, compiler, work.resolve("own"));
        String json = Files.readString(work.resolve("own/plutus.json"));
        Blueprint.Validator v = Blueprint.parse(json).validator(built.pending().get(0).prepared().validator().blueprintName());
        String code = v.compiledCode(), hash = v.hash();
        byte[] flat = flat(HexFormat.of().parseHex(code));
        int size = JscV2.RUNTIME_SCRIPT_LIMIT + 200;
        byte[] padded = java.util.Arrays.copyOf(flat, size);
        byte[] cbor = new byte[3 + size];
        cbor[0] = 0x59;
        cbor[1] = (byte) (size >> 8);
        cbor[2] = (byte) size;
        System.arraycopy(padded, 0, cbor, 3, size);
        byte[] tagged = new byte[cbor.length + 1];
        tagged[0] = 0x03;
        System.arraycopy(cbor, 0, tagged, 1, cbor.length);
        String bigCode = HexFormat.of().formatHex(cbor), bigHash = HexFormat.of().formatHex(Blake2bUtil.blake2bHash224(tagged));
        Blueprint big = Blueprint.parse(json.replace(code, bigCode).replace(hash, bigHash));
        AikenToolchain.Attached a = AikenToolchain.attachUnchecked(built, big, own.record());
        assertTrue(a.result().ok(), "a warning, not an error: " + a.result().diagnostics());
        var w = a.result().diagnostics().stream().filter(d -> "JSC9015".equals(d.code())).findFirst()
                .orElseThrow(() -> new AssertionError("no JSC9015: " + a.result().diagnostics()));
        assertEquals(Toolchain.Severity.WARNING, w.severity());
        assertTrue(w.message().contains("Counter2") && w.message().contains(size + " bytes"), w.message());
        assertEquals(size, a.result().contracts().get(0).scriptSizeBytes());
        // Its own script, under the limit, is not warned.
        AikenToolchain.Attached small = AikenToolchain.attachScripts(built, own);
        assertTrue(small.result().diagnostics().stream().noneMatch(d -> "JSC9015".equals(d.code())), small.result().diagnostics().toString());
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
