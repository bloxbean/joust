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
 * for every .jsc contract of examples/dsl the Aiken backend builds: M1's, the sixteen M2 contracts (Crowdfund,
 * StdBytes, Coins, Wards, Dex, Pot, Council, Ratio, Stash, StashReader, Tips, Tipper, Stall, Kiosk, Inbox, Treasury),
 * whose assets, reads, maps and std modules {@link AikenToolchainParityTest} (examples:dsl-aiken's M1 build) does not
 * reach, and (M3c) the thirty M3 contracts of ADR-0026 §8 (owned objects with moves and admits, keyed objects, batched
 * intents, the purpose handlers, stakeSelf and migration), which import M1 and M2 contracts (Oracle) and each other.
 * Per contract also (M3c): the pin the processor wrote ({@code <Holder>Aiken}) equals the toolchain's and names the
 * script's hash, and the hand-off's hash, the build record's, the description's {@code x-joust.onchain.scriptHash} and
 * the toolchain's are one value, the hash of the unapplied script (recomputed here from the script's bytes). The processor path is Gradle's, in process: {@code JscMain --onchain aiken --aiken-out}, then javac with the
 * JOUST and JuLC processors and the Aiken options, as gradle/joust-aiken.gradle passes them. Both trace levels. Every
 * hand-off file, build record and description must be equal, and each contract's program manifest must name its own
 * script (review R5). Skipped without the pinned compiler, a failure under {@code joust.aiken.required}.
 */
class AikenToolchainCorpusParityTest {

    static final String PKG = "org/julclang/state/examples/dsl/";
    static final Path EXAMPLES = Path.of("../examples/dsl/src/main/jsc/" + PKG);
    static final List<String> M1 = List.of("Counter2", "Pledges", "Vectors", "Vault", "Escrow", "Oracle", "Guards", "Branches");
    static final List<String> M2 = List.of("Crowdfund", "StdBytes", "Coins", "Wards", "Dex", "Pot", "Council", "Ratio", "Stash",
            "StashReader", "Tips", "Tipper", "Stall", "Kiosk", "Inbox", "Treasury");
    /** ADR-0026 §8's M3 list (r4), every one in examples/dsl. */
    static final List<String> M3 = List.of("Bank", "Market", "Twin", "Jar", "Pool", "Registry", "Ferry", "Vouch", "Keys", "Members",
            "CounterV1", "Guardrail", "OwnedIntents", "TallyV1", "TallyV2", "CounterV2", "Mix", "Mixed", "RelayV1", "RelayV2", "TwinReader",
            "Desk", "StakedCounterV1", "StakedCounterV2", "StakedDesk", "StakedQueue", "StakedVault", "Steward", "Guild", "Studio", "StakedMint");
    /** ADR-0026 §8's M4 list (BigMap state, the .jsc library Shop imports), every one in examples/dsl. */
    static final List<String> M4 = List.of("Points", "Token", "Ledger", "Shelf", "Bounds", "Locker", "Safes", "Armory", "MapInbox",
            "MapVotes", "Shop");
    /** M4: the .jsc libraries the corpus imports (no contract of their own: their code is in their importers' modules). */
    static final List<String> LIBRARIES = List.of("fees");

    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void theTwoPhasesYieldTheProcessorsArtefacts_forM1M2M3AndM4(boolean traces, @TempDir Path work) throws Exception {
        AikenCompiler compiler = AikenTestCompiler.find();
        assumeTrue(compiler != null, "Aiken " + AikenPins.COMPILER_VERSION + " is not available: " + AikenTestCompiler.missing());
        var corpus = new ArrayList<>(M1);
        corpus.addAll(M2);
        corpus.addAll(M3);
        corpus.addAll(M4);
        var files = new LinkedHashMap<String, String>();
        Path src = work.resolve("src/" + PKG);
        Files.createDirectories(src);
        for (String l : LIBRARIES) {
            files.put(PKG + l + ".jsc", Files.readString(EXAMPLES.resolve(l + ".jsc")));
            Files.copy(EXAMPLES.resolve(l + ".jsc"), src.resolve(l + ".jsc"));
        }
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
        // examples/dsl's processor option (its build.gradle): M3's contracts with vote and propose handlers need it under
        // JuLC (ADR-0010's CIP-57 vocabulary gap); the Aiken path is given it as the M3 contracts' builds are.
        args.add("-Ajulc.blueprint=false");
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
        // M3c: one pin per contract, the processor's (javac's -s directory) equal to the toolchain's.
        assertEquals(corpus.size(), attached.sources().size(), "one pin per contract: " + attached.sources().keySet());
        attached.sources().forEach((path, text) -> {
            try {
                if (!Files.readString(classes.resolve(path)).equals(text)) problems.add(path + " differs from the processor's pin");
            } catch (Exception e) {
                problems.add(path + ": " + e);
            }
        });
        var sizes = new TreeMap<String, Integer>();
        for (Toolchain.Contract c : attached.result().contracts()) {
            String fq = c.packageName() + "." + c.name();
            BuildRecord r = BuildRecord.parse(Files.readString(classes.resolve("META-INF/joust/onchain/" + fq + ".json")));
            problems.addAll(oneHash(c, r, attached.sources(), Files.readString(classes.resolve("META-INF/plutus/"
                    + c.packageName().replace('.', '/') + "/" + c.validatorName() + ".plutus.json"))));
            if (!r.traceLevel().equals(built.traceLevel().flag())) problems.add(fq + ": the record's trace level " + r.traceLevel());
            if (!c.scriptHash().isEmpty() && !c.scriptHash().equals(r.scriptHash())) problems.add(fq + ": script hash " + c.scriptHash() + " != " + r.scriptHash());
            if (c.scriptCborHex().isEmpty()) problems.add(fq + ": no script after phase two");
            if (!Files.readString(classes.resolve("META-INF/joust/" + fq + ".json")).equals(c.descriptionJson())) problems.add(fq + ": the description differs");
            problems.addAll(AikenToolchainParityTest.manifestProblems(c));
            sizes.put(c.name(), c.scriptSizeBytes());
        }
        // #242 r8 V412 (#254 C140): the transition programs are the JuLC build's of the same files, program for program.
        var plain = new LinkedHashMap<String, String>();
        files.forEach((p, t) -> {
            if (!p.endsWith(".abi.json")) plain.put(p, t);
        });
        Toolchain.Result julc = Toolchain.build(plain, traces ? Map.of("joust.traces", "true") : Map.of());
        assertTrue(julc.ok(), julc.diagnostics().toString());
        if (built.result().diagnostics().stream().anyMatch(d -> d.message().contains("not compiled"))) {
            problems.add("phase one did not compile a transition program: " + built.result().diagnostics());
        }
        int programs = 0;
        for (Toolchain.Contract c : attached.result().contracts()) {
            Toolchain.Contract j = julc.contracts().stream().filter(x -> x.name().equals(c.name())).findFirst().orElse(null);
            if (j == null) problems.add(c.name() + ": not in the JuLC build");
            else if (!j.transitions().equals(c.transitions())) problems.add(c.name() + ": the transition programs differ from the JuLC build's");
            else programs += j.transitions().size();
        }
        assertEquals(List.of(), problems);
        assertTrue(sizes.keySet().containsAll(M2), sizes.keySet().toString());
        assertTrue(sizes.keySet().containsAll(M3), sizes.keySet().toString());
        assertTrue(sizes.keySet().containsAll(M4), sizes.keySet().toString());
        // M4 (the coordinator's C160 rule for libraries): Shop's build record names fees.jsc with the SHA-256 of the file.
        BuildRecord shop = BuildRecord.parse(Files.readString(classes.resolve("META-INF/joust/onchain/org.julclang.state.examples.dsl.Shop.json")));
        assertEquals(new TreeSet<>(List.of("org.julclang.state.examples.dsl.Fees")), shop.libraries().keySet(), "Shop's .jsc libraries");
        assertEquals(sha256(files.get(PKG + "fees.jsc")), shop.libraries().get("org.julclang.state.examples.dsl.Fees").sha256());
        System.out.println("[M2c toolchain corpus traces=" + traces + "] " + programs + " transition programs, the JuLC build's");
        System.out.println("[M2c toolchain corpus traces=" + traces + "] " + sizes.size() + " contracts, hand-off files, build records and"
                + " descriptions byte-identical to the processor path's: " + sizes);
        var m3 = new TreeMap<String, Integer>();
        for (String c : M3) m3.put(c, sizes.get(c));
        System.out.println("[M3c toolchain corpus traces=" + traces + "] " + m3.size() + " M3 contracts: hand-off files, build records,"
                + " descriptions and pins byte-identical to the processor path's; one unapplied hash each: " + m3);
    }

