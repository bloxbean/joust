package org.julclang.state.toolchain;

import com.bloxbean.cardano.client.crypto.Blake2bUtil;
import org.julclang.state.aiken.AikenBuild;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.dsl.v2.JscV2;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 M2c: the toolchain's two phases refuse what the processor refuses, and phase two attaches only the blueprint of
 * phase one's own project (review round r1 on #242):
 * <ul>
 *   <li>C1/R3: dsl-generated Java given to {@link AikenToolchain#build} as a {@code .java} file, with the Aiken marker or
 *   without it, is refused (JSC1405) and never built with JuLC, as the processor refuses it;</li>
 *   <li>C8/R9: {@link AikenToolchain#attachScripts} refuses a blueprint of another project (its tree hash), another trace
 *   level, or a directory changed after its build (JSC1404) and attaches nothing;</li>
 *   <li>R5: a script over the runtime's limit is warned at build time (JSC9015), measured on the Aiken script.</li>
 * </ul>
 */
class AikenToolchainPhasesTest {

    static final String PKG = "org/julclang/state/examples/dsl/";
    static final Path EXAMPLES = Path.of("../examples/dsl/src/main/jsc/" + PKG);

    static Map<String, String> counter2() throws Exception {
        return Map.of(PKG + "Counter2.jsc", Files.readString(EXAMPLES.resolve("Counter2.jsc")));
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
        var d = built.result().diagnostics().stream().filter(x -> "JSC1405".equals(x.code())).findFirst()
                .orElseThrow(() -> new AssertionError("no JSC1405: " + built.result().diagnostics()));
        assertEquals(Toolchain.Severity.ERROR, d.severity());
        assertTrue(d.message().contains(fragment), d.message());
        assertTrue(d.message().contains("org.julclang.state.examples.dsl.Counter2"), d.message());
        for (Toolchain.Contract c : built.result().contracts()) {
            assertEquals("", c.scriptCborHex(), c.name() + ": no JuLC script for a contract refused under aiken");
        }
    }

    @Test
    void markedDslJava_givenAsJava_isJsc1405() throws Exception {
        // What generateJsc --onchain aiken writes: the Java with the Aiken marker (and the dsl's provenance line).
        AikenToolchain.Built lowered = AikenToolchain.build(counter2(), Map.of());
        assertTrue(lowered.ok(), lowered.result().diagnostics().toString());
        Toolchain.Generated g = lowered.result().generated().stream().filter(x -> x.javaFile().endsWith("Counter2.java")).findFirst().orElseThrow();
        assertTrue(org.julclang.state.processor.AikenContracts.marked(g.java()), "the lowered Java carries the marker");
        assertRefused(AikenToolchain.build(Map.of(g.javaFile(), g.java()), Map.of()), "carries the Aiken marker");
    }

    @Test
    void unmarkedDslJava_givenAsJava_isJsc1405() throws Exception {
        // What generateJsc writes for JuLC: the dsl's provenance line, no marker.
        Toolchain.Result julc = Toolchain.build(counter2(), Map.of());
        assertTrue(julc.ok(), julc.diagnostics().toString());
        Toolchain.Generated g = julc.generated().stream().filter(x -> x.javaFile().endsWith("Counter2.java")).findFirst().orElseThrow();
        assertFalse(org.julclang.state.processor.AikenContracts.marked(g.java()));
        assertTrue(g.java().contains("GENERATED from Counter2.jsc by julc-state-dsl"), "the provenance line");
        assertRefused(AikenToolchain.build(Map.of(g.javaFile(), g.java()), Map.of()), "without the Aiken marker");
        // The same Java with its provenance line edited away is hand-written Java: JuLC's validator, as in the processor.
        String handWritten = g.java().replace("GENERATED from Counter2.jsc by julc-state-dsl", "Written by hand");
        AikenToolchain.Built hand = AikenToolchain.build(Map.of(g.javaFile(), handWritten), Map.of());
        assertTrue(hand.ok(), hand.result().diagnostics().toString());
        assertTrue(hand.pending().isEmpty());
        assertFalse(hand.result().contracts().get(0).scriptCborHex().isEmpty(), "hand-written Java keeps JuLC's validator");
    }

    @Test
    void phaseTwo_refusesAnotherProjectsBlueprint_anotherTraceLevel_andAChangedDirectory(@TempDir Path work) throws Exception {
        AikenCompiler compiler = compiler();
        AikenToolchain.Built built = AikenToolchain.build(counter2(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Pending p = built.pending().get(0);
        AikenBuild.Result own = AikenBuild.build(compiler, built.project(), work.resolve("own"), p.prepared().validator().blueprintName(),
                p.prepared().holder(), built.traceLevel());
        AikenToolchain.Attached ok = AikenToolchain.attachScripts(built, own);
        assertTrue(ok.result().ok(), ok.result().diagnostics().toString());
        assertFalse(ok.resources().isEmpty());

        // Another project: Counter2 with another guard (the same validator name, the same wire types).
        String edited = Files.readString(EXAMPLES.resolve("Counter2.jsc")).replace("require(by > 0,", "require(by > 1,");
        AikenToolchain.Built other = AikenToolchain.build(Map.of(PKG + "Counter2.jsc", edited), Map.of());
        assertTrue(other.ok(), other.result().diagnostics().toString());
        assertNotEquals(built.projectTreeHash(), other.projectTreeHash());
        AikenBuild.Result theirs = AikenBuild.build(compiler, other.project(), work.resolve("other"), p.prepared().validator().blueprintName(),
                p.prepared().holder(), other.traceLevel());
        assertNotEquals(own.validator().hash(), theirs.validator().hash(), "another script under the same name");
        assertMismatch(AikenToolchain.attachScripts(built, theirs), "another Aiken project");
        assertMismatch(AikenToolchain.attachScripts(built, other.projectTreeHash(), theirs.blueprint(), theirs.record()), "another Aiken project");
        assertMismatch(AikenToolchain.attachScripts(built, null, own.blueprint(), own.record()), "another Aiken project");

        // Another trace level: phase one's own project compiled at compact, where phase one asked for silent; and the
        // project of a traced phase one (whose sources differ too: the traced validator's checks).
        AikenBuild.Result compact = AikenBuild.build(compiler, built.project(), work.resolve("compact"), p.prepared().validator().blueprintName(),
                p.prepared().holder(), AikenCompiler.TraceLevel.COMPACT);
        assertNotEquals(own.validator().hash(), compact.validator().hash(), "another script at another trace level");
        assertMismatch(AikenToolchain.attachScripts(built, compact), "trace level");
        AikenToolchain.Built traced = AikenToolchain.build(counter2(), Map.of("joust.traces", "true"));
        AikenBuild.Result tracedBuild = AikenBuild.build(compiler, traced.project(), work.resolve("traced"), p.prepared().validator().blueprintName(),
                p.prepared().holder(), traced.traceLevel());
        assertTrue(AikenToolchain.attachScripts(traced, tracedBuild).result().ok(), "the traced build's own blueprint");
        assertMismatch(AikenToolchain.attachScripts(built, tracedBuild), "another Aiken project");
        assertMismatch(AikenToolchain.attachScripts(built, built.projectTreeHash(), tracedBuild.blueprint(), tracedBuild.record()), "trace level");
        assertMismatch(AikenToolchain.attachScripts(traced, own), "another Aiken project");

        // A directory changed after its build (a source edited, or a validator added) is not phase one's project.
        Path transitions = own.projectDir().resolve(p.prepared().binding().transitionsPath());
        Files.writeString(transitions, Files.readString(transitions) + "\n// edited after the build\n");
        assertMismatch(AikenToolchain.attachScripts(built, own), "another Aiken project");
        AikenBuild.Result again = AikenBuild.build(compiler, built.project(), work.resolve("again"), p.prepared().validator().blueprintName(),
                p.prepared().holder(), built.traceLevel());
        Files.writeString(again.projectDir().resolve("validators/extra.ak"), "validator extra {\n  else(_) {\n    True\n  }\n}\n");
        assertMismatch(AikenToolchain.attachScripts(built, again), "another Aiken project");
    }

    static void assertMismatch(AikenToolchain.Attached a, String fragment) {
        assertFalse(a.result().ok());
        assertTrue(a.resources().isEmpty(), "no resources from a blueprint of another build");
        var d = a.result().diagnostics().stream().filter(x -> "JSC1404".equals(x.code())).findFirst()
                .orElseThrow(() -> new AssertionError("no JSC1404: " + a.result().diagnostics()));
        assertTrue(d.message().contains(fragment), d.message());
        for (Toolchain.Contract c : a.result().contracts()) assertEquals("", c.scriptCborHex(), "no script attached");
    }

    @Test
    void anAikenScriptOverTheRuntimesLimit_isWarnedAtBuildTime(@TempDir Path work) throws Exception {
        // No .jsc contract the Aiken backend admits today compiles past 15,000 bytes (Aiken's scripts are smaller than
        // JuLC's), so the blueprint phase two is handed carries a larger program: Counter2's own, padded past the limit,
        // with its hash recomputed. The project and the trace level are phase one's; only the size differs.
        AikenCompiler compiler = compiler();
        AikenToolchain.Built built = AikenToolchain.build(counter2(), Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        AikenToolchain.Pending p = built.pending().get(0);
        AikenBuild.Result own = AikenBuild.build(compiler, built.project(), work.resolve("own"), p.prepared().validator().blueprintName(),
                p.prepared().holder(), built.traceLevel());
        String json = Files.readString(own.projectDir().resolve("plutus.json"));
        String code = own.validator().compiledCode(), hash = own.validator().hash();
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
        AikenToolchain.Attached a = AikenToolchain.attachScripts(built, built.projectTreeHash(), big, own.record());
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
