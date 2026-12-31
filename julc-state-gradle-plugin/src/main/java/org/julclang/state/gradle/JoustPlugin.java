package org.julclang.state.gradle;

import org.gradle.api.Action;
import org.gradle.api.GradleException;
import org.gradle.api.Task;
import org.gradle.api.logging.StandardOutputListener;
import org.gradle.api.file.RegularFile;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.Dependency;
import org.gradle.api.file.Directory;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.SourceSet;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.api.tasks.testing.Test;
import org.gradle.jvm.toolchain.JavaLanguageVersion;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Properties;

/**
 * {@code org.julclang.joust}: everything a JOUST project needs to build, test and run (ADR-0017 D1).
 *
 * <ul>
 *   <li>the {@code java} plugin, with a Java 25 toolchain by convention (the JOUST processor is Java 25 bytecode);</li>
 *   <li>the runtime, the Blockfrost backend (DevKit), the testkit and the JUnit Platform launcher;</li>
 *   <li>the JOUST processor, JuLC's processor and the on-chain API sources on the annotation processor path;</li>
 *   <li>{@code -parameters}, UTF-8, native access for tests and {@code run}, MerkleMap mirrors in memory for tests;</li>
 *   <li>{@code generateJsc}, when {@code src/main/jsc} exists: {@code .jsc} lowered to Java before compiling; with it
 *       {@code acceptJscAbi}, {@code checkJscAbi} and {@code remapJscDiagnostics} (ADR-0018);</li>
 *   <li>{@code joust { onchain = 'aiken' }}: the {@code .jsc} contracts' validators built by the pinned Aiken compiler
 *       (ADR-0026 D1, D6); {@code -Pjoust.traces}: each failing validator check traces its name (debugging only).</li>
 * </ul>
 *
 * <p>Every version comes from the JOUST build that produced the plugin ({@code META-INF/joust/gradle-plugin.properties}),
 * so upgrading a project is the plugin's version. The plugin adds no repositories.
 */
public class JoustPlugin implements Plugin<Project> {

    public static final String ID = "org.julclang.joust";
    static final int JAVA = 25;
    static final String MAIN_JSC = "src/main/jsc";
    static final String ONCHAIN_JULC = "julc";
    static final String ONCHAIN_AIKEN = "aiken";

