package org.julclang.state.dsl.v2;

import org.julclang.state.dsl.JscException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 r28 (decision 2 on M4b's refusals): the Aiken backend's shape limits are measured compiler limits of Aiken
 * v1.1.23 (AikenEmitter's MAX_DEPTH, MAX_GROUPING, MAX_STATEMENTS, MAX_BRANCHES; the measurements and their probes are on
 * each constant, the probes in JscV2AikenCompileTest#theLargestProgramsTheGateAllowsCompileAndRun, and the fail-closed
 * refusals at build time, naming the limit, in JscV2AikenGateTest). No examples/dsl contract comes within half of any of
 * them: each contract's peak over its generated functions, per limit, is below half the limit.
 * <p>
 * #262 C312: the corpus's peaks are pinned as the measured evidence (r28): nesting depth 11 (Branches), grouping 4
 * (Guardrail), statements 34 (Coins), branches 12 (Branches); relative to the limits 8.6%, 33.3%, 13.6% and 6.0%. A
 * change to any of them fails here and is a change to that evidence (update the PR's table and this pin together). The
 * compiler side is JscV2AikenCompileTest's: the programs at the limits compile and run (every build), and the opt-in
 * probe of the measured compile points ({@code -Djoust.aiken.shapeProbe=true}).
 */
class JscV2AikenShapeMarginTest {

    @Test
    void noExampleComesWithinHalfOfAnyShapeLimit() {
        var files = Examples.files();
        var modules = JscModules.of(files);
        int[] limits = {AikenEmitter.MAX_DEPTH, AikenEmitter.MAX_GROUPING, AikenEmitter.MAX_STATEMENTS, AikenEmitter.MAX_BRANCHES};
        String[] what = {"nesting depth", "grouping parentheses", "statements in one function", "branches in one function"};
        int[] worst = new int[4];
        String[] worstOf = new String[4];
        var near = new ArrayList<String>();
        int contracts = 0;
        for (var f : files.entrySet()) {
            String id = f.getKey(), name = id.substring(id.lastIndexOf('/') + 1);
            Ir.Program p;
            try {
                p = JscV2.check(f.getValue(), name, id, modules, JavaLibraries.NONE, null);
                if (p.library()) continue;
                AikenGate.check(p, f.getValue(), id, modules);
            } catch (JscException refused) {
                // Guarded (java:, JSC1402) and StdMath (expMod, JSC1400): refused for what they use, not their shape.
                assertTrue(List.of("Guarded.jsc", "StdMath.jsc").contains(name), name + ": " + refused.format(name));
                continue;
            }
            int[] peaks = AikenEmitter.shape(p);
            contracts++;
            for (int i = 0; i < 4; i++) {
                if (peaks[i] > worst[i]) {
                    worst[i] = peaks[i];
                    worstOf[i] = name;
                }
                if (2 * peaks[i] >= limits[i]) near.add(name + ": " + what[i] + " " + peaks[i] + " of " + limits[i]);
            }
        }
        for (int i = 0; i < 4; i++) {
            System.out.println("[aiken shape] " + what[i] + ": limit " + limits[i] + ", the corpus's peak " + worst[i] + " (" + worstOf[i] + ")");
        }
        System.out.println("[aiken shape] " + contracts + " contracts measured");
        assertTrue(contracts >= 65, "contracts measured (AikenDslCorpusTest's golden set): " + contracts);
        assertEquals(List.of(), near, "an example within half of a shape limit");
        assertArrayEquals(new int[]{11, 4, 34, 12}, worst, "the corpus's pinned peaks (depth, grouping, statements, branches)");
        assertArrayEquals(new String[]{"Branches.jsc", "Guardrail.jsc", "Coins.jsc", "Branches.jsc"}, worstOf, "where each peak is");
    }
}
