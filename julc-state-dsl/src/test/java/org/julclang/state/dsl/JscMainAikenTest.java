package org.julclang.state.dsl;

import org.julclang.state.dsl.v2.JscV2;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** ADR-0026 D1, D3, D3a (M1): {@code JscMain --onchain aiken --aiken-out <dir>}, generateJsc's Aiken backend. */
class JscMainAikenTest {

    static final Path EXAMPLES = Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl");

    static Path copy(Path src, String... names) throws Exception {
        for (String n : names) {
            Files.copy(EXAMPLES.resolve(n + ".jsc"), src.resolve(n + ".jsc"));
            Files.copy(EXAMPLES.resolve(n + ".abi.json"), src.resolve(n + ".abi.json"));
        }
        return src;
    }

    /** Runs JscMain, capturing stderr. */
    static String[] run(String... args) throws Exception {
        var err = new ByteArrayOutputStream();
        PrintStream old = System.err;
        System.setErr(new PrintStream(err, true));
        int code;
        try {
            code = JscMain.run(args);
        } finally {
            System.setErr(old);
        }
        return new String[] {String.valueOf(code), err.toString()};
    }

    static long files(Path dir) throws Exception {
        if (!Files.exists(dir)) return 0;
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(Files::isRegularFile).count();
        }
    }

    @Test
    void writesTheModulesTheBindingAndTheMarkedJava(@TempDir Path dir) throws Exception {
        Path src = copy(Files.createDirectory(dir.resolve("src")), "Counter2", "Escrow");
        Path out = dir.resolve("java"), aiken = dir.resolve("aiken");
        var r = run(src.toString(), out.toString(), "--onchain", "aiken", "--aiken-out", aiken.toString());
        assertEquals("0", r[0], r[1]);
        var lowered = JscV2.lowerAiken(Files.readString(src.resolve("Counter2.jsc")), "Counter2.jsc");
        Path types = aiken.resolve("lib/org/julclang/state/examples/dsl/counter2/types.ak");
        assertEquals(lowered.typesAk(), Files.readString(types));
        assertEquals(lowered.transitionsAk(), Files.readString(types.resolveSibling("transitions.ak")));
        Path binding = aiken.resolve("bindings/org.julclang.state.examples.dsl.Counter2.aiken.json");
        assertEquals(lowered.bindingJson(), Files.readString(binding));
        String java = Files.readString(out.resolve("org/julclang/state/examples/dsl/Counter2.java"));
        assertTrue(java.contains(JscV2.AIKEN_MARKER + " " + JscMain.sha256(Files.readString(binding))), java);
        assertEquals(6, files(aiken));
        // The source map is the marked Java's.
        assertEquals(lowered.lowered().sourceMapJson(), Files.readString(out.resolve("org/julclang/state/examples/dsl/Counter2.jscmap.json")));
    }

    @Test
    void withoutTheFlagsNothingChanges(@TempDir Path dir) throws Exception {
        Path src = copy(Files.createDirectory(dir.resolve("src")), "Counter2");
        Path out = dir.resolve("java");
        var r = run(src.toString(), out.toString());
        assertEquals("0", r[0], r[1]);
        assertEquals(JscV2.lower(Files.readString(src.resolve("Counter2.jsc")), "Counter2.jsc").java(),
                Files.readString(out.resolve("org/julclang/state/examples/dsl/Counter2.java")));
        r = run(src.toString(), out.toString(), "--onchain", "julc");
        assertEquals("0", r[0], r[1]);
        assertFalse(Files.readString(out.resolve("org/julclang/state/examples/dsl/Counter2.java")).contains(JscV2.AIKEN_MARKER));
    }

    @Test
    void aRefusedFileWritesNothing(@TempDir Path dir) throws Exception {
        Path src = copy(Files.createDirectory(dir.resolve("src")), "Counter2", "Council");
        Path out = dir.resolve("java"), aiken = dir.resolve("aiken");
        var r = run(src.toString(), out.toString(), "--onchain", "aiken", "--aiken-out", aiken.toString());
        assertEquals("1", r[0]);
        assertTrue(r[1].contains("Council.jsc:8:3: error[JSC1400]: params (Config) is not supported by the Aiken backend yet (ADR-0026 M2)"), r[1]);
        assertFalse(Files.exists(out.resolve("org/julclang/state/examples/dsl/Council.java")), "no Java for a refused contract");
        assertFalse(Files.exists(aiken.resolve("bindings/org.julclang.state.examples.dsl.Council.aiken.json")));
        assertTrue(Files.exists(aiken.resolve("bindings/org.julclang.state.examples.dsl.Counter2.aiken.json")));
    }

    @Test
    void staleOutputsAreRemoved(@TempDir Path dir) throws Exception {
        Path src = copy(Files.createDirectory(dir.resolve("src")), "Counter2", "Escrow");
        Path out = dir.resolve("java"), aiken = dir.resolve("aiken");
        assertEquals("0", run(src.toString(), out.toString(), "--onchain", "aiken", "--aiken-out", aiken.toString())[0]);
        Files.delete(src.resolve("Escrow.jsc"));
        assertEquals("0", run(src.toString(), out.toString(), "--onchain", "aiken", "--aiken-out", aiken.toString())[0]);
        assertFalse(Files.exists(aiken.resolve("lib/org/julclang/state/examples/dsl/escrow")));
        assertFalse(Files.exists(aiken.resolve("bindings/org.julclang.state.examples.dsl.Escrow.aiken.json")));
        assertEquals(3, files(aiken));
    }

    @Test
    void usageErrors(@TempDir Path dir) throws Exception {
        Path src = Files.createDirectory(dir.resolve("src"));
        String out = dir.resolve("java").toString();
        assertEquals("2", run(src.toString(), out, "--onchain", "aiken")[0], "aiken needs --aiken-out");
        assertEquals("2", run(src.toString(), out, "--aiken-out", dir.resolve("a").toString())[0], "--aiken-out needs aiken");
        assertEquals("2", run(src.toString(), out, "--onchain", "plutarch")[0]);
        assertEquals("2", run(src.toString(), out, "--onchain", "aiken", "--aiken-out", dir.resolve("java/aiken").toString())[0],
                "nested in the Java output");
        assertEquals("2", run(src.toString(), out, "--onchain", "aiken", "--aiken-out", dir.toString())[0], "containing the Java output");
    }

    @Test
    void theSourcesSurviveAnAikenOutputOverThem(@TempDir Path dir) throws Exception {
        // C2: --aiken-out equal to, containing, inside or aliasing the source directory is refused before any cleaning.
        Path src = copy(Files.createDirectory(dir.resolve("input1")), "Counter2");
        Path jsc = src.resolve("Counter2.jsc");
        Path link = Files.createSymbolicLink(dir.resolve("alias"), src);
        String out = dir.resolve("javagen").toString();
        for (String a : List.of(src.toString(), dir.resolve("input1/").toString() + "/.", dir.resolve("input1/sub").toString(),
                dir.toString() + "/x/..", link.toString(), link.resolve("deeper").toString())) {
            String[] r = run(src.toString(), out, "--onchain", "aiken", "--aiken-out", a);
            assertEquals("2", r[0], a);
            assertTrue(Files.exists(jsc), "the source survives --aiken-out " + a);
        }
        // C11: ".." after a link is the link target's parent, not the lexical one: link -> actual/inner, so link/../src
        // is actual/src, whichever side names it that way.
        Path actual = Files.createDirectories(dir.resolve("actual/inner")).getParent();
        Path real = copy(Files.createDirectory(actual.resolve("src")), "Counter2");
        Path inner = Files.createSymbolicLink(dir.resolve("link"), actual.resolve("inner"));
        String viaLink = inner + "/../src";
        for (String[] pair : List.of(new String[] {viaLink, real.toString()}, new String[] {real.toString(), viaLink},
                new String[] {viaLink, inner + "/../src/sub"}, new String[] {viaLink, inner + "/.."})) {
            String[] r = run(pair[0], out, "--onchain", "aiken", "--aiken-out", pair[1]);
            assertEquals("2", r[0], String.join(" ", pair) + ": " + r[1]);
            assertTrue(Files.exists(real.resolve("Counter2.jsc")), "the source survives " + String.join(" ", pair));
        }
        // The sources found through the link are the ones checked: a build through it works.
        String[] viaOk = run(viaLink, out, "--onchain", "aiken", "--aiken-out", dir.resolve("aiken2").toString());
        assertEquals("0", viaOk[0], viaOk[1]);
        assertTrue(Files.exists(dir.resolve("aiken2/bindings/org.julclang.state.examples.dsl.Counter2.aiken.json")));
        // An output elsewhere still works.
        String[] ok = run(src.toString(), out, "--onchain", "aiken", "--aiken-out", dir.resolve("aiken").toString());
        assertEquals("0", ok[0], ok[1]);
        assertTrue(Files.exists(jsc));
    }
}
