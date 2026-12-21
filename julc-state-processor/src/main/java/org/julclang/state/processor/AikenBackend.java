package org.julclang.state.processor;

import org.julclang.state.aiken.AikenBuild;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenProject;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.aiken.ScriptHandOff;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.AikenWireCheck;
import org.julclang.state.processor.gen.DescriptionWriter;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.tools.Diagnostic;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The processor's side of the Aiken on-chain backend (ADR-0026 D3a, D6). A contract is built with Aiken exactly when its
 * class is <b>marked</b>: julc-state-dsl's {@code generateJsc} under {@code onchain = aiken} writes
 * {@code @OnchainBinding(backend = "aiken", sha256 = "<the binding file's SHA-256>")} on it, which is read through
 * javac's model ({@link OnchainBindings}, r9: never from the Javadoc). For a marked contract the
 * processor writes the holder instead of the JuLC validator, generates the Aiken validator from the State IR
 * ({@link AikenValidatorGenerator}, consuming {@link ValidatorGenerator}'s recorded check list), and in its last round
 * ({@code processingOver}) assembles one Aiken project for every marked contract, runs the pinned compiler, and writes
 * each script's hand-off file ({@code META-INF/plutus/…plutus.json}) and build record
 * ({@code META-INF/joust/onchain/<pkg>.<Name>.json}) through the {@code Filer} into {@code CLASS_OUTPUT}.
 * <p>
 * Options ({@code -A}): {@code joust.onchain} ({@code julc} or {@code aiken}; informational: the mark selects, but a
 * marked contract in a build that says {@code julc} is refused), {@code joust.aiken.emitted} (the dsl's Aiken output
 * directory: {@code bindings/<fqcn>.aiken.json} and {@code lib/<module>/*.ak}), {@code joust.aiken.compiler} (the
 * compiler's path; else {@code JOUST_AIKEN}, else {@code aiken} on {@code PATH}), {@code joust.aiken.work} (where the
 * project is assembled and kept, in a fresh {@code <work>/project-<random>} per build; else a temporary directory,
 * removed after a successful build) and {@code joust.traces} (the validator names each failing check through
 * {@code debug.check}; every build is {@code -t compact}, so the transition {@code require} keys are traced in both, as
 * JuLC traces them). Under
 * {@code -Ajoust.onchain=aiken} a contract generated from a {@code .jsc} file must carry the mark (a refuse-only check of
 * the dsl's provenance line, defence in depth: {@link #checkUnmarked}).
 * <p>
 * Refusals are errors at the contract, {@code error[JSC14xx]: …}: JSC1400 (a feature or check with no Aiken twin), JSC1401
 * (no compiler, or not the pinned one), JSC1402 ({@code java:} library), JSC1403 (stdlib hash), JSC1404 (the Aiken build
 * failed), JSC1405 (a missing or stale binding, a binding without a mark, a malformed or repeated mark, or a marked contract
 * in a {@code julc} build).
 * Process execution lives here and in julc-state-aiken, never in {@link JoustGenerators} (the toolchain's Web Image).
 */
final class AikenBackend {

    /** A missing or stale binding file, a binding without a mark, a malformed mark, a marked contract in a julc build. */
    static final String BINDING = "JSC1405";

    static final String OPT_ONCHAIN = "joust.onchain";
    static final String OPT_EMITTED = "joust.aiken.emitted";
    static final String OPT_COMPILER = "joust.aiken.compiler";
    static final String OPT_WORK = "joust.aiken.work";
    static final Set<String> OPTIONS = Set.of(OPT_ONCHAIN, OPT_EMITTED, OPT_COMPILER, OPT_WORK);

    /** A contract to build in the last round. */
    private record Queued(ContractIR ir, TypeElement origin, AikenBindingReader.Binding binding, Map<String, byte[]> libFiles,
                          AikenValidatorGenerator.Output validator, String description) {
        String holder() {
            return ir.packageName().isEmpty() ? ir.validatorName() : ir.packageName() + "." + ir.validatorName();
        }
    }

    private final ProcessingEnvironment env;
    private final String onchain;
    private final Path emitted;
    private final String compilerPath;
    private final Path work;
    private final boolean traces;
    private final List<Queued> queue = new ArrayList<>();
    /** #230 r7 D34: the marked contracts handed to {@link #prepare} (queued, or refused there with an error). */
    private final java.util.Set<String> handled = new java.util.HashSet<>();
    private final Map<String, TypeElement> validatorNames = new HashMap<>();
    private boolean located;
    private AikenCompiler compiler;
    private AikenException compilerError;
    private boolean failed;
    /** The build round's state ({@link #round}): the rounds seen, the last round that queued a contract, whether built. */
    private int rounds, queuedRound;
    private boolean built;

    AikenBackend(ProcessingEnvironment env) {
        this.env = env;
        Map<String, String> o = env.getOptions();
        String on = o.get(OPT_ONCHAIN);
        this.onchain = on == null || on.isBlank() ? null : on.strip().toLowerCase(Locale.ROOT);
        if (onchain != null && !onchain.equals("julc") && !onchain.equals("aiken")) {
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, "-A" + OPT_ONCHAIN + "=" + on + ": the on-chain backend is julc or aiken");
        }
        this.emitted = path(o.get(OPT_EMITTED));
        this.compilerPath = blankToNull(o.get(OPT_COMPILER));
        this.work = path(o.get(OPT_WORK));
        this.traces = Boolean.parseBoolean(o.getOrDefault("joust.traces", "false"));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static Path path(String s) {
        String v = blankToNull(s);
        return v == null ? null : Path.of(v).toAbsolutePath().normalize();
    }

    /**
     * Whether the marked contract {@code qualifiedName} was handed to the Aiken backend (#230 r7 D34). After analysis, a
     * marked contract that was not (one another processor wrote while processing was over, which no round saw) is
     * refused: it has no holder, client, script or pin.
     */
    boolean handled(String qualifiedName) {
        return handled.contains(qualifiedName);
    }

    /** Whether {@code type} carries {@code @OnchainBinding} (well formed or not: {@link #binding} refuses a malformed one). */
    boolean marked(TypeElement type) {
        return OnchainBindings.read(type).present();
    }

    /**
     * The provenance line julc-state-dsl writes into a generated contract's Javadoc ({@code GENERATED from X.jsc by
     * julc-state-dsl}): a contract generated from a {@code .jsc} file.
     */
    private static final Pattern DSL_PROVENANCE = Pattern.compile("GENERATED from \\S+\\.jsc by julc-state-dsl");

    /**
     * An unmarked contract is refused (JSC1405) when a binding file for it is in the emitted directory (a stale binding),
     * or when the build chose {@code -Ajoust.onchain=aiken} and the contract was generated from a {@code .jsc} file (stale
     * Java of a julc generateJsc: nothing falls back to JuLC, I7; review C5/V8). Handwritten contracts build with JuLC.
     * <p>
     * The second check reads the dsl's provenance line in the Javadoc. It is defence in depth only (ADR-0026 r9): it can
     * only refuse, never select or authorise a backend (the {@code @OnchainBinding} annotation alone does that). The
     * case it guards is accidental, stale machine-written Java whose provenance text is exact, so an exact-text check
     * catches it; an edited Javadoc that escapes it builds with JuLC, as any unmarked contract does.
     */
    void checkUnmarked(ContractIR ir, TypeElement type) {
        if ("aiken".equals(onchain)) {
            String doc = env.getElementUtils().getDocComment(type);
            if (doc != null && DSL_PROVENANCE.matcher(doc).find()) {
                error(type, BINDING, fqcn(ir) + " was generated from a .jsc file without @OnchainBinding, but this build chose -A"
                        + OPT_ONCHAIN + "=aiken: its Java is stale output of generateJsc with onchain = julc; regenerate it with"
                        + " onchain = aiken");
                return;
            }
        }
        if (emitted == null) return;
        Path binding = emitted.resolve(AikenBindingReader.path(fqcn(ir)));
        if (Files.exists(binding)) {
            error(type, BINDING, "there is a binding file for " + fqcn(ir) + " (" + binding + "), but its generated Java is not"
                    + " annotated @OnchainBinding: the binding is stale, or the Java was not generated by generateJsc with onchain = aiken;"
                    + " regenerate both");
        }
    }

    /**
     * Prepares the marked contract {@code ir}: compiler, binding, classification, the Aiken validator and the check-list
     * parity. Reports every refusal at {@code type}; returns whether it was queued for the last round.
     */
    boolean prepare(ContractIR ir, TypeElement type, String description) {
        handled.add(type.getQualifiedName().toString());
        if (built) {
            // #230 r6 (item 1): one build per compilation, in the round after the contracts were queued.
            error(type, AikenException.BUILD, fqcn(ir) + " is annotated @OnchainBinding but first appeared in round " + rounds
                    + ", after the Aiken validators were built (round " + (queuedRound + 1) + "): JOUST builds every marked contract"
                    + " once, in the round after they appear; a marked contract generated by another processor in a later round is"
                    + " refused, never left without its validator. Make it a source of the compilation (generateJsc) instead");
            return false;
        }
        boolean ok = true;
        if ("julc".equals(onchain)) {
            error(type, BINDING, fqcn(ir) + " was generated for the Aiken backend (it is annotated @OnchainBinding), but this build"
                    + " chose -A" + OPT_ONCHAIN + "=julc: regenerate it with onchain = julc");
            ok = false;
        }
        AikenCompiler cc = compiler();
        if (cc == null) {
            error(type, compilerError.code(), message(compilerError) + (compilerPath == null && emitted == null
                    ? " (no Aiken options were given to the processor: a build tool that runs it must pass -A" + OPT_COMPILER
                    + " or set JOUST_AIKEN, and -A" + OPT_EMITTED + ")" : ""));
            ok = false;
        }
        AikenBindingReader.Binding binding = null;
        Map<String, byte[]> libs = null;
        try {
            binding = binding(ir, type);
            libs = libFiles(binding);
        } catch (AikenException e) {
            error(type, e.code(), message(e));
            ok = false;
        }
        if (binding == null) return false;
        AikenValidatorGenerator.Output out;
        try {
            // An unsupported feature is the user's diagnostic (JSC1400), before the binding is compared with the State IR.
            AikenValidatorGenerator.classify(ir);
            AikenBindingReader.verify(binding, ir);
            var foreign = new java.util.HashMap<String, TypeElement>();
            for (var f : binding.foreign()) {
                // The binding names an imported contract by its simple name: two of one name (in different packages) would be
                // told apart by nothing (review F3 on #238 r2), so they are refused.
                if (foreign.containsKey(f.contract())) {
                    throw new AikenException(AikenValidatorGenerator.UNSUPPORTED, "two imported contracts named " + f.contract()
                            + " are not supported by the Aiken backend yet; rename one, or build with onchain = julc");
                }
                TypeElement fe = env.getElementUtils().getTypeElement(f.fqcn());
                // An unresolved imported contract is an error, never skipped (review C4 on #238): its state's fields are checked
                // against its record below.
                if (fe == null || !fe.getSimpleName().contentEquals(f.contract())) {
                    throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + binding.contract()
                            + " imports " + f.contract() + " as " + f.fqcn() + ", which this build does not have");
                }
                foreign.put(f.contract(), fe);
            }
            readsAreTheBindings(binding, ir, type);
            AikenBindingReader.verifyFields(binding, ir, java -> {
                String head = java.contains(".") ? java.substring(0, java.indexOf('.')) : java;
                return components(foreign.getOrDefault(head, type), java);
            });
            // The binding's fields against the types module's declarations (review V2 on #238); a module that failed its hash
            // check above is already an error.
            if (libs != null) {
                String typesAk = new String(libs.get(binding.typesPath()), java.nio.charset.StandardCharsets.UTF_8);
                AikenBindingReader.verifyDeclarations(binding, typesAk);
                AikenBindingReader.verifyStructure(binding, ir, reached(binding, ir, type, foreign.values()), typesAk);
                AikenBindingReader.verifyModule(binding, typesAk);
            }
            out = AikenValidatorGenerator.generate(ir, binding, ValidatorGenerator.recorded(ir), traces);
        } catch (AikenException e) {
            error(type, e.code(), message(e));
            return false;
        } catch (IllegalStateException e) {
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, e.getMessage(), type);
            failed = true;
            return false;
        }
        TypeElement other = validatorNames.putIfAbsent(out.name(), type);
        if (other != null && other != type) {
            error(type, AikenValidatorGenerator.UNSUPPORTED, "two contracts of this build have the Aiken validator name " + out.name()
                    + " (" + other.getQualifiedName() + " and " + type.getQualifiedName() + "); rename one, or build with onchain = julc");
            return false;
        }
        if (!ok) return false;
        queue.add(new Queued(ir, type, binding, libs, out, description));
        queuedRound = rounds;
        return true;
    }

    /**
     * Each read's state is the class the binding imports (review F3 on #238 r2): the read parameter's own type, as javac
     * resolved it, is a member of the foreign entry's fully qualified class, never merely of a class of the same name.
     */
    private static void readsAreTheBindings(AikenBindingReader.Binding binding, ContractIR ir, TypeElement type) {
        for (var t : ir.allTransitions()) {
            if (t.reads().isEmpty()) continue;
            javax.lang.model.element.ExecutableElement method = null;
            for (Element e : type.getEnclosedElements()) {
                if (e instanceof javax.lang.model.element.ExecutableElement x && x.getSimpleName().contentEquals(t.method())) method = x;
            }
            var bm = binding.method(t.method());
            for (var rd : t.reads()) {
                TypeElement actual = null;
                if (method != null) {
                    for (var p : method.getParameters()) {
                        if (p.getSimpleName().contentEquals(rd.name()) && p.asType() instanceof javax.lang.model.type.DeclaredType d
                                && d.asElement().getEnclosingElement() instanceof TypeElement enclosing) {
                            actual = enclosing;
                        }
                    }
                }
                String contract = null;
                if (bm != null) for (var p : bm.params()) if ("reads".equals(p.role()) && p.java().equals(rd.name())) contract = p.contract();
                String fqcn = null;
                for (var f : binding.foreign()) if (f.contract().equals(contract)) fqcn = f.fqcn();
                if (actual == null || fqcn == null || !actual.getQualifiedName().contentEquals(fqcn)) {
                    throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + binding.contract() + " gives the read "
                            + rd.name() + " of " + t.method() + " the contract " + fqcn + ", but its parameter's type is a member of "
                            + (actual == null ? "no class" : actual.getQualifiedName()));
                }
            }
        }
    }

    /**
     * The records and sealed interfaces the contract reaches (review F1 on #238 r2, N3 on r3), as javac resolved them: from
     * its state and params records, each imported contract's state, and every parameter and result type of the methods the
     * binding names (transitions, views, invariants), through record components, type arguments and permitted records.
     * Every type of the contract ({@code type}) and of the contracts it imports ({@code foreign}) is walked, whatever its
     * package; a library type is one of {@link AikenBindingReader#LIBRARY_TYPES} (or a container, or a scalar) by its fully
     * qualified name, and its type arguments are walked. Any other class is refused. Each type's Aiken type is derived from
     * javac's type by the dsl's naming rules (review N1, N2), independently of the binding.
     */
    private static AikenBindingReader.Reached reached(AikenBindingReader.Binding binding, ContractIR ir, TypeElement type,
                                                      java.util.Collection<TypeElement> foreign) {
        var names = new java.util.HashSet<String>();
        for (var m : binding.methods()) names.add(m.method());
        for (var i : binding.invariants()) names.add(i.name());
        // The contract's state record is State in Aiken, whatever its Java name (the dsl's is State).
        TypeElement state = null;
        for (Element e : type.getEnclosedElements()) {
            if (e instanceof TypeElement te && render(te.asType()).equals(ir.stateType())) state = te;
        }
        if (state == null) throw AikenBindingReader.bug(binding, "has the state " + ir.stateType() + ", which is no member of " + type.getQualifiedName());
        var w = new Walk(binding, type, state, foreign);
        w.walk(state.asType());
        for (Element e : type.getEnclosedElements()) {
            if (e instanceof TypeElement te && ir.paramsType() != null && render(te.asType()).equals(ir.paramsType())) w.walk(te.asType());
        }
        for (TypeElement f : foreign) {
            for (Element e : f.getEnclosedElements()) {
                if (e instanceof TypeElement te && te.getSimpleName().contentEquals("State")) w.walk(te.asType());
            }
        }
        for (Element e : type.getEnclosedElements()) {
            if (!(e instanceof javax.lang.model.element.ExecutableElement m) || !names.contains(m.getSimpleName().toString())) continue;
            for (var p : m.getParameters()) w.walk(p.asType());
            w.walk(m.getReturnType());
        }
        return new AikenBindingReader.Reached(List.copyOf(w.out.values()), Map.copyOf(w.texts));
    }

    /** The walk of {@link #reached}: each record and sealed interface by fully qualified name, each type text's Aiken type. */
    private static final class Walk {
        private final AikenBindingReader.Binding binding;
        private final TypeElement owner;
        private final TypeElement state;
        private final java.util.Collection<TypeElement> foreign;
        final Map<String, AikenBindingReader.JavaType> out = new java.util.LinkedHashMap<>();
        final Map<String, String> texts = new java.util.LinkedHashMap<>();
        private final java.util.Set<String> visiting = new java.util.HashSet<>();

        Walk(AikenBindingReader.Binding binding, TypeElement owner, TypeElement state, java.util.Collection<TypeElement> foreign) {
            this.binding = binding;
            this.owner = owner;
            this.state = state;
            this.foreign = foreign;
        }

        /** {@code t}'s Aiken type, derived from javac's type; its records and sealed interfaces recorded. */
        String walk(javax.lang.model.type.TypeMirror t) {
            String aiken = derive(t);
            String text = render(t);
            String before = texts.putIfAbsent(text, aiken);
            if (before != null && !before.equals(aiken)) {
                throw AikenBindingReader.bug(binding, "names two types by the one text " + text + " (" + before + ", " + aiken + ")");
            }
            return aiken;
        }

        private String derive(javax.lang.model.type.TypeMirror t) {
            switch (t.getKind()) {
                case BOOLEAN:
                    return "Bool";
                case ARRAY:
                    if (((javax.lang.model.type.ArrayType) t).getComponentType().getKind() == javax.lang.model.type.TypeKind.BYTE) return "ByteArray";
                    break;
                case DECLARED:
                    return declared((javax.lang.model.type.DeclaredType) t);
                default:
                    break;
            }
            throw AikenBindingReader.bug(binding, "reaches the type " + t + ", which the Aiken backend has no type for");
        }

        private String declared(javax.lang.model.type.DeclaredType d) {
            TypeElement te = (TypeElement) d.asElement();
            String fqcn = te.getQualifiedName().toString();
            var args = d.getTypeArguments();
            switch (fqcn) {
                case "java.lang.Boolean":
                    return "Bool";
                case "java.math.BigInteger":
                    return "Int";
                case "org.julclang.core.types.JulcList":
                    if (args.size() == 1) return "List<" + walk(args.get(0)) + ">";
                    break;
                case "java.util.Optional":
                    if (args.size() == 1) return "Option<" + walk(args.get(0)) + ">";
                    break;
                case "org.julclang.core.types.JulcMap":
                    if (args.size() == 2 && "ByteArray".equals(walk(args.get(0)))) return "Pairs<ByteArray, " + walk(args.get(1)) + ">";
                    break;
                default:
                    var lib = AikenBindingReader.LIBRARY_TYPES.get(fqcn);
                    if (lib != null && args.isEmpty()) return lib.aiken();
                    if (args.isEmpty()) {
                        String name = contractType(te);
                        if (name != null) {
                            record(te, fqcn, name);
                            return name;
                        }
                    }
            }
            throw AikenBindingReader.bug(binding, "reaches the type " + d + " (" + fqcn + "), which is neither a library type the Aiken backend knows"
                    + " nor a record or sealed interface of " + owner.getQualifiedName() + " or of a contract it imports");
        }

        /**
         * The Aiken name of a record or sealed interface declared in the contract (its own name) or in a contract it imports
         * ({@code C_T}), by the dsl's rules; null for any other class.
         */
        private String contractType(TypeElement te) {
            boolean shape = te.getKind() == ElementKind.RECORD
                    || te.getKind() == ElementKind.INTERFACE && te.getModifiers().contains(javax.lang.model.element.Modifier.SEALED);
            if (!shape || !(te.getEnclosingElement() instanceof TypeElement outer)) return null;
            String simple = te.getSimpleName().toString();
            if (te.getQualifiedName().contentEquals(state.getQualifiedName())) return "State";
            if (outer.getQualifiedName().contentEquals(owner.getQualifiedName())) return AikenBindingReader.ownTypeName(simple);
            for (TypeElement f : foreign) {
                if (outer.getQualifiedName().contentEquals(f.getQualifiedName())) return AikenBindingReader.foreignTypeName(f.getSimpleName().toString(), simple);
            }
            return null;
        }

        private void record(TypeElement te, String fqcn, String aiken) {
            if (out.containsKey(fqcn) || !visiting.add(fqcn)) return;
            if (te.getKind() == ElementKind.RECORD) {
                var comps = new java.util.ArrayList<AikenBindingReader.JavaComponent>();
                for (var rc : Records.components(te)) {
                    comps.add(new AikenBindingReader.JavaComponent(rc.getSimpleName().toString(), render(rc.asType()), walk(rc.asType())));
                }
                out.put(fqcn, new AikenBindingReader.JavaType(render(te.asType()), fqcn, aiken, List.copyOf(comps), null));
            } else {
                var permits = new java.util.ArrayList<String>();
                for (var p : te.getPermittedSubclasses()) {
                    walk(p);
                    permits.add(render(p));
                }
                out.put(fqcn, new AikenBindingReader.JavaType(render(te.asType()), fqcn, aiken, null, List.copyOf(permits)));
            }
        }
    }

    /**
     * The record components, in order, of the Java type {@code java} ({@code Pledges.Share}: a member of the contract
     * {@code type}, by simple names), or null when it is not a record of the contract. A foreign type ({@code Feed.State}
     * of an imported contract, binding {@code foreign}) is looked up in that contract's type.
     */
    private static List<AikenBindingReader.JavaComponent> components(TypeElement type, String java) {
        String[] parts = java.split("\\.");
        if (parts.length < 2 || !parts[0].equals(type.getSimpleName().toString())) return null;
        Element cur = type;
        for (int i = 1; i < parts.length; i++) {
            Element next = null;
            for (Element e : cur.getEnclosedElements()) {
                if (e instanceof TypeElement te && te.getSimpleName().contentEquals(parts[i])) next = te;
            }
            if (next == null) return null;
            cur = next;
        }
        if (cur.getKind() != ElementKind.RECORD) return null;
        return Records.components((TypeElement) cur).stream()
                .map(rc -> new AikenBindingReader.JavaComponent(rc.getSimpleName().toString(), render(rc.asType()))).toList();
    }

    /** A type as ContractReader renders it (simple names, nested types dotted, type arguments): the binding's types keys. */
    static String render(javax.lang.model.type.TypeMirror t) {
        return switch (t.getKind()) {
            case BOOLEAN -> "boolean";
            case LONG -> "long";
            case INT -> "int";
            case BYTE -> "byte";
            case ARRAY -> render(((javax.lang.model.type.ArrayType) t).getComponentType()) + "[]";
            case DECLARED -> {
                var d = (javax.lang.model.type.DeclaredType) t;
                var chain = new java.util.ArrayList<String>();
                Element cur = d.asElement();
                while (cur instanceof TypeElement te) {
                    chain.add(0, te.getSimpleName().toString());
                    cur = te.getEnclosingElement();
                }
                String text = String.join(".", chain);
                if (!d.getTypeArguments().isEmpty()) {
                    var args = new java.util.ArrayList<String>();
                    for (var a : d.getTypeArguments()) args.add(render(a));
                    text += "<" + String.join(", ", args) + ">";
                }
                yield text;
            }
            default -> t.toString();
        };
    }

    /** The pinned compiler, located once; null after reporting why not (JSC1401). */
    private AikenCompiler compiler() {
        if (!located) {
            located = true;
            try {
                compiler = AikenCompiler.locate(compilerPath == null ? null : Path.of(compilerPath));
            } catch (AikenException e) {
                compilerError = e;
            }
        }
        return compiler;
    }

    private AikenBindingReader.Binding binding(ContractIR ir, TypeElement type) {
        OnchainBindings.Mark mark = OnchainBindings.read(type);
        String problem = mark.problem();
        if (problem != null) throw new AikenException(BINDING, "the @OnchainBinding of " + fqcn(ir) + " " + problem);
        String sha = mark.sha256();
        if (emitted == null) {
            throw new AikenException(BINDING, fqcn(ir) + " is marked for the Aiken backend, but the processor has no binding directory"
                    + " (-A" + OPT_EMITTED + "=<generateJsc's Aiken output>)");
        }
        Path file = emitted.resolve(AikenBindingReader.path(fqcn(ir)));
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            throw new AikenException(BINDING, "no binding file for " + fqcn(ir) + " (" + file + "); run generateJsc with onchain = aiken");
        }
        String actual = AikenBindingReader.sha256(bytes);
        if (!actual.equals(sha)) {
            throw new AikenException(BINDING, "the binding file " + file + " (sha256 " + actual + ") is not the one the generated Java of "
                    + fqcn(ir) + " was written with (" + sha + "): stale output of an earlier generateJsc; regenerate");
        }
        try {
            return AikenBindingReader.parse(bytes);
        } catch (IllegalArgumentException e) {
            throw new AikenException(BINDING, "the binding file " + file + ": " + e.getMessage());
        }
    }

    /** The dsl-emitted modules of {@code b}, checked against the hashes the binding records. */
    private Map<String, byte[]> libFiles(AikenBindingReader.Binding b) {
        var out = new java.util.TreeMap<String, byte[]>();
        for (String p : List.of(b.typesPath(), b.transitionsPath())) {
            Path file = emitted.resolve(p);
            byte[] bytes;
            try {
                bytes = Files.readAllBytes(file);
            } catch (IOException e) {
                throw new AikenException(BINDING, "no Aiken module " + file + " for " + b.contract() + "; run generateJsc with onchain = aiken");
            }
            String want = b.files().get(p.substring(p.lastIndexOf('/') + 1));
            // Both hashes are required (the reader refuses a binding without them; review C4): never skip the comparison.
            if (want == null || !want.equals(AikenBindingReader.sha256(bytes))) {
                throw new AikenException(BINDING, "the Aiken module " + file + " is not the one the binding of " + b.contract()
                        + " was written with: stale output; regenerate");
            }
            out.put(p, bytes);
        }
        return out;
    }

    /**
     * The last round: one Aiken project for every queued contract, built with the pinned compiler; each script's hand-off
     * file and build record written into {@code CLASS_OUTPUT}, after the static wire check. Nothing is built after an
     * error.
     */
    /**
     * ADR-0026 D6 (#230 r6, item 1): the one place that decides the build round. Called at the start of every round: the
     * marked contracts queued in a round are built at the start of the next one (in the last round only if there is no
     * other), so the pin {@code <Holder>Aiken.SCRIPT_HASH} written with the scripts is a source javac still compiles, in
     * a round of its own (a source created in the last round draws a javac warning). A marked contract that appears after
     * the build is refused ({@link #prepare}).
     */
    void round(boolean processingOver, boolean errorRaised) {
        rounds++;
        if (built || queue.isEmpty()) return;
        if (processingOver || queuedRound < rounds) {
            built = true;
            finish(errorRaised);
        }
    }

    private void finish(boolean errorRaised) {
        if (queue.isEmpty() || failed || errorRaised) return;
        Element at = queue.get(0).origin();
        Path dir = null;
        boolean ok = false;
        try {
            var builder = AikenProject.builder("joust/contracts");
            for (Queued q : queue) {
                builder.files(q.libFiles());
                builder.file(q.validator().path(), q.validator().source());
            }
            AikenProject project = builder.build();
            dir = projectDir();
            if (dir == null) return;
            // #230 review round 4 (D7): every build is `-t compact`, which keeps the `fail @"key"` messages of the
            // transitions' requires (JuLC keeps them in every build) and traces nothing for a failing expect; only the
            // traced build's validator names its checks (debug.check), as only JuLC's traced validator does.
            var level = AikenCompiler.TraceLevel.COMPACT;
            Queued first = queue.get(0);
            AikenBuild.Result r = AikenBuild.build(compiler, project, dir, first.validator().blueprintName(), first.holder(), level);
            for (Queued q : queue) {
                at = q.origin();
                var v = r.blueprint().validator(q.validator().blueprintName());
                var handOff = ScriptHandOff.of(q.holder(), v);
                var rec = r.record();
                var record = new BuildRecord(rec.compilerVersion(), rec.compilerSha256(), rec.stdlibVersion(), rec.stdlibTreeHash(),
                        rec.joustVersion(), rec.supportTreeHash(), rec.traceLevel(), v.hash());
                try {
                    AikenWireCheck.check(r.blueprint(), q.validator().blueprintName(), q.description(), q.binding(),
                            q.validator().lifecycle(), q.validator().calls(), q.validator().types());
                } catch (AikenException e) {
                    error(q.origin(), e.code(), message(e) + " (project kept in " + dir + ")");
                    continue;
                } catch (IllegalStateException e) {
                    // A failure before the cleanup decision (review C16): the project named here is kept.
                    failed = true;
                    env.getMessager().printMessage(Diagnostic.Kind.ERROR, e.getMessage() + " (project kept in " + dir + ")", q.origin());
                    continue;
                }
                for (String p : handOff.resourcePaths()) resource(p, handOff.json(), q.origin());
                resource(BuildRecord.resourcePath(q.ir().packageName(), q.ir().name()), record.json(), q.origin());
                if (pin(q.holder(), v.hash(), q.origin())) describe(q, v.hash());
            }
            ok = !failed;
        } catch (AikenException e) {
            error(at, e.code(), message(e) + (dir == null ? "" : " (project kept in " + dir + ")"));
        } catch (RuntimeException e) {
            failed = true;
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, "JOUST could not build the Aiken validators: " + e
                    + (dir == null ? "" : " (project kept in " + dir + ")"), at);
        } finally {
            // The processor's own temporary project is removed after a successful build (review V7); a -A work directory is
            // kept, and so is a temporary one after a failure (ADR-0026 D5: it is what to look at).
            if (ok && work == null && dir != null) deleteQuietly(dir.getParent());
        }
    }

    /**
     * A fresh directory for this build's project (reviews C3, C13): under {@code <work>}, {@code project-<random>}, created
     * exclusively (never an existing directory, never through a symbolic link), so nothing this run did not create is
     * ever deleted or overwritten; it is kept, and named in a note. Without a work option, a fresh temporary directory
     * (removed after a successful build). Null after reporting a refusal.
     */
    private Path projectDir() {
        try {
            if (work == null) return Files.createTempDirectory("joust-aiken-").resolve("project");
            if (Files.isSymbolicLink(work) || (Files.exists(work) && !Files.isDirectory(work, LinkOption.NOFOLLOW_LINKS))) {
                error(queue.get(0).origin(), AikenException.BUILD, "-A" + OPT_WORK + "=" + work + " is not a directory (or is a symbolic"
                        + " link); JOUST builds only in a directory it can create its project in");
                return null;
            }
            Files.createDirectories(work);
            Path dir = Files.createTempDirectory(work, "project-");
            env.getMessager().printMessage(Diagnostic.Kind.NOTE, "JOUST: the Aiken project of this build is " + dir);
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }

    private static void deleteQuietly(Path dir) {
        try {
            if (dir != null && Files.exists(dir)) deleteTree(dir);
        } catch (IOException | UncheckedIOException e) {
            // A temporary directory left behind is harmless.
        }
    }

    /** The suffix of the pin class written beside a holder ({@code <Holder>Aiken}); the runtime reads the same name. */
    public static final String PIN_SUFFIX = "Aiken";

    /**
     * The pin of {@code holder}'s Aiken script (#230 r6, item 1): {@code <holder>Aiken.SCRIPT_HASH}, the unapplied script's
     * hash, written in the same step as the script. The runtime loads an Aiken contract's script only when the pin,
     * beside the holder, names the hash of the script it read.
     */
    private boolean pin(String holder, String hash, Element origin) {
        if (hash == null || !hash.matches("[0-9a-f]{56}")) {
            failed = true;
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, "JOUST: the Aiken build gave " + holder + " no script hash", origin);
            return false;
        }
        int dot = holder.lastIndexOf('.');
        String pkg = dot < 0 ? "" : holder.substring(0, dot), simple = holder.substring(dot + 1) + PIN_SUFFIX;
        try {
            var file = env.getFiler().createSourceFile(holder + PIN_SUFFIX, origin);
            try (Writer w = file.openWriter()) {
                if (!pkg.isEmpty()) w.write("package " + pkg + ";\n\n");
                w.write("/**\n * GENERATED by JOUST (ADR-0026 D3a): the hash of the Aiken script of {@link " + holder.substring(dot + 1)
                        + "}, written with it. The runtime\n * loads that contract's script only when its hash is this one (#230 r6).\n */\n"
                        + "public final class " + simple + " {\n    private " + simple + "() {\n    }\n\n"
                        + "    /** The unapplied script's hash. */\n    public static final String SCRIPT_HASH = \"" + hash + "\";\n}\n");
            }
        } catch (IOException e) {
            failed = true;
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, "JOUST could not write " + holder + PIN_SUFFIX + ": " + e, origin);
            return false;
        }
        return true;
    }

    /**
     * {@code q}'s description, written with its script (#230 final pass D38): {@code x-joust.onchain.scriptHash} is the
     * unapplied script's hash, which a runtime given the description and a script compares with that script's
     * ({@code DescribedContract}), so a description built by Aiken never runs with another backend's script.
     */
    private void describe(Queued q, String hash) {
        String json;
        try {
            json = DescriptionWriter.withScriptHash(q.description(), hash);
        } catch (RuntimeException e) {
            failed = true;
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, "JOUST could not describe " + q.ir().name() + ": " + e.getMessage(),
                    q.origin());
            return;
        }
        resource(JoustProcessor.descriptionPath(q.ir().packageName(), q.ir().name()), json, q.origin());
    }

    private void resource(String path, String text, Element origin) {
        try {
            var file = env.getFiler().createResource(StandardLocation.CLASS_OUTPUT, "", path, origin);
            try (Writer w = file.openWriter()) {
                w.write(text);
            }
        } catch (IOException e) {
            failed = true;
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, "JOUST could not write " + path + ": " + e.getMessage(), origin);
        }
    }

    private void error(Element at, String code, String message) {
        failed = true;
        env.getMessager().printMessage(Diagnostic.Kind.ERROR, "error[" + code + "]: " + message, at);
    }

    /** An AikenException's message without its leading code. */
    private static String message(AikenException e) {
        String m = e.getMessage();
        return m.startsWith(e.code() + ": ") ? m.substring(e.code().length() + 2) : m;
    }

    private static String fqcn(ContractIR ir) {
        return ir.packageName().isEmpty() ? ir.name() : ir.packageName() + "." + ir.name();
    }
}
