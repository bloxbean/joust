package org.julclang.state.toolchain;

import org.julclang.core.PlutusData;
import org.julclang.state.testkit.StateHarness;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 C130: the native pass's pairing ({@link AikenLegM3NativeTest#pair}) catches a record dropped, duplicated or moved
 * even when every outcome is the same (Codex r2's case: StakedVault's certificates of tags 11, 12 and 255, each CERTIFY,
 * refused, untraced).
 */
class AikenLegNativePairingTest {

    static final String TEST = "[engine:junit-jupiter]/[class:JscV2M3cAttackTest]/[method:aCertificatePastConway_isRefused_notTakenByTheLastArm()]";

    static Map<String, Object> rec(int index, String vector) {
        var m = new LinkedHashMap<String, Object>();
        m.put("test", TEST);
        m.put("index", index);
        m.put("contract", "StakedVault");
        m.put("key", "CERTIFY 0");
        m.put("vector", vector);
        m.put("untranslated", false);
        m.put("accepted", false);
        m.put("traces", List.of());
        m.put("refuseMore", null);
        m.put("untraced", null);
        m.put("untracedJulc", null);
        return m;
    }

    /** The three certificate vectors, each refused untraced: identical outcomes, three vector ids. */
    static List<Map<String, Object>> honest() {
        return new ArrayList<>(List.of(rec(0, "tag11"), rec(1, "tag12"), rec(2, "tag255")));
    }

    static List<String> pair(List<Map<String, Object>> julc, List<Map<String, Object>> aiken) {
        return AikenLegM3NativeTest.pair(Map.of(TEST, julc), Map.of(TEST, aiken), new TreeMap<>());
    }

    @Test
    void theSameVectors_pair() {
        assertEquals(List.of(), pair(honest(), honest()));
        var shuffled = honest();
        java.util.Collections.reverse(shuffled);   // the order of the lines is not the order of the indices
        assertEquals(List.of(), pair(honest(), shuffled));
    }

    @Test
    void aDroppedRecord_isADisagreement() {
        var dropped = honest();
        dropped.remove(1);
        assertFalse(pair(honest(), dropped).isEmpty(), "a gap in the indices");
        var droppedLast = honest();
        droppedLast.remove(2);
        assertFalse(pair(honest(), droppedLast).isEmpty(), "one evaluation fewer");
    }

    @Test
    void aDuplicatedRecord_isADisagreement() {
        var twice = honest();
        twice.set(2, rec(2, "tag12"));   // tag 12 twice, tag 255 never: the same outcome at each position
        assertFalse(pair(honest(), twice).isEmpty(), "a duplicated vector");
        var sameIndex = honest();
        sameIndex.add(rec(1, "tag12"));
        assertFalse(pair(honest(), sameIndex).isEmpty(), "an index recorded twice");
        assertFalse(pair(sameIndex, honest()).isEmpty(), "on the JuLC side too");
    }

    @Test
    void aReorderedRecord_isADisagreement() {
        var swapped = new ArrayList<>(List.of(rec(0, "tag12"), rec(1, "tag11"), rec(2, "tag255")));
        assertFalse(pair(honest(), swapped).isEmpty(), "two vectors swapped");
    }