    @Override
    public void apply(Project project) {
        Versions versions = Versions.load();
        project.getPluginManager().apply(JavaPlugin.class);
        JoustExtension joust = project.getExtensions().create("joust", JoustExtension.class);
        joust.getBlockfrost().convention(true);
        joust.getOnchain().convention(project.getProviders().gradleProperty("joust.onchain").orElse(ONCHAIN_JULC));

        JavaPluginExtension java = project.getExtensions().getByType(JavaPluginExtension.class);
        java.getToolchain().getLanguageVersion().convention(JavaLanguageVersion.of(JAVA));
        project.afterEvaluate(p -> {
            JavaLanguageVersion v = java.getToolchain().getLanguageVersion().getOrNull();
            if (v != null && !v.canCompileOrRun(JAVA)) {
                throw new GradleException("JOUST needs a Java " + JAVA + " toolchain (its processor is Java " + JAVA
                        + " bytecode), but this project's toolchain is Java " + v.asInt() + ". Remove the toolchain"
                        + " setting, or set it to " + JAVA + " or later.");
            }
        });

        var deps = project.getDependencies();
        String jv = versions.joust();
        deps.add(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME, "org.julclang:julc-state-runtime:" + jv);
        Provider<List<Dependency>> blockfrost = joust.getBlockfrost().map(on -> on
                ? List.of(deps.create("com.bloxbean.cardano:cardano-client-backend-blockfrost:" + versions.ccl()))
                : List.of());
        project.getConfigurations().named(JavaPlugin.IMPLEMENTATION_CONFIGURATION_NAME)
                .configure(c -> c.getDependencies().addAllLater(blockfrost));
        deps.add(JavaPlugin.ANNOTATION_PROCESSOR_CONFIGURATION_NAME, "org.julclang:julc-state-processor:" + jv);
        deps.add(JavaPlugin.ANNOTATION_PROCESSOR_CONFIGURATION_NAME,
                "org.julclang:julc-annotation-processor:" + versions.julc());
        deps.add(JavaPlugin.ANNOTATION_PROCESSOR_CONFIGURATION_NAME, "org.julclang:julc-state-api:" + jv + ":onchain");
        deps.add(JavaPlugin.TEST_IMPLEMENTATION_CONFIGURATION_NAME, "org.julclang:julc-state-testkit:" + jv);
        deps.add(JavaPlugin.TEST_RUNTIME_ONLY_CONFIGURATION_NAME, "org.junit.platform:junit-platform-launcher");

        project.getTasks().withType(JavaCompile.class).configureEach(t -> {
            t.getOptions().setEncoding("UTF-8");
            if (!t.getOptions().getCompilerArgs().contains("-parameters")) {
                t.getOptions().getCompilerArgs().add("-parameters");
            }
        });
        project.getTasks().withType(Test.class).configureEach(t -> {
            t.useJUnitPlatform();
            t.jvmArgs("--enable-native-access=ALL-UNNAMED");
            t.systemProperty("joust.mapStore", "memory");
        });
        project.getTasks().withType(JavaExec.class).configureEach(t -> t.jvmArgs("--enable-native-access=ALL-UNNAMED"));

        HostClasspath.register(project, java, jv);
        JoustVerify.register(project, java, jv);

        // -Pjoust.traces: each failing validator check traces its name, under either backend (debugging only: larger
        // scripts). Without it nothing changes.
        boolean traces = project.getProviders().gradleProperty("joust.traces").map(v -> !"false".equals(v)).getOrElse(false);
        if (traces) {
            project.getTasks().named(JavaPlugin.COMPILE_JAVA_TASK_NAME, JavaCompile.class,
                    t -> t.getOptions().getCompilerArgs().add("-Ajoust.traces=true"));
        }
        project.afterEvaluate(p -> {
            String onchain = joust.getOnchain().get();
            if (!ONCHAIN_JULC.equals(onchain) && !ONCHAIN_AIKEN.equals(onchain)) {
                throw new GradleException("joust { onchain = '" + onchain + "' }: the on-chain backend is 'julc' (the default) or"
                        + " 'aiken' (ADR-0026 D1)");
            }
        });

        if (project.file(MAIN_JSC).isDirectory()) {
            jsc(project, versions, joust);
        }
    }

