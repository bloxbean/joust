package org.julclang.state.dsl.v2;

import org.julclang.state.aiken.Json;
import org.julclang.state.aiken.LibraryTypes;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review C8/R7 on #243: the dsl's table of library types (AikenEmitter.LIB_TYPES, AikenGov) is the single source;
 * julc-state-aiken ships it as {@code META-INF/joust/aiken/library-types.json} for the processor's binding reader.
 */
class JscV2AikenLibraryTypesTest {

    static final Path FILE = Path.of("../julc-state-aiken/src/main/resources/" + LibraryTypes.RESOURCE);

    @Test
    void theShippedListIsTheDslsTable() throws Exception {
        String generated = AikenBinding.libraryTypesJson();
        if (Boolean.getBoolean("jsc.writeAikenGolden")) Files.writeString(FILE, generated, StandardCharsets.UTF_8);
        assertEquals(generated, Files.readString(FILE, StandardCharsets.UTF_8),
                "julc-state-aiken's library-types.json is stale: run this test with -Djsc.writeAikenGolden=true");
        // What the processor reads from the jar is the same list.
        var expected = new java.util.ArrayList<LibraryTypes.Type>();
        for (Object o : (java.util.List<?>) Json.object(generated).get("types")) {
            var m = (Map<?, ?>) o;
            expected.add(new LibraryTypes.Type((String) m.get("java"), (String) m.get("aiken"), (String) m.get("module")));
        }
        assertEquals(expected, LibraryTypes.all());
        // Every ledger type of the purposes, proposals and certificates in joust/ledger (C3, F19 on #226).
        var modules = LibraryTypes.modules();
        for (String t : java.util.List.of("TxCert", "Delegatee", "DRep", "ProposalProcedure", "GovernanceAction")) assertEquals("joust/ledger", modules.get(t), t);
        for (String t : java.util.List.of("Voter", "Vote", "GovernanceActionId", "ProtocolVersion", "Constitution")) assertEquals("cardano/governance", modules.get(t), t);
        assertEquals("aiken/math/rational", modules.get("Rational"));
        assertEquals("org.julclang.ledger.Rational", LibraryTypes.byJava().get("org.julclang.ledger.Rational").java());
        assertFalse(modules.containsKey("Data"));
    }

    /**
     * The reader's rule (m3b's AikenBindingReader.verifyStructure) over every golden binding: each type placed outside the
     * types module is a library type, in its own module; no binding's types map names the opaque {@code Data}.
     */
    @Test
    @SuppressWarnings("unchecked")
    void everyGoldenBindingPlacesOnlyLibraryTypesElsewhere() throws Exception {
        var modules = LibraryTypes.modules();
        int bindings = 0, placed = 0;
        try (var files = Files.walk(Path.of("src/test/resources/aiken/golden"))) {
            for (Path f : files.filter(p -> p.toString().endsWith(".aiken.json")).sorted().toList()) {
                var b = Json.object(Files.readString(f));
                bindings++;
                var tm = (Map<String, Object>) b.get("typeModules");
                if (tm != null) {
                    for (var e : tm.entrySet()) {
                        placed++;
                        assertEquals(modules.get(e.getKey()), e.getValue(), f + ": " + e.getKey() + " placed in " + e.getValue());
                    }
                }
                var types = (Map<String, Object>) b.get("types");
                assertFalse(types.containsKey("Data") || types.containsValue("Data"), f + ": the opaque Data in types");
            }
        }
        assertTrue(bindings >= 54, "bindings: " + bindings);
        assertTrue(placed > 0);
        System.out.println("[aiken] library types: " + bindings + " golden bindings, " + placed + " placements, all in the shipped list");
    }
}
