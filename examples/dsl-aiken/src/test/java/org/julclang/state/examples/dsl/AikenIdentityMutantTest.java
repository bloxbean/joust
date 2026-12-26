package org.julclang.state.examples.dsl;

import org.julclang.state.aiken.AikenCompiler;
import org.julclang.state.examples.dsl.AikenMutationTest.Kind;
import org.julclang.state.examples.dsl.AikenMutationTest.Mutant;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * #262 r12 (the coordinator's ruling 1): the mutation framework skips an identity mutant (its compiled script byte-identical
 * to the unmutated one, in the run's build and at the default trace level) and still counts a mutant that changes the script.
 * Both are built by the real compiler on the kept project, as a mutation run builds them.
 */
class AikenIdentityMutantTest {

    @Test
    void anIdentityMutantIsSkipped_andAMutantThatChangesTheScriptIsCounted() throws Exception {
        AikenCompiler cc = AikenCompiler.locate(Path.of(AikenLegs.prop("joust.aiken.compiler")));
        String c = AikenParityTest.CONTRACTS.get(0);
        // The framework's own mutants of the contract (this also records the validator's blueprint title for build()), from
        // the run's own enumeration (#262 r14: over the run's contracts, never fewer; in the M2 run an M2 support module no
        // single contract uses fails the enumeration).
        var all = AikenMutationTest.runContracts();
        assertTrue(all.contains(c), c + " is one of the run's contracts " + all);
        var real = AikenMutationTest.enumerate(all).stream()
                .filter(m -> m.kind() == Kind.CONJUNCT && m.contracts().equals(List.of(c))).findFirst().orElseThrow();
        String file = AikenParityTest.validatorPath(c);
        String text = Files.readString(AikenMutationTest.PROJECT.resolve(file));
        // A change of the source that changes no script: a comment.
        var identity = new Mutant(Kind.CONJUNCT, c + " identity (a comment only)", file, text + "\n// #262 r12: no script change\n", List.of(c), null);
        var unmutated = new Mutant(Kind.SUPPORT, "baseline", file, null, List.of(c), null, Map.of());
        var baseCompact = AikenMutationTest.build(cc, unmutated);
        var baseSilent = AikenMutationTest.build(cc, unmutated, "silent");

        var identityScripts = AikenMutationTest.build(cc, identity);
        String line = AikenMutationTest.identityOf(cc, identity, identityScripts, baseCompact, baseSilent);
        assertNotNull(line, "a comment-only mutant is an identity");
        String h = AikenMutationTest.scriptHash(baseCompact.get(c)), hs = AikenMutationTest.scriptHash(baseSilent.get(c));
        assertEquals(AikenMutationTest.IDENTITY_PREFIX + h + ": " + c + " " + identity.id() + "\t" + c + " compact " + h + " unmutated " + h
                + " silent " + hs + " unmutated " + hs, line);

        var realScripts = AikenMutationTest.build(cc, real);
        assertNotEquals(baseCompact.get(c), realScripts.get(c), real.id() + " changes the script");
        assertNull(AikenMutationTest.identityOf(cc, real, realScripts, baseCompact, baseSilent), real.id() + " is a mutant");

        // A group is never an identity (its members' confirmations are its evidence), even over identical scripts.
        var group = new Mutant(Kind.GROUP, "group g", file, text, List.of(c), null, Map.of(file, text), Map.of());
        assertNull(AikenMutationTest.identityOf(cc, group, baseCompact, baseCompact, baseSilent));
        // Identical in the run's build but not at the default level: a mutant (both builds must agree).
        assertNull(AikenMutationTest.identityLine(c, identity.id(), List.of(c), baseCompact, baseCompact, realSilent(cc, real), baseSilent));

        // Counted: the rows (and so the run's totals) take the mutant and leave the identity out.
        var rows = AikenMutationTest.m4Rows(List.of(identity, real).stream().filter(m -> !m.id().equals(identity.id())).toList(),
                Set.of(real.id()), Set.of(), Set.of(), List.of(), Set.of());
        assertTrue(rows.stream().anyMatch(r -> r.startsWith("[aiken mutants] M4 row " + c + ": 1 mutants, 1 killed")), "the mutant counts in its row: " + rows);
    }

