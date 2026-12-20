package org.julclang.state.examples.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #234 review C20: a traced refusal's key is verified against the message maps (the Aiken build's and the JuLC build's,
 * r4) and the called arm's validator checks. A key missing from either map is a problem, never taken for a validator
 * check; a key missing from both is one unless the arm's traced validator names a check so; a key the JVM refused with
 * must be in both maps, at the same sites.
 */
class AikenSitesTest {
    static final Set<String> POST_CHECKS = Set.of("signed_publisher", "continues");

    /** Oracle's message map: "price must be positive" at init (line 11) and post (line 17). */
    static ObjectNode oracleMap() throws Exception {
        return (ObjectNode) AikenLegs.JSON.readTree("""
                {"price must be positive": [{"line": 11, "col": 5, "kind": "require", "in": "init"},
                                            {"line": 17, "col": 5, "kind": "require", "in": "post"}],
                 "#pay:spend1.1": [{"line": 22, "col": 5, "kind": "pay", "in": "close"}]}""");
    }

    static String site(String call, String key, boolean jvmKey, JsonNode messages) throws Exception {
        return AikenLegs.site("Oracle", call, key, jvmKey, messages, oracleMap(), () -> POST_CHECKS, false);
    }

    static String site(String call, String key, boolean jvmKey, JsonNode aiken, JsonNode julc) {
        return AikenLegs.site("Oracle", call, key, jvmKey, aiken, julc, () -> POST_CHECKS, false);
    }

    @Test
    void aKeyAtASiteOfTheCalledMethod_resolves() throws Exception {
        assertNull(site("Post", "price must be positive", true, oracleMap()));
        assertNull(site("CreateInstance", "price must be positive", false, oracleMap()));
        assertNull(site("Post", "signed_publisher", false, oracleMap()), "a check of the Post arm");
    }

    @Test
    void aKeyOfAnotherMethod_isAProblem() throws Exception {
        assertNotNull(site("Close", "price must be positive", true, oracleMap()));
    }

    @Test
    void aKeyDeletedFromTheMap_isAProblem_withOrWithoutTheJvmKey() throws Exception {
        ObjectNode deleted = oracleMap();
        deleted.remove("price must be positive");
        assertNotNull(site("Post", "price must be positive", true, deleted, deleted), "the JVM refused with it");
        assertNotNull(site("Post", "price must be positive", false, deleted, deleted), "not a check of the Post arm either");
        assertNotNull(site("Post", "signed_publisher", true, deleted, deleted), "a JVM key is never a validator check");
    }

    /** #234 review r4 (C20): the key is required in both builds' maps; deleting it from either side alone is a problem. */
    @Test
    void aKeyDeletedFromEitherBuildsMapAlone_isAProblem() throws Exception {
        ObjectNode deleted = oracleMap();
        deleted.remove("price must be positive");
        assertNotNull(site("Post", "price must be positive", true, deleted, oracleMap()), "deleted from the Aiken map");
        assertNotNull(site("Post", "price must be positive", true, oracleMap(), deleted), "deleted from the JuLC map");
        assertNotNull(site("Post", "price must be positive", false, oracleMap(), deleted), "without the JVM key too");
        // Other sites in one map: a problem.
        ObjectNode moved = oracleMap();
        ((com.fasterxml.jackson.databind.node.ObjectNode) moved.get("price must be positive").get(1)).put("line", 18);
        assertNotNull(site("Post", "price must be positive", true, oracleMap(), moved), "another site in the JuLC map");
    }

    /**
     * Probe's "not open yet" (ProbeAikenTest expects it), from the maps the builds wrote: present in both resolves;
     * deleted from the JuLC build's map alone, or from the Aiken build's alone, is a problem.
     */
    @Test
    void probesNotOpenYet_isRequiredInBothBuildsMaps() throws Exception {
        JsonNode aiken = map(java.nio.file.Path.of(AikenLegs.prop("joust.aiken.jsc")));
        JsonNode julc = map(AikenParityTest.JULC_PROBE_JSC);
        assertTrue(aiken.has("not open yet") && julc.has("not open yet"), "both builds map \"not open yet\"");
        assertNull(AikenLegs.site("Probe", "Opens", "not open yet", true, aiken, julc, Set::of, false));
        ObjectNode julcDeleted = julc.deepCopy();
        julcDeleted.remove("not open yet");
        assertNotNull(AikenLegs.site("Probe", "Opens", "not open yet", true, aiken, julcDeleted, Set::of, false), "deleted from the JuLC map");
        ObjectNode aikenDeleted = aiken.deepCopy();
        aikenDeleted.remove("not open yet");
        assertNotNull(AikenLegs.site("Probe", "Opens", "not open yet", true, aikenDeleted, julc, Set::of, false), "deleted from the Aiken map");
        assertNotNull(AikenLegs.site("Probe", "Opens", "not open yet", true, aikenDeleted, julcDeleted, Set::of, false), "from both");
    }

    static JsonNode map(java.nio.file.Path dir) throws Exception {
        java.nio.file.Path p = dir.resolve("org/julclang/state/examples/dsl/Probe.jscmap.json");
        return AikenLegs.JSON.readTree(p.toFile()).get("messages");
    }
}
