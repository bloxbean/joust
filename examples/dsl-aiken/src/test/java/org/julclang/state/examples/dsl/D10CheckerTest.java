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
 * a transition mutant breaking its contract-code mask) counts as its kind's kill.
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
}
