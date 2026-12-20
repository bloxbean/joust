package org.julclang.state.dsl.v2;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #237: {@code withoutLovelace(v)} (semantics §3.12) drops only the entry (empty, empty), as on-chain's
 * {@code insertCoin("", "", 0, v)} does. Another token under the empty policy stays; the policy goes only when nothing is
 * left under it.
 */
class JscV2WithoutLovelaceTest {

    static final String SRC = "jsc 1\npackage t\nimport { withoutLovelace } from \"std/value\"\ncontract D {\n"
            + "  state { n: Int }\n  init() { return { n: 0 } }\n"
            + "  fn rest(v: Value): Value = withoutLovelace(v)\n}\n";
    static final String P = "70".repeat(28);

    static Interpreter.ValueV value(Object... pnq) {
        var m = new TreeMap<String, TreeMap<String, BigInteger>>();
        for (int k = 0; k < pnq.length; k += 3) {
            m.computeIfAbsent((String) pnq[k], x -> new TreeMap<>()).put((String) pnq[k + 1], BigInteger.valueOf((Integer) pnq[k + 2]));
        }
        return new Interpreter.ValueV(m);
    }

    @Test
    void withoutLovelace_dropsOnlyTheLovelaceEntry() {
        var in = JscV2.interpreter(SRC, "D.jsc", Interpreter.JDK_HASHES);
        // { #"": { #"01": 1 } }: no lovelace, so nothing goes.
        assertEquals(value("", "01", 1), in.callFn("rest", List.of(value("", "01", 1))));
        // { #"": { #"": 10, #"01": 1 } }: only (empty, empty) goes.
        assertEquals(value("", "01", 1), in.callFn("rest", List.of(value("", "", 10, "", "01", 1))));
        // Lovelace only: the empty value (no empty token map left behind).
        assertEquals(Interpreter.ValueV.NONE, in.callFn("rest", List.of(value("", "", 10))));
        assertTrue(((Interpreter.ValueV) in.callFn("rest", List.of(value("", "", 10)))).entries().isEmpty());
        // Lovelace and another policy's asset.
        assertEquals(value(P, "01", 3), in.callFn("rest", List.of(value("", "", 2, P, "01", 3))));
        assertEquals(Interpreter.ValueV.NONE, in.callFn("rest", List.of(Interpreter.ValueV.NONE)));
    }
}
