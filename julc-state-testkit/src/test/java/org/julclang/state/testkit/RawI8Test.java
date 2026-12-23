package org.julclang.state.testkit;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #245 r3 C108: the shared raw I8 gate, each crossed position with its negative cases. #245 r4 C118: positions on the
 * evaluated arm (its key word, the read's number and entry key), and JuLC's later refusal attributable to that arm.
 */
class RawI8Test {
    static final RawI8.Position OWN = new RawI8.Position("2", "D12 class 2: the own state's typed decode", "spend0", null, 0);
    static final RawI8.Position READ = new RawI8.Position("1/2", "D12 class 1/2: a read state decoded at entry", "spend0", "#read:spend0.1", 1);
    static final RawI8.Position CLAIM = new RawI8.Position("3", "D12 class 3: a deposit claim with a malformed by", "spend1", null, 0);
    /** An inventory holding every trace these cases name: the position and sequence rules alone decide (#245 r5 C123). */
    static final RawI8.Inventory ALL = new RawI8.Inventory(java.util.Set.of("Stamp: continues", "Buy: fresh", "#deposit:spend1.0",
            "#read:spend0.1", "#read:spend0.2", "#read:mint99.9", "#params:mint0.0", "#params:spend0.0", "#arg:spend0.0", "#deposit:spend0.0"));

    @Test
    void theCompleteOrderedLists_areCompared_neverTheLastTraceAlone() {
        assertFalse(RawI8.same(List.of("settle: sent", "Close: settle"), List.of("settle: paid", "Close: settle")));
        assertFalse(RawI8.same(List.of("Close: settle"), List.of("settle: paid", "Close: settle")));
        assertTrue(RawI8.same(List.of("Close: settle\nat line 3"), List.of("Close: settle")), "a trace's class is its first line");
        assertTrue(RawI8.same(null, List.of()));
    }

    @Test
    void ownState_onlyAnUntracedEntryFailure_withAJulcRefusalLater() {
        assertNotNull(RawI8.exception(OWN, ALL, List.of(), List.of("Stamp: continues")));
        // Codex's case: an own-datum edit with the singleton Aiken trace #params:mint0.0 (another arm's params check).
        assertNull(RawI8.exception(OWN, ALL, List.of("#params:mint0.0"), List.of("Stamp: continues")));
        assertNull(RawI8.exception(OWN, ALL, List.of("#read:spend0.1"), List.of("Stamp: continues")), "a read's key is not the own state's");
        assertNull(RawI8.exception(OWN, ALL, List.of(), List.of()), "JuLC untraced: no later refusal named");
        assertNull(RawI8.exception(OWN, ALL, List.of("Stamp: continues"), List.of("Stamp: continues")), "no difference");
    }

    @Test
    void readState_untracedOrItsOneReadKey_withAJulcRefusalLater() {
        assertNotNull(RawI8.exception(READ, ALL, List.of(), List.of("Buy: fresh")));
        assertNotNull(RawI8.exception(READ, ALL, List.of("#read:spend0.1"), List.of("Buy: fresh")));
        assertNull(RawI8.exception(READ, ALL, List.of("#params:mint0.0"), List.of("Buy: fresh")), "an unrelated prefix");
        assertNull(RawI8.exception(READ, ALL, List.of("#read:spend0.1", "Buy: fresh"), List.of("Buy: fresh")), "the key among others");
        assertNull(RawI8.exception(READ, ALL, List.of("Buy: fresh", "#read:spend0.1"), List.of("Buy: fresh")), "the key after another");
        assertNull(RawI8.exception(READ, ALL, List.of("#read:spend0.1"), List.of("#read:spend0.1", "Buy: fresh")), "JuLC names the same read");
        assertNull(RawI8.exception(READ, ALL, List.of("#read:spend0.1"), List.of()), "JuLC untraced");
    }

    @Test
    void depositClaim_onlyAnUntracedDecode_withAJulcRefusalLater() {
        assertNotNull(RawI8.exception(CLAIM, ALL, List.of(), List.of("#deposit:spend1.0")));
        assertNull(RawI8.exception(CLAIM, ALL, List.of("#read:spend0.1"), List.of("#deposit:spend1.0")));
        assertNull(RawI8.exception(CLAIM, ALL, List.of("#params:mint0.0"), List.of("#deposit:spend1.0")));
        assertNull(RawI8.exception(CLAIM, ALL, List.of(), List.of()));
    }

    @Test
    void noRefuseMorePosition_noException() {
        assertNull(RawI8.exception(null, ALL, List.of(), List.of("Stamp: continues")));
        assertNull(RawI8.exception(new RawI8.Position("9", "D12 class 9: none", "spend0", null, 0), ALL, List.of(), List.of("Stamp: continues")));
        assertThrows(IllegalArgumentException.class, () -> new RawI8.Position("2", "x", null, null, 0), "a position needs its arm");
    }

    @Test
    void julcsLaterRefusal_isAttributableToTheArm() {
        // #245 r4 C118, Codex's rows: another arm's keys (a Minting read 9, a Minting params check) are no exception.
        assertNull(RawI8.exception(READ, ALL, List.of("#read:mint99.9"), List.of("Buy: fresh")));
        assertNull(RawI8.exception(READ, ALL, List.of(), List.of("#params:mint0.0")));
        assertNull(RawI8.exception(OWN, ALL, List.of(), List.of("#params:mint0.0")));
        assertNull(RawI8.exception(CLAIM, ALL, List.of(), List.of("#deposit:spend0.0")), "another spend arm's key");
        // The arm's own later checks: a check's message, a key of the same arm; for a read, only a later read's key.
        assertNotNull(RawI8.exception(OWN, ALL, List.of(), List.of("#arg:spend0.0")));
        assertNotNull(RawI8.exception(READ, ALL, List.of(), List.of("#read:spend0.2")));
        assertNull(RawI8.exception(READ, ALL, List.of(), List.of("#read:spend0.1")), "the same read is not later");
        assertNull(RawI8.exception(READ, ALL, List.of(), List.of("#params:spend0.0")), "a params check precedes the reads");
        assertNull(RawI8.exception(READ, ALL, List.of("#read:spend0.2"), List.of("Buy: fresh")), "another read's entry key");
    }

    /**
     * #245 r5 C123: the complete JuLC list must be the arm's own (every trace in its inventory), and an exception needs an
     * inventory at all.
     */
    @Test
    void everyJulcTrace_isACheckOfTheArmsInventory() {
        var buy = new RawI8.Inventory(java.util.Set.of("Buy: fresh", "Buy: continues", "#read:spend0.1", "stale price"));
        assertNotNull(RawI8.exception(READ, buy, List.of(), List.of("Buy: fresh")));
        assertNotNull(RawI8.exception(READ, buy, List.of(), List.of("stale price")), "a require of the arm's method");
        assertNull(RawI8.exception(READ, buy, List.of(), List.of("Close: paid")), "another arm's conjunct");
        assertNull(RawI8.exception(READ, buy, List.of("#read:spend0.1"), List.of("Close: paid")));
        assertNull(RawI8.exception(READ, buy, List.of(), List.of("#read:spend0.99")), "a read the arm does not make");
        assertNull(RawI8.exception(READ, buy, List.of(), List.of("#params:mint0.0", "Buy: continues")), "a foreign trace in the sequence");
        assertNull(RawI8.exception(READ, RawI8.Inventory.NONE, List.of(), List.of("Buy: fresh")), "no inventory: no exception");
        assertNull(RawI8.exception(READ, null, List.of(), List.of("Buy: fresh")));
    }

    /**
     * #245 r5 C123 (the traced leg's sequences): a conjunct of the arm calling a validator helper brings the helper's
     * conjuncts (traced before it) into the arm's inventory, transitively; a helper no conjunct of the arm calls does not.
     */
    @Test
    void anArmsHelperCall_bringsTheHelpersConjuncts() throws Exception {
        var description = new com.fasterxml.jackson.databind.ObjectMapper().readTree("""
                {"x-joust": {"actions": [{"name": "tip", "redeemer": {"purpose": "spend", "constructor": "Tip", "index": 0}}]}}""");
        var ctx = org.julclang.core.PlutusData.constr(0, org.julclang.core.PlutusData.integer(0), org.julclang.core.PlutusData.constr(0),
                org.julclang.core.PlutusData.constr(1, org.julclang.core.PlutusData.integer(0), org.julclang.core.PlutusData.constr(1)));
        var strings = java.util.Set.of("Tip: settle(tx, own)", "settle: valueOk", "settle: check(x)", "check: inner", "other: lone",
                "Close: paid");
        var tip = RawI8.Inventory.of(description, ctx, null, strings);
        assertEquals(java.util.Set.of("Tip: settle(tx, own)", "settle: valueOk", "settle: check(x)", "check: inner"), tip.checks());
        assertNotNull(RawI8.exception(OWN, tip, List.of(), List.of("settle: valueOk", "Tip: settle(tx, own)")));
        assertNull(RawI8.exception(OWN, tip, List.of(), List.of("other: lone", "Tip: settle(tx, own)")), "a helper the arm does not call");
        assertNull(RawI8.exception(OWN, tip, List.of(), List.of("Close: paid")));
    }
}