    /** #253 C180: one context skipped beyond the pinned list fails the gate, whatever the coverage; so does a pinned one not skipped. */
    @Test
    void anUnexpectedSkip_orAMissingOne_failsTheUntranslatedGate() {
        var pinned = List.of("StakedVault t #1 CERTIFY (certifying): reason", "Steward t #6 CERTIFY (certifying): reason");
        var skipped = new java.util.HashMap<String, List<String>>();
        skipped.put("StakedVault", new ArrayList<>(List.of("t #1 CERTIFY (certifying): reason")));
        skipped.put("Steward", new ArrayList<>(List.of("t #6 CERTIFY (certifying): reason")));
        assertEquals(List.of(), AikenLeg.untranslatedProblems(skipped, pinned));
        skipped.get("Steward").add("t #9 MINT (minting): not retargeted: malformed: a value that is no map");
        assertEquals(1, AikenLeg.untranslatedProblems(skipped, pinned).size(), "one more skip");
        skipped.get("Steward").remove(1);
        skipped.get("StakedVault").clear();
        assertEquals(1, AikenLeg.untranslatedProblems(skipped, pinned).size(), "a pinned skip that did not happen");
        skipped.get("StakedVault").add("t #1 CERTIFY (certifying): reason");
        skipped.get("StakedVault").add("t #1 CERTIFY (certifying): reason");
        assertEquals(1, AikenLeg.untranslatedProblems(skipped, pinned).size(), "the same skip twice");
    }

    /**
     * #253 C187 (m1d C187): no M3 observer reorders or repairs an observed context; the harness builds it in ledger order
     * ({@code StateHarness.buildInLedgerOrder}, set when the leg attaches).
     */
    @Test
    void theM3Observers_neverReorderAnObservedContext() throws Exception {
        String src = java.nio.file.Files.readString(java.nio.file.Path.of("src/test/java/org/julclang/state/toolchain/AikenLeg.java"));
        for (String fn : List.of("private static void observeM3(", "private static void observeNative(")) {
            int at = src.indexOf(fn);
            assertTrue(at >= 0, fn);
            int open = src.indexOf('{', at), depth = 0, end = open;
            for (; end < src.length(); end++) {
                if (src.charAt(end) == '{') depth++;
                else if (src.charAt(end) == '}' && --depth == 0) break;
            }
            String body = src.substring(open, end);
            for (String repair : List.of("ledgerOrdered(", "orderedValue(", "normalized(")) assertFalse(body.contains(repair), fn + " calls " + repair);
            assertTrue(body.contains("harness.buildInLedgerOrder()"), fn + " orders where contexts are built");
        }
    }

    /** #253 C180: a skip's reason names no build's hash (a 28- or 32-byte hex run is masked; a longer one is not a hash). */
    @Test
    void aSkipsReason_masksScriptHashes() {
        String h28 = "0a".repeat(28), h32 = "0b".repeat(32), h33 = "0c".repeat(33);
        assertEquals("x BytesData[<hash>] <hash> " + h33, AikenLeg.hashesMasked("x BytesData[" + h28 + "] " + h32 + " " + h33));
    }

    // ------------------------------------------------------------------ #253 r3

    static final byte[] OWN = StateHarness.fill(28, 0xA0);

    /** A minting context of {@code OWN} paying {@code pool} in an output (a test's constant) with redeemer {@code r}. */
    static PlutusData mintingContext(byte[] pool, PlutusData redeemer) {
        return org.julclang.testkit.ScriptContextTestBuilder.minting(new org.julclang.ledger.PolicyId(OWN)).redeemer(redeemer)
                .signer(pool).buildPlutusData();
    }

    /**
     * #253 C138: the vector id keeps what separates two evaluations that are not build-dependent: the applied params (Vouch's
     * thresholds), an independent test constant (a configured pool against a wrong one), and the scenario; the own hash
     * still masks (another build of the same evaluation has the same id).
     */
    @Test
    void theVectorId_keepsParamsConstantsAndScenario_andMasksTheOwnHash() throws Exception {
        PlutusData ctx = mintingContext(StateHarness.fill(28, 0x90), PlutusData.integer(0));
        var ids = new java.util.HashSet<String>();
        for (int threshold : new int[]{1, 0, 2}) ids.add(AikenLeg.vectorId(ctx, OWN, PlutusData.constr(0, PlutusData.integer(threshold))));
        assertEquals(3, ids.size(), "thresholds 1, 0, 2");
        assertNotEquals(AikenLeg.vectorId(ctx, OWN, null), AikenLeg.vectorId(mintingContext(StateHarness.fill(28, 0x91), PlutusData.integer(0)), OWN, null),
                "the configured pool against a wrong one");
        String plain = AikenLeg.vectorId(ctx, OWN, null);
        assertNotEquals(plain, AikenLeg.scenario("attack: one lovelace added", () -> AikenLeg.vectorId(ctx, OWN, null)), "the scenario");
        byte[] other = StateHarness.fill(28, 0xB0);
        PlutusData moved = org.julclang.state.testkit.ScriptContexts.retarget(ctx, OWN, other);
        assertEquals(plain, AikenLeg.vectorId(moved, other, null), "the same evaluation for another build");
    }

