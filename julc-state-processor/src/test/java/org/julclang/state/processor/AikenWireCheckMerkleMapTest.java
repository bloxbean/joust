package org.julclang.state.processor;

import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.Json;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.AikenWireCheck;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M4, I1: the one Data exception of the static wire check. joust/bigmap keeps a MerkleMap's {@code reads} and
 * {@code writes} items undecoded ({@code List<Data>}), as JuLC reads them lazily, so the check lets exactly those meet
 * unconstrained Data in the blueprint: the items of the library type MerkleMap's reads and writes, which the description
 * must give as lists of exactly the library MapEntry {@code (key: bytes, present: Bool, value: bytes)} (the datum bytes are
 * the same on both sides). Any other field Data-typed on the Aiken side only is refused, the same pairing outside
 * MerkleMap included. Tally (a BigMap in the state) is built once with Aiken, then changed one probe at a time.
 */
class AikenWireCheckMerkleMapTest {

    private static final String BP_STATE = "t/aiken/tally/types/State";
    private static final String BP_MAP = "joust/bigmap/MerkleMap";
    private static final String D_STATE = "t.aiken.Tally.State";
    private static final String D_MAP = AikenWireCheck.MERKLE_MAP;
    private static final String D_ENTRY = AikenWireCheck.MAP_ENTRY;

    private static String blueprint;
    private static String description;
    private static String binding;
    private static AikenValidatorGenerator.Output output;

    @BeforeAll
    static void build() throws Exception {
        var b = AikenBackendEndToEndTest.build("tally", false);
        assertTrue(b.result().success(), b.result().errors().toString());
        blueprint = Files.readString(b.project().resolve("plutus.json"));
        description = Files.readString(b.result().out().resolve("META-INF/joust/t.aiken.Tally.json"));
        binding = Files.readString(b.emitted().resolve(AikenBindingReader.path("t.aiken.Tally")));
        output = AikenValidatorGenerator.generate(AikenTestSupport.ir("t/aiken/Tally.java", b.java()),
                AikenBindingReader.parse(binding.getBytes(StandardCharsets.UTF_8)), false);
    }

    private record Probe(Map<String, Object> bp, Map<String, Object> desc) {}

    private static Probe with(Consumer<Probe> edit) {
        var p = new Probe(Json.object(blueprint), Json.object(description));
        edit.accept(p);
        return p;
    }

    private static void check(Probe p, String bindingText) {
        AikenWireCheck.check(Blueprint.parse(Json.write(p.bp())), output.blueprintName(), Json.write(p.desc()),
                AikenBindingReader.parse(bindingText.getBytes(StandardCharsets.UTF_8)), output.lifecycle(), output.calls(), output.types(), output.generatedCtors());
    }

    private static void refused(Probe p, String bindingText, String fragment) {
        var e = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(IllegalStateException.class, () -> check(p, bindingText)));
        assertTrue(e.getMessage().startsWith("JOUST internal error (ADR-0026 I1)"), e.getMessage());
        assertTrue(e.getMessage().contains(fragment), e.getMessage());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> defs(Map<String, Object> json) {
        return (Map<String, Object>) json.get("definitions");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> onlyCtor(Map<String, Object> json, String key) {
        var d = (Map<String, Object>) defs(json).get(key);
        if (d == null) throw new AssertionError("no definition " + key + " in " + defs(json).keySet());
        return (Map<String, Object>) ((List<Object>) d.get("anyOf")).get(0);
    }

    /** Replaces the field {@code title} of the record {@code key}'s only constructor. */
    @SuppressWarnings("unchecked")
    private static void field(Map<String, Object> json, String key, String title, Object schema) {
        var fs = (List<Object>) onlyCtor(json, key).get("fields");
        for (int i = 0; i < fs.size(); i++) {
            if (title.equals(((Map<String, Object>) fs.get(i)).get("title"))) {
                fs.set(i, schema);
                return;
            }
        }
        throw new AssertionError("no field " + title + " in " + key);
    }

    private static Map<String, Object> json(String text) {
        return Json.object(text);
    }

    /** A list of unconstrained Data in the blueprint (a definition {@code Data} added). */
    private static Map<String, Object> dataList(Probe p, String title) {
        defs(p.bp()).put("Data", json("{\"title\": \"Data\", \"description\": \"Any Plutus data.\"}"));
        return json("{\"title\": \"" + title + "\", \"dataType\": \"list\", \"items\": {\"$ref\": \"#/definitions/Data\"}}");
    }

    /** A list of the library MapEntry in the description. */
    private static Map<String, Object> entryList(String title) {
        return json("{\"title\": \"" + title + "\", \"dataType\": \"list\", \"items\": {\"$ref\": \"#/definitions/" + D_ENTRY + "\"}}");
    }

    private static String typed(String field, String from, String to) {
        String f = "{\"name\": \"" + field + "\", \"aiken\": \"" + field + "\", \"type\": \"" + from + "\"}";
        assertTrue(binding.contains(f), binding);
        return binding.replace(f, f.replace("\"" + from + "\"", "\"" + to + "\""));
    }

    @Test
    void theBuiltTally_passes_itsMerkleMapItemsDataInAikenAndMapEntriesInTheDescription() {
        // The baseline: the blueprint's MerkleMap has List<Data> reads and writes, the description lists of MapEntry.
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertDoesNotThrow(() -> check(with(p -> {}), binding)));
        assertTrue(blueprint.contains(BP_MAP), "the blueprint names joust/bigmap's MerkleMap");
    }

