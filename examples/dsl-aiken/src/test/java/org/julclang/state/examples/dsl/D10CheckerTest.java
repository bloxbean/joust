package org.julclang.state.examples.dsl;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The D10 checker on synthetic runs (#234 final pass D42): rule 3 requires each trace- or boundary-only mutant of a kind
 * to be confirmed one by one; one confirmed group member does not stand for the others. Only rule 4's pair (a check and
 * a transition mutant breaking its contract-code mask) counts as its kind's kill. D53: rule 3 covers every mutant of such a
 * kind, the surviving (listed-equivalent) ones included; V208 (ADR-0026 r14): a DEAD exemption of a kind relieves no instance.
 * D63: only a check named individually (its own equivalent entry, or the exemption of a support conjunct, its own kind) whose
 * entry states that no group can exist needs none.
 */
class D10CheckerTest {

    static final String A = "Alpha require \"#pay:spend0.1\"";
    static final String B = "Beta require \"#pay:spend1.1\"";
    static final String LIB = "payout.paid: p.lovelace > 0";
    static final String REWRITE = "rewrite:lib/org/example/beta/transitions.ak|  let amount = x|  let amount = 0 - x";

    static List<String> run(List<D10.Group> groups, Map<String, Boolean> verdicts, Map<String, Set<String>> confirmed) {
        var all = List.of(A, B, LIB);
        return D10.problems(List.of(), List.of(), groups, all, Set.of(), Set.of(A, B), Set.of(LIB), verdicts, confirmed, Map.of(), false,
                Path.of("."), new ArrayList<>());
    }

    /** #262 r12: the M4 run takes its own entries only, and the M1 and M2 runs never take an M4 entry. */
    @Test
    void theM4Run_takesTheM4EntriesAlone() {
        for (boolean m2 : new boolean[]{false, true}) {
            assertTrue(D10.inScope("M4", m2, true));
            assertFalse(D10.inScope("M1", m2, true));
            assertFalse(D10.inScope("M2", m2, true));
            assertFalse(D10.inScope("M4", m2, false));
        }
        assertTrue(D10.inScope("M1", false, false));
        assertFalse(D10.inScope("M2", false, false));
        assertTrue(D10.inScope("M2", true, false));
    }

    /** #262 r12: a purpose arm's check (M4's MapVotes) has the check's kind, as a mint or spend arm's has. */
    @Test
    void aPurposeArmsCheck_hasTheChecksKind() {
        assertEquals("check:allowed", D10.kind("MapVotes purpose:CERTIFY check:allowed"));
        assertEquals("check:any", D10.kind("MapVotes purpose:VOTE check:any"));
        assertEquals("purpose:propose", D10.kind("MapVotes purpose:PROPOSE purpose:propose"));
        assertEquals("check:quorum", D10.kind("MapVotes purpose:VOTE check:quorum"));
    }

