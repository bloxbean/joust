package org.julclang.state.testkit;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 r7 C-kind: the own state's class-2 position (both families: a payload field replaced, the payload's inner
 * constructor) is given only where the spent input's token kind is the arm's own kind (RawKindCases), by the one decision
 * both legs and the processor gate take it from: {@link RawPositions#datum} on {@link RawArm#of} over a real description.
 */
class RawKindTest {
    static final Path DIR = Path.of("src/test/resources/raw-kind");

    @Test
    void theOwnStatesPosition_onlyWhereTheTokenKindIsTheArmsOwn() {
        var bad = RawKindCases.mismatches(RawKindCases.descriptions(DIR), (c, d) -> {
            var arm = RawArm.of(d, null, c.context(), null);
            var p = RawPositions.datum(c.variant(), c.context(), arm, LedgerShape.Mintable.of(d));
            return p == null ? null : p.description();
        });
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /** The arm's spent kind, from the description's call under the redeemer's purpose and constructor index. */
    @Test
    void theSpentKind_byTheRedeemersCall_neverWiderThanItsKind() throws Exception {
        var d = RawKindCases.descriptions(DIR);
        java.util.function.BiFunction<String, Integer, RawArm> arm = (c, i) ->
                RawArm.of(d.apply(c), null, RawKindCases.spend(i, org.julclang.ledger.Value.lovelace(java.math.BigInteger.TWO), RawKindCases.holding(0)), null);
        assertEquals("own state", arm.apply("Bank", 0).spentKind());
        assertEquals(-1, arm.apply("Bank", 0).holdingTag());
        assertEquals("Holding", arm.apply("Bank", 2).spentKind());
        assertEquals(-1, arm.apply("Bank", 2).holdingTag(), "one owned type: its one Holding");
        assertEquals("Holding", arm.apply("Bank", 4).spentKind(), "ownedDestroy");
        assertEquals("own state", arm.apply("Counter2", 2).spentKind(), "destroy");
        assertEquals(0, arm.apply("Guild", 3).holdingTag(), "levelUp: Holding_Hero");
        assertEquals(1, arm.apply("Guild", 5).holdingTag(), "enchant: Holding_Item");
        assertEquals(1, arm.apply("Guild", 8).holdingTag(), "scrap: Holding_Item");
        for (int keyed : new int[] {1, 2, 4, 5, 6}) assertNull(arm.apply("Keys", keyed).spentKind(), "Keys " + keyed + ": a keyed call");
        assertNull(arm.apply("Bank", 9).spentKind(), "no call under the constructor");
        assertEquals("own state", arm.apply("Pool", 3).spentKind(), "the batch arm (x-joust.intents.batch, Batch)");
        assertTrue(arm.apply("Pool", 3).batch());
        assertNull(arm.apply("Pool", 4).spentKind(), "InBatch");
        assertNull(arm.apply("Pool", 5).spentKind(), "CancelIntent");
        // The batch's index with a call under it, or under another constructor name: no kind.
        var mb = new com.fasterxml.jackson.databind.ObjectMapper();
        var withCall = mb.readTree("""
                {"x-joust": {"intents": {"batch": {"constructor": "Batch", "index": 0}}, "actions": [
                  {"name": "a", "kind": "action", "redeemer": {"purpose": "spend", "index": 0}}]}}""");
        var renamed = mb.readTree("""
                {"x-joust": {"intents": {"batch": {"constructor": "Run", "index": 0}}, "actions": []}}""");
        var ctx0 = RawKindCases.spend(0, org.julclang.ledger.Value.lovelace(java.math.BigInteger.TWO), RawKindCases.holding(0));
        assertNull(RawArm.of(withCall, null, ctx0, null).spentKind(), "a call under the batch's index");
        assertNull(RawArm.of(renamed, null, ctx0, null).spentKind(), "the batch's constructor is not Batch");
        // Two calls of different kinds under one constructor; a Holding call whose type the description does not list; a
        // kind DescriptionWriter emits for no spent state's call (a move): no kind.
        var m = new com.fasterxml.jackson.databind.ObjectMapper();
        var x = m.readTree("""
                {"x-joust": {"owned": [{"type": "C.A", "tag": 0, "multi": true}, {"type": "C.B", "tag": 1, "multi": true}], "actions": [
                  {"name": "a", "kind": "action", "redeemer": {"purpose": "spend", "index": 0}},
                  {"name": "b", "kind": "ownedAction", "owned": "C.A", "redeemer": {"purpose": "spend", "index": 0}},
                  {"name": "c", "kind": "ownedAction", "owned": "C.Z", "redeemer": {"purpose": "spend", "index": 1}},
                  {"name": "d", "kind": "move", "owned": "C.A", "redeemer": {"purpose": "spend", "index": 2}},
                  {"name": "e", "kind": "ownedAction", "redeemer": {"purpose": "spend", "index": 3}},
                  {"name": "f", "kind": "ownedAction", "owned": "C.B", "redeemer": {"purpose": "spend", "index": 4}}]}}""");
        java.util.function.IntFunction<RawArm> of = i -> RawArm.of(x, null,
                RawKindCases.spend(i, org.julclang.ledger.Value.lovelace(java.math.BigInteger.TWO), RawKindCases.holding(0)), null);
        assertNull(of.apply(0).spentKind(), "two calls of different kinds");
        assertNull(of.apply(1).spentKind(), "a type the description does not list");
        assertNull(of.apply(2).spentKind(), "a move");
        assertNull(of.apply(3).spentKind(), "a Holding call naming no type, on several types");
        assertEquals("Holding", of.apply(4).spentKind());
        assertEquals(1, of.apply(4).holdingTag());
    }
}
