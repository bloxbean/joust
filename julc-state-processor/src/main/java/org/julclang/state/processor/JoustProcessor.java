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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * JuLC, an external release, compiles every validator in the compilation against the contracts it refers to. So in
 * every round this processor refuses (JSC1405) any class JuLC would compile (a validator, an on-chain library, an
 * unmarked contract), generated or hand-written, that refers to a marked contract: a stale {@code Counter2Validator.java}
 * beside an Aiken-lowered Counter2 fails the build (#230 r5 D16). It generates only from a contract's source: a
 * contract read from a class file is refused, since its source-retained mark cannot be read (D17).
 * <p>
 * Trust model: the build and its plugins are trusted. Another annotation processor that claims {@code @StateContract}
 * and supplies a validator of its own is a hostile build configuration, outside what this processor defends against
 * (an upstream JuLC change, refusing a validator whose libraries include a marked contract, would close it).
 */
public class JoustProcessor extends AbstractProcessor {

    private ContractReader reader;
    private SubsetLint lint;
    private AikenBackend aiken;
    /** D16: the marked contracts and the classes JuLC would compile, gathered across rounds, and the ones reported. */
    private final Map<String, TypeElement> markedContracts = new LinkedHashMap<>();
    private final List<TypeElement> julcTypes = new ArrayList<>();
    private final Set<String> refused = new HashSet<>();

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        this.reader = new ContractReader(processingEnv);
        this.lint = new SubsetLint(processingEnv);
        this.aiken = new AikenBackend(processingEnv);
    }

    /** JuLC's on-chain library annotation: a {@code .jsc} library's generated class is linted (ADR-0018 D1, D9; M4). */
    static final String ONCHAIN_LIBRARY = "org.julclang.stdlib.annotation.OnchainLibrary";

    @Override
    public Set<String> getSupportedAnnotationTypes() {
        return Set.of(ContractReader.STATE_CONTRACT, ONCHAIN_LIBRARY);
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
        refuseJulcReferencesToMarkedContracts(roundEnv);
        if (roundEnv.processingOver()) {
            lint.finalRound();
            // ADR-0026 D6: the Aiken validators of every marked contract, built once every round has written its holders.
            aiken.finish(roundEnv.errorRaised());
            return false;
        }
        for (TypeElement annotation : annotations) {
            boolean library = annotation.getQualifiedName().contentEquals(ONCHAIN_LIBRARY);
            for (Element element : roundEnv.getElementsAnnotatedWith(annotation)) {
                if (library) {
                    if (element instanceof TypeElement type && isJscLibrary(type)) lint.check(type);
                    continue;
                }
                if (element instanceof TypeElement type) {
                    boolean clean = lint.check(type);
                    reader.read(type).filter(ir -> clean).ifPresent(ir -> generate(ir, type));
                }
            }
        }
        return false;   // JuLC and others may also look at the same elements
    }

    /**
     * D16: gathers this round's marked contracts and the classes JuLC would compile, and refuses (JSC1405, once each) every
     * such class, of this round or an earlier one, that refers to a marked contract.
     */
    private void refuseJulcReferencesToMarkedContracts(RoundEnvironment roundEnv) {
        var types = new ArrayList<TypeElement>();
        for (Element e : roundEnv.getRootElements()) collect(e, types);
        for (TypeElement t : types) {
            if (OnchainBindings.read(t).present()) {
                if (t.getAnnotationMirrors().stream().anyMatch(a -> ((TypeElement) a.getAnnotationType().asElement())
                        .getQualifiedName().contentEquals(ContractReader.STATE_CONTRACT))) {
                    markedContracts.putIfAbsent(t.getQualifiedName().toString(), t);
                }
            } else if (OnchainBindings.julcCompiles(t)) {
                julcTypes.add(t);
            }
        }
        if (markedContracts.isEmpty()) return;
        var trees = com.sun.source.util.Trees.instance(processingEnv);
        for (TypeElement t : julcTypes) {
            String name = t.getQualifiedName().toString();
            if (refused.contains(name)) continue;
            var path = trees.getPath(t);
            if (path == null) continue;   // not from source: JuLC compiles project classes from source
            var refs = OnchainBindings.references(path.getCompilationUnit(), markedContracts.values());
            if (!refs.isEmpty()) {
                refused.add(name);
                processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, OnchainBindings.referenceMessage(t, refs), t);
            }
        }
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
