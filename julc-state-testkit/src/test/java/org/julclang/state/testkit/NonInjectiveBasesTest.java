package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** #253 r7 C338 (b', the coordinator's ruling): a base pair the renaming is not one to one on is no rule-8 base, pinned exactly. */
class NonInjectiveBasesTest {
    static final byte[] JULC = StateHarness.fill(28, 0x10), AIKEN = StateHarness.fill(28, 0x50), OTHER = StateHarness.fill(28, 0x20);

    static PlutusData list(byte[]... xs) {
        return new PlutusData.ListData(java.util.Arrays.stream(xs).<PlutusData>map(PlutusData.BytesData::new).toList());
    }

    @Test
    void aBaseHoldingTheValueTheRenamingTargets_isRejectedAndPinned() {
        // M1VectorsAikenTest's own-policy argument: the JuLC base holds its hash and, as data, the Aiken hash; the Aiken
        // base holds the Aiken hash twice. The hash's renaming makes the two JuLC values one.
        PlutusData jb = list(JULC, AIKEN), ab = list(AIKEN, AIKEN);
        var c = RawTranslation.nonInjectiveBase(jb, ab, JULC, AIKEN);
        assertNotNull(c, "the renaming is not one to one on the base pair");
        assertEquals(HexFormat.of().formatHex(AIKEN), c.image());
        assertNotNull(RawTranslation.checkBase(jb, ab, RawTranslation.learn(jb, ab, JULC, AIKEN)), "the same predicate as C338's base check");
        var set = new NonInjectiveBases();
        assertTrue(set.excluded("Vectors SPEND #1", jb, ab, JULC, AIKEN));
        assertTrue(set.excluded("Vectors SPEND #1", jb, ab, JULC, AIKEN), "the same base again: still excluded, recorded once");
        assertEquals(1, set.size());
        String row = "dsl-aiken\tdefault\tVectors SPEND #1\t" + DataKey.digest(jb) + "\t" + HexFormat.of().formatHex(AIKEN);
        assertEquals(List.of(row), set.rows("dsl-aiken", "default"));
        // Pinned: no problem. Pinned for another build or leg only: a problem.
        assertEquals(List.of(), NonInjectiveBases.problems("# pins\n" + row + "\n", "dsl-aiken", "default", set.rows("dsl-aiken", "default")));
        String traced = row.replace("\tdefault\t", "\ttraced\t");
        assertEquals(1, NonInjectiveBases.problems(traced + "\n", "dsl-aiken", "default", set.rows("dsl-aiken", "default")).size());
    }

    @Test
    void anUnpinnedBase_fails_andAPinnedOneNotSeen_fails() {
        PlutusData jb = list(JULC, AIKEN), ab = list(AIKEN, AIKEN);
        var set = new NonInjectiveBases();
        assertTrue(set.excluded("Vectors SPEND #1", jb, ab, JULC, AIKEN));
        var unpinned = NonInjectiveBases.problems("# no pins\n", "dsl-aiken", "default", set.rows("dsl-aiken", "default"));
        assertEquals(1, unpinned.size());
        assertTrue(unpinned.get(0).startsWith("a non-injective base not pinned"), unpinned.get(0));
        String gone = "dsl-aiken\tdefault\tVectors SPEND #1\t" + "00".repeat(32) + "\t" + HexFormat.of().formatHex(AIKEN);
        var stale = NonInjectiveBases.problems(gone + "\n", "dsl-aiken", "default", List.of());
        assertEquals(1, stale.size());
        assertTrue(stale.get(0).startsWith("a pinned non-injective base not seen"), stale.get(0));
    }

    @Test
    void aNonCollidingControl_isAnOrdinaryBase() {
        PlutusData jb = list(JULC, OTHER), ab = list(AIKEN, OTHER);
        assertNull(RawTranslation.nonInjectiveBase(jb, ab, JULC, AIKEN));
        assertNull(RawTranslation.checkBase(jb, ab, RawTranslation.learn(jb, ab, JULC, AIKEN)), "a translation of each other");
        var set = new NonInjectiveBases();
        assertFalse(set.excluded("Vectors SPEND #1", jb, ab, JULC, AIKEN));
        assertEquals(0, set.size());
        assertEquals(List.of(), NonInjectiveBases.problems("", "dsl-aiken", "default", set.rows("dsl-aiken", "default")));
    }
}
