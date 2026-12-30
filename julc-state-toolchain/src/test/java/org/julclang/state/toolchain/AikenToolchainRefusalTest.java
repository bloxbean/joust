package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 Q5: {@link Toolchain#build} (the toolchain the Web Image reaches) never builds with Aiken: under
 * {@code joust.onchain=aiken} it refuses, naming {@link AikenToolchain}, the JVM's two phases.
 */
class AikenToolchainRefusalTest {

    @Test
    void theToolchainRefusesTheAikenBackend() {
        var r = Toolchain.build(Map.of("org/julclang/state/examples/dsl/Counter2.jsc", "jsc 1\npackage org.julclang.state.examples.dsl\n"),
                Map.of(Toolchain.ONCHAIN, "aiken"));
        assertFalse(r.ok());
        assertEquals(1, r.diagnostics().size(), r.diagnostics().toString());
        var d = r.diagnostics().get(0);
        assertEquals("JSC1401", d.code());
        assertTrue(d.message().contains("AikenToolchain"), d.message());
    }
}
