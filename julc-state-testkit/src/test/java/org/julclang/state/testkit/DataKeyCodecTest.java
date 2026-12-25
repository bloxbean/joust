package org.julclang.state.testkit;

import org.julclang.core.PlutusData;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** #253 r7 C334: DataKey's exact encoding decodes back to the same data, at any depth, and refuses anything else. */
class DataKeyCodecTest {
    static void roundTrips(PlutusData d) {
        byte[] b = DataKey.bytes(d);
        PlutusData back = DataKey.decode(b);
        assertEquals(DataKey.of(d), DataKey.of(back));
        assertArrayEquals(b, DataKey.bytes(back));
    }

    @Test
    void everyKind_roundTrips_emptyContainersAndWideValuesIncluded() {
        roundTrips(PlutusData.integer(0));
        roundTrips(PlutusData.integer(-1));
        roundTrips(new PlutusData.IntData(BigInteger.TWO.pow(200).negate()));
        roundTrips(PlutusData.bytes(new byte[0]));
        roundTrips(PlutusData.bytes(StateHarness.fill(28, 0xD0)));
        roundTrips(new PlutusData.ConstrData(BigInteger.TWO.pow(40), List.of()));
        roundTrips(new PlutusData.ListData(List.of()));
        roundTrips(new PlutusData.MapData(List.of()));
        roundTrips(PlutusData.constr(3, PlutusData.integer(7), new PlutusData.ListData(List.of(PlutusData.bytes(new byte[]{1}), PlutusData.integer(2))),
                new PlutusData.MapData(List.of(new PlutusData.Pair(PlutusData.bytes(new byte[]{9}), PlutusData.integer(1)),
                        new PlutusData.Pair(PlutusData.bytes(new byte[]{9}), new PlutusData.MapData(List.of()))))));
    }

    @Test
    void aDatum100000LevelsDeep_roundTrips_withoutRecursion() {
        PlutusData deep = PlutusData.integer(7);
        for (int i = 0; i < 100_000; i++) deep = new PlutusData.ConstrData(0, List.of(deep, new PlutusData.ListData(List.of())));
        roundTrips(deep);
    }

    @Test
    void malformedOrTrailingBytes_areRefused() {
        byte[] b = DataKey.bytes(PlutusData.constr(0, PlutusData.integer(1)));
        assertThrows(IllegalArgumentException.class, () -> DataKey.decode(java.util.Arrays.copyOf(b, b.length - 1)), "truncated");
        assertThrows(IllegalArgumentException.class, () -> DataKey.decode(java.util.Arrays.copyOf(b, b.length + 1)), "trailing");
        assertThrows(IllegalArgumentException.class, () -> DataKey.decode(new byte[]{'X'}), "another kind");
        assertThrows(IllegalArgumentException.class, () -> DataKey.decode(new byte[0]), "empty");
    }
}
