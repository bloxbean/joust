package org.julclang.state.examples.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.julclang.state.aiken.AikenBuild;
import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.aiken.AikenPins;
import org.julclang.state.aiken.AikenResources;
import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.BuildRecord;
import org.julclang.state.runtime.ValidatorScripts;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.RecordComponent;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 M1's exit checks for the contracts examples/dsl-aiken builds, beyond the scenarios' verdict equality
 * ({@link AikenLegs}):
 * <ul>
 *   <li><b>I6</b> off-chain unchanged: the descriptions are examples/dsl's but for {@code x-joust.onchain}; the generated
 *       clients are the same files but for their spec's {@code .onchain("aiken")}; the generated Java differs only by the Aiken mark (the {@code @OnchainBinding}
 *       annotation, fully qualified, and the Javadoc's line for readers); the message maps are the same;
 *       the holder declares exactly the JuLC validator's wire types.</li>
 *   <li><b>I1</b> wire identity: every wire record (state, records, redeemers, lifecycle) has the same components, with
 *       the same types, as the JuLC build's (loaded apart, by path), so the generated client encodes the same data for
 *       both; each accepted scenario transaction is the Aiken validator decoding and producing that data.</li>
 *   <li><b>I5</b> one script per contract: the script ValidatorScripts loads beside the holder is the Aiken blueprint's
 *       (same hash), the only one, not the JuLC script; the build record is present and states the pins.</li>
 *   <li><b>I4</b> reproducible: the kept project rebuilt in two fresh directories, offline, gives the recorded hashes
 *       (the pinned hashes of {@code fixtures/aiken/m1.json}, at both trace levels, are {@link AikenHashFixtureTest}'s).</li>
 *   <li>the <b>verdict summary</b>: every contract's scenarios ran on both legs, none disagreed (runs last).</li>
 * </ul>
 */
@Order(Integer.MAX_VALUE - 1)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AikenParityTest {

    static final String PKG = "org.julclang.state.examples.dsl";
    static final String PKG_PATH = PKG.replace('.', '/');
    static final List<String> CONTRACTS = List.of(AikenLegs.prop("joust.aiken.contracts").split(","));
    /** The contracts with scenarios in this module (verdict equality here and the mutation run). */
    static final List<String> SCENARIOS = List.of(AikenLegs.prop("joust.aiken.scenarios").split(","));
    static final Path JULC_GEN = Path.of(AikenLegs.prop("joust.julc.generated"));
    /** The probes' JuLC build (this module's probe source set; examples/dsl is the contracts' JuLC build). */
    static final Path JULC_PROBE_GEN = Path.of(AikenLegs.prop("joust.julc.probe.generated"));
    static final Path JULC_PROBE_JSC = Path.of(AikenLegs.prop("joust.julc.probe.jsc"));

    /** Where {@code contract}'s JuLC build put its generated .jsc sources and message map. */
    static Path julcJsc(String contract) {
        return AikenLegs.probe(contract) ? JULC_PROBE_JSC : JULC_JSC;
    }

    static Path julcGen(String contract) {
        return AikenLegs.probe(contract) ? JULC_PROBE_GEN : JULC_GEN;
    }
    static final Path AIKEN_GEN = Path.of(AikenLegs.prop("joust.aiken.generated"));
    static final Path JULC_JSC = Path.of(AikenLegs.prop("joust.julc.jsc"));
    static final Path AIKEN_JSC = Path.of(AikenLegs.prop("joust.aiken.jsc"));
    static final Path WORK = Path.of(AikenLegs.prop("joust.aiken.work"));
    static final boolean TRACES = Boolean.getBoolean("joust.aiken.traces");
    /**
     * ADR-0026 D3a (r9): the Aiken mark is julc-state-dsl's {@code @OnchainBinding(backend = "aiken", sha256 = ...)} on the
     * contract class, fully qualified with no import (#230 r5 D19); with the Javadoc's line for readers, the only lines
     * that name it.
     */
    static final String MARKER = "OnchainBinding";

    static String read(Path p) {
        try {
            return Files.readString(p);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static JsonNode json(String text) {
        try {
            return AikenLegs.JSON.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The emitter's module name: the contract's name in snake case (StashReader: stash_reader; Counter2: counter2). */
    static String module(String contract) {
        return contract.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(java.util.Locale.ROOT);
    }

    /** The blueprint title of a contract's validator: {@code <package path>/<module>/script.<module>} (r28, Binding.validatorModule). */
    static String title(String contract) {
        return PKG.replace('.', '/') + "/" + module(contract) + "/script." + module(contract);
    }

    /** The project path of a contract's validator module: {@code validators/<package path>/<module>/script.ak}. */
    static String validatorPath(String contract) {
        return "validators/" + PKG.replace('.', '/') + "/" + module(contract) + "/script.ak";
    }

    // ------------------------------------------------------------------ I6

    @Test
    @Order(1)
    void i6_theDescriptionsAreExamplesDslsButForTheBackendField() throws Exception {
        for (String c : CONTRACTS) {
            String res = "META-INF/joust/" + PKG + "." + c + ".json";
            JsonNode julc = AikenLegs.JSON.readTree(read(AikenLegs.JULC_CLASSES.resolve(res)));
            JsonNode aiken = AikenLegs.JSON.readTree(read(AikenLegs.AIKEN_CLASSES.resolve(res)));
            assertFalse(julc.path("x-joust").has("onchain"), c + ": a JuLC build's description has no backend field (§7)");
            // #230 final pass D38: the backend, and the hash of the unapplied script the Aiken build wrote beside it.
            String cbor = AikenLegs.JSON.readTree(read(AikenLegs.AIKEN_CLASSES.resolve("META-INF/plutus/" + PKG.replace('.', '/') + "/"
                    + c + "Validator.plutus.json"))).get("cborHex").asText();
            String hash = com.bloxbean.cardano.client.util.HexUtil.encodeHexString(
                    com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder().cborHex(cbor).build().getScriptHash());
            assertEquals(AikenLegs.JSON.readTree("{\"backend\":\"aiken\",\"scriptHash\":\"" + hash + "\"}"),
                    aiken.path("x-joust").path("onchain"), c);
            ((ObjectNode) aiken.get("x-joust")).remove("onchain");
            assertEquals(julc, aiken, c + ": the descriptions differ beyond x-joust.onchain");
        }
    }

    static final String ONCHAIN_AIKEN = ".onchain(\"aiken\")";

    @Test
    @Order(2)
    void i6_theClientsAreTheSameFiles_andTheGeneratedJavaDiffersOnlyByTheMark() {
        // The probes too (#234 review r4, C20): their JuLC build is this module's probe source set.
        for (String c : java.util.stream.Stream.of(CONTRACTS, AikenLegs.PROBES, AikenLegs.LEG_PROBES).flatMap(List::stream).toList()) {
            // The client differs only by its spec's backend (#230 r6: the runtime then loads the script only when the
            // Aiken build's pin vouches for it): exactly one `.onchain("aiken")`, after SPEC's constructor.
            String client = PKG_PATH + "/" + c + "Client.java";
            String julcClient = read(julcGen(c).resolve(client)), aikenClient = read(AIKEN_GEN.resolve(client));
            assertFalse(julcClient.contains(".onchain("), c + "Client: a JuLC client names no backend");
            assertEquals(1, aikenClient.split(java.util.regex.Pattern.quote(ONCHAIN_AIKEN), -1).length - 1, c + "Client: one backend");
            assertTrue(aikenClient.lines().anyMatch(l -> l.contains(" SPEC = ") && l.endsWith(")" + ONCHAIN_AIKEN + ";")),
                    c + "Client: the backend ends SPEC's declaration");
            assertEquals(julcClient, aikenClient.replace(ONCHAIN_AIKEN, ""), c + "Client differs beyond its spec's backend");
            String java = PKG_PATH + "/" + c + ".java";
            String julc = read(julcJsc(c).resolve(java)), aiken = read(AIKEN_JSC.resolve(java));
            assertFalse(julc.contains(MARKER), c);
            assertTrue(aiken.contains("\n@org.julclang.state.api.OnchainBinding(backend = \"aiken\", sha256 = \""), c + ": generated without the Aiken mark");
            assertEquals(2, aiken.lines().filter(l -> l.contains(MARKER)).count(), c + ": the annotation and the note (no import)");
            assertEquals(julc, withoutMarker(aiken), c + ".java differs beyond the Aiken mark");
            // The message maps (#242 r10 C165, C166): the Aiken map is the JuLC map, compared as whole JSON trees (version,
            // source, java and messages included), with every row's Java line moved down by the Aiken build's two added lines
            // (the Javadoc line and the mark), plus exactly one row (#242 r8 V411): the mark's own line, mapped where the
            // @StateContract annotation it marks maps; the source-map comment between them maps the same way. Every row of
            // both maps is exactly three integers (no coercion).
            String map = PKG_PATH + "/" + c + ".jscmap.json";
            JsonNode jm = json(read(julcJsc(c).resolve(map))), am = json(read(AIKEN_JSC.resolve(map)));
            sameMap(c, julc, aiken, jm, am);
        }
    }

    /**
     * #242 r10 C165, C166, on Counter2's maps: the check passes on them as built, and refuses Codex's cases, each on a copy:
     * the mark's row with a string column or a fourth field, another version or java path, and a mark at the comment's
     * position while the annotation maps elsewhere.
     */
    @Test
    @Order(2)
    void i6_theMapCheck_refusesMalformedRows_otherFields_andAMarkNotWhereItsAnnotationMaps() {
        String c = "Counter2";
        String java = PKG_PATH + "/" + c + ".java", map = PKG_PATH + "/" + c + ".jscmap.json";
        String julc = read(julcJsc(c).resolve(java)), aiken = read(AIKEN_JSC.resolve(java));
        ObjectNode jm = (ObjectNode) json(read(julcJsc(c).resolve(map))), am = (ObjectNode) json(read(AIKEN_JSC.resolve(map)));
        sameMap(c, julc, aiken, jm, am);
        int mark = aiken.lines().toList().indexOf(aiken.lines().filter(l -> l.startsWith("@org.julclang.state.api.OnchainBinding(")).findFirst().orElseThrow()) + 1;
        int markRow = -1;
        for (int i = 0; i < am.get("lines").size(); i++) if (am.get("lines").get(i).get(0).intValue() == mark) markRow = i;
        assertTrue(markRow >= 0, "the mark's row");
        int mr = markRow;
        java.util.function.Consumer<java.util.function.BiConsumer<ObjectNode, ObjectNode>> refused = edit -> {
            ObjectNode j = jm.deepCopy(), a = am.deepCopy();
            edit.accept(j, a);
            assertThrows(AssertionError.class, () -> sameMap(c, julc, aiken, j, a));
        };
        refused.accept((j, a) -> ((com.fasterxml.jackson.databind.node.ArrayNode) a.get("lines").get(mr)).set(1,
                com.fasterxml.jackson.databind.node.TextNode.valueOf(a.get("lines").get(mr).get(1).asText())));
        refused.accept((j, a) -> ((com.fasterxml.jackson.databind.node.ArrayNode) a.get("lines").get(mr)).add(0));
        refused.accept((j, a) -> a.put("version", 3));
        refused.accept((j, a) -> a.put("java", "elsewhere/" + c + ".java"));
        // C166: the annotation (the mark's line + 2) maps to another column than the comment, in both maps; the mark keeps
        // the comment's position.
        refused.accept((j, a) -> {
            for (var t : List.of(j, a)) {
                int line = t == j ? mark : mark + 2;   // the JuLC annotation sits two lines higher
                for (JsonNode row : t.get("lines")) {
                    if (row.get(0).intValue() == line) ((com.fasterxml.jackson.databind.node.ArrayNode) row).set(2, com.fasterxml.jackson.databind.node.IntNode.valueOf(row.get(2).intValue() + 1));
                }
            }
        });
    }

    @Test
    @Order(2)
    void i6_theTransitionProgramsAreExamplesDsls() {
        // #234 review C8: the portable transition programs (ADR-0015 M4) generated from both lowerings are the same.
        var julc = org.julclang.state.processor.AikenCheckIds.transitions(JULC_JSC, PKG_PATH, CONTRACTS);
        var aiken = org.julclang.state.processor.AikenCheckIds.transitions(AIKEN_JSC, PKG_PATH, CONTRACTS);
        assertEquals(new java.util.TreeSet<>(CONTRACTS), julc.keySet(), "transition programs of examples/dsl's lowering");
        for (String c : CONTRACTS) {
            assertFalse(julc.get(c).methods().isEmpty(), c);
            assertEquals(julc.get(c), aiken.get(c), c + ": the transition program differs between the backends");
        }
    }

    /**
     * #242 r10 C165, C166: the Aiken build's message map is the JuLC build's, compared as whole JSON trees, every row's Java
     * line moved down by the two added lines (the Javadoc line and the mark), plus exactly one row: the mark's line, where
     * the @StateContract annotation it marks maps (the source-map comment between them mapping the same way).
     */
    static void sameMap(String c, String julc, String aiken, JsonNode jm, JsonNode am) {
        rows(jm, c + " (JuLC)");
        rows(am, c + " (Aiken)");
        final int shift = 2;
        assertEquals(shift, aiken.lines().count() - julc.lines().count(), c + ": the Aiken build adds two lines");
        List<String> aikenLines = aiken.lines().toList();
        int mark = -1;
        for (int i = 0; i < aikenLines.size(); i++) {
            if (aikenLines.get(i).startsWith("@org.julclang.state.api.OnchainBinding(")) {
                assertEquals(-1, mark, c + ": one mark");
                mark = i + 1;
            }
        }
        assertTrue(mark > 0, c + ": the mark's line");
        int markLine = mark, commentLine = mark + 1, annotationLine = mark + 2;
        assertTrue(aikenLines.get(commentLine - 1).startsWith("// ") && aikenLines.get(annotationLine - 1).startsWith("@StateContract"),
                c + ": the mark, then the @StateContract line's source-map comment, then the annotation");
        ObjectNode expected = jm.deepCopy();
        var shifted = new ArrayList<JsonNode>();
        for (JsonNode row : jm.get("lines")) {
            var r = AikenLegs.JSON.createArrayNode();
            r.add(row.get(0).intValue() + shift).add(row.get(1).intValue()).add(row.get(2).intValue());
            shifted.add(r);
        }
        JsonNode annotation = shifted.stream().filter(r -> r.get(0).intValue() == annotationLine).findFirst()
                .orElseThrow(() -> new AssertionError(c + ": the @StateContract annotation is not mapped"));
        JsonNode comment = shifted.stream().filter(r -> r.get(0).intValue() == commentLine).findFirst()
                .orElseThrow(() -> new AssertionError(c + ": the @StateContract line's comment is not mapped"));
        assertEquals(annotation.get(1), comment.get(1), c + ": the comment maps where the annotation does");
        assertEquals(annotation.get(2), comment.get(2), c + ": the comment maps where the annotation does");
        var markRow = AikenLegs.JSON.createArrayNode().add(markLine).add(annotation.get(1).intValue()).add(annotation.get(2).intValue());
        int at = 0;
        while (at < shifted.size() && shifted.get(at).get(0).intValue() < markLine) at++;
        assertTrue(at == shifted.size() || shifted.get(at).get(0).intValue() > markLine, c + ": the JuLC map has no row at the mark's line");
        shifted.add(at, markRow);
        expected.set("lines", AikenLegs.JSON.createArrayNode().addAll(shifted));
        assertEquals(expected, am, c + ".jscmap.json: the JuLC map shifted by two lines, plus the mark's row " + markRow);
    }

    /** #242 r10 C165: every row of a source map's {@code lines} is exactly three integers ({@code [java, line, col]}). */
    static void rows(JsonNode map, String what) {
        assertTrue(map.get("lines") != null && map.get("lines").isArray(), what + ": lines");
        for (JsonNode row : map.get("lines")) {
            assertTrue(row.isArray() && row.size() == 3 && row.get(0).isInt() && row.get(1).isInt() && row.get(2).isInt(),
                    what + ": a row of three integers, not " + row);
        }
    }

    /** The generated Java with the mark's lines taken out (the mark is the only Aiken-specific text). */
    static String withoutMarker(String java) {
        var out = new StringBuilder();
        for (String line : java.split("\n", -1)) {
            if (!line.contains(MARKER)) out.append(line).append('\n');
        }
        String s = out.toString();
        return s.substring(0, s.length() - 1);
    }

    @Test
    @Order(3)
    void i6_theHolderDeclaresTheJulcValidatorsWireTypes() {
        for (String c : CONTRACTS) {
            String v = PKG_PATH + "/" + c + "Validator.java";
            List<String> julc = declarations(read(JULC_GEN.resolve(v))), aiken = declarations(read(AIKEN_GEN.resolve(v)));
            assertFalse(julc.isEmpty(), c);
            assertEquals(julc, aiken, c + "Validator: the holder's wire types differ from the JuLC validator's");
            assertFalse(read(AIKEN_GEN.resolve(v)).contains("@SpendingValidator") || read(AIKEN_GEN.resolve(v)).contains("@MultiValidator"),
                    c + "Validator: the holder carries a JuLC validator annotation");
        }
    }

    /** The nested record, sealed interface and constant declarations of a validator source, in order. */
    static List<String> declarations(String source) {
        var out = new ArrayList<String>();
        for (String line : source.split("\n")) {
            String s = line.strip();
            if (s.startsWith("public record ") || s.startsWith("public sealed interface ")
                    || (s.startsWith("public static final ") && s.contains("="))) {
                out.add(s);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ I1

    /** examples/dsl's classes, child-first for the contracts' package (they share names with this module's). */
    static ClassLoader julcClasses() throws Exception {
        URL url = AikenLegs.JULC_CLASSES.toUri().toURL();
        return new URLClassLoader(new URL[]{url}, AikenParityTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.startsWith(PKG + ".")) return super.loadClass(name, resolve);
                synchronized (getClassLoadingLock(name)) {
                    Class<?> c = findLoadedClass(name);
                    if (c == null) c = findClass(name);
                    if (resolve) resolveClass(c);
                    return c;
                }
            }
        };
    }

    @Test
    @Order(4)
    void i1_everyWireRecordHasTheSameShapeAsTheJulcBuilds() throws Exception {
        ClassLoader julc = julcClasses();
        int records = 0;
        for (String c : CONTRACTS) {
            for (String owner : List.of(PKG + "." + c, PKG + "." + c + "Validator")) {
                Class<?> a = Class.forName(owner, false, AikenParityTest.class.getClassLoader());
                Class<?> j = Class.forName(owner, false, julc);
                assertNotSame(a, j, "the JuLC build's classes are loaded apart");
                Map<String, String> as = shapes(a), js = shapes(j);
                assertEquals(js, as, owner + ": the nested wire types differ");
                records += as.size();
            }
        }
        System.out.println("[aiken parity] I1: " + records + " nested wire types of " + CONTRACTS.size() + " contracts have the JuLC build's shape");
    }

    /** Each nested record (and sealed interface) of {@code owner}: its components and their generic types; permits in order. */
    static Map<String, String> shapes(Class<?> owner) {
        var out = new TreeMap<String, String>();
        for (Class<?> n : owner.getDeclaredClasses()) {
            if (n.isRecord()) {
                var parts = new ArrayList<String>();
                for (RecordComponent rc : n.getRecordComponents()) parts.add(rc.getName() + ":" + rc.getGenericType().getTypeName());
                out.put(n.getSimpleName(), String.join(", ", parts));
            } else if (n.isSealed()) {
                out.put(n.getSimpleName(), "permits " + Arrays.stream(n.getPermittedSubclasses()).map(Class::getSimpleName).toList());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ I5

    static Blueprint keptBlueprint() {
        return Blueprint.parse(read(AikenLegs.keptProject().resolve("plutus.json")));
    }

    @Test
    @Order(5)
    void i5_theScriptBesideTheHolderIsTheAikenOne_withTheBlueprintsHash_andTheBuildRecordStatesThePins() throws Exception {
        Blueprint bp = keptBlueprint();
        AikenCompiler cc = AikenCompiler.locate(Path.of(AikenLegs.prop("joust.aiken.compiler")));
        for (String c : CONTRACTS) {
            Class<?> holder = Class.forName(PKG + "." + c + "Validator");
            Blueprint.Validator v = bp.validator(title(c));
            // One script per contract (I5): the two resource paths JuLC's processor writes hold the same hand-off.
            String simple = read(AikenLegs.AIKEN_CLASSES.resolve("META-INF/plutus/" + c + "Validator.plutus.json"));
            String full = read(AikenLegs.AIKEN_CLASSES.resolve("META-INF/plutus/" + PKG_PATH + "/" + c + "Validator.plutus.json"));
            assertEquals(simple, full, c);
            JsonNode handOff = AikenLegs.JSON.readTree(full);
            assertEquals("PlutusScriptV3", handOff.get("type").asText(), c);
            String hash;
            if (v.parameterized()) {
                // A @Params contract (ADR-0009): ValidatorScripts refuses its unapplied script (its address would lock
                // funds), so the hand-off's script is compared, unapplied, with the blueprint's.
                assertThrows(IllegalArgumentException.class, () -> ValidatorScripts.load(holder), c + ": unapplied");
                hash = HexFormat.of().formatHex(com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder()
                        .cborHex(handOff.get("cborHex").asText()).build().getScriptHash());
            } else {
                hash = HexFormat.of().formatHex(ValidatorScripts.load(holder).getScriptHash());
            }
            assertEquals(v.hash(), hash, c + ": the hand-off's script is not the Aiken blueprint's");
            assertNotEquals(HexFormat.of().formatHex(com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder()
                    .cborHex(AikenLegs.julcCborHex(c)).build().getScriptHash()), hash, c + ": the JuLC script");
            // The build record (D6), outside the description namespace.
            var rec = BuildRecord.parse(read(AikenLegs.AIKEN_CLASSES.resolve(BuildRecord.resourcePath(PKG, c))));
            assertEquals(hash, rec.scriptHash(), c);
            assertEquals(cc.version(), rec.compilerVersion(), c);
            // AikenCompiler's grammar: the pin, bare or with a +<commit> build suffix (#234 review C2).
            String pin = java.util.regex.Pattern.quote(AikenPins.COMPILER_VERSION.replaceFirst("^v", ""));
            assertTrue(rec.compilerVersion().matches("v?" + pin + "(\\+[0-9A-Za-z]+)?"), c + ": " + rec.compilerVersion());
            assertEquals(sha256(cc.binary()), rec.compilerSha256(), c + ": the SHA-256 of the binary that ran");
            assertEquals(AikenPins.STDLIB_VERSION, rec.stdlibVersion(), c);
            assertEquals(AikenPins.STDLIB_TREE_HASH, rec.stdlibTreeHash(), c);
            assertEquals(AikenPins.joustVersion(), rec.joustVersion(), c);
            assertEquals(AikenResources.supportTreeHash(), rec.supportTreeHash(), c);
            assertEquals("compact", rec.traceLevel(), c);   // both builds (#230 review round 4, D7)
        }
        // Description consumers scan META-INF/joust/ non-recursively (F18): the records are one level down.
        try (Stream<Path> s = Files.list(AikenLegs.AIKEN_CLASSES.resolve("META-INF/joust"))) {
            assertEquals(CONTRACTS.size() + AikenLegs.PROBES.size() + AikenLegs.LEG_PROBES.size(), s.filter(p -> p.toString().endsWith(".json")).count(),
                    "one description per contract (and probe), no record among them");
        }
    }

    static String sha256(Path file) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }

    // ------------------------------------------------------------------ I4

    // #245 (CI, job 156529086412): over the suite's 10-minute default on the CI runner when it ran `aiken build` once per
    // contract. Each build now runs the compiler once (`aiken build` compiles every validator of the project; each hash is
    // read from that one checked blueprint), and the bound is explicit: 20 minutes, which fits the runner (the aiken job
    // allows 150). A build that does not finish in it still fails the test, as any other failure does.
    @org.junit.jupiter.api.Timeout(value = 20, unit = java.util.concurrent.TimeUnit.MINUTES)
    @Test
    @Order(6)
    void i4_twoFreshOfflineBuildsGiveTheRecordedHashes() throws Exception {
        AikenCompiler cc = AikenCompiler.locate(Path.of(AikenLegs.prop("joust.aiken.compiler")));
        var level = AikenCompiler.TraceLevel.COMPACT;   // both builds (#230 review round 4, D7)
        var hashes = new ArrayList<Map<String, String>>();
        for (int i = 0; i < 2; i++) {
            Path dir = Files.createTempDirectory("joust-aiken-i4-").resolve("project");
            copyProject(AikenLegs.keptProject(), dir);
            var built = new TreeMap<String, String>();
            // One compiler run per fresh build (it compiles every validator, with the pins and the support library checked),
            // each contract's hash read from that blueprint.
            var r = AikenBuild.compile(cc, dir, title(CONTRACTS.get(0)), PKG + "." + CONTRACTS.get(0) + "Validator", level);
            for (String c : CONTRACTS) built.put(c, r.blueprint().validator(title(c)).hash());
            hashes.add(built);
        }
        assertEquals(hashes.get(0), hashes.get(1), "two builds of the same project");
        for (String c : CONTRACTS) {
            var rec = BuildRecord.parse(read(AikenLegs.AIKEN_CLASSES.resolve(BuildRecord.resourcePath(PKG, c))));
            assertEquals(rec.scriptHash(), hashes.get(0).get(c), c + ": a fresh build of the kept project");
        }
        // The pinned hashes (default and traced) are AikenHashFixtureTest's.
    }

    /** The kept project's sources and vendored packages, without its build output. */
    static void copyProject(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.sorted(Comparator.naturalOrder()).toList()) {
                Path rel = from.relativize(p);
                String r = rel.toString().replace('\\', '/');
                if (r.equals("plutus.json") || (r.startsWith("build/") && !r.startsWith("build/packages"))) continue;
                Path t = to.resolve(rel.toString());
                if (Files.isDirectory(p)) Files.createDirectories(t);
                else Files.copy(p, t);
            }
        }
    }

    // ------------------------------------------------------------------ verdicts

    @Test
    @Order(7)
    void verdictEquality_everyContractRanOnBothLegs_andNoneDisagreed() throws Exception {
        // The scenarios normally ran before this class (junit-platform.properties orders it last); in a filtered run
        // (--tests), every scenario method that did not run is run here, through the launcher, so the verdicts, the
        // traces and the measurements cover the same evaluations whatever the filter (#230 review round 4, Codex D11: a
        // run of one Branches method left Walk(0)'s benchmark out). A method that ran is not run again.
        var ran = new java.util.HashSet<String>();
        for (AikenLegs.Run r : List.copyOf(AikenLegs.RUNS)) ran.add(r.source());
        var all = new java.util.TreeSet<>(SCENARIOS);
        all.addAll(AikenLegs.PROBES);
        var missing = Scenarios.methods(all).stream().filter(m -> !ran.contains(Scenarios.source(m))).toList();
        if (!missing.isEmpty()) {
            System.out.println("[aiken parity] " + missing.size() + " scenario methods had evaluated nothing on the legs: running them"
                    + " before the summary: " + missing.stream().map(Scenarios::source).toList());
            var r = Scenarios.runMethods(missing, false);
            assertEquals(List.of(), r.failures(), "scenario failures");
        }
        List<AikenLegs.Run> runs = List.copyOf(AikenLegs.RUNS);
        var tally = AikenLegs.tally(runs);
        var report = new StringBuilder("[aiken parity] verdict equality, per contract: evaluations on both legs (accepted, refused, traces compared)\n");
        int total = 0;
        for (var e : tally.entrySet()) {
            int[] t = e.getValue();
            total += t[0];
            report.append("  %-9s %6d  (%d accepted, %d refused, %d trace classes compared)%n".formatted(e.getKey(), t[0], t[1], t[2], t[3]));
        }
        report.append("  total     %6d, mismatches %d; %d contexts out of ledger order were evaluated as given;"
                .formatted(total, AikenLegs.MISMATCHES.size(), AikenLegs.REORDERED.get())
                + " %d refusals checked against the JVM's require key".formatted(AikenLegs.EXPECTED_CHECKED.get()));
        // #234 r10, r11 (C180, C185): the contexts the retargeting refuses, skipped, each occurrence listed (never counted as
        // equal), and gated below: any not on the expected list (none at M1) fails, whatever the remaining coverage.
        var skips = AikenLegs.UNTRANSLATED.all();
        report.append("%n[aiken parity] untranslated: %d contexts skipped (retarget refuses them)".formatted(skips.size()));
        skips.forEach(x -> report.append("%n[aiken parity]   untranslated ".formatted() + x));
        System.out.println(report);
        assertEquals(List.of(), org.julclang.state.testkit.Untranslated.problems(skips, AikenLegs.EXPECTED_UNTRANSLATED),
                "contexts the legs could not compare (the retargeting refuses them)");
        // #234 r13 C194: the observer's own failures (each failed its test too): none.
        assertEquals(List.of(), AikenLegs.OBSERVER_ERRORS, "the Aiken leg's observer failed");
        if (AikenLegs.RAW) {
            // ADR-0026 D10 rule 8 on the scenarios' arms (the four-way leg reports its own: aikenLegTest).
            var perList = new TreeMap<String, int[]>();
            var perContract = new TreeMap<String, int[]>();
            AikenLegs.RAW_TALLY.forEach((k, t) -> {
                String[] cl = k.split("\t");
                for (var m : List.of(perList.computeIfAbsent(cl[1], x -> new int[4]), perContract.computeIfAbsent(cl[0], x -> new int[4]))) {
                    for (int i = 0; i < 4; i++) m[i] += t[i];
                }
            });
            int edits = perList.values().stream().mapToInt(t -> t[0]).sum();
            var allArms = new java.util.TreeSet<>(AikenLegs.RAW_DONE);
            System.out.println("[aiken parity] raw: " + edits + " edited contexts over " + allArms.size() + " arms of " + perContract.size()
                    + " contracts; " + perList.values().stream().mapToInt(t -> t[2]).sum() + " accepted by the Aiken validator alone; "
                    + AikenLegs.RAW_REFUSE_MORE.size() + " refused by it alone in a D12 refuse-more class; " + AikenLegs.RAW_PROBLEMS.size() + " problems");
            perList.forEach((l, t) -> System.out.println("[aiken parity]   raw list " + l + ": " + t[0] + " edits, " + t[1] + " equal, " + t[2]
                    + " accepted by Aiken alone, " + t[3] + " refused by Aiken alone"));
            perContract.forEach((c, t) -> System.out.println("[aiken parity]   raw contract " + c + ": " + t[0] + " edits, " + t[1] + " equal"));
            AikenLegs.RAW_VACUOUS.forEach((k, n) -> System.out.println("[aiken parity]   raw vacuous " + k.replace("\t", " | ") + ": " + n[0]));
            System.out.println("[aiken parity] " + AikenLegs.basesSummary());
            AikenLegs.RAW_REFUSE_MORE.stream().sorted().forEach(x -> System.out.println("[aiken parity]   raw refuse-more: " + x));
            System.out.println("[aiken parity] raw I8 (#245 C86): " + AikenLegs.RAW_SAME_REFUSAL.get() + " edits both refuse naming the same check, "
                    + AikenLegs.RAW_I8_EXCEPTIONS.size() + " a D12 I8 exception");
            AikenLegs.RAW_I8_EXCEPTIONS.stream().sorted().forEach(x -> System.out.println("[aiken parity]   raw I8 exception: " + x));
            // #245 r7: the off-ledger bases (LedgerShape.unmintable: compared on verdicts only), each pinned exactly per build.
            AikenLegs.offLedgerRows("dsl-aiken").forEach(r -> System.out.println("[aiken parity]   OFF-LEDGER PIN\t" + r));
            new java.util.TreeSet<>(AikenLegs.OFF_LEDGER_REFUSED).forEach(r -> System.out.println("[aiken parity]   OFF-LEDGER REFUSED " + r));
            AikenLegs.RAW_PROBLEMS.addAll(AikenLegs.offLedgerProblems("dsl-aiken"));
            // #253 r7 C338 (b', the coordinator's ruling): the jointly accepted contexts that are no rule-8 base (the renaming
            // not one to one over the base pair's byte strings), on their own line, each pinned exactly per build.
            var nonInjective = AikenLegs.nonInjectiveRows("dsl-aiken");
            System.out.println("[aiken parity] non-injective bases: " + nonInjective.size()
                    + " jointly accepted contexts no rule-8 base (C338: no translated pair, no coverage; F67: each build's own edits judged)");
            nonInjective.forEach(r -> System.out.println("[aiken parity]   NON-INJECTIVE PIN\t" + r));
            AikenLegs.RAW_PROBLEMS.addAll(AikenLegs.nonInjectiveProblems("dsl-aiken"));
            // #253 r8 (ADR-0026 r37 F67): their own edits, per build, under the full verdict rule, by outcome (never coverage).
            System.out.println("[aiken parity] non-injective contexts' own edits: " + AikenLegs.NON_INJECTIVE_OUTCOMES.values().stream().mapToInt(Integer::intValue).sum()
                    + " evaluated per build (F67)");
            new java.util.TreeMap<>(AikenLegs.NON_INJECTIVE_OUTCOMES).forEach((k, n) -> System.out.println("[aiken parity]   NON-INJECTIVE EDITS " + k + ": " + n));
            // #253 r8 (ADR-0026 r36/r37 rule 8, F61, F63): every evaluated off-ledger context, its Aiken-only refusals and
            // both-refuse trace differences pinned per occurrence; the negative-quantity contexts' count pinned.
            System.out.println("[aiken parity] off-ledger contexts: " + AikenLegs.OFF_LEDGER_CONTEXTS.evaluated().values().stream().mapToInt(Integer::intValue).sum()
                    + " evaluated edits over " + AikenLegs.OFF_LEDGER_CONTEXTS.evaluated().size() + " arms, " + AikenLegs.OFF_LEDGER_CONTEXTS.size()
                    + " pinned occurrences; " + AikenLegs.OFF_LEDGER_LEDGER_EDITS.values().stream().mapToInt(Integer::intValue).sum()
                    + " edits of an off-ledger base judged as ledger contexts");
            AikenLegs.offLedgerEditRows("dsl-aiken").forEach(r -> System.out.println("[aiken parity]   OFF-LEDGER CONTEXT PIN\t" + r));
            AikenLegs.RAW_PROBLEMS.addAll(AikenLegs.offLedgerEditProblems("dsl-aiken"));
            System.out.println("[aiken parity] negative-quantity contexts: " + AikenLegs.NEGATIVE_QUANTITY.size() + " (no base; F63)");
            String nq = AikenLegs.negativeQuantityProblem("dsl-aiken");
            if (nq != null) AikenLegs.RAW_PROBLEMS.add(nq);
            // #245 r7: every name an off-ledger base excludes, proved unmintable on every MINT arm of its contract, both builds.
            AikenLegs.RAW_PROBLEMS.addAll(AikenLegs.mintProofs("dsl-aiken", x -> System.out.println("[aiken parity]   " + x)));
            AikenLegs.RAW_PROBLEMS.stream().sorted().forEach(x -> System.out.println("[aiken parity]   RAW PROBLEM: " + x));
            for (String l : org.julclang.state.testkit.RawCoverage.REQUIRED) {
                assertTrue(perList.containsKey(l) && perList.get(l)[0] > 0, "rule 8: no edited context for " + l);
            }
            // #234 final pass D44: the arms each contract has, from its description (not from the run), each with edits, and
            // every required list edited under every arm kind. Here: the contracts with scenarios in this module and its probe
            // (the M2 contracts' and probes' edits are the toolchain's four-way leg's, checked there).
            for (String c : java.util.stream.Stream.concat(SCENARIOS.stream(), AikenLegs.PROBES.stream()).toList()) {
                String name = "META-INF/joust/org.julclang.state.examples.dsl." + c + ".json";
                try (var in = getClass().getClassLoader().getResourceAsStream(name)) {
                    assertNotNull(in, "no description " + name);
                    AikenLegs.RAW_COVERAGE.inventoryAll(c, new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                }
            }
            AikenLegs.RAW_COVERAGE.report("[aiken parity]", System.out::println);
            var coverage = AikenLegs.RAW_COVERAGE.problems();
            coverage.forEach(x -> System.out.println("[aiken parity]   RAW COVERAGE: " + x));
            assertEquals(List.of(), coverage, "ADR-0026 D10 rule 8 (coverage per arm and arm kind)");
            assertEquals(AikenLegs.RAW_COVERAGE.expectedArms(), allArms.size(), "rule 8: the edited arms are the inventory's");
            AikenLegs.RAW_UNTRANSLATED.forEach(x -> System.out.println("[aiken parity]   RAW UNTRANSLATED: " + x));
            assertEquals(List.of(), List.copyOf(AikenLegs.RAW_UNTRANSLATED), "#245 r4: a raw edit carried the other build's script hash (untranslated)");
            assertEquals(List.of(), AikenLegs.RAW_PROBLEMS.stream().sorted().toList(), "ADR-0026 D10 rule 8 (raw-context differential)");
        }
        assertEquals(List.of(), AikenLegs.MISMATCHES, "verdict mismatches between the Aiken and the JuLC validator");
        // D10's counted legs: no contract of the milestone passes without its Aiken leg having run.
        for (String c : java.util.stream.Stream.concat(SCENARIOS.stream(), AikenLegs.PROBES.stream()).toList()) {
            int[] t = tally.get(c);
            assertNotNull(t, c + ": no transaction ran on both legs");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused transactions on both legs");
        }
        {
            // #234 review C4: a one-sided trace is a mismatch (above); the rest were compared, or untraced on both. In both
            // builds (#230 review round 4, D7): the default one traces the require keys.
            long refused = runs.stream().filter(r -> !r.aiken()).count();
            long compared = runs.stream().filter(AikenLegs.Run::tracesCompared).count();
            System.out.println("[aiken parity] I8: " + refused + " refusals, " + compared + " compared by trace class, " + (refused - compared)
                    + " untraced on both legs (a failing expect or builtin)");
            assertTrue(compared > 0, "both builds compare trace classes");
            assertTrue(AikenLegs.EXPECTED_CHECKED.get() > 0, "refusals checked against the JVM's require key");
            System.out.println("[aiken parity] I8 sites: " + AikenLegs.SITES_RESOLVED.get() + " traced refusals tied to their one .jsc site"
                    + " through the message map; " + AikenLegs.SITES_SHARED.size() + " keys repeat within one method");
            AikenLegs.SITES_SHARED.stream().sorted().forEach(x -> System.out.println("[aiken parity]   " + x));
            assertTrue(AikenLegs.SITES_RESOLVED.get() > 0, "refusals tied to their .jsc site");
        }
        Measurements.write(runs);
    }
}
