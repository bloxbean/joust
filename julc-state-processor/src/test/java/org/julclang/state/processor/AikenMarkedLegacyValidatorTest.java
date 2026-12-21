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
 * imported by its simple name as in the review, and a marked {@code @OnchainLibrary} that uses the same contract. A mark
 * on either is refused (JSC1405) in both processor orders; the unmarked validator is refused for what it uses by the
 * check after analysis (m1c round 8: that check runs only at ANALYZE), and the build fails with JuLC on the path too.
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

    /**
     * The marked {@code Legacy}: refused for its mark during the rounds (#230 r7 D32: the mark is read from the annotations
     * there, so the build fails before the check after analysis), in both processor orders; never compiled.
     */
    @Test
    void aMarkedLegacyValidator_isRefusedForItsMark_inBothOrders() throws Exception {
        var lowered = byteGt();
        for (var ps : bothOrders()) {
            var sources = new ArrayList<>(lowered.sources());
            sources.add(AikenTestSupport.source("t/dsl/Legacy.java", legacy(true)));
            var r = AikenTestSupport.compile(sources, OnchainBindingResolutionTest.realAiken(lowered.emitted()), ps);
            String where = OnchainBindingResolutionTest.order(ps) + r.errors();
            assertFalse(r.success(), where);
            assertTrue(r.hasError("error[JSC1405]: t.dsl.Legacy carries @OnchainBinding, which only a top-level @StateContract"), where);
        }
    }

    /**
     * The unmarked {@code Legacy}: the check after analysis refuses it for what it uses (JOUST alone, so analysis is
     * reached); with JuLC on the path, in either order, the build fails too (JuLC's own error may come first).
     */
    @Test
    void anUnmarkedLegacyValidator_isRefusedForWhatItUses() throws Exception {
        var lowered = byteGt();
        var sources = new ArrayList<>(lowered.sources());
        sources.add(AikenTestSupport.source("t/dsl/Legacy.java", legacy(false)));
        var r = AikenTestSupport.compile(sources, OnchainBindingResolutionTest.realAiken(lowered.emitted()));
        assertFalse(r.success(), r.errors().toString());
        assertTrue(r.hasError("error[JSC1405]: t.dsl.Legacy would be compiled by JuLC, but it uses [t.dsl.ByteGt]"), r.errors().toString());
        for (var ps : bothOrders()) {
            var again = byteGt();
            var s2 = new ArrayList<>(again.sources());
            s2.add(AikenTestSupport.source("t/dsl/Legacy.java", legacy(false)));
            var j = AikenTestSupport.compile(s2, OnchainBindingResolutionTest.realAiken(again.emitted()), ps);
            assertFalse(j.success(), OnchainBindingResolutionTest.order(ps) + "the build fails: " + j.errors());
        }
    }

    /** The marked library: refused for its mark, in both processor orders. */
    @Test
    void aMarkedLibraryUsingAnAikenContract_isRefused_inBothOrders() throws Exception {
        var lowered = byteGt();
        for (var ps : bothOrders()) {
            var sources = new ArrayList<>(lowered.sources());
            sources.add(AikenTestSupport.source("t/dsl/Lib.java", MARKED_LIBRARY));
            var r = AikenTestSupport.compile(sources, OnchainBindingResolutionTest.realAiken(lowered.emitted()), ps);
            String where = OnchainBindingResolutionTest.order(ps) + r.errors();
            assertFalse(r.success(), where);
            assertTrue(r.hasError("error[JSC1405]: t.dsl.Lib carries @OnchainBinding, which only a top-level @StateContract"), where);
        }
    }
}