    /**
     * #262 r14: an enumeration starts from nothing. r12's test above enumerated one contract before AikenMutationTest's M1
     * run, in the same test-task JVM; the adapter checks that contract does not reach stayed in the static UNREACHED, so the
     * M1 run failed on checks its own contracts reach (CI's "M1 mutants only" step). What the support-library enumeration
     * records (UNREACHED, the pinned M3-only records, the cited M4 mutants seen) is now each enumeration's alone: an
     * enumeration over the run's contracts records the same after a narrower one (the M1 run: one contract; any run: the
     * records a narrower one would leave, put there directly) as on its own.
     */
    @Test
    void anEnumerationOverFewerContracts_leavesNothingForTheNext() {
        var all = AikenMutationTest.runContracts();
        AikenMutationTest.enumerate(all);
        var unreached = Set.copyOf(AikenMutationTest.UNREACHED);
        var seen = Set.copyOf(AikenMutationTest.M3_ONLY_SEEN);
        var reached = Map.copyOf(AikenMutationTest.M3_ONLY_REACHED);
        var callers = Map.copyOf(AikenMutationTest.M3_ONLY_CALLERS);
        var literalFalse = Map.copyOf(AikenMutationTest.LITERAL_FALSE_ONLY);
        var cited = Set.copyOf(AikenMutationTest.M4_CITED_SEEN);
        if (!AikenMutationTest.M2) {
            // The M1 run's case: one contract reaches fewer adapter checks than the run's contracts. (In the M2 run one
            // contract uses no M2 support module, which the enumeration refuses.)
            AikenMutationTest.enumerate(List.of(AikenParityTest.CONTRACTS.get(0)));
            assertTrue(AikenMutationTest.UNREACHED.containsAll(unreached) && AikenMutationTest.UNREACHED.size() > unreached.size(),
                    "one contract reaches fewer adapter checks than the run's contracts (the case this pins)");
        }
        AikenMutationTest.UNREACHED.add("bytes.left_over: a check a narrower enumeration did not reach");
        AikenMutationTest.M3_ONLY_SEEN.add("instance.left_over: a pin");
        AikenMutationTest.M3_ONLY_REACHED.put("instance.left_over: a pin", "called by [Nowhere]");
        AikenMutationTest.M3_ONLY_CALLERS.put("instance.left_over: a pin", Set.of("Nowhere"));
        AikenMutationTest.LITERAL_FALSE_ONLY.put("instance.left_over: a pin", List.of("Nowhere"));
        AikenMutationTest.M4_CITED_SEEN.add("bytes.left_over: a cited mutant");
        AikenMutationTest.enumerate(all);
        assertEquals(unreached, AikenMutationTest.UNREACHED, "UNREACHED after a narrower enumeration");
        assertEquals(seen, AikenMutationTest.M3_ONLY_SEEN, "M3_ONLY_SEEN after a narrower enumeration");
        assertEquals(reached, AikenMutationTest.M3_ONLY_REACHED, "M3_ONLY_REACHED after a narrower enumeration");
        assertEquals(callers, AikenMutationTest.M3_ONLY_CALLERS, "M3_ONLY_CALLERS after a narrower enumeration");
        assertEquals(literalFalse, AikenMutationTest.LITERAL_FALSE_ONLY, "LITERAL_FALSE_ONLY after a narrower enumeration");
        assertEquals(cited, AikenMutationTest.M4_CITED_SEEN, "M4_CITED_SEEN after a narrower enumeration");
    }

    private static Map<String, String> realSilent(AikenCompiler cc, Mutant real) throws Exception {
        return AikenMutationTest.build(cc, real, "silent");
    }
}
