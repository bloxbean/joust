package org.julclang.state.toolchain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

/**
 * #253 V601: the native pass, ADR-0026 M3c's authoritative verdict and trace comparison. The task
 * {@code aikenLegM3NativeTest} (run after {@code aikenLegM3Test}, in its own JVM) runs {@link AikenLegM3FourWayTest#CLASSES}
 * with {@code joust.aiken.leg.native}: every M3 harness is the Aiken build's ({@link AikenLeg#nativeHarness}), so each test
 * builds its transactions for the Aiken scripts, with nothing renamed, and its own assertions hold the Aiken verdicts to the
 * JVM's and the interpreters'. Each evaluation is recorded ({@link AikenLeg#record}: the context in ledger order, and a
 * spend's three order-relative value malformations), and the records are paired with the JuLC run's
 * ({@code aikenLegM3Test}'s {@code julc.jsonl}) by test and position:
 * <ul>
 *   <li>each test made the same evaluations, of the same purposes, in the same order;</li>
 *   <li>the verdicts are equal, except a refusal by Aiken of what JuLC accepts inside a stated D12 class
 *       ({@link AikenLeg#refuseMore}); an Aiken-only acceptance is never allowed;</li>
 *   <li>on a refusal by both, the whole trace lists are equal, except an untraced Aiken refusal inside a stated I8
 *       exception ({@link AikenLeg#untracedRefusal});</li>
 *   <li>every M3 contract has accepted and refused evaluations, and every refusal is compared.</li>
 * </ul>
 */
class AikenLegM3NativeTest {

    /**
     * In the traced build, the Aiken scripts over the reference-script bound once their params are applied (applied for
     * evaluation only; traced builds are for debugging, never deployed): Mix 15,433 bytes, Mixed 15,397, Registry 15,405.
     * In the default build, none.
     */
    static final Set<String> TRACED_OVER_BOUND = Set.of("Mix", "Mixed", "Registry");

