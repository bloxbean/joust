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
        // #253 r6 C217 (#262 r3 C324): complete trace strings, never a trace's first line alone.
        assertFalse(RawI8.same(List.of("Close: settle\nat line 3"), List.of("Close: settle")));
        assertFalse(RawI8.same(List.of("same\nfirst"), List.of("same\nsecond")));
        assertFalse(RawI8.same(List.of("Close: settle "), List.of("Close: settle")), "not even stripped");
        assertTrue(RawI8.same(List.of("same\nfirst"), List.of("same\nfirst")));
        assertTrue(RawI8.same(null, List.of()));
        assertEquals("Close: settle", RawI8.traceClass("Close: settle\nat line 3"), "a key (attribution) is still the first line");
    }

    @Test
    void refuseMore_needsAnUntracedAikenRefusalAtTheEntry() {
        // #262 r3 V1010/V1011 (C324): an otherwise eligible position, Aiken refusing traced downstream: not admitted.
        assertNotNull(RawI8.refuseMore(OWN, List.of()));
        assertNotNull(RawI8.refuseMore(OWN, null));
        assertNull(RawI8.refuseMore(OWN, List.of("Stamp: continues")), "a traced Aiken refusal downstream");
        assertNotNull(RawI8.refuseMore(READ, List.of("#read:spend0.1")), "a read's own entry key alone");
        assertNull(RawI8.refuseMore(READ, List.of("#read:spend0.1", "Buy: fresh")));
        assertNull(RawI8.refuseMore(READ, List.of("Buy: fresh")));
        assertNull(RawI8.refuseMore(OWN, List.of("#read:spend0.1")), "an entry key at a class-2 position");
        assertNull(RawI8.refuseMore(null, List.of()), "no position");
        // #262 r4 C330: the entry key is compared as the complete string, alone: a multi-line key, a key with changed
        // whitespace, the key twice or beside an empty trace is no entry (only the exact singleton and the empty list are).
        assertNull(RawI8.refuseMore(READ, List.of("#read:spend0.1\nStamp: continues")), "a multi-line key");
        assertNull(RawI8.refuseMore(READ, List.of("#read:spend0.1 ")), "trailing whitespace");
        assertNull(RawI8.refuseMore(READ, List.of(" #read:spend0.1")), "leading whitespace");
        assertNull(RawI8.refuseMore(READ, List.of("#read: spend0.1")), "inner whitespace");
        assertNull(RawI8.refuseMore(READ, List.of("#read:spend0.1", "#read:spend0.1")), "the key twice");
        assertNull(RawI8.refuseMore(READ, List.of("#read:spend0.1", "")), "the key and an empty trace");
        assertNull(RawI8.refuseMore(READ, List.of("")), "one empty trace is a trace");
        assertNull(RawI8.refuseMore(OWN, List.of("")), "one empty trace at class 2 too");
        assertNotNull(RawI8.refuseMore(READ, List.of()), "the empty list");
    }

    @Test
    void aCrossedCase_needsTheExactTraceString_inTheInventory() {
        // C217: a JuLC trace with more after the check's name is not the check: no exception.
        assertNotNull(RawI8.exception(OWN, ALL, List.of(), List.of("Stamp: continues")));
        assertNull(RawI8.exception(OWN, ALL, List.of(), List.of("Stamp: continues\nother")));
        assertNull(RawI8.exception(READ, ALL, List.of("#read:spend0.1\nother"), List.of("Buy: fresh")), "the entry key exactly");
        assertNull(RawI8.exception(OWN, ALL, List.of("Stamp: continues"), List.of("Stamp: continues\nother")), "a difference past the first line");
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

    /**
     * #253 r7 (2a, the coordinator's ruling, mirroring class 3's r19 rule; confirmed by ADR r36 review F65): class 4's crossed case
     * also admits JuLC refusing later at one of that handler's own require keys (Aiken untraced: the refuse-more decode runs
     * before the handler body). Every JuLC trace, a complete string, is the purpose's conjunct or the handler's key; another
     * handler's key, a traced Aiken refusal, another class, or a key the inventory does not hold: none. A well-typed
     * control (both refuse at the require, equal lists) is no difference at all.
     */
    @Test
    void classFour_crossedCase_admitsTheHandlersOwnRequireKeys_only() {
        var p = new RawI8.Position("4", "D12 class 4: this voter's action ids and votes, decoded at entry", "vote0", null, 0);
        var unit = new RawI8.Inventory(java.util.Set.of("vote: quorum"), true).withHandlerKeys(java.util.Set.of("no abstention", "#params:vote0.0"),
                java.util.Set.of("no abstention", "cap exceeded", "vote: quorum", "#params:vote0.0"));
        assertEquals(java.util.Set.of("no abstention"), unit.handlerKeys(), "kept: a key the program traces, never an entry key");
        String x = RawI8.exception(p, unit, List.of(), List.of("no abstention"));
        assertNotNull(x, "the handler's own require, Aiken untraced");
        assertTrue(x.endsWith(RawI8.HANDLER_REQUIRE), x);
        assertNotNull(RawI8.exception(p, unit, List.of(), List.of("vote: quorum", "no abstention")), "a conjunct, then the require");
        assertFalse(RawI8.exception(p, unit, List.of(), List.of("vote: quorum")).endsWith(RawI8.HANDLER_REQUIRE), "a conjunct alone: as before");
        // Negatives.
        assertNull(RawI8.exception(p, unit, List.of(), List.of("cap exceeded")), "another handler's key");
        assertNull(RawI8.exception(p, unit, List.of("no abstention"), List.of("no abstention", "x")), "Aiken traced");
        assertNull(RawI8.exception(p, unit, List.of("vote: quorum"), List.of("no abstention")), "Aiken traced at a conjunct");
        assertNull(RawI8.exception(p, unit, List.of(), List.of("no abstention ")), "a complete string only");
        assertNull(RawI8.exception(p, new RawI8.Inventory(java.util.Set.of("vote: quorum"), true), List.of(), List.of("no abstention")),
                "no handler keys: as before");
        var two = new RawI8.Position("2", "D12 class 2: the own state's typed decode", "vote0", null, 0);
        var arm = new RawI8.Inventory(java.util.Set.of("vote: quorum")).withHandlerKeys(java.util.Set.of("no abstention"), java.util.Set.of("no abstention"));
        assertNull(RawI8.exception(two, arm, List.of(), List.of("no abstention")), "class 4 only");
        // The well-typed control: both refuse at the require with equal lists (no difference, nothing to admit).
        assertNull(RawI8.exception(p, unit, List.of("no abstention"), List.of("no abstention")));
    }
}