    /** #253 C143: a constructor tag past an int (opaque data: a redeemer tagged 2^40) is masked and named, never narrowed. */
    @Test
    void aWideOpaqueTag_isMaskedAndNamed_neverNarrowed() {
        var wide = java.math.BigInteger.TWO.pow(40);
        PlutusData ctx = mintingContext(StateHarness.fill(28, 0x90), new PlutusData.ConstrData(wide, List.of(PlutusData.bytes(OWN))));
        String id = AikenLeg.vectorId(ctx, OWN, new PlutusData.ConstrData(wide.negate(), List.of()));
        assertEquals(24, id.length());
        assertNotEquals(id, AikenLeg.vectorId(mintingContext(StateHarness.fill(28, 0x90), new PlutusData.ConstrData(wide.add(java.math.BigInteger.ONE),
                List.of(PlutusData.bytes(OWN)))), OWN, null), "the full tag is part of the identity");
        assertTrue(AikenLeg.arm("C", "MINT", ctx).endsWith("#" + wide), AikenLeg.arm("C", "MINT", ctx));
        var sc = (PlutusData.ConstrData) ctx;
        PlutusData wideInfo = new PlutusData.ConstrData(0, List.of(sc.fields().get(0), sc.fields().get(1), new PlutusData.ConstrData(wide, List.of())));
        assertEquals("purpose " + wide, AikenLeg.purposeName(wideInfo));
    }

    /**
     * #253 (m1d 21f90e7d, #234 r15 C196-C198): any Throwable from an observer's processing (an exception, an AssertionError,
     * a StackOverflowError on deep data), nothing exempt, leaves the observation uncompleted, is recorded and fails the test
     * with an ObserverFailure (never taken for a refusal: the run is unsound whatever the test does with it); a VM error
     * other than a stack overflow is rethrown, the original. A disagreement is thrown outside the boundary, after the
     * observation completed.
     */
    @Test
    void anObserverFailure_leavesTheObservationUncompleted_errorsIncluded() {
        int before = AikenLeg.BROKEN.size();
        var ledger = new AikenLeg.Ledger();
        var arithmetic = new ArithmeticException("BigInteger out of int range");
        assertSame(arithmetic, assertThrows(AikenLeg.ObserverFailure.class, () -> AikenLeg.broken(ledger, "C", "MINT", () -> { throw arithmetic; })).getCause());
        assertThrows(AikenLeg.ObserverFailure.class, () -> AikenLeg.broken(ledger, "C", "MINT", () -> { throw new AikenLeg.VerdictFailure("inside"); }));
        assertThrows(AikenLeg.ObserverFailure.class, () -> AikenLeg.broken(ledger, "C", "MINT", () -> { throw new StackOverflowError(); }));
        var oom = new OutOfMemoryError("test");
        assertSame(oom, assertThrows(OutOfMemoryError.class, () -> AikenLeg.broken(ledger, "C", "MINT", () -> { throw oom; })));
        assertEquals(new AikenLeg.Observations(4, 0, 4), ledger.snapshot());
        AikenLeg.broken(ledger, "C", "MINT", () -> null);
        var verdict = assertThrows(AikenLeg.VerdictFailure.class, () -> AikenLeg.broken(ledger, "C", "MINT", () -> "C MINT: the Aiken validator accepts"));
        assertTrue(verdict.getMessage().endsWith("C MINT: the Aiken validator accepts"));
        assertEquals(new AikenLeg.Observations(6, 2, 4), ledger.snapshot(), "a disagreement is a completed observation");
        assertFalse(ledger.snapshot().sound());
        var added = new ArrayList<>(AikenLeg.BROKEN.subList(before, AikenLeg.BROKEN.size()));
        assertEquals(4, added.size(), added.toString());
        assertTrue(added.get(0).contains("ArithmeticException: BigInteger out of int range") && added.get(1).contains("VerdictFailure")
                && added.get(2).contains("StackOverflowError") && added.get(3).contains("OutOfMemoryError"), added.toString());
        AikenLeg.BROKEN.subList(before, AikenLeg.BROKEN.size()).clear();
    }

