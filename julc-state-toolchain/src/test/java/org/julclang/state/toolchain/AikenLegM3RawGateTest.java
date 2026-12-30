package org.julclang.state.toolchain;

import org.julclang.state.testkit.RawCoverage;
import org.julclang.state.testkit.Untranslated;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #253 r5 C195, C197, V616: rule 8's gate over M3 ({@link AikenLegM3FourWayTest#rawGate}) on a run made by hand: an
 * otherwise clean run fails on one untranslated edit, on an arm of the inventory without edits, on an exclusion that is
 * edited or not in the inventory, and on a required list not edited under an arm kind.
 */
class AikenLegM3RawGateTest {

    /** A description with a creation (MINT #0), BurnInstance (MINT #1), CreateIntent (MINT #2), an action (SPEND #0), the
     * batch (SPEND #1) and a publish handler (CERTIFY #0). */
    static final String DESCRIPTION = """
            {"definitions": {
               "p.CV.Lifecycle": {"anyOf": [{"title": "CreateInstance", "index": 0}, {"title": "BurnInstance", "index": 1}, {"title": "CreateIntent", "index": 2}]},
               "p.CV.Calls": {"anyOf": [{"title": "Go", "index": 0}, {"title": "Batch", "index": 1}]}},
             "x-joust": {"validator": "CV", "package": "p",
               "creations": [{"name": "init", "kind": "init", "redeemer": {"purpose": "mint", "index": 0}}],
               "actions": [{"name": "go", "kind": "action", "redeemer": {"purpose": "spend", "index": 0}}],
               "purposes": [{"name": "cert", "purpose": "publish", "redeemer": {"purpose": "publish", "index": 0}}]}}
            """;

    static final List<String> ARMS = List.of("MINT #0", "MINT #1", "MINT #2", "SPEND #0", "SPEND #1", "CERTIFY #0");

    /** A clean run: every arm but {@code skip} edited on every required list. */
    static RawCoverage run(String skip) {
        var c = new RawCoverage();
        c.inventoryAll("C", DESCRIPTION);
        for (String a : ARMS) {
            if (a.equals(skip)) continue;
            for (String l : RawCoverage.REQUIRED) c.edit("C " + a, l);
        }
        return c;
    }

    @Test
    void theInventory_isEveryRedeemerConstructor_thePurposeHandlersIncluded() {
        assertEquals(Set.copyOf(ARMS), RawCoverage.allArms(DESCRIPTION));
    }

    @Test
    void aCleanRun_passes() {
        assertEquals(List.of(), AikenLegM3FourWayTest.rawGate(run(null), List.of(), List.of(), 0, Set.of("C"), Set.of("C")));
    }

    @Test
    void oneUntranslatedEdit_amongCleanOnes_failsTheGate() {
        // C195: a residual hash skips one edit before either validator evaluates it; every other edit is clean.
        var skip = new Untranslated.Skip("C", "t()", "C SPEND #0 raw [outputs: x]", 1, "a residual hash");
        var gate = AikenLegM3FourWayTest.rawGate(run(null), List.of(skip), List.of(), 0, Set.of("C"), Set.of("C"));
        assertEquals(1, gate.size(), gate.toString());
        assertTrue(gate.get(0).contains("untranslated"), gate.toString());
    }

    @Test
    void anArmWithoutEdits_failsUnlessPinned_andAPinnedArmThatIsEdited_isStale() {
        // C197, V616: CreateIntent without an edit fails; pinned, it passes; a pin on an edited arm, or one the inventory
        // lacks, fails.
        var missing = AikenLegM3FourWayTest.rawGate(run("MINT #2"), List.of(), List.of(), 0, Set.of("C"), Set.of("C"));
        assertEquals(List.of("rule 8: no edited context for the arm C MINT #2"), missing);
        var pinned = run("MINT #2");
        pinned.exclude("C MINT #2", "a reason");
        assertEquals(List.of(), AikenLegM3FourWayTest.rawGate(pinned, List.of(), List.of(), 0, Set.of("C"), Set.of("C")));
        var stale = run(null);
        stale.exclude("C MINT #2", "a reason");
        assertEquals(1, AikenLegM3FourWayTest.rawGate(stale, List.of(), List.of(), 0, Set.of("C"), Set.of("C")).size());
        var unknown = run(null);
        unknown.exclude("C SPEND #9", "a reason");
        assertEquals(1, AikenLegM3FourWayTest.rawGate(unknown, List.of(), List.of(), 0, Set.of("C"), Set.of("C")).size());
    }

