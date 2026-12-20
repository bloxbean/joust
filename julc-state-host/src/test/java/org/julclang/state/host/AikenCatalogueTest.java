package org.julclang.state.host;

import org.julclang.state.examples.counter.CounterClient;
import org.julclang.state.runtime.JoustException;
import org.junit.jupiter.api.Test;

import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #230 r7 D31 (ADR-0026 r11, D3a layer 1): the dev host's catalogue reads a contract's script through the runtime's
 * checked operation, so an Aiken contract whose build does not vouch for the script beside its validator class (here a
 * JuLC-built holder, with no pin) is refused, never advertised as served with the JuLC script's hash.
 */
class AikenCatalogueTest {

    @Test
    void anAikenSpecOverAJulcHolder_isRefusedByTheCatalogue() throws Exception {
        Path dir = Files.createTempDirectory("joust-host-aiken-");
        // A client whose spec says onchain = "aiken", over Counter's JuLC-built validator class and script (no pin).
        Path src = dir.resolve("src/t/XClient.java");
        Files.createDirectories(src.getParent());
        Files.writeString(src, """
                package t;
                public final class XClient {
                    public static final org.julclang.state.runtime.ContractSpec<?> SPEC =
                            org.julclang.state.examples.counter.CounterClient.SPEC.onchain("aiken");
                }
                """);
        Path classes = dir.resolve("classes");
        var javac = javax.tools.ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "-proc:none", "-d", classes.toString(), "-classpath",
                System.getProperty("java.class.path"), src.toString()));
        // Its description: Counter's, titled t.X.
        String counter;
        try (var in = getClass().getClassLoader().getResourceAsStream("META-INF/joust/org.julclang.state.examples.counter.Counter.json")) {
            counter = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String title = "\"org.julclang.state.examples.counter.Counter\"";
        assertTrue(counter.contains(title), counter);
        Path desc = classes.resolve("META-INF/joust/t.X.json");
        Files.createDirectories(desc.getParent());
        Files.writeString(desc, counter.replace(title, "\"t.X\""));
        assertNull(CounterClient.SPEC.onchain(), "Counter's own spec is a JuLC one");
        try (var loader = new URLClassLoader(new java.net.URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            var e = assertThrows(JoustException.class, () -> Contracts.load(new Launch("test", List.of("META-INF/joust/t.X.json")), loader));
            assertTrue(e.getMessage().contains("no org.julclang.state.examples.counter.CounterValidatorAiken beside it"), e.getMessage());
            // Counter itself, a JuLC contract, is catalogued as before.
            var ok = Contracts.load(new Launch("test", List.of("META-INF/joust/org.julclang.state.examples.counter.Counter.json")), loader);
            assertEquals("org.julclang.state.examples.counter.Counter", ok.summary().get(0).path("name").asText());
            assertTrue(ok.summary().get(0).path("served").asBoolean(), ok.summary().toString());
        }
    }
}
