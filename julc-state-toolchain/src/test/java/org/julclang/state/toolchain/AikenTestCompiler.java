package org.julclang.state.toolchain;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * The pinned Aiken compiler for this module's tests, found as julc-state-aiken's tests find it: {@code -Pjoust.aiken}
 * (system property {@code joust.aiken}), else {@code JOUST_AIKEN}, else {@code aiken} on PATH; only when none of these is
 * configured, aikup's {@code ~/.aiken/bin/aiken}. Absent or not the pin: null, or a failure under
 * {@code joust.aiken.required} (no silent skip, ADR-0026 D10).
 */
final class AikenTestCompiler {
    private AikenTestCompiler() {}

    static final boolean REQUIRED = Boolean.getBoolean("joust.aiken.required");
    private static AikenCompiler found;
    private static String missing;

    static synchronized AikenCompiler find() {
        if (found != null) return found;
        // Review R11 on #242: under required, every call fails, never only the first (a later test would skip).
        if (missing != null) {
            if (REQUIRED) fail("the pinned Aiken compiler is required (joust.aiken.required=true): " + missing);
            return null;
        }
        // -Pjoust.quick (gradle/joust-quick.gradle): the backend is off, whatever compiler is installed.
        if (Boolean.getBoolean("joust.aiken.off")) {
            missing = "the Aiken backend is off (-Pjoust.quick)";
            if (REQUIRED) fail("the pinned Aiken compiler is required (joust.aiken.required=true), but joust.aiken.off is set");
            return null;
        }
        String explicit = System.getProperty("joust.aiken");
        AikenException why;
        try {
            return found = AikenCompiler.locate(explicit == null || explicit.isBlank() ? null : Path.of(explicit));
        } catch (AikenException e) {
            why = e;
        }
        Path aikup = Path.of(System.getProperty("user.home"), ".aiken", "bin", "aiken");
        String env = System.getenv("JOUST_AIKEN");
        if (explicit == null && (env == null || env.isBlank()) && Files.isExecutable(aikup)) {
            try {
                return found = AikenCompiler.at(aikup);
            } catch (AikenException e) {
                why = e;
            }
        }
        missing = why.getMessage();
        if (REQUIRED) fail("the pinned Aiken compiler is required (joust.aiken.required=true): " + missing, why);
        return null;
    }

    /** Why there is no compiler (after {@link #find} returned null). */
    static String missing() {
        return missing;
    }
}
