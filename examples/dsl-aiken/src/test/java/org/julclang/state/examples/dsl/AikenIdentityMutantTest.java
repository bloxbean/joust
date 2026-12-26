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
        // The framework's own mutants of the contract (this also records the validator's blueprint title for build()).
        var real = AikenMutationTest.enumerate(List.of(c)).stream()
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

    private static Map<String, String> realSilent(AikenCompiler cc, Mutant real) throws Exception {
        return AikenMutationTest.build(cc, real, "silent");
    }
}
