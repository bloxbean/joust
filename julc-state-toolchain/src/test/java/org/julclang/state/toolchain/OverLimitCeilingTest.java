package org.julclang.state.toolchain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The five-way target's over-limit ceiling (#123, review r4 Codex C15): one population, the distinct programs seen,
 * oversized ones included, for both the share and the 100-program threshold.
 */
class OverLimitCeilingTest {

    /** Codex's table: deployable, oversized, and whether the run must fail. */
    @Test
    void theCeilingCountsOneDistinctPopulation() {
        long[][] rows = {
                {0, 100, 1},    // all oversized: fails (it passed before, with 0 "built")
                {97, 3, 1},     // 3 of 100: fails (passed before: 97 built, under the threshold)
                {99, 100, 1},   // 100 of 199: fails
                {100, 2, 0},    // 2 of 102: passes
                {100, 3, 1},    // 3 of 103: fails
                {148, 3, 0},    // 3 of 151, 1.99%: passes (failed before, against 148 built)
                {98, 1, 0},     // 99 programs: under the threshold
                {98, 2, 0},     // 2 of 100, exactly 2%: passes
                {97, 3, 1},     // 3 of 100: fails
        };
        for (long[] r : rows) {
            long total = r[0] + r[1];
            String v = GeneratedContracts.Population.verdict(total, r[1]);
            assertEquals(r[2] == 1, v != null, r[0] + " deployable, " + r[1] + " oversized: " + v);
        }
    }

    /**
     * #279 review (Codex F8): the Aiken over-limit share is counted in the same population, by the same keys: revisits,
     * rebuilds after an eviction and repeats count once, and a program outside the population (a direct build) does not
     * count at all.
     */
    @Test
    void theAikenCeilingCountsTheSamePopulation() {
        var p = new GeneratedContracts.Population();
        for (int i = 0; i < 98; i++) p.seen("k" + i);
        p.aikenOver("a0");
        p.aikenOver("a1");
        p.aikenOver("a1");                                // rebuilt after the cache evicted it
        p.seen("a0");                                     // a cache hit
        assertEquals(100, p.total());
        assertEquals(2, p.aikenOver());
        assertEquals(0, p.over(), "an Aiken-alone outcome is not the JuLC one");
        assertNull(GeneratedContracts.Population.aikenVerdict(p.total(), p.aikenOver()), "2 of 100, exactly 2%");
        p.aikenOver("a2");
        assertNotNull(GeneratedContracts.Population.aikenVerdict(p.total(), p.aikenOver()), "3 of 101");
        for (int i = 98; i < 150; i++) p.seen("k" + i);
        assertNull(GeneratedContracts.Population.aikenVerdict(p.total(), p.aikenOver()), "3 of 153");
        assertEquals(0, new GeneratedContracts.Population().aikenOver(), "a direct build enters no population");
    }

    /** The D7 size outcome is matched only in its own words, for its own contract, against the runtime's own limit. */
    @Test
    void theAikenSizeOutcomeIsMatchedExactly() {
        String fqcn = "gen.Big";
        long limit = org.julclang.state.aiken.ScriptHandOff.DEPLOY_LIMIT;
        java.util.function.BiFunction<String, Long, Toolchain.Diagnostic> refusal = (name, bytes) -> refusal(name, bytes, limit);
        assertTrue(GeneratedContracts.aikenOverScriptLimit(fqcn, java.util.List.of(refusal.apply(fqcn, 17_674L))));
        assertFalse(GeneratedContracts.aikenOverScriptLimit(fqcn, java.util.List.of()), "no error");
        assertFalse(GeneratedContracts.aikenOverScriptLimit(fqcn, java.util.List.of(refusal(fqcn, 14_000, 13_000))),
                "a limit other than the runtime's");
        assertFalse(GeneratedContracts.aikenOverScriptLimit(fqcn, java.util.List.of(refusal(fqcn, 16_000, 16_384))),
                "a larger limit than the runtime's");
        assertFalse(GeneratedContracts.aikenOverScriptLimit(fqcn, java.util.List.of(refusal(fqcn, limit, limit))), "at the limit");
        assertFalse(GeneratedContracts.aikenOverScriptLimit(fqcn, java.util.List.of(refusal.apply("gen.Other", 17_674L))),
                "another contract");
        var good = refusal.apply(fqcn, 17_674L);
        assertFalse(GeneratedContracts.aikenOverScriptLimit(fqcn, java.util.List.of(new Toolchain.Diagnostic(good.severity(),
                good.message(), null, 0, 0, "aiken", "JSC1402"))), "another code");
        assertFalse(GeneratedContracts.aikenOverScriptLimit(fqcn, java.util.List.of(new Toolchain.Diagnostic(good.severity(),
                good.message(), null, 0, 0, "jsc", "JSC1400"))), "another source");
        assertFalse(GeneratedContracts.aikenOverScriptLimit(fqcn, java.util.List.of(good, new Toolchain.Diagnostic(
                Toolchain.Severity.ERROR, "aiken check failed", null, 0, 0, "aiken", "JSC1401"))), "with another error");
        assertTrue(GeneratedContracts.aikenOverScriptLimit(fqcn, java.util.List.of(good, new Toolchain.Diagnostic(
                Toolchain.Severity.WARNING, "a warning", null, 0, 0, "aiken", "JSC9015"))), "warnings do not count");
    }

    private static Toolchain.Diagnostic refusal(String fqcn, long bytes, long limit) {
        return new Toolchain.Diagnostic(Toolchain.Severity.ERROR, "the Aiken script of " + fqcn + " is " + bytes
                + " bytes as deployed (before its params are applied), over the runtime's " + limit
                + "-byte reference-script limit (a reference script must fit a 16 KB transaction); split the contract or drop a"
                + " feature, or build with onchain = julc", null, 0, 0, "aiken", "JSC1400");
    }

    /** Revisits, rebuilds after the cache evicts a program, and oversized programs seen again count once. */
    @Test
    void revisitsEvictionsAndRepeatsCountOnce() {
        var p = new GeneratedContracts.Population();
        for (int i = 0; i < 20; i++) p.seen("k" + i);   // more than the cache keeps (16)
        p.seen("k0");                                     // rebuilt after eviction
        p.seen("k19");                                    // a cache hit
        p.over("big");
        p.over("big");                                    // the cached refusal, thrown again
        p.seen("big");
        assertEquals(21, p.total());
        assertEquals(1, p.over());
        for (int i = 0; i < 3; i++) p.over("big" + i);
        // 4 oversized of 24 distinct programs: under the 100 threshold, so no verdict yet.
        assertNull(GeneratedContracts.Population.verdict(p.total(), p.over()));
        for (int i = 20; i < 100; i++) p.seen("k" + i);
        // 4 of 104: more than 2%.
        assertEquals(104, p.total());
        assertNotNull(GeneratedContracts.Population.verdict(p.total(), p.over()));
    }
}
