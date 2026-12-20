package org.julclang.state.examples.dsl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #234 review C20: a traced refusal's key is verified against the message map and the called arm's validator checks. A
 * key missing from the map (deleted from one side, which I6 refuses, or from both) is a problem, never taken for a
 * validator check, unless the arm's traced validator names a check so; a key the JVM refused with must be in the map.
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

    static String site(String call, String key, boolean jvmKey, JsonNode messages) {
        return AikenLegs.site("Oracle", call, key, jvmKey, messages, () -> POST_CHECKS, false);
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
        assertNotNull(site("Post", "price must be positive", true, deleted), "the JVM refused with it");
        assertNotNull(site("Post", "price must be positive", false, deleted), "not a check of the Post arm either");
        assertNotNull(site("Post", "signed_publisher", true, deleted), "a JVM key is never a validator check");
        // Probe's "not open yet" (ProbeAikenTest expects it): missing from the map, refused.
        assertNotNull(AikenLegs.site("Probe", "Opens", "not open yet", true, AikenLegs.JSON.createObjectNode(), Set::of, false));
        assertNotNull(AikenLegs.site("Probe", "Opens", "not open yet", false, null, Set::of, false));
    }
}
