package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.JavaLibraries;
import org.julclang.state.dsl.v2.JscModules;
import org.julclang.state.processor.JoustProcessor;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.net.URI;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Builds a generated {@code .jsc} program ({@link JscGen}) the two ways JOUST builds one, for the five legs of
 * {@link FourWay}: the npm toolchain's build ({@link Toolchain#build}: the transition programs, the IR, the script) and
 * Gradle's ({@code generateJsc}, then javac with the JOUST and JuLC annotation processors, as examples/dsl compiles: the
 * contract's classes, its client and its validator's script), loaded in a class loader of its own. The two builds'
 * scripts must be the same bytes (ADR-0015 I1). Built programs are kept, the most recent {@link #KEPT}, so the fuzzer's
 * inputs that differ only in their calls reuse them.
 */
final class GeneratedContracts {
    private GeneratedContracts() {}

    static final int KEPT = 16;
    static final Path OUT = Path.of("build/fuzz/generated");

    /** A program that does not build: the generator's bug (H6), or the build's, never an input to compare. */
    static final class BuildFailure extends AssertionError {
        BuildFailure(String message) {
            super(message);
        }
    }

    /**
     * A program built both ways with the same script (I1) whose script is over what a reference script may be: the
     * runtime refuses to deploy it (ADR-0009 r2, StateContractHandle), so no on-chain leg can run it. The five-way target
     * counts and skips it (the long campaign at 0c40f1c3 generated one of 15,664 bytes).
     */
    static final class OverScriptLimit extends Exception {
        OverScriptLimit(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * A built program: its plan, its legs, how long the build took, and its Aiken leg's identity ({@link #aiken}: the
     * program's key in {@link AikenLeg}'s per-program tally), or null without one (off, refused by the gate or the
     * backend, or no compiler).
     */
    record Built(JscGen.Plan plan, FourWay legs, long millis, String aikenProgram, boolean aikenOverScriptLimit) {}

    private static final Map<String, Built> CACHE = new LinkedHashMap<>(KEPT, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Built> eldest) {
            return size() > KEPT;
        }
    };

    /** The programs found over a reference script's size, each counted once (review r3, design F20: the 2% ceiling). */
    static final java.util.Map<String, OverScriptLimit> OVER = new java.util.HashMap<>();

    /**
     * The generated programs a run has seen, each counted once by its key, deployable or over a reference script's size,
     * whether it was built, revisited from the cache, or rebuilt after the cache evicted it (#123, review r4 Codex C15).
     * It is the one population the over-limit ceiling counts both its share and its threshold in; the "programs built"
     * and "build ms" tallies stay what they are: cache misses and build time.
     */
    static final class Population {
        private final java.util.Set<String> seen = new java.util.HashSet<>();
        private final java.util.Set<String> over = new java.util.HashSet<>();
        private final java.util.Set<String> aikenOver = new java.util.HashSet<>();

        synchronized void seen(String key) {
            seen.add(key);
        }

        synchronized void over(String key) {
            seen.add(key);
            over.add(key);
        }

        /**
         * #279 review (Codex F8): a program whose Aiken script alone is over the limit, by the same key and admission path as
         * {@link #seen}, so the Aiken ceiling's share and threshold count one population (builds outside {@link #built} do
         * not enter it).
         */
        synchronized void aikenOver(String key) {
            seen.add(key);
            aikenOver.add(key);
        }

        synchronized long aikenOver() {
            return aikenOver.size();
        }

        synchronized boolean contains(String key) {
            return seen.contains(key);
        }

        synchronized boolean isAikenOver(String key) {
            return aikenOver.contains(key);
        }

        synchronized long total() {
            return seen.size();
        }

        synchronized long over() {
            return over.size();
        }

        /** Null when the share is within the ceiling, else why not: past 2% of the programs, once there are 100 of them. */
        static String verdict(long total, long over) {
            if (total >= 100 && over * 50 > total) {
                return over + " of " + total + " generated programs are over a reference script's size (more than 2%): the"
                        + " generator's programs have grown past what can be deployed";
            }
            return null;
        }

        /**
         * #279 review F3: the same bound on the programs whose Aiken script alone is over the limit (ADR-0026 D7): each loses
         * its Aiken leg, so past 2% of the programs seen the generator is moving the leg's population out of reach.
         */
        static String aikenVerdict(long total, long aikenOver) {
            if (total >= 100 && aikenOver * 50 > total) {
                return aikenOver + " of " + total + " generated programs have an Aiken script over a reference script's size (more"
                        + " than 2%): the generator's programs have grown past what the Aiken leg can deploy";
            }
            return null;
        }
    }

    static final Population POPULATION = new Population();

    /** A program's key in {@link #POPULATION} and the build cache: its files and params. */
    static String populationKey(JscGen.Plan p) {
        return String.join("\n", p.files().values()) + p.params();
    }

    static synchronized Built built(JscGen.Plan p) throws Exception {
        String key = populationKey(p);
        POPULATION.seen(key);
        if (OVER.containsKey(key)) throw OVER.get(key);
        Built b = CACHE.get(key);
        if (b == null) {
            try {
                b = build(p);
            } catch (OverScriptLimit e) {
                OVER.put(key, e);
                POPULATION.over(key);
                FiveWayFuzzTest.TALLY.count(FiveWayFuzzTest.OVER_SCRIPT_LIMIT);
                throw e;
            }
            CACHE.put(key, b);
            if (b.aikenOverScriptLimit()) POPULATION.aikenOver(key);
            FiveWayFuzzTest.TALLY.count("programs built");
            FiveWayFuzzTest.TALLY.count("build ms", b.millis());
        }
        return b;
    }

    static Built build(JscGen.Plan p) throws Exception {
        return build(p, JscGen.PKG);
    }

    /**
     * {@link #build(JscGen.Plan)} for the contract {@code p.name()} of the package {@code pkg} (r28: a build may hold two
     * contracts of one name in two packages; each is selected by both).
     */
    static Built build(JscGen.Plan p, String pkg) throws Exception {
        return build(p, pkg, Map.of());
    }

    /**
     * {@link #build(JscGen.Plan, String)} with JOUST's processor {@code options} on every path (the toolchain's, javac's
     * {@code -A}, the Aiken toolchain's): {@code joust.traces=true} builds both validators traced (r28: a test may compare
     * the traces of the two builds).
     */
    static Built build(JscGen.Plan p, String pkg, Map<String, String> options) throws Exception {
        long t0 = System.nanoTime();
        var r = Toolchain.build(p.files(), options);
        if (!r.ok()) throw new BuildFailure("the toolchain refuses a generated program: " + r.diagnostics() + "\n" + p.describe());
        var contract = r.contracts().stream().filter(c -> c.name().equals(p.name()) && pkg.equals(c.packageName())).findFirst()
                .orElseThrow(() -> new BuildFailure("the toolchain built no contract " + p.name() + "\n" + p.describe()));
        for (var m : p.kinds().entrySet()) {
            if (!m.getValue().equals("view") && !contract.transitions().containsKey(m.getKey())) {
                throw new BuildFailure("the toolchain compiled no transition program for " + m.getKey() + ": " + r.diagnostics() + "\n" + p.describe());
            }
        }
        // Gradle's path: the generated Java, compiled with the processors (JOUST's writes the validator and the client;
        // JuLC's compiles the validator's script into META-INF/plutus).
        Path out = OUT.resolve((pkg.equals(JscGen.PKG) ? p.name() : pkg + "." + p.name()) + (options.isEmpty() ? "" : "-" + optionsTag(options)));
        Files.createDirectories(out);
        var units = new ArrayList<JavaFileObject>();
        for (var g : r.generated()) {
            // A contract of another package than pkg (r28's two Counters) is left to its own compilation: JuLC refuses two
            // validators of one simple name in one compilation (CounterValidator.plutus.json), which the toolchain builds.
            if (!pkg.equals(JscGen.PKG) && !g.javaFile().replace('\\', '/').startsWith(pkg.replace('.', '/') + "/")) continue;
            String java = g.java();
            units.add(new SimpleJavaFileObject(URI.create("string:///" + g.javaFile()), JavaFileObject.Kind.SOURCE) {
                @Override
                public CharSequence getCharContent(boolean ignore) {
                    return java;
                }
            });
        }
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diags = new DiagnosticCollector<JavaFileObject>();
        var args = new ArrayList<String>(List.of("-d", out.toString(), "-s", out.toString(), "-implicit:class", "-parameters",
                "-classpath", System.getProperty("java.class.path")));
        new java.util.TreeMap<>(options).forEach((k, v) -> args.add("-A" + k + "=" + v));
        var task = compiler.getTask(null, null, diags, args, null, units);
        task.setProcessors(List.of(new JoustProcessor(), new org.julclang.processor.JulcAnnotationProcessor()));
        boolean ok = task.call();
        var errors = diags.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .map(d -> (d.getSource() == null ? "" : d.getSource().getName() + ":" + d.getLineNumber() + ": ") + d.getMessage(null))
                .collect(Collectors.toList());
        if (!ok || !errors.isEmpty()) throw new BuildFailure("javac and the processors refuse what the toolchain built: " + errors + "\n" + p.describe());
        // I1: the script Gradle's path wrote is the toolchain's.
        Path script = out.resolve("META-INF/plutus/" + pkg.replace('.', '/') + "/" + p.name() + "Validator.plutus.json");
        if (!Files.exists(script)) throw new BuildFailure("JuLC's processor wrote no script " + script + "\n" + p.describe());
        var m = Pattern.compile("\"cborHex\"\\s*:\\s*\"([0-9a-f]+)\"").matcher(Files.readString(script));
        if (!m.find() || !m.group(1).equals(contract.scriptCborHex())) {
            throw new BuildFailure("the toolchain's script and Gradle's differ (I1)\n" + p.describe());
        }
        var loader = new URLClassLoader(new java.net.URL[]{out.toUri().toURL()}, GeneratedContracts.class.getClassLoader());
        FourWay legs;
        try {
            legs = new FourWay(pkg, loader, p.name(), p.source(), p.contractFile(), JscModules.of(p.files()), JavaLibraries.NONE,
                    contract.transitions(), p.params());
        } catch (org.julclang.state.runtime.JoustException e) {
            // #279 review (Codex F2): the runtime's refusal names the applied script's size (StateContractHandle.scriptFor);
            // it must be over the limit and, without params, the built script's own length.
            var size = Pattern.compile(": the applied script is (\\d+) bytes; a reference script must fit a 16 KB transaction")
                    .matcher(e.getMessage() == null ? "" : e.getMessage());
            if (size.find()) {
                long bytes = Long.parseLong(size.group(1));
                if (bytes <= 15_000) throw new BuildFailure("refused as over the limit at " + bytes + " bytes: " + e.getMessage() + "\n" + p.describe());
                if (p.params() == null && bytes != contract.scriptCborHex().length() / 2) {
                    throw new BuildFailure("the refusal's size " + bytes + " is not the script's " + contract.scriptCborHex().length() / 2
                            + " bytes\n" + p.describe());
                }
                throw new OverScriptLimit(e.getMessage(), e);
            }
            throw e;
        }
        String aikenProgram = aiken(p, pkg, legs, options);
        // The same identity aiken() added to AIKEN_OVER_SCRIPT_LIMIT: a program is over the limit as Aiken alone or not.
        boolean aikenOver = aikenProgram == null && AIKEN_OVER_SCRIPT_LIMIT.contains(aikenProgram(p, options));
        return new Built(p, legs, (System.nanoTime() - t0) / 1_000_000, aikenProgram, aikenOver);
    }

    /** {@code -Djoust.aiken.fiveway=false}: no Aiken leg (a long fuzzing campaign's throughput; never under required). */
    static final boolean AIKEN_OFF = "false".equals(System.getProperty("joust.aiken.fiveway")) && !AikenTestCompiler.REQUIRED;

    /**
     * The distinct programs (by {@link #aikenProgram}) built with the Aiken leg, refused by the dsl's gate (JSC1400 or
     * JSC1402 from the lowering, a {@code jsc} diagnostic), and refused by the backend after the gate admitted them (each
     * also a {@link BuildFailure}: the gate and the backend disagree on what is ported; review R8 on #242). Sets, not
     * counters: a program rebuilt after the cache evicted it, or built by another test of the JVM, is counted once
     * (review C9 on #242).
     */
    static final java.util.Set<String> AIKEN_PROGRAMS = java.util.concurrent.ConcurrentHashMap.newKeySet(),
            AIKEN_GATE_REFUSED = java.util.concurrent.ConcurrentHashMap.newKeySet(),
            AIKEN_BACKEND_REFUSED = java.util.concurrent.ConcurrentHashMap.newKeySet(),
            /** Programs whose Aiken script alone is over the reference-script limit (ADR-0026 D7): no Aiken leg. */
            AIKEN_OVER_SCRIPT_LIMIT = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Whether a failed Aiken build is exactly the D7 size outcome for the contract {@code fqcn}: at least one error, and every
     * error JSC1400 from the backend in AikenContracts.deployable's words, naming this contract, the runtime's own limit
     * ({@link org.julclang.state.aiken.ScriptHandOff#DEPLOY_LIMIT}, #279 review Codex F7) and a size over it (Fable F4).
     */
    static boolean aikenOverScriptLimit(String fqcn, List<Toolchain.Diagnostic> diagnostics) {
        var errors = diagnostics.stream().filter(d -> d.severity() == Toolchain.Severity.ERROR).toList();
        Pattern size = Pattern.compile(Pattern.quote("the Aiken script of " + fqcn + " is ")
                + "(\\d+) bytes as deployed \\(before its params are applied\\), over the runtime's (\\d+)-byte reference-script limit");
        long limit = org.julclang.state.aiken.ScriptHandOff.DEPLOY_LIMIT;
        return !errors.isEmpty() && errors.stream().allMatch(d -> {
            var m = size.matcher(d.message());
            return "JSC1400".equals(d.code()) && "aiken".equals(d.source()) && m.find()
                    && Long.parseLong(m.group(2)) == limit && Long.parseLong(m.group(1)) > limit;
        });
    }

    /** A program's identity: its name and the SHA-256 of its files and params (what decides both of its scripts). */
    static String aikenProgram(JscGen.Plan p) {
        return aikenProgram(p, Map.of());
    }

    /** {@link #aikenProgram(JscGen.Plan)} of a build with processor {@code options} (none: the same key as without). */
    static String aikenProgram(JscGen.Plan p, Map<String, String> options) {
        var text = new StringBuilder(p.name());
        new java.util.TreeMap<>(p.files()).forEach((k, v) -> text.append('\0').append(k).append('\0').append(v));
        text.append('\0').append(p.params()).append('\0').append(p.contractFile());
        if (!options.isEmpty()) text.append('\0').append(new java.util.TreeMap<>(options));
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return p.name() + ":" + java.util.HexFormat.of().formatHex(h, 0, 12);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * #253 r8 C345 (3): the difference between two phase-one builds' Aiken transitions modules (every {@code transitions.ak}
     * and {@code types.ak} of the project, by path, byte for byte), or null when they are identical. No such module, or a
     * build without a project: a difference.
     */
    static String transitionsDifference(AikenToolchain.Built a, AikenToolchain.Built b) {
        if (a.project() == null || b.project() == null || !b.ok()) return "a build without an Aiken project (default " + (a.project() != null) + ", traced " + b.ok() + ")";
        var x = transitionModules(a.project().sources());
        var y = transitionModules(b.project().sources());
        if (x.isEmpty()) return "no transitions module in the default build";
        if (!x.keySet().equals(y.keySet())) return "the transitions modules differ in their paths: default " + x.keySet() + ", traced " + y.keySet();
        for (var e : x.entrySet()) {
            if (!java.util.Arrays.equals(e.getValue(), y.get(e.getKey()))) return "the transitions module " + e.getKey() + " differs between the default and the traced build";
        }
        return null;
    }

    private static java.util.SortedMap<String, byte[]> transitionModules(java.util.SortedMap<String, byte[]> sources) {
        var out = new java.util.TreeMap<String, byte[]>();
        sources.forEach((k, v) -> {
            if (k.endsWith("/transitions.ak") || k.endsWith("/types.ak")) out.put(k, v);
        });
        return out;
    }

    /**
     * ADR-0026 M2c: the program's Aiken leg. Its script comes from the toolchain's two phases ({@link AikenToolchain}: one
     * {@code aiken build} per program), and it is evaluated on every context the JuLC validator evaluates
     * ({@link AikenLeg#attachGenerated}: equal verdicts, and the ill-typed vectors). A program with a feature the dsl's
     * gate refuses (JSC1400, JSC1402 from the lowering) is counted by that feature and keeps four legs plus the JuLC
     * validator; one the backend refuses after the gate admitted it is a {@link BuildFailure} (review R8 on #242). Without the
     * pinned compiler the leg is off (a failure under {@code joust.aiken.required}). Returns the program's key
     * ({@link #aikenProgram}) when its leg is attached, else null.
     */
    static String aiken(JscGen.Plan p, String pkg, FourWay legs, Map<String, String> options) throws Exception {
        if (AIKEN_OFF) return null;
        org.julclang.state.aiken.AikenCompiler compiler = AikenTestCompiler.find();
        if (compiler == null) {
            FiveWayFuzzTest.TALLY.count("programs without the Aiken leg (no pinned compiler)");
            return null;
        }
        String program = aikenProgram(p, options);
        // Generated programs have no committed ABI manifest: generation only (AikenToolchain.buildGeneratedForTests).
        AikenToolchain.Built built = AikenToolchain.buildGeneratedForTests(p.files(), options);
        if (!built.ok()) {
            var errors = built.result().diagnostics().stream().filter(d -> d.severity() == Toolchain.Severity.ERROR).toList();
            boolean refusals = !errors.isEmpty() && errors.stream().allMatch(d -> "JSC1400".equals(d.code()) || "JSC1402".equals(d.code()));
            if (refusals && errors.stream().allMatch(d -> "jsc".equals(d.source()))) {
                FiveWayFuzzTest.TALLY.count("programs the Aiken gate refuses: " + feature(errors.get(0).message()));
                AIKEN_GATE_REFUSED.add(program);
                return null;
            }
            // Anything else, a refusal by the backend after the gate admitted the program included (an "aiken" diagnostic,
            // JSC1400 or not), is a bug of the gate or the backend: they disagree on what is ported (review R8 on #242).
            AIKEN_BACKEND_REFUSED.add(program);
            throw new BuildFailure("the Aiken toolchain refuses a generated program its gate admits: " + errors + "\n" + p.describe());
        }
        // #253 r8 C345 (3): a params refusal's form is computed from the emitted decode, the same in either build only if
        // the transitions are: compared here, byte for byte, against the traced build's (a difference fails the judgement).
        if (p.params() != null) legs.aikenTransitionsDifference = transitionsDifference(built, AikenToolchain.buildGeneratedForTests(p.files(),
                Map.of("joust.traces", "true")));
        Path dir = Files.createTempDirectory(Files.createDirectories(OUT.resolve("aiken")), p.name());
        AikenToolchain.Attached attached = AikenToolchain.compileAndAttach(built, compiler, dir);
        if (!attached.result().ok()) {
            // ADR-0026 D7: the size limits apply to the script deployed, and a contract may fit under one backend and not
            // the other. Since JuLC 0.1.0-pre24 (COMPACT) a JuLC script under the reference-script limit no longer implies
            // an Aiken one under it: a refusal of exactly this program's Aiken script for its size (AikenContracts.deployable,
            // JSC1400 from the backend) is counted, and the program keeps its four legs and the JuLC validator. Any other
            // failure of the build is a BuildFailure, as before.
            if (aikenOverScriptLimit(pkg + "." + p.name(), attached.result().diagnostics())) {
                FiveWayFuzzTest.TALLY.count(FiveWayFuzzTest.AIKEN_OVER_SCRIPT_LIMIT);
                AIKEN_OVER_SCRIPT_LIMIT.add(program);
                return null;
            }
            throw new BuildFailure("the Aiken build of a generated program fails: " + attached.result().diagnostics() + "\n" + p.describe());
        }
        var contract = attached.result().contracts().stream().filter(c -> c.name().equals(p.name()) && pkg.equals(c.packageName())).findFirst()
                .orElseThrow(() -> new BuildFailure("the Aiken toolchain built no contract " + p.name() + "\n" + p.describe()));
        String cborHex = contract.scriptCborHex();
        legs.aikenDescription = contract.descriptionJson();   // #245 r4 C118: the evaluated arms of a generated program
        AikenLeg.attachGenerated(legs, cborHex, program);
        AIKEN_PROGRAMS.add(program);
        FiveWayFuzzTest.TALLY.count("programs with the Aiken leg (builds)");
        return program;
    }

    /** A directory-name tag of processor options ({@code joust.traces=true}: {@code joust.traces}). */
    private static String optionsTag(Map<String, String> options) {
        var sb = new StringBuilder();
        new java.util.TreeMap<>(options).forEach((k, v) -> sb.append(sb.length() == 0 ? "" : "-").append(k).append("true".equals(v) ? "" : "_" + v));
        return sb.toString().replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** A refusal's feature, without its details: the words before "is not supported", and its milestone. */
    private static String feature(String m) {
        int cut = m.indexOf(" is not supported");
        String feature = (cut < 0 ? m : m.substring(0, cut)).replaceAll("^JSC14\\d\\d: ", "").replaceAll("\\s*\\([^)]*\\)", "");
        var milestone = java.util.regex.Pattern.compile("ADR-0026 (M\\d)").matcher(m);
        return feature + (milestone.find() ? " (" + milestone.group(1) + ")" : "");
    }
}