    /**
     * ADR-0026 D1, D6: under {@code onchain = 'aiken'}, {@code generateJsc} also writes the contracts' Aiken modules and
     * binding files ({@code --onchain aiken --aiken-out build/generated/aiken}), and the processor builds each marked
     * contract's validator with the compiler ({@code -Ajoust.onchain}, {@code -Ajoust.aiken.emitted},
     * {@code -Ajoust.aiken.compiler}, {@code -Ajoust.aiken.work}). The compiler's path and the version it reports, the
     * binding directory and the backend are inputs of {@code compileJava}, so a different compiler rebuilds. The processor
     * checks the version (JSC1401) and fails without a compiler; the plugin never chooses JuLC instead (I7).
     */
    private static void aiken(Project project, JoustExtension joust, TaskProvider<JavaExec> generate) {
        Provider<Boolean> on = joust.getOnchain().map(ONCHAIN_AIKEN::equals);
        Provider<Directory> emitted = project.getLayout().getBuildDirectory().dir("generated/aiken");
        Provider<Directory> work = project.getLayout().getBuildDirectory().dir("aiken");
        // The compiler's search reads -Pjoust.aiken, JOUST_AIKEN and PATH only under onchain = 'aiken' (#234 review D6): a
        // JuLC build's configuration cache does not depend on them.
        var providers = project.getProviders();
        File dir = project.getProjectDir();
        String home = System.getProperty("user.home");
        Provider<String> compiler = on.flatMap(a -> !a ? providers.provider(() -> "")
                : providers.gradleProperty("joust.aiken").orElse("")
                        .zip(providers.environmentVariable("JOUST_AIKEN").orElse(""), (explicit, env) -> List.of(explicit, env))
                        .zip(providers.environmentVariable("PATH").orElse(""),
                                (configured, path) -> locateAiken(configured.get(0), configured.get(1), path, dir, home)));
        generate.configure(t -> {
            t.getOutputs().dir(emitted).withPropertyName("aiken");
            t.getInputs().property("joustOnchain", joust.getOnchain());
            t.getArgumentProviders().add(() -> on.get()
                    ? List.of("--onchain", ONCHAIN_AIKEN, "--aiken-out", emitted.get().getAsFile().getAbsolutePath())
                    : List.of());
        });
        // The whole answer to --version, from a run that exits 0 within a time limit (AikenVersion); the processor checks
        // it against the pin (JSC1401). The binary is an input too, by content: another build at the same path rebuilds.
        Provider<String> version = compiler.flatMap(binary -> {
            File f = new File(binary);
            if (binary.isEmpty() || !f.isFile() || !f.canExecute()) return providers.provider(() -> "");
            return providers.of(AikenVersion.class, spec -> spec.getParameters().getBinary().set(binary));
        });
        Provider<List<File>> binaryFile = compiler.map(binary -> {
            File f = new File(binary);
            return !binary.isEmpty() && f.isFile() ? List.of(f) : List.<File>of();
        });
        project.getTasks().named(JavaPlugin.COMPILE_JAVA_TASK_NAME, JavaCompile.class, t -> {
            t.getInputs().property("joustOnchain", joust.getOnchain());
            t.getInputs().property("joustAikenCompiler", compiler);
            t.getInputs().property("joustAikenVersion", version);
            t.getInputs().files(binaryFile).withPropertyName("joustAikenBinary").withPathSensitivity(org.gradle.api.tasks.PathSensitivity.NONE);
            t.getInputs().files(on.map(a -> a ? List.of(emitted.get()) : List.of())).withPropertyName("joustAikenEmitted")
                    .withPathSensitivity(org.gradle.api.tasks.PathSensitivity.RELATIVE);
            // The compiler's work directory (the kept project): an output, so that removing it rebuilds. The processor makes a
            // fresh <work>/project-<random> per build and never deletes one; build/aiken is the build's, so it is emptied
            // first and holds exactly the last build's project.
            t.getOutputs().dirs(on.map(a -> a ? List.of(work.get()) : List.of())).withPropertyName("joustAikenWork");
            t.doFirst(new EmptyDirectory(on, work.map(Directory::getAsFile), dir));
            t.getOptions().getCompilerArgumentProviders().add(() -> {
                if (!on.get()) return List.of();
                var args = new java.util.ArrayList<>(List.of("-Ajoust.onchain=" + ONCHAIN_AIKEN,
                        "-Ajoust.aiken.emitted=" + emitted.get().getAsFile().getAbsolutePath(),
                        "-Ajoust.aiken.work=" + work.get().getAsFile().getAbsolutePath()));
                // Not found: the processor looks for it again (JOUST_AIKEN, PATH) and fails with the install hint (JSC1401).
                if (!compiler.get().isEmpty()) args.add("-Ajoust.aiken.compiler=" + compiler.get());
                return args;
            });
        });
    }

