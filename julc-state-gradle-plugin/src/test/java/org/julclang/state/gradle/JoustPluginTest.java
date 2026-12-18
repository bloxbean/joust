package org.julclang.state.gradle;

import org.gradle.api.Project;
import org.gradle.api.artifacts.Dependency;
import org.gradle.api.internal.project.ProjectInternal;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.api.tasks.testing.Test;
import org.gradle.testfixtures.ProjectBuilder;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** ADR-0017 D1: what applying {@code org.julclang.joust} configures (I6, plugin part). */
class JoustPluginTest {

    @TempDir
    Path dir;

    static Properties versions() throws IOException {
        Properties p = new Properties();
        try (var in = JoustPluginTest.class.getResourceAsStream("/META-INF/joust/gradle-plugin.properties")) {
            p.load(in);
        }
        return p;
    }

    Project project() {
        Project p = ProjectBuilder.builder().withProjectDir(dir.toFile()).build();
        p.getPluginManager().apply(JoustPlugin.ID);
        ((ProjectInternal) p).evaluate();
        return p;
    }

    static List<String> deps(Project p, String configuration) {
        return p.getConfigurations().getByName(configuration).getDependencies().stream()
                .map(d -> d.getGroup() + ":" + d.getName() + (d.getVersion() == null ? "" : ":" + d.getVersion()))
                .sorted().collect(Collectors.toList());
    }

    @org.junit.jupiter.api.Test
    void versionsAreThisBuilds() throws IOException {
        Properties v = versions();
        assertThat(v.getProperty("joust")).isNotBlank().doesNotEndWith("-SNAPSHOT-SNAPSHOT");
        assertThat(v.getProperty("julc")).isNotBlank();
        assertThat(v.getProperty("ccl")).isNotBlank();
        // The effective version (commit-qualified for snapshots), not gradle.properties' raw value.
        assertThat(v.getProperty("joust")).isEqualTo(System.getProperty("joust.version"));
    }

    @org.junit.jupiter.api.Test
    void dependenciesAtThePluginsVersions() throws IOException {
        Properties v = versions();
        String j = v.getProperty("joust");
        Project p = project();
        assertThat(deps(p, "implementation")).containsExactly(
                "com.bloxbean.cardano:cardano-client-backend-blockfrost:" + v.getProperty("ccl"),
                "org.julclang:julc-state-runtime:" + j);
        var host = p.getConfigurations().getByName("joustHost");
        assertThat(host.isCanBeResolved()).isTrue();
        assertThat(host.isCanBeConsumed()).isFalse();
        assertThat(host.isTransitive()).isFalse();
        assertThat(deps(p, "joustHost")).containsExactly("org.julclang:julc-state-host:" + j, "org.julclang:julc-state-serve:" + j);
        assertThat(deps(p, "annotationProcessor")).containsExactly(
                "org.julclang:julc-annotation-processor:" + v.getProperty("julc"),
                "org.julclang:julc-state-api:" + j,
                "org.julclang:julc-state-processor:" + j);
        Dependency onchain = p.getConfigurations().getByName("annotationProcessor").getAllDependencies().stream()
                .filter(d -> d.getName().equals("julc-state-api")).findFirst().orElseThrow();
        assertThat(((org.gradle.api.artifacts.ModuleDependency) onchain).getArtifacts())
                .extracting(a -> a.getClassifier()).containsExactly("onchain");
        assertThat(deps(p, "testImplementation")).containsExactly("org.julclang:julc-state-testkit:" + j);
        assertThat(deps(p, "testRuntimeOnly")).containsExactly("org.junit.platform:junit-platform-launcher");
    }

    @org.junit.jupiter.api.Test
    void blockfrostCanBeLeftOut() {
        Project p = ProjectBuilder.builder().withProjectDir(dir.toFile()).build();
        p.getPluginManager().apply(JoustPlugin.ID);
        p.getExtensions().getByType(JoustExtension.class).getBlockfrost().set(false);
        ((ProjectInternal) p).evaluate();
        assertThat(deps(p, "implementation")).noneMatch(d -> d.contains("blockfrost"));
    }

