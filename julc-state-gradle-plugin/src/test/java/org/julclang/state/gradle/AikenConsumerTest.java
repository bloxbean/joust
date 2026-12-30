package org.julclang.state.gradle;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 D1, D5, D6 through the plugin (#234 review C10, D4): a consumer applies {@code org.julclang.joust} with
 * {@code joust { onchain = 'aiken' }} and builds examples/dsl's Counter2.jsc, resolving JOUST from the staged publications
 * (as {@link HostSpecConsumerTest}). With the pinned compiler it gets the Aiken script beside the holder, with the hash of
 * fixtures/aiken/m1.json; under the configuration cache the second build reuses the entry and compileJava is up to date;
 * replacing the compiler binary (same version) rebuilds; a missing or wrong compiler fails the build (JSC1401). Skipped
 * without the pinned compiler, unless -Pjoust.aiken.required=true.
 */
class AikenConsumerTest {
    static final String PKG = "org/julclang/state/examples/dsl/";
    static final String VERSION = System.getProperty("joust.version");
    @TempDir Path testKit;
    @TempDir Path temp;

    static String skip(boolean required, String why) {
        if (required) fail(why + " (-Pjoust.aiken.required=true)");
        Assumptions.assumeTrue(false, why);
        return null;
    }


    Path project;

    GradleRunner runner(String... args) {
        var all = new ArrayList<>(List.of(args));
        all.add("--offline");
        all.add("-PtestRepo=" + System.getProperty("joust.hostSpec.repository"));
        return GradleRunner.create().withTestKitDir(testKit.toFile()).withProjectDir(project.toFile()).withPluginClasspath()
                .withArguments(all);
    }

    static void script(Path file, String body) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        assertTrue(file.toFile().setExecutable(true));
    }

    /** #234 review C17: a configured compiler that is missing or fails is an answer of the probe, never an exception. */
    @Test
    void aMissingOrFailingCompiler_isUnusable() throws IOException {
        assertTrue(AikenVersion.probe("/no/such/aiken").startsWith(AikenVersion.UNUSABLE));
        Path broken = temp.resolve("broken");
        script(broken, "echo 'aiken v1.1.23'; exit 2");
        assertEquals(AikenVersion.UNUSABLE + "--version exited with 2: aiken v1.1.23", AikenVersion.probe(broken.toString()));
        Path plain = temp.resolve("plain");
        Files.writeString(plain, "not executable");
        assertTrue(AikenVersion.probe(plain.toString()).startsWith(AikenVersion.UNUSABLE));
    }

    private Path createProject(String config) throws IOException {
        project = Files.createDirectory(temp.resolve("app")).toRealPath();
        Files.writeString(project.resolve("settings.gradle"), """
                rootProject.name = 'app'
                dependencyResolutionManagement {
                    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
                    repositories { maven { url = uri(providers.gradleProperty('testRepo').get()) } }
                }
                """);
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'org.julclang.joust' }
                joust { blockfrost = false }
                %s
                """.formatted(config));
        Path jsc = Files.createDirectories(project.resolve("src/main/jsc/" + PKG));
        Path from = Path.of(System.getProperty("joust.aiken.consumer.jsc"));
        Files.copy(from.resolve("Counter2.jsc"), jsc.resolve("Counter2.jsc"));
        Files.copy(from.resolve("Counter2.abi.json"), jsc.resolve("Counter2.abi.json"));
        return jsc;
    }

    @Test @org.junit.jupiter.api.Tag("z3")
    void refusesJavaEditedAfterCompilation() throws Exception {
        createProject("""
                def source = file("src/main/java/org/julclang/state/examples/counter/Counter.java")
                classes.doLast { source.text = source.text.replace("by.compareTo(BigInteger.ZERO) >= 0", "by.compareTo(BigInteger.ZERO) > 0") }
                """);
        Path source = project.resolve("src/main/java/org/julclang/state/examples/counter/Counter.java");
        Files.createDirectories(source.getParent());
        String original = Files.readString(Path.of(System.getProperty("joust.hostSpec.counter")));
        String weaker = original.replace("by.compareTo(BigInteger.ZERO) > 0", "by.compareTo(BigInteger.ZERO) >= 0");
        assertNotEquals(original, weaker);
        Files.writeString(source, weaker);
        String output = runner("joustVerify", "--configuration-cache").buildAndFail().getOutput();
        assertTrue(output.contains("source differs from compiled inputs") && !output.contains("MODEL-VALID"), output);
    }

    @Test @org.junit.jupiter.api.Tag("z3")
    void verifiesSourceOnBothBackends() throws Exception {
        Path jsc = createProject("compileJava.exclude('Excluded.java')").resolve("Counter2.jsc");
        Files.writeString(jsc, Files.readString(jsc).replace("init() {",
                "verify invariant nonNegative = state.count >= 0\n  init() {"));
        Path sources = Files.createDirectories(project.resolve("src/main/java"));
        Files.writeString(sources.resolve("Excluded.java"), "invalid Java");
        String counter = "org/julclang/state/examples/counter/Counter.java";
        Files.createDirectories(sources.resolve(counter).getParent());
        Files.copy(Path.of(System.getProperty("joust.hostSpec.counter")), sources.resolve(counter));
        var reports = project.resolve("build/joust/verification");
        var queries = new ArrayList<List<String>>();
        var hashes = new ArrayList<String>();
        var seen = new java.util.HashSet<Path>();
        for (String backend : List.of("julc", "aiken")) {
            var result = runner("joustVerify", "--configuration-cache", "-Pjoust.onchain=" + backend,
                    "-Pjoust.aiken=" + System.getProperty("joust.aiken", "aiken")).build();
            assertEquals(TaskOutcome.SUCCESS, result.task(":joustVerify").getOutcome());
            Path run;
            try (var dirs = Files.list(reports)) {
                run = dirs.filter(p -> !seen.contains(p)).findFirst().orElseThrow();
            }
            seen.add(run);
            var report = new ObjectMapper().readTree(run.resolve("report.json").toFile());
            assertTrue(report.path("passed").asBoolean());
            assertTrue(report.path("sources").has(counter));
            assertEquals("julc", report.at("/candidates/org.julclang.state.examples.counter.Counter/backend").asText());
            assertFalse(report.path("sources").has("Excluded.java"));
            var candidate = report.at("/candidates/org.julclang.state.examples.dsl.Counter2");
            assertEquals(backend, candidate.path("backend").asText());
            hashes.add(candidate.get("scriptHash").asText());
            var checks = new ArrayList<String>();
            for (var row : report.path("results")) {
                assertEquals("MODEL-VALID", row.path("status").asText());
                checks.add(row.get("querySha256").toString());
            }
            assertEquals(9, checks.size()); // three JSC invariant checks and six Java checks
            queries.add(checks);
        }
        assertEquals(queries.get(0), queries.get(1));
        assertNotEquals(hashes.get(0), hashes.get(1));
    }

    @Test
    void aConsumerBuildsAJscContractWithTheAikenBackend() throws Exception {
        // -Pjoust.quick (gradle/joust-quick.gradle): the backend is off, whatever compiler is installed.
        if (Boolean.getBoolean("joust.aiken.off")) {
            skip(Boolean.getBoolean("joust.aiken.required"), "the Aiken backend is off (-Pjoust.quick)");
            return;
        }
        String real = JoustPlugin.locateAiken(System.getProperty("joust.aiken"), System.getenv("JOUST_AIKEN"),
                System.getenv().getOrDefault("PATH", ""), new File("."), System.getProperty("user.home"));
        boolean required = Boolean.getBoolean("joust.aiken.required");
        if (real.isEmpty()) {
            skip(required, "no Aiken compiler");
            return;
        }
        // The plugin's bounded probe (#234 review C17): a missing, non-executable, slow or failing compiler is a skip
        // (a failure under -Pjoust.aiken.required=true), never an exception.
        String version = AikenVersion.probe(real);
        if (!version.matches("aiken v1\\.1\\.23(\\+[0-9A-Za-z]+)?")) {
            skip(required, real + " reports \"" + version + "\", not the pinned v1.1.23");
            return;
        }
        createProject("joust.onchain = 'aiken'");
        // The compiler through a wrapper, which the test then replaces by another (the same compiler).
        Path tool = project.resolve("tools/aiken");
        script(tool, "exec '" + real + "' \"$@\"");

        BuildResult first = runner("compileJava", "--configuration-cache", "-Pjoust.aiken=tools/aiken").build();
        assertEquals(TaskOutcome.SUCCESS, first.task(":compileJava").getOutcome(), first.getOutput());
        assertTrue(first.getOutput().contains("Configuration cache entry stored"), first.getOutput());
        Path classes = project.resolve("build/classes/java/main");
        assertTrue(Files.isRegularFile(classes.resolve("META-INF/plutus/" + PKG + "Counter2Validator.plutus.json")), "the hand-off");
        String hash = new ObjectMapper().readTree(classes.resolve("META-INF/joust/onchain/org.julclang.state.examples.dsl.Counter2.json")
                .toFile()).get("scriptHash").asText();
        var fixture = new ObjectMapper().readTree(Path.of(System.getProperty("joust.aiken.fixture")).toFile());
        // The deployable build's hashes (#230 review round 4: the default build, -t compact without check names).
        var hashes = fixture.has("scriptHashes") && fixture.get("scriptHashes").has("default")
                ? fixture.get("scriptHashes").get("default") : fixture.get("scriptHashes");
        assertEquals(hashes.get("Counter2").asText(), hash, "the consumer's Counter2 has the fixture's Aiken hash (D5)");

        BuildResult second = runner("compileJava", "--configuration-cache", "-Pjoust.aiken=tools/aiken").build();
        assertTrue(second.getOutput().contains("Configuration cache entry reused"), second.getOutput());
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":compileJava").getOutcome());

        // Another binary at the same path, reporting the same version: compileJava runs again (the binary is an input).
        script(tool, "# another build of the same version\nexec '" + real + "' \"$@\"");
        BuildResult replaced = runner("compileJava", "--configuration-cache", "-Pjoust.aiken=tools/aiken").build();
        assertEquals(TaskOutcome.SUCCESS, replaced.task(":compileJava").getOutcome(), "a replaced compiler rebuilds");

        // A missing compiler, another version, a pre-release, and a --version that fails: the processor refuses (I7).
        script(project.resolve("tools/old"), "echo 'aiken v1.1.22+abc'");
        script(project.resolve("tools/rc"), "echo 'aiken v1.1.23-rc1'");
        script(project.resolve("tools/broken"), "echo 'aiken v1.1.23'; exit 3");
        for (String bad : List.of("/no/such/aiken", "tools/old", "tools/rc", "tools/broken")) {
            BuildResult r = runner("compileJava", "--configuration-cache", "-Pjoust.aiken=" + bad).buildAndFail();
            assertTrue(r.getOutput().contains("JSC1401"), bad + ": " + r.getOutput());
        }
    }
}
