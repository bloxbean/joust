package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 M4b: the toolchain's two phases yield the Gradle path's artefacts for the M4 contracts, byte for byte: every
 * hand-off file, build record, pin and description examples:dsl-aiken-m4 built (its 11 M4 contracts, Oracle, which MapInbox imports, the test-only probe Drawers (#262 r13) and fees.jsc,
 * which Shop imports), as {@link AikenToolchainParityTest} checks examples:dsl-aiken's. Run by {@code aikenLegM4Test}
 * ({@code joust.aiken.leg.m4classes}); skipped without the compiler, a failure under {@code joust.aiken.required}.
 */
class AikenToolchainM4ParityTest {

    static final Path SYNCED = Path.of("../examples/dsl-aiken-m4/build/jsc/src/" + AikenToolchainParityTest.PKG);

    @Test
    void theTwoPhasesYieldTheGradleBuildsArtefacts_forTheM4Contracts(@TempDir Path work) throws Exception {
        AikenToolchainParityTest.compiler();
        String p = System.getProperty("joust.aiken.leg.m4classes");
        assumeTrue(p != null, "run by aikenLegM4Test (joust.aiken.leg.m4classes)");
        Path classes = Path.of(p);
        if (!Files.isDirectory(classes.resolve("META-INF/joust/onchain"))) {
            if (AikenToolchainParityTest.REQUIRED) fail("examples:dsl-aiken-m4 built no Aiken validators (" + classes + ")");
            assumeTrue(false, "examples:dsl-aiken-m4 is not built with the Aiken backend: " + classes);
        }
        AikenToolchainParityTest.compare(classes, SYNCED, 13, "M4b toolchain", work);
    }
}