    @Test
    void aRequiredListNotEditedUnderAnArmKind_failsTheGate() {
        var c = new RawCoverage();
        c.inventoryAll("C", DESCRIPTION);
        for (String a : ARMS) for (String l : RawCoverage.REQUIRED) if (!(a.startsWith("CERTIFY") && l.equals("votes"))) c.edit("C " + a, l);
        assertEquals(List.of("rule 8: no edited context for votes under arm kind CERTIFY"),
                AikenLegM3FourWayTest.rawGate(c, List.of(), List.of(), 0, Set.of("C"), Set.of("C")));
    }

    @Test
    void anAcceptanceByAikenAlone_aProblem_orAContractNotEdited_failsTheGate() {
        assertEquals(1, AikenLegM3FourWayTest.rawGate(run(null), List.of(), List.of(), 1, Set.of("C"), Set.of("C")).size());
        assertEquals(1, AikenLegM3FourWayTest.rawGate(run(null), List.of(), List.of("p"), 0, Set.of("C"), Set.of("C")).size());
        assertEquals(1, AikenLegM3FourWayTest.rawGate(run(null), List.of(), List.of(), 0, Set.of("C"), Set.of("C", "D")).size());
    }

    @Test
    void bothAccepting_withDifferentTraceLists_isAProblem() {
        // C199: the comparator both the raw edits and the translated leg use on an acceptance by both.
        assertNull(AikenLeg.acceptedTraces("x", List.of(), List.of()));
        assertNull(AikenLeg.acceptedTraces("x", List.of("a"), List.of("a")));
        assertNotNull(AikenLeg.acceptedTraces("x", List.of("a"), List.of()));
        assertNotNull(AikenLeg.acceptedTraces("x", List.of("a", "b"), List.of("b", "a")));
    }

