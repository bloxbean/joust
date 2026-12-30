package org.julclang.state.processor;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.ir.ContractIR;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Test support for the Aiken backend (ADR-0026): in-process javac with the JOUST processor and options, the State IR of
 * a source, the pinned compiler (or a skip, or a failure under {@code joust.aiken.required=true}), and the Counter2
 * fixture (a hand-written {@code @StateContract} as generateJsc writes it, its binding file and its Aiken modules).
 */
final class AikenTestSupport {
    private AikenTestSupport() {}

    record Result(boolean success, List<String> errors, List<String> warnings, Path out) {
        boolean hasError(String fragment) {
            return errors.stream().anyMatch(e -> e.contains(fragment));
        }
    }

    static JavaFileObject source(String path, String text) {
        return new SimpleJavaFileObject(URI.create("string:///" + path), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignore) {
                return text;
            }
        };
    }

    /** Compiles {@code sources} with the JOUST processor (or none: {@code processors} empty) and {@code options}. */
    static Result compile(List<JavaFileObject> sources, List<String> options, List<? extends javax.annotation.processing.Processor> processors) {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diags = new DiagnosticCollector<JavaFileObject>();
        Path out;
        try {
            out = Files.createTempDirectory(root(), "out-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var args = new ArrayList<>(List.of("-d", out.toString(), "-s", out.toString(), "-classpath", System.getProperty("java.class.path")));
        if (processors.isEmpty()) args.add("-proc:none");
        args.addAll(options);
        var task = compiler.getTask(null, null, diags, args, null, sources);
        if (!processors.isEmpty()) task.setProcessors(processors);
        // #262 C305: an Aiken script over the runtime's 15,000-byte limit is refused at attach (JSC1400). A traced build of a
        // test fixture (Registry, the dsl differential's programs) is evaluated only, never deployed, as JuLC's traced scripts
        // over the bound are (#253 C126, StateHarness.forEvaluationOnly): its compile lifts the limit, unless the test set one.
        boolean evaluationOnly = options.contains("-Ajoust.traces=true") && AikenContracts.DEPLOY_LIMIT_FOR_TESTS.get() == null;
        if (evaluationOnly) AikenContracts.DEPLOY_LIMIT_FOR_TESTS.set(Integer.MAX_VALUE);
        boolean ok;
        try {
            ok = task.call();
        } finally {
            if (evaluationOnly) AikenContracts.DEPLOY_LIMIT_FOR_TESTS.remove();
        }
        var errors = diags.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .map(d -> d.getMessage(null)).collect(Collectors.toList());
        var warnings = diags.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.WARNING
                || d.getKind() == Diagnostic.Kind.MANDATORY_WARNING).map(d -> d.getMessage(null)).collect(Collectors.toList());
        AikenRawContextGate.compiled(out, options);   // #253 r6: the build identity (its trace setting) for rule 8's pairing
        return new Result(ok, errors, warnings, out);
    }

    static Result compile(List<JavaFileObject> sources, List<String> options) {
        return compile(sources, options, List.of(new JoustProcessor()));
    }

    /** Reads the State IR of every {@code @StateContract} in {@code sources} (no generation). */
    static Map<String, ContractIR> irs(List<JavaFileObject> sources) {
        var found = new LinkedHashMap<String, ContractIR>();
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
            public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
                var reader = new ContractReader(processingEnv);
                for (TypeElement a : annotations) {
                    for (var e : roundEnv.getElementsAnnotatedWith(a)) {
                        if (e instanceof TypeElement t) reader.read(t).ifPresent(ir -> found.put(ir.name(), ir));
                    }
                }
                return false;
            }
        };
        Result r = compile(sources, List.of("-proc:only"), List.of(capture));
        Assertions.assertTrue(r.success(), r.errors().toString());
        return found;
    }

    static ContractIR ir(String path, String text) {
        var all = irs(List.of(source(path, text)));
        Assertions.assertEquals(1, all.size(), all.keySet().toString());
        return all.values().iterator().next();
    }

    // ------------------------------------------------------------------ the pinned compiler

    static final boolean REQUIRED = Boolean.getBoolean("joust.aiken.required");
    private static Path compilerPath;
    private static String missing;

    /** The pinned compiler's path, or a skip (a failure under {@code joust.aiken.required=true}). */
    static synchronized Path aiken() {
        // -Pjoust.quick (gradle/joust-quick.gradle): the backend is off, whatever compiler is installed.
        if (compilerPath == null && missing == null && Boolean.getBoolean("joust.aiken.off")) missing = "the Aiken backend is off (-Pjoust.quick)";
        if (compilerPath == null && missing == null) {
            String explicit = System.getProperty("joust.aiken");
            try {
                compilerPath = AikenCompiler.locate(explicit == null || explicit.isBlank() ? null : Path.of(explicit)).binary();
            } catch (AikenException e) {
                Path aikup = Path.of(System.getProperty("user.home"), ".aiken", "bin", "aiken");
                if (explicit == null && Files.isExecutable(aikup)) {
                    try {
                        compilerPath = AikenCompiler.at(aikup).binary();
                    } catch (AikenException e2) {
                        missing = e2.getMessage();
                    }
                } else {
                    missing = e.getMessage();
                }
            }
        }
        if (compilerPath != null) return compilerPath;
        if (REQUIRED) Assertions.fail("the pinned Aiken compiler is required (joust.aiken.required=true): " + missing);
        System.out.println("[aiken] SKIPPED: " + missing + " (set -Pjoust.aiken.required=true to fail instead)");
        Assumptions.abort("Aiken " + AikenPins.COMPILER_VERSION + " is not available: " + missing);
        throw new IllegalStateException("unreachable");
    }

    // ------------------------------------------------------------------ the Counter2 fixture

    static String resource(String name) {
        try (InputStream in = AikenTestSupport.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) throw new IllegalStateException("no test resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Counter2's emitted files written into {@code emitted}; returns its Java source, marked with the binding's hash. */
    static String counter2(Path emitted) {
        return fixture("counter2", emitted, binding -> binding);
    }

    /** As above, with the binding file text changed by {@code edit} before it is hashed. */
    static String counter2(Path emitted, java.util.function.UnaryOperator<String> edit) {
        return fixture("counter2", emitted, edit);
    }

    /** Counter2's Java, marked with {@code sha} (null: unmarked). */
    static String counter2Java(String sha) {
        return marked(resource("aiken/counter2/Counter2.java.txt"), sha);
    }

    /**
     * The fixture {@code aiken/<name>/} (contract {@code t.aiken.<Name>}, module {@code t/aiken/<name>}): its Aiken modules
     * and binding (changed by {@code edit} before it is hashed) written into {@code emitted}; returns its marked Java.
     */
    static String fixture(String name, Path emitted, java.util.function.UnaryOperator<String> edit) {
        return fixture(name, emitted, edit, s -> s, s -> s);
    }

    /** As above, with {@code types.ak} and {@code transitions.ak} changed before they are hashed (a consistent binding). */
    static String fixture(String name, Path emitted, java.util.function.UnaryOperator<String> edit,
                          java.util.function.UnaryOperator<String> editTypes, java.util.function.UnaryOperator<String> editTransitions) {
        String contract = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        String types = editTypes.apply(resource("aiken/" + name + "/types.ak"));
        String transitions = editTransitions.apply(resource("aiken/" + name + "/transitions.ak"));
        write(emitted.resolve("lib/t/aiken/" + name + "/types.ak"), types);
        write(emitted.resolve("lib/t/aiken/" + name + "/transitions.ak"), transitions);
        String binding = edit.apply(resource("aiken/" + name + "/binding.json.txt")
                .replace("@TYPES@", sha(types)).replace("@TRANSITIONS@", sha(transitions)));
        write(emitted.resolve(AikenBindingReader.path("t.aiken." + contract)), binding);
        return marked(resource("aiken/" + name + "/" + contract + ".java.txt"), sha(binding));
    }

    /**
     * {@code java} annotated as julc-state-dsl annotates a contract lowered for the Aiken backend (ADR-0026 D3a, r9): its
     * class carries {@code @org.julclang.state.api.OnchainBinding(backend = "aiken", sha256 = sha)}, fully qualified, right
     * after its Javadoc (null: unchanged).
     */
    static String marked(String java, String sha) {
        return sha == null ? java : annotated(java, "@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \"" + sha + "\")");
    }

    /** {@code java} with {@code annotation} on its contract class, where julc-state-dsl writes it: right after the class's Javadoc (else just before {@code @StateContract}). */
    static String annotated(String java, String annotation) {
        int at = java.indexOf("\n@StateContract"), doc = java.indexOf("\n */\n");
        if (at < 0) throw new IllegalStateException("no @StateContract class");
        int where = doc >= 0 && doc < at ? doc + "\n */".length() : at;
        return java.substring(0, where) + "\n" + annotation + java.substring(where);
    }

    /**
     * The SHA-256 of {@code text}'s UTF-8 bytes, by the JDK's MessageDigest: independent of AikenBindingReader, which the
     * tests exercise (#230 r5 D20).
     */
    static String sha(String text) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The validator module {@code module} of an Aiken project: {@code validators/<package path>/<module>/script.ak}
     * (r28, Binding.validatorModule: one module per contract's qualified path), exactly one.
     */
    static Path validatorFile(Path project, String module) {
        try (var files = Files.walk(project.resolve("validators"))) {
            var found = files.filter(f -> f.getFileName().toString().equals("script.ak") && f.getParent().getFileName().toString().equals(module))
                    .toList();
            if (found.size() != 1) throw new IllegalStateException("validators/**/" + module + "/script.ak in " + project + ": " + found);
            return found.get(0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void write(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Path tempDir(String prefix) {
        try {
            return Files.createTempDirectory(root(), prefix);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path root;

    /**
     * One temporary directory per test JVM for every compile output, emitted and work directory, deleted when the JVM
     * exits (review V7); {@code -Djoust.aiken.keep=true} keeps it to look at.
     */
    private static synchronized Path root() throws IOException {
        if (root == null) {
            root = Files.createTempDirectory("joust-aiken-tests-");
            Path r = root;
            if (!Boolean.getBoolean("joust.aiken.keep")) {
                Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                    try (var s = Files.walk(r)) {
                        for (Path p : s.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
                    } catch (IOException | UncheckedIOException e) {
                        // best effort
                    }
                }));
            }
        }
        return root;
    }
}
