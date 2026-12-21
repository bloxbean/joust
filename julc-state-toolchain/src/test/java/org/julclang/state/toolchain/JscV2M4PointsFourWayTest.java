package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.Interpreter.BigMapV;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.julclang.state.toolchain.FourWay.b;
import static org.julclang.state.toolchain.FourWay.rec;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.ANN;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.BEN;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.CAT;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.DSL;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.OWNER;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.at;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.n;
import static org.julclang.state.toolchain.JscV2M1aFourWayTest.report;
import static org.julclang.state.toolchain.TransitionParityTest.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR-0026 M4: Points (a BigMap<Key, Int> beside plain fields, the dsl's loyalty-points example) on J3's four legs, so
 * the M4 Aiken leg (aikenLegM4Test) meets it: create (the empty map committed), award, spend (to zero: the holder
 * removed), give (to oneself and to others: two writes, a self-read through a write), close (an empty map only) and the
 * view, each over an empty and a non-empty map, with accepted and refused calls on every arm.
 */
class JscV2M4PointsFourWayTest {

    static FourWay points;

    @BeforeAll
    static void build() throws Exception {
        org.julclang.stdlib.Builtins.setCryptoProvider(new org.julclang.state.runtime.CclCryptoProvider());
        String file = "org/julclang/state/examples/dsl/Points.jsc";
        Map<String, String> files = Map.of(file, Files.readString(DSL.resolve("Points.jsc")));
        var r = Toolchain.build(files, Map.of());
        assertTrue(r.ok(), r.diagnostics().toString());
        var c = r.contracts().get(0);
        points = new FourWay(c.name(), files.get(file), c.transitions());
    }

    static Rec state(Map<Bytes, Object> held, long supply) {
        return rec("State", b(OWNER), n(supply), BigMapV.of(held));
    }

    @Test
    void points_awardSpendGiveClose() throws Exception {
        var f = points;
        assertTrue(f.check("init", null, List.of(), at(OWNER, 0, 0), OWNER).startsWith("ok:"));

        Map<Bytes, Object> held = new LinkedHashMap<>();
        held.put(b(ANN), n(40));
        held.put(b(BEN), n(10));
        for (Map<Bytes, Object> m : List.<Map<Bytes, Object>>of(Map.of(), held)) {
            Rec s = state(m, m.isEmpty() ? 0 : 50);
            for (byte[] caller : List.of(OWNER, ANN)) {
                for (long amount : List.of(1L, 0L, -3L)) {
                    for (byte[] to : List.of(ANN, CAT)) f.check("award", s, List.of(b(to), n(amount)), at(caller, 0, 0), caller);
                }
            }
            for (byte[] who : List.of(ANN, BEN, CAT)) {
                for (long amount : List.of(1L, 10L, 40L, 41L, 0L)) f.check("spend", s, List.of(n(amount)), at(who, 0, 0), who);
            }
            for (byte[] from : List.of(ANN, CAT)) {
                for (byte[] to : List.of(BEN, from, CAT)) {
                    for (long amount : List.of(1L, 40L, 41L, 0L)) f.check("give", s, List.of(b(to), n(amount)), at(from, 0, 0), from);
                }
            }
            for (byte[] caller : List.of(OWNER, ANN)) f.check("close", s, List.of(), at(caller, 0, 5_000_000), caller);
            for (byte[] who : List.of(ANN, CAT)) f.check("pointsOf", s, List.of(b(who)), null, null);
        }
        // By hand: spending everything removes the holder; a give to oneself changes nothing; an empty map closes.
        Map<Bytes, Object> spent = new LinkedHashMap<>(held);
        spent.remove(b(BEN));
        assertEquals("ok:" + result(f.java(state(spent, 40)), null),
                f.check("spend", state(held, 50), List.of(n(10)), at(BEN, 0, 0), BEN), "BEN spends all: removed");
        assertEquals("ok:" + result(f.java(state(held, 50)), null),
                f.check("give", state(held, 50), List.of(b(ANN), n(40)), at(ANN, 0, 0), ANN), "a give to oneself");
        assertEquals("refused", f.check("close", state(held, 50), List.of(), at(OWNER, 0, 5_000_000), OWNER), "points are still out");
        var pays = org.julclang.core.types.JulcList.of(new org.julclang.state.api.Payout(OWNER, BigInteger.valueOf(5_000_000)));
        assertEquals("ok:" + result(null, pays), f.check("close", state(Map.of(), 0), List.of(), at(OWNER, 0, 5_000_000), OWNER));
        report(f);
    }
}
