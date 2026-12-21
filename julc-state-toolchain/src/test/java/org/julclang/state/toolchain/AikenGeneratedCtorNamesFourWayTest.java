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

    @Test
    void typesNamedLikeGeneratedRedeemerConstructors_buildOnBothBackends_andEveryLegAgrees() throws Exception {
        var files = new LinkedHashMap<String, String>();
        files.put(DIR + "Names.jsc", CONTRACT);
        var plan = new JscGen.Plan("Names", files, DIR + "Names.jsc", null, List.of(), List.of("types named like redeemer constructors"),
                Map.of("init", "init", "bump", "action", "open", "ownedInit", "deposit", "ownedAction"));
        var built = GeneratedContracts.build(plan);
        if (AikenTestCompiler.find() == null) return;   // no pinned compiler, not required: the four legs only
        String program = built.aikenProgram();
        assertNotNull(program, "the Aiken backend builds the program and its leg is attached");
        FourWay legs = built.legs();
        var outcomes = new ArrayList<String>();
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
        assertTrue(outcomes.get(0).startsWith("ok:"), outcomes.toString());
        assertTrue(outcomes.stream().filter(o -> o.startsWith("ok:")).count() >= 8 && outcomes.contains("refused"), outcomes.toString());
        int[] tally = AikenLeg.BY_PROGRAM.get(program);
        assertNotNull(tally, "the Aiken validator ran");
        assertTrue(tally[0] > 0 && tally[1] > 0 && tally[2] > 0, "contexts " + tally[0] + ", accepted " + tally[1] + ", refused " + tally[2]);
        assertEquals(List.of(), AikenLeg.MISMATCHES, "the Aiken validator disagrees with the JuLC validator");
        System.out.println("[aiken generated names] " + program + ": " + tally[0] + " contexts on both validators (" + tally[1]
                + " accepted, " + tally[2] + " refused); outcomes " + outcomes);
    }
}
