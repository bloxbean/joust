package org.julclang.state.toolchain;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.aiken.BuildRecord;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 D6 (M2c): the toolchain's two phases under the Aiken backend yield the Gradle path's artefacts, byte for byte.
 * {@link AikenToolchain#build} (phase one: the lowering, the generators, the Aiken validators, the project) over the
 * .jsc files examples:dsl-aiken builds, then the pinned compiler, then {@link AikenToolchain#attachScripts} (phase two):
 * every hand-off file ({@code META-INF/plutus/…plutus.json}) and build record ({@code META-INF/joust/onchain/…}) equals
 * what the processor wrote for examples:dsl-aiken, as does each description; the result's scripts and hashes are the
 * hand-off's. Run by {@code aikenLegTest} (examples:dsl-aiken's classes, {@code joust.aiken.leg.classes}); skipped without
 * the compiler, a failure under {@code joust.aiken.required}.
 */
class AikenToolchainParityTest {

    static final boolean REQUIRED = Boolean.getBoolean("joust.aiken.required");
    static final String PKG = "org/julclang/state/examples/dsl/";
    static final Path SYNCED = Path.of("../examples/dsl-aiken/build/jsc/src/" + PKG);
    static AikenCompiler compiler;

    static AikenCompiler compiler() {
        AikenCompiler c = AikenTestCompiler.find();
        assumeTrue(c != null, "Aiken " + AikenPins.COMPILER_VERSION + " is not available: " + AikenTestCompiler.missing());
        return c;
    }

    static Path classes() {
        // Only under aikenLegTest, which builds examples:dsl-aiken first (the test task would read whatever is there).
        String p = System.getProperty("joust.aiken.leg.classes");
        assumeTrue(p != null, "run by aikenLegTest (joust.aiken.leg.classes)");
        Path c = Path.of(p);
        if (!Files.isDirectory(c.resolve("META-INF/joust/onchain"))) {
            if (REQUIRED) fail("examples:dsl-aiken built no Aiken validators (" + c + ")");
            assumeTrue(false, "examples:dsl-aiken is not built with the Aiken backend: " + c);
        }
        return c;
    }

    @BeforeAll
    static void find() {
        compiler = compiler();
    }

    @Test
    void theTwoPhasesYieldTheGradleBuildsArtefacts(@TempDir Path work) throws Exception {
        Path gradle = classes();
        var files = new LinkedHashMap<String, String>();
        try (Stream<Path> s = Files.list(SYNCED)) {
            // Each .jsc file with its committed ABI manifest (review C14 on #242: the JVM build checks them as generateJsc does).
            for (Path p : s.filter(f -> f.toString().endsWith(".jsc") || f.toString().endsWith(".abi.json")).sorted().toList()) {
                files.put(PKG + p.getFileName(), Files.readString(p));
            }
        }
        long jsc = files.keySet().stream().filter(f -> f.endsWith(".jsc")).count();
        assertTrue(jsc >= 9, files.keySet().toString());

        // The producer's trace level (review C6 on #242): every build record of examples:dsl-aiken names the one it was
        // built at, which must be the one aikenLegTest forwards (-Pjoust.traces), and phase one is asked for it.
        var levels = new TreeSet<String>();
        try (Stream<Path> s = Files.list(gradle.resolve("META-INF/joust/onchain"))) {
            for (Path p : s.filter(f -> f.toString().endsWith(".json")).toList()) levels.add(BuildRecord.parse(Files.readString(p)).traceLevel());
        }
        // Every build is -t compact (#230 review round 4, D7): the records cannot tell a traced build, whose validators name
        // their checks, from a default one; the forwarded flag does, and the script hashes compared below check it.
        assertEquals(java.util.Set.of(org.julclang.state.aiken.AikenCompiler.TraceLevel.COMPACT.flag()), levels,
                "examples:dsl-aiken's build records name the compact trace level");
        String forwarded = System.getProperty("joust.aiken.traces");
        assertNotNull(forwarded, "aikenLegTest forwards the producer's trace level (joust.aiken.traces)");
        boolean traces = Boolean.parseBoolean(forwarded);

        // Phase one: everything but the scripts.
        AikenToolchain.Built built = AikenToolchain.build(files, traces ? Map.of("joust.traces", "true") : Map.of());
        assertEquals(levels.first(), built.traceLevel().flag());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        assertEquals(jsc, built.pending().size(), "every .jsc contract waits for its Aiken script");
        for (Toolchain.Contract c : built.result().contracts()) {
            assertEquals("", c.scriptCborHex(), c.name() + ": no script before phase two");
        }

        // The caller's step, then phase two.
        AikenToolchain.Attached attached = AikenToolchain.compileAndAttach(built, compiler, work.resolve("aiken"));
        assertTrue(attached.result().ok(), attached.result().diagnostics().toString());

        var problems = new ArrayList<String>();
        var written = new TreeSet<String>();
        try (Stream<Path> s = Files.walk(gradle.resolve("META-INF"))) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                String rel = gradle.relativize(p).toString().replace('\\', '/');
                if (rel.startsWith("META-INF/plutus/") || rel.startsWith("META-INF/joust/onchain/")) written.add(rel);
            }
        }
        assertEquals(written, new TreeSet<>(attached.resources().keySet()), "the hand-off files and build records of both paths");
        attached.resources().forEach((path, text) -> {
            try {
                if (!Files.readString(gradle.resolve(path)).equals(text)) problems.add(path + " differs");
            } catch (Exception e) {
                problems.add(path + ": " + e);
            }
        });
        for (Toolchain.Contract c : attached.result().contracts()) {
            String fq = c.packageName() + "." + c.name();
            String record = Files.readString(gradle.resolve("META-INF/joust/onchain/" + fq + ".json"));
            BuildRecord r = BuildRecord.parse(record);
            if (!c.scriptHash().isEmpty() && !c.scriptHash().equals(r.scriptHash())) problems.add(fq + ": script hash " + c.scriptHash() + " != " + r.scriptHash());
            if (c.scriptCborHex().isEmpty()) problems.add(fq + ": no script after phase two");
            String description = Files.readString(gradle.resolve("META-INF/joust/" + fq + ".json"));
            if (!description.equals(c.descriptionJson())) problems.add(fq + ": the description differs");
            if (!r.traceLevel().equals(built.traceLevel().flag())) problems.add(fq + ": the record's trace level " + r.traceLevel());
            problems.addAll(manifestProblems(c));
            System.out.println("[M2c toolchain] " + c.name() + ": " + c.scriptSizeBytes() + " bytes, " + c.scriptHash());
        }
        assertEquals(List.of(), problems);
        System.out.println("[M2c toolchain] " + attached.result().contracts().size() + " contracts (trace level " + levels.first() + "): "
                + attached.resources().size() + " hand-off files and build records byte-identical to examples:dsl-aiken's");
    }

    /**
     * Review R5 on #242: a contract built with the Aiken backend carries its program manifest (ADR-0020 D8), and the
     * manifest names that contract, its own script (the blake2b-256 of the Aiken script's CBOR, never JuLC's) and its
     * description. Empty when it does.
     */
    static List<String> manifestProblems(Toolchain.Contract c) {
        String fq = c.packageName() + "." + c.name();
        var problems = new ArrayList<String>();
        if (c.transitions() == null || c.transitions().isEmpty()) return problems;   // no transition programs, no manifest
        String m = c.manifestJson();
        if (m == null || m.isBlank()) {
            problems.add(fq + ": no program manifest");
            return problems;
        }
        String script = AikenToolchainCorpusParityTest.field(m, "script");
        if (!Manifests.hashHex(c.scriptCborHex()).equals(script)) {
            problems.add(fq + ": the manifest's script " + script + " is not the blake2b-256 of the Aiken script (" + Manifests.hashHex(c.scriptCborHex()) + ")");
        }
        String contract = AikenToolchainCorpusParityTest.field(m, "contract");
        if (!fq.equals(contract) && !c.name().equals(contract)) problems.add(fq + ": the manifest names the contract " + contract);
        String description = AikenToolchainCorpusParityTest.field(m, "description");
        if (!Manifests.hash(CanonicalJson.utf8(c.descriptionJson())).equals(description)) problems.add(fq + ": the manifest's description hash");
        return problems;
    }
}
