package org.julclang.state.toolchain;

import org.julclang.state.aiken.AikenBuild;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenProject;
import org.julclang.state.aiken.AikenResources;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.dsl.JscMain;
import org.julclang.state.dsl.v2.JavaLibraries;
import org.julclang.state.dsl.v2.JscModules;
import org.julclang.state.dsl.v2.JscV2;
import org.julclang.state.processor.AikenContracts;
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
import java.util.function.Function;

/**
 * The toolchain's two phases under the Aiken backend (ADR-0026 D6), on the JVM only. {@link #build} is phase one: the
 * toolchain's build ({@link Toolchain}) with every {@code .jsc} contract lowered for Aiken ({@code JscV2.lowerAiken}), the
 * holder, client, description and transition programs generated as the processor generates them, and the Aiken validator
 * generated from the State IR; the result has everything but the scripts ({@code scriptCborHex}, {@code scriptHash},
 * size and manifest empty), and the Aiken project. Its caller builds the project with the pinned compiler (D5) and calls
 * {@link #attachScripts}, phase two: the script hand-off files and build records the processor writes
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

    /** A contract whose script phase two attaches: what the processor queues, and its manifest over the script. */
    public record Pending(String fqcn, String jscFile, AikenContracts.Prepared prepared, Function<String, String> manifest) {}

    /**
     * Phase one's result: the toolchain's result (contracts built with Aiken have no script yet), the Aiken project of
     * every such contract (null when the build failed), the contracts pending a script, and whether the build asked for
     * traces ({@code joust.traces}: the project is then built {@code -t compact}).
     */
    public record Built(Toolchain.Result result, AikenProject project, List<Pending> pending, boolean traces) {
        public boolean ok() {
            return result.ok();
        }

        /**
         * The trace level the project is built with: compact in every build (#230 review round 4, D7: the transitions'
         * {@code require} keys are kept, as JuLC keeps them); a traced build differs in its validators' sources, which name
         * their checks.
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
            return project == null ? null : AikenResources.treeHash(project.sources());
        }
    }

    /**
     * Phase two's result: the toolchain's result with the scripts attached, and the resources the processor writes into
     * {@code CLASS_OUTPUT} for them (the hand-off files {@code META-INF/plutus/…plutus.json} and the build records
     * {@code META-INF/joust/onchain/<pkg>.<Name>.json}), path to text.
     */
    public record Attached(Toolchain.Result result, Map<String, String> resources) {}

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
     * Phase one without the committed-ABI check, for generated programs that have no committed manifest (the five-way
     * fuzzer's {@code JscGen} programs): generation only, never a build to deploy. {@code .abi.json} entries are refused.
     */
    public static Built buildGeneratedForTests(Map<String, String> files, Map<String, String> options) {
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
        boolean ok = r.ok() && diagnostics.stream().noneMatch(d -> d.severity() == Toolchain.Severity.ERROR);
        var result = new Toolchain.Result(ok, r.contracts(), r.validators(), diagnostics, r.generated(), r.libraries());
        var pending = new ArrayList<Pending>();
        if (ok) {
            for (var e : aiken.prepared.entrySet()) {
                // A contract prepared for Aiken always gets its manifest writer from the toolchain (Toolchain.Onchain.pending):
                // a missing one is a bug, never a contract without a manifest (review R5 on #242).
                Function<String, String> manifest = aiken.manifests.get(e.getKey());
                if (manifest == null) {
                    throw new IllegalStateException("JOUST internal error (ADR-0026 D6): the toolchain registered no manifest writer for "
                            + e.getKey() + ", prepared for the Aiken backend");
                }
                pending.add(new Pending(e.getKey(), aiken.files.get(e.getKey()), e.getValue(), manifest));
            }
        }
        AikenProject project = ok && !pending.isEmpty() ? AikenContracts.project(pending.stream().map(Pending::prepared).toList()) : null;
        return new Built(result, project, List.copyOf(pending), Boolean.parseBoolean(options.getOrDefault("joust.traces", "false")));
    }

    /**
     * The committed-ABI refusals of {@code generated} (each {@code .jsc} contract's manifest against {@code manifests}, by
     * the path beside its {@code .jsc} file), worded and coded as generateJsc's ({@link JscMain#abiRefusal}).
     */
    static List<Toolchain.Diagnostic> abiRefusals(List<Toolchain.Generated> generated, Map<String, String> manifests) {
        var out = new ArrayList<Toolchain.Diagnostic>();
        for (Toolchain.Generated g : generated) {
            if (g.abiJson() == null || g.jscFile() == null) continue;
            String dir = g.jscFile().contains("/") ? g.jscFile().substring(0, g.jscFile().lastIndexOf('/') + 1) : "";
            String javaName = g.javaFile().substring(g.javaFile().lastIndexOf('/') + 1);
            String path = dir + javaName.replaceAll("\\.java$", ".abi.json");
            String committed = manifests.get(path);
            String refusal = JscMain.abiRefusal(committed, g.abiJson(), g.jscFile(), path);
            if (refusal != null) {
                out.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, refusal, g.jscFile(), 1, 1, "jsc", committed == null ? "JSC0003" : "JSC0002"));
            }
        }
        return out;
    }

    /**
     * What the caller's step between the phases produced, bound to one phase one (review C12/R13 on #242): the tree hash
     * of the project as the compiler left it (which {@link #compile} requires to be phase one's own project), the trace
     * level it was compiled at, and the blueprint and build record it wrote, with the SHA-256 of the blueprint's text. Made
     * only by {@link #compile}; immutable. {@link #attachScripts} takes nothing else, so no blueprint of another build, of
     * another trace level, or read back from a directory after it changed, can be attached.
     */
    public static final class Compiled {
        private final String projectTreeHash;
        private final AikenCompiler.TraceLevel traceLevel;
        private final Blueprint blueprint;
        private final String blueprintSha256;
        private final BuildRecord record;

        private Compiled(String projectTreeHash, AikenCompiler.TraceLevel traceLevel, Blueprint blueprint, String blueprintSha256,
                         BuildRecord record) {
            this.projectTreeHash = projectTreeHash;
            this.traceLevel = traceLevel;
            this.blueprint = blueprint;
            this.blueprintSha256 = blueprintSha256;
            this.record = record;
        }

        /** The tree hash of the project's sources the compiler built ({@link Built#projectTreeHash} of its phase one). */
        public String projectTreeHash() {
            return projectTreeHash;
        }

        public AikenCompiler.TraceLevel traceLevel() {
            return traceLevel;
        }

        /** The SHA-256 of the blueprint's {@code plutus.json} as the compiler wrote it. */
        public String blueprintSha256() {
            return blueprintSha256;
        }

        public BuildRecord record() {
            return record;
        }
    }

    /**
     * The caller's step between the phases, for a JVM caller: writes {@code built}'s project into {@code dir} (absent or
     * empty), builds it with {@code compiler} at {@code built}'s trace level, and captures the result at once: the tree
     * hash of the sources as they are after the build (they must be phase one's project, every file of it, and no other
     * file under {@code lib/} or {@code validators/}), the trace level, the blueprint and its SHA-256, and the record.
     * Throws {@link AikenException} (JSC1403, JSC1404) when the build or that check fails. Nothing is read from
     * {@code dir} later, so a directory reused afterwards changes nothing that was captured.
     */
    public static Compiled compile(Built built, AikenCompiler compiler, Path dir) {
        if (!built.ok() || built.project() == null || built.pending().isEmpty()) {
            throw new IllegalArgumentException("phase one did not build an Aiken project: " + built.result().diagnostics());
        }
        Pending first = built.pending().get(0);
        AikenBuild.Result r = AikenBuild.build(compiler, built.project(), dir, first.prepared().validator().blueprintName(),
                first.prepared().holder(), built.traceLevel());
        String tree = compiledTreeHash(built, r.projectDir());
        if (tree == null || !tree.equals(built.projectTreeHash())) {
            throw new AikenException(AikenException.BUILD, "the Aiken project in " + r.projectDir() + " is not phase one's after its build (tree"
                    + " hash " + tree + ", phase one's " + built.projectTreeHash() + "): a file was changed or added while it was built");
        }
        if (!built.traceLevel().flag().equals(r.record().traceLevel())) {
            throw new AikenException(AikenException.BUILD, "the Aiken project was built at the trace level " + r.record().traceLevel()
                    + ", but phase one asked for " + built.traceLevel().flag());
        }
        String blueprintSha;
        try {
            blueprintSha = AikenResources.sha256Hex(java.nio.file.Files.readAllBytes(r.projectDir().resolve("plutus.json")));
        } catch (java.io.IOException e) {
            throw new AikenException(AikenException.BUILD, "the Aiken build wrote no readable plutus.json: " + e.getMessage(), e);
        }
        return new Compiled(tree, built.traceLevel(), r.blueprint(), blueprintSha, r.record());
    }

    /**
     * Phase two: attaches each pending contract's script from {@code compiled} ({@link #compile}), as the processor does
     * after its build: the hand-off files and build records ({@link AikenContracts#attach}, with the static wire check, I1),
     * the scripts, hashes, sizes, the size warning (D7) and the manifests. {@code compiled} must be of {@code built}'s
     * own project at {@code built}'s trace level (review C12/R13 on #242): otherwise JSC1404, and nothing is attached.
     */
    public static Attached attachScripts(Built built, Compiled compiled) {
        Toolchain.Result r = built.result();
        if (!r.ok() || built.pending().isEmpty()) return new Attached(r, Map.of());
        String mismatch = null;
        if (compiled == null) {
            mismatch = "nothing was compiled";
        } else if (built.project() == null || !built.projectTreeHash().equals(compiled.projectTreeHash())) {
            mismatch = "the blueprint was compiled from another Aiken project (tree hash " + compiled.projectTreeHash() + ") than phase one's ("
                    + built.projectTreeHash() + ")";
        } else if (built.traceLevel() != compiled.traceLevel() || !built.traceLevel().flag().equals(compiled.record().traceLevel())) {
            mismatch = "the blueprint was compiled at the trace level " + compiled.traceLevel().flag() + ", but phase one asked for "
                    + built.traceLevel().flag() + " (joust.traces)";
        }
        if (mismatch != null) {
            var diagnostics = new ArrayList<>(r.diagnostics());
            diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, AikenException.BUILD + ": " + mismatch
                    + "; compile phase one's own project (AikenToolchain.compile)", built.pending().get(0).jscFile(), 1, 1, "aiken",
                    AikenException.BUILD));
            return new Attached(new Toolchain.Result(false, r.contracts(), r.validators(), diagnostics, r.generated(), r.libraries()), Map.of());
        }
        return attachUnchecked(built, compiled.blueprint, compiled.record());
    }

    /**
     * Phase two's attachment of {@code blueprint} and {@code build}, with no check of where they came from: the test-only
     * boundary (package-private) through which a test hands phase two a blueprint no compiler wrote (the size warning's
     * test). Every other caller goes through {@link #attachScripts}.
     */
    static Attached attachUnchecked(Built built, Blueprint blueprint, BuildRecord build) {
        Toolchain.Result r = built.result();
        if (!r.ok() || built.pending().isEmpty()) return new Attached(r, Map.of());
        var byFqcn = new HashMap<String, Pending>();
        for (Pending p : built.pending()) byFqcn.put(p.fqcn(), p);
        var contracts = new ArrayList<Toolchain.Contract>();
        var diagnostics = new ArrayList<>(r.diagnostics());
        var resources = new TreeMap<String, String>();
        for (Toolchain.Contract c : r.contracts()) {
            Pending p = byFqcn.get(c.packageName().isEmpty() ? c.name() : c.packageName() + "." + c.name());
            if (p == null) {
                contracts.add(c);
                continue;
            }
            AikenContracts.Attached a;
            try {
                a = AikenContracts.attach(p.prepared(), blueprint, build);
            } catch (AikenException e) {
                diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, e.getMessage(), p.jscFile(), 1, 1, "aiken", e.code()));
                contracts.add(c);
                continue;
            }
            resources.putAll(a.resources());
            String cborHex = a.handOff().cborHex();
            int size = a.handOff().sizeBytes();
            contracts.add(new Toolchain.Contract(c.name(), c.packageName(), c.validatorName(), c.validatorSource(), cborHex,
                    a.handOff().parameterized() ? "" : a.handOff().scriptHash(), size, c.descriptionJson(), c.transitionsSource(),
                    c.transitions(), p.manifest().apply(cborHex)));
            // D7: the size limits measure the script actually deployed, here the Aiken one (I9).
            String warning = JscV2.scriptSizeWarning(size);
            if (warning != null) {
                diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.WARNING, c.name() + ": " + warning, p.jscFile(), 1, 1, "toolchain",
                        "JSC9015"));
            }
        }
        boolean ok = diagnostics.stream().noneMatch(d -> d.severity() == Toolchain.Severity.ERROR);
        if (!ok) resources.clear();   // fail closed: a build with an error hands nothing off
        return new Attached(new Toolchain.Result(ok, contracts, r.validators(), diagnostics, r.generated(), r.libraries()), resources);
    }

    /**
     * The tree hash of the sources in {@code dir} at the paths of {@code built}'s project, after its build: every source
     * file of the project as it is there now, and any other source file under {@code lib/} and {@code validators/}
     * (which the compiler would have built too) included, so that a directory that differs in any of them gives another
     * hash. Null when {@code dir} cannot be read.
     */
    private static String compiledTreeHash(Built built, Path dir) {
        if (built.project() == null || dir == null) return null;
        var files = new TreeMap<String, byte[]>();
        try {
            for (String p : built.project().sources().keySet()) {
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
        return AikenResources.treeHash(files);
    }

    /**
     * The caller's step and phase two, for a JVM caller: {@link #compile} into {@code dir} (absent or empty), then
     * {@link #attachScripts}. A failed compile is a diagnostic (its code) with nothing attached. Nothing to build: phase
     * one's result, unchanged.
     */
    public static Attached compileAndAttach(Built built, AikenCompiler compiler, Path dir) {
        if (!built.ok() || built.pending().isEmpty()) return new Attached(built.result(), Map.of());
        Compiled compiled;
        try {
            compiled = compile(built, compiler, dir);
        } catch (AikenException e) {
            Toolchain.Result r = built.result();
            var diagnostics = new ArrayList<>(r.diagnostics());
            diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, e.getMessage(), built.pending().get(0).jscFile(), 1, 1, "aiken", e.code()));
            return new Attached(new Toolchain.Result(false, r.contracts(), r.validators(), diagnostics, r.generated(), r.libraries()), Map.of());
        }
        return attachScripts(built, compiled);
    }

    /** The Aiken backend of {@link Toolchain}'s build: what the dsl's generateJsc and the processor do under {@code aiken}. */
    static final class AikenOnchain implements Toolchain.Onchain {
        /** By contract fqcn: the Aiken lowering, the .jsc file, the prepared contract, the manifest writer. */
        final Map<String, JscV2.AikenLowered> lowered = new HashMap<>();
        final Map<String, String> files = new HashMap<>();
        final Map<String, AikenContracts.Prepared> prepared = new LinkedHashMap<>();
        final Map<String, Function<String, String>> manifests = new HashMap<>();
        final Map<String, String> validatorNames = new HashMap<>();
        final List<Toolchain.Diagnostic> diagnostics = new ArrayList<>();

        @Override
        public JscMain.Lowered lower(String text, String base, String id, JscModules modules, JavaLibraries javaLibraries) {
            // The gate first (JSC1400, JSC1402): a refused file produces nothing, as generateJsc under aiken.
            JscV2.AikenLowered a = JscV2.lowerAiken(text, base, id, modules, javaLibraries);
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
                // that dsl-generated Java given as a .java file, marked or not, is refused (JSC1405) and never built with
                // JuLC (I7; review C1/R3 on #242). Only hand-written Java keeps JuLC's validator.
                try {
                    AikenContracts.refuseUnlowered(env.docComment(type), fqcn);
                } catch (AikenException e) {
                    diagnostics.add(env.diagnostic(Toolchain.Severity.ERROR, e.getMessage(), type, "aiken", e.code()));
                    return Optional.empty();
                }
                return JoustGenerators.generate(env, type, options);
            }
            try {
                // The binding verified against the attributed contract's own marker (review C13 on #242), not the lowering's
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
                return Optional.of(p.get().generated());
            } catch (AikenException e) {
                diagnostics.add(new Toolchain.Diagnostic(Toolchain.Severity.ERROR, e.getMessage(), files.get(fqcn), 1, 1, "aiken", e.code()));
                return Optional.empty();
            }
        }

        @Override
        public boolean julcValidator(JoustGenerators.Generated g) {
            return !prepared.containsKey(g.packageName() + "." + g.contractName());
        }

        @Override
        public void pending(JoustGenerators.Generated g, Function<String, String> manifest) {
            manifests.put(g.packageName() + "." + g.contractName(), manifest);
        }
    }
}
