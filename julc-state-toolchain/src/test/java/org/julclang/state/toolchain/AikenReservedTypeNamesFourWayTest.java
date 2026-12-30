package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Opt;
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
 * ADR-0026 r27 (the coordinator's decision on reserved type names): a contract whose records, enum and variants have names
 * the generated Aiken keeps for itself ({@code Input}, {@code Ordering}, {@code Less}, {@code Equal}, {@code Greater},
 * {@code Pointer}) builds on both backends, and every leg agrees. The Aiken backend writes them with {@code __}
 * ({@code Input__}); only the names change, never the data (I1 pairs the names by the same rule, in the processor). They
 * appear in the state, the redeemer, a list, an option, an equality, a match and a construction.
 * <p>
 * Built as the five-way fuzz test builds its programs ({@link GeneratedContracts#build}): the toolchain, javac with both
 * processors, the four legs, and the Aiken leg from the toolchain's two phases ({@link AikenLeg#attachGenerated}).
 */
class AikenReservedTypeNamesFourWayTest {

    static final String DIR = JscGen.PKG.replace('.', '/') + "/";
    static final byte[] OWNER = fill(0x0A), OTHER = fill(0xB1);
    static final BigInteger T0 = BigInteger.valueOf(1_800_000_000_000L);

    static final String CONTRACT = """
            jsc 1
            package org.julclang.state.fuzz

            type Input = { n: Int, tag: Bytes }
            enum Ordering { Less, Equal, Greater { by: Int } }
            type Pointer = { side: Ordering, items: List<Input> }

            contract Reserved {
              state { owner: Key, p: Pointer, latest: Option<Input> }

              init() {
                return { owner: caller, p: Pointer { side: Equal, items: [] }, latest: None }
              }

              action push(i: Input) only owner {
                require(i.n >= 0, "a negative input")
                return { ...state, p: Pointer { side: i.n > 5 ? Greater { by: i.n - 5 } : i.n == 5 ? Equal : Less, items: [i, ...p.items] }, latest: Some(i) }
              }

              action order(o: Ordering) only owner {
                require(o != p.side, "the same ordering")
                const step = match o { Less => 0, Equal => 0, Greater { by } => by }
                return { ...state, p: Pointer { side: o, items: p.items }, latest: step > 9 ? None : latest }
              }
            }
            """;

    static byte[] fill(int b) {
        byte[] x = new byte[28];
        Arrays.fill(x, (byte) b);
        return x;
    }

    static org.julclang.state.dsl.v2.Interpreter.Tx at(byte[] caller) {
        return FourWay.tx(caller, 0, 0, T0, T0.add(BigInteger.valueOf(120_000)));
    }

    static Rec input(long n, int tag) {
        return rec("Input", BigInteger.valueOf(n), Bytes.of(new byte[]{(byte) tag}));
    }

    static Rec state(Rec at, List<Object> items, Object last) {
        return rec("State", b(OWNER), rec("Pointer", at, items), last);
    }

    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void reservedTypeNames_buildOnBothBackends_andEveryLegAgrees(boolean traces) throws Exception {
        assumeTrue(AikenTestCompiler.find() != null, "no pinned Aiken compiler (a failure under joust.aiken.required)");
        Map<String, String> options = traces ? Map.of("joust.traces", "true") : Map.of();
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "Reserved.jsc", CONTRACT);
        var plan = new JscGen.Plan("Reserved", files, DIR + "Reserved.jsc", null, List.of(), List.of("reserved type names"),
                Map.of("init", "init", "push", "action", "order", "action"));
        var built = GeneratedContracts.build(plan, JscGen.PKG, options);
        String program = built.aikenProgram();
        assertNotNull(program, "the Aiken gate admits reserved type names");
        FourWay legs = built.legs();
        var outcomes = new ArrayList<String>();
        AikenLeg.record(legs);
        outcomes.add(legs.check("init", null, List.of(), at(OWNER), OWNER));
        List<Rec> orderings = List.of(rec("Less"), rec("Equal"), rec("Greater", BigInteger.ONE), rec("Greater", BigInteger.TEN));
        List<Object> none = List.of(), some = List.of(input(3, 1), input(9, 2));
        for (Rec o : orderings) {
            for (List<Object> items : List.of(none, some)) {
                Rec s = state(o, items, items.isEmpty() ? Opt.NONE : Opt.some(items.get(0)));
                for (long n : List.of(-1L, 4L, 5L, 12L)) outcomes.add(legs.check("push", s, List.of(input(n, 7)), at(OWNER), OWNER));
                outcomes.add(legs.check("push", s, List.of(input(1, 7)), at(OTHER), OTHER));
                for (Rec next : orderings) outcomes.add(legs.check("order", s, List.of(next), at(OWNER), OWNER));
            }
        }
        // #262 C310: every context's whole trace list equal on both validators.
        try {
            AikenActionlessFourWayTest.sameTraces("Reserved", legs, AikenLeg.SEEN.get(legs));
        } finally {
            AikenLeg.SEEN.remove(legs);
        }
        assertTrue(outcomes.get(0).startsWith("ok:"), outcomes.toString());
        assertTrue(outcomes.stream().anyMatch(o -> o.equals("refused")) && outcomes.stream().filter(o -> o.startsWith("ok:")).count() > 20,
                outcomes.toString());
        int[] tally = AikenLeg.BY_PROGRAM.get(program);
        assertNotNull(tally, "the Aiken validator ran");
        assertTrue(tally[0] > 0 && tally[1] > 0 && tally[2] > 0, "contexts " + tally[0] + ", accepted " + tally[1] + ", refused " + tally[2]);
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        System.out.println("[aiken reserved] " + program + ": " + tally[0] + " contexts on both validators (" + tally[1] + " accepted, "
                + tally[2] + " refused)");
    }
}
