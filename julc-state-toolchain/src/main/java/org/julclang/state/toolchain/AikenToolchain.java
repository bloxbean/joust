package org.julclang.state.toolchain;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenProject;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.dsl.JscMain;
import org.julclang.state.dsl.v2.JavaLibraries;
import org.julclang.state.dsl.v2.JscModules;
import org.julclang.state.dsl.v2.JscV2;
import org.julclang.state.processor.AikenContracts;
import org.julclang.state.processor.ContractKey;
import org.julclang.state.processor.JoustGenerators;

import javax.lang.model.element.TypeElement;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The toolchain's two phases under the Aiken backend (ADR-0026 D6), on the JVM only. {@link #build} is phase one: the
 * toolchain's build ({@link Toolchain}) with every {@code .jsc} contract lowered for Aiken ({@code JscV2.lowerAiken}), the
 * holder, client, description and transition programs generated as the processor generates them, and the Aiken validator
 * generated from the State IR; the result has everything but the scripts ({@code scriptCborHex}, {@code scriptHash},
 * size and manifest empty), and the Aiken project. Its caller builds the project with the pinned compiler (D5) and calls
 * {@link #compile} and {@link #attachScripts}, phase two: the script hand-off files and build records the processor writes
 * ({@link AikenContracts#attach}, the same code), the scripts, their hashes and sizes, the size warning (D7) and the
 * ADR-0020 manifest over each attached script.
 * <p>
 * The ADR names these {@code Toolchain.build(files, options)} with {@code onchain = aiken} and
 * {@code Toolchain.attachScripts}. They live here so that the toolchain's Web Image, which reaches {@link Toolchain} only,
 * can never reach the Aiken backend (Q5: no Aiken compiler in a page); {@link Toolchain#build} refuses
 * {@code joust.onchain=aiken} and names this class. Plain Java contracts of the build keep JuLC's validator (the
 * processor's rule: only a contract lowered from {@code .jsc} under {@code aiken} is marked).
 */
public final class AikenToolchain {

    private AikenToolchain() {
    }

    /**
     * A contract whose script phase two attaches: what the processor queues, and its manifest over the script. Made only by
     * phase one; the prepared contract and the manifest writer stay inside this package (review C18 on #242).
     */
    public static final class Pending {
        private final String fqcn;
        private final String jscFile;
        private final AikenContracts.Prepared prepared;
        private final BiFunction<String, String, String> manifest;

        private Pending(String fqcn, String jscFile, AikenContracts.Prepared prepared, BiFunction<String, String, String> manifest) {
            this.fqcn = fqcn;
            this.jscFile = jscFile;
            this.prepared = prepared;
            this.manifest = manifest;
        }

        public String fqcn() {
            return fqcn;
        }

        public String jscFile() {
            return jscFile;
        }

        AikenContracts.Prepared prepared() {
            return prepared;
        }

        BiFunction<String, String, String> manifest() {
            return manifest;
        }
    }

    /**
     * Phase one's result: the toolchain's result (contracts built with Aiken have no script yet), the Aiken project of
     * every such contract (null when the build failed), the contracts pending a script, and whether the build asked for
     * traces ({@code joust.traces}: the project is then built {@code -t compact}). Made only by phase one, and immutable,
     * its result's collections included (review C18 on #242): the pending contracts are the ones that generated the
     * project, and a {@link Compiled} is bound to this very instance.
     */
    public static final class Built {
        private final Toolchain.Result result;
        private final AikenContracts.Project project;
        private final List<Pending> pending;
        private final boolean traces;
        private final String projectTreeHash;

        private Built(Toolchain.Result result, AikenContracts.Project project, List<Pending> pending, boolean traces) {
            this.result = immutable(result);
            this.project = project;
            this.pending = List.copyOf(pending);
            this.traces = traces;
            this.projectTreeHash = project == null ? null : project.treeHash();
        }

        public Toolchain.Result result() {
            return result;
        }

        /** The Aiken project (immutable: {@link AikenProject#sources} and {@link AikenProject#files} return copies). */
        public AikenProject project() {
            return project == null ? null : project.aikenProject();
        }

        /** The contracts pending a script (unmodifiable). */
        public List<Pending> pending() {
            return pending;
        }

        public boolean traces() {
            return traces;
        }

        public boolean ok() {
            return result.ok();
        }

        /**
         * The trace level the project is built with: {@code compact} in every build, as the processor builds it (#230 review
         * round 4, D7: the transitions' require keys are kept, as JuLC keeps them); a traced build ({@link #traces}) differs
         * in its generated validator, which names its checks (debug.check), and so in its project and script.
         */
        public AikenCompiler.TraceLevel traceLevel() {
            return AikenCompiler.TraceLevel.COMPACT;
        }

        /**
         * The tree hash of the project's own sources ({@link AikenProject#sources}: {@code aiken.toml}, the support library,
         * the dsl's modules, the validators), which phase two requires of the project its blueprint was built from (review
         * C8/R9 on #242); null without a project.
         */
        public String projectTreeHash() {
            return projectTreeHash;
        }
    }

    /** {@code r} with every collection, its contracts' and validators' included, unmodifiable. */
    static Toolchain.Result immutable(Toolchain.Result r) {
        var contracts = new ArrayList<Toolchain.Contract>();
        for (Toolchain.Contract c : r.contracts()) {
            contracts.add(new Toolchain.Contract(c.name(), c.packageName(), c.validatorName(), c.validatorSource(), c.scriptCborHex(),
                    c.scriptHash(), c.scriptSizeBytes(), c.descriptionJson(), c.transitionsSource(),
                    c.transitions() == null ? null : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(c.transitions())),
                    c.manifestJson()));
        }
        var validators = new ArrayList<Toolchain.Validator>();
        for (Toolchain.Validator v : r.validators()) {
            validators.add(new Toolchain.Validator(v.name(), v.packageName(), v.purpose(), v.scriptCborHex(), v.scriptHash(),
                    v.scriptSizeBytes(), v.params() == null ? null : unmodifiable(v.params())));
        }
        var generated = new ArrayList<Toolchain.Generated>();
        for (Toolchain.Generated g : r.generated()) {
            generated.add(new Toolchain.Generated(g.jscFile(), g.javaFile(), g.java(), g.sourceMapJson(), g.abiJson(), g.irJson(),
                    g.libraries() == null ? null : unmodifiable(g.libraries())));
        }
        return new Toolchain.Result(r.ok(), unmodifiable(contracts), unmodifiable(validators), unmodifiable(r.diagnostics()),
                unmodifiable(generated), r.libraries() == null ? null : unmodifiable(r.libraries()));
    }

    private static <T> List<T> unmodifiable(List<T> l) {
        return java.util.Collections.unmodifiableList(new ArrayList<>(l));
    }

    /**
     * Phase two's result: the toolchain's result with the scripts attached, and the resources the processor writes into
     * {@code CLASS_OUTPUT} for them (the hand-off files {@code META-INF/plutus/…plutus.json} and the build records
     * {@code META-INF/joust/onchain/<pkg>.<Name>.json}), path to text; and the sources to compile with them, path to text:
     * each script's pin {@code <pkg>/<Holder>Aiken.java} (#230 r6, item 1), written in the same step as the script, which
     * the runtime requires before it loads an Aiken contract's script (the processor writes the same pin, from the shared
     * {@link AikenContracts.Attached#pinSource}). A build with an error hands off neither.
     */
    public record Attached(Toolchain.Result result, Map<String, String> resources, Map<String, String> sources) {
        public Attached {
            result = immutable(result);
            resources = java.util.Collections.unmodifiableMap(new TreeMap<>(resources));
            sources = java.util.Collections.unmodifiableMap(new TreeMap<>(sources));
        }

        Attached(Toolchain.Result result) {
            this(result, Map.of(), Map.of());
        }
    }

    /**
     * Phase one over {@code files} (name to text: {@code .jsc}, {@code .java}, and each {@code .jsc} contract's committed
     * ABI manifest {@code <Contract>.abi.json} beside it) with JOUST's processor options. The manifests are checked as
     * Gradle's generateJsc checks them (ADR-0018 D12; review C14 on #242): a missing one is JSC0003, a different one
     * JSC0002, and the build then prepares nothing. Accepting a manifest is the build tool's step ({@code acceptJscAbi},
     * {@code joust build --accept-abi}), never this method's.
     */
    public static Built build(Map<String, String> files, Map<String, String> options) {
        return build(files, options, Map.of(), Map.of());
    }

    /** As above, with the build's Java library sources and npm packages ({@link Toolchain#build(Map, Map, Map, Map)}). */
    public static Built build(Map<String, String> files, Map<String, String> options, Map<String, String> javaLibrarySources,
                              Map<String, String> packages) {
        return build(files, options, javaLibrarySources, packages, true);
    }

    /**
     * Phase one for the npm build (ADR-0026 D11 r24, through {@link AikenEngine}): the committed ABI manifests are checked
     * by the npm build itself, before anything is written ({@code joust build}'s abiGate, the same gate as for its JuLC
     * builds, which {@code --accept-abi} answers), so none is given here and {@code .abi.json} entries are refused.
     */
    static Built buildForNpm(Map<String, String> files, Map<String, String> options, Map<String, String> javaLibrarySources,
                             Map<String, String> packages) {
        if (files.keySet().stream().anyMatch(n -> n.endsWith(".abi.json"))) {
            throw new IllegalArgumentException("the npm build checks its ABI manifests itself (abiGate): give none to phase one");
        }
        return build(files, options, javaLibrarySources, packages, false);
    }

    /**
     * Phase one without the committed-ABI check, for generated programs that have no committed manifest (the five-way
     * fuzzer's {@code JscGen} programs): generation only, never a build to deploy. {@code .abi.json} entries are refused.
     */
    static Built buildGeneratedForTests(Map<String, String> files, Map<String, String> options) {
        if (files.keySet().stream().anyMatch(n -> n.endsWith(".abi.json"))) {
            throw new IllegalArgumentException("buildGeneratedForTests checks no ABI manifest: give committed manifests to build");
        }
        return build(files, options, Map.of(), Map.of(), false);
    }

    private static Built build(Map<String, String> files, Map<String, String> options, Map<String, String> javaLibrarySources,
                               Map<String, String> packages, boolean checkAbi) {
        var sources = new LinkedHashMap<String, String>();
        var manifests = new HashMap<String, String>();
        files.forEach((name, text) -> {
            if (name.endsWith(".abi.json")) manifests.put(name, text);
            else sources.put(name, text);
        });
        var opts = new LinkedHashMap<>(options);
        opts.put(Toolchain.ONCHAIN, "aiken");
        var aiken = new AikenOnchain();
        Toolchain.Result r = Toolchain.build(sources, opts, javaLibrarySources, packages, null, aiken);
        var diagnostics = new ArrayList<>(r.diagnostics());
        diagnostics.addAll(aiken.diagnostics);
        if (checkAbi && r.ok()) diagnostics.addAll(abiRefusals(r.generated(), manifests));
        // ADR-0026 r13 D6 (#230 D51): before its script is attached, an Aiken contract's description carries no script hash
        // (its pending entry removed): every runtime refuses it until attachScripts writes the final one.
        var contracts = new ArrayList<Toolchain.Contract>();
        for (Toolchain.Contract c : r.contracts()) {
            String fq = ContractKey.of(c.packageName(), c.name());
            if (!aiken.prepared.containsKey(fq)) {
                contracts.add(c);
                continue;
            }
            String description;
            try {
                description = AikenContracts.withoutScriptHash(c.descriptionJson());
            } catch (IllegalStateException e) {
                diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, "error[" + AikenException.BUILD + "]: " + fq + ": "
                        + e.getMessage(), aiken.files.get(fq), 1, 1, "aiken", AikenException.BUILD));
                description = null;
            }
            contracts.add(new Toolchain.Contract(c.name(), c.packageName(), c.validatorName(), c.validatorSource(), c.scriptCborHex(),
                    c.scriptHash(), c.scriptSizeBytes(), description, c.transitionsSource(), c.transitions(), c.manifestJson()));
        }
        boolean ok = r.ok() && diagnostics.stream().noneMatch(d -> d.severity() == Toolchain.Severity.ERROR);
        var result = new Toolchain.Result(ok, contracts, r.validators(), diagnostics, r.generated(), r.libraries());
        var pending = new ArrayList<Pending>();
        if (ok) {
            for (var e : aiken.prepared.entrySet()) {
                // A contract prepared for Aiken always gets its manifest writer from the toolchain (Toolchain.Onchain.pending):
                // a missing one is a bug, never a contract without a manifest (review R5 on #242).
                BiFunction<String, String, String> manifest = aiken.manifests.get(e.getKey());
                if (manifest == null) {
                    throw new IllegalStateException("JOUST internal error (ADR-0026 D6): the toolchain registered no manifest writer for "
                            + e.getKey() + ", prepared for the Aiken backend");
                }
                pending.add(new Pending(e.getKey(), aiken.files.get(e.getKey()), e.getValue(), manifest));
            }
        }
        AikenContracts.Project project = ok && !pending.isEmpty() ? AikenContracts.project(pending.stream().map(Pending::prepared).toList()) : null;
        return new Built(result, project, pending, Boolean.parseBoolean(options.getOrDefault("joust.traces", "false")));
    }

    /**
     * The committed-ABI refusals of {@code generated} (each {@code .jsc} contract's manifest against {@code manifests}, by
     * the path beside its {@code .jsc} file), worded and coded as generateJsc's ({@link JscMain#abiRefusal}).
     */
    static List<Toolchain.Diagnostic> abiRefusals(List<Toolchain.Generated> generated, Map<String, String> manifests) {
        var out = new ArrayList<Toolchain.Diagnostic>();
        // Paths compared '/'-separated, whatever separators the build was given (review C22 on #242); two manifests at one
        // path are refused, never one of them picked.
        var byPath = new TreeMap<String, String>();
        var given = new TreeMap<String, String>();
        for (var e : new TreeMap<>(manifests).entrySet()) {
            String path = Toolchain.canonicalPath(e.getKey());
            if (path == null) {
                out.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, "error[JSC0002]: the ABI manifest " + e.getKey() + " is not a relative"
                        + " path inside the build", e.getKey(), 1, 1, "jsc", "JSC0002"));
                continue;
            }
            String other = given.putIfAbsent(path, e.getKey());
            if (other != null) {
                out.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, "error[JSC0002]: two ABI manifests were given for " + path + " (" + other + " and "
                        + e.getKey() + "): give one", e.getKey(), 1, 1, "jsc", "JSC0002"));
                continue;
            }
            byPath.put(path, e.getValue());
        }
        if (!out.isEmpty()) return out;
        for (Toolchain.Generated g : generated) {
            if (g.abiJson() == null || g.jscFile() == null) continue;
            String jsc = Toolchain.canonicalPath(g.jscFile());
            if (jsc == null) continue;   // refused by the build (an invalid source path)
            String dir = jsc.contains("/") ? jsc.substring(0, jsc.lastIndexOf('/') + 1) : "";
            String java = Toolchain.canonicalPath(g.javaFile());
            String javaName = java.substring(java.lastIndexOf('/') + 1);
            String path = dir + javaName.replaceAll("\\.java$", ".abi.json");
            String committed = byPath.get(path);
            String refusal = JscMain.abiRefusal(committed, g.abiJson(), g.jscFile(), path);
            if (refusal != null) {
                out.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, refusal, g.jscFile(), 1, 1, "jsc", committed == null ? "JSC0003" : "JSC0002"));
            }
        }
        return out;
    }


    /**
     * What the caller's step between the phases produced, bound to one phase one (reviews C12/R13, C18, C20, C25, C31 on
     * #242): the {@link Built} it was compiled for (this very instance) and the shared {@link AikenContracts.Compilation}
     * of its project (the tree hash of the sources the compiler read, the trace level, the blueprint read once with its
     * SHA-256, the build record). Made only by {@link #compile}; immutable, and nothing in it is read from a directory
     * later.
     */
    public static final class Compiled {
        private final Built built;
        private final AikenContracts.Compilation compilation;

        private Compiled(Built built, AikenContracts.Compilation compilation) {
            this.built = built;
            this.compilation = compilation;
        }

        /** The shared compilation (package-private: tests of the shared boundary). */
        AikenContracts.Compilation compilation() {
            return compilation;
        }

        /** The tree hash of the project's sources the compiler built ({@link Built#projectTreeHash} of its phase one). */
        public String projectTreeHash() {
            return compilation.treeHash();
        }

        public AikenCompiler.TraceLevel traceLevel() {
            return compilation.traceLevel();
        }

        /** The SHA-256 of the blueprint's {@code plutus.json}, the bytes read once after the build. */
        public String blueprintSha256() {
            return compilation.blueprintSha256();
        }

        public BuildRecord record() {
            return compilation.record();
        }
    }

    /**
     * The caller's step between the phases, for a JVM caller, in a fresh staging directory of its own under the system's
     * temporary directory, deleted afterwards; see {@link #compile(Built, AikenCompiler, Path)}.
     */
    public static Compiled compile(Built built, AikenCompiler compiler) {
        return compile(built, compiler, null);
    }

    /**
     * The caller's step between the phases, for a JVM caller (review C20 on #242): {@code built}'s project is compiled by
     * the shared {@link AikenContracts#compile} (the processor's own) in a fresh directory that this call creates under
     * {@code parent} (created if absent; a new directory with a random name, on a POSIX file system readable by its owner
     * only), at {@code built}'s trace level. The directory is kept, for inspection; with a null {@code parent} it is a
     * temporary one, deleted afterwards. Throws {@link AikenException} (JSC1403, JSC1404) when the build or a check fails.
     * <p>
     * What a process of the same user does inside the directory while the compiler runs, and undoes before it returns,
     * no check after the build can see; the fresh, owner-only directory is what keeps other writers out.
     */
    public static Compiled compile(Built built, AikenCompiler compiler, Path parent) {
        if (!built.ok() || built.project == null || built.pending().isEmpty()) {
            throw new IllegalArgumentException("phase one did not build an Aiken project: " + built.result().diagnostics());
        }
        Path staging = staging(parent);
        try {
            AikenContracts.Compilation c = AikenContracts.compile(built.project, compiler, staging, built.traceLevel());
            return new Compiled(built, c);
        } finally {
            if (parent == null) deleteTree(staging);
        }
    }

    /**
     * The caller's step between the phases when the caller ran the pinned compiler itself (ADR-0026 D11 r24: the npm build,
     * through {@link AikenEngine}): {@code built}'s compilation from what the caller reports ({@link AikenContracts#compiled},
     * the checks the JVM's {@link #compile} runs, on the files the caller read back), bound to this very {@code built}.
     * Package-private: the only caller is {@link AikenEngine}, which keeps each {@link Built} behind a single-use handle.
     * Throws {@link AikenException} (JSC1403, JSC1404).
     */
    static Compiled compiled(Built built, AikenContracts.CompilerRun run) {
        if (!built.ok() || built.project == null || built.pending().isEmpty()) {
            throw new IllegalArgumentException("phase one did not build an Aiken project: " + built.result().diagnostics());
        }
        return new Compiled(built, AikenContracts.compiled(built.project, built.traceLevel(), run));
    }

    /** Phase one's result refused with {@code e} (its code), nothing attached: for a caller's compile that failed. */
    static Attached refused(Built built, AikenException e) {
        return refused(built, e.getMessage(), e.code());
    }

    /** A new, empty directory, owner-only where the file system has POSIX permissions: under {@code parent}, or the system's. */
    private static Path staging(Path parent) {
        try {
            boolean posix = java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
            var attrs = posix
                    ? new java.nio.file.attribute.FileAttribute<?>[]{java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))}
                    : new java.nio.file.attribute.FileAttribute<?>[0];
            if (parent == null) return java.nio.file.Files.createTempDirectory("joust-aiken-", attrs);
            java.nio.file.Files.createDirectories(parent);
            return java.nio.file.Files.createTempDirectory(parent, "aiken-", attrs);
        } catch (java.io.IOException e) {
            throw new AikenException(AikenException.BUILD, "no staging directory for the Aiken build: " + e.getMessage(), e);
        }
    }

    private static void deleteTree(Path dir) {
        try (var paths = java.nio.file.Files.walk(dir)) {
            for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).toList()) java.nio.file.Files.deleteIfExists(p);
        } catch (java.io.IOException | java.io.UncheckedIOException e) {
            // A temporary directory left behind is not a failed build.
        }
    }

    /**
     * Phase two: attaches each pending contract's script from {@code compiled} ({@link #compile}), as the processor does
     * after its build (the shared {@link AikenContracts#attach}: the hand-off files and build records, with the static wire
     * check, I1), the scripts, hashes, sizes, the size warning (D7) and the manifests. {@code compiled} must have been
     * compiled for this very {@code built} (review C18 on #242), of its project at its trace level: otherwise JSC1404, and
     * nothing is attached.
     */
    public static Attached attachScripts(Built built, Compiled compiled) {
        return attachScripts(built, compiled, (fqcn, stage) -> null);
    }

    /**
     * {@link #attachScripts(Built, Compiled)}, with {@code fault} (tests only: review C54 on #242) giving, per contract, a
     * refusal to raise once its script is attached (in place of the final description), or null.
     */
    static Attached attachScripts(Built built, Compiled compiled, Function<String, AikenException> fault) {
        return attachScripts(built, compiled, (fqcn, stage) -> stage.equals("description") ? fault.apply(fqcn) : null);
    }

    /** What each stage of one contract's attachment does, as a failure names it. */
    private static final Map<String, String> STAGES = Map.of("attach", "attach the script of", "pin", "pin the script of",
            "description", "describe", "manifest", "write the transition manifest of");

    /** Throws what {@code fault} gives for {@code fqcn} at {@code stage} (tests only), if anything. */
    private static void fault(BiFunction<String, String, RuntimeException> fault, String fqcn, String stage) {
        RuntimeException e = fault.apply(fqcn, stage);
        if (e != null) throw e;
    }

    /**
     * {@link #attachScripts(Built, Compiled)}, with {@code fault} (tests only: issue #250 V402) giving, per contract and stage
     * ({@code attach}, {@code pin}, {@code description}, {@code manifest}), an exception to raise at the start of that
     * stage, or null.
     */
    static Attached attachScripts(Built built, Compiled compiled, BiFunction<String, String, RuntimeException> fault) {
        Toolchain.Result r = built.result();
        if (!r.ok() || built.pending().isEmpty()) return new Attached(r);
        String mismatch = null;
        if (compiled == null) {
            mismatch = "nothing was compiled";
        } else if (compiled.built != built) {
            mismatch = "the blueprint was compiled for another phase one (AikenToolchain.compile binds its result to the Built it was given)";
        } else if (built.project == null || compiled.compilation.project() != built.project
                || !built.projectTreeHash().equals(compiled.projectTreeHash())) {
            mismatch = "the blueprint was compiled from another Aiken project (tree hash " + compiled.projectTreeHash() + ") than phase one's ("
                    + built.projectTreeHash() + ")";
        } else if (built.traceLevel() != compiled.traceLevel() || !built.traceLevel().flag().equals(compiled.record().traceLevel())) {
            mismatch = "the blueprint was compiled at the trace level " + compiled.traceLevel().flag() + ", but phase one asked for "
                    + built.traceLevel().flag();
        }
        if (mismatch != null) return refused(built, AikenException.BUILD + ": " + mismatch + "; compile phase one's own project"
                + " (AikenToolchain.compile)", AikenException.BUILD);
        var byFqcn = new HashMap<String, Pending>();
        for (Pending p : built.pending()) byFqcn.put(p.fqcn(), p);
        var contracts = new ArrayList<Toolchain.Contract>();
        var diagnostics = new ArrayList<>(r.diagnostics());
        var resources = new TreeMap<String, String>();
        var sources = new TreeMap<String, String>();
        // #262 C311: a simple-name alias only when it names one script of the build (never one overwriting another).
        var ambiguous = AikenContracts.ambiguousSimpleNames(built.pending().stream().map(Pending::prepared).toList());
        for (Toolchain.Contract c : r.contracts()) {
            Pending p = byFqcn.get(ContractKey.of(c.packageName(), c.name()));
            if (p == null) {
                contracts.add(c);
                continue;
            }
            // Issue #250 V402: any failure of this contract's attachment (AikenContracts.attach, ScriptHandOff.of inside it, the
            // pin, the final description, the manifest writer) is a JSC1404 diagnostic, never an exception out of phase two,
            // as the processor's AikenBackend reports it; and with any error nothing is handed off (below).
            String stage = "attach";
            AikenContracts.Attached a;
            String pinPath, pinSource, description, manifest;
            try {
                fault(fault, p.fqcn(), stage);
                a = AikenContracts.attach(p.prepared(), compiled.compilation);
                stage = "pin";
                fault(fault, p.fqcn(), stage);
                pinPath = a.pinClass().replace('.', '/') + ".java";
                pinSource = a.pinSource();
                // The description names the script's hash (#230 final pass D38), as the processor writes it: the same shared step.
                stage = "description";
                fault(fault, p.fqcn(), stage);
                description = AikenContracts.description(p.prepared(), a);
                stage = "manifest";
                fault(fault, p.fqcn(), stage);
                manifest = p.manifest().apply(a.handOff().cborHex(), description);
            } catch (AikenException e) {
                diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, e.getMessage(), p.jscFile(), 1, 1, "aiken", e.code()));
                contracts.add(c);
                continue;
            } catch (RuntimeException e) {
                diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, "error[" + AikenException.BUILD + "]: JOUST could not "
                        + STAGES.get(stage) + " " + c.name() + ": " + e, p.jscFile(), 1, 1, "aiken", AikenException.BUILD));
                contracts.add(c);
                continue;
            }
            sources.put(pinPath, pinSource);
            if (a.sizeWarning() != null) {
                diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.WARNING, a.sizeWarning(), p.jscFile(), 1, 1, "toolchain", "JSC9015"));
            }
            for (var e : a.resources(ambiguous).entrySet()) {
                String before = resources.putIfAbsent(e.getKey(), e.getValue());
                if (before != null && !before.equals(e.getValue())) {
                    throw new IllegalStateException("JOUST internal error (#262 C311): two Aiken contracts of one build write " + e.getKey());
                }
            }
            String cborHex = a.handOff().cborHex();
            int size = a.handOff().sizeBytes();
            contracts.add(new Toolchain.Contract(c.name(), c.packageName(), c.validatorName(), c.validatorSource(), cborHex,
                    a.handOff().parameterized() ? "" : a.handOff().scriptHash(), size, description, c.transitionsSource(),
                    c.transitions(), manifest));
        }
        boolean ok = diagnostics.stream().noneMatch(d -> d.severity() == Toolchain.Severity.ERROR);
        if (!ok) {
            // Fail closed (review C54 on #242): a phase two with any error hands nothing off, no resource, no pin, and no
            // contract with a script or a final description: phase one's contracts (no script hash) with the diagnostics.
            return new Attached(new Toolchain.Result(false, r.contracts(), r.validators(), diagnostics, r.generated(), r.libraries()));
        }
        return new Attached(new Toolchain.Result(true, contracts, r.validators(), diagnostics, r.generated(), r.libraries()), resources, sources);
    }

    /** Phase one's result refused with {@code message} ({@code code}), nothing attached. */
    private static Attached refused(Built built, String message, String code) {
        Toolchain.Result r = built.result();
        var diagnostics = new ArrayList<>(r.diagnostics());
        diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, message, built.pending().get(0).jscFile(), 1, 1, "aiken", code));
        return new Attached(new Toolchain.Result(false, r.contracts(), r.validators(), diagnostics, r.generated(), r.libraries()));
    }

    /**
     * The caller's step and phase two, for a JVM caller: {@link #compile(Built, AikenCompiler, Path)} in a fresh directory
     * under {@code parent}, then {@link #attachScripts}. A failed compile is a diagnostic (its code) with nothing attached.
     * Nothing to build: phase one's result, unchanged.
     */
    public static Attached compileAndAttach(Built built, AikenCompiler compiler, Path parent) {
        if (!built.ok() || built.pending().isEmpty()) return new Attached(built.result());
        Compiled compiled;
        try {
            compiled = compile(built, compiler, java.util.Objects.requireNonNull(parent, "parent"));
        } catch (AikenException e) {
            return refused(built, e.getMessage(), e.code());
        }
        return attachScripts(built, compiled);
    }

    /** The Aiken backend of {@link Toolchain}'s build: what the dsl's generateJsc and the processor do under {@code aiken}. */
    static final class AikenOnchain implements Toolchain.Onchain {
        /** By contract fqcn: the Aiken lowering, the .jsc file, the prepared contract, the manifest writer. */
        final Map<String, JscV2.AikenLowered> lowered = new HashMap<>();
        final Map<String, String> files = new HashMap<>();
        final Map<String, AikenContracts.Prepared> prepared = new LinkedHashMap<>();
        /** By contract fqcn: the SHA-256 its @OnchainBinding carries, recorded once the binding is verified against it. */
        final Map<String, String> verifiedMarks = new HashMap<>();
        final Map<String, BiFunction<String, String, String>> manifests = new HashMap<>();
        final Map<String, String> validatorNames = new HashMap<>();
        final List<Toolchain.Diagnostic> diagnostics = new ArrayList<>();

        @Override
        public JscMain.Lowered lower(String text, String base, String id, JscModules modules, JavaLibraries javaLibraries) {
            // The gate first (JSC1400, JSC1402): a refused file produces nothing, as generateJsc under aiken.
            JscV2.AikenLowered a = JscV2.lowerAiken(text, base, id, modules, javaLibraries);
            // M4: a .jsc library is Java only here (its @OnchainLibrary class); its Aiken code is in its importers' modules.
            if (a.library()) return JscMain.lowered(a.lowered(), base);
            lowered.put(a.contract(), a);
            files.put(a.contract(), id);
            return JscMain.lowered(a.lowered(), base);
        }

        @Override
        public Optional<JoustGenerators.Generated> generate(AttributedEnvironment env, TypeElement type, JoustGenerators.Options options) {
            String fqcn = type.getQualifiedName().toString();
            JscV2.AikenLowered a = lowered.get(fqcn);
            if (a == null) {
                // A contract this build did not lower for Aiken: the processor's rule (AikenContracts.refuseUnlowered), so
                // that dsl-generated Java given as a .java file, annotated @OnchainBinding or not, is refused (JSC1405) and never built with
                // JuLC (I7; review C1/R3 on #242). Only hand-written Java keeps JuLC's validator.
                try {
                    AikenContracts.refuseUnlowered(type, env.docComment(type));
                } catch (AikenException e) {
                    diagnostics.add(env.diagnostic(Toolchain.Severity.ERROR, e.getMessage(), type, "aiken", e.code()));
                    return Optional.empty();
                }
                return JoustGenerators.generate(env, type, options);
            }
            try {
                // The binding verified against the attributed contract's own @OnchainBinding (review C13 on #242), not the lowering's
                // word for it.
                var verified = AikenContracts.verifyBinding(env, type, a.bindingJson().getBytes(StandardCharsets.UTF_8), a.bindingPath());
                var binding = verified.binding();
                var libs = new TreeMap<String, byte[]>();
                libs.put(a.typesPath(), a.typesAk().getBytes(StandardCharsets.UTF_8));
                libs.put(a.transitionsPath(), a.transitionsAk().getBytes(StandardCharsets.UTF_8));
                libs.forEach((p, bytes) -> AikenContracts.checkModule(binding, p, bytes, p));
                Optional<AikenContracts.Prepared> p = AikenContracts.generate(env, type, options, verified, libs);
                if (p.isEmpty()) return Optional.empty();
                String name = p.get().validator().name();
                String other = validatorNames.putIfAbsent(name, fqcn);
                if (other != null && !other.equals(fqcn)) {
                    diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, "two contracts of this build have the Aiken validator name "
                            + name + " (" + other + " and " + fqcn + "); rename one, or build with onchain = julc", files.get(fqcn), 1, 1, "aiken",
                            "JSC1400"));
                    return Optional.empty();
                }
                prepared.put(fqcn, p.get());
                verifiedMarks.put(fqcn, verified.sha256());
                return Optional.of(p.get().generated());
            } catch (AikenException e) {
                diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, e.getMessage(), files.get(fqcn), 1, 1, "aiken", e.code()));
                return Optional.empty();
            }
        }

        @Override
        public boolean julcValidator(JoustGenerators.Generated g) {
            return !prepared.containsKey(ContractKey.of(g.packageName(), g.contractName()));
        }

        @Override
        public void pending(JoustGenerators.Generated g, BiFunction<String, String, String> manifest) {
            manifests.put(ContractKey.of(g.packageName(), g.contractName()), manifest);
        }

        @Override
        public boolean buildsMarked() {
            return true;   // its generate refuses a marked contract that is not verified (AikenContracts.verifyBinding)
        }

        /**
         * #254 C140: JuLC admits no annotation of JOUST's but {@code @StateContract} (JULC0085), so a contract's transition
         * programs, which JuLC compiles from its generated Java, would not compile with the mark on it. For that compile only,
         * a contract whose binding this build verified (above) is given with its mark, exactly the line the lowering wrote
         * ({@code JscV2.marked}) with the verified SHA-256, replaced by an empty line (line numbers kept). Anything else is
         * left as it is, and a verified contract whose source does not hold that line exactly once is refused.
         */
        @Override
        public boolean requiresPrograms() {
            return true;   // #242 r8 C161: every contract of an Aiken build, Java ones included
        }

        @Override
        public String transitionSource(String fqcn, String text) {
            String sha = verifiedMarks.get(fqcn);
            if (sha == null) return text;
            // #242 r8 C162: one complete line: the annotation exactly once in the text, starting a line and ending it.
            String mark = "@" + JscV2.ONCHAIN_BINDING + "(backend = \"aiken\", sha256 = \"" + sha + "\")";
            int at = text.indexOf(mark);
            int end = at + mark.length();
            if (at < 0 || text.indexOf(mark, at + 1) >= 0 || (at > 0 && text.charAt(at - 1) != '\n')
                    || end >= text.length() || text.charAt(end) != '\n') {
                throw new IllegalStateException("the generated Java of " + fqcn + " does not carry its verified @OnchainBinding exactly once,"
                        + " as a line of its own");
            }
            return text.substring(0, at) + text.substring(end);
        }
    }
}
