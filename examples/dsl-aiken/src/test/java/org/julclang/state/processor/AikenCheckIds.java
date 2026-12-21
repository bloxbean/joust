package org.julclang.state.processor;

import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.TypeElement;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * examples:dsl-aiken's view of the processor (a test helper in its package: ContractReader is package-private): each
 * contract's Aiken validator as {@link AikenValidatorGenerator} generates it from the generated Java and the binding, with
 * the identifiers of the checks each arm emitted, in order ({@code ctxValid:in:fixed}, {@code continues:in}, ...). The
 * mutation test names its mutants by these identifiers; it first checks that the source is the kept project's.
 */
public final class AikenCheckIds {
    private AikenCheckIds() {}

    /**
     * A contract's generated validator: its source, per arm the emitted check identifiers in order, the traced source
     * (each traced check through {@code debug.check(ok, @"<JuLC's name>")}) and, per arm, each recorded check's
     * identifier by its traced name.
     */
    public record Generated(String name, String source, Map<String, List<String>> emitted, String traced,
                            Map<String, Map<String, String>> idByTrace, Map<String, Map<String, Set<String>>> idsByTrace) {

        /**
         * The identifier ({@code arm id}, e.g. {@code spend:Close allocated:in+received}) of the check JuLC traces as
         * {@code trace}; null when no arm records it.
         */
        public String id(String trace) {
            String found = null;
            for (var arm : idByTrace.entrySet()) {
                String id = arm.getValue().get(trace);
                if (id == null) continue;
                if (found != null) throw new IllegalStateException(name + ": two arms trace \"" + trace + "\"");
                found = arm.getKey() + " " + id;
            }
            return found;
        }
    }

    interface Reader {
        void read(ContractIR ir, TypeElement type, javax.annotation.processing.ProcessingEnvironment env);
    }

    /** Reads every {@code @StateContract} of {@code sources} (javac {@code -proc:only}), as the processor does. */
    static void read(List<Path> sources, Reader reader) {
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
                var contracts = new ContractReader(processingEnv);
                for (TypeElement a : annotations) {
                    for (var e : round.getElementsAnnotatedWith(a)) {
                        if (e instanceof TypeElement t) contracts.read(t).ifPresent(ir -> reader.read(ir, t, processingEnv));
                    }
                }
                return false;
            }
        };
        var javac = ToolProvider.getSystemJavaCompiler();
        var diags = new DiagnosticCollector<JavaFileObject>();
        try (var files = javac.getStandardFileManager(diags, null, null)) {
            Path out = Files.createTempDirectory("joust-check-ids-");
            var task = javac.getTask(null, files, diags, List.of("-proc:only", "-d", out.toString(), "-s", out.toString(),
                    "-classpath", System.getProperty("java.class.path")), null, files.getJavaFileObjectsFromPaths(sources));
            task.setProcessors(List.of(capture));
            if (!task.call()) throw new IllegalStateException("javac -proc:only failed: " + diags.getDiagnostics());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A contract's transition program (ADR-0015 M4: the portable transitions), as generated from {@code source}. */
    public record Transitions(String className, String source, List<String> methods, Map<String, List<String>> args) {}

    /**
     * The transition programs of {@code contracts} (simple names) from their lowered Java ({@code <dir>/<pkg path>/<name>.java}):
     * the I6 comparison generates them from examples/dsl's lowering and from examples:dsl-aiken's (#234 review C8).
     */
    public static Map<String, Transitions> transitions(Path dir, String pkgPath, List<String> contracts) {
        var sources = contracts.stream().map(c -> dir.resolve(pkgPath).resolve(c + ".java")).toList();
        var out = new java.util.TreeMap<String, Transitions>();
        read(sources, (ir, type, env) -> {
            var t = org.julclang.state.processor.gen.TransitionsGenerator.generate(ir, type, env);
            out.put(ir.name(), new Transitions(t.className(), t.source(), t.methods(), t.args()));
        });
        return out;
    }

    /** The validators of every contract in {@code generatedJava} (the jsc lowering's output), by contract name. */
    public static Map<String, Generated> generate(Path generatedJava, Path emitted) {
        var sources = new ArrayList<Path>();
        try (var s = Files.walk(generatedJava)) {
            s.filter(p -> p.toString().endsWith(".java")).forEach(sources::add);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        var irs = new LinkedHashMap<String, ContractIR>();
        read(sources, (ir, type, env) -> irs.put(ir.name(), ir));
        var out = new LinkedHashMap<String, Generated>();
        irs.forEach((name, ir) -> {
            String fqcn = ir.packageName().isEmpty() ? name : ir.packageName() + "." + name;
            AikenBindingReader.Binding b;
            try {
                b = AikenBindingReader.parse(Files.readAllBytes(emitted.resolve(AikenBindingReader.path(fqcn))));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            var o = AikenValidatorGenerator.generate(ir, b, false);
            var traced = AikenValidatorGenerator.generate(ir, b, true);
            var byTrace = new LinkedHashMap<String, Map<String, String>>();
            // Every identifier a trace name stands for (a JuLC local may cover several checks): the mutation test pairs
            // each traced conjunct with its identifier by position, and checks the pairing against this.
            var allByTrace = new LinkedHashMap<String, Map<String, Set<String>>>();
            ValidatorGenerator.recorded(ir).forEach((arm, checks) -> {
                var m = new LinkedHashMap<String, String>();
                var all = new LinkedHashMap<String, Set<String>>();
                for (var ch : checks) {
                    if (ch.trace() == null) continue;
                    m.put(ch.trace(), ch.id());
                    all.computeIfAbsent(ch.trace(), t -> new java.util.LinkedHashSet<>()).add(ch.id());
                }
                byTrace.put(arm, m);
                allByTrace.put(arm, all);
            });
            out.put(name, new Generated(o.name(), o.source(), o.emitted(), traced.source(), byTrace, allByTrace));
        });
        return out;
    }
}
