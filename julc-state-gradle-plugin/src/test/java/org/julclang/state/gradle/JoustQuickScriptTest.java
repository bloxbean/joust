package org.julclang.state.gradle;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * gradle/joust-quick.gradle, the quick build's switch (-Pjoust.quick, quickCheck; PR #288 review F1, F56): a small project
 * applies it and prints the mode. Quick mode turns checks off, so it must never come into a CI or release build by
 * inheritance (a joust.quick in a gradle.properties): on CI it is refused unless -Pjoust.quick.allowCi=true, and
 * -Pjoust.quick=false (as release.yml passes it) wins over the file. It is also refused with the Aiken backend required
 * or a compiler path on the command line, and quickCheck's abbreviations turn it on.
 */
class JoustQuickScriptTest {
    // Under the module's build directory, not JUnit temporary directories: TestKit's daemon can still be writing in them
    // when JUnit deletes them (CI's build job at 4907da57a: "Failed to delete temp directory"). One TestKit directory for
    // the class (one daemon), and a fresh project per test.
    static final Path ROOT = Path.of(System.getProperty("joust.quick.testDir"));
    static final Path TEST_KIT = ROOT.resolve("testkit");
    Path project;

    @BeforeEach
    void project(TestInfo test) throws IOException {
        project = Files.createDirectories(ROOT.resolve("projects").resolve(test.getTestMethod().orElseThrow().getName()
                + "-" + System.nanoTime())).toRealPath();
        Files.writeString(project.resolve("settings.gradle"), "rootProject.name = 'app'\n");
        Files.writeString(project.resolve("build.gradle"), """
                apply from: '%s'
                def quick = joustQuick
                tasks.register('show') { doLast { println "quick=" + quick } }
                tasks.named('quickCheck') { dependsOn 'show' }
                """.formatted(System.getProperty("joust.quick.script").replace("\\", "/")));
    }

    /** The test JVM's environment without CI's variables, plus {@code extra}. */
    static Map<String, String> env(String... extra) {
        var env = new HashMap<>(System.getenv());
        env.remove("CI");
        env.remove("GITHUB_ACTIONS");
        for (int i = 0; i < extra.length; i += 2) env.put(extra[i], extra[i + 1]);
        return env;
    }

    GradleRunner runner(Map<String, String> env, String... args) {
        var all = new ArrayList<>(List.of(args));
        // The test JVM's -Djoust.aiken.required=true (CI's Aiken jobs) can reach TestKit's daemon: the Gradle property wins.
        if (all.stream().noneMatch(a -> a.startsWith("-Pjoust.aiken.required"))) all.add("-Pjoust.aiken.required=false");
        return GradleRunner.create().withTestKitDir(TEST_KIT.toFile()).withProjectDir(project.toFile()).withArguments(all)
                .withEnvironment(env);
    }

    static boolean quick(BuildResult r) {
        String out = r.getOutput();
        assertTrue(out.contains("quick=true") || out.contains("quick=false"), out);
        return out.contains("quick=true");
    }

    void inherited() throws IOException {
        Files.writeString(project.resolve("gradle.properties"), "joust.quick=true\n");
    }

    @Test
    void anInheritedQuickProperty_isRefusedOnCi() throws IOException {
        inherited();
        for (String variable : List.of("CI", "GITHUB_ACTIONS")) {
            BuildResult r = runner(env(variable, "true"), "show").buildAndFail();
            assertTrue(r.getOutput().contains("but " + variable + " is set"), variable + ": " + r.getOutput());
        }
        // Off the CI, the file's property turns quick mode on.
        assertTrue(quick(runner(env(), "show").build()));
        assertTrue(quick(runner(env("CI", "false"), "show").build()));
    }

    @Test
    void anInheritedOverride_isNoOverride() throws IOException {
        // #288 r2 F1: -Pjoust.quick.allowCi counts only from the command line, never from another project property source.
        Files.writeString(project.resolve("gradle.properties"), "joust.quick=true\njoust.quick.allowCi=true\n");
        assertTrue(runner(env("CI", "true"), "show").buildAndFail().getOutput().contains("but CI is set"));
        Files.writeString(project.resolve("gradle.properties"), "joust.quick=true\nsystemProp.org.gradle.project.joust.quick.allowCi=true\n");
        assertTrue(runner(env("CI", "true"), "show").buildAndFail().getOutput().contains("but CI is set"));
        inherited();
        assertTrue(runner(env("CI", "true", "ORG_GRADLE_PROJECT_joust.quick.allowCi", "true"), "show").buildAndFail().getOutput()
                .contains("but CI is set"));
        assertTrue(runner(env("GITHUB_ACTIONS", "true"), "show", "-Dorg.gradle.project.joust.quick.allowCi=true").buildAndFail()
                .getOutput().contains("but GITHUB_ACTIONS is set"));
        // Quick mode from the environment is refused on CI too.
        Files.delete(project.resolve("gradle.properties"));
        assertTrue(runner(env("CI", "true", "ORG_GRADLE_PROJECT_joust.quick", "true"), "show").buildAndFail().getOutput()
                .contains("but CI is set"));
    }

    @Test
    void theReleaseBuildsOverride_turnsItOff() throws IOException {
        inherited();
        // release.yml's -Pjoust.quick=false wins over gradle.properties: the full build, on CI too.
        assertFalse(quick(runner(env("CI", "true", "GITHUB_ACTIONS", "true"), "show", "-Pjoust.quick=false").build()));
        // On purpose only.
        assertTrue(quick(runner(env("CI", "true"), "show", "-Pjoust.quick.allowCi=true").build()));
    }

    @Test
    void theReleaseWorkflowsBuild_saysQuickIsOff() throws IOException {
        Path root = Path.of(System.getProperty("joust.quick.script")).getParent().getParent();
        var builds = Files.readAllLines(root.resolve(".github/workflows/release.yml")).stream()
                .filter(l -> l.contains("./gradlew clean build")).toList();
        assertEquals(1, builds.size(), builds.toString());
        assertTrue(builds.get(0).contains(" -Pjoust.quick=false"), builds.get(0));
    }

    @Test
    void quickCheck_byItsNameAndAbbreviations() {
        assertFalse(quick(runner(env(), "show").build()));
        // Gradle's matching, then its case-insensitive fallback (#288 r2 F8).
        for (String name : List.of("quickCheck", ":quickCheck", "quickC", "qC", "quick", "quickc", "QC", "quickcheck", "QUICKCHECK")) {
            assertTrue(quick(runner(env(), name).build()), name);
        }
        // An option's value is not a task name (#288 r2 F62).
        assertFalse(quick(runner(env(), "show", "help", "--task", "qC").build()));
        assertTrue(runner(env(), "quickCheck", "-Pjoust.quick=false").buildAndFail().getOutput()
                .contains("not with -Pjoust.quick=false"));
        // On CI by name too.
        assertTrue(runner(env("GITHUB_ACTIONS", "true"), "qC").buildAndFail().getOutput().contains("but GITHUB_ACTIONS is set"));
    }

    @Test
    void notWithTheAikenBackendAskedFor() {
        assertTrue(runner(env(), "show", "-Pjoust.quick", "-Pjoust.aiken.required=true").buildAndFail().getOutput()
                .contains("not with -Pjoust.aiken.required=true"));
        assertTrue(runner(env(), "quickCheck", "-Pjoust.aiken=/opt/aiken").buildAndFail().getOutput()
                .contains("not with -Pjoust.aiken=<path>"));
    }
}
