package org.julclang.state.dsl.v2;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 M2: {@code pay} with a negative amount. A normal run (no {@link Interpreter#SKIP}, which only the toolchain's
 * mutation tests set) refuses it as a domain failure of {@code pay} (C12), before anything is recorded, and skips a zero
 * amount. Only when SKIP passes that refusal (a mutation run computing what the mutant without the check produces) is
 * the negative payout recorded.
 */
class JscV2NegativePayTest {

    static final String SRC = """
            jsc 1
            package t
            contract P {
              state { n: Int }
              init() { return { n: 0 } }
              action give(to: Key, amount: Int) open {
                pay(to, amount)
                return state
              }
            }
            """;

    static final Interpreter.Bytes KEY = new Interpreter.Bytes(new byte[28]);

    static Interpreter.Outcome give(long amount) {
        var in = JscV2.interpreter(SRC, "P.jsc", Interpreter.JDK_HASHES);
        return in.call("give", new Interpreter.Rec("State", List.of(BigInteger.ZERO)), List.of(KEY, BigInteger.valueOf(amount)),
                new Interpreter.Tx(KEY, BigInteger.ZERO, BigInteger.valueOf(2_000_000), BigInteger.ZERO, BigInteger.ONE));
    }

    @Test
    void aNormalRun_refusesANegativePay_andSkipsAZeroOne() {
        assertNull(Interpreter.SKIP.get(), "no SKIP outside the mutation tests");
        var e = assertThrows(Interpreter.Refused.class, () -> give(-1));
        assertEquals("domain:pay", e.refusal());
        assertEquals("a payout cannot be negative", e.getMessage());
        assertEquals(List.of(), give(0).payouts());
        assertEquals(List.of(new Interpreter.Payment(KEY, BigInteger.valueOf(5))), give(5).payouts());
    }

    @Test
    void underSkip_theNegativePayIsRecorded_andANormalRunAfterwardsRefusesAgain() {
        Interpreter.SKIP.set(r -> r.equals("domain:pay"));
        try {
            assertEquals(List.of(new Interpreter.Payment(KEY, BigInteger.valueOf(-1))), give(-1).payouts());
        } finally {
            Interpreter.SKIP.remove();
        }
        assertEquals("domain:pay", assertThrows(Interpreter.Refused.class, () -> give(-1)).refusal());
    }
}
