package org.julclang.state.dsl.v2;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Random {@code .jsc} contracts for the refusal-trace differential test (ADR-0026 I8; review r1 on #229, C1, C4, C5):
 * actions whose checks can fail in many places (requires, fns that require, divisions, std rows, negative payouts) and
 * in every position the evaluation order matters for: consts read zero, one or many times, only in a lazy arm, only as
 * an unused parameter of a fn; the right of {@code &&}/{@code ||}, arms of {@code ?:}, {@code if} and {@code match},
 * {@code ??} defaults; loops over ranges and lists, with payouts; comparisons, arithmetic and constructors with two
 * failing operands. Every require has its own message, so a check that runs early, late or not at all shows as another
 * refusal message than the interpreter's.
 */
final class RandomJsc {

    private final Random r;
    private final StringBuilder out = new StringBuilder();
    private int counter;
    private int message;

    /** The names in scope, each with its type and whether something reads it yet. */
    private static final class Name {
        final String name;
        final boolean bool;
        boolean read;

        Name(String name, boolean bool, boolean read) {
            this.name = name;
            this.bool = bool;
            this.read = read;
        }
    }

    private final List<Name> scope = new ArrayList<>();

    private RandomJsc(Random r) {
        this.r = r;
    }

    /** The contract {@code G<index>} of package {@code t.gen}, from {@code seed}. */
    static String program(long seed, int index) {
        return new RandomJsc(new Random(seed)).contract(index);
    }

    private String contract(int index) {
        out.append("""
                jsc 1
                package t.gen

                import { take, length } from "std/bytes"
                import { div } from "std/math"

                fn chkA(z: Int): Int {
                  require(z != 3, "fA")
                  return z + 1
                }
                fn chkB(z: Int): Int {
                  require(z > -5, "fB")
                  return z - 1
                }
                fn ignore(a: Int, b: Int): Int = 42
                fn first(a: Int, b: Int): Int = a
                fn pick(k: Bool, a: Int, b: Int): Int = k ? a : b

                """);
        out.append("contract G").append(index).append(" {\n");
        out.append("  state { owner: Key, n: Int, flag: Bool }\n\n");
        out.append("  init() {\n    return { owner: caller, n: 0, flag: false }\n  }\n");
        int actions = 3 + r.nextInt(3);
        for (int k = 0; k < actions; k++) action(k);
        int views = 1 + r.nextInt(2);
        for (int k = 0; k < views; k++) view(k);
        out.append("}\n");
        return out.toString();
    }

    private void params() {
        scope.clear();
        scope.add(new Name("x", false, true));
        scope.add(new Name("y", false, true));
        scope.add(new Name("c", true, true));
        scope.add(new Name("n", false, true));
        scope.add(new Name("flag", true, true));
    }

    private void action(int k) {
        params();
        out.append("\n  action a").append(k).append("(x: Int, y: Int, c: Bool) open {\n");
        // Every parameter read once up front, so that no check of an unused one gets in the way.
        out.append("    require(x != 1000003 || y != 1000003 || c, \"").append(msg()).append("\")\n");
        int mark = scope.size();
        int stmts = 2 + r.nextInt(5);
        for (int i = 0; i < stmts; i++) stmt("    ", 2);
        String uses = uses(mark);
        out.append("    return { ...state, n: ").append(intExpr(2)).append(uses).append(", flag: ").append(boolExpr(1)).append(" }\n  }\n");
    }

    private void view(int k) {
        params();
        out.append("\n  view v").append(k).append("(x: Int, y: Int, c: Bool): Int = ").append("first(").append(intExpr(3))
                .append(", x + y + (c ? 1 : 0))\n");
    }

    private String msg() {
        return "r" + (++message);
    }

    private String fresh(String base) {
        return base + (++counter);
    }

    /** Reads of the consts declared since {@code mark} that nothing read yet, each in a random position. */
    private String uses(int mark) {
        var s = new StringBuilder();
        for (int i = mark; i < scope.size(); i++) {
            Name n = scope.get(i);
            if (n.read) continue;
            n.read = true;
            String v = n.bool ? "(" + n.name + " ? 1 : 0)" : n.name;
            s.append(" + ").append(switch (r.nextInt(5)) {
                case 0 -> v;                                    // strict
                case 1 -> "(c ? " + v + " : 0)";                // only in a lazy arm
                case 2 -> "ignore(x, " + v + ")";               // only as an unused parameter
                case 3 -> "(x == 0 ? 4 : " + v + ") + ignore(y, " + v + ")";   // lazy and unused (C1)
                default -> "first(" + v + ", " + v + ")";       // many
            });
        }
        return s.toString();
    }

    private void pop(int mark) {
        while (scope.size() > mark) scope.remove(scope.size() - 1);
    }

    private void stmt(String ind, int depth) {
        int k = r.nextInt(depth > 0 ? 9 : 4);
        switch (k) {
            case 0, 1 -> {
                boolean bool = r.nextInt(4) == 0;
                String name = fresh("v");
                String value = bool ? boolExpr(2) : intExpr(2);
                out.append(ind).append("const ").append(name).append(" = ").append(value).append("\n");
                scope.add(new Name(name, bool, false));
            }
            case 2 -> out.append(ind).append("require(").append(boolExpr(2)).append(", \"").append(msg()).append("\")\n");
            case 3 -> out.append(ind).append("pay(owner, ").append(intExpr(2)).append(")\n");
            case 4, 5 -> {
                out.append(ind).append("if ").append(boolExpr(2)).append(" {\n");
                block(ind + "  ", depth - 1);
                if (r.nextBoolean()) {
                    out.append(ind).append("} else if ").append(boolExpr(2)).append(" {\n");
                    block(ind + "  ", depth - 1);
                }
                if (r.nextBoolean()) {
                    out.append(ind).append("} else {\n");
                    block(ind + "  ", depth - 1);
                }
                out.append(ind).append("}\n");
            }
            case 6 -> {
                String i = fresh("i");
                boolean list = r.nextBoolean();
                out.append(ind).append("for (const ").append(i).append(" of ")
                        .append(list ? "[" + intExpr(1) + ", " + intExpr(1) + "]" : "range(" + (r.nextInt(3) - 1) + ", " + r.nextInt(4) + ")")
                        .append(") {\n");
                int mark = scope.size();
                scope.add(new Name(i, false, false));
                String inner = ind + "  ";
                if (r.nextBoolean()) out.append(inner).append("pay(owner, ").append(i).append(" + ").append(intExpr(1)).append(")\n");
                else out.append(inner).append("require(chkA(").append(i).append(") != ").append(r.nextInt(6)).append(", \"").append(msg()).append("\")\n");
                scope.get(mark).read = true;
                block(inner, depth - 1);
                pop(mark);
                out.append(ind).append("}\n");
            }
            default -> {
                String s = fresh("s");
                out.append(ind).append("match (").append(boolExpr(1)).append(" ? Some(").append(intExpr(1)).append(") : None) {\n");
                out.append(ind).append("  Some(").append(s).append(") => {\n");
                int mark = scope.size();
                scope.add(new Name(s, false, false));
                out.append(ind).append("    require(").append(s).append(" != ").append(r.nextInt(5)).append(" || ").append(boolExpr(1))
                        .append(", \"").append(msg()).append("\")\n");
                scope.get(mark).read = true;
                block(ind + "    ", depth - 1);
                pop(mark);
                out.append(ind).append("  }\n").append(ind).append("  None => {\n");
                block(ind + "    ", depth - 1);
                out.append(ind).append("  }\n").append(ind).append("}\n");
            }
        }
    }

    /** A block's statements; its consts are read before it ends. */
    private void block(String ind, int depth) {
        int mark = scope.size();
        int n = r.nextInt(3);
        for (int i = 0; i < n; i++) stmt(ind, depth);
        String uses = uses(mark);
        if (!uses.isEmpty()) out.append(ind).append("require(0").append(uses).append(" != 7777777, \"").append(msg()).append("\")\n");
        pop(mark);
    }

    private String name(boolean bool) {
        var ns = scope.stream().filter(n -> n.bool == bool).toList();
        Name n = ns.get(r.nextInt(ns.size()));
        n.read = true;
        return n.name;
    }

    private String intAtom() {
        return switch (r.nextInt(5)) {
            case 0 -> String.valueOf(r.nextInt(7) - 2);
            case 1 -> "(x - " + r.nextInt(4) + ")";
            default -> name(false);
        };
    }

    private String intExpr(int d) {
        if (d <= 0 || r.nextInt(10) < 2) return intAtom();
        int e = d - 1;
        return switch (r.nextInt(19)) {
            case 0 -> "chkA(" + intExpr(e) + ")";
            case 1 -> "chkB(" + intExpr(e) + ")";
            case 2 -> "(" + intExpr(e) + " / " + intAtom() + ")";
            case 3 -> "(" + intExpr(e) + " % " + intAtom() + ")";
            case 4 -> "first(" + intExpr(e) + ", " + intExpr(e) + ")";
            case 5 -> "ignore(" + intExpr(e) + ", " + intExpr(e) + ")";
            case 6 -> "(" + intExpr(e) + " + " + intExpr(e) + ")";
            case 7 -> "(" + intExpr(e) + " - " + intExpr(e) + ")";
            case 8 -> "(" + intExpr(e) + " * " + intExpr(e) + ")";
            case 9 -> "(" + boolExpr(e) + " ? " + intExpr(e) + " : " + intExpr(e) + ")";
            case 10 -> "(if " + boolExpr(e) + " { " + intExpr(e) + " } else { " + intExpr(e) + " })";
            case 11 -> "[" + intExpr(e) + ", " + intExpr(e) + "].length";
            case 12 -> "[" + intExpr(e) + ", " + intExpr(e) + "].sum()";
            case 13 -> "([" + intExpr(e) + "].head ?? " + intExpr(e) + ")";
            case 14 -> {
                String acc = fresh("acc"), i = fresh("j");
                String init = intExpr(e), b = intExpr(e);
                yield "range(0, " + r.nextInt(4) + ").fold(" + init + ", (" + acc + ", " + i + ") => " + acc + " + chkB(" + i + " - " + b + "))";
            }
            case 15 -> {
                String v = fresh("w");
                String a = intExpr(e), b = intExpr(e);
                yield "[" + a + ", " + b + "].map(" + v + " => " + v + " / " + intAtom() + ").sum()";
            }
            case 16 -> "((" + boolExpr(e) + " ? Some(" + intExpr(e) + ") : None) ?? " + intExpr(e) + ")";
            case 17 -> "div(" + intExpr(e) + ", " + intExpr(e) + ")";
            default -> "length(take(#0102, " + intExpr(e) + "))";
        };
    }

    private String boolExpr(int d) {
        if (d <= 0 || r.nextInt(10) < 2) {
            return switch (r.nextInt(4)) {
                case 0 -> r.nextBoolean() ? "true" : "false";
                default -> name(true);
            };
        }
        int e = d - 1;
        return switch (r.nextInt(12)) {
            case 0 -> "(" + intExpr(e) + " < " + intExpr(e) + ")";
            case 1 -> "(" + intExpr(e) + " > " + intExpr(e) + ")";
            case 2 -> "(" + intExpr(e) + " <= " + intExpr(e) + ")";
            case 3 -> "(" + intExpr(e) + " >= " + intExpr(e) + ")";
            case 4 -> "(" + intExpr(e) + " == " + intExpr(e) + ")";
            case 5 -> "(" + intExpr(e) + " != " + intExpr(e) + ")";
            case 6 -> "(" + boolExpr(e) + " && " + boolExpr(e) + ")";
            case 7 -> "(" + boolExpr(e) + " || " + boolExpr(e) + ")";
            case 8 -> "!" + boolExpr(e);
            case 9 -> {
                String v = fresh("w");
                String a = intExpr(e), b = intExpr(e);
                yield "[" + a + ", " + b + "].any(" + v + " => " + v + " / " + intAtom() + " > 0)";
            }
            case 10 -> "(pick(" + boolExpr(e) + ", " + intExpr(e) + ", " + intExpr(e) + ") > 0)";
            default -> name(true);
        };
    }
}
