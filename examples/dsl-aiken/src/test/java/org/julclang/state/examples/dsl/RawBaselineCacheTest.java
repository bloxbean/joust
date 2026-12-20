package org.julclang.state.examples.dsl;

import org.julclang.core.PlutusData;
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
                new PlutusData.ConstrData(0, List.of(new PlutusData.IntData(BigInteger.valueOf(arm.hashCode())))));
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
        assertNotEquals(new AikenLegs.RawKey("A", 0, "e", c1), new AikenLegs.RawKey("A", 0, "e", c2));
        assertEquals(new AikenLegs.RawKey("A", 0, "e", c1), new AikenLegs.RawKey("A", 0, "e",
                new PlutusData.ConstrData(0, List.of(new PlutusData.IntData(BigInteger.ONE)))));
    }
}
