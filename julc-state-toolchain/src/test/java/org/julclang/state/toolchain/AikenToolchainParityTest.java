package org.julclang.state.toolchain;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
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

    /** The pinned compiler, found as julc-state-aiken's tests find it (aikup's only when nothing is configured). */
    static AikenCompiler compiler() {
        String explicit = System.getProperty("joust.aiken");
        AikenException missing;
        try {
            return AikenCompiler.locate(explicit == null || explicit.isBlank() ? null : Path.of(explicit));
        } catch (AikenException e) {
            missing = e;
        }
        Path aikup = Path.of(System.getProperty("user.home"), ".aiken", "bin", "aiken");
        String env = System.getenv("JOUST_AIKEN");
        if (explicit == null && (env == null || env.isBlank()) && Files.isExecutable(aikup)) {
            try {
                return AikenCompiler.at(aikup);
            } catch (AikenException e) {
                missing = e;
            }
        }
        if (REQUIRED) fail("the pinned Aiken compiler is required (joust.aiken.required=true): " + missing.getMessage(), missing);
        assumeTrue(false, "Aiken " + AikenPins.COMPILER_VERSION + " is not available: " + missing.getMessage());
        return null;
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
            for (Path p : s.filter(f -> f.toString().endsWith(".jsc")).sorted().toList()) {
                files.put(PKG + p.getFileName(), Files.readString(p));
            }
        }
        assertTrue(files.size() >= 9, files.keySet().toString());

        // Phase one: everything but the scripts.
        AikenToolchain.Built built = AikenToolchain.build(files, Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        assertEquals(files.size(), built.pending().size(), "every .jsc contract waits for its Aiken script");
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
            System.out.println("[M2c toolchain] " + c.name() + ": " + c.scriptSizeBytes() + " bytes, " + c.scriptHash());
        }
        assertEquals(List.of(), problems);
        System.out.println("[M2c toolchain] " + attached.result().contracts().size() + " contracts: " + attached.resources().size()
                + " hand-off files and build records byte-identical to examples:dsl-aiken's");
    }
}
