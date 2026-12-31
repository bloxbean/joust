package org.julclang.state.gradle;

import org.gradle.api.GradleException;
import org.gradle.api.Project;
import org.gradle.api.Task;
import org.gradle.api.file.FileTree;
import org.gradle.api.tasks.compile.JavaCompile;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.TreeMap;

/** Bind verification to the inputs of the actual producing tasks, including cache hits. */
final class VerificationSources {
    private VerificationSources() {}

    static void register(Project project, String compileName) {
        var build = project.getLayout().getBuildDirectory();
        var generated = build.dir("generated/sources/jsc/java/main");
        var javaFile = build.file("joust/inputs/java.sha256");
        project.getTasks().named(compileName, JavaCompile.class, task -> {
            task.getOutputs().file(javaFile).withPropertyName("verificationJava");
            task.doFirst(t -> record(javaFile.get().getAsFile(), java((JavaCompile) t, generated.get().getAsFile()), false));
            task.doLast(t -> record(javaFile.get().getAsFile(), java((JavaCompile) t, generated.get().getAsFile()), true));
        });
    }

    static void jsc(Task task, FileTree sources, File lock, File output) {
        task.getOutputs().file(output).withPropertyName("verificationJsc");
        task.doFirst(t -> record(output, jscInputs(sources, lock), false));
        task.doLast(t -> record(output, jscInputs(sources, lock), true));
    }

    private static TreeMap<String,File> java(JavaCompile task, File generated) {
        var files = new TreeMap<String,File>();
        task.getSource().visit(f -> {
            if (!f.isDirectory() && f.getName().endsWith(".java") && !f.getFile().toPath().startsWith(generated.toPath()))
                add(files, f.getRelativePath().getPathString(), f.getFile());
        });
        return files;
    }

    private static TreeMap<String,File> jscInputs(FileTree sources, File lock) {
        var files = new TreeMap<String,File>();
        sources.visit(f -> {
            if (!f.isDirectory() && (f.getName().endsWith(".jsc") || f.getName().endsWith(".abi.json")))
                add(files, f.getRelativePath().getPathString(), f.getFile());
        });
        if (lock.isFile()) add(files, "joust.lock", lock);
        return files;
    }

    private static void add(TreeMap<String,File> files, String id, File file) {
        if (files.putIfAbsent(id, file) != null) throw new GradleException("Duplicate verification input " + id);
    }

    private static void record(File output, TreeMap<String,File> files, boolean check) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            var manifest = new StringBuilder();
            for (var entry : files.entrySet()) {
                byte[] hash = digest.digest(Files.readAllBytes(entry.getValue().toPath()));
                manifest.append(HexFormat.of().formatHex(hash)).append(' ')
                        .append(Base64.getEncoder().encodeToString(entry.getKey().getBytes(StandardCharsets.UTF_8))).append('\n');
            }
            Path path = output.toPath();
            if (check) {
                if (!Files.readString(path).contentEquals(manifest))
                    throw new GradleException("Contract sources changed during compilation. Rebuild before verifying.");
            } else {
                Files.createDirectories(path.getParent());
                Files.writeString(path, manifest);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
