package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.julclang.core.PlutusData.ConstrData;
import org.julclang.core.PlutusData.ListData;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 F56 (every base): a jointly accepted context may hold a 100,000-level opaque datum (JscV2M3cAttackTest's
 * aDeepOpaqueDatum), and with every context a base, rule 8 edits it. Every family (RawContexts and RawContextsExtra) and
 * the translation's classification walk it without recursion.
 */
class RawDeepDataTest {
    static PlutusData deepContext() {
        return deepContext(PlutusData.integer(7));
    }

    /** The context with an output whose inline datum is {@code leaf} beneath 100,000 list levels. */
    static PlutusData deepContext(PlutusData leaf) {
        PlutusData deep = leaf;
        for (int i = 0; i < 100_000; i++) deep = new ListData(List.of(deep));
        var sc = (ConstrData) RawTranslationTest.burnPlusOtherMint();
        var info = (ConstrData) sc.fields().get(0);
        var fields = new ArrayList<>(info.fields());
        var outputs = new ArrayList<>(((ListData) fields.get(2)).items());
        PlutusData address = new ConstrData(0, List.of(new ConstrData(0, List.of(PlutusData.bytes(new byte[28]))), new ConstrData(1, List.of())));
        PlutusData value = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[0]),
                new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[0]), PlutusData.integer(2_000_000)))))));
        outputs.add(new ConstrData(0, List.of(address, value, new ConstrData(2, List.of(deep)), new ConstrData(1, List.of()))));
        fields.set(2, new ListData(outputs));
        return new ConstrData(sc.tag(), List.of(new ConstrData(info.tag(), fields), sc.fields().get(1), sc.fields().get(2)));
    }

    @Test
    void everyFamily_andTheClassification_walkA100000LevelDatum_withoutRecursion() {
        PlutusData j = deepContext();
        PlutusData a = RawTranslation.translated(j, RawTranslationTest.JULC, RawTranslationTest.AIKEN);
        var r = RawTranslation.learn(j, a, RawTranslationTest.JULC, RawTranslationTest.AIKEN);
        String base = RawTranslation.checkBase(j, a, r);
        assertNull(base);
        var variants = new ArrayList<>(RawContexts.variants(j));
        variants.addAll(RawContextsExtra.variants(j));
        assertFalse(variants.isEmpty());
        var rename = RawContexts.renaming(RawTranslationTest.JULC, RawTranslationTest.AIKEN);
        int paired = 0;
        for (var v : variants) {
            PlutusData jc = v.edit().apply(j, k -> k), ac = v.edit().apply(a, rename);
            var verdict = RawTranslation.classify(j, base, jc, ac, r, RawTranslationTest.JULC, v.edit());
            assertNotNull(verdict.kind(), v.name());
            if (verdict.kind() == RawTranslation.Kind.PAIRED) paired++;
        }
        assertTrue(paired > 0, "no family paired on the deep context");
    }

    @Test
    void theRepeatedKeyFamily_onAMapBeneath100000Levels_underAConstructorTagBeyondAnInt_isStackSafe() {
        // #253 r6 C221 (Codex's cases): a map 100,000 list levels down (the repeated-key edits locate and rebuild it), its
        // datum under constructor 2^33 (the full tag kept).
        PlutusData map = new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{1}), PlutusData.integer(1)),
                new PlutusData.Pair(PlutusData.bytes(new byte[]{2}), PlutusData.integer(2))));
        PlutusData j = deepContext(new ConstrData(java.math.BigInteger.TWO.pow(33), List.of(map)));
        PlutusData a = RawTranslation.translated(j, RawTranslationTest.JULC, RawTranslationTest.AIKEN);
        var r = RawTranslation.learn(j, a, RawTranslationTest.JULC, RawTranslationTest.AIKEN);
        String base = RawTranslation.checkBase(j, a, r);
        assertNull(base);
        var variants = new ArrayList<>(RawContexts.variants(j));
        variants.addAll(RawContextsExtra.variants(j));
        var rename = RawContexts.renaming(RawTranslationTest.JULC, RawTranslationTest.AIKEN);
        int deepMap = 0;
        for (var v : variants) {
            PlutusData jc = v.edit().apply(j, k -> k), ac = v.edit().apply(a, rename);
            assertNotNull(RawTranslation.classify(j, base, jc, ac, r, RawTranslationTest.JULC, v.edit()).kind(), v.name());
            if (RawTranslation.changes(j, jc, r, true).paths().stream().anyMatch(x -> x.length() > 300_000)) deepMap++;
        }
        assertTrue(deepMap > 0, "no edit of the deep map");
    }
}
