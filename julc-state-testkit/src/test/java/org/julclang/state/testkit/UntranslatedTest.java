package org.julclang.state.testkit;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #234 review r11 C180, C185: the gate on contexts a leg skipped because the retargeting refused them. */
class UntranslatedTest {
    static final Untranslated.Skip ONE = new Untranslated.Skip("Branches", "BranchesTest#spend", "spend Branches.take", 7,
            "not retargeted: malformed: a credential of another shape");

    /** C180: a single skip among otherwise sufficient coverage fails the gate (the expected list is empty). */
    @Test
    void aSingleSkip_failsTheGate_whateverTheRestCovers() {
        var u = new Untranslated();
        u.add(ONE);
        var problems = Untranslated.problems(u.all(), List.of());
        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("BranchesTest#spend") && problems.get(0).contains("run 7"), problems.get(0));
        assertEquals(List.of(), Untranslated.problems(List.of(), List.of()));
    }

    /** C185: every occurrence is kept (two equal skips are two), and an expected entry covers exactly one; a stale one fails. */
    @Test
    void occurrencesAreCounted_andTheExpectedListIsExact() {
        var u = new Untranslated();
        u.add(ONE);
        u.add(new Untranslated.Skip(ONE.contract(), ONE.test(), ONE.call(), 8, ONE.reason()));
        assertEquals(2, u.size());
        assertEquals(1, Untranslated.problems(u.all(), List.of(ONE.stable())).size(), "one expected entry covers one occurrence");
        assertEquals(List.of(), Untranslated.problems(u.all(), List.of(ONE.stable(), ONE.stable())));
        assertEquals(1, Untranslated.problems(List.of(), List.of(ONE.stable())).size(), "a stale expected entry fails");
    }
}
