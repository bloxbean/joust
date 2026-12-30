package org.julclang.state.examples.dsl;

import org.julclang.core.PlutusData;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** #245 r4 (fail closed): AikenLegs' residual check finds the other build's hash at any depth, as a key or a value. */
class AikenLegsLeakTest {
    @Test
    void theOtherBuildsHash_isFoundAnywhere() {
        byte[] h = new byte[28];
        java.util.Arrays.fill(h, (byte) 0x46);
        PlutusData clean = PlutusData.constr(0, PlutusData.integer(1), new PlutusData.ListData(List.of(PlutusData.bytes(new byte[28]))));
        assertNull(AikenLegs.leak(clean, h, "x"));
        PlutusData inKey = PlutusData.constr(0, new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(h), PlutusData.integer(1)))));
        assertTrue(AikenLegs.leak(inKey, h, "x").startsWith("untranslated"));
        PlutusData deep = PlutusData.bytes(h);
        for (int i = 0; i < 100_000; i++) deep = new PlutusData.ConstrData(0, List.of(deep));
        assertNotNull(AikenLegs.leak(deep, h, "x"));
        assertThrows(IllegalStateException.class, () -> AikenLegs.noLeak(inKey, h));
    }
}
