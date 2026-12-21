package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.ledger.OutputDatum;
import org.julclang.ledger.PubKeyHash;
import org.julclang.ledger.TxId;
import org.julclang.ledger.TxInInfo;
import org.julclang.ledger.TxOut;
import org.julclang.ledger.TxOutRef;
import org.julclang.ledger.Value;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.julclang.state.processor.AikenOperandOrderDifferentialTest.agree;

/**
 * Review r11 C34 in M3's shapes (the coordinator's check on #244): the operands of an owned method run in JuLC's order on
 * both backends, as AikenOperandOrderDifferentialTest (the template) runs them for instance actions and effects. Seats has
 * an owned action per operator, each operand a call that fails with its own key ({@code lhs}, {@code rhs}) on its own
 * field of the object, an owned action whose result's fields are such calls, and an owned destroy that pays (recipient,
 * amount). Each runs on the composed validators, traced and default: both operands pass, the left one fails, the right one
 * fails, both fail. Verdicts and traces agree on every row; with both failing the right operand's key is traced exactly
 * for bytes {@code >} and {@code >=} (JavaEmitter's {@code lessThan(b, a)}).
 */
class AikenOperandOrderM3DifferentialTest {

    /** An owned action of Seats: its name and the check (true when both operands pass). */
    record Op(String name, String check) {}

    static final List<Op> OPS = List.of(
            new Op("bgt", "lb(a, #02) > rb(b, #01)"),
            new Op("bge", "lb(a, #02) >= rb(b, #01)"),
            new Op("blt", "lb(a, #01) < rb(b, #02)"),
            new Op("ble", "lb(a, #01) <= rb(b, #02)"),
            new Op("igt", "li(a, 2) > ri(b, 1)"),
            new Op("ilt", "li(a, 1) < ri(b, 2)"),
            new Op("beq", "lb(a, #01) == rb(b, #01)"),
            new Op("both", "lo(a, true) && ro(b, true)"),
            new Op("add", "li(a, 2) + ri(b, 1) == 3"),
            new Op("call", "two(li(a, 1), ri(b, 2)) == 3"));

    static String seats() {
        var out = new StringBuilder("jsc 1\npackage t.m3order\n\n");
        for (String side : List.of("l", "r")) {
            String req = "  require(i >= 0, \"" + (side.equals("l") ? "lhs" : "rhs") + "\")\n";
            out.append("fn ").append(side).append("i(i: Int, v: Int): Int {\n").append(req).append("  v\n}\n");
            out.append("fn ").append(side).append("b(i: Int, v: Bytes): Bytes {\n").append(req).append("  v\n}\n");
            out.append("fn ").append(side).append("o(i: Int, v: Bool): Bool {\n").append(req).append("  v\n}\n");
            out.append("fn ").append(side).append("k(i: Int): Key {\n").append(req).append("  asKey(#").append("0a".repeat(28)).append(")\n}\n");
        }
        out.append("""
                fn two(x: Int, y: Int): Int = x + y

                contract Seats {
                  state { owner: Key, n: Int }
                  owned Seat { owner: Key, a: Int, b: Int }
                  init() { return { owner: caller, n: 0 } }
                  owned init Seat.issue(f: shared) { return { owner: caller, a: 0, b: 0 } }
                """);
        for (Op op : OPS) {
            out.append("  owned action Seat.on").append(Character.toUpperCase(op.name().charAt(0))).append(op.name().substring(1))
                    .append("() only owner {\n    require(").append(op.check()).append(", \"found\")\n    return state\n  }\n");
        }
        out.append("""
                  owned action Seat.onFields() only owner {
                    return { ...state, a: li(a, a), b: ri(b, b) }
                  }
                  owned destroy Seat.leave() only owner {
                    pay(lk(a), ri(b, balance))
                  }
                }
                """);
        return out.toString();
    }

