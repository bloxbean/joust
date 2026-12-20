package org.julclang.state.processor;

import org.julclang.core.PlutusData;
import org.julclang.core.Program;
import org.julclang.ledger.TxInInfo;
import org.julclang.testkit.ScriptContextTestBuilder;
import org.julclang.testkit.ValidatorTest;
import org.julclang.vm.EvalResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Codex C34 (P2) on #236/#238, I8 on well-typed data: the order in which the operands of an operator run. JuLC's
 * {@code a > b} on bytes is {@code lessThan(b, a)}, so its right operand runs first; the Aiken emitter had forced the left
 * one first and swapped only the values, so with both operands failing the two validators refused with different traces.
 * <p>
 * Codex's ByteGt, and Order: an action per operator (every expression of the IR with more than one operand that runs
 * strictly, and the lazy {@code &&}/{@code ||}), each operand a call that fails with its own key ({@code lhs},
 * {@code rhs}) on its own state field. Both backends build it; each action runs on the same contexts in the traced and
 * the default builds: both operands pass, the left one fails, the right one fails, both fail. Verdicts and traces agree on
 * every row, so the operand that runs first is JuLC's wherever its lowering reorders operands.
 */
class AikenOperandOrderDifferentialTest {

    static final String BYTE_GT = """
            jsc 1
            package t.dsl
            fn left(i: Int): Bytes {
              require(i >= 0, "lhs")
              #02
            }
            fn right(i: Int): Bytes {
              require(i >= 0, "rhs")
              #01
            }
            contract ByteGt {
              state { n: Int }
              init() { return { n: -1 } }
              action pick() open {
                require(left(n) > right(n), "found")
                return state
              }
            }
            """;

    /** An action of Order: its name, the statements before its check, and the check (true when both operands pass). */
    record Op(String name, String before, String check) {
        Op(String name, String check) {
            this(name, "", check);
        }
    }

    static final List<Op> OPS = List.of(
            new Op("add", "li(a, 2) + ri(b, 1) == 3"),
            new Op("sub", "li(a, 2) - ri(b, 1) == 1"),
            new Op("mul", "li(a, 2) * ri(b, 3) == 6"),
            new Op("quot", "li(a, 7) / ri(b, 2) == 3"),
            new Op("rem", "li(a, 7) % ri(b, 2) == 1"),
            new Op("ilt", "li(a, 1) < ri(b, 2)"),
            new Op("ile", "li(a, 1) <= ri(b, 2)"),
            new Op("igt", "li(a, 2) > ri(b, 1)"),
            new Op("ige", "li(a, 2) >= ri(b, 1)"),
            new Op("ieq", "li(a, 1) == ri(b, 1)"),
            new Op("ine", "li(a, 1) != ri(b, 2)"),
            new Op("blt", "lb(a, #01) < rb(b, #02)"),
            new Op("ble", "lb(a, #01) <= rb(b, #02)"),
            new Op("bgt", "lb(a, #02) > rb(b, #01)"),
            new Op("bge", "lb(a, #02) >= rb(b, #01)"),
            new Op("beq", "lb(a, #01) == rb(b, #01)"),
            new Op("bne", "lb(a, #01) != rb(b, #02)"),
            new Op("oeq", "lo(a, true) == ro(b, true)"),
            new Op("bone", "lo(a, true) != ro(b, false)"),
            new Op("both", "lo(a, true) && ro(b, true)"),
            new Op("either", "lo(a, false) || ro(b, true)"),
            new Op("concat", "ll(a).concat(rl(b)).length == 3"),
            new Op("contains", "ll(a).contains(ri(b, 1))"),
            new Op("take", "ll(a).take(ri(b, 1)).length == 1"),
            new Op("drop", "ll(a).drop(ri(b, 1)).length == 1"),
            new Op("fold", "ll(a).fold(ri(b, 0), (acc, x) => acc + x) == 3"),
            new Op("range", "range(li(a, 0), ri(b, 2)).fold(0, (acc, x) => acc + x) == 1"),
            new Op("items", "[li(a, 1), ri(b, 2)].length == 2"),
            new Op("spread", "[li(a, 1), ...rl(b)].length == 2"),
            new Op("get", "(lm(a).get(rb(b, #01)) ?? 0) == 1"),
            new Op("has", "lm(a).has(rb(b, #01))"),
            new Op("delete", "lm(a).delete(rb(b, #01)).isEmpty"),
            new Op("put", "lm(a).set(rb(b, #02), 2).size == 2"),
            new Op("mfold", "lm(a).fold(ri(b, 0), (acc, k, v) => acc + v) == 1"),
            new Op("meq", "lm(a) == rm(b)"),
            new Op("min", "min(li(a, 1), ri(b, 2)) == 1"),
            new Op("max", "max(li(a, 1), ri(b, 2)) == 2"),
            new Op("div", "div(li(a, 7), ri(b, 2)) == 3"),
            new Op("bcat", "concat(lb(a, #01), rb(b, #02)) == #0102"),
            new Op("btake", "take(lb(a, #0102), ri(b, 1)) == #01"),
            new Op("nth", "(nth(ll(a), ri(b, 0)) ?? 0) == 1"),
            new Op("vadd", "(lv(a) + rv(b)).lovelace == 3"),
            new Op("vsub", "(lv(a) - rv(b)).lovelace == 1"),
            new Op("covers", "lv(a).covers(rv(b))"),
            new Op("vne", "lv(a) != rv(b)"),
            new Op("scale", "scale(li(a, 2), rv(b)).lovelace == 2"),
            new Op("asset", "Value.asset(lh(a, funds.policy), rb(b, #01), 1).of(funds.policy, #01) == 1"),
            new Op("qty", "lv(a).of(rh(b, funds.policy), #01) == 0"),
            new Op("call", "two(li(a, 1), ri(b, 2)) == 3"),
            new Op("fields", "const p: Duo = { x: li(a, 1), y: ri(b, 2) }\n    ", "p.y == 2"),
            new Op("variant2", "const s = Two { x: li(a, 1), y: ri(b, 2) }\n    ", "match s { Two { y } => y == 2, Empty => false }"),
            new Op("reqs", "require(li(a, 1) == 1, \"first\")\n    ", "ri(b, 1) == 1"));

