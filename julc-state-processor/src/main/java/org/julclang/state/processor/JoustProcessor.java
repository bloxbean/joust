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
import java.util.Set;

/**
 * Generates {@code <Name>Validator} and {@code <Name>Client} for every {@code @StateContract} class (ADR-0001).
 * <p>
 * Runs in round 1. JuLC's annotation processor then compiles the generated {@code @MultiValidator} in round 2,
 * together with the contract class it calls (an on-chain library through @StateContract; JuLC ADR-071).
 * <p>
 * A contract generated for the Aiken backend (its Javadoc carries {@link AikenBackend#AIKEN_MARKER}) gets a holder
 * instead of the {@code @MultiValidator}, so JuLC compiles no validator for it; its Aiken validator is built in the last
 * round ({@link AikenBackend}, ADR-0026 D6).
 */
public class JoustProcessor extends AbstractProcessor {

    private ContractReader reader;
    private SubsetLint lint;
    private AikenBackend aiken;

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

    private void generate(ContractIR ir, TypeElement origin) {
        var options = JoustGenerators.Options.of(processingEnv);
        // ADR-0026 D3a: a contract whose generated source carries the Aiken marker gets the holder and an Aiken validator.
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
