package org.julclang.state.processor;

import org.julclang.state.aiken.Blueprint;
import org.julclang.state.aiken.Json;
import org.julclang.state.dsl.v2.JscV2;
import org.julclang.state.processor.gen.AikenBindingReader;
import org.julclang.state.processor.gen.AikenValidatorGenerator;
import org.julclang.state.processor.gen.AikenWireCheck;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #262 C302 (ADR-0026 M4, I1): the wire check walks an owned object's whole datum graph, the exact MerkleMap exception
 * included wherever it is reached. An owned record is in no handler's signature (the spend datum is the state's type), so
 * the blueprint omits it; I1 walks the description's owned record against the Aiken declarations the binding and the
 * types module give (the binding is verified against both). Before, {@code holding()} checked only that
 * {@code Holding.value} named the owned record, so a map reached only through it (Armory's {@code Vault.inventory},
 * Safes' {@code Safe.notes}: neither state has a map) was never checked.
 * <p>
 * Armory, Safes and Safes with its owned record renamed {@code Input} (Aiken {@code Input__}, r28) are built with Aiken,
 * then each description is changed one probe at a time: the MapEntry's {@code present} as bytes, its {@code value} as an
 * integer, the owned record's MerkleMap field as bytes, another field's type, a field renamed, the fields swapped, a
 * field added. Every probe is refused; the built outputs pass.
 */
class AikenWireCheckOwnedTest {

    static final Path DSL = Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl");

    record Built(String pkg, String contract, String owned, AikenValidatorGenerator.Output out, AikenBindingReader.Binding binding,
                 String blueprint, String description) {}

    static Built build(String contract, String jsc, String owned) throws Exception {
        var lowered = JscV2.lowerAiken(jsc, contract + ".jsc");
        String java = lowered.lowered().java();
        var binding = AikenBindingReader.parse(lowered.bindingJson().getBytes(StandardCharsets.UTF_8));
        var out = AikenValidatorGenerator.generate(AikenTestSupport.ir(lowered.lowered().javaPath(), java), binding, false);
        Path aiken = AikenTestSupport.aiken();
        Path emitted = AikenTestSupport.tempDir("joust-aiken-emitted-"), work = AikenTestSupport.tempDir("joust-aiken-work-");
        AikenTestSupport.write(emitted.resolve(lowered.typesPath()), lowered.typesAk());
        AikenTestSupport.write(emitted.resolve(lowered.transitionsPath()), lowered.transitionsAk());
        AikenTestSupport.write(emitted.resolve(lowered.bindingPath()), lowered.bindingJson());
        // The processor path builds it, I1 included.
        var r = AikenTestSupport.compile(List.of(AikenTestSupport.source(lowered.lowered().javaPath(), java)),
                List.of("-Ajoust.onchain=aiken", "-Ajoust.aiken.emitted=" + emitted, "-Ajoust.aiken.compiler=" + aiken, "-Ajoust.aiken.work=" + work));
        assertTrue(r.success(), contract + ": " + r.errors());
        Path plutus;
        try (var files = Files.walk(work)) {
            plutus = files.filter(f -> f.getFileName().toString().equals("plutus.json")).findFirst().orElseThrow();
        }
        String pkg = binding.contract().substring(0, binding.contract().lastIndexOf('.'));
        String description = Files.readString(r.out().resolve("META-INF/joust/" + binding.contract() + ".json"));
        return new Built(pkg, contract, owned, out, binding, Files.readString(plutus), description);
    }

    static void check(Built b, String description) {
        AikenWireCheck.check(Blueprint.parse(b.blueprint()), b.out().blueprintName(), description, b.binding(), b.out().lifecycle(),
                b.out().calls(), b.out().types(), b.out().generatedCtors());
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> def(Map<String, Object> desc, String key) {
        var d = (Map<String, Object>) ((Map<String, Object>) desc.get("definitions")).get(key);
        if (d == null) throw new AssertionError("no definition " + key + " in " + ((Map<String, Object>) desc.get("definitions")).keySet());
        return d;
    }

    @SuppressWarnings("unchecked")
    static List<Object> fields(Map<String, Object> desc, String key) {
        return (List<Object>) ((Map<String, Object>) ((List<Object>) def(desc, key).get("anyOf")).get(0)).get("fields");
    }

    @SuppressWarnings("unchecked")
    static int index(List<Object> fs, String title) {
        for (int i = 0; i < fs.size(); i++) if (title.equals(((Map<String, Object>) fs.get(i)).get("title"))) return i;
        throw new AssertionError("no field " + title + " in " + fs);
    }

    static Map<String, Object> json(String text) {
        return Json.object(text);
    }

    static void refused(Built b, String what, Consumer<Map<String, Object>> edit) {
        Map<String, Object> desc = Json.object(b.description());
        edit.accept(desc);
        var e = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(RuntimeException.class,
                () -> check(b, Json.write(desc)), b.contract() + ": " + what + " is not refused"));
        // A wire mismatch (I1), or a field the binding does not name (refused as the binding's).
        assertTrue(e instanceof IllegalStateException && e.getMessage().startsWith("JOUST internal error (ADR-0026 I1)")
                || e instanceof org.julclang.state.aiken.AikenException && e.getMessage().contains("the binding of"), e.toString());
    }

    /** The probes over one built contract: {@code map} is the owned record's MerkleMap field, {@code plain} an Int field. */
    static void probes(Built b, String map, String plain) {
        assertDoesNotThrow(() -> check(b, b.description()), b.contract() + ": the built outputs");
        String rec = b.pkg() + "." + b.contract() + "." + b.owned();
        String entry = AikenWireCheck.MAP_ENTRY, mm = AikenWireCheck.MERKLE_MAP;
        var probes = new ArrayList<String>();
        // The MerkleMap exception, reached only through the owned record (the state has no map).
        probes.add("MapEntry.present as bytes");
        refused(b, probes.getLast(), d -> fields(d, entry).set(index(fields(d, entry), "present"), json("{\"title\": \"present\", \"dataType\": \"bytes\"}")));
        probes.add("MapEntry.value as an integer");
        refused(b, probes.getLast(), d -> fields(d, entry).set(index(fields(d, entry), "value"), json("{\"title\": \"value\", \"dataType\": \"integer\"}")));
        probes.add("MerkleMap.reads as a list of bytes");
        refused(b, probes.getLast(), d -> fields(d, mm).set(index(fields(d, mm), "reads"),
                json("{\"title\": \"reads\", \"dataType\": \"list\", \"items\": {\"dataType\": \"bytes\"}}")));
        // The owned record's own fields.
        probes.add(b.owned() + "." + map + " as bytes");
        refused(b, probes.getLast(), d -> fields(d, rec).set(index(fields(d, rec), map), json("{\"title\": \"" + map + "\", \"dataType\": \"bytes\"}")));
        probes.add(b.owned() + "." + plain + " as bytes");
        refused(b, probes.getLast(), d -> fields(d, rec).set(index(fields(d, rec), plain), json("{\"title\": \"" + plain + "\", \"dataType\": \"bytes\"}")));
        probes.add(b.owned() + "." + plain + " renamed");
        refused(b, probes.getLast(), d -> fields(d, rec).set(index(fields(d, rec), plain), json("{\"title\": \"other\", \"dataType\": \"integer\"}")));
        probes.add(b.owned() + "'s first two fields swapped");
        refused(b, probes.getLast(), d -> {
            var fs = fields(d, rec);
            Object f0 = fs.get(0);
            fs.set(0, fs.get(1));
            fs.set(1, f0);
        });
        probes.add(b.owned() + " with a field added");
        refused(b, probes.getLast(), d -> fields(d, rec).add(json("{\"title\": \"extra\", \"dataType\": \"integer\"}")));
        probes.add(b.owned() + " at another constructor index");
        refused(b, probes.getLast(), d -> {
            @SuppressWarnings("unchecked")
            var c = (Map<String, Object>) ((List<Object>) def(d, rec).get("anyOf")).get(0);
            c.put("index", 1);
        });
        System.out.println("[I1 owned] " + b.contract() + " (" + b.owned() + "): " + probes.size() + " probes refused: " + probes);
    }

    @Test
    void armory_itsVaultsInventoryIsChecked() throws Exception {
        probes(build("Armory", Files.readString(DSL.resolve("Armory.jsc")), "Vault"), "inventory", "kinds");
    }

    @Test
    void safes_itsSafesNotesAreChecked() throws Exception {
        probes(build("Safes", Files.readString(DSL.resolve("Safes.jsc")), "Safe"), "notes", "quantity");
    }

    /** r28 and #262 C301: the owned record renamed Input (Input__ in Aiken), with its payable owned init. */
    @Test
    void safesWithItsOwnedRecordNamedInput_isCheckedUnderItsAikenName() throws Exception {
        String jsc = Files.readString(DSL.resolve("Safes.jsc")).replaceAll("\\bSafe\\b", "Input");
        Built b = build("Safes", jsc, "Input");
        assertTrue(b.binding().aikenType(b.contract() + ".Input") == null || "Input__".equals(b.binding().aikenType(b.contract() + ".Input")),
                String.valueOf(b.binding().aikenType(b.contract() + ".Input")));
        probes(b, "notes", "quantity");
    }

    /**
     * #262 C316: the owned record named like a ledger type the owned-schema synthesizer resolves by name
     * (VerificationKeyHash: a byte string; PaymentCredential: the address library's credential sum). Both are reserved,
     * so the record is {@code X__} in Aiken and the synthesizer takes it for the declaration, not the ledger type: the
     * built outputs pass I1 and every probe is refused.
     * A plain test over both names, not a parameterized one: the aiken-processor shards' inventory matches each discovered
     * test one to one with a testcase and refuses templates (check-processor-aiken.py, TestInventoryTest).
     */
    @Test
    void armoryWithItsVaultNamedLikeALedgerType_isCheckedUnderItsAikenName() throws Exception {
        for (String name : List.of("VerificationKeyHash", "PaymentCredential")) {
            String jsc = Files.readString(DSL.resolve("Armory.jsc")).replaceAll("\\bVault\\b", name);
            Built b = build("Armory", jsc, name);
            assertEquals(name + "__", b.binding().aikenType(b.contract() + "." + name), name);
            probes(b, "inventory", "kinds");
        }
    }
}
