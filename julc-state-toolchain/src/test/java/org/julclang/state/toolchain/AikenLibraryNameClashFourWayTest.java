package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.julclang.state.toolchain.FourWay.b;
import static org.julclang.state.toolchain.FourWay.rec;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 r27 (F44; the coordinator's decision on F45): a {@code .jsc} library fn named like one of the importer's
 * methods builds on both backends, and every leg agrees on it. JuLC builds the two as members of two classes
 * ({@code Clash.bump}, {@code Ticker.bump}). The Aiken backend writes the library fn under its fqcn-derived name
 * ({@code lib__org_julclang_state_fuzz__clash__bump}), so it never meets the method. A library local named like a
 * method of the importer ({@code advance}) keeps its name.
 * <p>
 * The program is built as the five-way fuzz test builds its programs ({@link GeneratedContracts#build}): the toolchain,
 * javac with both processors (I1: the same JuLC script), the four legs, and the Aiken leg from the toolchain's two
 * phases ({@link AikenLeg#attachGenerated}), which evaluates the Aiken validator on every context the JuLC validator
 * evaluates and fails on a different verdict.
 */
class AikenLibraryNameClashFourWayTest {

    static final String DIR = JscGen.PKG.replace('.', '/') + "/";
    static final byte[] OWNER = fill(0x0A), OTHER = fill(0xB1);

    static final String LIBRARY = """
            jsc 1
            library org.julclang.state.fuzz

            // Named like Ticker's action bump: a static method of the class Clash for JuLC.
            fn bump(n: Int): Int = n + 1

            // Its parameter is named like Ticker's action advance.
            fn settle(n: Int, advance: Int): Int {
              require(advance >= -5, "a step of at least -5")
              n * 2 + advance
            }
            """;

    static final String CONTRACT = """
            jsc 1
            package org.julclang.state.fuzz

            import { bump, settle } from "./clash.jsc"

            contract Ticker {
              state { owner: Key, n: Int }

              init() {
                return { owner: caller, n: 0 }
              }

              action bump() only owner {
                require(bump(n) <= 3, "at most three")
                return { ...state, n: bump(n) }
              }

              action advance(by: Int) only owner {
                return { ...state, n: settle(n, by) }
              }
            }
            """;

    static byte[] fill(int b) {
        byte[] x = new byte[28];
        Arrays.fill(x, (byte) b);
        return x;
    }

    static final BigInteger T0 = BigInteger.valueOf(1_800_000_000_000L);

    static org.julclang.state.dsl.v2.Interpreter.Tx at(byte[] caller) {
        return FourWay.tx(caller, 0, 0, T0, T0.add(BigInteger.valueOf(120_000)));
    }

    static Rec state(long n) {
        return rec("State", b(OWNER), BigInteger.valueOf(n));
    }

    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void aLibraryFnNamedLikeAMethod_buildsOnBothBackends_andEveryLegAgrees(boolean traces) throws Exception {
        assumeTrue(AikenTestCompiler.find() != null, "no pinned Aiken compiler (a failure under joust.aiken.required)");
        Map<String, String> options = traces ? Map.of("joust.traces", "true") : Map.of();
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "clash.jsc", LIBRARY);
        files.put(DIR + "Ticker.jsc", CONTRACT);
        var plan = new JscGen.Plan("Ticker", files, DIR + "Ticker.jsc", null, List.of(), List.of("a library fn named like a method"),
                Map.of("init", "init", "bump", "action", "advance", "action"));
        var built = GeneratedContracts.build(plan, JscGen.PKG, options);
        String program = built.aikenProgram();
        assertNotNull(program, "the Aiken gate admits the program and the Aiken leg is attached");
        var legs = built.legs();
        var outcomes = new ArrayList<String>();
        AikenLeg.record(legs);
        outcomes.add(legs.check("init", null, List.of(), at(OWNER), OWNER));
        for (long n : List.of(0L, 2L, 3L, 9L)) {
            outcomes.add(legs.check("bump", state(n), List.of(), at(OWNER), OWNER));
            outcomes.add(legs.check("bump", state(n), List.of(), at(OTHER), OTHER));
            for (long by : List.of(-6L, -5L, 0L, 7L)) outcomes.add(legs.check("advance", state(n), List.of(BigInteger.valueOf(by)), at(OWNER), OWNER));
        }
        // #262 C310: every context's whole trace list equal on both validators.
        try {
            AikenActionlessFourWayTest.sameTraces("Ticker", legs, AikenLeg.SEEN.get(legs));
        } finally {
            AikenLeg.SEEN.remove(legs);
        }
        // By hand: the method bump calls the library's bump (n + 1, at most three), never itself; settle is n * 2 + step.
        assertTrue(outcomes.get(1).startsWith("ok:"), outcomes.toString());
        // Per n: bump by the owner, bump by another, then the four steps (0 is init).
        assertEquals("refused", outcomes.get(2), "only the owner: " + outcomes);
        assertEquals("refused", outcomes.get(13), "bump from 3 would be four: " + outcomes);
        assertEquals("refused", outcomes.get(3), "a step of -6 is refused by the library's require: " + outcomes);
        int[] tally = AikenLeg.BY_PROGRAM.get(program);
        assertNotNull(tally, "the Aiken validator ran");
        assertTrue(tally[0] > 0 && tally[1] > 0 && tally[2] > 0, "contexts " + tally[0] + ", accepted " + tally[1] + ", refused " + tally[2]);
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        System.out.println("[aiken clash] " + program + ": " + tally[0] + " contexts on both validators (" + tally[1] + " accepted, "
                + tally[2] + " refused by both)");
    }
}
