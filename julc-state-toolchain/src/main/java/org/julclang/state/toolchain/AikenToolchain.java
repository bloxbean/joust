package org.julclang.state.toolchain;

import org.julclang.state.aiken.AikenBuild;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenException;
import org.julclang.state.aiken.AikenProject;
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

        /** The trace level the project is built with (D5: silent to deploy). */
        public AikenCompiler.TraceLevel traceLevel() {
            return traces ? AikenCompiler.TraceLevel.COMPACT : AikenCompiler.TraceLevel.SILENT;
        }
    }

    /**
     * Phase two's result: the toolchain's result with the scripts attached, and the resources the processor writes into
     * {@code CLASS_OUTPUT} for them (the hand-off files {@code META-INF/plutus/…plutus.json} and the build records
     * {@code META-INF/joust/onchain/<pkg>.<Name>.json}), path to text.
     */
    public record Attached(Toolchain.Result result, Map<String, String> resources) {}

    /** Phase one over {@code files} (name to text, {@code .jsc} or {@code .java}) with JOUST's processor options. */
    public static Built build(Map<String, String> files, Map<String, String> options) {
        return build(files, options, Map.of(), Map.of());
    }

    /** As above, with the build's Java library sources and npm packages ({@link Toolchain#build(Map, Map, Map, Map)}). */
    public static Built build(Map<String, String> files, Map<String, String> options, Map<String, String> javaLibrarySources,
                              Map<String, String> packages) {
        var opts = new LinkedHashMap<>(options);
        opts.put(Toolchain.ONCHAIN, "aiken");
        var aiken = new AikenOnchain();
        Toolchain.Result r = Toolchain.build(files, opts, javaLibrarySources, packages, null, aiken);
        var diagnostics = new ArrayList<>(r.diagnostics());
        diagnostics.addAll(aiken.diagnostics);
        boolean ok = r.ok() && aiken.diagnostics.isEmpty();
        var result = new Toolchain.Result(ok, r.contracts(), r.validators(), diagnostics, r.generated(), r.libraries());
        var pending = new ArrayList<Pending>();
        for (var e : aiken.prepared.entrySet()) {
            Function<String, String> manifest = aiken.manifests.getOrDefault(e.getKey(), script -> null);
            pending.add(new Pending(e.getKey(), aiken.files.get(e.getKey()), e.getValue(), manifest));
        }
        AikenProject project = ok && !pending.isEmpty() ? AikenContracts.project(pending.stream().map(Pending::prepared).toList()) : null;
        return new Built(result, project, List.copyOf(pending), Boolean.parseBoolean(options.getOrDefault("joust.traces", "false")));
    }

    /**
     * Phase two: attaches each pending contract's script from the compiled project's {@code blueprint} ({@code plutus.json})
     * and the build's record ({@code build}: compiler, stdlib, support library, trace level), as the processor does after
     * its build. A contract whose blueprint entry fails the static wire check (I1) is an error (JSC1404) and keeps no
     * script.
     */
    public static Attached attachScripts(Built built, Blueprint blueprint, BuildRecord build) {
        Toolchain.Result r = built.result();
        if (!r.ok()) return new Attached(r, Map.of());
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
        return new Attached(new Toolchain.Result(ok, contracts, r.validators(), diagnostics, r.generated(), r.libraries()), resources);
    }

    /** {@link #attachScripts(Built, Blueprint, BuildRecord)} with what {@link AikenBuild} returned. */
    public static Attached attachScripts(Built built, AikenBuild.Result build) {
        return attachScripts(built, build.blueprint(), build.record());
    }

    /**
     * The caller's step between the phases, for a JVM caller: writes the project into {@code dir} (absent or empty),
     * builds it with {@code compiler} at the build's trace level, and attaches the scripts. Nothing to build: phase one's
     * result, unchanged.
     */
    public static Attached compileAndAttach(Built built, AikenCompiler compiler, Path dir) {
        if (!built.ok() || built.pending().isEmpty()) return new Attached(built.result(), Map.of());
        Pending first = built.pending().get(0);
        AikenBuild.Result r = AikenBuild.build(compiler, built.project(), dir, first.prepared().validator().blueprintName(),
                first.prepared().holder(), built.traceLevel());
        return attachScripts(built, r);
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
            // A hand-written Java contract of the build keeps JuLC's validator (the processor builds only marked contracts).
            if (a == null) return JoustGenerators.generate(env, type, options);
            try {
                var binding = AikenContracts.binding(a.bindingJson().getBytes(StandardCharsets.UTF_8), a.bindingSha256(), fqcn, a.bindingPath());
                var libs = new TreeMap<String, byte[]>();
                libs.put(a.typesPath(), a.typesAk().getBytes(StandardCharsets.UTF_8));
                libs.put(a.transitionsPath(), a.transitionsAk().getBytes(StandardCharsets.UTF_8));
                libs.forEach((p, bytes) -> AikenContracts.checkModule(binding, p, bytes, p));
                Optional<AikenContracts.Prepared> p = AikenContracts.generate(env, type, options, binding, libs);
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