    @org.junit.jupiter.api.Test
    void compileTestAndRunSettings() {
        Project p = project();
        assertThat(p.getExtensions().getByType(JavaPluginExtension.class).getToolchain().getLanguageVersion().get()
                .asInt()).isEqualTo(25);
        JavaCompile compile = (JavaCompile) p.getTasks().getByName("compileJava");
        assertThat(compile.getOptions().getCompilerArgs()).containsOnlyOnce("-parameters");
        assertThat(compile.getOptions().getEncoding()).isEqualTo("UTF-8");
        Test test = (Test) p.getTasks().getByName("test");
        assertThat(test.getJvmArgs()).contains("--enable-native-access=ALL-UNNAMED");
        assertThat(test.getSystemProperties()).containsEntry("joust.mapStore", "memory");
        JavaExec run = p.getTasks().register("demo", JavaExec.class).get();
        assertThat(run.getJvmArgs()).contains("--enable-native-access=ALL-UNNAMED");
        assertThat(p.getTasks().findByName("generateJsc")).isNull();
    }

    /**
     * C1 on #99, at the task-option boundary: acceptJscAbi with none of its options is the bare acceptance; with all three,
     * the bound one; with any incomplete set (or a malformed one), it refuses before JscMain runs, so nothing is written.
     */
    @org.junit.jupiter.api.Test
    void acceptJscAbiNeverTurnsPartialOptionsIntoTheBareAcceptance() throws IOException {
        Files.createDirectories(dir.resolve("src/main/jsc/app"));
        Project p = project();
        String h = "a".repeat(64);
        java.util.function.Function<String[], java.util.List<String>> args = (opts) -> {
            AcceptJscAbi t = p.getTasks().register("accept" + java.util.UUID.randomUUID().toString().replace("-", ""), AcceptJscAbi.class).get();
            if (opts[0] != null) t.getContract().set(opts[0]);
            if (opts[1] != null) t.getCommittedSha256().set(opts[1]);
            if (opts[2] != null) t.getSha256().set(opts[2]);
            return t.acceptance();
        };
        assertThat(args.apply(new String[]{null, null, null})).containsExactly("--accept-abi");
        assertThat(args.apply(new String[]{"app.A", "none", h})).containsExactly("--accept-abi=app.A@none.." + h);
        for (String[] partial : new String[][]{{null, "none", h}, {"A", null, h}, {"A", "none", null}, {null, null, h}, {null, "none", null},
                {"A", null, null}, {"A b", "none", h}, {"A", "x", h}, {"A", "none", "y"}}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> args.apply(partial)).isInstanceOf(org.gradle.api.GradleException.class)
                    .hasMessageContaining("nothing was accepted");
        }
        // The registered task's argument provider asks acceptance() when the task runs: a partial set fails it there.
        AcceptJscAbi registered = (AcceptJscAbi) p.getTasks().getByName("acceptJscAbi");
        registered.getSha256().set(h);
        var failing = new java.util.ArrayList<String>();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> registered.getArgumentProviders().forEach(a -> a.asArguments().forEach(failing::add)))
                .isInstanceOf(org.gradle.api.GradleException.class);
    }

    @org.junit.jupiter.api.Test
    void jscWhenThereAreJscSources() throws IOException {
        Files.createDirectories(dir.resolve("src/main/jsc/app"));
        Project p = project();
        JavaExec gen = (JavaExec) p.getTasks().getByName("generateJsc");
        assertThat(gen.getMainClass().get()).isEqualTo("org.julclang.state.dsl.JscMain");
        assertThat(deps(p, "joustJsc")).containsExactly("org.julclang:julc-state-dsl:" + versions().getProperty("joust"));
        var main = p.getExtensions().getByType(JavaPluginExtension.class).getSourceSets().getByName("main");
        assertThat(main.getJava().getSrcDirs()).contains(
                p.getLayout().getBuildDirectory().dir("generated/sources/jsc/java/main").get().getAsFile());
        // ADR-0018 D12 (r12, review r1 F4): the message maps are resources beside the classes, built by generateJsc.
        var processResources = p.getTasks().getByName("processResources");
        assertThat(processResources.getTaskDependencies().getDependencies(processResources).stream().map(t -> t.getName()).toList()).contains("generateJsc");
        // ADR-0018 D12 (review F1, S3): generateJsc never accepts an ABI manifest, whatever the properties; only the
        // acceptJscAbi task passes --accept-abi.
        assertThat(gen.getSystemProperties()).doesNotContainKey("joust.acceptAbi");
        var genArgs = new java.util.ArrayList<String>();
        gen.getArgumentProviders().forEach(a -> a.asArguments().forEach(genArgs::add));
        assertThat(genArgs).doesNotContain("--accept-abi").doesNotContain("--accept-lock").hasSize(4);
        // ADR-0018 J12: joust.lock is checked at every lowering; only acceptJoustLock writes it.
        assertThat(genArgs.get(2)).isEqualTo("--lock");
        assertThat(genArgs.get(3).replace('\\', '/')).endsWith("/joust.lock");
        JavaExec acceptLock = (JavaExec) p.getTasks().getByName("acceptJoustLock");
        var lockArgs = new java.util.ArrayList<String>();
        acceptLock.getArgumentProviders().forEach(a -> a.asArguments().forEach(lockArgs::add));
        assertThat(lockArgs).contains("--accept-lock");
        JavaExec accept = (JavaExec) p.getTasks().getByName("acceptJscAbi");
        assertThat(accept.getMainClass().get()).isEqualTo("org.julclang.state.dsl.JscMain");
        var acceptArgs = new java.util.ArrayList<String>();
        accept.getArgumentProviders().forEach(a -> a.asArguments().forEach(acceptArgs::add));
        assertThat(acceptArgs).endsWith("--accept-abi");
        assertThat(acceptArgs.get(0)).isEqualTo(genArgs.get(0));
        // Review F12, S10: the manifests are checked against the processor's descriptions after compileJava, in check.
        JavaExec checkAbi = (JavaExec) p.getTasks().getByName("checkJscAbi");
        var checkArgs = new java.util.ArrayList<String>();
        checkAbi.getArgumentProviders().forEach(a -> a.asArguments().forEach(checkArgs::add));
        assertThat(checkArgs.get(0)).isEqualTo("--check-abi");
        assertThat(checkArgs.get(1)).isEqualTo(genArgs.get(0));
        assertThat(checkArgs.get(2).replace('\\', '/')).endsWith("classes/java/main/META-INF/joust");
        assertThat(checkAbi.getDependsOn()).contains("compileJava");
        assertThat(p.getTasks().getByName("check").getDependsOn().stream().map(String::valueOf).toList().toString()).contains("checkJscAbi");
        // The v1 language is gone, and with it migrateJsc.
        assertThat(p.getTasks().findByName("migrateJsc")).isNull();
        // ADR-0018 D12: compileJava's diagnostics on generated Java remapped to .jsc positions, after it.
        JavaExec remap = (JavaExec) p.getTasks().getByName("remapJscDiagnostics");
        var remapArgs = new java.util.ArrayList<String>();
        remap.getArgumentProviders().forEach(a -> a.asArguments().forEach(remapArgs::add));
        assertThat(remapArgs.get(0)).isEqualTo("--remap");
        assertThat(remapArgs.get(1).replace('\\', '/')).endsWith("build/jsc/javac.log");
        assertThat(remapArgs.get(2)).isEqualTo(genArgs.get(1));
        assertThat(remapArgs.get(3)).isEqualTo(genArgs.get(0));
        assertThat(p.getTasks().getByName("compileJava").getFinalizedBy().getDependencies(null).stream().map(org.gradle.api.Task::getName).toList()).contains("remapJscDiagnostics");
    }

    /**
     * ADR-0018 D9 (M4b): a joustLibrary dependency is taken as on-chain sources: extracted, compiled into the project,
     * passed to the lowering (whose certifier, julc-state-toolchain, joins the tool's class path), checked not to reach the
     * runtime class path from elsewhere, and its class files recorded after compileJava.
     */
    @org.junit.jupiter.api.Test
    void javaLibrariesAreSourcesOnly() throws IOException {
        Files.createDirectories(dir.resolve("src/main/jsc/app"));
        // Design F3 (r2): julc-state-toolchain is not published, so a joustLibrary dependency fails fast, with the reason.
        Project failing = ProjectBuilder.builder().withProjectDir(dir.toFile()).build();
        failing.getPluginManager().apply(JoustPlugin.ID);
        failing.getDependencies().add("joustLibrary", "com.acme:allow-list:1.0");
        var e = org.assertj.core.api.Assertions.catchThrowable(() -> ((ProjectInternal) failing).evaluate());
        assertThat(String.valueOf(e) + (e == null ? "" : String.valueOf(e.getCause())))
                .contains("not available through the JOUST Gradle plugin yet").contains("julc-state-toolchain");
        // The wiring, for a build that supplies the toolchain itself.
        Files.createDirectories(dir.resolve("experimental/src/main/jsc/app"));
        Project p = ProjectBuilder.builder().withProjectDir(dir.resolve("experimental").toFile()).build();
        p.getExtensions().getExtraProperties().set("joust.javaLibraries", "experimental");
        p.getPluginManager().apply(JoustPlugin.ID);
        p.getDependencies().add("joustLibrary", "com.acme:allow-list:1.0");
        ((ProjectInternal) p).evaluate();
        var libs = p.getConfigurations().getByName("joustLibrary");
        assertThat(libs.isCanBeConsumed()).isFalse();
        assertThat(libs.isTransitive()).isFalse();
        assertThat(deps(p, "joustJsc")).containsExactly("org.julclang:julc-state-dsl:" + versions().getProperty("joust"),
                "org.julclang:julc-state-toolchain:" + versions().getProperty("joust"));
        JavaExec gen = (JavaExec) p.getTasks().getByName("generateJsc");
        var genArgs = new java.util.ArrayList<String>();
        gen.getArgumentProviders().forEach(a -> a.asArguments().forEach(genArgs::add));
        assertThat(genArgs).hasSize(6);
        assertThat(genArgs.get(2)).isEqualTo("--java-libraries");
        assertThat(genArgs.get(3).replace('\\', '/')).endsWith("build/joust/library-sources");
        assertThat(genArgs.get(4)).isEqualTo("--lock");
        // Review r2 S3: the extracted sources are no source directory; only the certified closure generateJsc writes is.
        var main = p.getExtensions().getByType(JavaPluginExtension.class).getSourceSets().getByName("main");
        assertThat(main.getJava().getSrcDirs()).doesNotContain(p.getLayout().getBuildDirectory().dir("joust/library-sources").get().getAsFile());
        JavaExec check = (JavaExec) p.getTasks().getByName("checkJoustLibraries");
        assertThat(check.getMainClass().get()).isEqualTo("org.julclang.state.dsl.JscMain");
        assertThat(p.getTasks().getByName("check").getDependsOn().stream().map(String::valueOf).toList().toString()).contains("checkJoustLibraries");
        // Review r2 F5, S3: the duplicate-class check runs before compileJava, so for test, jar and run too.
        assertThat(p.getTasks().getByName("compileJava").getTaskDependencies().getDependencies(null).stream().map(org.gradle.api.Task::getName).toList())
                .contains("checkJoustLibraries");
        assertThat(p.getTasks().getByName("compileJava").getFinalizedBy().getDependencies(null).stream().map(org.gradle.api.Task::getName).toList())
                .contains("recordJoustLibraries");
        // Without such a dependency, nothing changes: the lowering is not given --java-libraries, nor the certifier.
        Project plain = project();
        assertThat(deps(plain, "joustJsc")).containsExactly("org.julclang:julc-state-dsl:" + versions().getProperty("joust"));
    }

    // ---- TestKit: a real Gradle build of a project applying the plugin (no dependency resolution needed)

    GradleRunner runner(String buildGradle, String... args) throws IOException {
        Files.writeString(dir.resolve("settings.gradle"), "rootProject.name = 'app'\n");
        Files.writeString(dir.resolve("build.gradle"), buildGradle);
        return GradleRunner.create().withProjectDir(dir.toFile()).withPluginClasspath().withArguments(args);
    }

    @org.junit.jupiter.api.Test
    void aToolchainBelow25IsRefused() throws IOException {
        BuildResult r = runner("""
                plugins { id 'org.julclang.joust' }
                java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }
                """, "help").buildAndFail();
        assertThat(r.getOutput()).contains("JOUST needs a Java 25 toolchain").contains("Java 21");
    }

    @org.junit.jupiter.api.Test
    void proofToolIsIsolatedAndOnlyReceivesAuthoredSources() throws IOException {
        Path root = dir.toRealPath();
        Path jsc = Files.createDirectories(root.resolve("src/main/jsc"));
        Project p = project();
        assertThat(deps(p, "joustProof")).containsExactly("org.julclang:julc-state-proof:" + versions().getProperty("joust"));
        var verify = (JoustVerify) p.getTasks().getByName("joustVerify");
        verify.getContractClasspath().setFrom(p.files("compile.jar"));
        assertThat(verify.getDependsOn()).contains("classes", "checkJscAbi");
        assertThat(verify.arguments()).containsExactly("--src", jsc.toFile().getAbsolutePath(),
                "--out", root.resolve("build/joust/verification").toString(),
                "--artifacts", root.resolve("build/classes/java/main").toString(),
                "--classpath", root.resolve("compile.jar").toString(),
                "--ir-root", root.resolve("build/generated/sources/jsc/java/main").toString());
        Files.createDirectories(root.resolve("build/generated/sources/jsc/java/main"));
        Files.createDirectories(root.resolve("src/main/java"));
        assertThat(verify.arguments()).containsSubsequence("--src", root.resolve("src/main/java").toString())
                .doesNotContainSequence("--src", root.resolve("build/generated/sources/jsc/java/main").toString());
        assertThat(p.getTasks().getByName("build").getDependsOn()).doesNotContain(verify);
    }

    @org.junit.jupiter.api.Test
    void proofOptionsReachTheWorkerAfterClassesAndAreNeverSkippedByTheCache() throws IOException {
        // A recording worker, separate from the actual solver, so TestKit can run fully offline.
        Path src = Files.createDirectories(dir.resolve("src/main/java"));
        Files.writeString(src.resolve("ProofMain.java"), """
                package org.julclang.state.dsl.v2;
                public class ProofMain {
                    public static void main(String[] args) { System.out.println(String.join("|", args)); }
                }
                """);
        String script = """
                plugins { id 'org.julclang.joust' }
                joust.blockfrost = false
                configurations.implementation.dependencies.clear()
                configurations.annotationProcessor.dependencies.clear()
                joustVerify.runnerClasspath.setFrom(files('build/classes/java/main'))
                """;
        String[] opts = {"joustVerify", "--property=app.C/action/a/x", "--property=app.C/invariant/y",
                "--backend=z3", "--assurance=high", "--expected=proof file.json", "--offline", "--configuration-cache"};
        for (int i = 0; i < 2; i++) {
            var result = runner(script, opts).build();
            assertThat(result.task(":classes")).isNotNull();
            assertThat(result.task(":test")).isNull();
            assertThat(result.getOutput()).contains("--src|" + src.toRealPath(),
                    "--property|app.C/action/a/x|--property|app.C/invariant/y|--backend|z3|--assurance|high|--expected|proof file.json",
                    i == 0 ? "Configuration cache entry stored" : "Configuration cache entry reused");
        }
    }

    @org.junit.jupiter.api.Test
    void configurationCacheCompatible() throws IOException {
        Files.createDirectories(dir.resolve("src/main/jsc/app"));
        String build = "plugins { id 'org.julclang.joust' }\n";
        BuildResult first = runner(build, "tasks", "--configuration-cache").build();
        assertThat(first.getOutput()).contains("generateJsc").contains("Configuration cache entry stored");
        BuildResult second = runner(build, "tasks", "--configuration-cache").build();
        assertThat(second.getOutput()).contains("Configuration cache entry reused");
    }
}
