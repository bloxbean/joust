package org.julclang.state.processor;

import org.julclang.state.processor.ir.ContractIR;

import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.ProcessingEnvironment;
import javax.annotation.processing.RoundEnvironment;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Generates {@code <Name>Validator} and {@code <Name>Client} for every {@code @StateContract} class (ADR-0001).
 * <p>
 * Runs in round 1. JuLC's annotation processor then compiles the generated {@code @MultiValidator} in round 2,
 * together with the contract class it calls (an on-chain library through @StateContract; JuLC ADR-071).
 * <p>
 * A contract generated for the Aiken backend (annotated {@code @OnchainBinding}, read by {@link OnchainBindings}) gets a holder
 * instead of the {@code @MultiValidator}, so JuLC compiles no validator for it; its Aiken validator is built in the last
 * round ({@link AikenBackend}, ADR-0026 D6).
 * <p>
 * JuLC, an external release, compiles every validator in the compilation against the libraries it uses. So this
 * processor refuses (JSC1405) any class JuLC would compile (a validator, an on-chain library, an unmarked contract; its
 * own mark does not exempt it), generated or hand-written, whose resolved references reach a marked type, directly or
 * through other on-chain classes ({@link OnchainBindings#reach}; #230 r6 D23-D26). It supports {@code *} and claims
 * nothing, so it runs in every round another processor leaves unclaimed annotations in; it keeps every JuLC class it has
 * seen and checks them again each round, and checks every class once more when javac has analysed it (a round JuLC
 * claimed entirely is never shown to this processor: D24). A mark on any class but a {@code @StateContract} is JSC1405. It
 * generates only from a contract's source: a contract read from a class file is refused, since its source-retained mark
 * cannot be read (D17).
 * <p>
 * Trust model: the build and its plugins are trusted. Another annotation processor that claims {@code @StateContract}
 * and supplies a validator of its own is a hostile build configuration, outside what this processor defends against
 * (an upstream JuLC change, refusing a validator whose libraries include a marked contract, would close it).
 */
public class JoustProcessor extends AbstractProcessor {

    private ContractReader reader;
    private SubsetLint lint;
    private AikenBackend aiken;
    /** D16, D24: the classes JuLC would compile (or that carry a misplaced mark), by name across rounds, and those reported. */
    private final Set<String> julcRoots = new java.util.LinkedHashSet<>();
    private final Set<String> refused = new HashSet<>();
    /** The last round's Trees: diagnostics printed after processing go through it (as {@link SubsetLint}'s). */
    private com.sun.source.util.Trees finalTrees;

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        this.reader = new ContractReader(processingEnv);
        this.lint = new SubsetLint(processingEnv);
        this.aiken = new AikenBackend(processingEnv);
        // D24: every class once more after analysis, whichever rounds this processor saw.
        try {
            var task = com.sun.source.util.JavacTask.instance(processingEnv);
            task.addTaskListener(new com.sun.source.util.TaskListener() {
                @Override
                public void finished(com.sun.source.util.TaskEvent e) {
                    if (e.getKind() != com.sun.source.util.TaskEvent.Kind.ANALYZE || e.getTypeElement() == null) return;
                    var trees = finalTrees != null ? finalTrees : com.sun.source.util.Trees.instance(task);
                    var types = new ArrayList<TypeElement>();
                    collect(e.getTypeElement(), types);
                    for (TypeElement t : types) {
                        check(trees, t, (message, type) -> {
                            var tree = trees.getTree(type);
                            if (tree != null) trees.printMessage(Diagnostic.Kind.ERROR, message, tree, e.getCompilationUnit());
                            else processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message);
                        });
                    }
                }
            });
        } catch (IllegalArgumentException | IllegalStateException notJavac) {
            // not javac: the round checks still run where Trees is available
        }
    }

    /** JuLC's on-chain library annotation: a {@code .jsc} library's generated class is linted (ADR-0018 D1, D9; M4). */
    static final String ONCHAIN_LIBRARY = "org.julclang.stdlib.annotation.OnchainLibrary";

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        // D24: universal, claiming nothing (process returns false), so this processor sees every round another processor
        // leaves an annotation unclaimed in, @StateContract and @OnchainLibrary included whoever looked at them first.
        return Set.of("*");
    }

    /**
     * Whether {@code type} is a library lowered from a {@code .jsc} 2 file: julc-state-dsl marks the class it generates
     * ("GENERATED from fees.jsc by julc-state-dsl (ADR-0018, a .jsc 2 library)"). Hand-written libraries are not linted
     * here: their projects chose them, and a {@code java:} import certifies the ones {@code .jsc} calls (D9).
     */
    /**
     * The words julc-state-dsl writes in the Javadoc of a library class it generates ({@code JavaEmitter.LIBRARY_MARKER}).
     * The processor does not depend on the dsl, so the two constants are kept equal by a test that lints a real lowering
     * ({@code ProcessorDiagnosticsTest.aJscLibrary_isLinted_aHandWrittenOneIsNot}; design F2, r2).
     */
    static final String JSC_LIBRARY_MARKER = "by julc-state-dsl (ADR-0018, a .jsc 2 library)";

    private boolean isJscLibrary(TypeElement type) {
        String doc = processingEnv.getElementUtils().getDocComment(type);
        return doc != null && doc.strip().startsWith("GENERATED from ") && doc.contains(JSC_LIBRARY_MARKER);
    }

    @Override
    public Set<String> getSupportedOptions() {
        var options = new java.util.HashSet<>(Set.of("joust.traces", "joust.jsMode", "joust.transitions"));
        options.addAll(AikenBackend.OPTIONS);
        return Set.copyOf(options);
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
        // ADR-0026 D6: the Aiken validators of the contracts queued in the previous round (AikenBackend.round decides).
        aiken.round(roundEnv.processingOver(), roundEnv.errorRaised());
        if (roundEnv.processingOver()) {
            refuseJulcReferencesToMarkedContracts(roundEnv);
            lint.finalRound();
            try {
                finalTrees = com.sun.source.util.Trees.instance(processingEnv);
            } catch (IllegalArgumentException notJavac) {
                // not javac
            }
            return false;
        }
        // The annotations by their elements, not by the set this processor was offered (which holds only those no earlier
        // processor claimed).
        TypeElement libraryAnnotation = processingEnv.getElementUtils().getTypeElement(ONCHAIN_LIBRARY);
        TypeElement contractAnnotation = processingEnv.getElementUtils().getTypeElement(ContractReader.STATE_CONTRACT);
        if (libraryAnnotation != null) {
            for (Element element : roundEnv.getElementsAnnotatedWith(libraryAnnotation)) {
                if (element instanceof TypeElement type && isJscLibrary(type)) lint.check(type);
            }
        }
        if (contractAnnotation != null) {
            for (Element element : roundEnv.getElementsAnnotatedWith(contractAnnotation)) {
                if (element instanceof TypeElement type) {
                    boolean clean = lint.check(type);
                    reader.read(type).filter(ir -> clean).ifPresent(ir -> generate(ir, type));
                }
            }
        }
        // Last: resolving references attributes classes, which rewrites their trees (`var` becomes its inferred type), so
        // the lint's syntactic pass and the reader run first.
        refuseJulcReferencesToMarkedContracts(roundEnv);
        return false;   // JuLC and others may also look at the same elements
    }

    /**
     * D16, D23-D26: keeps this round's classes JuLC would compile (and those carrying a misplaced mark), and checks every
     * one kept so far, by its element in this round: JSC1405, once each, for a misplaced mark and for a class whose resolved
     * references reach a marked type. A reference javac cannot resolve yet is checked again in a later round, and every
     * class once more after analysis.
     */
    private void refuseJulcReferencesToMarkedContracts(RoundEnvironment roundEnv) {
        com.sun.source.util.Trees trees;
        try {
            trees = com.sun.source.util.Trees.instance(processingEnv);
        } catch (IllegalArgumentException notJavac) {
            return;
        }
        var types = new ArrayList<TypeElement>();
        for (Element e : roundEnv.getRootElements()) collect(e, types);
        for (TypeElement t : types) {
            if (OnchainBindings.julcCompiles(t) || OnchainBindings.misplaced(t)) julcRoots.add(t.getQualifiedName().toString());
        }
        for (String name : julcRoots) {
            TypeElement t = processingEnv.getElementUtils().getTypeElement(name);
            if (t == null) continue;
            check(trees, t, (message, type) -> processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, type));
        }
    }

    /** Reports {@code t}'s misplaced mark and its reach of marked types, each once per compilation. */
    private void check(com.sun.source.util.Trees trees, TypeElement t, java.util.function.BiConsumer<String, TypeElement> report) {
        String name = t.getQualifiedName().toString();
        if (OnchainBindings.misplaced(t) && refused.add("mark " + name)) report.accept(OnchainBindings.misplacedMessage(t), t);
        if (!OnchainBindings.julcCompiles(t) || refused.contains(name)) return;
        var chains = OnchainBindings.reach(trees, t);
        if (!chains.isEmpty() && refused.add(name)) report.accept(OnchainBindings.reachMessage(t, chains), t);
    }

    private static void collect(Element e, List<TypeElement> out) {
        if (!(e instanceof TypeElement t)) return;
        out.add(t);
        for (Element inner : t.getEnclosedElements()) collect(inner, out);
    }

    private void generate(ContractIR ir, TypeElement origin) {
        // D17: only from source (the mark is source-retained: a class file cannot show it).
        if (!OnchainBindings.fromSource(processingEnv, origin)) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, OnchainBindings.binaryMessage(origin), origin);
            return;
        }
        var options = JoustGenerators.Options.of(processingEnv);
        // ADR-0026 D3a: a contract annotated @OnchainBinding gets the holder and an Aiken validator.
        boolean marked = aiken.marked(origin);
        JoustGenerators.Generated g;
        try {
            g = marked ? JoustGenerators.generateAiken(ir, origin, processingEnv, options)
                    : JoustGenerators.generate(ir, origin, processingEnv, options);
        } catch (RuntimeException e) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                    "JOUST could not generate " + ir.name() + ": " + e, origin);
            return;
        }
        if (marked) {
            aiken.prepare(ir, origin, g.descriptionJson());
        } else {
            aiken.checkUnmarked(ir, origin);
        }
        write(g.validatorFqcn(), g.validatorSource(), origin);
        if (g.clientSource() != null) write(g.packageName() + "." + g.clientName(), g.clientSource(), origin);
        describe(ir, g.descriptionJson(), origin);
    }

    /** {@code META-INF/joust/<package>.<Contract>.json}: the description JavaScript clients use (ADR-0013 D3). */
    private void describe(ContractIR ir, String json, TypeElement origin) {
        String name = "META-INF/joust/" + ir.packageName() + "." + ir.name() + ".json";
        try {
            var file = processingEnv.getFiler().createResource(StandardLocation.CLASS_OUTPUT, "", name, origin);
            try (Writer w = file.openWriter()) {
                w.write(json);
            }
        } catch (IOException e) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                    "JOUST could not describe " + ir.name() + ": " + e, origin);
        }
    }

    private void write(String fqcn, String source, TypeElement origin) {
        try {
            var file = processingEnv.getFiler().createSourceFile(fqcn, origin);
            try (Writer w = file.openWriter()) {
                w.write(source);
            }
        } catch (IOException e) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR,
                    "JOUST could not write " + fqcn + ": " + e.getMessage(), origin);
        }
    }
}
