package org.julclang.state.dsl.v2;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #237: {@code withoutLovelace(v)} (semantics §3.12) drops only the entry (empty, empty), as on-chain's
 * {@code insertCoin("", "", 0, v)} does. Another token under the empty policy stays; the policy goes only when nothing is
 * left under it. Review r1 (W2, C1): a withdraw handler's sends hold only that entry, so a token (empty, t) refuses the
 * withdrawal, as the validator's value equality does.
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

    /**
     * Review r1 (W2, C1): StakedVault's {@code collect} sending {@code Value.lovelace(amount) + Value.asset(#"", #01, 1)}
     * (a shared mutant: hand-built IR, since the checker allows only {@code Value.lovelace(n)} there). The lovelace totals
     * the amount, but the (empty, #01) entry is not lovelace: purpose:withdraw. The unmutated program allocates it.
     */
    @Test
    void aWithdrawSendHoldingAnEmptyPolicyToken_isRefused() throws Exception {
        byte[] gov = new byte[28];
        gov[0] = 7;
        var params = new Interpreter.Rec("Config", List.of(List.of(Interpreter.Bytes.of(gov)), BigInteger.ONE,
                Interpreter.Bytes.of(new byte[28]), Interpreter.Bytes.of(gov), BigInteger.TEN));
        var tx = new Interpreter.Tx(Interpreter.Bytes.of(gov), BigInteger.ZERO, BigInteger.ZERO, BigInteger.valueOf(1500), BigInteger.valueOf(2000));
        Path js = Path.of("../js/jsc-interpreter/test");
        var control = new Interpreter(IrJson.read(Files.readString(js.resolve("fixtures/StakedVault.ir.json"))), Interpreter.JDK_HASHES)
                .withParams(params);
        var sends = control.call("collect", null, List.of(BigInteger.TEN), tx).sends();
        assertEquals(1, sends.size());
        assertEquals(value("", "", 10), sends.get(0).value());

        var mutant = new Interpreter(IrJson.read(Files.readString(js.resolve("mutants/withdraw-send-empty-policy-token.json"))),
                Interpreter.JDK_HASHES).withParams(params);
        assertEquals(value("", "", 10, "", "01", 1), mutant.transition("collect", null, List.of(BigInteger.TEN), tx).sends().get(0).value(),
                "the transition sends the token");
        var e = assertThrows(Interpreter.Refused.class, () -> mutant.call("collect", null, List.of(BigInteger.TEN), tx));
        assertEquals("purpose:withdraw", e.refusal());
    }
}