    @Test
    void theUnpairedSet_failsTheGate_onAnAcceptanceByAikenAlone_anotherDifference_orAPinMismatch() {
        // #253 r5: a synthetic unpaired edit the JuLC validator refuses (its own edit) and the Aiken validator accepts (its own).
        synchronized (AikenLeg.UNPAIRED) {
            try {
                AikenLeg.UNPAIRED.clear();
                AikenLeg.UNPAIRED_EDITS.clear();   // another test of this JVM may have left edits by base
                AikenLeg.UNPAIRED_ACCEPTS.clear();
                AikenLeg.UNPAIRED_DIFFER.clear();
                assertEquals(List.of(), AikenLeg.unpairedProblems("test-leg"));
                AikenLeg.UNPAIRED_ACCEPTS.add("C MINT #1 [mint: value: policy <policy> repeated]: the Aiken validator ACCEPTS its own edit");
                var accepts = AikenLeg.unpairedProblems("test-leg");
                assertEquals(1, accepts.size());
                assertTrue(accepts.get(0).startsWith("STOP: "), accepts.get(0));
                AikenLeg.UNPAIRED_ACCEPTS.clear();
                AikenLeg.UNPAIRED_DIFFER.add("C MINT #1 [...]: the Aiken validator refuses its own edit");
                assertEquals(1, AikenLeg.unpairedProblems("test-leg").size());
                AikenLeg.UNPAIRED_DIFFER.clear();
                // #253 ADR r34 F58: the set against the pins, edit by edit (contract, arm, family, places): an unpinned edit
                // fails, and one edit leaving while another enters fails twice, though the count is the same.
                String x = "C\tMINT #1\tmint: value: policy <policy> repeated\t/f0/f4/{581c<own>#1}+";
                String y = "C\tMINT #1\tmint: value: policy <policy> key replaced by an integer\t/f0/f4/{01#0}+, /f0/f4/{581c<own>#0}-";
                AikenLeg.UNPAIRED.put(x, new int[]{1});
                assertEquals(List.of("unpaired test-leg " + x.replace("\t", " | ") + ": 1 evaluated, null pinned"), AikenLeg.unpairedProblems("test-leg"));
                assertEquals(List.of(), AikenLeg.unpairedProblems("test-leg", new AikenLeg.Pins(java.util.Map.of(x, 1), null, 0)));
                assertEquals(List.of("unpaired test-leg " + x.replace("\t", " | ") + ": 1 evaluated, 2 pinned"),
                        AikenLeg.unpairedProblems("test-leg", new AikenLeg.Pins(java.util.Map.of(x, 2), null, 0)));
                AikenLeg.UNPAIRED.clear();
                AikenLeg.UNPAIRED.put(y, new int[]{1});
                assertEquals(2, AikenLeg.unpairedProblems("test-leg", new AikenLeg.Pins(java.util.Map.of(x, 1), null, 0)).size(), "one edit left, another entered");
                // F56 (every base): the same identity on another base changes the digest, though the table is the same.
                AikenLeg.UNPAIRED.clear();
                AikenLeg.UNPAIRED.put(x, new int[]{1});
                AikenLeg.UNPAIRED_EDITS.put("base 00\t" + x, new int[]{1});
                var onA = AikenLeg.unpairedDigest();
                assertEquals(List.of(), AikenLeg.unpairedProblems("test-leg", new AikenLeg.Pins(java.util.Map.of(x, 1), onA.getKey(), 1)));
                AikenLeg.UNPAIRED_EDITS.clear();
                AikenLeg.UNPAIRED_EDITS.put("base 01\t" + x, new int[]{1});
                var moved = AikenLeg.unpairedProblems("test-leg", new AikenLeg.Pins(java.util.Map.of(x, 1), onA.getKey(), 1));
                assertEquals(1, moved.size(), "the same identity on another base");
                assertTrue(moved.get(0).contains("the edits by base differ"), moved.get(0));
                // #253 r6 C213 (Codex's cases): on the same base and identity, another Aiken edit (a key moved, a repeated
                // entry's quantity 2) changes the digest; a base 100,000 levels deep has a full name.
                var base = new org.julclang.core.PlutusData.ListData(List.of(new org.julclang.core.PlutusData.IntData(java.math.BigInteger.ONE)));
                var jc = new org.julclang.core.PlutusData.ListData(List.of(new org.julclang.core.PlutusData.IntData(java.math.BigInteger.TWO)));
                var ac1 = new org.julclang.core.PlutusData.ListData(List.of(new org.julclang.core.PlutusData.IntData(java.math.BigInteger.TWO),
                        new org.julclang.core.PlutusData.IntData(java.math.BigInteger.ONE)));
                var ac2 = new org.julclang.core.PlutusData.ListData(List.of(new org.julclang.core.PlutusData.IntData(java.math.BigInteger.ONE),
                        new org.julclang.core.PlutusData.IntData(java.math.BigInteger.TWO)));
                AikenLeg.UNPAIRED_EDITS.clear();
                AikenLeg.UNPAIRED_EDITS.put(AikenLeg.unpairedEdit(base, jc, ac1, x), new int[]{1});
                var first = AikenLeg.unpairedDigest();
                AikenLeg.UNPAIRED_EDITS.clear();
                AikenLeg.UNPAIRED_EDITS.put(AikenLeg.unpairedEdit(base, jc, ac2, x), new int[]{1});
                assertNotEquals(first.getKey(), AikenLeg.unpairedDigest().getKey(), "another Aiken edit on the same base");
                AikenLeg.UNPAIRED_EDITS.clear();
                AikenLeg.UNPAIRED_EDITS.put(AikenLeg.unpairedEdit(base, ac1, ac1, x), new int[]{1});
                assertNotEquals(first.getKey(), AikenLeg.unpairedDigest().getKey(), "another JuLC edit on the same base");
                org.julclang.core.PlutusData deep = new org.julclang.core.PlutusData.IntData(java.math.BigInteger.ZERO);
                for (int i = 0; i < 100_000; i++) deep = new org.julclang.core.PlutusData.ListData(List.of(deep));
                String name = AikenLeg.baseOf(deep);
                assertEquals(5 + 64, name.length(), name);
                assertNotEquals(name, AikenLeg.baseOf(new org.julclang.core.PlutusData.ListData(List.of(deep))));
            } finally {
                AikenLeg.UNPAIRED_EDITS.clear();
                AikenLeg.UNPAIRED.clear();
                AikenLeg.UNPAIRED_ACCEPTS.clear();
                AikenLeg.UNPAIRED_DIFFER.clear();
            }
        }
    }

