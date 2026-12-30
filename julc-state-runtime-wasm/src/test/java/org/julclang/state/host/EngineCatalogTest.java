package org.julclang.state.host;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.julclang.state.runtime.wasm.Prepare;
import org.julclang.state.toolchain.Toolchain;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The npm host's catalog serves a call only with its transition program: a build without programs
 * (joust.transitions=false) is a stage mismatch at initialize, naming the remedy (#154 Codex review).
 */
class EngineCatalogTest {

    static final ObjectMapper JSON = new ObjectMapper();

    static Toolchain.Contract counter() throws Exception {
        Path root = Path.of("../examples/counter/src/main/java");
        Map<String, String> files = new LinkedHashMap<>();
        try (var s = Files.walk(root)) {
            for (Path p : s.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                String text = Files.readString(p);
                if (text.contains("@StateContract")) files.put(root.relativize(p).toString(), text);
            }
        }
        var r = Toolchain.build(files, Map.of());
        assertTrue(r.ok(), r.diagnostics().toString());
        return r.contracts().stream().filter(c -> c.name().equals("Counter")).findFirst().orElseThrow();
    }

    static ArrayNode entries(Prepare.Contract c) {
        var a = JSON.createArrayNode();
        a.add(JSON.valueToTree(c));
        return a;
    }

    @Test
    void aBuildWithoutTransitionProgramsIsAStageMismatch() throws Exception {
        var c = counter();
        var served = EngineSession.catalog(entries(new Prepare.Contract(c.descriptionJson(), c.scriptCborHex(), c.transitions(), c.manifestJson())));
        assertTrue(served.all().values().iterator().next().describe().toString().contains("\"served\":true"));

        var e = assertThrows(HostError.class, () -> EngineSession.catalog(entries(new Prepare.Contract(c.descriptionJson(), c.scriptCborHex(), Map.of(), null))));
        assertEquals(HostError.Kind.BAD, e.kind);
        assertEquals("stageMismatch", e.code);
        assertTrue(e.getMessage().contains("joust.transitions=false"), e.getMessage());

        // One program lost, its manifest kept: still the build's stage mismatch, before the manifest check (Codex 2).
        var fewer = new java.util.HashMap<>(c.transitions());
        fewer.remove(fewer.keySet().iterator().next());
        var lost = assertThrows(HostError.class, () -> EngineSession.catalog(entries(new Prepare.Contract(c.descriptionJson(), c.scriptCborHex(), fewer, c.manifestJson()))));
        assertEquals("stageMismatch", lost.code);
    }

    /**
     * #230 D50 (ADR-0026 r13 D6): the catalogue checks the description against the unapplied script it came with before it
     * advertises anything or finds the contract unsupported: a parameterized description that says Aiken with another
     * script's hash is refused, not listed as {@code unsupported: params} with the unchecked template's hash. With the
     * script's own hash the parameterized one is listed as before. (A non-parameterized description edited here no longer
     * matches its programs' manifest, so its genuine case is AikenScriptPinTest's, through DescribedContract.)
     */
    @Test
    void anAikenDescriptionIsCheckedAgainstItsScript_paramsIncluded() throws Exception {
        var c = counter();
        String hash = java.util.HexFormat.of().formatHex(com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder()
                .cborHex(c.scriptCborHex()).build().getScriptHash());
        for (boolean params : new boolean[]{true, false}) {
            for (String claimed : java.util.List.of(hash, "ab".repeat(28), "")) {
                var d = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(c.descriptionJson());
                var x = (com.fasterxml.jackson.databind.node.ObjectNode) d.get("x-joust");
                var onchain = x.putObject("onchain").put("backend", "aiken");
                if (!claimed.isEmpty()) onchain.put("scriptHash", claimed);
                if (params) x.set("params", x.get("state"));
                var entry = new Prepare.Contract(JSON.writeValueAsString(d), c.scriptCborHex(), c.transitions(), c.manifestJson());
                if (claimed.equals(hash)) {
                    if (!params) continue;
                    var served = EngineSession.catalog(entries(entry)).summary().get(0);
                    assertEquals("params", served.path("unsupported").textValue(), served.toString());
                    assertEquals(hash, served.path("scriptHashes").path("unapplied").asText(), served.toString());
                    continue;
                }
                var e = assertThrows(org.julclang.state.runtime.JoustException.class, () -> EngineSession.catalog(entries(entry)));
                assertTrue(e.getMessage().contains(claimed.isEmpty() ? "gives no script hash" : "they are not one build"),
                        params + " " + claimed + ": " + e.getMessage());
            }
        }
    }

    /**
     * #230 D59 (ADR-0026 D6): the transition-program boundary checks the description against the script, not only each
     * against the manifest. A Counter description that says Aiken, with the manifest's description digest updated to it
     * (so the manifest matches both the description and the script), is refused by {@code UplcTransitions.verified} when
     * its hash is not the script's or is missing, with the programs and without them; with the script's own hash it is
     * accepted, as is the genuine JuLC description.
     */
    @Test
    void theProgramBoundaryChecksTheDescriptionAgainstTheScript() throws Exception {
        var c = counter();
        String hash = java.util.HexFormat.of().formatHex(com.bloxbean.cardano.client.plutus.spec.PlutusV3Script.builder()
                .cborHex(c.scriptCborHex()).build().getScriptHash());
        org.julclang.state.runtime.described.UplcTransitions.verified(c.manifestJson(), c.descriptionJson(), c.scriptCborHex(), c.transitions());
        for (String claimed : java.util.Arrays.asList(hash, "ab".repeat(28), null)) {
            var d = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(c.descriptionJson());
            var onchain = ((com.fasterxml.jackson.databind.node.ObjectNode) d.get("x-joust")).putObject("onchain").put("backend", "aiken");
            if (claimed != null) onchain.put("scriptHash", claimed);
            String description = JSON.writeValueAsString(d);
            var m = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(c.manifestJson());
            m.put("description", org.julclang.state.runtime.described.ProgramManifest.descriptionHash(description));
            String manifest = JSON.writeValueAsString(m);
            assertEquals(java.util.List.of(), org.julclang.state.runtime.described.ProgramManifest.problems(manifest, description, c.scriptCborHex(), c.transitions()),
                    "the manifest is consistent with the description and the script");
            if (claimed != null && claimed.equals(hash)) {
                org.julclang.state.runtime.described.UplcTransitions.verified(manifest, description, c.scriptCborHex(), c.transitions());
                org.julclang.state.runtime.described.UplcTransitions.verified(null, description, c.scriptCborHex(), Map.of());
                continue;
            }
            String refused = claimed == null ? "gives no script hash" : "they are not one build";
            for (boolean programs : new boolean[]{true, false}) {
                var e = assertThrows(org.julclang.state.runtime.JoustException.class, () -> org.julclang.state.runtime.described.UplcTransitions.verified(
                        programs ? manifest : null, description, c.scriptCborHex(), programs ? c.transitions() : Map.of()));
                assertTrue(e.getMessage().contains(refused), programs + " " + claimed + ": " + e.getMessage());
            }
        }
    }
}
