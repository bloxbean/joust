package org.julclang.state.dsl.v2;

import java.util.*;

/** ADR-0025. Only total predicates in their own scope, isolated from code generation and effect inference. */
final class ProofChecker {
    private final Ir.Program program;
    private final Facts facts;
    private final Set<String> ids = new HashSet<>();
    private final Set<String> blocks = new HashSet<>();
    private final Checker checker;
    private Ir.Method action;

    ProofChecker(Ir.Program program, Facts facts, Checker checker) {
        this.checker = checker;
        this.program = program;
        this.facts = facts;
    }

    Ir.Proof check(Syntax.Proof proof) {
        String name = proof.name();
        Checker.checkUserName(name, proof.pos(), "property");
        if (!ids.add(proof.action() + "/" + name)) throw proof.pos().error("JSC1401", "duplicate property " + name);
        action = null;
        if (proof.action() != null) {
            if (proof.startsBlock() && !blocks.add(proof.action()))
                throw proof.pos().error("JSC1401", "duplicate verification block for " + proof.action());
            action = program.method(proof.action());
            if (action == null) checker.unchecked(proof.action());
            if (action == null || action.kind() != Ir.Kind.ACTION)
                throw proof.pos().error("JSC1402", "verify action needs a direct action: " + proof.action());
        } else {
            boolean exists = program.invariants().stream().anyMatch(i -> i.on() == null && i.name().equals(name));
            if (proof.predicate() == null && !exists) {
                checker.unchecked(name);
                throw proof.pos().error("JSC1402", "unknown runtime invariant " + name);
            }
            if (proof.predicate() != null && exists)
                throw proof.pos().error("JSC1401", "use verify invariant " + name + " to select the existing predicate");
        }
        Ir.Expr predicate = proof.predicate() == null ? null : need(expr(proof.predicate(), 0), Ty.BOOL);
        return new Ir.Proof(name, proof.action(), predicate, proof.pos());
    }

    private static Ir.Expr need(Ir.Expr e, Ty t) {
        if (!t.equals(e.type())) throw e.pos().error("JSC1403", "expected " + Ty.show(t) + ", found " + Ty.show(e.type()));
        return e;
    }

    private Ir.Expr expr(Syntax.Expr e, int depth) {
        var pos = e.pos();
        if (depth > 128) throw pos.error("JSC1404", "verification predicate too deep");
        int d = depth + 1;
        Ir.Expr result = switch (e) {
            case Syntax.IntLit n -> new Ir.Lit(n.value(), Ty.INT, pos);
            case Syntax.BytesLit b -> new Ir.Lit(Checker.hexBytes(b.hex()), Ty.BYTES, pos);
            case Syntax.BoolLit b -> new Ir.Lit(b.value(), Ty.BOOL, pos);
            case Syntax.Name n -> {
                if (action != null && Set.of("received","balance","validFrom","validTo").contains(n.name()))
                    yield new Ir.CtxRef(n.name(), Ty.INT, 0, pos);
                if (action == null && n.name().equals("state")) yield new Ir.StateRef(Ty.STATE, 0, pos);
                if (action != null && (n.name().equals("old") || n.name().equals("next")))
                    yield new Ir.Prelude(n.name(), List.of(), Ty.STATE, 0, pos);
                throw pos.error("JSC1403", action == null ? "use state.field in an invariant"
                        : "use old.field, next.field or args.name in a postcondition");
            }
            case Syntax.Field f -> {
                if (f.target() instanceof Syntax.Name n && n.name().equals("params")) {
                    if (program.params() == null || !program.params().fields().containsKey(f.name()))
                        throw pos.error("JSC1403", "unknown parameter " + f.name());
                    yield new Ir.ParamsRef(f.name(), program.params().fields().get(f.name()), pos);
                }
                if (action != null && f.target() instanceof Syntax.Name n && n.name().equals("args")) {
                    Ir.Local param = action.params().stream().filter(l -> l.name.equals(f.name())).findFirst()
                            .orElseThrow(() -> pos.error("JSC1403", "unknown argument " + f.name() + " of " + action.name()));
                    yield new Ir.LocalRef(param, param.type, 0, pos);
                }
                if (action != null && f.target() instanceof Syntax.Name n && n.name().equals("reads")) {
                    Ir.Local read = action.reads().stream().filter(r -> r.field().equals(f.name())).findFirst()
                            .orElseThrow(() -> pos.error("JSC1403", "unknown read " + f.name() + " of " + action.name())).local();
                    yield new Ir.LocalRef(read, read.type, 0, pos);
                }
                Ir.Expr target = expr(f.target(), d);
                if (target.type() instanceof Ty.ListT && Set.of("length", "isEmpty").contains(f.name()))
                    yield new Ir.ListProp(f.name(), target, f.name().equals("length") ? Ty.INT : Ty.BOOL, 0, pos);
                if (!(target.type() instanceof Ty.Rec rec) || program.record(rec.name()) == null
                        || !program.record(rec.name()).fields().containsKey(f.name()))
                    throw pos.error("JSC1403", "unknown field " + f.name() + " on " + Ty.show(target.type()));
                yield new Ir.GetField(target, rec.name(), f.name(), program.record(rec.name()).fields().get(f.name()), 0, pos);
            }
            case Syntax.Call c -> {
                if (action == null || !Set.of("signedBy","paidTo").contains(c.fn()) || c.args().size() != 1)
                    throw pos.error("JSC1404", "expected signedBy(key) or paidTo(key) in a postcondition");
                yield new Ir.Prelude(c.fn(), List.of(need(expr(c.args().getFirst(), d), Ty.KEY)),
                        c.fn().equals("signedBy") ? Ty.BOOL : Ty.INT, 0, pos);
            }
            case Syntax.Unary u -> switch (u.op()) {
                case "!" -> new Ir.Not(need(expr(u.operand(), d), Ty.BOOL), Ty.BOOL, 0, pos);
                case "-" -> new Ir.Neg(need(expr(u.operand(), d), Ty.INT), Ty.INT, 0, pos);
                default -> throw pos.error("JSC1404", "unsupported unary operator " + u.op());
            };
            case Syntax.Binary b -> {
                Ir.Expr l = expr(b.left(), d), r = expr(b.right(), d);
                yield switch (b.op()) {
                    case "+", "-", "*" -> new Ir.Arith(b.op(), need(l, Ty.INT), need(r, Ty.INT), Ty.INT, 0, pos);
                    case "<", "<=", ">", ">=" -> new Ir.Compare(b.op(), need(l, Ty.INT), need(r, Ty.INT), Ty.BOOL, 0, pos);
                    case "==", "!=" -> {
                        checker.comparable(l.type(), pos);
                        yield new Ir.Equals(b.op().equals("!="), l, need(r, l.type()), l.type(), Ty.BOOL, 0, pos);
                    }
                    case "&&", "||" -> new Ir.Logic(b.op(), need(l, Ty.BOOL), need(r, Ty.BOOL), Ty.BOOL, 0, pos);
                    default -> throw pos.error("JSC1404", "unsupported or partial operator " + b.op());
                };
            }
            case Syntax.Cond c -> {
                Ir.Expr test = need(expr(c.cond(), d), Ty.BOOL), yes = expr(c.then(), d);
                yield new Ir.Cond(test, yes, need(expr(c.otherwise(), d), yes.type()), yes.type(), 0, pos);
            }
            default -> throw pos.error("JSC1404", "expected a pure, total verification predicate");
        };
        if (facts != null) facts.typed.put(e, result);
        return result;
    }
}
