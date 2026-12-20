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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
            // Fable's third form (r11): the whole right operand runs before any of the left one.
            new Op("bgtNested", "concat(lb(a, #02), #00) > rb(b, #01)"),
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
        return order(OPS);
    }

    static String order(List<Op> ops) {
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
        for (Op op : ops) {
            out.append("  action ").append("on").append(Character.toUpperCase(op.name().charAt(0))).append(op.name().substring(1)).append("() open {\n    ").append(op.before()).append("require(").append(op.check())
                    .append(", \"found\")\n    return state\n  }\n");
        }
        return out.append("}\n").toString();
    }

    /**
     * Fable's note on C34 (r11): the operands of the effects. JavaEmitter evaluates them left to right as statements: pay's
     * recipient then amount; send's address, value, its check, then the datum; mint's and burn's name then quantity;
     * accept's asset parts, then the asset; an event's fields; deposit's value, then its memo. Each action's operands fail
     * independently, as in Order.
     */
    static final List<Op> EFFECTS = List.of(
            new Op("pay", "pay(lk(a), ri(b, 0))"),
            new Op("send", "send(wallet(lk(a)), rv(b))"),
            new Op("sendDatum", "send(wallet(lk(0)), lv(a), ri(b, 1))"),
            new Op("mint", "mint(lb(a, #01), ri(b, 1))"),
            new Op("burn", "burn(lb(a, #01), ri(b, 1))"),
            new Op("accept", "accept(Value.asset(lh(a, funds.policy), rb(b, #01), 1))"),
            new Op("acceptQty", "accept(Value.asset(funds.policy, lb(a, #01), ri(b, 1)))"),
            new Op("emit", "emit(Ev { x: li(a, 1), y: ri(b, 2) })"),
            // The target is a params field (JSC0445), which cannot fail: the value, then the memo.
            new Op("deposit", "deposit(params.jar, lv(a), ri(b, 0))"));

    static final String JAR = """
            jsc 1
            package t.dsl

            contract Jar {
              state { n: Int }
              init() { return { n: 0 } }
              action take() receives Int { return { ...state, n: n + funds.deposits.length } }
            }
            """;

    static String effects() {
        var out = new StringBuilder("""
                jsc 1
                package t.dsl

                import contract { Jar } from "./Jar.jsc"

                """);
        for (String side : List.of("l", "r")) {
            String req = "  require(i >= 0, \"" + (side.equals("l") ? "lhs" : "rhs") + "\")\n";
            out.append("fn ").append(side).append("i(i: Int, v: Int): Int {\n").append(req).append("  v\n}\n");
            out.append("fn ").append(side).append("b(i: Int, v: Bytes): Bytes {\n").append(req).append("  v\n}\n");
            out.append("fn ").append(side).append("h(i: Int, v: Hash): Hash {\n").append(req).append("  v\n}\n");
            out.append("fn ").append(side).append("k(i: Int): Key {\n").append(req).append("  asKey(#").append("0a".repeat(28)).append(")\n}\n");
            out.append("fn ").append(side).append("v(i: Int): Value {\n").append(req).append("  Value.lovelace(2000000)\n}\n");
        }
        out.append("""
                contract Effects {
                  params { jar: Instance<Jar> }
                  state { a: Int, b: Int }
                  event Ev { x: Int, y: Int }
                  init() { return { a: 0, b: 0 } }
                """);
        for (Op op : EFFECTS) {
            out.append("  action on").append(Character.toUpperCase(op.name().charAt(0))).append(op.name().substring(1))
                    .append("() payable open {\n    ").append(op.check()).append(op.name().startsWith("accept") ? "" : "\n    accept(Value.none())")
                    .append("\n    return state\n  }\n");
        }
        return out.append("}\n").toString();
    }

    static AikenDslDifferential.Built traced, plain;

    @BeforeAll
    static void build() throws Exception {
        var sources = Map.of("t/dsl/ByteGt.jsc", BYTE_GT, "t/dsl/Order.jsc", order(), "t/dsl/Jar.jsc", JAR, "t/dsl/Effects.jsc", effects());
        var validators = List.of("t.dsl.ByteGt", "t.dsl.Order", "t.dsl.Effects");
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
        return agree(built, contract, null, ctx, accepted, what);
    }

    /** Both validators on {@code ctx} ({@code params} applied when given): the verdict {@code accepted} (or, null, the same), equal traces. */
    static List<String> agree(AikenDslDifferential.Built built, String contract, PlutusData params, PlutusData ctx, Boolean accepted, String what) {
        Program j = built.julc(contract), a = built.aiken(contract);
        EvalResult rj = params == null ? ValidatorTest.evaluate(j, ctx) : ValidatorTest.evaluate(j, params, ctx);
        EvalResult ra = params == null ? ValidatorTest.evaluate(a, ctx) : ValidatorTest.evaluate(a, params, ctx);
        assertEquals(accepted == null ? rj.isSuccess() : accepted, rj.isSuccess(), what + ", JuLC: " + rj);
        assertEquals(accepted == null ? rj.isSuccess() : accepted, ra.isSuccess(), what + ", Aiken: " + ra);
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
        // JuLC's order where it is not Java's left to right: bytes > and >= (lessThan(b, a)), the whole right operand first.
        var rightFirst = firsts.stream().filter(f -> f.endsWith("=rhs")).map(f -> f.substring(0, f.indexOf('='))).toList();
        assertEquals(List.of("bgt", "bge", "bgtNested"), rightFirst, firsts.toString());
    }

    /**
     * A designated site (Codex C40, r12): action {@code action} of {@code contract} holds an IR node or statement
     * {@code kind} (its {@code key} equal to {@code value} when given, inside a statement {@code within} when given) whose
     * operands, in evaluation order, include a call failing on the state field {@code a} and, in a later operand, one
     * failing on {@code b}.
     */
    record Site(String contract, String action, String kind, String key, Object value, String within) {
        static Site of(String action, String kind) {
            return new Site("Order", action, kind, null, null, null);
        }

        static Site of(String action, String kind, String key, Object value) {
            return new Site("Order", action, kind, key, value, null);
        }

        String family() {
            return kind + (key == null ? "" : " " + key + "=" + value) + (within == null ? "" : " in " + within);
        }
    }

    /** Each node's (or statement's) operand fields, in the order the Java lowering evaluates them; a list is several. */
    static final Map<String, List<String>> OPERANDS = Map.ofEntries(
            Map.entry("Arith", List.of("left", "right")), Map.entry("Compare", List.of("left", "right")),
            Map.entry("Equals", List.of("left", "right")), Map.entry("Logic", List.of("left", "right")),
            Map.entry("Concat", List.of("left", "right")), Map.entry("Contains", List.of("list", "value")),
            Map.entry("ListArg", List.of("list", "arg")), Map.entry("Fold", List.of("list", "init")),
            Map.entry("Range", List.of("from", "to")), Map.entry("ListLit", List.of("items", "rest")),
            Map.entry("MapOp", List.of("map", "args")), Map.entry("MapFold", List.of("map", "init")),
            Map.entry("New", List.of("values")), Map.entry("Variant", List.of("values")),
            Map.entry("CallFn", List.of("args")), Map.entry("CallStd", List.of("args")), Map.entry("Prelude", List.of("args")),
            Map.entry("LedgerOp", List.of("args")), Map.entry("Body", List.of("stmts")),
            Map.entry("Pay", List.of("to", "amount")), Map.entry("Send", List.of("to", "value", "datum")),
            Map.entry("Mint", List.of("name", "qty")), Map.entry("Deposit", List.of("target", "value", "memo")));

    /**
     * Every operation whose operands' order the backends must agree on, each with the one action that runs it with two
     * independently failing operands. A fixed list: removing or rewriting an action of Order or Effects fails
     * {@link #everyFamily_isRunByItsDesignatedAction}, whatever else the program still contains.
     */
    static final List<Site> SITES = List.of(
            Site.of("add", "Arith", "op", "+"), Site.of("sub", "Arith", "op", "-"), Site.of("mul", "Arith", "op", "*"),
            Site.of("quot", "Arith", "op", "/"), Site.of("rem", "Arith", "op", "%"),
            Site.of("ilt", "Compare", "op", "<"), Site.of("ile", "Compare", "op", "<="), Site.of("igt", "Compare", "op", ">"),
            Site.of("ige", "Compare", "op", ">="),
            Site.of("blt", "Compare", "op", "<"), Site.of("ble", "Compare", "op", "<="), Site.of("bgt", "Compare", "op", ">"),
            Site.of("bge", "Compare", "op", ">="), Site.of("bgtNested", "Compare", "op", ">"),
            Site.of("ieq", "Equals", "negate", false), Site.of("ine", "Equals", "negate", true),
            Site.of("beq", "Equals", "negate", false), Site.of("bne", "Equals", "negate", true),
            Site.of("oeq", "Equals", "negate", false), Site.of("bone", "Equals", "negate", true),
            Site.of("meq", "Equals", "negate", false), Site.of("vne", "Equals", "negate", true),
            Site.of("both", "Logic", "op", "&&"), Site.of("either", "Logic", "op", "||"),
            Site.of("concat", "Concat"), Site.of("contains", "Contains"),
            Site.of("take", "ListArg", "op", "take"), Site.of("drop", "ListArg", "op", "drop"),
            Site.of("fold", "Fold"), Site.of("range", "Range"), Site.of("items", "ListLit"), Site.of("spread", "ListLit"),
            Site.of("get", "MapOp", "op", "get"), Site.of("has", "MapOp", "op", "has"), Site.of("delete", "MapOp", "op", "delete"),
            Site.of("put", "MapOp", "op", "set"), Site.of("mfold", "MapFold"),
            Site.of("min", "Prelude", "op", "min"), Site.of("max", "Prelude", "op", "max"),
            Site.of("div", "CallStd", "name", "div"), Site.of("bcat", "CallStd", "name", "concat"),
            Site.of("btake", "CallStd", "name", "take"), Site.of("nth", "CallStd", "name", "nth"),
            Site.of("scale", "CallStd", "name", "scale"),
            Site.of("vadd", "LedgerOp", "op", "add"), Site.of("vsub", "LedgerOp", "op", "sub"),
            Site.of("covers", "LedgerOp", "op", "covers"), Site.of("asset", "LedgerOp", "op", "asset"),
            Site.of("qty", "LedgerOp", "op", "of"),
            Site.of("call", "CallFn", "fn", "two"), Site.of("fields", "New"), Site.of("variant2", "Variant"),
            Site.of("reqs", "Body"),
            new Site("Effects", "pay", "Pay", null, null, null), new Site("Effects", "send", "Send", null, null, null),
            new Site("Effects", "sendDatum", "Send", null, null, null), new Site("Effects", "mint", "Mint", "burn", false, null),
            new Site("Effects", "burn", "Mint", "burn", true, null),
            new Site("Effects", "accept", "LedgerOp", "op", "asset", "Accept"),
            new Site("Effects", "acceptQty", "LedgerOp", "op", "asset", "Accept"),
            new Site("Effects", "emit", "Variant", null, null, "Emit"), new Site("Effects", "deposit", "Deposit", null, null, null));

    /** The expression records outside SITES, each with its reason. */
    static final Map<String, String> OUTSIDE = Map.of(
            "Cond", "lazy: the condition, then one branch (Java's ?:)",
            "Coalesce", "lazy: the default runs only on None (JavaEmitter's helper)",
            "IfValue", "lazy: a branch runs only when its condition holds",
            "Match", "lazy: the scrutinee, then one arm",
            "CallJava", "not ported to the Aiken backend (refused by the gate)",
            "BigOp", "not ported to the Aiken backend (refused by the gate)",
            "Hof", "one operand: the lambda is a value, its body runs per element in both",
            "MapHof", "one operand: the lambda is a value, its body runs per entry in both");

    @SuppressWarnings("unchecked")
    static Map<String, Object> method(String irJson, String action) {
        String name = "on" + Character.toUpperCase(action.charAt(0)) + action.substring(1);
        for (Object m : (List<Object>) org.julclang.state.aiken.Json.object(irJson).get("methods")) {
            var mm = (Map<String, Object>) m;
            if (name.equals(mm.get("name"))) return mm;
        }
        return null;
    }

    /** Whether {@code x} holds a call to an operand helper of {@code side} ({@code l} or {@code r}) on state field {@code field}. */
    @SuppressWarnings("unchecked")
    static boolean fails(Object x, String side, String field) {
        if (x instanceof Map<?, ?> m) {
            if ("CallFn".equals(m.get("node")) && String.valueOf(m.get("fn")).matches(".*\\b" + side + "[a-z]")
                    && m.get("args") instanceof List<?> args && !args.isEmpty() && args.get(0) instanceof Map<?, ?> a0
                    && "StateField".equals(a0.get("node")) && field.equals(a0.get("field"))) return true;
            return m.values().stream().anyMatch(v -> fails(v, side, field));
        }
        return x instanceof List<?> l && l.stream().anyMatch(v -> fails(v, side, field));
    }

    /** Whether some node of {@code x} (under a {@code within} statement when given) is the site, its operands l first, then r. */
    @SuppressWarnings("unchecked")
    static boolean holds(Object x, Site site, boolean inside) {
        if (x instanceof List<?> l) return l.stream().anyMatch(v -> holds(v, site, inside));
        if (!(x instanceof Map<?, ?> m)) return false;
        boolean in = inside || site.within() == null || site.within().equals(m.get("stmt"));
        Object kind = m.containsKey("node") ? m.get("node") : m.containsKey("stmt") ? m.get("stmt") : m.containsKey("stmts") ? "Body" : null;
        if (in && site.kind().equals(kind) && (site.key() == null || site.value().equals(m.get(site.key())))) {
            var operands = new ArrayList<Object>();
            for (String f : OPERANDS.get(site.kind())) {
                Object v = m.get(f);
                if (v instanceof List<?> vs) operands.addAll(vs);
                else if (v != null) operands.add(v);
            }
            int l = -1, r = -1;
            for (int i = 0; i < operands.size(); i++) {
                if (l < 0 && fails(operands.get(i), "l", "a")) l = i;
                if (r < 0 && fails(operands.get(i), "r", "b")) r = i;
            }
            if (l >= 0 && r > l) return true;
        }
        return m.values().stream().anyMatch(v -> holds(v, site, in));
    }

    /**
     * Codex C40 (r12): each family of SITES is run by its designated action, with two independently failing operands in
     * that operation itself (not anywhere else in the program). Every expression record of the IR with more than one
     * operand (read by reflection: two {@code Expr} components, an {@code Expr} list, a block) is a family of SITES or is
     * listed in OUTSIDE with its reason, so a new record fails here until it is placed. Codex's removal of eleven actions
     * (fields, items, spread, put, call, ilt, ile, igt, ige, blt, ble) fails, as {@link #sites_failWithoutTheirActions}
     * checks.
     */
    @Test
    void everyFamily_isRunByItsDesignatedAction() throws Exception {
        var irs = irs(OPS);
        for (Site site : SITES) {
            var m = method(irs.get(site.contract()), site.action());
            assertTrue(m != null, site.contract() + " has no action " + site.action() + " for " + site.family());
            assertTrue(holds(m.get("body"), site, false), site.contract() + "." + site.action() + " runs no " + site.family()
                    + " with operands failing on a, then b");
        }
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
        var placed = new TreeSet<String>();
        for (Site site : SITES) placed.add(site.kind());
        placed.addAll(OUTSIDE.keySet());
        var missing = new TreeSet<>(many);
        missing.removeAll(placed);
        assertEquals(Set.of(), missing, "an expression record with more than one operand that no designated action runs");
    }

    /** Codex's data case for C40: Order without eleven of its actions no longer satisfies the designated sites. */
    @Test
    void sites_failWithoutTheirActions() throws Exception {
        var removed = Set.of("fields", "items", "spread", "put", "call", "ilt", "ile", "igt", "ige", "blt", "ble");
        var irs = irs(OPS.stream().filter(op -> !removed.contains(op.name())).toList());
        var unmet = new TreeSet<String>();
        for (Site site : SITES) {
            var m = method(irs.get(site.contract()), site.action());
            if (m == null || !holds(m.get("body"), site, false)) unmet.add(site.action());
        }
        assertEquals(removed, unmet);
        // A rewritten action is caught too: ilt with its operands swapped runs r before l.
        var swapped = new ArrayList<>(OPS);
        swapped.replaceAll(op -> op.name().equals("ilt") ? new Op("ilt", "ri(b, 0) < li(a, 1)") : op);
        var m = method(irs(swapped).get("Order"), "ilt");
        assertFalse(holds(m.get("body"), Site.of("ilt", "Compare", "op", "<"), false));
    }

    /** Order (from {@code ops}) and Effects, each lowered to its IR. */
    static Map<String, String> irs(List<Op> ops) {
        var modules = new java.util.HashMap<String, String>();
        modules.put("t/dsl/Jar.jsc", JAR);
        modules.put("t/dsl/Effects.jsc", effects());
        return Map.of("Order", org.julclang.state.dsl.v2.JscV2.lower(order(ops), "Order.jsc").irJson(),
                "Effects", org.julclang.state.dsl.v2.JscV2.lower(effects(), "Effects.jsc", "t/dsl/Effects.jsc",
                        org.julclang.state.dsl.v2.JscModules.of(modules)).irJson());
    }

    /** Effects's params: the Jar instance. */
    static final PlutusData EFFECT_PARAMS = PlutusData.constr(0, PlutusData.constr(0,
            PlutusData.bytes(AikenEvaluationOrderTest.fill(28, 0x4A)), PlutusData.bytes(AikenEvaluationOrderTest.fill(32, 0x4B))));

    /**
     * Effects's action {@code k} on the state {@code s}: its redeemer (the Ctx, no assets offered, no events), the output
     * verifier's registry (the own input continued on output 0, no deposit claims), a signer and the window.
     */
    static PlutusData payable(AikenDslDifferential.Built built, int k, PlutusData s) {
        PlutusData call = PlutusData.constr(0, PlutusData.bytes(AikenEvaluationOrderTest.fill(28, 0x0B)), i(0),
                i(AikenDslReviewEvaluationTest.IN), PlutusData.integer(AikenEvaluationOrderTest.T0),
                PlutusData.integer(AikenEvaluationOrderTest.T0.add(AikenEvaluationOrderTest.WINDOW)));
        var v = AikenDslReviewEvaluationTest.lovelace(AikenDslReviewEvaluationTest.IN);
        return ScriptContextTestBuilder.spending(AikenDslReviewEvaluationTest.OWN, s).redeemer(PlutusData.constr(k, call, PlutusData.map(), PlutusData.list()))
                .input(new TxInInfo(AikenDslReviewEvaluationTest.OWN, AikenDslReviewEvaluationTest.stateOut(s, v, AikenDslReviewEvaluationTest.ID)))
                .output(AikenDslReviewEvaluationTest.stateOut(s, v, AikenDslReviewEvaluationTest.ID))
                .signer(new org.julclang.ledger.PubKeyHash(AikenEvaluationOrderTest.fill(28, 0x0B)))
                .validRange(AikenDslReviewEvaluationTest.window())
                .redeemerEntry(new org.julclang.ledger.ScriptPurpose.Rewarding(new org.julclang.ledger.Credential.ScriptCredential(
                        new org.julclang.ledger.ScriptHash(verifier(built)))),
                        PlutusData.constr(0, PlutusData.list(PlutusData.constr(0, i(0), ref(AikenDslReviewEvaluationTest.OWN))), PlutusData.list()))
                .buildPlutusData();
    }

    static byte[] verifier(AikenDslDifferential.Built built) {
        try {
            return built.outputVerifier();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void everyEffect_runsItsOperandsInJulcsOrder() {
        for (var build : builds()) {
            for (int k = 0; k < EFFECTS.size(); k++) {
                String w = build.getKey() + ", " + EFFECTS.get(k).name();
                // Both operands passing: the settlement decides (these contexts carry no outputs or mint), alike on both.
                agree(build.getValue(), "Effects", EFFECT_PARAMS, payable(build.getValue(), k, PlutusData.constr(0, i(0), i(0))), null, w + ", both pass");
                assertEquals(List.of("lhs"), agree(build.getValue(), "Effects", EFFECT_PARAMS, payable(build.getValue(), k, PlutusData.constr(0, i(-1), i(0))), false,
                        w + ", the left fails"), w);
                assertEquals(List.of("rhs"), agree(build.getValue(), "Effects", EFFECT_PARAMS, payable(build.getValue(), k, PlutusData.constr(0, i(0), i(-1))), false,
                        w + ", the right fails"), w);
                // Java's left to right in every effect: the first operand's key when both fail.
                assertEquals(List.of("lhs"), agree(build.getValue(), "Effects", EFFECT_PARAMS, payable(build.getValue(), k, PlutusData.constr(0, i(-1), i(-1))), false,
                        w + ", both fail"), w);
            }
        }
    }

    static PlutusData ref(org.julclang.ledger.TxOutRef r) {
        return PlutusData.constr(0, PlutusData.bytes(r.txId().hash()), PlutusData.integer(r.index()));
    }
}