    /** A throwable whose toString() throws, as #234's Codex r14 built it. */
    static final class Unprintable extends RuntimeException {
        @Override
        public String toString() {
            throw new IllegalStateException("toString");
        }

        @Override
        public String getMessage() {
            throw new IllegalStateException("getMessage");
        }
    }

    /**
     * #253 (the coordinator's fail-closed note, #234 Codex r14/r15): a failure that cannot be described still counts: the
     * ledger is unsound and the record is UNDESCRIBED; the same for a replay, which then yields no kill.
     */
    @Test
    void aThrowableWhoseToStringThrows_leavesTheRunUnsound_neverAKill() {
        int before = AikenLeg.BROKEN.size();
        var ledger = new AikenLeg.Ledger();
        var unprintable0 = new Unprintable();
        assertSame(unprintable0, assertThrows(AikenLeg.ObserverFailure.class, () -> AikenLeg.broken(ledger, "C", "MINT", () -> { throw unprintable0; })).getCause());
        assertEquals(new AikenLeg.Observations(1, 0, 1), ledger.snapshot());
        assertFalse(ledger.snapshot().sound());
        assertEquals(AikenLeg.UNDESCRIBED, AikenLeg.BROKEN.get(before));
        // A description that overflows the stack (a where that recurses) leaves UNDESCRIBED too, and nothing escapes.
        var list = new ArrayList<String>();
        AikenLeg.failed(list, new IllegalStateException("x"), () -> { throw new StackOverflowError(); });
        assertEquals(List.of(AikenLeg.UNDESCRIBED), list);
        var replay = new AikenLeg.Ledger();
        var evals = List.of(staked(0, false, List.of("a")), staked(1, false, List.of("b")));
        java.util.function.Function<AikenLeg.StakedEvaluation, AikenLeg.Outcome> unprintable = e -> {
            if (e.index() == 0) throw new Unprintable();
            return new AikenLeg.Outcome(true, List.of());   // a kill on #1 is found, but the ledger makes the replay unsound
        };
        assertEquals(1, AikenLeg.killsOf(evals, unprintable, java.util.Set.of(), replay).size());
        assertEquals(new AikenLeg.Observations(2, 1, 1), replay.snapshot());
        assertFalse(replay.snapshot().sound(), "pinnedMutantKills exports no kill from this replay");
        AikenLeg.BROKEN.subList(before, AikenLeg.BROKEN.size()).clear();
    }

    /** #253 (#234's Codex on Errors): a replayed evaluation that throws, an Error included, is a broken run, never a kill. */
    @Test
    void aThrowingReplay_isABrokenRun_neverAKill() {
        int before = AikenLeg.BROKEN.size();
        var evals = List.of(staked(0, false, List.of("a")), staked(1, false, List.of("b")), staked(2, true, List.of()));
        java.util.function.Function<AikenLeg.StakedEvaluation, AikenLeg.Outcome> throwing = e -> {
            if (e.index() == 0) throw new StackOverflowError();
            if (e.index() == 1) throw new AssertionError("in processing");
            throw new IllegalStateException("decode");
        };
        var ledger = new AikenLeg.Ledger();
        assertEquals(List.of(), AikenLeg.killsOf(evals, throwing, java.util.Set.of(), ledger));
        assertEquals(new AikenLeg.Observations(3, 0, 3), ledger.snapshot());
        assertFalse(ledger.snapshot().sound());
        assertEquals(3, AikenLeg.BROKEN.size() - before, AikenLeg.BROKEN.toString());
        AikenLeg.BROKEN.subList(before, AikenLeg.BROKEN.size()).clear();
    }