    @Test
    @SuppressWarnings("unchecked")
    void theAikenBuildsOwnTransactions_agreeWithTheJulcRun() throws Exception {
        if (Boolean.getBoolean("joust.aiken.required")) assertTrue(AikenLeg.onM3() && AikenLeg.NATIVE, "-Pjoust.aiken.required: the native pass must run");
        assumeTrue(AikenLeg.onM3() && AikenLeg.NATIVE, "the native pass runs in aikenLegM3NativeTest");
        Path julcFile = Path.of(Objects.requireNonNull(AikenLeg.RECORDS, "joust.aiken.leg.records")).resolve("julc.jsonl");
        var julcLines = AikenLeg.julcRecords(julcFile);   // #253 r7: missing or empty fails (never skips)
        var request = LauncherDiscoveryRequestBuilder.request();
        for (Class<?> c : AikenLegM3FourWayTest.CLASSES) request.selectors(selectClass(c));
        var summary = new SummaryGeneratingListener();
        var perClass = new TreeMap<String, int[]>();
        TestExecutionListener listener = new TestExecutionListener() {
            int[] of(TestIdentifier id) {
                String c = id.getSource().filter(MethodSource.class::isInstance).map(x -> ((MethodSource) x).getClassName())
                        .map(n -> n.substring(n.lastIndexOf('.') + 1)).orElse("?");
                return perClass.computeIfAbsent(c, k -> new int[4]);
            }

            @Override
            public void executionStarted(TestIdentifier id) {
                if (id.isTest()) AikenLeg.currentTest = id.getUniqueId();
            }

            @Override
            public void executionFinished(TestIdentifier id, TestExecutionResult r) {
                if (id.isTest()) of(id)[switch (r.getStatus()) { case SUCCESSFUL -> 0; case FAILED -> 1; case ABORTED -> 2; }]++;
            }

            @Override
            public void executionSkipped(TestIdentifier id, String reason) {
                if (id.isTest()) of(id)[3]++;
            }
        };
        AikenLeg.clearRecords("aiken.jsonl");
        LauncherFactory.create().execute(request.build(), summary, listener);
        var s = summary.getSummary();
        // Fail closed, decided once before any evidence (records, pairing, kills): the observations and every test and
        // container outcome (#253 r4); an unclean run exports and pairs nothing.
        var observed = AikenLeg.OBSERVED.snapshot();
        System.out.println("[aiken native m3] observations: " + observed);
        AikenLeg.BROKEN.forEach(b -> System.out.println("[aiken native m3]   BROKEN " + b));
        s.getFailures().forEach(f -> System.out.println("[aiken native m3]   FAILED " + f.getTestIdentifier().getUniqueId()));
        var export = AikenLeg.writeRecords("aiken.jsonl", s);
        assertTrue(export.written(), "the native run is not evidence; nothing exported or paired: " + export.problems());
        boolean traces = AikenLeg.M3_TRACES;
        var failures = new ArrayList<String>();
        s.getFailures().forEach(f -> failures.add(f.getTestIdentifier().getUniqueId() + ": " + f.getException()));

        var mapper = new ObjectMapper();
        Map<String, List<Map<String, Object>>> julc = new LinkedHashMap<>(), aiken = new LinkedHashMap<>();
        for (String line : julcLines) {
            Map<String, Object> m = mapper.readValue(line, Map.class);
            julc.computeIfAbsent((String) m.get("test"), k -> new ArrayList<>()).add(m);
        }
        synchronized (AikenLeg.RECORDED) {
            for (var m : AikenLeg.RECORDED) aiken.computeIfAbsent((String) m.get("test"), k -> new ArrayList<>()).add(m);
        }
        // Per contract: evaluations, Aiken accepted, Aiken refused, refusals with equal whole trace lists, D12 refuse-more,
        // I8 exceptions, malformed-value evaluations.
        var tally = new TreeMap<String, int[]>();
        var tests = new TreeSet<String>();
        tests.addAll(julc.keySet());
        tests.addAll(aiken.keySet());
        var mismatches = pair(julc, aiken, tally);
        System.out.println("[aiken native m3] build: " + (traces ? "traced (-Pjoust.traces)" : "default") + "; " + s.getTestsSucceededCount()
                + " tests passed on the Aiken builds, " + s.getTestsFailedCount() + " failed, " + s.getTestsAbortedCount() + " aborted, "
                + s.getTestsSkippedCount() + " skipped; " + tests.size() + " tests' evaluations paired with the JuLC run");
        perClass.forEach((c, t) -> System.out.println("[aiken native m3]   " + c + ": " + t[0] + " passed, " + t[1] + " failed, " + t[2]
                + " aborted, " + t[3] + " skipped"));
        AikenLeg.NATIVE_OVER_BOUND.forEach((c, m) -> System.out.println("[aiken native m3]   over the bound, evaluated for evaluation only: " + c + " (" + m + ")"));
        int[] total = new int[7];
        tally.forEach((c, t) -> {
            for (int i = 0; i < 7; i++) total[i] += t[i];
            System.out.println("[aiken native m3]   " + c + ": " + t[0] + " evaluations paired (" + t[1] + " accepted, " + t[2]
                    + " refused; " + t[6] + " of them malformed values); refusals with equal whole trace lists " + t[3] + " of " + t[2]
                    + " (D12 refuse-more " + t[4] + ", I8 exceptions " + t[5] + ")");
        });
        System.out.println("[aiken native m3] total: " + total[0] + " evaluations paired (" + total[1] + " accepted, " + total[2]
                + " refused; " + total[6] + " malformed values); refusals with equal whole trace lists " + total[3] + " of " + total[2]
                + " (D12 refuse-more " + total[4] + ", I8 exceptions " + total[5] + "); mismatches " + mismatches.size());
        failures.forEach(f -> System.out.println("[aiken native m3]   FAILED " + (f.length() > 1500 ? f.substring(0, 1500) + "..." : f)));
        mismatches.forEach(m -> System.out.println("[aiken native m3]   MISMATCH " + m));

        assertEquals(List.of(), mismatches, "the Aiken builds' native runs disagree with the JuLC run");
        assertEquals(List.of(), failures, "the M3 tests on the Aiken builds");
        assertEquals(0, s.getTestsAbortedCount(), "tests aborted");
        // #253 (m1d C203, from the coordinator): containers count too; a failed or aborted class or container (its tests
        // never started) is not a run. Nothing is explained here: every failure above fails the summary.
        assertEquals(0, s.getContainersFailedCount(), "containers failed");
        assertEquals(0, s.getContainersAbortedCount(), "containers aborted");
        assertEquals(0, s.getTestsSkippedCount(), "tests skipped");
        assertEquals(traces ? TRACED_OVER_BOUND : Set.of(), AikenLeg.NATIVE_OVER_BOUND.keySet(), "the Aiken scripts over the reference-script bound");
        for (Class<?> c : AikenLegM3FourWayTest.CLASSES) {
            int[] t = perClass.get(c.getSimpleName());
            assertNotNull(t, c.getSimpleName() + " ran no test");
            assertTrue(t[0] > 0, c.getSimpleName() + ": no test passed");
        }
        for (String c : AikenLeg.M3) {
            int[] t = tally.get(c);
            assertNotNull(t, c + " never ran natively");
            assertTrue(t[1] > 0 && t[2] > 0, c + ": accepted and refused native evaluations (" + t[1] + ", " + t[2] + ")");
            assertEquals(t[2], t[3] + t[4] + t[5], c + ": every refusal compared by its whole trace list (or in a stated D12 class)");
        }
        assertTrue(total[6] > 0, "no malformed-value evaluation (#253 V602)");

        // The pinned M3-only support mutants (examples:dsl-aiken's AikenMutationTest exempts them by name, as no M1 contract
        // reaches them): each must be killed here, by a verdict or a trace, on the stakeSelf contracts' native contexts.
        // #253 C141: the evaluations the JuLC run's leg did not translate: compared here (parity), never kill evidence.
        var untranslated = new TreeSet<String>();
        julc.forEach((t, l) -> l.forEach(m -> { if (Boolean.TRUE.equals(m.get("untranslated"))) untranslated.add(t + " #" + m.get("index")); }));
        assertEquals(AikenLeg.M3_EXPECTED_UNTRANSLATED.size(), untranslated.size(), "the JuLC run's untranslated records, the pinned skips: " + untranslated);
        // #253 C138: Codex's substitutions on the real records are disagreements (params and independent constants count).
        assertRealSubstitutionsDisagree(julc, aiken);
        AikenLeg.BROKEN.forEach(b -> System.out.println("[aiken native m3]   BROKEN " + b));
        assertEquals(List.of(), AikenLeg.BROKEN, "observer processing failures (broken runs)");
        // #253 r6 C218: the JuLC run's accepted records (a rule-8 base of the replay must be jointly accepted).
        var julcAccepted = new TreeSet<String>();
        julc.forEach((t, l) -> l.forEach(m -> { if (Boolean.TRUE.equals(m.get("accepted"))) julcAccepted.add(t + " #" + m.get("index")); }));
        // #253 r7 C334: the four-way leg's eligible paired rule-8 vectors, per ledger-shaped base it edited (the base's record).
        var inventory = new TreeMap<String, AikenLeg.RawInventory>();
        julc.forEach((t, l) -> l.forEach(m -> {
            var r = AikenLeg.RawInventory.of(m);
            if (r != null) inventory.put(t + " #" + m.get("index"), r);
        }));
        // #253 r8 C346 (Codex's regression, on this run's real exports): the largest base inventory (StakedDesk SPEND #2's in
        // the traced run) reconciles with its variants; cut to its first entry, the exclusions unchanged, it fails.
        var largest = inventory.entrySet().stream().max(java.util.Comparator.comparingInt(e -> e.getValue().eligible().size())).orElseThrow();
        var src = largest.getValue();
        var made = new ArrayList<>(org.julclang.state.testkit.RawContexts.variants(src.julcBase()));
        made.addAll(org.julclang.state.testkit.RawContextsExtra.variants(src.julcBase()));
        System.out.println("[aiken native m3] C346: the largest inventory, " + largest.getKey() + ": " + src.eligible().size() + " eligible, left "
                + src.left() + ", " + made.size() + " variants");
        assertEquals(List.of(), AikenLeg.reconcile(largest.getKey(), made, src), "the real inventory reconciles with its variants");
        var cut = new AikenLeg.RawInventory(src.julcBase(), src.julcPolicy(), src.eligible().subList(0, 1), src.left(), src.unpaired(), src.excluded());
        var cutProblems = AikenLeg.reconcile(largest.getKey(), made, cut);
        assertTrue(cutProblems.stream().anyMatch(x -> x.contains("unexplained omission")) && cutProblems.stream().anyMatch(x -> x.contains("accounting identity")),
                "an inventory cut to one entry, the exclusions unchanged: " + cutProblems);
        var pinned = AikenLeg.pinnedMutantKills(untranslated, julcAccepted, inventory);
        var kills = pinned.kills();
        System.out.println("[aiken native m3] pinned M3-only mutants replayed on " + pinned.replayed() + " stakeSelf evaluations (every record, "
                + pinned.valueEdits() + " of them value edits; " + pinned.untranslatedExcluded() + " untranslated, never kill evidence)");
        System.out.println("[aiken native m3] pinned M3-only mutants replayed on " + pinned.rawPerArm().values().stream().mapToInt(Integer::intValue).sum()
                + " rule-8 vectors of one jointly accepted base per stakeSelf arm (" + pinned.rawPerArm().size() + " arms: " + pinned.rawPerArm() + ")");
        kills.forEach((id, k) -> System.out.println("[aiken native m3] pinned M3-only mutant " + id + ": "
                + (k.isEmpty() ? "SURVIVED" : "killed on " + k.size() + " evaluations (" + k.stream().filter(x -> x.contains("by a verdict")).count()
                + " by a verdict) of " + new TreeSet<>(k.stream().map(x -> x.substring(0, x.indexOf(' '))).toList()) + ", e.g. " + k.get(0))));
        // #253 (StakedMint, the coordinator's coverage condition): the kills per contract and purpose, by a verdict or a trace.
        kills.forEach((id, k) -> {
            var per = new TreeMap<String, int[]>();
            for (String x : k) per.computeIfAbsent(x.substring(0, x.indexOf(':')), z -> new int[2])[x.contains(": by a verdict") ? 0 : 1]++;
            per.forEach((where, n) -> System.out.println("[aiken native m3]   " + id + " on " + where + ": " + n[0] + " by a verdict, " + n[1] + " by a trace"));
        });
        // The three is_staked_state_address mutants: each killed by a verdict on StakedMint's ByAction mint (MINT of a forge
        // or melt; effects.by_action with the staked flag), not only by the stakeSelf creations' attack suites.
        for (String id : AikenLeg.PINNED_M3_MUTANTS.keySet()) {
            if (!id.startsWith("instance.is_staked_state_address: ")) continue;
            var byAction = kills.getOrDefault(id, List.of()).stream().filter(x -> x.startsWith("StakedMint MINT: by a verdict")
                    && (x.contains("StakedMint.forge") || x.contains("StakedMint.melt"))).toList();
            byAction.forEach(x -> System.out.println("[aiken native m3]   " + id + ": ByAction kill " + x));
            assertFalse(byAction.isEmpty(), "the pinned M3-only mutant is not killed by a verdict on StakedMint's ByAction mint: " + id);
        }
        assertEquals(AikenLeg.PINNED_M3_MUTANTS.keySet(), kills.keySet());
        kills.forEach((id, k) -> assertFalse(k.isEmpty(), "the pinned M3-only mutant survives the stakeSelf contracts' native contexts: " + id));
        // #253 V609: each killed by more than one evaluation (the stakeSelf creations' attack suites, on several contracts).
        kills.forEach((id, k) -> assertTrue(k.size() > 1, "the pinned M3-only mutant is killed by one evaluation only: " + id + " " + k));
    }

