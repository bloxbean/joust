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
}
