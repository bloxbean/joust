package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.julclang.state.toolchain.FourWay.rec;
import static org.junit.jupiter.api.Assertions.*;

/**
 * ADR-0026 r28 (decision 5 on M4b's refusals): two contracts named {@code Counter} in two packages of one build. The
 * toolchain's JuLC build ({@link Toolchain#build}) builds both; the Aiken backend refused the second ("two contracts of this
 * build have the Aiken validator name counter"), its validator module being the module path's last segment
 * ({@code validators/counter.ak}). The validator module is now derived from the qualified path
 * ({@code validators/org/julclang/state/fuzz/a/counter/script.ak}), so the toolchain's Aiken build builds both too, in one
 * Aiken project, and every leg of each agrees. (One javac compilation with JuLC's processor refuses two validators of one
 * simple name itself, as JuLC writes each script under its simple name too: the Gradle-path legs compile each Counter on
 * its own, {@link GeneratedContracts#build(JscGen.Plan, String)}.)
 */
class AikenSameNameContractsFourWayTest {

    static final String A = "org.julclang.state.fuzz.a", B = "org.julclang.state.fuzz.b";
    static final byte[] OWNER = fill(0x0A), OTHER = fill(0xB1);
    static final BigInteger T0 = BigInteger.valueOf(1_800_000_000_000L);

    static String counter(String pkg, int step) {
        return """
                jsc 1
                package %s

                contract Counter {
                  state { owner: Key, n: Int }

                  init() {
                    return { owner: caller, n: 0 }
                  }

                  action bump() only owner {
                    require(n < 10, "at most ten")
                    return { ...state, n: n + %d }
                  }
                }
                """.formatted(pkg, step);
    }

    static byte[] fill(int b) {
        byte[] x = new byte[28];
        Arrays.fill(x, (byte) b);
        return x;
    }

    static org.julclang.state.dsl.v2.Interpreter.Tx at(byte[] caller) {
        return FourWay.tx(caller, 0, 0, T0, T0.add(BigInteger.valueOf(120_000)));
    }

    static Rec state(long n) {
        return rec("State", Bytes.of(OWNER), BigInteger.valueOf(n));
    }

    @Test
    void twoCountersInTwoPackages_buildInOneBuild_andEveryLegOfEachAgrees() throws Exception {
        var files = new LinkedHashMap<String, String>();
        String a = A.replace('.', '/') + "/Counter.jsc", b = B.replace('.', '/') + "/Counter.jsc";
        files.put(a, counter(A, 1));
        files.put(b, counter(B, 3));
        var scripts = new ArrayList<String>();
        for (String[] c : new String[][]{{A, a, "1"}, {B, b, "3"}}) {
            var plan = new JscGen.Plan("Counter", files, c[1], null, List.of(), List.of("two contracts of one name"),
                    Map.of("init", "init", "bump", "action"));
            var built = GeneratedContracts.build(plan, c[0]);
            if (AikenTestCompiler.find() == null) return;   // no pinned compiler, not required: the four legs only
            String program = built.aikenProgram();
            assertNotNull(program, "the Aiken backend builds " + c[0] + ".Counter beside the other Counter");
            FourWay legs = built.legs();
            var outcomes = new ArrayList<String>();
            outcomes.add(legs.check("init", null, List.of(), at(OWNER), OWNER));
            for (long n : List.of(0L, 9L, 10L)) {
                outcomes.add(legs.check("bump", state(n), List.of(), at(OWNER), OWNER));
                outcomes.add(legs.check("bump", state(n), List.of(), at(OTHER), OTHER));
            }
            long step = Long.parseLong(c[2]);
            assertTrue(outcomes.get(1).startsWith("ok:") && outcomes.get(1).contains(String.valueOf(step)), c[0] + ": " + outcomes);
            assertEquals("refused", outcomes.get(2), "only the owner: " + outcomes);
            assertEquals("refused", outcomes.get(5), "at most ten: " + outcomes);
            int[] tally = AikenLeg.BY_PROGRAM.get(program);
            assertNotNull(tally, "the Aiken validator ran");
            assertTrue(tally[0] > 0 && tally[1] > 0 && tally[2] > 0, "contexts " + tally[0] + ", accepted " + tally[1] + ", refused " + tally[2]);
            scripts.add(program);
            System.out.println("[aiken same name] " + c[0] + ".Counter " + program + ": " + tally[0] + " contexts on both validators ("
                    + tally[1] + " accepted, " + tally[2] + " refused)");
        }
        assertEquals(2, scripts.size());
        assertNotEquals(scripts.get(0), scripts.get(1));
        assertEquals(List.of(), AikenLeg.MISMATCHES, "an Aiken validator disagrees with its JuLC validator");
    }
}