    /**
     * #253 C138 (Codex's cases, on this run's real records): Vouch's three initialisations under thresholds 1, 0 and 2
     * (JscV2M3a1FourWayTest), and StakedVault's staking() CERTIFY delegating to the configured pool and to a wrong one. A
     * JuLC record replaced by another of them, keeping its index, is a disagreement.
     */
    static void assertRealSubstitutionsDisagree(Map<String, List<Map<String, Object>>> julc, Map<String, List<Map<String, Object>>> aiken) {
        var cases = List.of(new String[]{"[method:paramsQuorumsOfOwnedMethods_areTheInstancesInits()]", "Vouch", "MINT"},
                new String[]{"[method:staking()]", "StakedVault", "CERTIFY"});
        for (String[] c : cases) {
            String test = julc.keySet().stream().filter(t -> t.endsWith(c[0])).findFirst().orElseThrow(() -> new AssertionError("no test " + c[0]));
            var same = julc.get(test).stream().filter(m -> c[1].equals(m.get("contract")) && c[2].equals(m.get("key"))).toList();
            assertTrue(same.size() >= 2, test + ": the " + c[1] + " " + c[2] + " records " + same.size());
            int substitutions = 0;
            for (var victim : same) {
                for (var donor : same) {
                    if (victim == donor || Objects.equals(victim.get("accepted"), donor.get("accepted")) && Objects.equals(victim.get("traces"), donor.get("traces"))
                            && Objects.equals(victim.get("vector"), donor.get("vector"))) continue;
                    if (Objects.equals(victim.get("vector"), donor.get("vector"))) {
                        throw new AssertionError(test + ": records #" + victim.get("index") + " and #" + donor.get("index") + " share vector " + victim.get("vector"));
                    }
                    var forged = new LinkedHashMap<String, List<Map<String, Object>>>();
                    forged.put(test, new ArrayList<>(julc.get(test)));
                    var copy = new LinkedHashMap<>(donor);
                    copy.put("index", victim.get("index"));
                    forged.get(test).set(julc.get(test).indexOf(victim), copy);
                    var only = new LinkedHashMap<String, List<Map<String, Object>>>();
                    only.put(test, aiken.get(test));
                    assertFalse(pair(forged, only, new TreeMap<>()).isEmpty(), test + ": #" + donor.get("index") + " in place of #" + victim.get("index"));
                    substitutions++;
                }
            }
            // Distinct evaluations have distinct ids: every pair of the case's records is a disagreement when swapped.
            long ids = same.stream().map(m -> m.get("vector")).distinct().count();
            assertEquals(same.size(), ids, test + ": " + c[1] + " " + c[2] + " ids " + same.stream().map(m -> m.get("index") + "=" + m.get("vector")).toList());
            System.out.println("[aiken native m3] C138: " + c[1] + " " + c[2] + " in " + c[0] + ": " + same.size() + " records, " + ids
                    + " ids, " + substitutions + " substitutions refused");
        }
    }

