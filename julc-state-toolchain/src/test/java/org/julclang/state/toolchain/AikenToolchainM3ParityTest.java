package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 M3c: the toolchain's two phases yield the Gradle path's artefacts for the M3 contracts, byte for byte: every
 * hand-off file, build record, pin and description examples:dsl-aiken-m3 built (its 30 M3 contracts and Oracle, which
 * five of them import), as {@link AikenToolchainParityTest} checks examples:dsl-aiken's. Run by {@code aikenLegM3Test}
 * ({@code joust.aiken.leg.m3classes}); skipped without the compiler, a failure under {@code joust.aiken.required}.
 */
class AikenToolchainM3ParityTest {

    static final Path SYNCED = Path.of("../examples/dsl-aiken-m3/build/jsc/src/" + AikenToolchainParityTest.PKG);

    @Test
    void theTwoPhasesYieldTheGradleBuildsArtefacts_forTheM3Contracts(@TempDir Path work) throws Exception {
        AikenToolchainParityTest.compiler();
        String p = System.getProperty("joust.aiken.leg.m3classes");
        assumeTrue(p != null, "run by aikenLegM3Test (joust.aiken.leg.m3classes)");
        Path classes = Path.of(p);
        if (!Files.isDirectory(classes.resolve("META-INF/joust/onchain"))) {
            if (AikenToolchainParityTest.REQUIRED) fail("examples:dsl-aiken-m3 built no Aiken validators (" + classes + ")");
            assumeTrue(false, "examples:dsl-aiken-m3 is not built with the Aiken backend: " + classes);
        }
        AikenToolchainParityTest.compare(classes, SYNCED, 31, "M3c toolchain", work);
    }
}
