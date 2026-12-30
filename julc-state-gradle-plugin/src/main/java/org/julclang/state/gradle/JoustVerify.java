package org.julclang.state.gradle;

import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.DuplicatesStrategy;
import org.gradle.api.file.FileSystemOperations;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.plugins.JavaPluginExtension;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Nested;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.TaskAction;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.api.tasks.options.Option;
import org.gradle.jvm.toolchain.JavaLauncher;
import org.gradle.jvm.toolchain.JavaToolchainService;
import org.gradle.process.ExecOperations;
import org.gradle.work.DisableCachingByDefault;

import javax.inject.Inject;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** ADR-0025 D7. A fresh proof run after normal compilation and the project's ABI and lock checks. */
@DisableCachingByDefault(because = "Verification runs the installed solver and writes fresh, run-specific evidence")
public abstract class JoustVerify extends DefaultTask {
    static void register(Project project, JavaPluginExtension java, String version) {
        VerificationSources.register(project, java.getSourceSets().getByName("main").getCompileJavaTaskName());
        var proof = project.getConfigurations().register("joustProof", c -> {
            c.setCanBeConsumed(false);
            c.setCanBeResolved(true);
            c.setDescription("Isolated JOUST verification runner");
            c.getDependencies().add(project.getDependencies().create("org.julclang:julc-state-proof:" + version));
        });
        project.getTasks().register("joustVerify", JoustVerify.class, task -> {
            task.setGroup("verification");
            task.setDescription("Verify selected contract properties with Z3 and report counterexamples");
            var main = java.getSourceSets().getByName("main");
            var compile = project.getTasks().named(main.getCompileJavaTaskName(), JavaCompile.class);
            task.dependsOn(main.getClassesTaskName());
            task.mustRunAfter("build");
            var jsc = project.file(JoustPlugin.MAIN_JSC);
            if (jsc.isDirectory()) {
                task.dependsOn("checkJscAbi");
                task.getSourceRoots().from(jsc);
                task.getIrRoot().set(project.getLayout().getBuildDirectory().dir("generated/sources/jsc/java/main"));
                task.getLibraryLock().set(project.getLayout().getProjectDirectory().file("joust.lock"));
            }
            task.getJavaSources().from(compile.map(JavaCompile::getSource));
            task.getBuiltSources().set(project.getLayout().getBuildDirectory().dir("joust/inputs"));
            task.getRunnerClasspath().from(proof);
            task.getContractClasspath().from(compile.map(JavaCompile::getClasspath));
            task.getClassesDirectory().set(compile.flatMap(JavaCompile::getDestinationDirectory));
            task.getReportDirectory().set(project.getLayout().getBuildDirectory().dir("joust/verification"));
            var tools = project.getExtensions().getByType(JavaToolchainService.class);
            task.getLauncher().set(tools.launcherFor(java.getToolchain()));
        });
    }

    @Inject protected abstract ExecOperations getExecOperations();
    @Inject protected abstract FileSystemOperations getFileSystemOperations();
    @Internal public abstract ConfigurableFileCollection getJavaSources();
    @Nested public abstract Property<JavaLauncher> getLauncher();
    @Classpath public abstract ConfigurableFileCollection getRunnerClasspath();
    @Classpath public abstract ConfigurableFileCollection getContractClasspath();
    @Internal public abstract ConfigurableFileCollection getSourceRoots();
    @Internal public abstract DirectoryProperty getBuiltSources();
    @Internal public abstract DirectoryProperty getClassesDirectory();
    @Internal public abstract DirectoryProperty getIrRoot();
    @Internal public abstract RegularFileProperty getLibraryLock();
    @Internal public abstract DirectoryProperty getReportDirectory();

    @Input
    @Option(option = "property", description = "Qualified property ID to check (repeatable)")
    public abstract ListProperty<String> getPropertyIds();

    @Input @Optional
    @Option(option = "backend", description = "Source verification backend (z3)")
    public abstract Property<String> getBackend();

    @Input @Optional
    @Option(option = "assurance", description = "Also require exact artifact verification (high)")
    public abstract Property<String> getAssurance();

    @Input @Optional
    @Option(option = "expected", description = "Reviewed verification inventory for strict CI")
    public abstract Property<String> getExpected();

    List<String> arguments() {
        List<String> args = new ArrayList<>();
        for (File root : getSourceRoots()) {
            if (root.isDirectory()) args.addAll(List.of("--src", root.getAbsolutePath()));
        }
        // Preserve compileJava's includes and excludes. Never lower the generated JSC holders twice.
        File staged = new File(getTemporaryDir(), "java");
        var generated = getIrRoot().isPresent() ? getIrRoot().get().getAsFile().toPath() : null;
        getFileSystemOperations().sync(spec -> {
            spec.into(staged);
            spec.from(getJavaSources());
            spec.include("**/*.java");
            spec.setIncludeEmptyDirs(false);
            spec.setDuplicatesStrategy(DuplicatesStrategy.FAIL);
            spec.eachFile(file -> {
                var path = file.getFile().toPath();
                if (generated != null && path.startsWith(generated)) file.exclude();
                else if (java.nio.file.Files.isSymbolicLink(path))
                    throw new GradleException("Symbolic link in verification inputs " + path);
            });
        });
        if (staged.isDirectory() && staged.list().length > 0)
            args.addAll(List.of("--src", staged.getAbsolutePath()));
        if (args.isEmpty()) throw new GradleException("joustVerify: no contract source directories");
        args.addAll(List.of("--out", getReportDirectory().get().getAsFile().getAbsolutePath(),
                "--artifacts", getClassesDirectory().get().getAsFile().getAbsolutePath(),
                "--classpath", getContractClasspath().getAsPath()));
        if (getIrRoot().isPresent()) args.addAll(List.of("--ir-root", getIrRoot().get().getAsFile().getAbsolutePath()));
        if (getLibraryLock().isPresent() && getLibraryLock().get().getAsFile().isFile())
            args.addAll(List.of("--lock",getLibraryLock().get().getAsFile().getAbsolutePath()));
        for (String id : getPropertyIds().get()) args.addAll(List.of("--property", id));
        if (getBackend().isPresent()) args.addAll(List.of("--backend", getBackend().get()));
        if (getAssurance().isPresent()) args.addAll(List.of("--assurance", getAssurance().get()));
        if (getExpected().isPresent()) args.addAll(List.of("--expected", getExpected().get()));
        return args;
    }

    @TaskAction
    public void verify() {
        var args = arguments();
        args.addAll(List.of("--built-sources", getBuiltSources().get().getAsFile().getAbsolutePath()));
        getExecOperations().javaexec(spec -> {
            spec.setExecutable(getLauncher().get().getExecutablePath().getAsFile());
            spec.setClasspath(getRunnerClasspath());
            spec.getMainClass().set("org.julclang.state.dsl.v2.ProofMain");
            spec.args(args);
        });
    }
}