    /**
     * The Aiken compiler, in AikenCompiler.locate's order: {@code -Pjoust.aiken=<path>}, else {@code JOUST_AIKEN}, else
     * {@code aiken} on {@code PATH}; only when none is configured, aikup's {@code ~/.aiken/bin/aiken}. {@code ""}: none
     * found. A configured path is returned as given, found or not (the processor then names it in its error).
     */
    static String locateAiken(String explicit, String env, String path, File projectDir, String home) {
        if (explicit != null && !explicit.isBlank()) {
            File f = new File(explicit.strip());
            return (f.isAbsolute() ? f : new File(projectDir, explicit.strip())).getAbsolutePath();
        }
        if (env != null && !env.isBlank()) return new File(env.strip()).getAbsolutePath();
        for (String d : path.split(File.pathSeparator)) {
            if (d.isEmpty()) continue;
            for (String n : List.of("aiken", "aiken.exe")) {
                File f = new File(d, n);
                if (f.isFile() && f.canExecute()) return f.getAbsolutePath();
            }
        }
        File aikup = new File(home, ".aiken/bin/aiken");
        return aikup.isFile() && aikup.canExecute() ? aikup.getAbsolutePath() : "";
    }

    /** {@code .jsc} lowered to Java (ADR-0005 D5) before {@code compileJava}; the result compiles like hand-written contracts. */
    private static void jsc(Project project, Versions versions, JoustExtension joust) {
        Configuration tool = project.getConfigurations().create("joustJsc", c -> {
            c.setCanBeConsumed(false);
            c.setCanBeResolved(true);
            c.setDescription("The .jsc lowering (julc-state-dsl)");
        });
        project.getDependencies().add(tool.getName(), "org.julclang:julc-state-dsl:" + versions.joust());
        File src = project.file(MAIN_JSC);
        Provider<Directory> out = project.getLayout().getBuildDirectory().dir("generated/sources/jsc/java/main");

        // ADR-0018 D9 (M4b): Java (JuLC) libraries .jsc imports with java:, taken as on-chain sources only. Their jars'
        // META-INF/plutus-sources are extracted and compiled into this project (the JVM side runs the certified sources,
        // never a jar's classes), certified by generateJsc before an import is admitted (julc-state-toolchain's certifier,
        // added only when there are such libraries), checked not to reach the runtime class path from elsewhere
        // (checkJoustLibraries), and their class files recorded for the runtime's check (recordJoustLibraries).
        Configuration libraries = project.getConfigurations().create("joustLibrary", c -> {
            c.setCanBeConsumed(false);
            c.setCanBeResolved(true);
            c.setTransitive(false);
            c.setDescription("Java (JuLC) on-chain libraries .jsc imports with java: (their META-INF/plutus-sources only)");
        });
        project.getConfigurations().named(tool.getName()).configure(c -> c.getDependencies().addAllLater(project.provider(() ->
                libraries.getDependencies().isEmpty() ? List.<Dependency>of()
                        : List.of(project.getDependencies().create("org.julclang:julc-state-toolchain:" + versions.joust())))));
        Provider<Directory> librarySources = project.getLayout().getBuildDirectory().dir("joust/library-sources");
        TaskProvider<org.gradle.api.tasks.Sync> extract = project.getTasks().register("extractJoustLibraries", org.gradle.api.tasks.Sync.class, t -> {
            t.setGroup("build");
            t.setDescription("Extracts the on-chain sources (META-INF/plutus-sources) of the joustLibrary dependencies");
            t.dependsOn(libraries);
            t.from(project.provider(() -> libraries.getFiles().stream().map(project::zipTree).toList()), spec -> {
                spec.include("META-INF/plutus-sources/**/*.java");
                spec.eachFile(f -> f.setRelativePath(new org.gradle.api.file.RelativePath(true,
                        java.util.Arrays.copyOfRange(f.getRelativePath().getSegments(), 2, f.getRelativePath().getSegments().length))));
                spec.setIncludeEmptyDirs(false);
            });
            t.into(librarySources);
        });
        // Configuration cache (#95's cli job): the tasks hold no Configuration and no Project, only values and providers.
        // Whether there are joustLibrary dependencies is decided once the build script has declared them.
        Provider<Boolean> hasLibraries = project.provider(() -> !libraries.getDependencies().isEmpty());
        CommandLineJavaLibraries javaLibraries = new CommandLineJavaLibraries(hasLibraries, librarySources);
        File lockFile = project.file("joust.lock");
        TaskProvider<JavaExec> generate = project.getTasks().register("generateJsc", JavaExec.class, t -> {
            t.setGroup("build");
            VerificationSources.jsc(t, project.fileTree(src), lockFile,
                    project.getLayout().getBuildDirectory().file("joust/inputs/jsc.sha256").get().getAsFile());
            t.setDescription("Lowers " + MAIN_JSC + "/**/*.jsc to Java @StateContract sources");
            t.setClasspath(tool);
            t.getMainClass().set("org.julclang.state.dsl.JscMain");
            t.getInputs().dir(src).withPropertyName("jsc");
            t.getInputs().files(extract).withPropertyName("javaLibraries");
            t.getOutputs().dir(out).withPropertyName("java");
            t.getArgumentProviders().add(() -> List.of(src.getAbsolutePath(), out.get().getAsFile().getAbsolutePath()));
            t.getArgumentProviders().add(javaLibraries);
            // ADR-0018 J12: joust.lock pins the libraries from outside the sources; a mismatch fails the build.
            t.getInputs().files(lockFile).withPropertyName("lock");
            t.getArgumentProviders().add(() -> List.of("--lock", lockFile.getAbsolutePath()));
        });
        // ADR-0018 D12 (review F1): generateJsc never accepts a .jsc 2 file's ABI manifest (Name.abi.json beside it); a
        // missing or changed one fails it. Only this task accepts: it writes the manifests, to be reviewed and committed.
        // No property switches the gate off.
        Provider<Directory> scratch = project.getLayout().getBuildDirectory().dir("tmp/acceptJscAbi");
        // ADR-0021 D7a: --contract C --committed-sha256 h1 --sha256 h2 accepts that one contract, bound to both manifests.
        project.getTasks().register("acceptJscAbi", AcceptJscAbi.class, t -> {
            t.setGroup("build");
            t.setDescription("Writes the ABI manifests of " + MAIN_JSC + "/**/*.jsc, accepting new and changed ones (--contract C"
                    + " --committed-sha256 h1 --sha256 h2: that one, bound to the manifests jscAbiDiff showed)");
            t.setClasspath(tool);
            t.getMainClass().set("org.julclang.state.dsl.JscMain");
            t.dependsOn(extract);
            t.getArgumentProviders().add(() -> {
                var args = new java.util.ArrayList<String>(List.of(src.getAbsolutePath(), scratch.get().getAsFile().getAbsolutePath()));
                args.addAll(t.acceptance());
                return args;
            });
            t.getArgumentProviders().add(javaLibraries);
        });
        // ADR-0021 D7a: the diff the acceptance is bound to.
        project.getTasks().register("jscAbiDiff", JscAbiDiff.class, t -> {
            t.setGroup("build");
            t.setDescription("Prints the committed ABI manifest of --contract C and the one the build computes now, with their SHA-256");
            t.setClasspath(tool);
            t.getMainClass().set("org.julclang.state.dsl.JscMain");
            t.dependsOn(extract);
            t.getArgumentProviders().add(() -> {
                var args = new java.util.ArrayList<String>(List.of("--abi-diff", src.getAbsolutePath(), t.getContract().get()));
                if (t.getOut().isPresent()) args.add(t.getOut().get());
                return args;
            });
            t.getArgumentProviders().add(javaLibraries);
        });
        aiken(project, joust, generate);
        SourceSet main = project.getExtensions().getByType(JavaPluginExtension.class).getSourceSets()
                .getByName(SourceSet.MAIN_SOURCE_SET_NAME);
        main.getJava().srcDir(project.files(out).builtBy(generate));
        // ADR-0018 D12 (r12, review r1 F4): each .jsc 2 contract's message map (Name.jscmap.json, beside its generated
        // Java) is a resource beside its classes, so the runtime names the .jsc sites of a refusal.
        project.getTasks().named(main.getProcessResourcesTaskName(), org.gradle.language.jvm.tasks.ProcessResources.class,
                t -> t.from(project.files(out).builtBy(generate), spec -> spec.include("**/*.jscmap.json")));
        // ADR-0018 J12: only this task writes joust.lock (to be reviewed and committed); no property switches the check off.
        Provider<Directory> lockScratch = project.getLayout().getBuildDirectory().dir("tmp/acceptJoustLock");
        project.getTasks().register("acceptJoustLock", JavaExec.class, t -> {
            t.setGroup("build");
            t.setDescription("Writes joust.lock: the SHA-256 of every library from outside the sources the build uses");
            t.setClasspath(tool);
            t.getMainClass().set("org.julclang.state.dsl.JscMain");
            t.dependsOn(extract);
            t.getArgumentProviders().add(() -> List.of(src.getAbsolutePath(), lockScratch.get().getAsFile().getAbsolutePath(), "--lock",
                    lockFile.getAbsolutePath(), "--accept-lock"));
            t.getArgumentProviders().add(javaLibraries);
        });
        // ADR-0018 D12 (review F12, S10): after compileJava, every .jsc 2 file's ABI manifest is checked against the
        // processor's description of its contract (META-INF/joust/<package>.<Contract>.json), as the npm toolchain
        // checks it at every build; part of check, so of build.
        Provider<Directory> described = project.getLayout().getBuildDirectory().dir("classes/java/main/META-INF/joust");
        TaskProvider<JavaExec> checkAbi = project.getTasks().register("checkJscAbi", JavaExec.class, t -> {
            t.setGroup("verification");
            t.setDescription("Checks the ABI manifests of " + MAIN_JSC + "/**/*.jsc against the processor's descriptions");
            t.setClasspath(tool);
            t.getMainClass().set("org.julclang.state.dsl.JscMain");
            t.dependsOn("compileJava");
            t.getInputs().dir(src).withPropertyName("jsc");
            t.getInputs().dir(described).withPropertyName("descriptions");
            t.getArgumentProviders().add(() -> List.of("--check-abi", src.getAbsolutePath(), described.get().getAsFile().getAbsolutePath()));
            t.getArgumentProviders().add(javaLibraries);
        });
        project.getTasks().named("check", c -> c.dependsOn(checkAbi));
        // ADR-0018 D9 (M4b; review r2): generateJsc writes the certified sources of the java: libraries the contracts use
        // (each library's closure, nothing else of its jar) beside the generated Java, which compiles them. No class of them
        // also reaches the compile or runtime class path from a jar or a directory, checked before compileJava (so test,
        // jar and run never build a shadowed class); and each one's class file is recorded per contract for its client.
        TaskProvider<JavaExec> checkLibraries = project.getTasks().register("checkJoustLibraries", JavaExec.class, t -> {
            t.setGroup("verification");
            t.setDescription("Fails when a class of a java: library also reaches the class path from a jar or directory");
            t.setClasspath(tool);
            t.getMainClass().set("org.julclang.state.dsl.JscMain");
            t.dependsOn(generate);
            var classPath = project.getConfigurations().getByName(main.getCompileClasspathConfigurationName())
                    .plus(project.getConfigurations().getByName(main.getRuntimeClasspathConfigurationName()));
            t.getInputs().files(classPath).withPropertyName("classPath");
            t.getArgumentProviders().add(() -> List.of("--check-library-classes", out.get().getAsFile().getAbsolutePath(),
                    String.join(File.pathSeparator, classPath.getFiles().stream().map(File::getAbsolutePath).toList())));
        });
        project.getTasks().named("check", c -> c.dependsOn(checkLibraries));
        project.getTasks().named(JavaPlugin.COMPILE_JAVA_TASK_NAME, t -> t.dependsOn(checkLibraries));
        TaskProvider<JavaExec> recordLibraries = project.getTasks().register("recordJoustLibraries", JavaExec.class, t -> {
            t.setGroup("build");
            t.setDescription("Records the SHA-256 of each class compiled from a java: library's sources (META-INF/joust/java-libraries/<contract>.json)");
            t.setClasspath(tool);
            t.getMainClass().set("org.julclang.state.dsl.JscMain");
            var classes = main.getJava().getDestinationDirectory();
            t.getArgumentProviders().add(() -> List.of("--library-manifest", out.get().getAsFile().getAbsolutePath(),
                    classes.get().getAsFile().getAbsolutePath()));
        });
        // Design F3 (r2): the certifier is julc-state-toolchain, which is not published yet, and the certifier's pool needs
        // JOUST's on-chain API sources, which no published artifact carries (an onchain classifier is a follow-up). Until
        // then a joustLibrary dependency fails fast, here, rather than as an unresolvable dependency or as every library
        // refused for "sources that do not compile". -Pjoust.javaLibraries=experimental keeps the wiring for a build that
        // supplies the toolchain itself (this repository's examples/dsl does so by hand).
        project.afterEvaluate(p -> {
            if (!libraries.getDependencies().isEmpty() && !"experimental".equals(p.findProperty("joust.javaLibraries"))) {
                throw new org.gradle.api.GradleException("joustLibrary (java: imports in .jsc, ADR-0018 D9) is not available through the"
                        + " JOUST Gradle plugin yet: its certifier, julc-state-toolchain, and JOUST's on-chain API sources are not"
                        + " published. Remove the joustLibrary dependencies (a Java contract can still use a JuLC library from the"
                        + " processor path), or set -Pjoust.javaLibraries=experimental if your build supplies the toolchain itself.");
            }
        });
        project.getTasks().named(JavaPlugin.COMPILE_JAVA_TASK_NAME, t -> t.finalizedBy(recordLibraries));
        project.getTasks().named(main.getClassesTaskName(), t -> t.dependsOn(recordLibraries));

        // ADR-0018 D12: javac's and the processors' diagnostics on the generated Java, reported again at their .jsc
        // positions (the source map beside the Java), as the npm toolchain reports them. compileJava's output is kept
        // in build/jsc/javac.log; when it holds anything, remapJscDiagnostics reads it (and removes it).
        Provider<RegularFile> log = project.getLayout().getBuildDirectory().file("jsc/javac.log");
        TaskProvider<JavaExec> remap = project.getTasks().register("remapJscDiagnostics", JavaExec.class, t -> {
            t.setGroup("build");
            t.setDescription("Reports compileJava's diagnostics on Java generated from .jsc at their .jsc positions");
            t.setClasspath(tool);
            t.getMainClass().set("org.julclang.state.dsl.JscMain");
            File logFile = log.get().getAsFile();
            t.onlyIf(x -> logFile.length() > 0);
            t.getArgumentProviders().add(() -> List.of("--remap", logFile.getAbsolutePath(), out.get().getAsFile().getAbsolutePath(),
                    src.getAbsolutePath()));
            t.doLast(new DeleteFile(logFile));
        });
        project.getTasks().named(JavaPlugin.COMPILE_JAVA_TASK_NAME, JavaCompile.class, t -> {
            t.doFirst(new CaptureOutput(log.get().getAsFile()));
            t.finalizedBy(remap);
        });
    }