    /**
     * Pairs the two runs' records (by test; within a test by index) and returns every disagreement, tallying per contract
     * into {@code tally} (evaluations, Aiken accepted, Aiken refused, refusals with equal whole trace lists, D12
     * refuse-more, I8 exceptions, malformed-value evaluations). #253 C130: each side's indices in a test must be unique and
     * contiguous from 0, and each pair must be the same vector (contract, key: the purpose and any edit, and
     * {@link AikenLeg#vectorId}), so a record dropped, duplicated or moved is a disagreement even when the outcomes match.
     */
    @SuppressWarnings("unchecked")
    static List<String> pair(Map<String, List<Map<String, Object>>> julc, Map<String, List<Map<String, Object>>> aiken, Map<String, int[]> tally) {
        var mismatches = new ArrayList<String>();
        var tests = new TreeSet<String>();
        tests.addAll(julc.keySet());
        tests.addAll(aiken.keySet());
        for (String test : tests) {
            var js = indexed(test, "JuLC", julc.getOrDefault(test, List.of()), mismatches);
            var as = indexed(test, "native", aiken.getOrDefault(test, List.of()), mismatches);
            if (js == null || as == null) continue;
            if (js.size() != as.size()) {
                mismatches.add(test + ": the JuLC run made " + js.size() + " evaluations, the native run " + as.size());
                continue;
            }
            for (int i = 0; i < js.size(); i++) {
                var j = js.get(i);
                var a = as.get(i);
                String where = test + " #" + i + " " + a.get("contract") + " " + a.get("key");
                if (!Objects.equals(j.get("contract"), a.get("contract")) || !Objects.equals(j.get("key"), a.get("key"))
                        || j.get("vector") == null || !Objects.equals(j.get("vector"), a.get("vector"))) {
                    mismatches.add(where + " [" + a.get("vector") + "]: not the same evaluation (JuLC run: " + j.get("contract") + " " + j.get("key")
                            + " [" + j.get("vector") + "])");
                    continue;
                }
                if (!(j.get("untranslated") instanceof Boolean)) {
                    mismatches.add(where + ": the JuLC record has no translation disposition (#253 C141)");
                    continue;
                }
                int[] t = tally.computeIfAbsent((String) a.get("contract"), k -> new int[7]);
                t[0]++;
                if (((String) a.get("key")).contains(" / value: ")) t[6]++;
                boolean ja = (Boolean) j.get("accepted"), aa = (Boolean) a.get("accepted");
                var jt = (List<String>) j.get("traces");
                var at = (List<String>) a.get("traces");
                t[aa ? 1 : 2]++;
                if (aa && !ja) {
                    mismatches.add(where + ": the Aiken build ACCEPTS what the JuLC build refuses (JuLC traces " + jt + ")");
                } else if (!aa && ja) {
                    // #253 r7 C333: the same explicit scope on both runs, and the native refusal at its entry (the shared
                    // entry condition, as the four-way leg's): a traced native refusal is no refuse-more.
                    if (a.get("refuseMore") != null && a.get("refuseMore").equals(j.get("refuseMore"))
                            && AikenLeg.scopedRefusal((String) a.get("refuseMore"), at)) t[4]++;
                    else mismatches.add(where + ": the Aiken build refuses what the JuLC build accepts (Aiken traces " + at + ")");
                } else if (!aa) {
                    if (at.equals(jt)) t[3]++;
                    else if (at.isEmpty() && a.get("untraced") != null && a.get("untraced").equals(j.get("untraced"))
                            && jt.equals(j.get("untracedJulc")) && jt.equals(a.get("untracedJulc"))) t[5]++;   // #253 C131: pinned rows
                    else mismatches.add(where + ": both refuse, with different trace lists (Aiken " + at + ", JuLC " + jt + ")");
                } else if (!at.equals(jt)) {
                    // #253 V612: accepted pairs compare their trace lists too (I8).
                    mismatches.add(where + ": both accept, with different trace lists (Aiken " + at + ", JuLC " + jt + ")");
                }
            }
        }
        return mismatches;
    }

    /** {@code records} ordered by index, or null (with a mismatch) when the indices are not exactly 0..n-1, each once. */
    private static List<Map<String, Object>> indexed(String test, String side, List<Map<String, Object>> records, List<String> mismatches) {
        var byIndex = new TreeMap<Integer, Map<String, Object>>();
        for (var r : records) {
            int i = ((Number) r.get("index")).intValue();
            if (byIndex.put(i, r) != null) {
                mismatches.add(test + ": the " + side + " run recorded index " + i + " twice");
                return null;
            }
        }
        if (!byIndex.isEmpty() && (byIndex.firstKey() != 0 || byIndex.lastKey() != byIndex.size() - 1)) {
            mismatches.add(test + ": the " + side + " run's indices are not contiguous from 0 (" + byIndex.keySet() + ")");
            return null;
        }
        return new ArrayList<>(byIndex.values());
    }
}