    @Test
    void twoTraceKilledMutants_oneConfirmedMember_isARule3Problem() {
        var g = new D10.Group("pay-Alpha", "M1", "Alpha", List.of(A, LIB), "the pay pair on Alpha");
        var problems = run(List.of(g), Map.of("pay-Alpha", true), Map.of("pay-Alpha", Set.of(A, LIB)));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("rule 3: the kind #pay ") && p.contains(B) && !p.contains(A)),
                "Beta's trace-only #pay mutant is not confirmed: " + problems);
    }

    @Test
    void everyTraceKilledMutantConfirmed_isNoProblem() {
        var ga = new D10.Group("pay-Alpha", "M1", "Alpha", List.of(A, LIB), "the pay pair on Alpha");
        var gb = new D10.Group("pay-Beta", "M1", "Beta", List.of(B, LIB), "the pay pair on Beta");
        var problems = run(List.of(ga, gb), Map.of("pay-Alpha", true, "pay-Beta", true),
                Map.of("pay-Alpha", Set.of(A, LIB), "pay-Beta", Set.of(B, LIB)));
        assertEquals(List.of(), problems);
    }

    @Test
    void anUnconfirmedMemberOfAKilledGroup_confirmsNothing() {
        var g = new D10.Group("pay-Alpha", "M1", "Alpha", List.of(A, LIB), "the pay pair on Alpha");
        var problems = run(List.of(g), Map.of("pay-Alpha", true), Map.of("pay-Alpha", Set.of(LIB)));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("rule 3: the kind #pay ") && p.contains(A) && p.contains(B)), problems.toString());
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("rule 3: group pay-Alpha")), problems.toString());
    }

    @Test
    void rule4Pair_isTheKindsKill() {
        // Beta's check with the transition mutant that breaks its mask: refused with the check, accepted without it.
        var pair = new D10.Group("mask-Beta", "M1", "Beta", List.of(B, REWRITE), "rule 4's pair on Beta");
        var lib = new D10.Group("lib-Beta", "M1", "Beta", List.of(LIB, B), "the library check confirmed on Beta");
        assertTrue(D10.transitionPair(pair));
        assertFalse(D10.transitionPair(lib));
        var problems = run(List.of(pair, lib), Map.of("mask-Beta", true, "lib-Beta", true),
                Map.of("mask-Beta", Set.of(B, REWRITE), "lib-Beta", Set.of(LIB, B)));
        assertEquals(List.of(), problems, "the pair kills #pay; Alpha's instance needs no confirmation of its own");
    }

    @Test
    void aPairWithAnUnconfirmedHalf_killsNothing() {
        var pair = new D10.Group("mask-Beta", "M1", "Beta", List.of(B, REWRITE), "rule 4's pair on Beta");
        var problems = run(List.of(pair), Map.of("mask-Beta", true), Map.of("mask-Beta", Set.of(B)));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("rule 3: the kind #pay ")), problems.toString());
    }

    @Test
    void aRewriteOfALibraryModule_isNotATransitionMutant() {
        assertFalse(D10.transitionMutant("rewrite:lib/joust/payout.ak|a|b"));
        assertTrue(D10.transitionMutant(REWRITE));
    }

    static final String C = "Gamma require \"#pay:spend2.1\"";

    /** A run with Gamma's #pay mutant surviving, listed as an equivalent citing Alpha's group. */
    static List<String> runWithSurvivor(List<D10.Exemption> exempt, List<D10.Group> groups, Map<String, Boolean> verdicts,
                                        Map<String, Set<String>> confirmed) {
        var all = List.of(A, B, C, LIB);
        var eq = List.of(new D10.Equivalent(C, "M1", "Gamma's arithmetic masks a negative payout", List.of("group:pay-Alpha")));
        return D10.problems(eq, exempt, groups, all, Set.of(), Set.of(A, B), Set.of(LIB), verdicts, confirmed, Map.of(), false,
                Path.of("."), new ArrayList<>());
    }

    static final List<D10.Group> PAIRS = List.of(new D10.Group("pay-Alpha", "M1", "Alpha", List.of(A, LIB), "the pay pair on Alpha"),
            new D10.Group("pay-Beta", "M1", "Beta", List.of(B, LIB), "the pay pair on Beta"));
    static final Map<String, Boolean> KILLED = Map.of("pay-Alpha", true, "pay-Beta", true);
    static final Map<String, Set<String>> CONFIRMED = Map.of("pay-Alpha", Set.of(A, LIB), "pay-Beta", Set.of(B, LIB));

    @Test
    void aSurvivingEquivalentOfAWeaklyKilledKind_mustBeConfirmedToo() {
        // D53: both trace kills are confirmed, but Gamma's surviving instance is in no group: the kind is not killed.
        var problems = runWithSurvivor(List.of(), PAIRS, KILLED, CONFIRMED);
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("rule 3: the kind #pay ") && p.contains(C) && !p.contains(A) && !p.contains(B)),
                "Gamma's surviving #pay mutant is not confirmed: " + problems);
    }

    @Test
    void aSurvivingEquivalentConfirmedInItsOwnGroup_isNoProblem() {
        var groups = new ArrayList<>(PAIRS);
        groups.add(new D10.Group("pay-Gamma", "M1", "Gamma", List.of(C, LIB), "the pay pair on Gamma"));
        var problems = runWithSurvivor(List.of(), groups, Map.of("pay-Alpha", true, "pay-Beta", true, "pay-Gamma", true),
                Map.of("pay-Alpha", Set.of(A, LIB), "pay-Beta", Set.of(B, LIB), "pay-Gamma", Set.of(C, LIB)));
        assertTrue(problems.stream().noneMatch(p -> p.startsWith("rule 3:")), problems.toString());
    }

    static final List<D10.Exemption> DEAD = List.of(new D10.Exemption("#pay", "M1", D10.Exempt.DEAD, "masked by payout.paid on every contract",
            "ak:none#none"));

    @Test
    void aDeadKind_relievesNoInstance() {
        // #234 V208 (ADR-0026 r14), Fable's fixture: the kind is DEAD, both trace kills are confirmed, and Gamma's surviving
        // instance is in no group: the exemption does not stand for it.
        var problems = runWithSurvivor(DEAD, PAIRS, KILLED, CONFIRMED);
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("DEAD #pay: these of its mutants") && p.contains(C) && !p.contains(A)),
                problems.toString());
    }

    @Test
    void aDeadKind_aTraceKilledMutantInNoGroup_isAProblem() {
        // Beta's trace-killed instance in no group, under the DEAD exemption.
        var problems = runWithSurvivor(DEAD, List.of(PAIRS.get(0), new D10.Group("pay-Gamma", "M1", "Gamma", List.of(C, LIB), "Gamma's pair")),
                Map.of("pay-Alpha", true, "pay-Gamma", true), Map.of("pay-Alpha", Set.of(A, LIB), "pay-Gamma", Set.of(C, LIB)));
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("DEAD #pay: these of its mutants") && p.contains(B) && !p.contains(C)),
                problems.toString());
    }

    @Test
    void aDeadKind_everyInstanceConfirmed_andEveryGroupConfirmed_isNoProblem() {
        var groups = new ArrayList<>(PAIRS);
        groups.add(new D10.Group("pay-Gamma", "M1", "Gamma", List.of(C, LIB), "Gamma's pair"));
        var ok = runWithSurvivor(DEAD, groups, Map.of("pay-Alpha", true, "pay-Beta", true, "pay-Gamma", true),
                Map.of("pay-Alpha", Set.of(A, LIB), "pay-Beta", Set.of(B, LIB), "pay-Gamma", Set.of(C, LIB)));
        assertTrue(ok.stream().noneMatch(p -> p.startsWith("rule 3:") || p.startsWith("DEAD") || p.startsWith("F21: the kind")), ok.toString());
        var half = runWithSurvivor(DEAD, groups, Map.of("pay-Alpha", true, "pay-Beta", true, "pay-Gamma", true),
                Map.of("pay-Alpha", Set.of(A, LIB), "pay-Beta", Set.of(B), "pay-Gamma", Set.of(C, LIB)));
        assertTrue(half.stream().anyMatch(p -> p.startsWith("DEAD #pay: its group pay-Beta")), half.toString());
    }

    @Test
    void aDeadKind_whoseReasonSaysNoGroupCanExistForOneInstance_stillNeedsThatInstanceConfirmed() {
        // #234 D63, Codex's fixture: Alpha and Beta confirmed, Gamma surviving in no group, and the kind's exemption claims
        // "no group can exist for Gamma". A kind's exemption names no instance: Gamma is reported.
        var dead = List.of(new D10.Exemption("#pay", "M1", D10.Exempt.DEAD,
                "masked by payout.paid on Alpha and Beta, no group can exist for Gamma", "ak:none#none"));
        var problems = runWithSurvivor(dead, PAIRS, KILLED, CONFIRMED);
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("DEAD #pay: these of its mutants") && p.contains(C) && !p.contains(A) && !p.contains(B)),
                problems.toString());
        // Without groups at all the kind is not relieved either.
        var none = runWithSurvivor(dead, List.of(), Map.of(), Map.of());
        assertTrue(none.contains("DEAD #pay: no group (rule 3)"), none.toString());
    }

    @Test
    void aSurvivorWhoseEntryStatesNoGroupCanExist_needsNoGroup_andOnlyThatOne() {
        // A check named individually (its own equivalent entry) that holds by construction, the entry stating that no group
        // can exist (rule 7's review): only that instance is relieved; the kind's other instances still need their groups.
        var eq = List.of(new D10.Equivalent(C, "M1", "the amount is the literal 1 ADA, positive by construction: no group can exist",
                List.of("ak:none#none")));
        var all = List.of(A, B, C, LIB);
        var ok = D10.problems(eq, List.of(), PAIRS, all, Set.of(), Set.of(A, B), Set.of(LIB), KILLED, CONFIRMED, Map.of(), false,
                Path.of("."), new ArrayList<>());
        assertTrue(ok.stream().noneMatch(p -> p.startsWith("rule 3:")), ok.toString());
        var missing = D10.problems(eq, List.of(), List.of(PAIRS.get(0)), all, Set.of(), Set.of(A, B), Set.of(LIB), Map.of("pay-Alpha", true),
                Map.of("pay-Alpha", Set.of(A, LIB)), Map.of(), false, Path.of("."), new ArrayList<>());
        assertTrue(missing.stream().anyMatch(p -> p.startsWith("rule 3:") && p.contains(B) && !p.contains(C)), missing.toString());
        var dead = D10.problems(eq, DEAD, List.of(PAIRS.get(0)), all, Set.of(), Set.of(A, B), Set.of(LIB), Map.of("pay-Alpha", true),
                Map.of("pay-Alpha", Set.of(A, LIB)), Map.of(), false, Path.of("."), new ArrayList<>());
        assertTrue(dead.stream().anyMatch(p -> p.startsWith("DEAD #pay: these of its mutants") && p.contains(B) && !p.contains(C)), dead.toString());
    }

    @Test
    void aSupportConjunctsOwnExemption_namesThatOneCheck() {
        // A support-library conjunct is its own kind: its DEAD exemption names exactly that check, so a reason stating that no
        // group can exist (a function no validator calls) relieves it; the same reason without that statement does not.
        String helper = "instance.is_key_credential: credential_tag(credential) == 0";
        var all = List.of(helper);
        var named = List.of(new D10.Exemption(helper, "M1", D10.Exempt.DEAD, "no validator calls the function, so no group can exist",
                "ak:none#none"));
        var ok = D10.problems(List.of(), named, List.of(), all, Set.of(), Set.of(), Set.of(helper), Map.of(), Map.of(), Map.of(), false,
                Path.of("."), new ArrayList<>());
        assertTrue(ok.stream().noneMatch(p -> p.startsWith("DEAD") || p.startsWith("rule 3:")), ok.toString());
        var unnamed = List.of(new D10.Exemption(helper, "M1", D10.Exempt.DEAD, "no validator calls the function", "ak:none#none"));
        var bad = D10.problems(List.of(), unnamed, List.of(), all, Set.of(), Set.of(), Set.of(helper), Map.of(), Map.of(), Map.of(), false,
                Path.of("."), new ArrayList<>());
        assertTrue(bad.contains("DEAD " + helper + ": no group (rule 3)"), bad.toString());
    }

    /**
     * ADR-0026 r21 (#245 C84): a BUILTIN or LEDGER exemption relieves rule 3 only where the masking failure is a builtin's or
     * the ledger's; masked by a generated or library check ({@code check:}), its kind's instances need confirmed groups.
     */
    @Test
    void aBuiltinExemptionMaskedByACheck_relievesNoInstance_andOneWithoutAMaskIsAProblem() {
        String mintable = "value.mintable: builtin.length_of_bytearray(name) <= 32";
        String guard = "value.insert_raw: guard n > 32";
        var all = List.of(mintable, guard);
        java.util.function.Function<D10.Exemption, List<String>> run = x -> D10.problems(List.of(), List.of(x), List.of(), all, Set.of(guard),
                Set.of(mintable), Set.of(), Map.of(), Map.of(), Map.of(), false, Path.of("."), new ArrayList<>());
        String boundary = "java:org.julclang.state.examples.dsl.D10CheckerTest#aBuiltinExemptionMaskedByACheck_relievesNoInstance_andOneWithoutAMaskIsAProblem";
        var byBuiltin = run.apply(new D10.Exemption(mintable, "M1", D10.Exempt.BUILTIN, "a builtin fails at once", boundary, "builtin:insert"));
        assertEquals(List.of(), byBuiltin.stream().filter(p -> !p.startsWith("F22")).toList(), byBuiltin.toString());
        var byCheck = run.apply(new D10.Exemption(mintable, "M1", D10.Exempt.BUILTIN, "insert_raw's guard refuses it", boundary, "check:" + guard));
        assertTrue(byCheck.stream().anyMatch(p -> p.startsWith("rule 3: the kind " + mintable)), byCheck.toString());
        var none = run.apply(new D10.Exemption(mintable, "M1", D10.Exempt.BUILTIN, "a builtin fails at once", boundary));
        assertTrue(none.stream().anyMatch(p -> p.startsWith("r21: the BUILTIN exemption of " + mintable)), none.toString());
    }

    /**
     * ADR-0026 r23 (#245 C83): rule 4 requires the exact key (another check of the kind does not stand for it); a check named
     * individually as unable to raise its key needs its equivalent's recorded vector, on which both refuse untraced.
     */
    @Test
    void redecode_needsTheExactKey_orForTheNamedCheckItsUntracedVector() {
        String stash = "StashReader require \"#read:spend0.1\"", tipper = "Tipper require \"#read:spend0.1\"";
        var exempt = List.of(new D10.Exemption("#read", "M2", D10.Exempt.REDECODE, "the decoder refuses with the same key",
                "java:org.julclang.state.examples.dsl.D10CheckerTest#redecode_needsTheExactKey_orForTheNamedCheckItsUntracedVector"));
        var eqs = List.of(new D10.Equivalent(stash, "M2", "r23", List.of("r23:v")),
                new D10.Equivalent(tipper, "M2", "the decoder", List.of("builtin:the decoder")));
        java.util.function.Function<Map<String, Set<String>>, List<String>> run = keys -> D10.problems(eqs, exempt, List.of(), List.of(stash, tipper),
                Set.of(), Set.of(), Set.of(), Map.of(), Map.of(), keys, true, Path.of("."), new ArrayList<>()).stream()
                .filter(p -> p.startsWith("REDECODE") || p.startsWith("r23")).toList();
        assertEquals(List.of(), run.apply(Map.of(stash, Set.of("(untraced) v"), tipper, Set.of("#read:spend0.1"))));
        assertTrue(run.apply(Map.of(stash, Set.of("(untraced) v"), tipper, Set.of("#read:spend1.1"))).stream().anyMatch(p -> p.contains(tipper)),
                "another key of the kind does not stand for this one");
        assertTrue(run.apply(Map.of(stash, Set.of("(untraced) w"), tipper, Set.of("#read:spend0.1"))).stream().anyMatch(p -> p.startsWith("r23: no recorded vector")),
                "the named vector must be recorded");
        var other = List.of(new D10.Equivalent(tipper, "M2", "r23", List.of("r23:v")));
        var problems = D10.problems(other, exempt, List.of(), List.of(tipper), Set.of(), Set.of(), Set.of(), Map.of(), Map.of(),
                Map.of(tipper, Set.of("(untraced) v")), true, Path.of("."), new ArrayList<>());
        assertTrue(problems.stream().anyMatch(p -> p.startsWith("r23: " + tipper + " is not a check named individually")), problems.toString());
    }

    /**
     * #262 r13 (V718): the reviewed identity list pins the identity set. Fable's neutered operator (a mutation of the
     * {@code continues} conjunct that changes no script) becomes an unlisted identity and fails; a listed point the run did
     * not find identical (stale), another row and another set of contracts fail too. The list on disk names the four points.
     */
    @Test
    void theIdentityList_pinsTheIdentitySet() {
        var listed = List.of(new D10ListsM4.Identity("MapVotes purpose:CERTIFY check:allowed", "MapVotes", List.of("MapVotes"), "literal True"),
                new D10ListsM4.Identity("bigmap.get: x", "bigmap.ak", List.of("Points", "Token"), "unreached"));
        var found = new java.util.LinkedHashMap<String, Map.Entry<String, List<String>>>();
        found.put("MapVotes purpose:CERTIFY check:allowed", Map.entry("MapVotes", List.of("MapVotes")));
        found.put("bigmap.get: x", Map.entry("bigmap.ak", List.of("Token", "Points")));
        assertEquals(List.of(), AikenMutationTest.identityProblems(found, listed));
        // The neutered operator: every continues conjunct of an arm identical, uncounted, unless reviewed.
        var neutered = new java.util.LinkedHashMap<>(found);
        neutered.put("Points spend:Award continues:in", Map.entry("Points", List.of("Points")));
        assertTrue(AikenMutationTest.identityProblems(neutered, listed).stream()
                .anyMatch(p -> p.startsWith("an identity not on the reviewed list (d10-m4-identities.tsv): Points spend:Award continues:in")));
        var stale = new java.util.LinkedHashMap<>(found);
        stale.remove("bigmap.get: x");
        assertEquals(List.of("a listed identity the run did not find identical (stale): bigmap.get: x"), AikenMutationTest.identityProblems(stale, listed));
        var fewer = new java.util.LinkedHashMap<>(found);
        fewer.put("bigmap.get: x", Map.entry("bigmap.ak", List.of("Points")));
        assertTrue(AikenMutationTest.identityProblems(fewer, listed).stream().anyMatch(p -> p.startsWith("identity bigmap.get: x: identical on [Points]")));
        var twice = new java.util.LinkedHashMap<>(found);
        twice.put("bigmap.get: x", Map.entry("bigmap.ak", List.of("Points", "Token", "Token")));
        assertTrue(AikenMutationTest.identityProblems(twice, listed).stream().anyMatch(p -> p.startsWith("identity bigmap.get: x: identical on")));
        var row = new java.util.LinkedHashMap<>(found);
        row.put("bigmap.get: x", Map.entry("Points", List.of("Points", "Token")));
        assertTrue(AikenMutationTest.identityProblems(row, listed).stream().anyMatch(p -> p.equals("identity bigmap.get: x: row Points, listed bigmap.ak")));
        assertTrue(AikenMutationTest.identityProblems(found, List.of(listed.get(0), listed.get(0), listed.get(1))).contains(
                "identity listed twice: MapVotes purpose:CERTIFY check:allowed"));
        // The reviewed list itself: the four points, each with its row and a reason.
        assertEquals(java.util.Set.of("MapVotes purpose:CERTIFY check:allowed", "MapVotes purpose:PROPOSE purpose:propose",
                        "bigmap.get: if entry_present(e) { -> if True {", "bigmap.get_option_int: if entry_present(e) { -> if True {"),
                D10ListsM4.IDENTITIES.stream().map(D10ListsM4.Identity::point).collect(java.util.stream.Collectors.toSet()));
        for (var i : D10ListsM4.IDENTITIES) {
            assertFalse(i.reason().isBlank(), i.point());
            if (i.row().equals("bigmap.ak")) assertFalse(i.contracts().contains("Shop"), "Shop imports no BigMap: " + i.point());
        }
    }
}