    /** {@code --java-libraries <dir>}, when the project has joustLibrary dependencies (ADR-0018 D9, M4b). */
    static final class CommandLineJavaLibraries implements org.gradle.process.CommandLineArgumentProvider {
        /** Whether the project declares joustLibrary dependencies: a provider, so no Configuration reaches the task. */
        private final Provider<Boolean> present;
        private final Provider<Directory> dir;

        CommandLineJavaLibraries(Provider<Boolean> present, Provider<Directory> dir) {
            this.present = present;
            this.dir = dir;
        }

        @Override
        public Iterable<String> asArguments() {
            return !present.get() ? List.of() : List.of("--java-libraries", dir.get().getAsFile().getAbsolutePath());
        }
    }

    /** Keeps a task's standard output and error in a file (javac's diagnostics, as Gradle prints them). */
    static final class CaptureOutput implements Action<Task> {
        private final File file;

        CaptureOutput(File file) {
            this.file = file;
        }

        @Override
        public void execute(Task task) {
            try {
                Files.createDirectories(file.toPath().getParent());
                Files.writeString(file.toPath(), "");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            StandardOutputListener append = text -> {
                try {
                    Files.writeString(file.toPath(), text, StandardOpenOption.APPEND);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            };
            task.getLogging().addStandardOutputListener(append);
            task.getLogging().addStandardErrorListener(append);
        }
    }

    /** Empties a directory before a task, when {@code on}. */
    static final class EmptyDirectory implements Action<Task> {
        private final Provider<Boolean> on;
        private final Provider<File> dir;
        private final File projectDir;

        EmptyDirectory(Provider<Boolean> on, Provider<File> dir, File projectDir) {
            this.on = on;
            this.dir = dir;
            this.projectDir = projectDir;
        }

        @Override
        public void execute(Task task) {
            if (!on.get()) return;
            try {
                empty(dir.get().toPath(), projectDir.toPath());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        /**
         * Empties {@code dir} (creating it) without following a symbolic link (#234 review C1): {@code dir} must be inside
         * {@code projectDir}, and neither it nor a directory between them may be a link (else this throws); inside it, a
         * link is removed, never followed. A file that cannot be removed is an error.
         */
        static void empty(java.nio.file.Path dir, java.nio.file.Path projectDir) throws IOException {
            java.nio.file.Path d = dir.toAbsolutePath().normalize(), root = projectDir.toAbsolutePath().normalize();
            if (!d.startsWith(root) || d.equals(root)) {
                throw new org.gradle.api.GradleException("refusing to empty " + d + ": it is not inside the project directory " + root);
            }
            for (java.nio.file.Path p = d; !p.equals(root); p = p.getParent()) {
                if (Files.isSymbolicLink(p)) throw new org.gradle.api.GradleException("refusing to empty " + d + ": " + p + " is a symbolic link");
            }
            if (Files.exists(d, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(d, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    throw new org.gradle.api.GradleException("refusing to empty " + d + ": it is not a directory");
                }
                // Without FOLLOW_LINKS a link is visited as a file: the link is deleted, its target is not entered.
                Files.walkFileTree(d, new java.nio.file.SimpleFileVisitor<>() {
                    @Override
                    public java.nio.file.FileVisitResult visitFile(java.nio.file.Path f, java.nio.file.attribute.BasicFileAttributes a)
                            throws IOException {
                        Files.delete(f);
                        return java.nio.file.FileVisitResult.CONTINUE;
                    }

                    @Override
                    public java.nio.file.FileVisitResult visitFileFailed(java.nio.file.Path f, IOException e) throws IOException {
                        throw e;
                    }

                    @Override
                    public java.nio.file.FileVisitResult postVisitDirectory(java.nio.file.Path sub, IOException e) throws IOException {
                        if (e != null) throw e;
                        if (!sub.equals(d)) Files.delete(sub);
                        return java.nio.file.FileVisitResult.CONTINUE;
                    }
                });
            }
            Files.createDirectories(d);
        }
    }

    /** Removes a file after a task. */
    static final class DeleteFile implements Action<Task> {
        private final File file;

        DeleteFile(File file) {
            this.file = file;
        }

        @Override
        public void execute(Task task) {
            file.delete();
        }
    }

    /** The versions written by the build that produced this plugin. */
    record Versions(String joust, String julc, String ccl) {
        static Versions load() {
            Properties p = new Properties();
            try (InputStream in = JoustPlugin.class.getResourceAsStream("/META-INF/joust/gradle-plugin.properties")) {
                if (in == null) throw new IllegalStateException("META-INF/joust/gradle-plugin.properties is missing");
                p.load(in);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return new Versions(p.getProperty("joust"), p.getProperty("julc"), p.getProperty("ccl"));
        }
    }
}