    @Test
    void aPurposeArmWithAnUndecodedRedeemer_isItsPurposesOneUnitHandler_andTwoHandlers_failTheGate() {
        // #253 r5: a purpose handler's Unit redeemer is never decoded, so a context with any redeemer runs it ("C CERTIFY ?").
        String unit = DESCRIPTION.replace("\"purposes\": [{\"name\": \"cert\", \"purpose\": \"publish\", \"redeemer\": {\"purpose\": \"publish\", \"index\": 0}}]",
                "\"purposes\": [{\"name\": \"cert\", \"purpose\": \"publish\", \"redeemer\": {\"purpose\": \"publish\", \"constructor\": \"Unit\", \"index\": 0}}]");
        assertNotEquals(DESCRIPTION, unit);
        var one = new RawCoverage();
        one.inventoryAll("C", unit);
        for (String a : ARMS) for (String l : RawCoverage.REQUIRED) one.edit("C " + (a.equals("CERTIFY #0") ? "CERTIFY ?" : a), l);
        assertEquals(List.of(), AikenLegM3FourWayTest.rawGate(one, List.of(), List.of(), 0, Set.of("C"), Set.of("C")));
        // Two handlers of the purpose: the arm is ambiguous, a problem (and the handlers go unedited).
        String two = unit.replace("\"index\": 0}}]", "\"index\": 0}}, {\"name\": \"cert2\", \"purpose\": \"publish\", \"redeemer\": {\"purpose\": \"publish\", \"constructor\": \"Unit\", \"index\": 1}}]");
        assertNotEquals(unit, two);
        var both = new RawCoverage();
        both.inventoryAll("C", two);
        for (String a : ARMS) for (String l : RawCoverage.REQUIRED) both.edit("C " + (a.equals("CERTIFY #0") ? "CERTIFY ?" : a), l);
        var gate = AikenLegM3FourWayTest.rawGate(both, List.of(), List.of(), 0, Set.of("C"), Set.of("C"));
        assertTrue(gate.stream().anyMatch(x -> x.contains("matches 2 handler(s) of CERTIFY")), gate.toString());
        // A handler whose redeemer is decoded (not Unit) is never matched by an undecoded redeemer.
        var decoded = new RawCoverage();
        decoded.inventoryAll("C", DESCRIPTION);
        for (String a : ARMS) for (String l : RawCoverage.REQUIRED) decoded.edit("C " + (a.equals("CERTIFY #0") ? "CERTIFY ?" : a), l);
        var g = AikenLegM3FourWayTest.rawGate(decoded, List.of(), List.of(), 0, Set.of("C"), Set.of("C"));
        assertTrue(g.stream().anyMatch(x -> x.contains("not exactly one with a Unit redeemer")), g.toString());
    }
}