    static String order() {
        var out = new StringBuilder("""
                jsc 1
                package t.dsl

                import { div } from "std/math"
                import { concat, take } from "std/bytes"
                import { nth } from "std/list"
                import { scale } from "std/value"

                type Duo = { x: Int, y: Int }
                enum Shape { Two { x: Int, y: Int }, Empty }

                """);
        for (String side : List.of("l", "r")) {
            String key = side.equals("l") ? "lhs" : "rhs";
            String req = "  require(i >= 0, \"" + key + "\")\n";
            out.append("fn ").append(side).append("i(i: Int, v: Int): Int {\n").append(req).append("  v\n}\n");
            out.append("fn ").append(side).append("b(i: Int, v: Bytes): Bytes {\n").append(req).append("  v\n}\n");
            out.append("fn ").append(side).append("o(i: Int, v: Bool): Bool {\n").append(req).append("  v\n}\n");
            out.append("fn ").append(side).append("h(i: Int, v: Hash): Hash {\n").append(req).append("  v\n}\n");
            out.append("fn ").append(side).append("l(i: Int): List<Int> {\n").append(req).append(side.equals("l") ? "  [1, 2]\n}\n" : "  [3]\n}\n");
            out.append("fn ").append(side).append("m(i: Int): Map<Bytes, Int> {\n").append(req).append("  const e: Map<Bytes, Int> = Map.empty()\n")
                    .append("  e.set(#01, 1)\n}\n");
            out.append("fn ").append(side).append("v(i: Int): Value {\n").append(req).append(side.equals("l") ? "  Value.lovelace(2)\n}\n" : "  Value.lovelace(1)\n}\n");
        }
        out.append("fn two(x: Int, y: Int): Int = x + y\n\ncontract Order {\n  state { a: Int, b: Int }\n  init() { return { a: 0, b: 0 } }\n");
        for (Op op : OPS) {
            out.append("  action ").append("on").append(Character.toUpperCase(op.name().charAt(0))).append(op.name().substring(1)).append("() open {\n    ").append(op.before()).append("require(").append(op.check())
                    .append(", \"found\")\n    return state\n  }\n");
        }
        return out.append("}\n").toString();
    }

    static AikenDslDifferential.Built traced, plain;

    @BeforeAll
    static void build() throws Exception {
        var sources = Map.of("t/dsl/ByteGt.jsc", BYTE_GT, "t/dsl/Order.jsc", order());
        var validators = List.of("t.dsl.ByteGt", "t.dsl.Order");
        traced = AikenDslDifferential.build(sources, validators, true);
        plain = AikenDslDifferential.build(sources, validators, false);
    }

    static PlutusData i(long x) {
        return PlutusData.integer(x);
    }

    /** Action {@code k} on the state {@code s}, 20 ADA and the instance token, continued unchanged. */
    static PlutusData spend(int k, PlutusData s) {
        var v = AikenDslReviewEvaluationTest.lovelace(AikenDslReviewEvaluationTest.IN);
        return ScriptContextTestBuilder.spending(AikenDslReviewEvaluationTest.OWN, s).redeemer(PlutusData.constr(k))
                .input(new TxInInfo(AikenDslReviewEvaluationTest.OWN, AikenDslReviewEvaluationTest.stateOut(s, v, AikenDslReviewEvaluationTest.ID)))
                .output(AikenDslReviewEvaluationTest.stateOut(s, v, AikenDslReviewEvaluationTest.ID))
                .buildPlutusData();
    }

    static List<String> agree(AikenDslDifferential.Built built, String contract, PlutusData ctx, boolean accepted, String what) {
        Program j = built.julc(contract), a = built.aiken(contract);
        EvalResult rj = ValidatorTest.evaluate(j, ctx), ra = ValidatorTest.evaluate(a, ctx);
        assertEquals(accepted, rj.isSuccess(), what + ", JuLC: " + rj);
        assertEquals(accepted, ra.isSuccess(), what + ", Aiken: " + ra);
        List<String> tj = rj.traces() == null ? List.of() : rj.traces(), ta = ra.traces() == null ? List.of() : ra.traces();
        assertEquals(tj, ta, what + ": traces");
        return tj;
    }

