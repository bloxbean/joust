package org.julclang.state.processor;

import org.julclang.state.aiken.AikenBuild;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenProject;
import org.julclang.state.aiken.AikenResources;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.BlueprintSnapshot;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.aiken.ScriptHandOff;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.AikenWireCheck;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.Elements;
import java.util.HashMap;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The Aiken backend's per-contract steps, shared by both hosts (ADR-0026 D6): the annotation processor's last-round build
 * ({@link AikenBackend}) and the toolchain's two phases ({@code AikenToolchain}). The same code turns a marked contract
 * and its binding into the Aiken validator ({@link #prepare}), assembles the project ({@link #project}), and turns the
 * compiled blueprint into the script hand-off and the build record ({@link #attach}), so the two hosts' artefacts can
 * differ only through their inputs.
 * <p>
 * Never reachable from the toolchain's Web Image (Q5: no Aiken in the browser): {@link JoustGenerators} does not name this
 * class, and the image aborts if any of it becomes reachable.
 */
public final class AikenContracts {

    private AikenContracts() {
    }

    /**
     * The provenance line julc-state-dsl writes into a generated contract's Javadoc ({@code GENERATED from X.jsc by
     * julc-state-dsl}). Defence in depth only (ADR-0026 r9): it can only refuse, never select or authorise a backend;
     * {@code @OnchainBinding} alone does that ({@link OnchainBindings}).
     */
    private static final java.util.regex.Pattern DSL_PROVENANCE = java.util.regex.Pattern.compile("GENERATED from \\S+\\.jsc by julc-state-dsl");

    /** Whether the Javadoc {@code doc} carries the dsl's provenance line (exact text; refuse-only). */
    public static boolean dslGenerated(String doc) {
        return doc != null && DSL_PROVENANCE.matcher(doc).find();
    }

    /**
     * The rule both hosts apply, under {@code onchain = aiken}, to a contract whose Aiken lowering is not part of the
     * build (ADR-0026 I7: nothing falls back to JuLC; reviews C5/V8 on #238, C1/R3 on #242): a contract annotated
     * {@code @OnchainBinding} (well formed or not), or whose Javadoc carries the dsl's provenance line, is refused
     * (JSC1405). Only hand-written Java builds with JuLC. The processor finds a marked contract's binding in its emitted
     * directory and prepares it instead; the toolchain has no such directory, so there a marked {@code .java} file is
     * refused too.
     *
     * @param type the contract (its mark is read through javac's model)
     * @param doc  the contract's Javadoc ({@code Elements.getDocComment}), for the provenance line
     */
    public static void refuseUnlowered(TypeElement type, String doc) {
        String fqcn = type.getQualifiedName().toString();
        if (OnchainBindings.read(type).present()) {
            throw new AikenException(AikenBackend.BINDING, fqcn + " is annotated @OnchainBinding, but its binding and modules are not part"
                    + " of this build: give its .jsc file (the build lowers it for Aiken), never the generated Java");
        }
        if (dslGenerated(doc)) {
            throw new AikenException(AikenBackend.BINDING, fqcn + " was generated from a .jsc file without @OnchainBinding, but this build"
                    + " chose onchain = aiken: its Java is stale output of generateJsc with onchain = julc; give its .jsc file, or"
                    + " regenerate it with onchain = aiken");
        }
    }

    /**
     * A marked contract ready for the Aiken build: its generated sources (the holder, the client, the description), the
     * binding and the dsl's modules, and the Aiken validator generated from the State IR.
     *
     * Made by {@link #generate} (package-private constructor: review C25 on #242), immutable: the modules are copied in and
     * out. {@code holder} is the binary name of the holder class (the hand-off file belongs to it); {@code libFiles} are the
     * dsl-emitted modules ({@code lib/<module>/types.ak}, {@code transitions.ak}), checked against the binding's hashes.
     */
    public static final class Prepared {
        private final String packageName;
        private final String name;
        private final String holder;
        private final JoustGenerators.Generated generated;
        private final AikenBindingReader.Binding binding;
        private final Map<String, byte[]> libFiles;
        private final AikenValidatorGenerator.Output validator;
        private boolean traced;

        Prepared(String packageName, String name, String holder, JoustGenerators.Generated generated, AikenBindingReader.Binding binding,
                 Map<String, byte[]> libFiles, AikenValidatorGenerator.Output validator) {
            this.packageName = packageName;
            this.name = name;
            this.holder = holder;
            this.generated = generated;
            this.binding = binding;
            this.libFiles = copy(libFiles);
            this.validator = validator;
        }

        public String packageName() {
            return packageName;
        }

        public String name() {
            return name;
        }

        public String holder() {
            return holder;
        }

        public JoustGenerators.Generated generated() {
            return generated;
        }

        public AikenBindingReader.Binding binding() {
            return binding;
        }

        /** The modules (a copy). */
        public Map<String, byte[]> libFiles() {
            return copy(libFiles);
        }

        public AikenValidatorGenerator.Output validator() {
            return validator;
        }

        public String fqcn() {
            return ContractKey.of(packageName, name);
        }

        /** Whether this is the traced build ({@code joust.traces}): its size is reported, not bounded (#262 C305). */
        public boolean traced() {
            return traced;
        }

        private static Map<String, byte[]> copy(Map<String, byte[]> m) {
            var out = new TreeMap<String, byte[]>();
            if (m != null) m.forEach((k, v) -> out.put(k, v == null ? null : v.clone()));
            return out;
        }
    }

    /**
     * The hand-off file and the build record of one contract, the resource path each is written to, and the contract's
     * final description (#230 final pass D38, D51). Made only by {@link #attach}, from one verified attachment (review
     * C53 on #242): bound privately to the very {@link Prepared} it was attached for, whose description it carries with
     * this script's hash ({@link #description}); nothing else can pair a description with another contract's script.
     */
    public static final class Attached {
        private final Prepared prepared;
        private final ScriptHandOff handOff;
        private final BuildRecord record;
        private final String recordPath;
        private final String description;
        private String sizeWarning;

        private Attached(Prepared prepared, ScriptHandOff handOff, BuildRecord record, String recordPath, String description) {
            this.prepared = prepared;
            this.handOff = handOff;
            this.record = record;
            this.recordPath = recordPath;
            this.description = description;
        }

        public ScriptHandOff handOff() {
            return handOff;
        }

        public BuildRecord record() {
            return record;
        }

        /**
         * #262 C305: the traced build's JSC9015 text when its script is over the runtime's limit, else null. The default
         * build is the deployable one and is refused there (JSC1400); a traced build is for evaluation and is reported, as a
         * JuLC script over the limit is (the runtime refuses to deploy either).
         */
        public String sizeWarning() {
            return sizeWarning;
        }

        public String recordPath() {
            return recordPath;
        }

        /** The resources to write ({@code META-INF/plutus/…plutus.json} and the build record), path to text. */
        public Map<String, String> resources() {
            return resources(java.util.Set.of());
        }

        /**
         * #262 C311: {@link #resources()}, without the simple-name alias ({@code META-INF/plutus/<Simple>.plutus.json}) when
         * {@code ambiguous} holds this holder's simple name ({@link #ambiguousSimpleNames}: another holder of the build has
         * it). The qualified copy is always written; the alias, which the runtime reads, only when it names one script. A
         * runtime load of either holder then refuses (two classes of one simple name, no alias) rather than taking the other
         * contract's script.
         */
        public Map<String, String> resources(java.util.Set<String> ambiguous) {
            var out = new TreeMap<String, String>();
            String qualified = handOff.resourcePaths().get(0);
            for (String p : handOff.resourcePaths()) {
                if (!p.equals(qualified) && ambiguous.contains(handOff.simpleName())) continue;
                out.put(p, handOff.json());
            }
            out.put(recordPath, record.json());
            return out;
        }

        /** The pin class's qualified name, {@code <holder>Aiken} ({@link #pinSource}). */
        public String pinClass() {
            return handOff.validatorClass() + PIN_SUFFIX;
        }

        /**
         * The pin of this script (#230 r6, item 1): the source of {@code <holder>Aiken}, whose {@code SCRIPT_HASH} is the
         * unapplied script's hash, written in the same step as the script by every host (the processor's Filer, the
         * toolchain's sources). The runtime loads an Aiken contract's script only when the pin beside its holder names the
         * hash of the script it read.
         */
        public String pinSource() {
            return AikenContracts.pinSource(handOff.validatorClass(), handOff.scriptHash());
        }
    }

    /**
     * {@code p}'s description with the hash of the script {@code a} attached (#230 final pass D38): {@code
     * x-joust.onchain.scriptHash}, which a runtime given the description and a script compares with that script's. Every
     * host writes this one (the processor's Filer, the toolchain's result). It is the description {@link #attach} wrote
     * for that very attachment, and {@code a} must have been attached for this very {@code p} (review C53 on #242: the
     * same instance; an equal name, even an equal contract of another build, is refused with JSC1404).
     */
    /**
     * #262 C311: the simple names two or more of {@code contracts}' holders share (the validator classes' simple names,
     * which name the runtime's script resource): their aliases are not written ({@link Attached#resources(java.util.Set)}).
     */
    public static java.util.Set<String> ambiguousSimpleNames(java.util.Collection<Prepared> contracts) {
        var seen = new java.util.HashSet<String>();
        var twice = new java.util.TreeSet<String>();
        for (Prepared p : contracts) {
            String h = p.holder();
            String simple = h.substring(h.lastIndexOf('.') + 1);
            simple = simple.substring(simple.lastIndexOf('$') + 1);
            if (!seen.add(simple)) twice.add(simple);
        }
        return twice;
    }

    public static String description(Prepared p, Attached a) {
        if (p == null || a == null || a.prepared != p) {
            throw new AikenException(AikenException.BUILD, "the attachment is not " + (p == null ? "this contract" : p.fqcn())
                    + "'s: a description takes the hash of the script attached for that very contract (AikenContracts.attach)");
        }
        return a.description;
    }

    /** The suffix of the pin class written beside a holder ({@code <Holder>Aiken}); the runtime reads the same name. */
    public static final String PIN_SUFFIX = "Aiken";

    /** The source of {@code holder}'s pin class for the script hash {@code hash} (56 lower-case hex characters, else ISE). */
    static String pinSource(String holder, String hash) {
        if (hash == null || !hash.matches("[0-9a-f]{56}")) throw new IllegalStateException("the Aiken build gave " + holder + " no script hash");
        int dot = holder.lastIndexOf('.');
        String pkg = dot < 0 ? "" : holder.substring(0, dot), simple = holder.substring(dot + 1) + PIN_SUFFIX;
        return (pkg.isEmpty() ? "" : "package " + pkg + ";\n\n")
                + "/**\n * GENERATED by JOUST (ADR-0026 D3a): the hash of the Aiken script of {@link " + holder.substring(dot + 1)
                + "}, written with it. The runtime\n * loads that contract's script only when its hash is this one (#230 r6).\n */\n"
                + "public final class " + simple + " {\n    private " + simple + "() {\n    }\n\n"
                + "    /** The unapplied script's hash. */\n    public static final String SCRIPT_HASH = \"" + hash + "\";\n}\n";
    }

    /**
     * A binding proven to belong to one attributed contract (review C13 on #242): its bytes are the ones whose SHA-256 the
     * contract's own @OnchainBinding carries, and it names that contract. Only {@link #verifyBinding} makes one, so the
     * shared steps ({@link #generate}, {@link #prepare}) cannot be given a binding (and its matching modules) of another
     * version of the contract's Java.
     */
    public static final class VerifiedBinding {
        private final AikenBindingReader.Binding binding;
        private final String fqcn;
        private final String sha256;

        private VerifiedBinding(AikenBindingReader.Binding binding, String fqcn, String sha256) {
            this.binding = binding;
            this.fqcn = fqcn;
            this.sha256 = sha256;
        }

        public AikenBindingReader.Binding binding() {
            return binding;
        }

        /** The contract it was verified against. */
        public String fqcn() {
            return fqcn;
        }

        /** The SHA-256 of its bytes, which the contract's @OnchainBinding carries. */
        public String sha256() {
            return sha256;
        }
    }

    /**
     * Verifies {@code bytes} (a binding file, read from {@code where}) against {@code type}'s own {@code @OnchainBinding}
     * (read through javac's model, {@link OnchainBindings}): the contract carries exactly one well-formed mark, its SHA-256 is that
     * of {@code bytes}, and the binding names the contract (the processor's check, now in the shared steps; review C13 on
     * #242). JSC1405 otherwise.
     */
    public static VerifiedBinding verifyBinding(ProcessingEnvironment env, TypeElement type, byte[] bytes, String where) {
        String fqcn = type.getQualifiedName().toString();
        // One snapshot of the caller's bytes, hashed and parsed (review C21 on #242): a caller cannot change them in between.
        byte[] own = bytes == null ? null : bytes.clone();
        OnchainBindings.Mark mark = OnchainBindings.read(type);
        if (!mark.present()) {
            throw new AikenException(AikenBackend.BINDING, fqcn + " is not annotated @OnchainBinding: a binding (" + where + ") is for a"
                    + " contract lowered for the Aiken backend only");
        }
        if (mark.problem() != null) {
            throw new AikenException(AikenBackend.BINDING, "the @OnchainBinding of " + fqcn + " " + mark.problem() + "; regenerate it");
        }
        String sha = mark.sha256();
        if (own == null) {
            throw new AikenException(AikenBackend.BINDING, "no binding file for " + fqcn + " (" + where + "); run generateJsc with onchain = aiken");
        }
        AikenBindingReader.Binding b = binding(own, sha, fqcn, where);
        if (!fqcn.equals(b.contract())) {
            throw new AikenException(AikenBackend.BINDING, "the binding file " + where + " is for " + b.contract() + ", not " + fqcn);
        }
        return new VerifiedBinding(b, fqcn, sha);
    }

    /** Refuses (JSC1405) a verified binding that is not {@code type}'s as it is annotated now. */
    private static void checkVerified(VerifiedBinding vb, ProcessingEnvironment env, TypeElement type) {
        String fqcn = type.getQualifiedName().toString();
        if (vb == null) throw new AikenException(AikenBackend.BINDING, "no binding for " + fqcn + "; run generateJsc with onchain = aiken");
        OnchainBindings.Mark mark = OnchainBindings.read(type);
        if (!vb.fqcn().equals(fqcn) || mark.problem() != null || !vb.sha256().equals(mark.sha256())) {
            throw new AikenException(AikenBackend.BINDING, "the binding of " + vb.fqcn() + " (sha256 " + vb.sha256() + ") is not the one " + fqcn
                    + "'s @OnchainBinding names; regenerate");
        }
    }

    /**
     * Reads {@code type} (a contract annotated {@code @OnchainBinding}) and prepares it: the holder, client and
     * description ({@link JoustGenerators#generateAiken}), then {@link #prepare}. Empty when the reader reported errors.
     * Refusals are {@link AikenException}s (JSC1400, JSC1402, JSC1405); an {@link IllegalStateException} is an internal
     * error. {@code binding} must be {@code type}'s ({@link #verifyBinding}), as it is annotated now.
     */
    public static Optional<Prepared> generate(ProcessingEnvironment env, TypeElement type, JoustGenerators.Options options,
                                              VerifiedBinding binding, Map<String, byte[]> libFiles) {
        checkVerified(binding, env, type);
        var ir = new ContractReader(env).read(type);
        if (ir.isEmpty()) return Optional.empty();
        var g = JoustGenerators.generateAiken(ir.get(), type, env, options);
        return Optional.of(prepare(ir.get(), type, env, g, binding, libFiles, options.traces()));
    }

    /**
     * Classifies {@code ir} (JSC1400 for a feature or check with no Aiken twin), checks the binding against the State IR,
     * the contract's record components (the imported contracts' types too), the reads' imported classes, the dsl's
     * modules against the binding's hashes ({@link #checkModules}: both present, nothing else, each the one the binding
     * was written with), the types module's declarations and the types the contract reaches; then generates the Aiken
     * validator with the check list {@link ValidatorGenerator} records. Every check runs here, whatever the host: none can
     * be skipped by what a host passes (review C4/R4 on #242); a host that could not read the modules reports why and
     * never calls this.
     */
    static Prepared prepare(ContractIR ir, TypeElement type, ProcessingEnvironment env, JoustGenerators.Generated g,
                            VerifiedBinding verified, Map<String, byte[]> libFiles, boolean traces) {
        checkVerified(verified, env, type);
        Elements elements = env.getElementUtils();
        AikenBindingReader.Binding binding = verified.binding();
        // An unsupported feature is the user's diagnostic (JSC1400), before the binding is compared with the State IR.
        AikenValidatorGenerator.classify(ir);
        AikenBindingReader.verify(binding, ir);
        Map<String, byte[]> modules = checkModules(binding, libFiles);
        var foreign = new HashMap<String, TypeElement>();
        for (var f : binding.foreign()) {
            // The binding names an imported contract by its simple name: two of one name (in different packages) would be
            // told apart by nothing (review F3 on #238 r2), so they are refused.
            if (foreign.containsKey(f.contract())) {
                throw new AikenException(AikenValidatorGenerator.UNSUPPORTED, "two imported contracts named " + f.contract()
                        + " are not supported by the Aiken backend yet; rename one, or build with onchain = julc");
            }
            TypeElement fe = elements.getTypeElement(f.fqcn());
            // An unresolved imported contract is an error, never skipped (review C4 on #238): its state's fields are checked
            // against its record below.
            if (fe == null || !fe.getSimpleName().contentEquals(f.contract())) {
                throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + binding.contract()
                        + " imports " + f.contract() + " as " + f.fqcn() + ", which this build does not have");
            }
            foreign.put(f.contract(), fe);
        }
        // M4: the .jsc libraries the contract imports, by their classes (their types are written into its types module under
        // their own names). Each must resolve to exactly the class the binding names; two of one simple name are refused.
        var libraries = new HashMap<String, TypeElement>();
        for (var l : binding.libraries()) {
            TypeElement le = elements.getTypeElement(l.fqcn());
            String simple = l.fqcn().substring(l.fqcn().lastIndexOf('.') + 1);
            if (le == null || !le.getSimpleName().contentEquals(simple)) {
                throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + binding.contract()
                        + " imports the .jsc library " + l.fqcn() + ", which this build does not have");
            }
            if (libraries.containsKey(simple) || foreign.containsKey(simple) || type.getSimpleName().contentEquals(simple)) {
                throw new AikenException(AikenValidatorGenerator.UNSUPPORTED, "two classes named " + simple + " among a contract, its"
                        + " imported contracts and its .jsc libraries are not supported by the Aiken backend; rename one, or build with"
                        + " onchain = julc");
            }
            libraries.put(simple, le);
        }
        readsAreTheBindings(binding, ir, type);
        AikenBindingReader.verifyFields(binding, ir, java -> {
            String head = java.contains(".") ? java.substring(0, java.indexOf('.')) : java;
            TypeElement holder = foreign.containsKey(head) ? foreign.get(head) : libraries.getOrDefault(head, type);
            return components(holder, java);
        });
        // The binding's fields against the types module's declarations (review V2 on #238), always (review C4/R4 on #242).
        String typesAk = new String(modules.get(binding.typesPath()), java.nio.charset.StandardCharsets.UTF_8);
        AikenBindingReader.verifyDeclarations(binding, typesAk);
        AikenBindingReader.verifyStructure(binding, ir, reached(binding, ir, type, foreign.values(), libraries.values()), typesAk);
        AikenBindingReader.verifyModule(binding, typesAk);
        var out = AikenValidatorGenerator.generate(ir, binding, ValidatorGenerator.recorded(ir), traces);
        String holder = ContractKey.of(ir.packageName(), ir.validatorName());
        var prepared = new Prepared(ir.packageName(), ir.name(), holder, g, binding, modules, out);
        prepared.traced = traces;
        return prepared;
    }

    /**
     * The dsl's modules of {@code binding}, refused (JSC1405) unless {@code libFiles} holds exactly its types and
     * transitions modules ({@link AikenBindingReader#MODULE_FILES}, at the binding's paths), each with the SHA-256 the
     * binding records ({@link #checkModule}). A null map, a missing module, another file (which the project would
     * otherwise take, beside or over the support library) or a stale module is refused: fail closed (review C4/R4 on
     * #242). Returns an immutable copy, the bytes that were checked.
     */
    public static Map<String, byte[]> checkModules(AikenBindingReader.Binding binding, Map<String, byte[]> libFiles) {
        if (libFiles == null) {
            throw new AikenException(AikenBackend.BINDING, "no Aiken modules for " + binding.contract() + "; run generateJsc with onchain = aiken");
        }
        var want = new java.util.TreeSet<>(List.of(binding.typesPath(), binding.transitionsPath()));
        if (want.size() != AikenBindingReader.MODULE_FILES.size()) {
            throw new IllegalStateException("JOUST internal error (ADR-0026 D3a): the binding of " + binding.contract() + " names one path"
                    + " for both of its modules");
        }
        if (!new java.util.TreeSet<>(libFiles.keySet()).equals(want)) {
            var missing = new java.util.TreeSet<>(want);
            missing.removeAll(libFiles.keySet());
            var extra = new java.util.TreeSet<>(libFiles.keySet());
            extra.removeAll(want);
            throw new AikenException(AikenBackend.BINDING, "the Aiken modules of " + binding.contract() + " are not the binding's"
                    + (missing.isEmpty() ? "" : ": no " + String.join(", ", missing))
                    + (extra.isEmpty() ? "" : ": other files " + String.join(", ", extra))
                    + "; run generateJsc with onchain = aiken");
        }
        var out = new TreeMap<String, byte[]>();
        for (String p : want) {
            byte[] bytes = libFiles.get(p);
            if (bytes == null) {
                throw new AikenException(AikenBackend.BINDING, "no Aiken module " + p + " for " + binding.contract() + "; run generateJsc"
                        + " with onchain = aiken");
            }
            bytes = bytes.clone();
            checkModule(binding, p, bytes, p);
            out.put(p, bytes);
        }
        return java.util.Collections.unmodifiableMap(out);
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
                                                      java.util.Collection<TypeElement> foreign, java.util.Collection<TypeElement> libraries) {
        var names = new java.util.HashSet<String>();
        for (var m : binding.methods()) names.add(m.method());
        for (var i : binding.invariants()) names.add(i.name());
        // The contract's state record is State in Aiken, whatever its Java name (the dsl's is State).
        TypeElement state = null;
        for (Element e : type.getEnclosedElements()) {
            if (e instanceof TypeElement te && render(te.asType()).equals(ir.stateType())) state = te;
        }
        if (state == null) throw AikenBindingReader.bug(binding, "has the state " + ir.stateType() + ", which is no member of " + type.getQualifiedName());
        var w = new Walk(binding, type, state, foreign, libraries, AikenBindingReader.generatedCtors(ir));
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
        /** M4: the .jsc libraries' classes, whose records and sealed interfaces keep their own names in Aiken. */
        private final java.util.Collection<TypeElement> libraries;
        final Map<String, AikenBindingReader.JavaType> out = new java.util.LinkedHashMap<>();
        final Map<String, String> texts = new java.util.LinkedHashMap<>();
        private final java.util.Set<String> visiting = new java.util.HashSet<>();
        /** The validator's redeemer constructor names, which a declared type of the same name gives way to (r28). */
        private final java.util.Set<String> generatedCtors;

        Walk(AikenBindingReader.Binding binding, TypeElement owner, TypeElement state, java.util.Collection<TypeElement> foreign,
             java.util.Collection<TypeElement> libraries, java.util.Set<String> generatedCtors) {
            this.binding = binding;
            this.generatedCtors = generatedCtors;
            this.owner = owner;
            this.state = state;
            this.foreign = foreign;
            this.libraries = libraries;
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
            if (outer.getQualifiedName().contentEquals(owner.getQualifiedName())) return AikenBindingReader.ownTypeName(simple, generatedCtors);
            for (TypeElement f : foreign) {
                if (outer.getQualifiedName().contentEquals(f.getQualifiedName())) return AikenBindingReader.foreignTypeName(f.getSimpleName().toString(), simple);
            }
            for (TypeElement l : libraries) {
                // #262 C315: a library type owns its name in every importer (the dsl's AikenNames.ownLibrary, I1's reader).
                if (outer.getQualifiedName().contentEquals(l.getQualifiedName())) return AikenBindingReader.ownLibraryTypeName(simple);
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

    /** Parses a binding file's bytes, refusing (JSC1405) one that is not the binding {@code sha256} names. */
    private static AikenBindingReader.Binding binding(byte[] bytes, String sha256, String fqcn, String where) {
        String actual = AikenBindingReader.sha256(bytes);
        if (!actual.equals(sha256)) {
            throw new AikenException(AikenBackend.BINDING, "the binding file " + where + " (sha256 " + actual + ") is not the one the generated"
                    + " Java of " + fqcn + " was written with (" + sha256 + "): stale output of an earlier generateJsc; regenerate");
        }
        try {
            return AikenBindingReader.parse(bytes);
        } catch (IllegalArgumentException e) {
            throw new AikenException(AikenBackend.BINDING, "the binding file " + where + ": " + e.getMessage());
        }
    }

    /**
     * Checks {@code bytes}, the dsl-emitted module at {@code path} ({@code lib/<module>/types.ak}), against the hash the
     * binding {@code b} records for it (JSC1405 when it differs).
     */
    public static void checkModule(AikenBindingReader.Binding b, String path, byte[] bytes, String where) {
        String want = b.files().get(path.substring(path.lastIndexOf('/') + 1));
        // Both hashes are required (the reader refuses a binding without them; review C4): never skip the comparison.
        if (want == null || !want.equals(AikenBindingReader.sha256(bytes))) {
            throw new AikenException(AikenBackend.BINDING, "the Aiken module " + where + " is not the one the binding of " + b.contract()
                    + " was written with: stale output; regenerate");
        }
    }

    /**
     * One Aiken project for a list of prepared contracts, bound to them (review C25 on #242): the contracts (as given:
     * identity counts), the project assembled from them, and the tree hash of its sources. Made only by {@link #project}.
     */
    public static final class Project {
        private final List<Prepared> contracts;
        private final AikenProject project;
        private final String treeHash;

        private Project(List<Prepared> contracts, AikenProject project) {
            this.contracts = contracts;   // project's own snapshot (List.copyOf), never the caller's list
            this.project = project;
            this.treeHash = AikenResources.treeHash(project.sources());
        }

        /** The contracts the project was assembled from (unmodifiable). */
        public List<Prepared> contracts() {
            return contracts;
        }

        /** The assembled project (immutable: its file maps are returned as copies). */
        public AikenProject aikenProject() {
            return project;
        }

        /** The tree hash of the project's own sources ({@link AikenProject#sources}). */
        public String treeHash() {
            return treeHash;
        }
    }

    /**
     * One compilation of a {@link Project} (reviews C20, C25, C31 on #242): the project, the tree hash of the sources the
     * compiler read (the project's), the trace level, the blueprint as read once ({@link BlueprintSnapshot}: bytes, their
     * SHA-256, parsed from those bytes) and the build record. Made only by {@link #compile} (the JVM's run) and
     * {@link #compiled} (a caller's checked report, the npm build); immutable, and nothing in it
     * is read from a directory later. {@link #attach} takes a contract and the compilation that built it, nothing else.
     */
    public static final class Compilation {
        private final Project project;
        private final String treeHash;
        private final AikenCompiler.TraceLevel traceLevel;
        private final BlueprintSnapshot blueprint;
        private final BuildRecord record;

        private Compilation(Project project, String treeHash, AikenCompiler.TraceLevel traceLevel, BlueprintSnapshot blueprint, BuildRecord record) {
            this.project = project;
            this.treeHash = treeHash;
            this.traceLevel = traceLevel;
            this.blueprint = blueprint;
            this.record = record;
        }

        public Project project() {
            return project;
        }

        /** The tree hash of the sources the compiler read: the project's. */
        public String treeHash() {
            return treeHash;
        }

        public AikenCompiler.TraceLevel traceLevel() {
            return traceLevel;
        }

        /** The SHA-256 of the blueprint's bytes, as read once after the build. */
        public String blueprintSha256() {
            return blueprint.sha256();
        }

        public BuildRecord record() {
            return record;
        }
    }

    /**
     * One Aiken project for {@code contracts}: their dsl modules and validators, with the support library and stdlib.
     * Each contract's modules are checked again against its binding ({@link #checkModules}): a {@link Prepared} built by
     * hand, not by {@link #prepare}, cannot bring a stale module, or a file of its own, into the project.
     */
    public static Project project(List<Prepared> contracts) {
        // One snapshot of the caller's list (review C52 on #242), observed once: the checks, the assembly and the project's
        // membership (which contracts attach may take) all read it, never the caller's list again.
        List<Prepared> snapshot = List.copyOf(contracts);
        if (snapshot.isEmpty()) throw new IllegalArgumentException("no contract to build an Aiken project of");
        var builder = AikenProject.builder("joust/contracts");
        for (Prepared p : snapshot) {
            builder.files(checkModules(p.binding(), p.libFiles()));
            builder.file(p.validator().path(), p.validator().source());
        }
        return new Project(snapshot, builder.build());
    }

    /**
     * Builds {@code project} with {@code compiler} at {@code level} in {@code dir} (absent or empty; the caller makes it
     * fresh): the project's sources are written there (the snapshot {@link Project#treeHash} hashed), its {@code lib/}
     * and {@code validators/} made read-only where POSIX allows, the compiler run ({@link AikenBuild#compile}: the pinned
     * version, Plutus, the stdlib and the support library checked), the blueprint read once ({@link BlueprintSnapshot}),
     * and the sources hashed again: they must be the project's, nothing changed or added under {@code lib/} or
     * {@code validators/}. The permissions are restored afterwards. Throws {@link AikenException} (JSC1403, JSC1404).
     * <p>
     * What a process of the same user changes in {@code dir} while the compiler runs, and restores before it returns, no
     * check after the build can see; a fresh, owner-only directory keeps other writers out.
     */
    public static Compilation compile(Project project, AikenCompiler compiler, Path dir, AikenCompiler.TraceLevel level) {
        return compile(project, compiler, dir, level, d -> { });
    }

    /** As above; {@code afterBuild} runs on {@code dir} after the compiler and before the checks (tests only). */
    static Compilation compile(Project project, AikenCompiler compiler, Path dir, AikenCompiler.TraceLevel level,
                               java.util.function.Consumer<Path> afterBuild) {
        if (!AikenResources.treeHash(project.aikenProject().sources()).equals(project.treeHash())) {
            throw new IllegalStateException("JOUST internal error (ADR-0026 D6): the Aiken project changed after it was hashed");
        }
        project.aikenProject().writeTo(dir);
        try {
            setReadOnly(dir, true);
            Prepared first = project.contracts().get(0);
            AikenBuild.Result r = AikenBuild.compile(compiler, dir, first.validator().blueprintName(), first.holder(), level);
            afterBuild.accept(dir);
            return finish(project, level, dir.toString(), treeHashIn(project, dir), r.snapshot(), r.record());
        } finally {
            setReadOnly(dir, false);
        }
    }

    /**
     * What a caller that ran the pinned compiler itself reports of one build of {@code project} (ADR-0026 D11 r24: the npm
     * build, which runs the compiler from JavaScript): the project's files as they were before the compiler ran
     * ({@code before}) and after ({@code after}), each by its path in the project directory ({@code where} names it in
     * messages); the blueprint's bytes as read once after the build; the version the compiler reported (already checked
     * against the pin, {@link org.julclang.state.aiken.AikenVersion#check}) and the SHA-256 of its binary.
     */
    public record CompilerRun(String where, Map<String, byte[]> before, Map<String, byte[]> after, byte[] blueprint,
                              String compilerVersion, String compilerSha256) {}

    /**
     * {@code project}'s compilation from what a caller that ran the pinned compiler reports ({@code run}), with the checks of
     * {@link #compile} (the shared {@link org.julclang.state.aiken.ProjectChecks}): the stdlib and the support library
     * before and after, the blueprint's compiler and Plutus versions, the project's sources after the build (they must be
     * the project's, nothing changed or added under {@code lib/} or {@code validators/}) and the trace level. Throws
     * {@link AikenException} (JSC1401, JSC1403, JSC1404). The caller is the build (trusted, ADR-0026 §2): what it reports
     * is checked as the JVM's own run is, not proven to come from a compiler.
     */
    public static Compilation compiled(Project project, AikenCompiler.TraceLevel level, CompilerRun run) {
        if (!AikenResources.treeHash(project.aikenProject().sources()).equals(project.treeHash())) {
            throw new IllegalStateException("JOUST internal error (ADR-0026 D6): the Aiken project changed after it was hashed");
        }
        Prepared first = project.contracts().get(0);
        // #254 C150: the sources the caller compiled are the project assembled, before the build as after it (finish).
        String before = treeHashOf(project, run.before());
        if (!before.equals(project.treeHash())) {
            throw new AikenException(AikenException.BUILD, "the Aiken project in " + run.where() + " is not the one assembled before its build"
                    + " (tree hash " + before + ", assembled " + project.treeHash() + ")");
        }
        String support = org.julclang.state.aiken.ProjectChecks.before(run.where(), run.before());
        org.julclang.state.aiken.BlueprintSnapshot snapshot;
        try {
            snapshot = org.julclang.state.aiken.BlueprintSnapshot.of(run.blueprint());
        } catch (IllegalArgumentException e) {
            throw new AikenException(AikenException.BUILD, "the blueprint aiken build wrote in " + run.where() + " is malformed: " + e.getMessage(), e);
        }
        var checked = org.julclang.state.aiken.ProjectChecks.after(run.where(), run.after(), support, snapshot, run.compilerVersion(),
                run.compilerSha256(), first.validator().blueprintName(), first.holder(), level);
        return finish(project, level, run.where(), treeHashOf(project, run.after()), checked.snapshot(), checked.record());
    }

    /**
     * The shared end of a build of {@code project} (the JVM's and a caller's): the sources after the build ({@code tree}, their
     * tree hash, null when unreadable) must be the project's, and the build record's trace level {@code level}.
     */
    private static Compilation finish(Project project, AikenCompiler.TraceLevel level, String where, String tree,
                                      org.julclang.state.aiken.BlueprintSnapshot snapshot, BuildRecord record) {
        if (tree == null || !tree.equals(project.treeHash())) {
            throw new AikenException(AikenException.BUILD, "the Aiken project in " + where + " is not the one assembled after its build"
                    + " (tree hash " + tree + ", assembled " + project.treeHash() + "): a file was changed or added while it was built");
        }
        if (!level.flag().equals(record.traceLevel())) {
            throw new AikenException(AikenException.BUILD, "the Aiken project was built at the trace level " + record.traceLevel()
                    + ", not " + level.flag());
        }
        // #254 C141: the blueprint names the project it was compiled from (aiken.toml's version, AikenProject.version):
        // one of another project, even with the same validators and wire types, is never attached.
        String version = snapshot.blueprint().projectVersion();
        if (!project.aikenProject().version().equals(version)) {
            throw new AikenException(AikenException.BUILD, "the blueprint in " + where + " was compiled from the project version " + version
                    + ", not this build's " + project.aikenProject().version() + ": it is another project's");
        }
        // #254 C161: and by its name (aiken.toml's name, the blueprint's preamble.title).
        String title = snapshot.blueprint().projectTitle();
        if (!project.aikenProject().name().equals(title)) {
            throw new AikenException(AikenException.BUILD, "the blueprint in " + where + " names the project " + title + ", not this build's "
                    + project.aikenProject().name() + ": it is another project's");
        }
        return new Compilation(project, tree, level, snapshot, record);
    }

    /**
     * The tree hash of the sources in {@code dir} at the paths of {@code project}, after its build: every source file of
     * the project as it is there now, and any other file under {@code lib/} and {@code validators/} (which the compiler
     * would have built too). Null when {@code dir} cannot be read.
     */
    private static String treeHashIn(Project project, Path dir) {
        var files = new TreeMap<String, byte[]>();
        try {
            for (String p : project.aikenProject().sources().keySet()) {
                Path f = dir.resolve(p);
                if (java.nio.file.Files.isRegularFile(f, java.nio.file.LinkOption.NOFOLLOW_LINKS)) files.put(p, java.nio.file.Files.readAllBytes(f));
            }
            for (String sub : List.of("lib", "validators")) {
                Path d = dir.resolve(sub);
                if (!java.nio.file.Files.isDirectory(d, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                AikenResources.readDir(d).forEach((p, b) -> files.putIfAbsent(sub + "/" + p, b));
            }
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
        return treeHashOf(project, files);
    }

    /**
     * The tree hash of the project's sources in {@code tree} (paths in the project directory): every source file of
     * {@code project} found there, and any other file under {@code lib/} and {@code validators/}.
     */
    static String treeHashOf(Project project, Map<String, byte[]> tree) {
        var files = new TreeMap<String, byte[]>();
        for (String p : project.aikenProject().sources().keySet()) {
            byte[] b = tree.get(p);
            if (b != null) files.put(p, b);
        }
        tree.forEach((p, b) -> {
            if (p.startsWith("lib/") || p.startsWith("validators/")) files.putIfAbsent(p, b);
        });
        return AikenResources.treeHash(files);
    }

    /** Makes {@code lib/} and {@code validators/} under {@code dir} read-only (or writable again), where POSIX allows it. */
    private static void setReadOnly(Path dir, boolean readOnly) {
        if (!java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) return;
        for (String sub : List.of("lib", "validators")) {
            Path root = dir.resolve(sub);
            if (!java.nio.file.Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
            try (var paths = java.nio.file.Files.walk(root)) {
                var all = paths.toList();
                // Writable again from the top down, read-only from the bottom up, so that every directory can be entered.
                for (Path p : readOnly ? all.reversed() : all) {
                    boolean d = java.nio.file.Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                    String perms = readOnly ? (d ? "r-x------" : "r--------") : (d ? "rwx------" : "rw-------");
                    java.nio.file.Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString(perms));
                }
            } catch (java.io.IOException e) {
                if (readOnly) throw new AikenException(AikenException.BUILD, "cannot make the Aiken sources in " + dir + " read-only: " + e.getMessage(), e);
            }
        }
    }

    /**
     * The hand-off file and the build record of {@code p} from {@code compilation}, the compilation of the project {@code p}
     * was assembled into (review C25 on #242: this very {@link Prepared}; otherwise JSC1404), after the static wire check
     * (I1, JSC1404).
     */
    public static Attached attach(Prepared p, Compilation compilation) {
        if (compilation == null) throw new AikenException(AikenException.BUILD, "nothing was compiled for " + p.fqcn());
        if (compilation.project().contracts().stream().noneMatch(q -> q == p)) {
            throw new AikenException(AikenException.BUILD, p.fqcn() + " is not one of the contracts this compilation built: compile the"
                    + " project it was assembled into (AikenContracts.project, then compile)");
        }
        if (!AikenResources.sha256Hex(compilation.blueprint.bytes()).equals(compilation.blueprint.sha256())) {
            throw new AikenException(AikenException.BUILD, "the compiled blueprint's bytes are not the ones read after the build");
        }
        return attachRaw(p, compilation.blueprint.blueprint(), compilation.record());
    }

    /** The pending hash entry of a description generated for Aiken ({@code DescriptionWriter.SCRIPT_HASH_PENDING}). */
    private static final java.util.regex.Pattern PENDING_SCRIPT_HASH = java.util.regex.Pattern.compile(",\\s*\"scriptHash\": "
            + java.util.regex.Pattern.quote("\"" + org.julclang.state.processor.gen.DescriptionWriter.SCRIPT_HASH_PENDING + "\""));

    /**
     * A description generated for Aiken before its script is built, with no script hash at all (ADR-0026 r13 D6, #230
     * D51): its pending entry removed, so the description of a contract whose script is not attached yet names no script,
     * and every runtime refuses it ({@code ScriptPairing}: an Aiken description with no hash). The toolchain's phase one
     * returns this one; {@link #description} is the final one. Refuses (ISE) a description without exactly one pending entry.
     */
    public static String withoutScriptHash(String description) {
        var m = PENDING_SCRIPT_HASH.matcher(description);
        if (!m.find()) throw new IllegalStateException("the description holds no pending script hash");
        int start = m.start(), end = m.end();
        if (m.find()) throw new IllegalStateException("the description holds more than one pending script hash");
        return description.substring(0, start) + description.substring(end);
    }

    /**
     * {@code description} with {@code hash} (56 lowercase hex digits) in place of its one pending script hash (#230 final
     * pass D38). Private (review C65 on #242): only {@link #attachRaw} substitutes a hash, the verified hand-off's, into
     * the description of the very contract it attached; no public method takes a pending description and a hash.
     */
    private static String withScriptHash(String description, String hash) {
        if (hash == null || !hash.matches("[0-9a-f]{56}")) throw new IllegalArgumentException("not a script hash: " + hash);
        // The pending token as the description writes it: a JSON string (the constant holds nothing JSON escapes).
        String pending = "\"" + org.julclang.state.processor.gen.DescriptionWriter.SCRIPT_HASH_PENDING + "\"";
        int at = description.indexOf(pending);
        if (at < 0 || description.indexOf(pending, at + 1) >= 0) {
            throw new IllegalStateException("the description does not hold exactly one pending script hash");
        }
        return description.substring(0, at) + "\"" + hash + "\"" + description.substring(at + pending.length());
    }

    /**
     * The hand-off file and the build record of {@code p} from {@code blueprint}, after the static wire check (I1,
     * JSC1404); {@code build} is the build's record (compiler, stdlib, support library, trace level), whose script hash is
     * replaced by the contract's. No check of where the blueprint came from: private, behind {@link #attach} only.
     */
    /** A bound in place of {@link ScriptHandOff#DEPLOY_LIMIT} on this thread, for tests of both sides of it (#262 C305). */
    public static final ThreadLocal<Integer> DEPLOY_LIMIT_FOR_TESTS = new ThreadLocal<>();

    /**
     * #262 C305 (ADR-0026 r28's measured limits): a script that the runtime could never deploy is refused before anything
     * is handed off, on both build paths (the processor's AikenBackend and the toolchain's phase two attach through here):
     * JSC1400 with its size and the bound, measured as StateContractHandle measures it ({@link ScriptHandOff#deployedBytes},
     * the script before its params are applied; the runtime checks the applied script again).
     */
    public static void deployable(String fqcn, int deployedBytes) {
        if (overLimit(deployedBytes)) {
            throw new AikenException(org.julclang.state.processor.gen.AikenValidatorGenerator.UNSUPPORTED, "the Aiken script of " + fqcn
                    + " is " + deployedBytes + " bytes as deployed (before its params are applied), over the runtime's " + limit()
                    + "-byte reference-script limit (a reference script must fit a 16 KB transaction); split the contract or drop a"
                    + " feature, or build with onchain = julc");
        }
    }

    private static int limit() {
        Integer test = DEPLOY_LIMIT_FOR_TESTS.get();
        return test != null ? test : ScriptHandOff.DEPLOY_LIMIT;
    }

    private static boolean overLimit(int deployedBytes) {
        return deployedBytes > limit();
    }

    private static Attached attachRaw(Prepared p, Blueprint blueprint, BuildRecord build) {
        String name = p.validator().blueprintName();
        Blueprint.Validator v;
        try {
            v = blueprint.validator(name);
        } catch (IllegalArgumentException e) {
            throw new AikenException(AikenException.BUILD, "the blueprint has no validator " + name + " for " + p.fqcn() + ": " + e.getMessage(), e);
        }
        AikenWireCheck.check(blueprint, name, p.generated().descriptionJson(), p.binding(), p.validator().lifecycle(), p.validator().calls(),
                p.validator().types(), p.validator().generatedCtors());
        // M4: the .jsc libraries the binding names, each with the SHA-256 of its file (coordinator, #242 C160's rule for sources).
        var libraries = new TreeMap<String, BuildRecord.Library>();
        for (var l : p.binding().libraries()) libraries.put(l.fqcn(), new BuildRecord.Library(l.source(), l.sha256()));
        var record = new BuildRecord(build.compilerVersion(), build.compilerSha256(), build.stdlibVersion(), build.stdlibTreeHash(),
                build.joustVersion(), build.supportTreeHash(), build.traceLevel(), v.hash(), libraries);
        ScriptHandOff handOff = ScriptHandOff.of(p.holder(), v);
        // The default build is refused over the limit; the traced build (evaluation only) is reported with JSC9015.
        boolean over = overLimit(handOff.deployedBytes());
        if (!p.traced()) deployable(p.fqcn(), handOff.deployedBytes());
        String description;
        try {
            // The final description (#230 final pass D38, D51; review C53): this contract's, with this verified script's
            // unapplied hash (the pin's), made here, in the one step that pairs the two.
            description = withScriptHash(p.generated().descriptionJson(), handOff.scriptHash());
        } catch (RuntimeException e) {
            throw new AikenException(AikenException.BUILD, "the description of " + p.fqcn() + " cannot take its script hash: " + e.getMessage(), e);
        }
        var attached = new Attached(p, handOff, record, BuildRecord.resourcePath(p.packageName(), p.name()), description);
        if (over) {
            attached.sizeWarning = p.name() + ": the traced Aiken script is " + handOff.deployedBytes() + " bytes as deployed (before its"
                    + " params are applied), over the runtime's " + limit() + "-byte reference-script limit: it builds for evaluation,"
                    + " but it can never be deployed (a reference script must fit a 16 KB transaction); a default build of this size is"
                    + " refused (JSC1400)";
        }
        return attached;
    }
}
