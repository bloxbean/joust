package org.julclang.state.toolchain;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenPins;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 D11 (r24): the npm build's two phases ({@link AikenEngine}, which the Node-only Aiken engine exposes), with the
 * caller running the compiler as the npm build does (the project written to a fresh directory, read back before and
 * after {@code aiken build -D -t compact}, the blueprint read once). The result is the JVM caller's
 * ({@link AikenToolchain#compileAndAttach}): the same scripts, descriptions, resources and pins. Every check the JVM build
 * runs on its own directory refuses the caller's report too: a changed or added source, a changed stdlib or support
 * library, a blueprint of another build, a compiler that is not the pin, an unknown or reused handle.
 */
class AikenEngineTest {

    static AikenCompiler compiler() {
        AikenCompiler c = AikenTestCompiler.find();
        assumeTrue(c != null, "Aiken " + AikenPins.COMPILER_VERSION + " is not available: " + AikenTestCompiler.missing());
        return c;
    }

    /** Phase one's files, ABI manifests left out (the npm build's abiGate checks them). */
    static Map<String, String> sources() throws Exception {
        var files = new HashMap<String, String>();
        AikenToolchainPhasesTest.counter2AndVault().forEach((p, t) -> {
            if (!p.endsWith(".abi.json")) files.put(p, t);
        });
        return files;
    }

    /** What the npm build reports of its compiler run (aiken.js compileProject), done here in Java. */
    record Reported(Path dir, Map<String, byte[]> before, Map<String, byte[]> after, byte[] blueprint, String versionOutput) {}

    static Reported compileAsNpm(AikenCompiler compiler, AikenEngine.PhaseOne one, Path parent, java.util.function.Consumer<Path> duringBuild)
            throws Exception {
        Path dir = Files.createTempDirectory(Files.createDirectories(parent), "project-");
        for (var e : one.projectFiles().entrySet()) {
            Path f = dir.resolve(e.getKey());
            Files.createDirectories(f.getParent());
            Files.write(f, e.getValue());
        }
        var before = read(dir);
        var r = compiler.run(dir, List.of("build", "-D", "-t", one.traceLevel()));
        assertEquals(0, r.exitCode(), r.stderr());
        duringBuild.accept(dir);
        byte[] blueprint = Files.readAllBytes(dir.resolve("plutus.json"));
        var version = compiler.run(dir, List.of("--version"));
        return new Reported(dir, before, read(dir), blueprint, version.stdout() + version.stderr());
    }

    /** aiken.js readProject: aiken.toml, aiken.lock, lib/**, validators/**, the vendored stdlib. */
    static Map<String, byte[]> read(Path dir) throws Exception {
        var out = new TreeMap<String, byte[]>();
        for (String f : List.of("aiken.toml", "aiken.lock")) {
            if (Files.isRegularFile(dir.resolve(f))) out.put(f, Files.readAllBytes(dir.resolve(f)));
        }
        for (String sub : List.of("lib", "validators", "build/packages/aiken-lang-stdlib")) {
            Path d = dir.resolve(sub);
            if (!Files.isDirectory(d)) continue;
            try (Stream<Path> s = Files.walk(d)) {
                for (Path p : s.filter(Files::isRegularFile).toList()) out.put(dir.relativize(p).toString().replace('\\', '/'), Files.readAllBytes(p));
            }
        }
        return out;
    }

    static AikenEngine.Run run(Reported r, AikenCompiler compiler) {
        return new AikenEngine.Run(r.dir().toString(), r.before(), r.after(), r.blueprint(), 0, r.versionOutput(), compiler.binary().toString(),
                compiler.sha256());
    }

    @Test
    void theNpmPath_givesTheJvmCallersResult(@TempDir Path work) throws Exception {
        AikenCompiler compiler = compiler();
        var engine = new AikenEngine();
        AikenEngine.PhaseOne one = engine.phaseOne(sources(), Map.of(), Map.of(), Map.of());
        assertTrue(one.result().ok(), one.result().diagnostics().toString());
        assertNotNull(one.handle());
        assertEquals("compact", one.traceLevel());
        assertEquals(1, engine.waiting());
        Reported r = compileAsNpm(compiler, one, work.resolve("npm"), d -> { });
        AikenToolchain.Attached npm = engine.attach(one.handle(), run(r, compiler));
        assertTrue(npm.result().ok(), npm.result().diagnostics().toString());
        assertEquals(0, engine.waiting(), "a handle attaches once");

        // The JVM caller's phase one checks the committed manifests itself: it is given them.
        AikenToolchain.Attached jvm = AikenToolchain.compileAndAttach(AikenToolchain.build(AikenToolchainPhasesTest.counter2AndVault(), Map.of()),
                compiler, work.resolve("jvm"));
        assertTrue(jvm.result().ok(), jvm.result().diagnostics().toString());
        assertEquals(2, npm.result().contracts().size());
        for (Toolchain.Contract c : npm.result().contracts()) {
            Toolchain.Contract j = jvm.result().contracts().stream().filter(x -> x.name().equals(c.name())).findFirst().orElseThrow();
            assertEquals(j.scriptCborHex(), c.scriptCborHex(), c.name());
            assertEquals(j.scriptHash(), c.scriptHash(), c.name());
            assertEquals(j.descriptionJson(), c.descriptionJson(), c.name());
            assertEquals(j.manifestJson(), c.manifestJson(), c.name());
            assertTrue(c.descriptionJson().contains("\"scriptHash\""), c.name());
        }
        assertEquals(jvm.sources(), npm.sources(), "the pins");
        assertEquals(jvm.resources().keySet(), npm.resources().keySet());
        jvm.resources().forEach((p, text) -> {
            if (p.startsWith("META-INF/plutus/")) assertEquals(text, npm.resources().get(p), p);
        });

        // The handle is spent: attaching again is refused, with nothing attached.
        assertRefused(engine.attach(one.handle(), run(r, compiler)), AikenException.BUILD, "no phase one is waiting");
        assertRefused(engine.attach("aiken-999", run(r, compiler)), AikenException.BUILD, "no phase one is waiting");
        // #254 C149: handles are opaque, and a report that cannot be decoded spends the handle (JSC1404), never leaves it reusable.
        AikenEngine.PhaseOne two = engine.phaseOne(sources(), Map.of(), Map.of(), Map.of());
        assertTrue(two.handle().matches("aiken-[0-9a-f]{32}"), two.handle());
        assertNotEquals(two.handle(), new AikenEngine().phaseOne(sources(), Map.of(), Map.of(), Map.of()).handle());
        assertRefused(engine.attach(two.handle(), () -> {
            throw new IllegalArgumentException("Illegal base64 character 21");
        }), AikenException.BUILD, "cannot be read");
        assertRefused(engine.attach(two.handle(), run(r, compiler)), AikenException.BUILD, "no phase one is waiting");
        assertRefused(engine.attach(null, run(r, compiler)), AikenException.BUILD, "no phase one is waiting");
    }

    /** Each tampered report is refused with its code, nothing attached, and the handle spent. */
    @Test
    void everyCheckOfTheJvmBuild_refusesTheCallersReportToo(@TempDir Path work) throws Exception {
        AikenCompiler compiler = compiler();
        var engine = new AikenEngine();
        AikenEngine.PhaseOne first = engine.phaseOne(sources(), Map.of(), Map.of(), Map.of());
        Reported r = compileAsNpm(compiler, first, work.resolve("a"), d -> { });
        engine.discard(first.handle());
        assertEquals(0, engine.waiting());

        var cases = new ArrayList<Object[]>();
        String module = r.after().keySet().stream().filter(p -> p.startsWith("lib/") && !p.startsWith("lib/joust/")).findFirst().orElseThrow();
        String stdlib = r.after().keySet().stream().filter(p -> p.startsWith("build/packages/aiken-lang-stdlib/lib/")).findFirst().orElseThrow();
        String support = r.after().keySet().stream().filter(p -> p.startsWith("lib/joust/")).findFirst().orElseThrow();
        cases.add(new Object[]{"a changed module after the build", AikenException.BUILD, "is not the one assembled",
                (UnaryOperator<AikenEngine.Run>) x -> withAfter(x, module, "// changed\n")});
        cases.add(new Object[]{"an added validator", AikenException.BUILD, "is not the one assembled",
                (UnaryOperator<AikenEngine.Run>) x -> withAfterAdded(x, "validators/extra.ak", "// extra\n")});
        cases.add(new Object[]{"a changed stdlib", AikenException.STDLIB, "the stdlib in",
                (UnaryOperator<AikenEngine.Run>) x -> withAfter(x, stdlib, "// changed\n")});
        cases.add(new Object[]{"a changed support library", AikenException.BUILD, "the support library in",
                (UnaryOperator<AikenEngine.Run>) x -> withAfter(x, support, "// changed\n")});
        cases.add(new Object[]{"no stdlib before the build", AikenException.STDLIB, "no vendored stdlib",
                (UnaryOperator<AikenEngine.Run>) x -> new AikenEngine.Run(x.where(), without(x.before(), "build/"), x.after(), x.blueprint(),
                        x.versionExit(), x.versionOutput(), x.binary(), x.compilerSha256())});
        cases.add(new Object[]{"another compiler version", AikenException.COMPILER, "JOUST runs only Aiken",
                (UnaryOperator<AikenEngine.Run>) x -> new AikenEngine.Run(x.where(), x.before(), x.after(), x.blueprint(), 0, "aiken v1.1.24",
                        x.binary(), x.compilerSha256())});
        cases.add(new Object[]{"--version failed", AikenException.COMPILER, "--version exited with 1",
                (UnaryOperator<AikenEngine.Run>) x -> new AikenEngine.Run(x.where(), x.before(), x.after(), x.blueprint(), 1, x.versionOutput(),
                        x.binary(), x.compilerSha256())});
        // #254 V705: the compiler's digest goes into the build record: it must be one.
        for (String sha : new String[]{null, "zz", "A".repeat(64), "0".repeat(63)}) {
            cases.add(new Object[]{"the compiler's SHA-256 " + sha, AikenException.BUILD, "is not 64 lower-case hex digits",
                    (UnaryOperator<AikenEngine.Run>) x -> new AikenEngine.Run(x.where(), x.before(), x.after(), x.blueprint(), x.versionExit(),
                            x.versionOutput(), x.binary(), sha)});
        }
        cases.add(new Object[]{"a malformed blueprint", AikenException.BUILD, "is malformed",
                (UnaryOperator<AikenEngine.Run>) x -> new AikenEngine.Run(x.where(), x.before(), x.after(), "{".getBytes(StandardCharsets.UTF_8),
                        x.versionExit(), x.versionOutput(), x.binary(), x.compilerSha256())});
        cases.add(new Object[]{"a blueprint written by another compiler", AikenException.COMPILER, "was written by Aiken",
                (UnaryOperator<AikenEngine.Run>) x -> new AikenEngine.Run(x.where(), x.before(), x.after(),
                        new String(x.blueprint(), StandardCharsets.UTF_8).replace("v1.1.23", "v1.1.22").getBytes(StandardCharsets.UTF_8),
                        x.versionExit(), x.versionOutput(), x.binary(), x.compilerSha256())});
        // #254 C161: the blueprint's project name (preamble.title, aiken.toml's name) is this project's.
        cases.add(new Object[]{"a blueprint of another project name", AikenException.BUILD, "names the project other/project",
                (UnaryOperator<AikenEngine.Run>) x -> new AikenEngine.Run(x.where(), x.before(), x.after(),
                        new String(x.blueprint(), StandardCharsets.UTF_8).replace("\"title\": \"joust/contracts\"", "\"title\": \"other/project\"")
                                .getBytes(StandardCharsets.UTF_8), x.versionExit(), x.versionOutput(), x.binary(), x.compilerSha256())});
        for (Object[] c : cases) {
            AikenEngine.PhaseOne one = engine.phaseOne(sources(), Map.of(), Map.of(), Map.of());
            @SuppressWarnings("unchecked")
            AikenEngine.Run tampered = ((UnaryOperator<AikenEngine.Run>) c[3]).apply(run(r, compiler));
            AikenToolchain.Attached a = engine.attach(one.handle(), tampered);
            assertRefused(a, (String) c[1], (String) c[2]);
            assertEquals(0, engine.waiting(), c[0] + ": the handle is spent");
        }

        // A blueprint of another build of the same contracts (a changed guard): its validators fail the wire check or the
        // project's tree hash, never attach.
        Map<String, String> edited = new HashMap<>(sources());
        String counter = AikenToolchainPhasesTest.PKG + "Counter2.jsc";
        edited.put(counter, edited.get(counter).replace("require(by > 0,", "require(by > 1000,"));
        AikenEngine.PhaseOne other = engine.phaseOne(edited, Map.of(), Map.of(), Map.of());
        Reported otherRun = compileAsNpm(compiler, other, work.resolve("b"), d -> { });
        engine.discard(other.handle());
        AikenEngine.PhaseOne one = engine.phaseOne(sources(), Map.of(), Map.of(), Map.of());
        AikenToolchain.Attached crossed = engine.attach(one.handle(), new AikenEngine.Run(r.dir().toString(), r.before(), otherRun.after(),
                otherRun.blueprint(), 0, r.versionOutput(), compiler.binary().toString(), compiler.sha256()));
        assertRefused(crossed, AikenException.BUILD, "is not the one assembled");
        one = engine.phaseOne(sources(), Map.of(), Map.of(), Map.of());
        // #254 C141: another build's blueprint beside this build's own files (identical validator names and wire types, another
        // transition body): the blueprint names the project it was compiled from (preamble.version, aiken.toml's version,
        // the tree hash of the assembled project), so it is refused, nothing attached.
        AikenToolchain.Attached swapped = engine.attach(one.handle(), new AikenEngine.Run(r.dir().toString(), r.before(), r.after(),
                otherRun.blueprint(), 0, r.versionOutput(), compiler.binary().toString(), compiler.sha256()));
        assertRefused(swapped, AikenException.BUILD, "it is another project's");
        assertEquals(0, engine.waiting());
        // #254 C150: the sources before the build are the project assembled too (a caller that compiled other sources and
        // restored them after its build).
        one = engine.phaseOne(sources(), Map.of(), Map.of(), Map.of());
        var before = new java.util.TreeMap<>(r.before());
        before.put(module, "// compiled instead\n".getBytes(StandardCharsets.UTF_8));
        AikenToolchain.Attached beforeChanged = engine.attach(one.handle(), new AikenEngine.Run(r.dir().toString(), before, r.after(),
                r.blueprint(), 0, r.versionOutput(), compiler.binary().toString(), compiler.sha256()));
        assertRefused(beforeChanged, AikenException.BUILD, "is not the one assembled before its build");
    }

    @Test
    void nothingToCompile_hasNoHandle() throws Exception {
        var engine = new AikenEngine();
        // A refused phase one (a java: import is JSC1402 under aiken; here: a .jsc that does not lower) has no handle.
        AikenEngine.PhaseOne refused = engine.phaseOne(Map.of("app/Bad.jsc", "jsc 1\npackage app\ncontract Bad {"), Map.of(), Map.of(), Map.of());
        assertFalse(refused.result().ok());
        assertNull(refused.handle());
        assertTrue(refused.projectFiles().isEmpty());
        assertEquals(0, engine.waiting());
        // ABI manifests are the npm build's to check (abiGate): phase one takes none.
        assertThrows(IllegalArgumentException.class, () -> engine.phaseOne(AikenToolchainPhasesTest.counter2AndVault(), Map.of(), Map.of(), Map.of()));
    }

    /**
     * The Aiken engine is a Web Image: the classification of the State IR (AikenValidatorGenerator.classify, D3a) reads the
     * IR records' components by reflection, which the image allows only for registered records. Every classified record is
     * registered in the image's metadata (else phase one fails closed, with an internal error, in Node).
     */
    @Test
    void theAikenImageRegistersEveryClassifiedRecord() throws Exception {
        String metadata = Files.readString(Path.of("src/wasmAiken/resources/META-INF/native-image/org.julclang/julc-state-toolchain-aiken/"
                + "reachability-metadata.json"));
        for (Class<?> c : org.julclang.state.processor.gen.AikenValidatorGenerator.COMPONENTS.keySet()) {
            assertTrue(metadata.contains("\"type\": \"" + c.getName() + "\", \"allDeclaredMethods\": true"), c.getName());
        }
    }

    /**
     * The other half of the rule above: no other code of the Aiken engine reflects. The .jsc front end and the Aiken
     * modules (julc-state-dsl, julc-state-aiken) and this module's main code name none of {@code java.lang.reflect}'s
     * types and call none of {@code Class}'s reflective members, so nothing they do needs metadata in the image (a
     * reflective walk over the .jsc IR once failed every contract with params in Node, JSC0005, while the JVM built it).
     * Its only reflective site is the State IR's classification, whose records the image registers (above).
     */
    @Test
    void theAikenEnginesFrontEnd_reflectsOverNothing() throws Exception {
        var banned = List.of("java/lang/reflect/", "getRecordComponents", "getDeclaredFields", "getDeclaredMethods", "getDeclaredConstructor",
                "getDeclaredField", "getDeclaredMethod", "getPermittedSubclasses", "getEnclosingMethod", "forName", "newInstance");
        var problems = new ArrayList<String>();
        int seen = 0;
        for (Class<?> anchor : List.of(org.julclang.state.dsl.v2.JscV2.class, org.julclang.state.aiken.AikenPins.class, AikenEngine.class)) {
            Path root = Path.of(anchor.getProtectionDomain().getCodeSource().getLocation().toURI());
            var classes = new TreeMap<String, byte[]>();
            if (Files.isDirectory(root)) {
                try (Stream<Path> s = Files.walk(root)) {
                    for (Path p : s.filter(f -> f.toString().endsWith(".class")).toList()) classes.put(root.relativize(p).toString(), Files.readAllBytes(p));
                }
            } else {
                try (var jar = new java.util.jar.JarFile(root.toFile())) {
                    for (var e : java.util.Collections.list(jar.entries())) {
                        if (e.getName().endsWith(".class")) classes.put(e.getName(), jar.getInputStream(e).readAllBytes());
                    }
                }
            }
            for (var e : classes.entrySet()) {
                seen++;
                String text = new String(e.getValue(), StandardCharsets.ISO_8859_1);
                for (String b : banned) {
                    if (java.util.regex.Pattern.compile("(?<![A-Za-z0-9_$])" + java.util.regex.Pattern.quote(b) + (b.endsWith("/") ? "" : "(?![A-Za-z0-9_$])"))
                            .matcher(text).find()) {
                        problems.add(e.getKey() + " names " + b);
                    }
                }
            }
        }
        assertTrue(seen > 100, "class files scanned: " + seen);
        assertEquals(List.of(), problems);
    }

    static void assertRefused(AikenToolchain.Attached a, String code, String fragment) {
        assertFalse(a.result().ok(), fragment);
        assertTrue(a.resources().isEmpty(), fragment);
        assertTrue(a.sources().isEmpty(), fragment);
        var d = a.result().diagnostics().stream().filter(x -> code.equals(x.code())).findFirst()
                .orElseThrow(() -> new AssertionError("no " + code + " (" + fragment + "): " + a.result().diagnostics()));
        assertTrue(d.message().contains(fragment), d.message());
        for (Toolchain.Contract c : a.result().contracts()) {
            assertEquals("", c.scriptCborHex(), c.name());
            assertFalse(c.descriptionJson() != null && c.descriptionJson().contains("\"scriptHash\""), c.name());
        }
    }

    static AikenEngine.Run withAfter(AikenEngine.Run x, String path, String append) {
        var after = new TreeMap<>(x.after());
        byte[] old = after.get(path);
        byte[] added = append.getBytes(StandardCharsets.UTF_8);
        byte[] b = new byte[old.length + added.length];
        System.arraycopy(old, 0, b, 0, old.length);
        System.arraycopy(added, 0, b, old.length, added.length);
        after.put(path, b);
        return new AikenEngine.Run(x.where(), x.before(), after, x.blueprint(), x.versionExit(), x.versionOutput(), x.binary(), x.compilerSha256());
    }

    static AikenEngine.Run withAfterAdded(AikenEngine.Run x, String path, String text) {
        var after = new TreeMap<>(x.after());
        after.put(path, text.getBytes(StandardCharsets.UTF_8));
        return new AikenEngine.Run(x.where(), x.before(), after, x.blueprint(), x.versionExit(), x.versionOutput(), x.binary(), x.compilerSha256());
    }

    static Map<String, byte[]> without(Map<String, byte[]> m, String prefix) {
        var out = new TreeMap<String, byte[]>();
        m.forEach((p, b) -> {
            if (!p.startsWith(prefix)) out.put(p, b);
        });
        return out;
    }
}
