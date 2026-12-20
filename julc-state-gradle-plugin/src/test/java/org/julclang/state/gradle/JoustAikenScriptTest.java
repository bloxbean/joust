package org.julclang.state.gradle;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * gradle/joust-aiken.gradle, the plugin's Aiken wiring for the JOUST build's own modules (#234 review C1, C2, C10): a
 * small project applies it with a stand-in compiler (only its version is read: no contract is compiled) and checks the
 * version grammar and probe, the binary as an input, the configuration cache, and that the work directory is emptied
 * without following a link.
 */
class JoustAikenScriptTest {
    @TempDir Path temp;
    @TempDir Path testKit;
    Path project;

    @BeforeEach
    void project() throws IOException {
        project = Files.createDirectory(temp.resolve("app")).toRealPath();
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'app'\n");
        // A module as the JOUST build's are: a generateJsc task, then the script.
        Files.writeString(project.resolve("build.gradle"), """
                plugins { id 'java' }
                // Stands in for JscMain: creates the outputs the script declares as compileJava inputs.
                tasks.register('generateJsc', JavaExec) { mainClass = 'none' }
                apply from: '%s'
                tasks.named('generateJsc') {
                    def out = layout.buildDirectory.dir('generated/aiken')
                    actions.clear()
                    doLast { out.get().asFile.mkdirs() }
                }
                tasks.named('compileJava') { dependsOn 'generateJsc' }
                """.formatted(System.getProperty("joust.aiken.script").replace("\\", "/")));
        Files.createDirectories(project.resolve("src/main/java"));
        Files.writeString(project.resolve("src/main/java/App.java"), "class App {}\n");
    }

    void compiler(String name, String body) throws IOException {
        Path f = project.resolve("tools/" + name);
        Files.createDirectories(f.getParent());
        Files.writeString(f, "#!/bin/sh\n" + body + "\n");
        assertTrue(f.toFile().setExecutable(true));
    }

    GradleRunner runner(String... args) {
        var all = new ArrayList<>(List.of(args));
        all.add("--configuration-cache");
        return GradleRunner.create().withTestKitDir(testKit.toFile()).withProjectDir(project.toFile()).withArguments(all);
    }

    @Test
    void theVersionMustBeThePin_fromARunThatSucceeds() throws IOException {
        compiler("rc", "echo 'aiken v1.1.23-rc1'");
        compiler("old", "echo 'aiken v1.1.22+abc'");
        compiler("broken", "echo 'aiken v1.1.23+abc'; exit 3");
        compiler("chatty", "echo 'aiken v1.1.23+abc and more'");
        for (String bad : List.of("rc", "old", "broken", "chatty")) {
            BuildResult r = runner("compileJava", "-Pjoust.aiken=tools/" + bad, "-Pjoust.aiken.required=true").buildAndFail();
            assertTrue(r.getOutput().contains("the Aiken compiler is required"), bad + ": " + r.getOutput());
            assertTrue(r.getOutput().contains(bad.equals("broken") ? "--version exited with 3" : "not the pinned v1.1.23"), bad + ": " + r.getOutput());
        }
        // #234 review C22: one predicate, case-insensitive, from -P or -D (the Gradle property wins).
        assertTrue(runner("compileJava", "-Pjoust.aiken=tools/rc", "-Pjoust.aiken.required= TRUE ").buildAndFail().getOutput()
                .contains("the Aiken compiler is required"));
        assertTrue(runner("compileJava", "-Pjoust.aiken=tools/rc", "-Djoust.aiken.required=True").buildAndFail().getOutput()
                .contains("the Aiken compiler is required"));
        assertEquals(TaskOutcome.SKIPPED, runner("compileJava", "-Pjoust.aiken=tools/rc", "-Pjoust.aiken.required=FALSE",
                "-Djoust.aiken.required=true").build().task(":compileJava").getOutcome());
        // Not required: the module is skipped with a notice.
        // (-P...=false: the test JVM's -Djoust.aiken.required=true can reach TestKit's daemon, and the script reads it.)
        BuildResult skipped = runner("compileJava", "-Pjoust.aiken=tools/rc", "-Pjoust.aiken.required=false").build();
        assertTrue(skipped.getOutput().contains("SKIPPED"), skipped.getOutput());
        assertEquals(TaskOutcome.SKIPPED, skipped.task(":compileJava").getOutcome());
    }

    @Test
    void theBinaryIsAnInput_andTheConfigurationCacheIsReused() throws IOException {
        compiler("aiken", "echo 'aiken v1.1.23'");   // the bare form
        BuildResult first = runner("compileJava", "-Pjoust.aiken=tools/aiken", "-Pjoust.aiken.required=true").build();
        assertEquals(TaskOutcome.SUCCESS, first.task(":compileJava").getOutcome(), first.getOutput());
        assertTrue(first.getOutput().contains("Configuration cache entry stored"), first.getOutput());
        BuildResult second = runner("compileJava", "-Pjoust.aiken=tools/aiken", "-Pjoust.aiken.required=true").build();
        assertTrue(second.getOutput().contains("Configuration cache entry reused"), second.getOutput());
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":compileJava").getOutcome());
        // Another build of the same version at the same path: compileJava runs again.
        compiler("aiken", "# another build\necho 'aiken v1.1.23'");
        BuildResult replaced = runner("compileJava", "-Pjoust.aiken=tools/aiken", "-Pjoust.aiken.required=true").build();
        assertEquals(TaskOutcome.SUCCESS, replaced.task(":compileJava").getOutcome(), replaced.getOutput());
        // The version with a +commit suffix is the pin too.
        compiler("aiken", "echo 'aiken v1.1.23+8949565'");
        assertEquals(TaskOutcome.SUCCESS, runner("compileJava", "-Pjoust.aiken=tools/aiken", "-Pjoust.aiken.required=true").build()
                .task(":compileJava").getOutcome());
    }

    @Test
    void theWorkDirectoryIsEmptiedWithoutFollowingALink() throws IOException {
        compiler("aiken", "echo 'aiken v1.1.23'");
        Path outside = Files.createDirectories(temp.resolve("outside"));
        Files.writeString(outside.resolve("keep.txt"), "not the build's");
        // A nested link: removed, its target kept.
        Path work = Files.createDirectories(project.resolve("build/aiken/project-1"));
        Files.createSymbolicLink(work.resolve("link"), outside);
        runner("compileJava", "-Pjoust.aiken=tools/aiken", "-Pjoust.aiken.required=true").build();
        try (var s = Files.list(project.resolve("build/aiken"))) {
            assertEquals(0, s.count(), "the work directory is emptied");
        }
        assertTrue(Files.exists(outside.resolve("keep.txt")), "the link's target is kept");
        // The work directory a link: the build fails, the target is kept.
        deleteTree(project.resolve("build"));
        Files.createDirectories(project.resolve("build"));
        Files.createSymbolicLink(project.resolve("build/aiken"), outside);
        BuildResult linked = runner("compileJava", "-Pjoust.aiken=tools/aiken", "-Pjoust.aiken.required=true").buildAndFail();
        assertTrue(linked.getOutput().contains("is a symbolic link"), linked.getOutput());
        assertTrue(Files.exists(outside.resolve("keep.txt")));
    }

    static void deleteTree(Path root) throws IOException {
        try (var s = Files.walk(root)) {
            for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }
}
