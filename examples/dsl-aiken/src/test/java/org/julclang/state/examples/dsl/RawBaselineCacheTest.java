package org.julclang.state.examples.dsl;

import org.julclang.core.PlutusData;
import org.julclang.state.testkit.DataKey;
import org.julclang.vm.EvalResult;
import org.julclang.vm.ExBudget;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The raw baseline cache (#234 final pass D43): one complete outcome per edit, keyed by the edit's full identity, filled
 * by the same operation on the baseline and the mutation path, so a cache hit keeps the trace evidence; a warm cache
 * gives what a cold one gives.
 */
class RawBaselineCacheTest {

    static final ExBudget B = new ExBudget(0, 0);

    static EvalResult refused(String... traces) {
        return new EvalResult.Failure("error", B, List.of(traces));
    }

    static Supplier<EvalResult> counting(AtomicInteger n, EvalResult r) {
        return () -> {
            n.incrementAndGet();
            return r;
        };
    }

    static AikenLegs.RawKey key(String arm) {
        return new AikenLegs.RawKey(arm, 0, "outputs: an empty outputs list",
                DataKey.of(new PlutusData.ConstrData(0, List.of(new PlutusData.IntData(BigInteger.valueOf(arm.hashCode()))))));
    }

    @Test
    void aBaselineHit_keepsTheTraceEvidence_andWarmEqualsCold() {
        var k = key("Test SPEND #0 (warm)");
        var j = new AtomicInteger();
        var a = new AtomicInteger();
        // The baseline path fills the entry: both refuse with the same traces.
        AikenLegs.RawBase base = AikenLegs.rawBase(k, counting(j, refused("#pay:spend0.1")), counting(a, refused("#pay:spend0.1")), false);
        assertEquals(List.of("#pay:spend0.1"), base.sameTraces());
        assertEquals("#pay:spend0.1", base.julcKey());
        // The mutation path hits it: the same complete outcome, and one cold evaluation that agrees.
        int before = AikenLegs.RAW_CACHE_MISMATCHES.size();
        AikenLegs.RawBase hit = AikenLegs.rawBase(k, counting(j, refused("#pay:spend0.1")), counting(a, refused("#pay:spend0.1")), true);
        assertEquals(base, hit);
        assertEquals(List.of("#pay:spend0.1"), hit.sameTraces(), "a cache hit keeps the traces both refusals share");
        assertEquals(2, j.get());
        assertEquals(before, AikenLegs.RAW_CACHE_MISMATCHES.size());
        // A later hit is not evaluated again.
        AikenLegs.rawBase(k, counting(j, refused("#pay:spend0.1")), counting(a, refused("#pay:spend0.1")), true);
        assertEquals(2, j.get());
    }

    @Test
    void aColdOutcomeThatDiffers_isRecorded() {
        var k = key("Test SPEND #1 (differs)");
        AikenLegs.rawBase(k, () -> refused("x"), () -> refused("x"), false);
        int before = AikenLegs.RAW_CACHE_MISMATCHES.size();
        AikenLegs.rawBase(k, () -> refused("x"), () -> refused("y"), true);
        assertEquals(before + 1, AikenLegs.RAW_CACHE_MISMATCHES.size());
        AikenLegs.RAW_CACHE_MISMATCHES.removeIf(m -> m.startsWith("Test SPEND #1 (differs)"));
    }

    @Test
    void keysAreTheWholeContext_notItsHash() {
        var c1 = new PlutusData.ConstrData(0, List.of(new PlutusData.IntData(BigInteger.ONE)));
        var c2 = new PlutusData.ConstrData(0, List.of(new PlutusData.IntData(BigInteger.TWO)));
        assertNotEquals(new AikenLegs.RawKey("A", 0, "e", DataKey.of(c1)), new AikenLegs.RawKey("A", 0, "e", DataKey.of(c2)));
        assertEquals(new AikenLegs.RawKey("A", 0, "e", DataKey.of(c1)), new AikenLegs.RawKey("A", 0, "e",
                DataKey.of(new PlutusData.ConstrData(0, List.of(new PlutusData.IntData(BigInteger.ONE))))));
    }

    /** {@code n} single-entry maps nested in one another (each a value), around {@code leaf}, built without recursion. */
    static PlutusData nestedMaps(int n, PlutusData leaf) {
        PlutusData d = leaf;
        for (int i = 0; i < n; i++) d = new PlutusData.MapData(List.of(new PlutusData.Pair(new PlutusData.IntData(BigInteger.valueOf(i)), d)));
        return d;
    }

    /**
     * #234 r16 C204: keys are stack-safe by construction. Nested maps at 1,000 and 100,000 levels (Codex r15: 1,000 nested
     * maps overflowed PlutusData's recursive equals): equal contexts built independently give equal keys and one cache
     * entry; distinct contexts whose keys hash alike (bytes {0, 31} and {1, 0} at the same position) stay distinct, each
     * with its own cached outcome.
     */
    @Test
    void keys_areStackSafe_equalExactly_andCollisionsStayDistinct() {
        for (int depth : new int[]{1_000, 100_000}) {
            PlutusData x = nestedMaps(depth, new PlutusData.BytesData(new byte[]{0, 31}));
            PlutusData same = nestedMaps(depth, new PlutusData.BytesData(new byte[]{0, 31}));
            PlutusData collide = nestedMaps(depth, new PlutusData.BytesData(new byte[]{1, 0}));
            assertNotSame(x, same);
            assertEquals(DataKey.of(x), DataKey.of(same), depth + ": built independently, equal");
            assertEquals(DataKey.of(x).hashCode(), DataKey.of(collide).hashCode(), depth + ": the two hash alike");
            assertNotEquals(DataKey.of(x), DataKey.of(collide), depth + ": yet are distinct");
            String arm = "Test SPEND #" + depth + " (deep)";
            var kx = new AikenLegs.RawKey(arm, 0, "e", DataKey.of(x));
            var ks = new AikenLegs.RawKey(arm, 0, "e", DataKey.of(same));
            var kc = new AikenLegs.RawKey(arm, 0, "e", DataKey.of(collide));
            var evaluated = new AtomicInteger();
            AikenLegs.RawBase bx = AikenLegs.rawBase(kx, counting(evaluated, refused("x")), counting(evaluated, refused("x")), false);
            AikenLegs.RawBase bs = AikenLegs.rawBase(ks, counting(evaluated, refused("y")), counting(evaluated, refused("y")), false);
            assertEquals(bx, bs, "the equal context hits the cache");
            assertEquals(2, evaluated.get());
            AikenLegs.RawBase bc = AikenLegs.rawBase(kc, counting(evaluated, refused("z")), counting(evaluated, refused("z")), false);
            assertEquals(List.of("z"), bc.sameTraces(), "the colliding context has its own outcome");
            assertEquals(4, evaluated.get());
        }
    }
}