    /**
     * The exact rule's narrowness: a field the Aiken side types Data (or a list of Data) is refused anywhere but a MerkleMap's
     * reads and writes, whatever the description says there (the same MapEntry pairing included).
     */
    @Test
    void anyOtherDataTypedField_isRefused() {
        // A contract field (State.owner, bytes in the description) typed Data in Aiken.
        refused(with(p -> {
            defs(p.bp()).put("Data", json("{\"title\": \"Data\", \"description\": \"Any Plutus data.\"}"));
            field(p.bp(), BP_STATE, "owner", json("{\"title\": \"owner\", \"$ref\": \"#/definitions/Data\"}"));
        }), typed("owner", "ByteArray", "Data"), "owner");
        // The same pairing as MerkleMap's, outside it: State.owner a list of MapEntry in the description, List<Data> in Aiken.
        refused(with(p -> {
            field(p.bp(), BP_STATE, "owner", dataList(p, "owner"));
            field(p.desc(), D_STATE, "owner", entryList("owner"));
        }), typed("owner", "ByteArray", "List<Data>"), "owner");
        // The MerkleMap's own root typed Data.
        refused(with(p -> {
            defs(p.bp()).put("Data", json("{\"title\": \"Data\", \"description\": \"Any Plutus data.\"}"));
            field(p.bp(), BP_MAP, "root", json("{\"title\": \"root\", \"$ref\": \"#/definitions/Data\"}"));
        }), binding, "root");
        // The whole map field typed Data in Aiken.
        refused(with(p -> {
            defs(p.bp()).put("Data", json("{\"title\": \"Data\", \"description\": \"Any Plutus data.\"}"));
            field(p.bp(), BP_STATE, "scores", json("{\"title\": \"scores\", \"$ref\": \"#/definitions/Data\"}"));
        }), typed("scores", "MerkleMap", "Data"), "scores");
    }

    @Test
    void merkleMapItems_otherThanTheLibraryMapEntry_areRefused() {
        // The description's reads not a list of MapEntry (bytes items).
        refused(with(p -> field(p.desc(), D_MAP, "reads", json("{\"title\": \"reads\", \"dataType\": \"list\", \"items\": {\"dataType\": \"bytes\"}}"))),
                binding, "where the library MapEntry was expected");
        // The blueprint's writes items constrained (integers), the binding agreeing.
        refused(with(p -> field(p.bp(), BP_MAP, "writes", json("{\"title\": \"writes\", \"dataType\": \"list\", \"items\": {\"dataType\": \"integer\"}}"))),
                binding, "writes");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aMapEntryOfAnotherShape_isRefused() {
        // present as bytes instead of a Bool.
        refused(with(p -> field(p.desc(), D_ENTRY, "present", json("{\"title\": \"present\", \"dataType\": \"bytes\"}"))),
                binding, "is not a Bool in the description");
        // value as an integer.
        refused(with(p -> field(p.desc(), D_ENTRY, "value", json("{\"title\": \"value\", \"dataType\": \"integer\"}"))),
                binding, "is not bytes in the description");
        // A fourth field.
        refused(with(p -> ((List<Object>) onlyCtor(p.desc(), D_ENTRY).get("fields")).add(json("{\"title\": \"extra\", \"dataType\": \"bytes\"}"))),
                binding, "three fields");
        // Another constructor index.
        refused(with(p -> onlyCtor(p.desc(), D_ENTRY).put("index", 1)), binding, "the constructor MapEntry at the index 1");
        // key and value swapped by title.
        refused(with(p -> {
            var fs = (List<Object>) onlyCtor(p.desc(), D_ENTRY).get("fields");
            var swapped = new ArrayList<>(fs);
            swapped.set(0, fs.get(2));
            swapped.set(2, fs.get(0));
            onlyCtor(p.desc(), D_ENTRY).put("fields", swapped);
        }), binding, "MapEntry.key");
    }
}
