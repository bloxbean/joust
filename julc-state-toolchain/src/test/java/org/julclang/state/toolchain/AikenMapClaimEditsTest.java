package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.BytesData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.IntData;
import org.julclang.core.PlutusData.ListData;
import org.julclang.core.PlutusData.MapData;
import org.julclang.state.testkit.RawContexts;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #262 r4 (after #253 r6 V643, the coordinator's condition): AikenMapClaimEdits emits "a write of nothing" only on a write
 * that changes its entry (before differs from after, the roots' guard): on a write that already writes nothing the edit
 * would change neither base (vacuous). Every other write edit is emitted on both.
 */
class AikenMapClaimEditsTest {

    static byte[] fill(int n, int b) {
        byte[] x = new byte[n];
        Arrays.fill(x, (byte) b);
        return x;
    }

    /** A map entry: {@code Constr 0 [B key, Bool present, value]}. */
    static PlutusData entry(int key, boolean present, int value) {
        return new ConstrData(0, List.of(new BytesData(fill(4, key)), new ConstrData(present ? 1 : 0, List.of()), new IntData(BigInteger.valueOf(value))));
    }

    /** A write: {@code Constr 0 [before, after]}. */
    static PlutusData write(PlutusData before, PlutusData after) {
        return new ConstrData(0, List.of(before, after));
    }

    /** A script context whose only redeemer is a MapClaims of one claim with {@code writes}. */
    static PlutusData context(List<PlutusData> writes) {
        PlutusData owner = new ConstrData(0, List.of(new BytesData(fill(32, 0xA0)), new IntData(BigInteger.ZERO)));
        PlutusData claim = new ConstrData(0, List.of(new BytesData(fill(28, 0x5C)), owner, new IntData(BigInteger.ZERO),
                new BytesData(fill(32, 1)), new ListData(List.of()), new ListData(writes), new BytesData(fill(32, 2))));
        PlutusData claims = new ConstrData(0, List.of(new ListData(List.of(claim))));
        var fields = new ArrayList<PlutusData>();
        for (int i = 0; i < 16; i++) fields.add(new ListData(List.of()));
        fields.set(9, new MapData(List.of(new PlutusData.Pair(new ConstrData(4, List.of(new ConstrData(1, List.of(new BytesData(fill(28, 0x5C)))))), claims))));
        return new ConstrData(0, List.of(new ConstrData(0, fields), new ConstrData(0, List.of()),
                new ConstrData(4, List.of(new ConstrData(1, List.of(new BytesData(fill(28, 0x5C))))))));
    }

    static List<String> names(PlutusData c) {
        return AikenMapClaimEdits.variants(c).stream().map(RawContexts.Variant::name).toList();
    }

    @Test
    void aWriteOfNothing_isEmittedOnAChangingWrite_notOnANoOpWrite() {
        PlutusData changing = write(entry(1, true, 5), entry(1, true, 6));
        PlutusData noOp = write(entry(2, true, 7), entry(2, true, 7));
        PlutusData c = context(List.of(changing, noOp));
        List<String> names = names(c);
        String w0 = "redeemer 0's claims[0] write 0", w1 = "redeemer 0's claims[0] write 1";
        assertTrue(names.contains(w0 + "'s after = its before (a write of nothing)"), names.toString());
        assertFalse(names.contains(w1 + "'s after = its before (a write of nothing)"), "the no-op write: the edit would change nothing");
        // Every other edit of a write stays on both.
        for (String other : List.of(" missing", " duplicated", "'s after value replaced", "'s after present flipped", "'s before present flipped",
                "'s key changed (before and after)")) {
            assertTrue(names.contains(w0 + other), w0 + other);
            assertTrue(names.contains(w1 + other), w1 + other);
        }
        // The emitted edit is not vacuous: it changes the context (after := before on the changing write).
        var edit = AikenMapClaimEdits.variants(c).stream().filter(v -> v.name().equals(w0 + "'s after = its before (a write of nothing)")).findFirst().orElseThrow();
        assertNotEquals(c, edit.edit().apply(c, k -> k));
        assertEquals(context(List.of(write(entry(1, true, 5), entry(1, true, 5)), noOp)), edit.edit().apply(c, k -> k));
        // A write that differs only in its present flag (an insert or a removal) changes its entry too: emitted.
        assertTrue(names(context(List.of(write(entry(3, false, 0), entry(3, true, 0))))).contains(w0 + "'s after = its before (a write of nothing)"));
    }

    /** The gate over one arm's base, its evaluated edits those of {@code names}. */
    static List<String> gate(PlutusData base, java.util.function.Predicate<String> evaluated) {
        var writes = new java.util.TreeMap<String, AikenLeg.MapWrites>();
        AikenLeg.mapWriteBase(writes, "Bounds SPEND #1", "base", base);
        for (String n : names(base)) if (evaluated.test(n)) AikenLeg.mapWriteEdit(writes, "Bounds SPEND #1", "base", n);
        return AikenLeg.mapWriteProblems(writes);
    }

    /**
     * #262 r5 C349 (Codex): the map writes are an inventory of the bases (independent of the edits), so an arm that loses
     * the family alone, or every semantic write edit, fails; the inventory reads the writes the guard reads.
     */
    @Test
    void theMapWriteGate_takesItsWritesFromTheBase_notFromTheEdits() {
        PlutusData changing = write(entry(1, true, 5), entry(1, true, 6)), noOp = write(entry(2, true, 7), entry(2, true, 7));
        PlutusData c = context(List.of(changing, noOp));
        String w0 = "redeemer 0's claims[0] write 0", w1 = "redeemer 0's claims[0] write 1";
        assertEquals(List.of(w0, w1), AikenMapClaimEdits.writes(c, false));
        assertEquals(List.of(w0), AikenMapClaimEdits.writes(c, true));
        // The control: every edit evaluated.
        assertEquals(List.of(), gate(c, n -> true));
        // The family lost alone (the guard taking a changing write).
        var family = gate(c, n -> !n.equals(w0 + "'s after = its before (a write of nothing)"));
        assertEquals(1, family.size(), family.toString());
        assertTrue(family.get(0).contains("a changing write without an evaluated \"a write of nothing\"") && family.get(0).contains(w0), family.toString());
        // Every semantic write edit of the arm lost (Codex's probe): the arm stays in the inventory and fails.
        var all = gate(c, n -> !AikenLeg.MAP_WRITE.matcher(n).matches());
        assertTrue(all.stream().anyMatch(x -> x.startsWith("Bounds SPEND #1: 2 × a write with no evaluated semantic write edit")), all.toString());
        assertTrue(all.stream().anyMatch(x -> x.contains("a changing write without")), all.toString());
        // An arm whose writes all write nothing (no family expected) still needs its other write edits.
        PlutusData noOps = context(List.of(noOp));
        assertEquals(List.of(), gate(noOps, n -> true));
        var lost = gate(noOps, n -> !AikenLeg.MAP_WRITE.matcher(n).matches());
        assertEquals(1, lost.size(), lost.toString());
        assertTrue(lost.get(0).contains("a write with no evaluated semantic write edit"), lost.toString());
        // The guard reversed: a write of nothing on a no-op write fails too.
        var writes = new java.util.TreeMap<String, AikenLeg.MapWrites>();
        AikenLeg.mapWriteBase(writes, "Bounds SPEND #1", "base", noOps);
        for (String n : names(noOps)) AikenLeg.mapWriteEdit(writes, "Bounds SPEND #1", "base", n);
        AikenLeg.mapWriteEdit(writes, "Bounds SPEND #1", "base", "redeemer 0's claims[0] write 0's after = its before (a write of nothing)");
        assertTrue(AikenLeg.mapWriteProblems(writes).stream().anyMatch(x -> x.contains("on a write that writes nothing")), writes.toString());
        // A context without MapClaims has no writes.
        assertEquals(List.of(), AikenMapClaimEdits.writes(new ConstrData(0, List.of()), false));
    }
}
