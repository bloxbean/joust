package org.julclang.state.processor;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.ValidatorGenerator;
import org.julclang.state.processor.ir.ContractIR;

import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Element;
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


    /** A contract to build in the last round: prepared ({@link AikenContracts#prepare}), and where to report. */
    private record Queued(AikenContracts.Prepared prepared, TypeElement origin) {}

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
     * An unmarked contract is refused (JSC1405) when a binding file for it is in the emitted directory (a stale binding),
     * or when the build chose {@code -Ajoust.onchain=aiken} and the contract was generated from a {@code .jsc} file (stale
     * Java of a julc generateJsc: nothing falls back to JuLC, I7; review C5/V8). Handwritten contracts build with JuLC.
     * The provenance rule is {@link AikenContracts#refuseUnlowered}, which the toolchain applies too.
     */
    void checkUnmarked(ContractIR ir, TypeElement type) {
        if ("aiken".equals(onchain)) {
            try {
                AikenContracts.refuseUnlowered(type, env.getElementUtils().getDocComment(type));
            } catch (AikenException e) {
                error(type, e.code(), message(e));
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
    boolean prepare(ContractIR ir, TypeElement type, JoustGenerators.Generated generated) {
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
        AikenContracts.VerifiedBinding binding = null;
        Map<String, byte[]> libs = null;
        try {
            binding = binding(ir, type);
            libs = libFiles(binding.binding());
        } catch (AikenException e) {
            error(type, e.code(), message(e));
            ok = false;
        }
        // Nothing to prepare without the binding and both checked modules: the refusal is reported above (review C4/R4 on
        // #242: AikenContracts.prepare never runs on a partial input).
        if (binding == null || libs == null) return false;
        AikenContracts.Prepared prepared;
        try {
            prepared = AikenContracts.prepare(ir, type, env, generated, binding, libs, traces);
        } catch (AikenException e) {
            error(type, e.code(), message(e));
            return false;
        } catch (IllegalStateException e) {
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, e.getMessage(), type);
            failed = true;
            return false;
        }
        String name = prepared.validator().name();
        TypeElement other = validatorNames.putIfAbsent(name, type);
        if (other != null && other != type) {
            error(type, AikenValidatorGenerator.UNSUPPORTED, "two contracts of this build have the Aiken validator name " + name
                    + " (" + other.getQualifiedName() + " and " + type.getQualifiedName() + "); rename one, or build with onchain = julc");
            return false;
        }
        if (!ok) return false;
        queue.add(new Queued(prepared, type));
        queuedRound = rounds;
        return true;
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

    private AikenContracts.VerifiedBinding binding(ContractIR ir, TypeElement type) {
        String problem = OnchainBindings.read(type).problem();
        if (problem != null) throw new AikenException(BINDING, "the @OnchainBinding of " + fqcn(ir) + " " + problem);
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
        // The shared check (review C13 on #242): the bytes are the ones the contract's own @OnchainBinding names.
        return AikenContracts.verifyBinding(env, type, bytes, file.toString());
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
            AikenContracts.checkModule(b, p, bytes, file.toString());
            out.put(p, bytes);
        }
        return AikenContracts.checkModules(b, out);
    }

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

    /**
     * The build round: one Aiken project for every queued contract, built with the pinned compiler; each script's hand-off
     * file, build record and pin written, after the static wire check. Nothing is built after an error.
     */
    private void finish(boolean errorRaised) {
        if (queue.isEmpty() || failed || errorRaised) return;
        Element at = queue.get(0).origin();
        Path dir = null;
        boolean ok = false;
        try {
            AikenContracts.Project project = AikenContracts.project(queue.stream().map(Queued::prepared).toList());
            dir = projectDir();
            if (dir == null) return;
            // #230 review round 4 (D7): every build is `-t compact`, which keeps the `fail @"key"` messages of the
            // transitions' requires (JuLC keeps them in every build) and traces nothing for a failing expect; only the
            // traced build's validator names its checks (debug.check), as only JuLC's traced validator does.
            var level = AikenCompiler.TraceLevel.COMPACT;
            // The shared compile (review C25 on #242): the project's snapshot in its fresh directory, the blueprint read once,
            // and attachment only to the contracts the compilation built.
            AikenContracts.Compilation compiled = AikenContracts.compile(project, compiler, dir, level);
            var ambiguous = AikenContracts.ambiguousSimpleNames(queue.stream().map(Queued::prepared).toList());
            for (Queued q : queue) {
                at = q.origin();
                AikenContracts.Attached attached;
                try {
                    attached = AikenContracts.attach(q.prepared(), compiled);
                } catch (AikenException e) {
                    error(q.origin(), e.code(), message(e) + " (project kept in " + dir + ")");
                    continue;
                } catch (IllegalStateException e) {
                    // A failure before the cleanup decision (review C16): the project named here is kept.
                    failed = true;
                    env.getMessager().printMessage(Diagnostic.Kind.ERROR, e.getMessage() + " (project kept in " + dir + ")", q.origin());
                    continue;
                }
                attached.resources(ambiguous).forEach((p, text) -> resource(p, text, q.origin()));
                if (attached.sizeWarning() != null) {
                    env.getMessager().printMessage(Diagnostic.Kind.WARNING, "warning[JSC9015]: " + attached.sizeWarning(), q.origin());
                }
                if (pin(attached, q.origin())) describe(q, attached);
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
    public static final String PIN_SUFFIX = AikenContracts.PIN_SUFFIX;

    /**
     * Writes the pin of {@code attached}'s script (#230 r6, item 1), {@code <holder>Aiken.SCRIPT_HASH}, as a source of
     * the next round: the shared {@link AikenContracts.Attached#pinSource}, which the toolchain hands off too.
     */
    private boolean pin(AikenContracts.Attached attached, Element origin) {
        String name = attached.pinClass();
        String hash = attached.handOff().scriptHash();
        if (hash == null || !hash.matches("[0-9a-f]{56}")) {
            failed = true;
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, "JOUST: the Aiken build gave " + attached.handOff().validatorClass()
                    + " no script hash", origin);
            return false;
        }
        try {
            String text = attached.pinSource();
            var file = env.getFiler().createSourceFile(name, origin);
            try (Writer w = file.openWriter()) {
                w.write(text);
            }
        } catch (IOException | IllegalStateException e) {
            failed = true;
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, "JOUST could not write " + name + ": " + e.getMessage(), origin);
            return false;
        }
        return true;
    }

    /**
     * {@code q}'s description, written with its script (#230 final pass D38): {@code x-joust.onchain.scriptHash} is the
     * unapplied script's hash, which a runtime given the description and a script compares with that script's
     * ({@code DescribedContract}), so a description built by Aiken never runs with another backend's script.
     */
    private void describe(Queued q, AikenContracts.Attached attached) {
        String json;
        try {
            json = AikenContracts.description(q.prepared(), attached);
        } catch (RuntimeException e) {
            failed = true;
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, "JOUST could not describe " + q.prepared().name() + ": " + e.getMessage(),
                    q.origin());
            return;
        }
        resource(JoustProcessor.descriptionPath(q.prepared().packageName(), q.prepared().name()), json, q.origin());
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
        return ContractKey.of(ir.packageName(), ir.name());
    }
}
