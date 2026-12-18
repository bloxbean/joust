package org.julclang.state.toolchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.julclang.state.processor.JoustProcessor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** ADR-0025 D5/D9. Inline Java properties must stay out of the deployed script, public API and transitions. */
class JavaVerificationCompatibilityTest {
    private static final Path MODULE = Path.of("../examples/counter");
    private static final String PACKAGE = "org.julclang.state.examples.counter";
    private static final String DIR = PACKAGE.replace('.', '/') + "/";
    private static final String FILE = DIR + "Counter.java";

    @Test
    void counterWithAndWithoutProofMethods(@TempDir Path out) throws Exception {
        String source = Files.readString(MODULE.resolve("src/main/java").resolve(FILE));
        int start = source.indexOf("    @ProofInvariant");
        assertTrue(start > source.indexOf("    @View"));
        String plain = source.substring(0, start).replace("import org.julclang.state.api.Ensures;", "")
                .replace("import org.julclang.state.api.ProofInvariant;", "") + "}\n";
        assertFalse(plain.contains("@Ensures"));
        var baseline = build(plain);
        var declared = build(source);
        assertCompatible(baseline, declared);
        String changed = source.replace("state.count().signum() >= 0", "state.count().signum() < 0");
        assertNotEquals(source, changed);
        assertCompatible(baseline, build(changed));

        // Compare the npm toolchain's outputs with the actual Gradle build of the annotated source.
        var classes = MODULE.resolve("build/classes/java/main/META-INF");
        var script = new ObjectMapper().readTree(classes.resolve("plutus/CounterValidator.plutus.json").toFile());
        assertEquals(script.get("cborHex").asText(), baseline.scriptCborHex());
        assertEquals(Files.readString(classes.resolve("joust/" + PACKAGE + ".Counter.json")), baseline.descriptionJson());

        // Only the Gradle processor generates the public Java client. Generate the original one for comparison.
        Path plainFile = Files.writeString(out.resolve("Counter.java"), plain);
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var files = compiler.getStandardFileManager(null, null, null)) {
            var options = List.of("-proc:only", "-classpath", System.getProperty("java.class.path"), "-d", out.toString(),
                    "-s", out.toString());
            var task = compiler.getTask(null, files, null, options, null, files.getJavaFileObjects(plainFile));
            task.setProcessors(List.of(new JoustProcessor()));
            assertTrue(task.call());
        }
        var generated = MODULE.resolve("build/generated/sources/annotationProcessor/java/main").resolve(DIR);
        assertEquals(Files.readString(generated.resolve("CounterClient.java")), Files.readString(out.resolve(DIR + "CounterClient.java")));
    }

    private static Toolchain.Contract build(String source) {
        var result = Toolchain.build(Map.of(FILE, source), Map.of());
        assertTrue(result.ok(), () -> result.diagnostics().toString());
        assertEquals(List.of(), ManifestsTest.problems(result));
        var contract = result.contracts().getFirst();
        assertFalse(contract.scriptHash().isBlank());
        assertTrue(contract.transitions().containsKey("increment"));
        return contract;
    }

    private static void assertCompatible(Toolchain.Contract before, Toolchain.Contract after) {
        assertEquals(before.scriptHash(), after.scriptHash());
        assertEquals(before.scriptCborHex(), after.scriptCborHex());
        assertEquals(before.validatorSource(), after.validatorSource());
        assertEquals(before.descriptionJson(), after.descriptionJson());
        assertEquals(before.transitions(), after.transitions());
    }
}
