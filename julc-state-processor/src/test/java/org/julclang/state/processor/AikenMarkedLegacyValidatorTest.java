package org.julclang.state.processor;

import org.julclang.state.dsl.JscMain;
import org.junit.jupiter.api.Test;

import javax.annotation.processing.Processor;
import javax.tools.JavaFileObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Codex C37 on #238 (M1's D23 on #230, fixed in m1c round 7): a mark on a JuLC validator or library exempted it from the
 * reference check, so JuLC compiled a validator using an Aiken-path contract. This is Codex's case on the M2 path: ByteGt
 * lowered from {@code .jsc} for the Aiken backend, with a {@code @MultiValidator} {@code Legacy} that uses it, the mark
 * imported by its simple name as in the review, and a marked {@code @OnchainLibrary} that uses the same contract. Both
 * processor orders. Marked or not, each is refused (JSC1405) for what it uses, and a mark on either is refused for itself.
 */
class AikenMarkedLegacyValidatorTest {

    static final String SHA = "a".repeat(64);

    static String legacy(boolean marked) {
        return """
                package t.dsl;
                import java.math.BigInteger;
                import org.julclang.state.api.OnchainBinding;
                import org.julclang.stdlib.annotation.Entrypoint;
                import org.julclang.stdlib.annotation.MultiValidator;
                import org.julclang.stdlib.annotation.Purpose;
                %s@MultiValidator
                public class Legacy {
                    @Entrypoint(purpose = Purpose.SPEND)
                    public static boolean spend(ByteGt.State s, BigInteger c) { return s.n().signum() >= 0; }
                }
                """.formatted(marked ? "@OnchainBinding(backend = \"aiken\", sha256 = \"" + SHA + "\")\n" : "");
    }

    static final String MARKED_LIBRARY = """
            package t.dsl;
            import java.math.BigInteger;
            import org.julclang.state.api.OnchainBinding;
            import org.julclang.stdlib.annotation.OnchainLibrary;
            @OnchainBinding(backend = "aiken", sha256 = "%s")
            @OnchainLibrary
            public class Lib {
                public static BigInteger n(ByteGt.State s) { return s.n(); }
            }
            """.formatted(SHA);

    record Lowered(List<JavaFileObject> sources, Path emitted) {}

    static Lowered byteGt() throws Exception {
        Path dir = AikenTestSupport.tempDir("joust-aiken-c37-");
        Path src = dir.resolve("src/t/dsl");
        Files.createDirectories(src);
        Files.writeString(src.resolve("ByteGt.jsc"), AikenOperandOrderDifferentialTest.BYTE_GT);
        Path java = dir.resolve("java"), emitted = dir.resolve("aiken");
        assertEquals(0, JscMain.run(new String[]{dir.resolve("src").toString(), java.toString(), "--accept-abi", "--onchain", "aiken",
                "--aiken-out", emitted.toString()}), "jsc --onchain aiken");
        var sources = new ArrayList<JavaFileObject>();
        try (var files = Files.walk(java)) {
            for (Path f : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                sources.add(AikenTestSupport.source(java.relativize(f).toString(), Files.readString(f)));
            }
        }
        return new Lowered(sources, emitted);
    }

    static List<List<Processor>> bothOrders() {
        return OnchainBindingResolutionTest.bothOrders();
    }

    @Test
    void aLegacyValidatorUsingAnAikenContract_isRefused_markedOrNot_inBothOrders() throws Exception {
        var lowered = byteGt();
        for (boolean marked : List.of(false, true)) {
            for (var ps : bothOrders()) {
                var sources = new ArrayList<>(lowered.sources());
                sources.add(AikenTestSupport.source("t/dsl/Legacy.java", legacy(marked)));
                var r = AikenTestSupport.compile(sources, List.of("-Ajoust.aiken.emitted=" + lowered.emitted(), OnchainBindingResolutionTest.NO_COMPILER), ps);
                String where = OnchainBindingResolutionTest.order(ps) + (marked ? "marked: " : "unmarked: ") + r.errors();
                assertFalse(r.success(), where);
                assertTrue(r.hasError("error[JSC1405]: t.dsl.Legacy would be compiled by JuLC, but it uses [t.dsl.ByteGt]"), where);
                assertEquals(marked, r.hasError("error[JSC1405]: t.dsl.Legacy carries @OnchainBinding, which only a @StateContract"), where);
            }
        }
    }

    @Test
    void aMarkedLibraryUsingAnAikenContract_isRefused_inBothOrders() throws Exception {
        var lowered = byteGt();
        for (var ps : bothOrders()) {
            var sources = new ArrayList<>(lowered.sources());
            sources.add(AikenTestSupport.source("t/dsl/Lib.java", MARKED_LIBRARY));
            var r = AikenTestSupport.compile(sources, List.of("-Ajoust.aiken.emitted=" + lowered.emitted(), OnchainBindingResolutionTest.NO_COMPILER), ps);
            String where = OnchainBindingResolutionTest.order(ps) + r.errors();
            assertFalse(r.success(), where);
            assertTrue(r.hasError("error[JSC1405]: t.dsl.Lib carries @OnchainBinding, which only a @StateContract"), where);
            assertTrue(r.hasError("error[JSC1405]: t.dsl.Lib would be compiled by JuLC, but it uses [t.dsl.ByteGt]"), where);
        }
    }
}
