package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.JscV2;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 D3a (r9) in the toolchain, which builds with JuLC only (#230 r5 D18, D16): a contract marked
 * {@code @OnchainBinding} is refused before any dispatch, plain validators included, and so is every class JuLC would
 * compile that refers to one; each refusal is a JSC1405 diagnostic, never an exception.
 */
class OnchainBindingToolchainTest {

    static final String PATH = "org/julclang/state/examples/dsl/Counter2.java";

    static String markedCounter2() throws Exception {
        String jsc = Files.readString(Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Counter2.jsc"));
        String java = JscV2.lowerAiken(jsc, "Counter2.jsc").lowered().java();
        assertTrue(java.contains("@org.julclang.state.api.OnchainBinding("), java);
        return java;
    }

    static boolean jsc1405(Toolchain.Diagnostic d, String fragment) {
        return d.severity() == Toolchain.Severity.ERROR && "JSC1405".equals(d.code()) && d.message().contains(fragment);
    }

    @Test
    void aMarkedContract_isAJsc1405Diagnostic() throws Exception {
        var built = Toolchain.build(Map.of(PATH, markedCounter2()), Map.of());
        assertFalse(built.ok());
        assertTrue(built.diagnostics().stream().anyMatch(d -> jsc1405(d, "org.julclang.state.examples.dsl.Counter2 is annotated @OnchainBinding")),
                built.diagnostics().toString());
        assertTrue(built.contracts().isEmpty() && built.validators().isEmpty());
    }

    @Test
    void aPlainValidator_referringToAMarkedContract_isAJsc1405Diagnostic_notAnException() throws Exception {
        String plain = """
                package org.julclang.state.examples.dsl;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.SpendingValidator;
                import org.julclang.stdlib.annotation.Entrypoint;
                @SpendingValidator
                public class Spender {
                    @Entrypoint public static boolean validate(BigInteger r, BigInteger c) { return r.signum() >= 0; }
                    static BigInteger count(Counter2.State s) { return s.count(); }
                }
                """;
        var built = Toolchain.build(Map.of(PATH, markedCounter2(), "org/julclang/state/examples/dsl/Spender.java", plain), Map.of());
        assertFalse(built.ok());
        assertTrue(built.diagnostics().stream().anyMatch(d -> jsc1405(d, "org.julclang.state.examples.dsl.Spender would be compiled by JuLC")),
                built.diagnostics().toString());
        assertTrue(built.validators().isEmpty(), "no plain validator built");
    }

    @Test
    void aMarkedContract_thatIsAlsoAPlainValidator_isAJsc1405Diagnostic_notACompilerException() throws Exception {
        // Codex's case (#230 r5 D18): plain-validator dispatch came first and JuLC threw (JULC0134) out of Toolchain.build.
        String java = markedCounter2()
                .replace("\n@StateContract", "\n@org.julclang.stdlib.annotation.SpendingValidator\n@StateContract")
                .replace("public class Counter2 {\n", "public class Counter2 {\n    @org.julclang.stdlib.annotation.Entrypoint public static boolean validate("
                        + "java.math.BigInteger r, java.math.BigInteger c) { return true; }\n");
        assertTrue(java.contains("annotation.Entrypoint public static boolean validate("), java);
        var built = Toolchain.build(Map.of(PATH, java), Map.of());
        assertFalse(built.ok());
        assertTrue(built.diagnostics().stream().anyMatch(d -> jsc1405(d, "org.julclang.state.examples.dsl.Counter2 carries @OnchainBinding, which only a top-level @StateContract that is neither a validator")),
                built.diagnostics().toString());
        assertTrue(built.validators().isEmpty() && built.contracts().isEmpty());
    }

    @Test
    void aMarkedContractInTheLibraryPool_reachedThroughAPooledLibrary_isAJsc1405Diagnostic() throws Exception {
        // Codex's case (#230 r6 D22): the marked Counter2 and an unmarked library L calling it are Java library sources
        // (the pool, not roots); the project's validator V calls L. JuLC would compile L, so V is refused through it.
        String counter2 = markedCounter2().replace("package org.julclang.state.examples.dsl;", "package ex.lib;");
        String library = """
                package ex.lib;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.OnchainLibrary;
                @OnchainLibrary
                public class L {
                    public static boolean valid(BigInteger r) { return r.signum() >= 0; }
                    public static BigInteger now(Counter2.State s) { return Counter2.current(s); }
                }
                """;
        String validator = """
                package app;
                import java.math.BigInteger;
                import ex.lib.L;
                import org.julclang.stdlib.annotation.Entrypoint;
                import org.julclang.stdlib.annotation.SpendingValidator;
                @SpendingValidator
                public class V {
                    @Entrypoint public static boolean validate(BigInteger r, BigInteger c) { return L.valid(r); }
                }
                """;
        var built = Toolchain.build(Map.of("app/V.java", validator), Map.of(),
                Map.of("ex/lib/Counter2.java", counter2, "ex/lib/L.java", library));
        assertFalse(built.ok(), built.diagnostics().toString());
        assertTrue(built.diagnostics().stream().anyMatch(d -> jsc1405(d, "app.V would be compiled by JuLC, but it uses [ex.lib.Counter2 (through"
                + " app.V -> ex.lib.L -> ex.lib.Counter2)]")), built.diagnostics().toString());
        assertTrue(built.validators().isEmpty(), "no validator built");
    }

    @Test
    void aMarkOnANestedType_isAJsc1405Diagnostic_whateverElseItIs() {
        // Codex's case (#230 r7 D30): a validator's nested redeemer record carrying a mark, alone, as a library, as a contract.
        for (String extra : java.util.List.of("", "@org.julclang.stdlib.annotation.OnchainLibrary\n    ", "@org.julclang.state.api.StateContract\n    ")) {
            String validator = """
                    package app;
                    import java.math.BigInteger;
                    import org.julclang.core.PlutusData;
                    import org.julclang.stdlib.annotation.Entrypoint;
                    import org.julclang.stdlib.annotation.SpendingValidator;
                    import org.julclang.state.api.OnchainBinding;
                    @SpendingValidator
                    public class NV {
                        %s@OnchainBinding(backend = "aiken", sha256 = "%s")
                        public record N(BigInteger n) {}
                        @Entrypoint public static boolean validate(N r, PlutusData c) { return r.n().signum() >= 0; }
                    }
                    """.formatted(extra, "ab".repeat(32));
            var built = Toolchain.build(Map.of("app/NV.java", validator), Map.of());
            assertFalse(built.ok(), extra + built.diagnostics());
            assertTrue(built.diagnostics().stream().anyMatch(d -> jsc1405(d, "app.NV.N carries @OnchainBinding, which only a top-level @StateContract")),
                    extra + built.diagnostics());
            assertTrue(built.validators().isEmpty(), "no validator built");
        }
    }

    /**
     * #230 final pass D41: a source-pool unit's own declarations follow the roots' placement rules. Codex's case: the
     * validator V calls {@code L.valid}; the library L declares an otherwise unused nested record N carrying a mark (as an
     * on-chain library, and plain). With L a root or a pooled library source, the build is refused alike, at N; an unmarked
     * N builds both ways, and a marked N in a pool unit nothing reaches is not surveyed.
     */
    @Test
    void aMisplacedMarkInAPooledLibrary_isRefusedAsInARoot() {
        String validator = """
                package app;
                import java.math.BigInteger;
                import ex.lib.L;
                import org.julclang.core.PlutusData;
                import org.julclang.stdlib.annotation.Entrypoint;
                import org.julclang.stdlib.annotation.SpendingValidator;
                @SpendingValidator
                public class V {
                    @Entrypoint public static boolean validate(BigInteger r, PlutusData c) { return L.valid(r); }
                }
                """;
        String hash = "ab".repeat(32);
        for (String mark : java.util.List.of(
                "@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + hash + "\")\n    @OnchainLibrary\n    ",
                "@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + hash + "\")\n    ",
                "")) {
            String library = """
                    package ex.lib;
                    import java.math.BigInteger;
                    import org.julclang.stdlib.annotation.OnchainLibrary;
                    @OnchainLibrary
                    public class L {
                        %spublic record N(BigInteger n) {}
                        public static boolean valid(BigInteger r) { return r.signum() >= 0; }
                    }
                    """.formatted(mark);
            var asRoot = Toolchain.build(Map.of("app/V.java", validator, "ex/lib/L.java", library), Map.of());
            var asPool = Toolchain.build(Map.of("app/V.java", validator), Map.of(), Map.of("ex/lib/L.java", library));
            for (var built : java.util.List.of(asRoot, asPool)) {
                if (mark.isEmpty()) {
                    assertTrue(built.ok(), built.diagnostics().toString());
                    assertFalse(built.validators().isEmpty(), "V is built");
                    continue;
                }
                assertFalse(built.ok(), mark + built.diagnostics());
                assertTrue(built.diagnostics().stream().anyMatch(d -> jsc1405(d, "ex.lib.L.N carries @OnchainBinding, which only a top-level"
                        + " @StateContract")), mark + built.diagnostics());
                assertTrue(built.validators().isEmpty(), "no validator built");
            }
        }
        // A pooled library nothing uses is not JuLC's to compile: its declarations are not surveyed.
        String unused = """
                package ex.other;
                import java.math.BigInteger;
                import org.julclang.stdlib.annotation.OnchainLibrary;
                @OnchainLibrary
                public class U {
                    @org.julclang.state.api.OnchainBinding(backend = "aiken", sha256 = "%s")
                    public record N(BigInteger n) {}
                }
                """.formatted(hash);
        String plain = validator.replace("import ex.lib.L;\n", "").replace("return L.valid(r);", "return r.signum() >= 0;");
        var built = Toolchain.build(Map.of("app/V.java", plain), Map.of(), Map.of("ex/other/U.java", unused));
        assertTrue(built.ok(), built.diagnostics().toString());
    }

    /**
     * #230 D52: an unrelated, resolved annotation simple-named {@code OnchainBinding} on an ordinary contract is not JOUST's
     * (Codex's case: {@code package t.x; public @interface OnchainBinding {}}): the toolchain treats it exactly as an
     * annotation of any other name. JOUST reports nothing (no JSC14xx); what JuLC says about an annotation it cannot see
     * on a class it compiles is the same for {@code @t.x.Other}.
     */
    @Test
    void anUnrelatedOnchainBindingOnAContract_isTreatedAsAnyOtherAnnotation() throws Exception {
        Path root = Path.of("../examples/counter/src/main/java");
        var files = new java.util.LinkedHashMap<String, String>();
        try (var s = Files.walk(root)) {
            for (Path p : s.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                String text = Files.readString(p);
                if (text.contains("@StateContract")) files.put(root.relativize(p).toString().replace('\\', '/'), text);
            }
        }
        assertEquals(1, files.size(), files.keySet().toString());
        assertTrue(Toolchain.build(files, Map.of()).ok());
        var outcomes = new java.util.ArrayList<String>();
        for (String name : java.util.List.of("OnchainBinding", "Other")) {
            var annotated = new java.util.LinkedHashMap<String, String>();
            files.forEach((k, v) -> annotated.put(k, v.replaceFirst("\n@StateContract", "\n@t.x." + name + "\n@StateContract")));
            assertTrue(annotated.values().iterator().next().contains("@t.x." + name + "\n@StateContract"));
            annotated.put("t/x/" + name + ".java", "package t.x;\npublic @interface " + name + " {}\n");
            var built = Toolchain.build(annotated, Map.of());
            assertFalse(built.diagnostics().stream().anyMatch(d -> d.code() != null && d.code().startsWith("JSC14")), built.diagnostics().toString());
            outcomes.add(built.ok() + " " + built.diagnostics().stream().map(d -> d.severity() + "/" + d.code() + "/" + d.source()
                    + "/" + d.message().replace(name, "X")).toList());
        }
        assertEquals(outcomes.get(0), outcomes.get(1));
    }
}
