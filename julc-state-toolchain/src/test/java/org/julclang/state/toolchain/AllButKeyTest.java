package org.julclang.state.toolchain;

import org.julclang.state.testkit.StateHarness;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #245 r2 C102: a group member's "all but" script is cached by the exact params applied to it, never by their Java hash.
 * BigInteger 31 and 2^32 hash alike, so two params records differing only there hash alike too.
 */
public class AllButKeyTest {
    public record P(BigInteger cap, BigInteger floor) {}

    @Test
    void paramsThatHashAlike_neverShareAnAllButScript() {
        var a = new P(BigInteger.valueOf(31), BigInteger.ONE);
        var b = new P(BigInteger.TWO.pow(32), BigInteger.ONE);
        assertEquals(a.hashCode(), b.hashCode(), "the collision the old key relied on");
        assertNotEquals(StateHarness.data(a), StateHarness.data(b));
        assertNotEquals(AikenLeg.allButKey("m", a), AikenLeg.allButKey("m", b), "distinct params, distinct cache entries");
        assertEquals(AikenLeg.allButKey("m", a), AikenLeg.allButKey("m", new P(BigInteger.valueOf(31), BigInteger.ONE)), "equal params share one");
        assertNotEquals(AikenLeg.allButKey("m", a), AikenLeg.allButKey("n", a), "per member");
        assertEquals("allBut m@", AikenLeg.allButKey("m", null));
    }
}