    static List<Map.Entry<String, AikenDslDifferential.Built>> builds() {
        return List.of(Map.entry("traced", traced), Map.entry("default", plain));
    }

    @Test
    void byteGt_bothOperandsFailing_tracesTheRightOneOnBothBackends() {
        for (var build : builds()) {
            // A require's key is traced in the default build too.
            assertEquals(List.of("rhs"), agree(build.getValue(), "ByteGt", spend(0, PlutusData.constr(0, i(-1))), false,
                    build.getKey() + ", n = -1"));
            agree(build.getValue(), "ByteGt", spend(0, PlutusData.constr(0, i(1))), true, build.getKey() + ", n = 1");
        }
    }

    @Test
    void everyOperator_runsItsOperandsInJulcsOrder() {
        var firsts = new ArrayList<String>();
        for (var build : builds()) {
            boolean t = build.getKey().equals("traced");
            for (int k = 0; k < OPS.size(); k++) {
                String w = build.getKey() + ", " + OPS.get(k).name();
                agree(build.getValue(), "Order", spend(k, PlutusData.constr(0, i(0), i(0))), true, w + ", both pass");
                List<String> left = agree(build.getValue(), "Order", spend(k, PlutusData.constr(0, i(-1), i(0))), false, w + ", the left fails");
                List<String> right = agree(build.getValue(), "Order", spend(k, PlutusData.constr(0, i(0), i(-1))), false, w + ", the right fails");
                List<String> both = agree(build.getValue(), "Order", spend(k, PlutusData.constr(0, i(-1), i(-1))), false, w + ", both fail");
                // A require's key is traced in the default build too.
                assertEquals(List.of("lhs"), left, w);
                assertEquals(List.of("rhs"), right, w);
                assertTrue(both.equals(List.of("lhs")) || both.equals(List.of("rhs")), w + ": " + both);
                if (t) firsts.add(OPS.get(k).name() + "=" + both.get(0));
            }
        }
        // JuLC's order where it is not Java's left to right: bytes > and >= (lessThan(b, a)).
        var rightFirst = firsts.stream().filter(f -> f.endsWith("=rhs")).map(f -> f.substring(0, f.indexOf('='))).toList();
        assertEquals(List.of("bgt", "bge"), rightFirst, firsts.toString());
    }

    /**
     * Order covers every expression of the IR with two operands or more (a record of {@code Ir.Expr} with two or more
     * expression components, or a list of them), read from the IR itself, so a new one is either added to Order or
     * listed here with the reason it is not.
     */
    @Test
    void order_coversEveryExpressionWithMoreThanOneOperand() throws Exception {
        var outside = Map.of(
                "Cond", "lazy: the condition, then one branch (Java's ?:)",
                "Coalesce", "lazy: the default runs only on None (JavaEmitter's helper)",
                "IfValue", "lazy: a branch runs only when its condition holds",
                "CallJava", "not ported to the Aiken backend (refused by the gate)",
                "BigOp", "not ported to the Aiken backend (refused by the gate)",
                "Hof", "one operand: the lambda is a value, its body runs per element in both",
                "MapHof", "one operand: the lambda is a value, its body runs per entry in both");
        var many = new TreeSet<String>();
        for (Class<?> c : Class.forName("org.julclang.state.dsl.v2.Ir$Expr").getPermittedSubclasses()) {
            int operands = 0;
            for (var rc : c.getRecordComponents()) {
                if (rc.getType().getSimpleName().equals("Expr")) operands++;
                else if (rc.getType() == List.class && rc.getGenericType().getTypeName().endsWith("Ir$Expr>")) operands += 2;
                else if (rc.getType().getSimpleName().equals("Block") || rc.getType() == List.class) operands++;
            }
            if (operands >= 2) many.add(c.getSimpleName());
        }
        assertTrue(many.containsAll(Set.of("Arith", "Compare", "Equals", "Logic", "Concat", "Contains", "Fold", "MapOp", "MapFold",
                "ListArg", "ListLit", "LedgerOp", "CallStd", "Prelude", "CallFn", "New", "Variant", "Range")), many.toString());
        String ir = org.julclang.state.dsl.v2.JscV2.lower(order(), "Order.jsc").irJson();
        Set<String> used = new TreeSet<>();
        var m = Pattern.compile("\"node\":\\s*\"([A-Za-z]+)\"").matcher(ir);
        while (m.find()) used.add(m.group(1));
        var missing = new TreeSet<>(many);
        missing.removeAll(used);
        missing.removeAll(outside.keySet());
        assertEquals(Set.of(), missing, "an expression with more than one operand that Order does not run: " + many + " used " + used);
        assertTrue(used.contains("Range") && used.contains("ListLit") && used.contains("Variant"), used.toString());
    }
}