    static AikenLeg.StakedEvaluation staked(int index, boolean accepted, List<String> traces) {
        return new AikenLeg.StakedEvaluation(TEST, index, "StakedVault", "CERTIFY 0", null, PlutusData.integer(index), accepted, traces);
    }

    /**
     * #253 C141: a mutant whose only difference is on a pinned skip (an evaluation the JuLC run's leg did not translate) is
     * not killed; the same difference on a translated evaluation is a kill. #253 C142: an accepted evaluation's trace list
     * counts too.
     */
    @Test
    void aDifferenceOnlyOnAPinnedSkip_isNoKill_andAcceptedTracesCount() {
        var evals = List.of(staked(0, false, List.of("a")), staked(1, false, List.of("b")), staked(2, true, List.of()));
        java.util.function.Function<AikenLeg.StakedEvaluation, AikenLeg.Outcome> onlyOne = e -> e.index() == 1
                ? new AikenLeg.Outcome(true, List.of()) : new AikenLeg.Outcome(e.accepted(), e.traces());
        assertEquals(List.of(), AikenLeg.killsOf(evals, onlyOne, java.util.Set.of(TEST + " #1"), new AikenLeg.Ledger()), "the difference only on the pinned skip");
        assertEquals(1, AikenLeg.killsOf(evals, onlyOne, java.util.Set.of(), new AikenLeg.Ledger()).size(), "the same difference, translated");
        java.util.function.Function<AikenLeg.StakedEvaluation, AikenLeg.Outcome> tracedSuccess = e -> e.index() == 2
                ? new AikenLeg.Outcome(true, List.of("extra")) : new AikenLeg.Outcome(e.accepted(), e.traces());
        assertEquals(1, AikenLeg.killsOf(evals, tracedSuccess, java.util.Set.of(), new AikenLeg.Ledger()).size(), "an accepted evaluation's extra trace");
        assertEquals(List.of(), AikenLeg.killsOf(evals, e -> null, java.util.Set.of(), new AikenLeg.Ledger()), "the mutant leaves the script unchanged");
    }

    /** #253 C142: the replay must cover every record of the stakeSelf contracts, each once, value edits included. */
    @Test
    void theReplayCoverage_isEveryStakeSelfRecord_once() {
        var recorded = new ArrayList<Map<String, Object>>(List.of(rec(0, "x"), rec(1, "y"), rec(2, "z")));
        var other = rec(3, "w");
        other.put("contract", "Steward");
        recorded.add(other);
        var all = List.of(staked(0, false, List.of()), staked(1, false, List.of()), staked(2, false, List.of()));
        assertEquals(List.of(), AikenLeg.replayCoverage(all, recorded, java.util.Set.of("StakedVault")));
        assertEquals(1, AikenLeg.replayCoverage(all.subList(0, 2), recorded, java.util.Set.of("StakedVault")).size(), "a value edit not replayed");
        var twice = new ArrayList<>(all);
        twice.add(staked(1, false, List.of()));
        assertEquals(1, AikenLeg.replayCoverage(twice, recorded, java.util.Set.of("StakedVault")).size(), "one replayed twice");
    }

    @Test
    void aRecordWithoutAVectorId_isADisagreement() {
        var none = honest();
        none.set(0, rec(0, null));
        assertFalse(pair(none, none).isEmpty());
    }
}
