package org.julclang.state.testkit;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** #245 r3 C108: the shared raw I8 gate, each crossed position with its negative cases. */
class RawI8Test {
    static final String OWN = "D12 class 2: the own state's typed decode";
    static final String READ = "D12 class 1/2: a read state decoded at entry";
    static final String CLAIM = "D12 class 3: a deposit claim with a malformed by";

    @Test
    void theCompleteOrderedLists_areCompared_neverTheLastTraceAlone() {
        assertFalse(RawI8.same(List.of("settle: sent", "Close: settle"), List.of("settle: paid", "Close: settle")));
        assertFalse(RawI8.same(List.of("Close: settle"), List.of("settle: paid", "Close: settle")));
        assertTrue(RawI8.same(List.of("Close: settle\nat line 3"), List.of("Close: settle")), "a trace's class is its first line");
        assertTrue(RawI8.same(null, List.of()));
    }

    @Test
    void ownState_onlyAnUntracedEntryFailure_withAJulcRefusalLater() {
        assertNotNull(RawI8.exception(OWN, List.of(), List.of("Stamp: continues")));
        // Codex's case: an own-datum edit with the singleton Aiken trace #params:mint0.0 (another arm's params check).
        assertNull(RawI8.exception(OWN, List.of("#params:mint0.0"), List.of("Stamp: continues")));
        assertNull(RawI8.exception(OWN, List.of("#read:spend0.1"), List.of("Stamp: continues")), "a read's key is not the own state's");
        assertNull(RawI8.exception(OWN, List.of(), List.of()), "JuLC untraced: no later refusal named");
        assertNull(RawI8.exception(OWN, List.of("Stamp: continues"), List.of("Stamp: continues")), "no difference");
    }

    @Test
    void readState_untracedOrItsOneReadKey_withAJulcRefusalLater() {
        assertNotNull(RawI8.exception(READ, List.of(), List.of("Buy: fresh")));
        assertNotNull(RawI8.exception(READ, List.of("#read:spend0.1"), List.of("Buy: fresh")));
        assertNull(RawI8.exception(READ, List.of("#params:mint0.0"), List.of("Buy: fresh")), "an unrelated prefix");
        assertNull(RawI8.exception(READ, List.of("#read:spend0.1", "Buy: fresh"), List.of("Buy: fresh")), "the key among others");
        assertNull(RawI8.exception(READ, List.of("Buy: fresh", "#read:spend0.1"), List.of("Buy: fresh")), "the key after another");
        assertNull(RawI8.exception(READ, List.of("#read:spend0.1"), List.of("#read:spend0.1", "Buy: fresh")), "JuLC names the same read");
        assertNull(RawI8.exception(READ, List.of("#read:spend0.1"), List.of()), "JuLC untraced");
    }

    @Test
    void depositClaim_onlyAnUntracedDecode_withAJulcRefusalLater() {
        assertNotNull(RawI8.exception(CLAIM, List.of(), List.of("#deposit:spend1.0")));
        assertNull(RawI8.exception(CLAIM, List.of("#read:spend0.1"), List.of("#deposit:spend1.0")));
        assertNull(RawI8.exception(CLAIM, List.of("#params:mint0.0"), List.of("#deposit:spend1.0")));
        assertNull(RawI8.exception(CLAIM, List.of(), List.of()));
    }

    @Test
    void noRefuseMorePosition_noException() {
        assertNull(RawI8.exception(null, List.of(), List.of("Stamp: continues")));
        assertNull(RawI8.exception("D12 class 9: none", List.of(), List.of("Stamp: continues")));
    }
}
