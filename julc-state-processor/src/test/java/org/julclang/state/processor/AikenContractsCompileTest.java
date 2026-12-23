package org.julclang.state.processor;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenResources;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.BlueprintSnapshot;
import org.junit.jupiter.api.Test;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reviews C25, C29, C31 on #242, at the shared boundary every host uses: a contract's script is attached only from the
 * compilation of the very project it was assembled into ({@link AikenContracts#compile}, then {@link AikenContracts#attach});
 * the blueprint is read once, and what changes in the project directory while it is built is refused; the public JuLC
 * generation refuses a contract lowered for Aiken.
 */
class AikenContractsCompileTest {

    /** The fixture's contract prepared by the public {@link AikenContracts#verifyBinding} and {@link AikenContracts#generate}. */
    static AikenContracts.Prepared prepare(AikenContractsModulesTest.Fixture f) {
        var prepared = new ArrayList<AikenContracts.Prepared>();
        var capture = new AbstractProcessor() {
            @Override
            public Set<String> getSupportedAnnotationTypes() {
                return Set.of(ContractReader.STATE_CONTRACT);
            }

            @Override
            public SourceVersion getSupportedSourceVersion() {
                return SourceVersion.latestSupported();
            }

            @Override
            public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
                for (TypeElement a : annotations) {
                    for (var e : round.getElementsAnnotatedWith(a)) {
                        if (e instanceof TypeElement t) {
                            AikenContracts.generate(processingEnv, t, JoustGenerators.Options.of(processingEnv),
                                    AikenContracts.verifyBinding(processingEnv, t, f.bindingBytes(), "binding.json"), f.modules())
                                    .ifPresent(prepared::add);
                        }
                    }
                }
                return false;
            }
        };
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", f.java())), List.of("-proc:only"),
                List.of(capture));
        assertTrue(r.success(), r.errors().toString());
        assertEquals(1, prepared.size());
        return prepared.get(0);
    }

    /** Counter2 with {@code by > 0} made {@code by > 1000}, in its Java and its transitions module (its own binding). */
    static AikenContractsModulesTest.Fixture edited() throws Exception {
        return AikenContractsModulesTest.fixture(j -> j.replace("BigInteger.valueOf(0L)) > 0", "BigInteger.valueOf(1000L)) > 0"),
                t -> t.replace("by > 0,", "by > 1000,"));
    }

    static Path projectDir() {
        return AikenTestSupport.tempDir("joust-aiken-compile-").resolve("project");
    }

    @Test
    void attach_takesOnlyTheCompilationThatBuiltTheContract() throws Exception {
        AikenCompiler compiler = AikenCompiler.at(AikenTestSupport.aiken());
        AikenContracts.Prepared original = prepare(AikenContractsModulesTest.fixture());
        AikenContracts.Prepared changed = prepare(edited());
        assertFalse(java.util.Arrays.equals(original.libFiles().get(original.binding().transitionsPath()), changed.libFiles().get(changed.binding().transitionsPath())));

        AikenContracts.Compilation compiled = AikenContracts.compile(AikenContracts.project(List.of(original)), compiler, projectDir(),
                AikenCompiler.TraceLevel.COMPACT);
        var own = AikenContracts.attach(original, compiled);
        assertEquals(3, own.resources().size(), own.resources().keySet().toString());

        // Codex's case: the edited contract, prepared with its own correct binding and modules, handed the original's
        // compilation, is refused (JSC1404), never given the original script.
        var e = assertThrows(AikenException.class, () -> AikenContracts.attach(changed, compiled));
        assertEquals(AikenException.BUILD, e.code(), e.getMessage());
        assertTrue(e.getMessage().contains("not one of the contracts this compilation built"), e.getMessage());
        // So is the same contract prepared again (another Prepared, equal sources): attachment is by identity.
        AikenContracts.Prepared again = prepare(AikenContractsModulesTest.fixture());
        assertThrows(AikenException.class, () -> AikenContracts.attach(again, compiled));
        assertThrows(AikenException.class, () -> AikenContracts.attach(original, null));

        // Its own compilation attaches it, with another script.
        AikenContracts.Compilation compiledChanged = AikenContracts.compile(AikenContracts.project(List.of(changed)), compiler, projectDir(),
                AikenCompiler.TraceLevel.COMPACT);
        var theirs = AikenContracts.attach(changed, compiledChanged);
        assertNotEquals(own.handOff().scriptHash(), theirs.handOff().scriptHash());

        // Review C53: the final description comes only from the contract's own attachment. Each takes its own hash; the
        // changed-guard contract's attachment (the same names) never describes the original, nor the original's the
        // changed one, nor an equal contract prepared again.
        assertTrue(AikenContracts.description(original, own).contains("\"scriptHash\": \"" + own.handOff().scriptHash() + "\""));
        assertTrue(AikenContracts.description(changed, theirs).contains("\"scriptHash\": \"" + theirs.handOff().scriptHash() + "\""));
        for (var pair : List.of(new Object[]{original, theirs}, new Object[]{changed, own}, new Object[]{again, own})) {
            var refused = assertThrows(AikenException.class,
                    () -> AikenContracts.description((AikenContracts.Prepared) pair[0], (AikenContracts.Attached) pair[1]));
            assertEquals(AikenException.BUILD, refused.code(), refused.getMessage());
        }
    }

    /**
     * Review C52: {@link AikenContracts#project} observes the caller's list once. A list that answers one contract on its
     * first observation and another afterwards yields a project whose membership and sources are both the first answer's.
     */
    @Test
    void project_observesTheCallersListOnce() throws Exception {
        AikenContracts.Prepared original = prepare(AikenContractsModulesTest.fixture());
        AikenContracts.Prepared changed = prepare(edited());
        var observations = new java.util.concurrent.atomic.AtomicInteger();
        List<AikenContracts.Prepared> shifting = new java.util.AbstractList<>() {
            private List<AikenContracts.Prepared> observe() {
                return observations.getAndIncrement() == 0 ? List.of(original) : List.of(changed);
            }

            @Override
            public AikenContracts.Prepared get(int i) {
                return observe().get(i);
            }

            @Override
            public int size() {
                return 1;
            }

            @Override
            public java.util.Iterator<AikenContracts.Prepared> iterator() {
                return observe().iterator();
            }

            @Override
            public Object[] toArray() {
                return observe().toArray();
            }

            @Override
            public boolean isEmpty() {
                return false;
            }
        };
        AikenContracts.Project project = AikenContracts.project(shifting);
        assertEquals(1, project.contracts().size());
        assertSame(original, project.contracts().get(0), "the project's membership is its one snapshot's");
        String transitions = original.binding().transitionsPath();
        byte[] inProject = project.aikenProject().sources().entrySet().stream().filter(e -> e.getKey().endsWith(transitions))
                .map(java.util.Map.Entry::getValue).findFirst().orElseThrow(() -> new AssertionError(project.aikenProject().sources().keySet()));
        assertArrayEquals(original.libFiles().get(transitions), inProject, "the project's sources are the same snapshot's");
        assertFalse(java.util.Arrays.equals(changed.libFiles().get(transitions), inProject));
        assertEquals(AikenContracts.project(List.of(original)).treeHash(), project.treeHash());
    }

    /**
     * Review C65 on #242: no public method of the processor substitutes a script hash into a description. DescriptionWriter
     * has no withScriptHash, AikenContracts has no raw attachment, and no public method of any main class takes a
     * description (a String) together with a hash (a String); AikenContracts' only public route to a final description
     * is attach, then description(prepared, attached), and its other public static String method only removes the
     * pending hash (one parameter).
     */
    @Test
    void noPublicMethod_putsAHashIntoADescription() throws Exception {
        for (Method m : org.julclang.state.processor.gen.DescriptionWriter.class.getDeclaredMethods()) {
            assertFalse(m.getName().toLowerCase(java.util.Locale.ROOT).contains("scripthash"), "DescriptionWriter." + m);
        }
        for (Method m : AikenContracts.class.getDeclaredMethods()) {
            if (m.getName().equals("attachRaw") || m.getName().equals("withScriptHash")) {
                assertTrue(Modifier.isPrivate(m.getModifiers()), "AikenContracts." + m + " must be private");
            }
            if (Modifier.isPublic(m.getModifiers()) && Modifier.isStatic(m.getModifiers()) && m.getReturnType() == String.class) {
                assertTrue(m.getName().equals("description") && Arrays.equals(m.getParameterTypes(),
                                new Class<?>[]{AikenContracts.Prepared.class, AikenContracts.Attached.class})
                                || m.getName().equals("withoutScriptHash") && Arrays.equals(m.getParameterTypes(), new Class<?>[]{String.class}),
                        "a public route to a description: AikenContracts." + m);
            }
        }
        // Every main class of the processor: no public method taking two Strings whose name speaks of a hash.
        Path classes = Path.of(AikenContracts.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertTrue(Files.isDirectory(classes), classes.toString());
        int scanned = 0;
        try (var files = Files.walk(classes)) {
            for (Path f : files.filter(x -> x.toString().endsWith(".class")).toList()) {
                String name = classes.relativize(f).toString().replace(java.io.File.separatorChar, '.').replaceAll("\\.class$", "");
                Class<?> k = Class.forName(name, false, AikenContracts.class.getClassLoader());
                scanned++;
                for (Method m : k.getDeclaredMethods()) {
                    if (!Modifier.isPublic(m.getModifiers())) continue;
                    long strings = Arrays.stream(m.getParameterTypes()).filter(t -> t == String.class).count();
                    assertFalse(strings >= 2 && m.getName().toLowerCase(java.util.Locale.ROOT).contains("hash"),
                            "a public method that takes a description and a hash: " + m);
                }
            }
        }
        assertTrue(scanned > 50, "scanned " + scanned + " classes");
    }

    /** No public way to hand attachment a blueprint, and the compilation objects are made only by AikenContracts. */
    @Test
    void theSharedBoundary_takesNoRawBlueprint() {
        for (Method m : AikenContracts.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(m.getModifiers())) continue;
            for (Class<?> p : m.getParameterTypes()) {
                assertFalse(p == Blueprint.class || p == BlueprintSnapshot.class || p == org.julclang.state.aiken.BuildRecord.class,
                        "public " + m + " takes a " + p.getSimpleName());
            }
        }
        for (Class<?> k : new Class<?>[]{AikenContracts.Prepared.class, AikenContracts.Project.class, AikenContracts.Compilation.class,
                AikenContracts.Attached.class}) {
            assertFalse(k.isRecord(), k.getSimpleName());
            assertTrue(Modifier.isFinal(k.getModifiers()), k.getSimpleName());
            for (var c : k.getDeclaredConstructors()) {
                assertFalse(Modifier.isPublic(c.getModifiers()) || Modifier.isProtected(c.getModifiers()), k.getSimpleName() + ": " + c);
            }
        }
    }

    /**
     * Review C20/C31: what changes in the project directory between the compiler and the checks is refused (a module
     * changed, a validator added); the blueprint is the bytes the compiler integration read once, so a plutus.json
     * replaced afterwards changes nothing; and a compilation whose bytes lost their digest is refused at attach.
     */
    @Test
    void compile_readsTheBlueprintOnce_andRefusesWhatChangedDuringTheBuild() throws Exception {
        AikenCompiler compiler = AikenCompiler.at(AikenTestSupport.aiken());
        AikenContracts.Prepared original = prepare(AikenContractsModulesTest.fixture());
        AikenContracts.Project project = AikenContracts.project(List.of(original));
        AikenContracts.Prepared changed = prepare(edited());
        Path otherDir = projectDir();
        AikenContracts.compile(AikenContracts.project(List.of(changed)), compiler, otherDir, AikenCompiler.TraceLevel.COMPACT);
        byte[] otherBlueprint = Files.readAllBytes(otherDir.resolve("plutus.json"));

        String transitions = original.binding().transitionsPath();
        Consumer<Path> changeModule = d -> write(d.resolve(transitions), "\n// changed during the build\n", true);
        Consumer<Path> addValidator = d -> write(d.resolve("validators/extra.ak"), "test x() { True }\n", false);
        for (Consumer<Path> hook : List.of(changeModule, addValidator)) {
            var e = assertThrows(AikenException.class, () -> AikenContracts.compile(project, compiler, projectDir(),
                    AikenCompiler.TraceLevel.COMPACT, hook));
            assertEquals(AikenException.BUILD, e.code(), e.getMessage());
            assertTrue(e.getMessage().contains("changed or added"), e.getMessage());
        }

        byte[][] written = new byte[1][];
        Consumer<Path> swapBlueprint = d -> {
            try {
                written[0] = Files.readAllBytes(d.resolve("plutus.json"));
                Files.write(d.resolve("plutus.json"), otherBlueprint);
            } catch (java.io.IOException x) {
                throw new java.io.UncheckedIOException(x);
            }
        };
        AikenContracts.Compilation compiled = AikenContracts.compile(project, compiler, projectDir(), AikenCompiler.TraceLevel.COMPACT, swapBlueprint);
        assertEquals(AikenResources.sha256Hex(written[0]), compiled.blueprintSha256());
        assertNotEquals(AikenResources.sha256Hex(otherBlueprint), compiled.blueprintSha256());
        var attached = AikenContracts.attach(original, compiled);
        String expected = Blueprint.parse(new String(written[0], java.nio.charset.StandardCharsets.UTF_8))
                .validator(original.validator().blueprintName()).hash();
        assertEquals(expected, attached.handOff().scriptHash());

        // The snapshot's bytes changed behind its back (only reflection can) are refused at attach.
        var snapshotField = AikenContracts.Compilation.class.getDeclaredField("blueprint");
        snapshotField.setAccessible(true);
        BlueprintSnapshot snapshot = (BlueprintSnapshot) snapshotField.get(compiled);
        var bytesField = BlueprintSnapshot.class.getDeclaredField("bytes");
        bytesField.setAccessible(true);
        byte[] inside = (byte[]) bytesField.get(snapshot);
        inside[inside.length - 1] ^= 1;
        var e = assertThrows(AikenException.class, () -> AikenContracts.attach(original, compiled));
        assertTrue(e.getMessage().contains("not the ones read after the build"), e.getMessage());
    }

    /** The snapshot is immutable: its bytes are copied in and out. */
    @Test
    void aBlueprintSnapshot_isItsOwn() {
        byte[] json = "{\"preamble\":{\"title\":\"t\",\"version\":\"0\",\"plutusVersion\":\"v3\"},\"validators\":[]}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        BlueprintSnapshot s = BlueprintSnapshot.of(json);
        String sha = s.sha256();
        Arrays.fill(json, (byte) ' ');
        s.bytes()[0] = 'x';
        assertEquals(sha, AikenResources.sha256Hex(s.bytes()));
    }

    /** Review C29: the public JuLC generation refuses a contract lowered for Aiken (JSC1405), and generates nothing. */
    @Test
    void thePublicJulcGeneration_refusesAMarkedContract() throws Exception {
        var f = AikenContractsModulesTest.fixture();
        var results = new ArrayList<Object>();
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java", f.java())), List.of("-proc:only"),
                List.of(julcGeneration(results)));
        assertEquals(List.of(java.util.Optional.empty()), results);
        assertFalse(r.success());
        assertTrue(r.hasError("error[JSC1405]") && r.hasError("is annotated @OnchainBinding"), r.errors().toString());

        // The same Java without the marker generates JuLC's validator.
        results.clear();
        var plain = AikenTestSupport.compile(List.of(AikenTestSupport.source("t/aiken/Counter2.java",
                AikenTestSupport.marked(AikenTestSupport.resource("aiken/counter2/Counter2.java.txt"), null))), List.of("-proc:only"),
                List.of(julcGeneration(results)));
        assertTrue(plain.success(), plain.errors().toString());
        assertEquals(1, results.size());
        assertTrue(((java.util.Optional<?>) results.get(0)).isPresent());
    }

    /** A processor that calls the public {@link JoustGenerators#generate} on each contract, adding what it returns. */
    static AbstractProcessor julcGeneration(List<Object> results) {
        return new AbstractProcessor() {
            @Override
            public Set<String> getSupportedAnnotationTypes() {
                return Set.of(ContractReader.STATE_CONTRACT);
            }

            @Override
            public SourceVersion getSupportedSourceVersion() {
                return SourceVersion.latestSupported();
            }

            @Override
            public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
                for (TypeElement a : annotations) {
                    for (var e : round.getElementsAnnotatedWith(a)) {
                        if (e instanceof TypeElement t) results.add(JoustGenerators.generate(processingEnv, t, JoustGenerators.Options.of(processingEnv)));
                    }
                }
                return false;
            }
        };
    }

    /** Writes {@code text} to {@code file} (appended or new), writable first: the project's sources are read-only. */
    static void write(Path file, String text, boolean append) {
        try {
            if (Files.exists(file)) file.toFile().setWritable(true, true);
            else file.getParent().toFile().setWritable(true, true);
            if (append) Files.writeString(file, text, java.nio.file.StandardOpenOption.APPEND);
            else Files.writeString(file, text);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
