package org.julclang.state.aiken;

import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.state.aiken.fixture.Counter2Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The compiler runner and the build's own checks with fake compilers (no Aiken needed): the exact version token and
 * exit status, the limits on every run, absolute compiler paths, symbolic links, the support library and stdlib the
 * build record names, and the blueprint's compiler version (r1: C3/R4, C4, C5, C6/R5, R6).
 */
@DisabledOnOs(OS.WINDOWS)
class AikenRunnerTest {

    static final String PIN = "aiken v1.1.23+8949565";

    /** A fake {@code aiken}: {@code --version} prints {@code versionLine} and exits {@code exit}; other commands run {@code body}. */
    static Path fake(Path dir, String versionLine, int exit, String body) throws Exception {
        Files.createDirectories(dir);
        Path f = dir.resolve("aiken");
        Files.writeString(f, "#!/bin/sh\nif [ \"$1\" = \"--version\" ]; then echo '" + versionLine + "'; exit " + exit + "; fi\n"
                + body + "\n");
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rwxr-xr-x"));
        return f;
    }

    @Test
    void onlyTheExactVersionTokenIsThePin() throws Exception {
        assertThat(AikenCompiler.parseVersion("aiken v1.1.23+8949565\n")).isEqualTo("v1.1.23+8949565");
        assertThat(AikenCompiler.parseVersion("aiken v1.1.23")).isEqualTo("v1.1.23");
        for (String other : new String[]{"aiken v1.1.23-alpha", "aiken v1.1.23-alpha+abc", "aiken v1.1.23-rc.1+8949565",
                "aiken v1.1.23.1", "aiken v1.1.23+abc.def", "aiken v1.1.23 (patched)", "aiken  v1.1.23", "my aiken v1.1.23",
                "aiken v1.1.23\naiken v1.1.24", "aiken v1.1.23+"}) {
            assertThat(AikenCompiler.parseVersion(other)).as(other).isNull();
        }
    }

    @Test
    void aPreReleaseOrANonzeroExitIsJsc1401(@TempDir Path tmp) throws Exception {
        Path rc = fake(tmp.resolve("rc"), "aiken v1.1.23-alpha+abc", 0, "");
        assertThatThrownBy(() -> AikenCompiler.at(rc)).hasMessageStartingWith("JSC1401").hasMessageContaining("v1.1.23-alpha+abc");
        Path patch = fake(tmp.resolve("patch"), "aiken v1.1.23.1", 0, "");
        assertThatThrownBy(() -> AikenCompiler.at(patch)).hasMessageStartingWith("JSC1401");
        Path failing = fake(tmp.resolve("failing"), PIN, 3, "");
        assertThatThrownBy(() -> AikenCompiler.at(failing)).hasMessageStartingWith("JSC1401").hasMessageContaining("exited with 3");
        assertThat(AikenCompiler.at(fake(tmp.resolve("ok"), PIN, 0, "")).version()).isEqualTo("v1.1.23+8949565");
    }

    /** C3/R4: the limit applies to {@code --version} and to every run, and the process and its children are killed. */
    @Test
    void aHangingCompilerIsStoppedAtTheLimit(@TempDir Path tmp) throws Exception {
        Path pidFile = tmp.resolve("child.pid");
        // --version that hangs (and keeps its stdout open) before printing the pin.
        Path slow = tmp.resolve("slow/aiken");
        Files.createDirectories(slow.getParent());
        Files.writeString(slow, "#!/bin/sh\nsleep 30\necho '" + PIN + "'\n");
        Files.setPosixFilePermissions(slow, PosixFilePermissions.fromString("rwxr-xr-x"));
        long t0 = System.nanoTime();
        assertThatThrownBy(() -> AikenCompiler.at(slow, Duration.ofSeconds(1))).hasMessageStartingWith("JSC1401")
                .hasMessageContaining("did not finish");
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(20));

