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
 * Selection (ADR-0026 D3a, #230 r7 D30): a mark on anything but a top-level {@code @StateContract} that is neither a
 * validator nor a library, nested types included, is JSC1405, read from the annotations during the rounds. It generates
 * only from a contract's source: a contract read from a class file is refused, since its source-retained mark cannot be
 * read (D17).
 * <p>
 * Compile side (D3a item 3, scoped in r11; defence in depth, not a guarantee: the load-side pin is the guarantee). JuLC, an
 * external release, compiles every validator in the compilation against the libraries it uses. So, after javac's normal
 * attribution (ANALYZE) and never during processing rounds (#230 r7 D32), and only in a compilation that contains a marked
 * type (a build without the Aiken backend sees no change), this processor refuses with JSC1405 every class of this
 * compilation that JuLC would compile (a validator, an on-chain library, an unmarked contract; its own mark exempts
 * nothing) whose final javac-resolved references reach a marked type, directly or through other on-chain classes
 * ({@link OnchainBindings#uses}, {@link OnchainBindings#closure}; D16, D22-D26, D33, D35); and with JSC1404 every marked
 * contract the Aiken backend was never handed (one another processor wrote while processing was over: D34). It supports
 * {@code *} and claims nothing. A build that fails during processing never reaches this check (it has failed already).
 * <p>
 * Out of scope (r11): a marked contract reached only through compiled dependencies (class files plus their
 * {@code META-INF/plutus-sources}): javac cannot see a source-retained mark on a class file, and JuLC reads those sources
 * itself (#230 r7 D29; left to bloxbean/julc#411). A processor ordered before this one that claims every annotation of every
 * round keeps javac from ever starting this one; in such a compilation no round holds a {@code @StateContract}, so no
 * contract is generated or built by JOUST at all.
 * <p>
 * Trust model: the build and its plugins are trusted. Another annotation processor that claims {@code @StateContract}
 * and supplies a validator of its own is a hostile build configuration, outside what this processor defends against
 * (an upstream JuLC change, refusing a validator whose libraries include a marked contract, would close it).
 */
public class JoustProcessor extends AbstractProcessor {

    private ContractReader reader;
    private SubsetLint lint;
    private AikenBackend aiken;
    /** The diagnostics reported so far, by key ("mark X", "late X", "reach X"): each once per compilation. */
    private final Set<String> refused = new HashSet<>();
    /** Every compilation unit javac entered, by source file (the last round enters them all; #230 r7 D32-D34). */
    private final java.util.Map<String, com.sun.source.tree.CompilationUnitTree> units = new java.util.LinkedHashMap<>();
    /** Whether this compilation contains a marked type, decided at the first ANALYZE (null: not yet). */
    private Boolean anyMark;
    /** The uses of each analysed class JuLC would compile, by name (computed at ANALYZE only). */
    private final java.util.Map<String, OnchainBindings.Uses> uses = new java.util.HashMap<>();
    /** The classes JuLC would compile, by name, with where to report them. */
    private final java.util.Map<String, Site> julcClasses = new java.util.LinkedHashMap<>();

    /** Where a class was declared: its tree and unit, kept for a diagnostic reported once the closure is known. */
    private record Site(com.sun.source.tree.Tree tree, com.sun.source.tree.CompilationUnitTree unit) {
    }

    @Override
    public synchronized void init(ProcessingEnvironment processingEnv) {
        super.init(processingEnv);
        this.reader = new ContractReader(processingEnv);
        this.lint = new SubsetLint(processingEnv);
        this.aiken = new AikenBackend(processingEnv);
        // #230 r7 D32-D34 (ADR-0026 r11, D3a item 3): the compile-side check runs after javac's normal attribution, never
        // during processing rounds, and only in a compilation that contains a marked type.
        try {
            var task = com.sun.source.util.JavacTask.instance(processingEnv);
            task.addTaskListener(new com.sun.source.util.TaskListener() {
                @Override
                public void finished(com.sun.source.util.TaskEvent e) {
                    if (e.getKind() == com.sun.source.util.TaskEvent.Kind.ENTER && e.getCompilationUnit() != null) {
                        units.put(e.getCompilationUnit().getSourceFile().toUri().toString(), e.getCompilationUnit());
                    } else if (e.getKind() == com.sun.source.util.TaskEvent.Kind.ANALYZE && e.getTypeElement() != null) {
                        analyzed(com.sun.source.util.Trees.instance(task), e.getTypeElement(), e.getCompilationUnit());
                    }
                }
            });
        } catch (IllegalArgumentException | IllegalStateException notJavac) {
            // not javac: the selection checks of the rounds still run
        }
    }

    /**
     * After javac has analysed the top-level class {@code type} (its trees attributed for good): at the first such event,
     * whether the compilation holds any mark, and if so the selection and late-contract refusals over every class it
     * entered (D30, D34); then {@code type}'s uses, and the closure of every class JuLC would compile (D16, D22-D26, D33).
     * Nothing at all happens in a compilation without a mark.
     */
    private void analyzed(com.sun.source.util.Trees trees, TypeElement type, com.sun.source.tree.CompilationUnitTree unit) {
        if (anyMark == null) anyMark = surveyMarks(trees);
        if (!anyMark) return;
        // The closure follows only classes JuLC would compile (top-level ones, by Uses.next), so only theirs are kept.
        for (TypeElement t : OnchainBindings.allTypes(type)) {
            if (!OnchainBindings.julcCompiles(t)) continue;
            uses.put(name(t), OnchainBindings.uses(trees, t));
            julcClasses.putIfAbsent(name(t), new Site(trees.getTree(t), unit));
        }
        // Every class JuLC would compile, again: a class analysed now may complete another one's chain.
        for (var c : julcClasses.entrySet()) {
            if (refused.contains("reach " + c.getKey())) continue;
            var chains = OnchainBindings.closure(c.getKey(), uses::get);
            if (chains.isEmpty()) continue;
            refused.add("reach " + c.getKey());
            TypeElement t = processingEnv.getElementUtils().getTypeElement(c.getKey());
            report(trees, c.getValue(), OnchainBindings.reachMessage(t, chains));
        }
    }

    /**
     * Whether any class javac entered carries a mark (nested types included), reporting on the way every misplaced mark
     * (JSC1405, D30) and every marked top-level contract the Aiken backend was never handed (JSC1404, D34: one written
     * by another processor while processing was over).
     */
    private boolean surveyMarks(com.sun.source.util.Trees trees) {
        boolean any = false;
        for (var unit : units.values()) {
            for (var decl : unit.getTypeDecls()) {
                if (!(decl instanceof com.sun.source.tree.ClassTree)) continue;
                if (!(trees.getElement(new com.sun.source.util.TreePath(new com.sun.source.util.TreePath(unit), decl)) instanceof TypeElement top)) continue;
                for (TypeElement t : OnchainBindings.allTypes(top)) {
                    if (!OnchainBindings.read(t).present()) continue;
                    any = true;
                    if (OnchainBindings.misplaced(t)) {
                        if (refused.add("mark " + name(t))) report(trees, new Site(trees.getTree(t), unit), OnchainBindings.misplacedMessage(t));
                    } else if (!aiken.handled(name(t)) && refused.add("late " + name(t))) {
                        report(trees, new Site(trees.getTree(t), unit), "error[JSC1404]: " + name(t) + " is annotated @OnchainBinding"
                                + " but was never built by the Aiken backend: no annotation-processing round saw it (another processor"
                                + " wrote it while processing was over), so it has no holder, client, script or pin (ADR-0026 D3a)."
                                + " Make it a source of the compilation (generateJsc) instead");
                    }
                }
            }
        }
        return any;
    }

    private void report(com.sun.source.util.Trees trees, Site site, String message) {
        if (site.tree() != null && site.unit() != null) trees.printMessage(Diagnostic.Kind.ERROR, message, site.tree(), site.unit());
        else processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message);
    }

    private static String name(TypeElement t) {
        return t.getQualifiedName().toString();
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
            lint.finalRound();
            return false;
        }
        refuseMisplacedMarks(roundEnv);
        // Query the round directly even if another processor has claimed a proof annotation.
        for (String name : ProofLint.ANNOTATIONS) {
            TypeElement mark = processingEnv.getElementUtils().getTypeElement(name);
            if (mark != null && !roundEnv.getElementsAnnotatedWith(mark).isEmpty()) {
                lint.enableProofChecks();
                break;
            }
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
        return false;   // JuLC and others may also look at the same elements
    }

    /**
     * D23, #230 r7 D30: a mark on anything but a top-level plain {@code @StateContract}, nested types included, is JSC1405,
     * whether or not anything uses it. Read from the annotations alone (no attribution during the rounds: D32); the survey
     * after analysis checks the classes of rounds this processor never saw.
     */
    private void refuseMisplacedMarks(RoundEnvironment roundEnv) {
        var types = new ArrayList<TypeElement>();
        for (Element e : roundEnv.getRootElements()) collect(e, types);
        for (TypeElement t : types) {
            if (OnchainBindings.misplaced(t) && refused.add("mark " + name(t))) {
                processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, OnchainBindings.misplacedMessage(t), t);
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
            aiken.prepare(ir, origin, g);
        } else {
            aiken.checkUnmarked(ir, origin);
        }
        write(g.validatorFqcn(), g.validatorSource(), origin);
        if (g.clientSource() != null) write(g.packageName() + "." + g.clientName(), g.clientSource(), origin);
        // A marked contract's description is written by the Aiken build, with its script hash (#230 final pass D38).
        if (!marked) describe(ir, g.descriptionJson(), origin);
    }

    /** {@code META-INF/joust/<package>.<Contract>.json}: where a contract's description is written. */
    static String descriptionPath(String packageName, String contract) {
        return "META-INF/joust/" + packageName + "." + contract + ".json";
    }

    /** {@code META-INF/joust/<package>.<Contract>.json}: the description JavaScript clients use (ADR-0013 D3). */
    private void describe(ContractIR ir, String json, TypeElement origin) {
        String name = descriptionPath(ir.packageName(), ir.name());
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
