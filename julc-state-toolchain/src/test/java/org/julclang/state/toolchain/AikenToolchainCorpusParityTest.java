package org.julclang.state.toolchain;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.dsl.JscMain;
import org.julclang.state.processor.JoustProcessor;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 D6 (M2c), review R6 on #242: the toolchain's two phases yield the processor path's artefacts, byte for byte,
 * for every .jsc contract of examples/dsl the Aiken backend builds: M1's and the sixteen M2 contracts (Crowdfund,
 * StdBytes, Coins, Wards, Dex, Pot, Council, Ratio, Stash, StashReader, Tips, Tipper, Stall, Kiosk, Inbox, Treasury),
 * whose assets, reads, maps and std modules {@link AikenToolchainParityTest} (examples:dsl-aiken's M1 build) does not
 * reach. The processor path is Gradle's, in process: {@code JscMain --onchain aiken --aiken-out}, then javac with the
 * JOUST and JuLC processors and the Aiken options, as gradle/joust-aiken.gradle passes them. Both trace levels. Every
 * hand-off file, build record and description must be equal, each contract's transition programs must be the JuLC build's
 * (#254 C140), and each contract's program manifest must name its own
 * script (review R5). Skipped without the pinned compiler, a failure under {@code joust.aiken.required}.
 */
class AikenToolchainCorpusParityTest {

    static final String PKG = "org/julclang/state/examples/dsl/";
    static final Path EXAMPLES = Path.of("../examples/dsl/src/main/jsc/" + PKG);
    static final List<String> M1 = List.of("Counter2", "Pledges", "Vectors", "Vault", "Escrow", "Oracle", "Guards", "Branches");
    static final List<String> M2 = List.of("Crowdfund", "StdBytes", "Coins", "Wards", "Dex", "Pot", "Council", "Ratio", "Stash",
            "StashReader", "Tips", "Tipper", "Stall", "Kiosk", "Inbox", "Treasury");

    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void theTwoPhasesYieldTheProcessorsArtefacts_forM1AndM2(boolean traces, @TempDir Path work) throws Exception {
        AikenCompiler compiler = AikenTestCompiler.find();
        assumeTrue(compiler != null, "Aiken " + AikenPins.COMPILER_VERSION + " is not available: " + AikenTestCompiler.missing());
        var corpus = new ArrayList<>(M1);
        corpus.addAll(M2);
        var files = new LinkedHashMap<String, String>();
        Path src = work.resolve("src/" + PKG);
        Files.createDirectories(src);
        for (String c : corpus) {
            files.put(PKG + c + ".jsc", Files.readString(EXAMPLES.resolve(c + ".jsc")));
            Files.copy(EXAMPLES.resolve(c + ".jsc"), src.resolve(c + ".jsc"));
            // Both paths get the committed ABI manifests (review C14 on #242): both check them.
            if (Files.exists(EXAMPLES.resolve(c + ".abi.json"))) {
                Files.copy(EXAMPLES.resolve(c + ".abi.json"), src.resolve(c + ".abi.json"));
                files.put(PKG + c + ".abi.json", Files.readString(EXAMPLES.resolve(c + ".abi.json")));
            }
        }

        // The processor path (Gradle's): generateJsc --onchain aiken, then compileJava with the Aiken options.
        Path java = work.resolve("java"), emitted = work.resolve("emitted"), aikenWork = work.resolve("aiken-work"), classes = work.resolve("classes");
        Files.createDirectories(aikenWork);
        Files.createDirectories(classes);
        assertEquals(0, JscMain.run(new String[]{work.resolve("src").toString(), java.toString(), "--onchain", "aiken", "--aiken-out",
                emitted.toString()}), "jsc --onchain aiken");
        var units = new ArrayList<JavaFileObject>();
        try (Stream<Path> s = Files.walk(java)) {
            for (Path p : s.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String text = Files.readString(p);
                units.add(new SimpleJavaFileObject(URI.create("string:///" + java.relativize(p)), JavaFileObject.Kind.SOURCE) {
                    @Override
                    public CharSequence getCharContent(boolean ignore) {
                        return text;
                    }
                });
            }
        }
        var args = new ArrayList<>(List.of("-d", classes.toString(), "-s", classes.toString(), "-implicit:class", "-parameters",
                "-classpath", System.getProperty("java.class.path"), "-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted,
                "-Ajoust.aiken.compiler=" + compiler.binary(), "-Ajoust.aiken.work=" + aikenWork));
        if (traces) args.add("-Ajoust.traces=true");
        var diags = new DiagnosticCollector<JavaFileObject>();
        var task = ToolProvider.getSystemJavaCompiler().getTask(null, null, diags, args, null, units);
        task.setProcessors(List.of(new JoustProcessor(), new org.julclang.processor.JulcAnnotationProcessor()));
        boolean compiled = task.call();
        var errors = diags.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR).map(d -> d.getMessage(null))
                .collect(Collectors.toList());
        assertTrue(compiled && errors.isEmpty(), String.join("\n", errors));

        // The toolchain: phase one, the compiler, phase two.
        AikenToolchain.Built built = AikenToolchain.build(files, traces ? Map.of("joust.traces", "true") : Map.of());
        assertTrue(built.ok(), built.result().diagnostics().toString());
        assertEquals(corpus.size(), built.pending().size(), "every contract waits for its Aiken script");
        AikenToolchain.Attached attached = AikenToolchain.compileAndAttach(built, compiler, work.resolve("toolchain-aiken"));
        assertTrue(attached.result().ok(), attached.result().diagnostics().toString());

        var written = new TreeSet<String>();
        try (Stream<Path> s = Files.walk(classes.resolve("META-INF"))) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                String rel = classes.relativize(p).toString().replace('\\', '/');
                if (rel.startsWith("META-INF/plutus/") || rel.startsWith("META-INF/joust/onchain/")) written.add(rel);
            }
        }
        assertEquals(written, new TreeSet<>(attached.resources().keySet()), "the hand-off files and build records of both paths");
        var problems = new ArrayList<String>();
        attached.resources().forEach((path, text) -> {
            try {
                if (!Files.readString(classes.resolve(path)).equals(text)) problems.add(path + " differs");
            } catch (Exception e) {
                problems.add(path + ": " + e);
            }
        });
        var sizes = new TreeMap<String, Integer>();
        for (Toolchain.Contract c : attached.result().contracts()) {
            String fq = c.packageName() + "." + c.name();
            BuildRecord r = BuildRecord.parse(Files.readString(classes.resolve("META-INF/joust/onchain/" + fq + ".json")));
            if (!r.traceLevel().equals(built.traceLevel().flag())) problems.add(fq + ": the record's trace level " + r.traceLevel());
            if (!c.scriptHash().isEmpty() && !c.scriptHash().equals(r.scriptHash())) problems.add(fq + ": script hash " + c.scriptHash() + " != " + r.scriptHash());
            if (c.scriptCborHex().isEmpty()) problems.add(fq + ": no script after phase two");
            if (!Files.readString(classes.resolve("META-INF/joust/" + fq + ".json")).equals(c.descriptionJson())) problems.add(fq + ": the description differs");
            problems.addAll(AikenToolchainParityTest.manifestProblems(c));
            sizes.put(c.name(), c.scriptSizeBytes());
        }
        // #254 C140 (#245): each contract's transition programs (the runtime runs them, D2/D3) are the JuLC build's of the
        // same files, program for program, for M1 and M2 at this trace level; phase one warned about none.
        var julcFiles = new LinkedHashMap<String, String>();
        files.forEach((path, text) -> {
            if (!path.endsWith(".abi.json")) julcFiles.put(path, text);
        });
        Toolchain.Result julc = Toolchain.build(julcFiles, traces ? Map.of("joust.traces", "true") : Map.of());
        assertTrue(julc.ok(), julc.diagnostics().toString());
        if (built.result().diagnostics().stream().anyMatch(d -> d.message().contains("not compiled"))) {
            problems.add("phase one did not compile a transition program: " + built.result().diagnostics());
        }
        for (Toolchain.Contract c : attached.result().contracts()) {
            Toolchain.Contract j = julc.contracts().stream().filter(x -> x.name().equals(c.name())).findFirst().orElse(null);
            if (j == null) {
                problems.add(c.name() + ": not in the JuLC build");
            } else if (!j.transitions().equals(c.transitions())) {
                problems.add(c.name() + ": the transition programs differ from the JuLC build's (" + j.transitions().keySet() + " vs "
                        + (c.transitions() == null ? null : c.transitions().keySet()) + ")");
            }
        }
        assertEquals(List.of(), problems);
        assertTrue(sizes.keySet().containsAll(M2), sizes.keySet().toString());
        System.out.println("[M2c toolchain corpus traces=" + traces + "] " + sizes.size() + " contracts, hand-off files, build records and"
                + " descriptions byte-identical to the processor path's: " + sizes);
    }

    /** The manifest's {@code "key": "value"} string field, or null. */
    static String field(String json, String key) {
        var m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }
}
