package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 C130: the native pass's pairing ({@link AikenLegM3NativeTest#pair}) catches a record dropped, duplicated or moved
 * even when every outcome is the same (Codex r2's case: StakedVault's certificates of tags 11, 12 and 255, each CERTIFY,
 * refused, untraced).
 */
class AikenLegNativePairingTest {

    static final String TEST = "[engine:junit-jupiter]/[class:JscV2M3cAttackTest]/[method:aCertificatePastConway_isRefused_notTakenByTheLastArm()]";

    static Map<String, Object> rec(int index, String vector) {
        var m = new LinkedHashMap<String, Object>();
        m.put("test", TEST);
        m.put("index", index);
        m.put("contract", "StakedVault");
        m.put("key", "CERTIFY 0");
        m.put("vector", vector);
        m.put("accepted", false);
        m.put("traces", List.of());
        m.put("refuseMore", null);
        m.put("untraced", null);
        m.put("untracedJulc", null);
        return m;
    }

    /** The three certificate vectors, each refused untraced: identical outcomes, three vector ids. */
    static List<Map<String, Object>> honest() {
        return new ArrayList<>(List.of(rec(0, "tag11"), rec(1, "tag12"), rec(2, "tag255")));
    }

    static List<String> pair(List<Map<String, Object>> julc, List<Map<String, Object>> aiken) {
        return AikenLegM3NativeTest.pair(Map.of(TEST, julc), Map.of(TEST, aiken), new TreeMap<>());
    }

    @Test
    void theSameVectors_pair() {
        assertEquals(List.of(), pair(honest(), honest()));
        var shuffled = honest();
        java.util.Collections.reverse(shuffled);   // the order of the lines is not the order of the indices
        assertEquals(List.of(), pair(honest(), shuffled));
    }

    @Test
    void aDroppedRecord_isADisagreement() {
        var dropped = honest();
        dropped.remove(1);
        assertFalse(pair(honest(), dropped).isEmpty(), "a gap in the indices");
        var droppedLast = honest();
        droppedLast.remove(2);
        assertFalse(pair(honest(), droppedLast).isEmpty(), "one evaluation fewer");
    }

    @Test
    void aDuplicatedRecord_isADisagreement() {
        var twice = honest();
        twice.set(2, rec(2, "tag12"));   // tag 12 twice, tag 255 never: the same outcome at each position
        assertFalse(pair(honest(), twice).isEmpty(), "a duplicated vector");
        var sameIndex = honest();
        sameIndex.add(rec(1, "tag12"));
        assertFalse(pair(honest(), sameIndex).isEmpty(), "an index recorded twice");
        assertFalse(pair(sameIndex, honest()).isEmpty(), "on the JuLC side too");
    }

    @Test
    void aReorderedRecord_isADisagreement() {
        var swapped = new ArrayList<>(List.of(rec(0, "tag12"), rec(1, "tag11"), rec(2, "tag255")));
        assertFalse(pair(honest(), swapped).isEmpty(), "two vectors swapped");
    }

    /** #253 C180: one context skipped beyond the pinned list fails the gate, whatever the coverage; so does a pinned one not skipped. */
    @Test
    void anUnexpectedSkip_orAMissingOne_failsTheUntranslatedGate() {
        var pinned = List.of("StakedVault t #1 CERTIFY (certifying): reason", "Steward t #6 CERTIFY (certifying): reason");
        var skipped = new java.util.HashMap<String, List<String>>();
        skipped.put("StakedVault", new ArrayList<>(List.of("t #1 CERTIFY (certifying): reason")));
        skipped.put("Steward", new ArrayList<>(List.of("t #6 CERTIFY (certifying): reason")));
        assertEquals(List.of(), AikenLeg.untranslatedProblems(skipped, pinned));
        skipped.get("Steward").add("t #9 MINT (minting): not retargeted: malformed: a value that is no map");
        assertEquals(1, AikenLeg.untranslatedProblems(skipped, pinned).size(), "one more skip");
        skipped.get("Steward").remove(1);
        skipped.get("StakedVault").clear();
        assertEquals(1, AikenLeg.untranslatedProblems(skipped, pinned).size(), "a pinned skip that did not happen");
        skipped.get("StakedVault").add("t #1 CERTIFY (certifying): reason");
        skipped.get("StakedVault").add("t #1 CERTIFY (certifying): reason");
        assertEquals(1, AikenLeg.untranslatedProblems(skipped, pinned).size(), "the same skip twice");
    }

    /**
     * #253 C187 (m1d C187): no M3 observer reorders or repairs an observed context; the harness builds it in ledger order
     * ({@code StateHarness.buildInLedgerOrder}, set when the leg attaches).
     */
    @Test
    void theM3Observers_neverReorderAnObservedContext() throws Exception {
        String src = java.nio.file.Files.readString(java.nio.file.Path.of("src/test/java/org/julclang/state/toolchain/AikenLeg.java"));
        for (String fn : List.of("private static void observeM3(", "private static void observeNative(")) {
            int at = src.indexOf(fn);
            assertTrue(at >= 0, fn);
            int open = src.indexOf('{', at), depth = 0, end = open;
            for (; end < src.length(); end++) {
                if (src.charAt(end) == '{') depth++;
                else if (src.charAt(end) == '}' && --depth == 0) break;
            }
            String body = src.substring(open, end);
            for (String repair : List.of("ledgerOrdered(", "orderedValue(", "normalized(")) assertFalse(body.contains(repair), fn + " calls " + repair);
            assertTrue(body.contains("harness.buildInLedgerOrder()"), fn + " orders where contexts are built");
        }
    }

    /** #253 C180: a skip's reason names no build's hash (a 28- or 32-byte hex run is masked; a longer one is not a hash). */
    @Test
    void aSkipsReason_masksScriptHashes() {
        String h28 = "0a".repeat(28), h32 = "0b".repeat(32), h33 = "0c".repeat(33);
        assertEquals("x BytesData[<hash>] <hash> " + h33, AikenLeg.hashesMasked("x BytesData[" + h28 + "] " + h32 + " " + h33));
    }

    @Test
    void aRecordWithoutAVectorId_isADisagreement() {
        var none = honest();
        none.set(0, rec(0, null));
        assertFalse(pair(none, none).isEmpty());
    }
}
