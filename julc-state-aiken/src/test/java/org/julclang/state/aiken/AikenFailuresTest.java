package org.julclang.state.aiken;

import org.julclang.state.aiken.AikenCompiler.TraceLevel;
import org.julclang.state.aiken.fixture.Counter2Validator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Fail closed (I7): a missing or wrong compiler (JSC1401), a tampered stdlib (JSC1403), a compile error or warning (JSC1404). */
class AikenFailuresTest {

    static Path fakeAiken(Path dir, String versionLine) throws Exception {
        Path f = dir.resolve("aiken");
        Files.writeString(f, "#!/bin/sh\necho '" + versionLine + "'\n");
        Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rwxr-xr-x"));
        return f;
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void anotherCompilerVersionIsJsc1401WithTheInstallHint(@TempDir Path tmp) throws Exception {
        Path fake = fakeAiken(tmp, "aiken v1.1.24+0123456");
        assertThatThrownBy(() -> AikenCompiler.at(fake))
                .isInstanceOfSatisfying(AikenException.class, e -> assertThat(e.code()).isEqualTo("JSC1401"))
                .hasMessageContaining("aiken v1.1.24+0123456").hasMessageContaining("only Aiken v1.1.23")
                .hasMessageContaining("aikup install v1.1.23").hasMessageContaining("npm i -D @aiken-lang/aiken@1.1.23");
        // Found through JOUST_AIKEN and through PATH alike.
        assertThatThrownBy(() -> AikenCompiler.locate(null, Map.of("JOUST_AIKEN", fake.toString()))).hasMessageStartingWith("JSC1401");
        assertThatThrownBy(() -> AikenCompiler.locate(null, Map.of("PATH", tmp.toString()))).hasMessageContaining("v1.1.24");
        // Something that is no Aiken at all.
        Path other = fakeAiken(Files.createDirectory(tmp.resolve("o")), "cardano-cli 10.1.1.0");
        assertThatThrownBy(() -> AikenCompiler.at(other)).hasMessageStartingWith("JSC1401").hasMessageContaining("cardano-cli");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void thePinnedVersionIsAcceptedWhateverItsCommit(@TempDir Path tmp) throws Exception {
        Path fake = fakeAiken(tmp, "aiken v1.1.23+8949565");
        var c = AikenCompiler.locate(null, Map.of("PATH", "/nonexistent" + java.io.File.pathSeparator + tmp));
        assertThat(c.binary()).isEqualTo(fake);
        assertThat(c.version()).isEqualTo("v1.1.23+8949565");
        assertThat(c.sha256()).isEqualTo(AikenResources.sha256Hex(Files.readAllBytes(fake)));
        // The explicit path wins over the environment.
        assertThat(AikenCompiler.locate(fake, Map.of("JOUST_AIKEN", "/nonexistent/aiken")).binary()).isEqualTo(fake);
    }

    @Test
    void aMissingCompilerIsJsc1401(@TempDir Path tmp) {
        assertThatThrownBy(() -> AikenCompiler.locate(null, Map.of("PATH", tmp.toString())))
                .hasMessageStartingWith("JSC1401: no Aiken compiler found").hasMessageContaining("-Pjoust.aiken")
                .hasMessageContaining("JOUST_AIKEN");
        assertThatThrownBy(() -> AikenCompiler.locate(tmp.resolve("aiken"), Map.of())).hasMessageStartingWith("JSC1401")
                .hasMessageContaining("not an executable file");
        assertThatThrownBy(() -> AikenCompiler.locate(null, Map.of("JOUST_AIKEN", tmp.resolve("nope").toString())))
                .hasMessageStartingWith("JSC1401");
    }

    @Test
    void versionsAreParsed() {
        assertThat(AikenCompiler.parseVersion("aiken v1.1.23+8949565")).isEqualTo("v1.1.23+8949565");
        assertThat(AikenCompiler.parseVersion("aiken v1.1.23")).isEqualTo("v1.1.23");
        assertThat(AikenCompiler.parseVersion("aiken 1.1.23")).isNull();
        assertThat(AikenCompiler.release("v1.1.23+8949565")).isEqualTo("v1.1.23");
    }

    @Test
    void terminalOutputIsCleaned() {
        assertThat(AikenCompiler.clean("^D\b\b    \u001B[35m\u001B[1mCompiling\u001B[0m x\r\n  \u001B[33m⚠\u001B[0m unused\r\n"))
                .isEqualTo("    Compiling x\n  ⚠ unused\n");
    }

    @Test
    void aTamperedStdlibInTheProjectIsJsc1403BeforeTheCompilerRuns(@TempDir Path tmp) throws Exception {
        var compiler = TestAiken.compiler();
        var project = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build();
        Path dir = project.writeTo(tmp.resolve("p"));
        Files.writeString(dir.resolve("build/packages/aiken-lang-stdlib/lib/aiken/collection/list.ak"), "\n",
                java.nio.file.StandardOpenOption.APPEND);
        assertThatThrownBy(() -> AikenBuild.compile(compiler, dir, "counter2.counter2", Counter2Validator.class.getName(), TraceLevel.SILENT))
                .isInstanceOfSatisfying(AikenException.class, e -> assertThat(e.code()).isEqualTo("JSC1403"));
        assertThat(dir.resolve("plutus.json")).doesNotExist();
    }

    @Test
    void aCompileErrorIsJsc1404WithTheDiagnosticsAndTheKeptDirectory(@TempDir Path tmp) {
        var compiler = TestAiken.compiler();
        var files = new HashMap<>(TestAiken.counter2());
        files.put("lib/counter2/broken.ak", "pub fn broken() -> Int {\n  undefined_name + 1\n}\n".getBytes());
        var project = AikenProject.builder("joust/counter2").files(files).build();
        Path dir = tmp.resolve("p");
        assertThatThrownBy(() -> AikenBuild.build(compiler, project, dir, "counter2.counter2",
                Counter2Validator.class.getName(), TraceLevel.SILENT))
                .isInstanceOfSatisfying(AikenException.class, e -> {
                    assertThat(e.code()).isEqualTo("JSC1404");
                    assertThat(e.getMessage()).contains("JOUST bug", dir.toString(), "aiken build -D -t silent");
                    if (ptyPlatform()) assertThat(e.getMessage()).contains("undefined_name").contains("broken.ak");
                    System.out.println("[aiken] JSC1404 for a compile error:\n" + e.getMessage());
                });
        assertThat(dir.resolve("lib/counter2/broken.ak")).exists();
    }

    @Test
    void aWarningIsJsc1404UnderDeny(@TempDir Path tmp) {
        var compiler = TestAiken.compiler();
        var files = new HashMap<>(TestAiken.counter2());
        files.put("lib/counter2/warn.ak", "pub fn warn(x: Int) -> Int {\n  let unused = 1\n  x\n}\n".getBytes());
        var project = AikenProject.builder("joust/counter2").files(files).build();
        assertThatThrownBy(() -> AikenBuild.build(compiler, project, tmp.resolve("p"), "counter2.counter2",
                Counter2Validator.class.getName(), TraceLevel.SILENT))
                .isInstanceOfSatisfying(AikenException.class, e -> {
                    assertThat(e.code()).isEqualTo("JSC1404");
                    if (ptyPlatform()) assertThat(e.getMessage()).contains("unused");
                });
    }

    /**
     * I4 offline (F11): with an empty {@code HOME} (no package cache), the assembled project still builds, to the same
     * hash; without its {@code build/packages} the same build fails at the closed proxy instead of fetching.
     */
    @Test
    void theBuildNeedsNoNetworkAndCannotReachOne(@TempDir Path tmp) throws Exception {
        var compiler = TestAiken.compiler();
        var project = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build();
        Map<String, String> noCache = Map.of("HOME", Files.createDirectories(tmp.resolve("home")).toString(),
                "XDG_CACHE_HOME", Files.createDirectories(tmp.resolve("cache")).toString());
        Path ok = project.writeTo(tmp.resolve("ok"));
        assertThat(compiler.run(ok, java.util.List.of("build", "-D", "-t", "silent"), noCache).exitCode()).isZero();
        assertThat(Blueprint.parse(Files.readString(ok.resolve("plutus.json"))).validator("counter2.counter2").hash())
                .isEqualTo(AikenBuildTest.COUNTER2_SILENT);

        Path bare = project.writeTo(tmp.resolve("bare"));
        deleteTree(bare.resolve("build"));
        var r = compiler.run(bare, java.util.List.of("build", "-D", "-t", "silent"), noCache);
        assertThat(r.exitCode()).isNotZero();
        assertThat(bare.resolve("build/packages/aiken-lang-stdlib/lib")).doesNotExist();
        assertThat(bare.resolve("plutus.json")).doesNotExist();
    }

    /** The vendored copy in build/packages is what compiles (not a cached or fetched one): a marker added to it is seen. */
    @Test
    void theVendoredStdlibIsTheOneCompiled(@TempDir Path tmp) throws Exception {
        var compiler = TestAiken.compiler();
        var files = new HashMap<>(TestAiken.counter2());
        files.put("lib/counter2/marker.ak", "use aiken/math\n\npub fn marker() -> Int {\n  math.joust_vendored_marker()\n}\n".getBytes());
        Path dir = AikenProject.builder("joust/counter2").files(files).build().writeTo(tmp.resolve("p"));
        // Unchecked on purpose (compiler.build runs no stdlib check): only the vendored copy defines the marker.
        Files.writeString(dir.resolve("build/packages/aiken-lang-stdlib/lib/aiken/math.ak"),
                "\npub fn joust_vendored_marker() -> Int {\n  42\n}\n", java.nio.file.StandardOpenOption.APPEND);
        compiler.build(dir, TraceLevel.SILENT);
        assertThatThrownBy(() -> AikenProject.checkStdlib(dir)).hasMessageStartingWith("JSC1403");
    }

    @Test
    void anUnknownValidatorIsRefused(@TempDir Path tmp) {
        var compiler = TestAiken.compiler();
        var project = AikenProject.builder("joust/counter2").files(TestAiken.counter2()).build();
        assertThatThrownBy(() -> AikenBuild.build(compiler, project, tmp.resolve("p"), "counter2.vault",
                Counter2Validator.class.getName(), TraceLevel.SILENT)).hasMessageContaining("no validator counter2.vault");
    }

    static boolean ptyPlatform() {
        String os = System.getProperty("os.name", "").toLowerCase();
        return (os.contains("mac") || os.contains("linux")) && Files.isExecutable(Path.of("/usr/bin/script"));
    }

    static void deleteTree(Path p) throws Exception {
        try (var s = Files.walk(p)) {
            for (Path f : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(f);
        }
    }
}
