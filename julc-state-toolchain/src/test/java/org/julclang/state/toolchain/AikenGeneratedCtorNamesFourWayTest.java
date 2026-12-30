package org.julclang.state.toolchain;

import org.julclang.state.dsl.v2.Interpreter.Bytes;
import org.julclang.state.dsl.v2.Interpreter.Rec;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.julclang.state.toolchain.FourWay.rec;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ADR-0026 r28 (the coordinator's decision 4 on M4b's refusals): declared types named like the redeemer constructors the
 * processor's Aiken validator generates ({@code Call<Variant>} for an action, {@code Init<Variant>} for an owned init)
 * build on both backends, and every leg agrees. Before, the Aiken backend refused them (JSC1400, "the Aiken redeemer
 * constructor CallBump of bump collides with a type of Names"); JuLC builds them, its redeemer variants being
 * {@code Bump} and {@code Open}. The Aiken backend now writes the declared types {@code CallBump__}, {@code InitOpen__} and
 * the variant {@code CallDeposit__} (AikenNames.own; the processor's I1 derives the same names,
 * AikenBindingReader.generatedCtors).
 */
class AikenGeneratedCtorNamesFourWayTest {

    static final String DIR = JscGen.PKG.replace('.', '/') + "/";
    static final byte[] ADMIN = fill(0xAD), ANN = fill(0xA1), EVE = fill(0xEE);
    static final BigInteger T0 = BigInteger.valueOf(1_800_000_000_000L);
    static final long ADA = 1_000_000L;

    static final String CONTRACT = """
            jsc 1
            package org.julclang.state.fuzz

            type CallBump = { by: Int }
            type InitOpen = { first: Int }
            enum Kind { CallDeposit, Plain }

            contract Names {
              state { admin: Key, n: Int, lastKind: Kind }

              owned Account { owner: Key, saved: Int, note: InitOpen }

              init() {
                return { admin: caller, n: 0, lastKind: Plain }
              }

              action bump(c: CallBump, k: Kind) only admin {
                require(c.by > 0, "a positive step")
                return { ...state, n: n + c.by, lastKind: k }
              }

              owned init Account.open(first: Int) {
                require(first >= 0, "a first note of at least 0")
                return { owner: caller, saved: 0, note: InitOpen { first } }
              }

              owned action Account.deposit(k: Kind) only owner {
                const add = match k { CallDeposit => 2, Plain => 1 }
                return { ...state, saved: saved + add }
              }

              // The escape hatch every owned type needs (ADR-0003 r2).
              owned destroy Account.close() only owner {
                pay(owner, balance)
              }
            }
            """;

    static byte[] fill(int b) {
        byte[] x = new byte[28];
        Arrays.fill(x, (byte) b);
        return x;
    }

    static org.julclang.state.dsl.v2.Interpreter.Tx at(byte[] caller, long received, long balance) {
        return FourWay.tx(caller, received, balance, T0, T0.add(BigInteger.valueOf(120_000)));
    }

    static Rec names(long n, Rec kind) {
        return rec("State", Bytes.of(ADMIN), BigInteger.valueOf(n), kind);
    }

    static Rec account(byte[] owner, long saved, long first) {
        return rec("Account", Bytes.of(owner), BigInteger.valueOf(saved), rec("InitOpen", BigInteger.valueOf(first)));
    }

    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void typesNamedLikeGeneratedRedeemerConstructors_buildOnBothBackends_andEveryLegAgrees(boolean traces) throws Exception {
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "Names.jsc", CONTRACT);
        var plan = new JscGen.Plan("Names", files, DIR + "Names.jsc", null, List.of(), List.of("types named like redeemer constructors"),
                Map.of("init", "init", "bump", "action", "open", "ownedInit", "deposit", "ownedAction"));
        var built = GeneratedContracts.build(plan, JscGen.PKG, traces ? Map.of("joust.traces", "true") : Map.of());
        // #262 C310: reported as skipped without the compiler (a failure under joust.aiken.required), never a silent pass.
        assumeTrue(AikenTestCompiler.find() != null, "the pinned Aiken compiler");
        String program = built.aikenProgram();
        assertNotNull(program, "the Aiken backend builds the program and its leg is attached");
        FourWay legs = built.legs();
        AikenLeg.record(legs);
        var outcomes = new ArrayList<String>();
        try {
        outcomes.add(legs.check("init", null, List.of(), at(ADMIN, 0, 0), ADMIN));
        Rec callDeposit = rec("CallDeposit"), plain = rec("Plain");
        for (Rec kind : List.of(callDeposit, plain)) {
            Rec s = names(3, kind);
            for (long by : List.of(-1L, 0L, 1L, 7L)) {
                outcomes.add(legs.check("bump", s, List.of(rec("CallBump", BigInteger.valueOf(by)), kind == plain ? callDeposit : plain),
                        at(ADMIN, 0, 0), ADMIN));
            }
            outcomes.add(legs.check("bump", s, List.of(rec("CallBump", BigInteger.ONE), plain), at(EVE, 0, 0), EVE));
        }
        legs.defaultShared = names(3, plain);   // the instance an owned call reads (ADR-0003)
        for (long first : List.of(0L, 5L)) outcomes.add(legs.check("open", null, List.of(BigInteger.valueOf(first)), at(ANN, 0, 0), ANN));
        outcomes.add(legs.check("open", null, List.of(BigInteger.valueOf(-1)), at(ANN, 0, 0), ANN, account(ANN, 0, -1)));
        for (Rec kind : List.of(callDeposit, plain)) {
            outcomes.add(legs.check("deposit", account(ANN, 4, 5), List.of(kind), at(ANN, 0, 10 * ADA), ANN));
            outcomes.add(legs.check("deposit", account(ANN, 4, 5), List.of(kind), at(EVE, 0, 10 * ADA), EVE));
        }
            AikenActionlessFourWayTest.sameTraces("Names", legs, AikenLeg.SEEN.get(legs));
        } finally {
            AikenLeg.SEEN.remove(legs);
        }
        assertTrue(outcomes.get(0).startsWith("ok:"), outcomes.toString());
        assertTrue(outcomes.stream().filter(o -> o.startsWith("ok:")).count() >= 8 && outcomes.contains("refused"), outcomes.toString());
        int[] tally = AikenLeg.BY_PROGRAM.get(program);
        assertNotNull(tally, "the Aiken validator ran");
        assertTrue(tally[0] > 0 && tally[1] > 0 && tally[2] > 0, "contexts " + tally[0] + ", accepted " + tally[1] + ", refused " + tally[2]);
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        System.out.println("[aiken generated names, " + (traces ? "traced" : "default") + "] " + program + ": " + tally[0] + " contexts on both validators (" + tally[1]
                + " accepted, " + tally[2] + " refused); outcomes " + outcomes);
    }

    /**
     * #262 C304: Jar with its batched {@code tip} renamed {@code callFoo} and {@code withdraw} renamed {@code fooIntent}.
     * JuLC has the distinct records {@code CallFoo}, {@code FooIntent} and {@code CallFooIntent}; the Aiken spend
     * constructor of {@code fooIntent} ({@code CallFooIntent}) and the intent constructor of {@code callFoo} were one name in
     * one module. The generated constructors now come from disjoint namespaces ({@code Call<V>}, {@code Init<V>},
     * {@code Intent_<V>}): it builds on both backends, and every leg agrees, the batched action run directly and as an
     * intent applied by a batch, in both builds.
     */
    @ParameterizedTest(name = "traces={0}")
    @ValueSource(booleans = {false, true})
    void jarWithCallFooAndFooIntent_buildsOnBothBackends_andEveryLegAgrees(boolean traces) throws Exception {
        String jar = java.nio.file.Files.readString(java.nio.file.Path.of("../examples/dsl/src/main/jsc/org/julclang/state/examples/dsl/Jar.jsc"))
                .replace("package org.julclang.state.examples.dsl", "package org.julclang.state.fuzz")
                .replace("action tip()", "action callFoo()").replace("action withdraw(", "action fooIntent(");
        assertTrue(jar.contains("action callFoo() payable batched") && jar.contains("action fooIntent(amount: Int)"), jar);
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "Jar.jsc", jar);
        var plan = new JscGen.Plan("Jar", files, DIR + "Jar.jsc", null, List.of(), List.of("callFoo beside fooIntent"),
                Map.of("init", "init", "callFoo", "action", "fooIntent", "action", "close", "destroy", "reached", "view"));
        var built = GeneratedContracts.build(plan, JscGen.PKG, traces ? Map.of("joust.traces", "true") : Map.of());
        assumeTrue(AikenTestCompiler.find() != null, "the pinned Aiken compiler");
        String program = built.aikenProgram();
        assertNotNull(program, "the Aiken backend builds the program and its leg is attached");
        FourWay legs = built.legs();
        AikenLeg.record(legs);
        var outcomes = new ArrayList<String>();
        try {
            outcomes.add(legs.check("init", null, List.of(BigInteger.valueOf(10 * ADA)), at(ADMIN, 0, 0), ADMIN));
            outcomes.add(legs.check("init", null, List.of(BigInteger.ZERO), at(ADMIN, 0, 0), ADMIN));
            for (long total : List.of(4L, 12L)) {
                Rec s = rec("State", Bytes.of(ADMIN), BigInteger.valueOf(10 * ADA), BigInteger.valueOf(total * ADA), BigInteger.TWO);
                for (long tip : List.of(1L, 3L)) outcomes.add(legs.check("callFoo", s, List.of(), at(ANN, tip * ADA, (total + tip) * ADA), ANN));
                outcomes.add(legs.check("callFoo", s, List.of(), at(ANN, ADA / 2, total * ADA + ADA / 2), ANN));
                for (long amount : List.of(1L, 2L, 3L, 0L)) {
                    outcomes.add(legs.check("fooIntent", s, List.of(BigInteger.valueOf(amount * ADA)), at(ADMIN, 0, total * ADA), ADMIN));
                }
                outcomes.add(legs.check("fooIntent", s, List.of(BigInteger.valueOf(ADA)), at(EVE, 0, total * ADA), EVE));
                outcomes.add(legs.check("close", s, List.of(), at(ADMIN, 0, total * ADA), ADMIN));
            }
            AikenActionlessFourWayTest.sameTraces("Jar", legs, AikenLeg.SEEN.get(legs));
        } finally {
            AikenLeg.SEEN.remove(legs);
        }
        assertTrue(outcomes.get(0).startsWith("ok:") && outcomes.get(1).equals("refused"), outcomes.toString());
        assertTrue(outcomes.stream().filter(o -> o.startsWith("ok:")).count() >= 6 && outcomes.contains("refused"), outcomes.toString());
        int[] tally = AikenLeg.BY_PROGRAM.get(program);
        assertNotNull(tally, "the Aiken validator ran");
        assertTrue(tally[1] > 0 && tally[2] > 0, "accepted " + tally[1] + ", refused " + tally[2]);
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        System.out.println("[aiken generated names, " + (traces ? "traced" : "default") + "] Jar (callFoo, fooIntent): " + tally[0]
                + " contexts on both validators (" + tally[1] + " accepted, " + tally[2] + " refused), every trace list equal; outcomes " + outcomes);
    }
}