        // A build that hangs, with a child process that would outlive it.
        Path hang = fake(tmp.resolve("hang"), PIN, 0, "sleep 30 &\necho $! > '" + pidFile + "'\nwait");
        var compiler = AikenCompiler.at(hang).withTimeout(Duration.ofSeconds(2));
        Path project = Files.createDirectories(tmp.resolve("project"));
        t0 = System.nanoTime();
        assertThatThrownBy(() -> compiler.run(project, List.of("build"))).isInstanceOfSatisfying(AikenException.class,
                e -> assertThat(e.code()).isEqualTo("JSC1404")).hasMessageContaining("did not finish in 2 s");
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(20));
        long child = Long.parseLong(Files.readString(pidFile).strip());
        // The child was killed forcibly, but its exit is observed asynchronously (it is not this JVM's child, and a killed
        // orphan is reaped by init): wait for it, bounded, well below its own 30 s (#238 r4: the assertion raced the exit).
        var handle = ProcessHandle.of(child);
        if (handle.isPresent() && handle.get().isAlive()) {
            try {
                handle.get().onExit().get(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                // still alive: asserted below
            }
        }
        boolean alive = ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false);
        if (alive) {
            // Killing the descendants is best effort (AikenCompiler.kill): a sandbox that hides the process table leaves the
            // child alone. Only where descendants can be listed is the kill asserted.
            org.junit.jupiter.api.Assumptions.assumeTrue(descendantsAreListed(), "this environment does not list a process's descendants");
            ProcessHandle.of(child).ifPresent(ProcessHandle::destroyForcibly);
        }
        assertThat(alive).as("the child is killed").isFalse();
    }

    /** Whether this environment lists a process's descendants (a sandbox may hide the process table). */
    private static boolean descendantsAreListed() throws Exception {
        Process p = new ProcessBuilder("sh", "-c", "sleep 5 & wait").start();
        try {
            for (int i = 0; i < 50; i++) {
                try {
                    if (p.descendants().findAny().isPresent()) return true;
                } catch (RuntimeException refused) {
                    return false;
                }
                Thread.sleep(20);
            }
            return false;
        } finally {
            try {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
            } catch (RuntimeException ignored) {
                // best effort
            }
            p.destroyForcibly();
        }
    }

    /** C4: the compiler runs in the project directory, so a relative path to it is made absolute wherever it comes from. */
    @Test
    void aRelativeCompilerPathIsMadeAbsolute(@TempDir Path tmp) throws Exception {
        Path f = fake(tmp.resolve("bin"), PIN, 0, "echo ran in $(pwd)");
        Path cwd = Path.of("").toAbsolutePath();
        Path relative = cwd.relativize(f);
        assertThat(relative.isAbsolute()).isFalse();
        Path project = Files.createDirectories(tmp.resolve("elsewhere"));
        for (var c : List.of(AikenCompiler.locate(relative, Map.of()),
                AikenCompiler.locate(null, Map.of("JOUST_AIKEN", relative.toString())),
                AikenCompiler.locate(null, Map.of("PATH", "/nonexistent" + File.pathSeparator + cwd.relativize(f.getParent()))))) {
            assertThat(c.binary()).isAbsolute();
            assertThat(Files.isSameFile(c.binary(), f)).isTrue();
            var r = c.run(project, List.of("help"));
            assertThat(r.exitCode()).isZero();
            assertThat(r.stdout()).contains("ran in");
        }
    }

    /** C5: a symbolic link is refused wherever a tree is read, so that what is hashed is what the compiler reads. */
    @Test
    void symbolicLinksAreRefused(@TempDir Path tmp) throws Exception {
        Path outside = Files.writeString(tmp.resolve("outside.ak"), "pub fn x() { 1 }\n");
        Path tree = Files.createDirectories(tmp.resolve("tree/lib"));
        Files.writeString(tree.resolve("a.ak"), "a");
        Files.createSymbolicLink(tree.resolve("b.ak"), outside);
        assertThatThrownBy(() -> AikenResources.readDir(tmp.resolve("tree"))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("symbolic link");
        Files.delete(tree.resolve("b.ak"));
        Path dirOutside = Files.createDirectories(tmp.resolve("dir-outside"));
        Files.writeString(dirOutside.resolve("c.ak"), "c");
        Files.createSymbolicLink(tree.resolve("sub"), dirOutside);
        assertThatThrownBy(() -> AikenResources.readDir(tmp.resolve("tree"))).hasMessageContaining("symbolic link");
        Files.delete(tree.resolve("sub"));
        assertThat(AikenResources.readDir(tmp.resolve("tree")).keySet()).containsExactly("lib/a.ak");
        Files.createSymbolicLink(tmp.resolve("tree-link"), tmp.resolve("tree"));
        assertThatThrownBy(() -> AikenResources.readDir(tmp.resolve("tree-link"))).hasMessageContaining("symbolic link");

        // A project whose stdlib holds a link (here: to an identical copy of a file) is JSC1403.
        Path dir = AikenProject.builder("joust/x").build().writeTo(tmp.resolve("p"));
        Path list = dir.resolve(AikenProject.STDLIB_DIR + "lib/aiken/collection/list.ak");
        Path copy = Files.copy(list, tmp.resolve("list.ak"));
        Files.delete(list);
        Files.createSymbolicLink(list, copy);
        assertThatThrownBy(() -> AikenProject.checkStdlib(dir)).isInstanceOfSatisfying(AikenException.class,
                e -> assertThat(e.code()).isEqualTo("JSC1403")).hasMessageContaining("symbolic link");
    }

    /** R6: the build refuses a support library other than the shipped one before the compiler runs. */
    @Test
    void aForeignSupportLibraryIsRefused(@TempDir Path tmp) throws Exception {
        Path ran = tmp.resolve("ran");
        var compiler = AikenCompiler.at(fake(tmp.resolve("bin"), PIN, 0, "touch '" + ran + "'"));
        Path dir = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build().writeTo(tmp.resolve("p"));
        Files.writeString(dir.resolve("lib/joust/math.ak"), "\n// changed\n", java.nio.file.StandardOpenOption.APPEND);
        assertThatThrownBy(() -> AikenBuild.compile(compiler, dir, "counter2.counter2", Counter2Validator.class.getName(), TraceLevel.SILENT))
                .isInstanceOfSatisfying(AikenException.class, e -> assertThat(e.code()).isEqualTo("JSC1404"))
                .hasMessageContaining("not the one julc-state-aiken");
        Path dir2 = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build().writeTo(tmp.resolve("p2"));
        Files.writeString(dir2.resolve("lib/joust/extra.ak"), "pub fn x() { 1 }\n");
        assertThatThrownBy(() -> AikenBuild.compile(compiler, dir2, "counter2.counter2", Counter2Validator.class.getName(), TraceLevel.SILENT))
                .hasMessageContaining("not the one julc-state-aiken");
        assertThat(ran).doesNotExist();
    }

    /** A fake build that writes {@code plutus} as plutus.json. */
    static AikenCompiler writing(Path bin, String plutus) throws Exception {
        Files.createDirectories(bin.getParent());
        Path json = Files.writeString(bin.getParent().resolve("plutus.out.json"), plutus);
        return AikenCompiler.at(fake(bin, PIN, 0, "cp '" + json + "' plutus.json"));
    }

    static String blueprint(String preamble, String code) {
        String hash = Blake2b.plutusV3ScriptHash(HexFormat.of().parseHex(code));
        return "{\"preamble\": " + preamble + ", \"validators\": [{\"title\": \"counter2.counter2.spend\", \"compiledCode\": \""
                + code + "\", \"hash\": \"" + hash + "\"}]}";
    }

    /** R5: a blueprint must name the compiler that wrote it, and be for Plutus V3; a malformed one is JSC1404. */
    @Test
    void theBlueprintMustNameThePinnedCompiler(@TempDir Path tmp) throws Exception {
        var project = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build();
        var none = writing(tmp.resolve("none/aiken"), blueprint("{\"plutusVersion\": \"v3\"}", "4100"));
        assertThatThrownBy(() -> AikenBuild.build(none, project, tmp.resolve("p1"), "counter2.counter2",
                Counter2Validator.class.getName(), TraceLevel.SILENT))
                .isInstanceOfSatisfying(AikenException.class, e -> assertThat(e.code()).isEqualTo("JSC1401"));
        var other = writing(tmp.resolve("other/aiken"),
                blueprint("{\"plutusVersion\": \"v3\", \"compiler\": {\"name\": \"Aiken\", \"version\": \"v1.1.22+abc\"}}", "4100"));
        assertThatThrownBy(() -> AikenBuild.build(other, project, tmp.resolve("p2"), "counter2.counter2",
                Counter2Validator.class.getName(), TraceLevel.SILENT)).hasMessageStartingWith("JSC1401").hasMessageContaining("v1.1.22");
        var v2 = writing(tmp.resolve("v2/aiken"),
                blueprint("{\"plutusVersion\": \"v2\", \"compiler\": {\"name\": \"Aiken\", \"version\": \"v1.1.23+8949565\"}}", "4100"));
        assertThatThrownBy(() -> AikenBuild.build(v2, project, tmp.resolve("p3"), "counter2.counter2",
                Counter2Validator.class.getName(), TraceLevel.SILENT)).hasMessageStartingWith("JSC1404").hasMessageContaining("Plutus v2");
        var malformed = writing(tmp.resolve("bad/aiken"), "{\"validators\": [1]}");
        assertThatThrownBy(() -> AikenBuild.build(malformed, project, tmp.resolve("p4"), "counter2.counter2",
                Counter2Validator.class.getName(), TraceLevel.SILENT)).hasMessageStartingWith("JSC1404").hasMessageContaining("malformed");
        var good = writing(tmp.resolve("good/aiken"),
                blueprint("{\"plutusVersion\": \"v3\", \"compiler\": {\"name\": \"Aiken\", \"version\": \"v1.1.23+8949565\"}}", "4100"));
        var result = AikenBuild.build(good, project, tmp.resolve("p5"), "counter2.counter2", Counter2Validator.class.getName(),
                TraceLevel.SILENT);
        assertThat(result.record().stdlibTreeHash()).isEqualTo(AikenPins.STDLIB_TREE_HASH);
        assertThat(result.record().supportTreeHash()).isEqualTo(AikenResources.supportTreeHash());
    }

    /** C12: the tests' aikup fallback applies only when no compiler is configured at all. */
    @Test
    void theTestFallbackIsOnlyForNothingConfigured(@TempDir Path tmp) throws Exception {
        assertThat(TestAiken.nothingConfigured(null, Map.of("PATH", tmp.toString()))).isTrue();
        assertThat(TestAiken.nothingConfigured(null, Map.of())).isTrue();
        assertThat(TestAiken.nothingConfigured("/nonexistent/aiken", Map.of())).isFalse();
        assertThat(TestAiken.nothingConfigured(null, Map.of("JOUST_AIKEN", "/nonexistent/aiken"))).isFalse();
        fake(tmp.resolve("bin"), "aiken v1.1.24+0", 0, "");
        assertThat(TestAiken.nothingConfigured(null, Map.of("PATH", tmp.resolve("bin").toString()))).isFalse();
    }

    /** r2 C14: when listing the descendants is refused, the direct process is still killed and waited for. */
    @Test
    void aRefusedDescendantListingStillKillsTheProcess(@TempDir Path tmp) throws Exception {
        Path marker = tmp.resolve("marker");
        Process p = new ProcessBuilder("/bin/sh", "-c", "sleep 2; touch '" + marker + "'").start();
        AikenCompiler.kill(p, q -> {
            throw new RuntimeException("Operation not permitted (sysctl failed)");
        });
        assertThat(p.isAlive()).isFalse();
        Thread.sleep(3000);
        assertThat(marker).as("the killed process never finished").doesNotExist();
    }

    /** r2 C15: a caller cannot change the shipped support library through the arrays it is handed. */
    @Test
    void theShippedResourcesCannotBeChangedThroughTheirArrays(@TempDir Path tmp) throws Exception {
        String hash = AikenResources.supportTreeHash();
        var project = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build();
        byte[] instance = project.sources().get("lib/joust/instance.ak");
        java.util.Arrays.fill(instance, (byte) ' ');
        project.files().get("lib/joust/instance.ak")[0] = 'x';
        AikenResources.supportLibrary().get("lib/joust/instance.ak")[0] = 'x';
        AikenResources.stdlib().values().iterator().next()[0] = 'x';
        assertThat(AikenResources.supportTreeHash()).isEqualTo(hash);
        assertThat(AikenResources.treeHash(AikenResources.supportLibrary())).isEqualTo(hash);
        var fresh = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build();
        var support = new java.util.TreeMap<String, byte[]>();
        fresh.files().forEach((p, b) -> {
            if (p.startsWith("lib/joust/")) support.put(p, b);
        });
        assertThat(AikenResources.treeHash(support)).isEqualTo(hash);
        // A fresh project still passes the build's support check (a fake compiler: nothing is compiled).
        Path ran = tmp.resolve("ran");
        var compiler = AikenCompiler.at(fake(tmp.resolve("bin"), PIN, 0, "touch '" + ran + "'; exit 1"));
        Path dir = fresh.writeTo(tmp.resolve("p"));
        assertThatThrownBy(() -> AikenBuild.compile(compiler, dir, "counter2.counter2", Counter2Validator.class.getName(), TraceLevel.SILENT))
                .hasMessageStartingWith("JSC1404").hasMessageNotContaining("support library");
        assertThat(ran).as("the support check passed and the compiler ran").exists();
    }

    /** r2 C16: the path is not normalised lexically, so ".." after a symbolic link resolves as the OS resolves it. */
    @Test
    void dotDotAfterASymbolicLinkIsResolvedByTheOs(@TempDir Path tmp) throws Exception {
        Path real = fake(tmp.resolve("paths/v1"), PIN, 0, "");
        Files.createDirectories(tmp.resolve("paths/v1/bin"));
        Files.createSymbolicLink(tmp.resolve("paths/current"), tmp.resolve("paths/v1/bin"));
        Path viaLink = tmp.resolve("paths/current/../aiken");   // the OS: paths/v1/bin/.. = paths/v1, so paths/v1/aiken
        assertThat(Files.isSameFile(viaLink, real)).isTrue();
        for (var c : List.of(AikenCompiler.at(viaLink), AikenCompiler.locate(viaLink, Map.of()),
                AikenCompiler.locate(null, Map.of("JOUST_AIKEN", viaLink.toString())))) {
            assertThat(Files.isSameFile(c.binary(), real)).isTrue();
            assertThat(c.version()).isEqualTo("v1.1.23+8949565");
        }
    }
}