    static final byte[] POLICY = AikenEvaluationOrderTest.fill(28, 0x6D);
    static final byte[] ALICE = AikenEvaluationOrderTest.fill(28, 0x0A);
    static final byte[] INST = AikenEvaluationOrderTest.fill(32, 0x1A);
    static final TxOutRef SEED = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x5E)), BigInteger.TWO);
    static final TxOutRef OBJ_REF = new TxOutRef(new TxId(AikenEvaluationOrderTest.fill(32, 0x3C)), BigInteger.ONE);

    static AikenDslDifferential.Built traced, plain;
    static byte[] objId;

    @BeforeAll
    static void build() throws Exception {
        var sources = Map.of("t/m3order/Seats.jsc", seats());
        traced = AikenDslDifferential.build(sources, List.of("t.m3order.Seats"), true);
        plain = AikenDslDifferential.build(sources, List.of("t.m3order.Seats"), false);
        objId = AikenOwnedEvaluationTest.objectId(SEED);
    }

    static List<Map.Entry<String, AikenDslDifferential.Built>> builds() {
        return List.of(Map.entry("traced", traced), Map.entry("default", plain));
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    static PlutusData seat(long a, long b) {
        return PlutusData.constr(0, PlutusData.bytes(ALICE), i(a), i(b));
    }

    static PlutusData held(PlutusData seat) {
        return PlutusData.constr(0, PlutusData.bytes(INST), seat);
    }

    static long minAda(AikenDslDifferential.Built built) {
        return built.irs().get("Seats").minAda();
    }

    /** Owned action {@code k} on the object {@code seat}, continued unchanged (what each action returns when both pass). */
    static PlutusData action(AikenDslDifferential.Built built, int k, PlutusData seat) {
        long in = minAda(built);
        return ScriptContextTestBuilder.spending(OBJ_REF, held(seat)).redeemer(PlutusData.constr(k))
                .validRange(AikenStateEvidenceM3Test.window())
                .input(new TxInInfo(OBJ_REF, AikenOwnedEvaluationTest.at(POLICY, objId, held(seat), in)))
                .output(AikenOwnedEvaluationTest.at(POLICY, objId, held(seat), in))
                .signer(new PubKeyHash(ALICE)).buildPlutusData();
    }

    /** The owned destroy on {@code seat}: the token burnt, the balance paid to the owner, tagged with the object's input (I7). */
    static PlutusData leave(AikenDslDifferential.Built built, PlutusData seat) {
        long in = minAda(built);
        PlutusData ctx = PlutusData.constr(0, PlutusData.bytes(ALICE), i(0), i(in), PlutusData.integer(AikenEvaluationOrderTest.T0),
                PlutusData.integer(AikenEvaluationOrderTest.T0.add(AikenEvaluationOrderTest.WINDOW)));
        return ScriptContextTestBuilder.spending(OBJ_REF, held(seat)).redeemer(PlutusData.constr(OPS.size() + 1, ctx))
                .validRange(AikenStateEvidenceM3Test.window())
                .input(new TxInInfo(OBJ_REF, AikenOwnedEvaluationTest.at(POLICY, objId, held(seat), in)))
                .mint(AikenOwnedEvaluationTest.token(POLICY, objId, -1))
                .output(new TxOut(AikenStateEvidenceM3Test.wallet(ALICE), Value.lovelace(BigInteger.valueOf(in)),
                        new OutputDatum.OutputDatumInline(AikenOwnedEvaluationTest.ref(OBJ_REF)), Optional.empty()))
                .signer(new PubKeyHash(ALICE)).buildPlutusData();
    }

    @Test
    void everyOwnedOperator_runsItsOperandsInJulcsOrder() {
        var firsts = new ArrayList<String>();
        for (var build : builds()) {
            AikenDslDifferential.Built b = build.getValue();
            for (int k = 0; k <= OPS.size(); k++) {
                String name = k < OPS.size() ? OPS.get(k).name() : "fields";
                String w = build.getKey() + ", " + name;
                agree(b, "Seats", action(b, k, seat(0, 0)), true, w + ", both pass");
                // A require's key is traced in the default build too.
                assertEquals(List.of("lhs"), agree(b, "Seats", action(b, k, seat(-1, 0)), false, w + ", the left fails"), w);
                assertEquals(List.of("rhs"), agree(b, "Seats", action(b, k, seat(0, -1)), false, w + ", the right fails"), w);
                List<String> both = agree(b, "Seats", action(b, k, seat(-1, -1)), false, w + ", both fail");
                assertTrue(both.equals(List.of("lhs")) || both.equals(List.of("rhs")), w + ": " + both);
                if (build.getKey().equals("traced")) firsts.add(name + "=" + both.get(0));
            }
        }
        var rightFirst = firsts.stream().filter(f -> f.endsWith("=rhs")).map(f -> f.substring(0, f.indexOf('='))).toList();
        assertEquals(List.of("bgt", "bge"), rightFirst, firsts.toString());
    }

    @Test
    void anOwnedDestroysPay_runsTheRecipientThenTheAmount() {
        for (var build : builds()) {
            AikenDslDifferential.Built b = build.getValue();
            String w = build.getKey() + ", leave";
            agree(b, "Seats", leave(b, seat(0, 0)), true, w + ", both pass");
            assertEquals(List.of("lhs"), agree(b, "Seats", leave(b, seat(-1, 0)), false, w + ", the recipient fails"), w);
            assertEquals(List.of("rhs"), agree(b, "Seats", leave(b, seat(0, -1)), false, w + ", the amount fails"), w);
            assertEquals(List.of("lhs"), agree(b, "Seats", leave(b, seat(-1, -1)), false, w + ", both fail"), w);
        }
    }
}