    /**
     * M3c: the hash of the unapplied script, recomputed from the hand-off's CBOR, is the hand-off's, the build record's,
     * the description's {@code x-joust.onchain.scriptHash}, the pin's {@code SCRIPT_HASH} and the toolchain's. Empty when
     * they are one value.
     */
    static List<String> oneHash(Toolchain.Contract c, BuildRecord r, Map<String, String> pins, String handOff) throws Exception {
        var problems = new ArrayList<String>();
        String fq = c.packageName() + "." + c.name();
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var h = json.readTree(handOff);
        String cbor = h.get("cborHex").asText();
        String computed = com.bloxbean.cardano.client.util.HexUtil.encodeHexString(
                com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder().cborHex(cbor).build().getScriptHash());
        if (!cbor.equals(c.scriptCborHex())) problems.add(fq + ": the toolchain's script is not the hand-off's");
        // A contract with params: its hand-off and the toolchain name no hash (the deployed one is the applied script's);
        // the record, the description and the pin still name the unapplied one.
        var xj = json.readTree(c.descriptionJson()).path("x-joust");
        boolean params = xj.has("params") && !xj.get("params").isNull();
        String handOffHash = h.path("hash").asText();
        if (!(params ? handOffHash.isEmpty() : computed.equals(handOffHash))) problems.add(fq + ": the hand-off's hash \"" + handOffHash + "\" (params " + params + "), unapplied " + computed);
        if (!computed.equals(r.scriptHash())) problems.add(fq + ": the build record's hash " + r.scriptHash() + " != " + computed);
        if (!(params ? c.scriptHash().isEmpty() : computed.equals(c.scriptHash()))) problems.add(fq + ": the toolchain's hash \"" + c.scriptHash() + "\" (params " + params + "), unapplied " + computed);
        var onchain = xj.path("onchain");
        if (!"aiken".equals(onchain.path("backend").asText()) || !computed.equals(onchain.path("scriptHash").asText())) {
            problems.add(fq + ": the description's x-joust.onchain " + onchain + " does not name the aiken script " + computed);
        }
        String pin = pins.get((c.packageName() + "." + c.validatorName()).replace('.', '/') + "Aiken.java");
        if (pin == null || !pin.contains("SCRIPT_HASH = \"" + computed + "\";")) problems.add(fq + ": no pin naming " + computed);
        return problems;
    }

    /** The manifest's {@code "key": "value"} string field, or null. */
    static String field(String json, String key) {
        var m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    /** The lower-case hex SHA-256 of {@code text}'s UTF-8 bytes. */
    static String sha256(String text) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
}
