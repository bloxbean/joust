package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.testkit.StateHarness;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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

    /**
     * #245 r3 C113 (Codex): the cache itself, through {@link AikenLeg#confirm}. Treasury deployed twice with params that
     * differ only in maxPayout, 31 and 2^32 (generated Config records with equal hashes), the "all but" script being the
     * contract's own build: a pay of 10 ADA is refused under 31 and accepted under 2^32. Confirming one configuration and
     * then the other on one shared cache, in both orders, gives each the result of a cold application and confirmation (a
     * cache keyed by the params' hash would hand the second the first's script: the opposite verdict).
     */
    @Test
    void cachedConfirmations_ofParamsThatHashAlike_matchColdOnes() throws Exception {
        JscV2M2bFourWayTest.build();
        var base = JscV2M2bFourWayTest.LEGS.get("Treasury");
        String src = java.nio.file.Files.readString(JscV2M1aFourWayTest.DSL.resolve("Treasury.jsc"));
        var small = new FourWay("Treasury", src, base.transitions, FourWay.rec("Config", JscV2M2bFourWayTest.scriptCred(JscV2M2bFourWayTest.GUARDIAN),
                BigInteger.valueOf(31)));
        var big = new FourWay("Treasury", src, base.transitions, FourWay.rec("Config", JscV2M2bFourWayTest.scriptCred(JscV2M2bFourWayTest.GUARDIAN),
                BigInteger.TWO.pow(32)));
        Object ps = small.java(small.params), pb = big.java(big.params);
        assertEquals(ps.hashCode(), pb.hashCode(), "the collision: generated Config records differing only in 31 and 2^32");
        assertNotEquals(ps, pb);

        // A pay of 10 ADA that the big deployment accepts: its first accepted spend context, the one every confirmation reads.
        var seen = new java.util.concurrent.atomic.AtomicReference<PlutusData>();
        big.harness.observer((key, ctx, result) -> {
            if (key.startsWith("SPEND") && result.isSuccess()) seen.compareAndSet(null, ctx);
        });
        var council = JscV2M2bFourWayTest.treasury(JscV2M2bFourWayTest.keys(JscV2M2bFourWayTest.A, JscV2M2bFourWayTest.B, JscV2M2bFourWayTest.C), 2, false);
        JscV2M2bFourWayTest.ok(big.as(List.of(JscV2M2bFourWayTest.A, JscV2M2bFourWayTest.C), null).check("pay", council,
                List.of(Bytes.of(JscV2M2bFourWayTest.BOB), JscV2M2bFourWayTest.ada(10)), JscV2M1aFourWayTest.at(JscV2M2bFourWayTest.A, 0, 500_000_000), JscV2M2bFourWayTest.A));
        big.harness.observer(null);
        PlutusData ctx = seen.get();
        assertNotNull(ctx, "an accepted pay");
        byte[] from = big.harness.policy();
        java.util.function.Function<byte[], PlutusData> context = p -> AikenLeg.forBuild(ctx, from, p, AikenLeg.OwnRefs.NONE);
        String cbor = org.julclang.state.runtime.StateContractHandle.unappliedScript(base.spec).getCborHex();

        boolean coldSmall = confirmed(fresh(cbor), base, ps, context), coldBig = confirmed(fresh(cbor), base, pb, context);
        assertTrue(coldSmall, "cold: 10 ADA over a cap of 31 lovelace is refused (the member confirmed)");
        assertFalse(coldBig, "cold: 10 ADA under a cap of 2^32 lovelace is accepted (not confirmed)");
        for (boolean smallFirst : new boolean[]{true, false}) {
            var shared = fresh(cbor);
            Object first = smallFirst ? ps : pb, second = smallFirst ? pb : ps;
            boolean r1 = confirmed(shared, base, first, context);
            shared.confirmed().clear();   // the same cache, the member unconfirmed again
            boolean r2 = confirmed(shared, base, second, context);
            assertEquals(smallFirst ? coldSmall : coldBig, r1, "first, cached = cold (small first: " + smallFirst + ")");
            assertEquals(smallFirst ? coldBig : coldSmall, r2, "second, cached = cold (small first: " + smallFirst + ")");
            assertEquals(2, shared.built().size(), "one cache entry per configuration: " + shared.built().keySet());
        }
    }

    /** A group mutant whose one member's "all but" script is {@code cbor}, with an empty cache. */
    static AikenLeg.Mutant fresh(String cbor) {
        return new AikenLeg.Mutant(Map.of(), null, Map.of("m", cbor));
    }

    static boolean confirmed(AikenLeg.Mutant m, FourWay f, Object params, java.util.function.Function<byte[], PlutusData> context) {
        AikenLeg.confirm(m, f.spec, params, context, "vector");
        assertEquals(List.of(), m.translationErrors());
        return m.confirmed().containsKey("m");
    }
}
