package org.julclang.state.dsl.v2;

import java.math.BigInteger;
import java.util.*;

/** One fresh symbolic execution per route. Only generated identifiers enter the solver. */
final class Symbolic {
    static final class Unsupported extends RuntimeException {
        Unsupported(String reason) { super(reason); }
    }

    record Value(Ty type, String atom, Map<String, Value> fields) {
        Value field(String name) {
            Value value = fields.get(name);
            if (value == null) throw new IllegalStateException("missing field " + name);
            return value;
        }
        String scalar() {
            if (atom == null) throw new Unsupported("scalar required");
            return atom;
        }
    }

    final Ir.Program program;
    final Ir.Method method;
    final Map<String, Value> inputs = new LinkedHashMap<>();
    final Map<String, Value> reads = new LinkedHashMap<>();
    final Map<String, Value> arguments = new LinkedHashMap<>();
    final Map<String, String> signatures = new LinkedHashMap<>();
    private final Map<Ir.Local, Value> locals = new IdentityHashMap<>();
    private final StringBuilder declarations = new StringBuilder("(set-logic QF_LIA)\n");
    private final List<String> guards = new ArrayList<>();
    private final Set<String> activeFns = new HashSet<>();
    private int inputNodes;
    private int calls;
    private int seq;
    private String path = "true";
    record Payment(String active, Value to, Value amount) {}
    final List<Payment> payouts = new ArrayList<>();
    Value state, old, next, params;

    Symbolic(Ir.Program program, Ir.Method method) {
        this.program = program;
        this.method = method;
    }

    BigInteger validityLimit() {
        return program.options().stream().filter(o -> o.name().equals("maxValidityMs"))
                .map(Ir.ContractOption::value).findFirst().orElse(BigInteger.valueOf(3_600_000));
    }

    List<String> assumptions() {
        var facts = new ArrayList<String>();
        facts.add("arbitrary typed inputs, mathematical integers");
        if (program.params() != null) facts.add("fixed symbolic parameters");
        if (!method.reads().isEmpty()) facts.add("typed reads without foreign invariants or ledger linkage");
        if (method.usesCtx()) {
            facts.add("signed caller");
            facts.add("0 < validTo - validFrom <= " + validityLimit() + " ms");
            facts.add("balance independent of ledger");
        }
        facts.add(method.mods().stream().anyMatch(m -> m.name().equals("payable")) ? "received >= 0" : "received = 0");
        for (var mod : method.mods()) if (mod.name().equals("only")) facts.add("signature of " + mod.field());
        return facts;
    }

    void execute() {
        if (program.params() != null) params = input("params", new Ty.Rec(Ir.PARAMS));
        // Owned objects have separate methods and output checks. A direct State writer
        // that admits an object still needs the arriving object and is excluded.
        if (method.owned() != null || method.on() != null) throw new Unsupported("owned state");
        if (method.kind() == Ir.Kind.MIGRATE || method.migration() != null) throw new Unsupported("migration");
        // Reads are typed snapshots. The source model assumes no foreign invariant or ledger linkage.
        for (var read : method.reads()) {
            Value snapshot = reads.computeIfAbsent(read.field(), field -> input("reads." + field, read.local().type));
            locals.put(read.local(), snapshot);
        }
        if (!method.kind().createsInstance()) old = state = input("old", Ty.STATE);
        for (Ir.Local param : method.params()) {
            Value value = input("args." + param.name, param.type);
            arguments.put(param.name, value);
            locals.put(param, value);
        }
        // Signing a field or reading a reference does not require ctxValid in the validator.
        if (method.usesCtx()) {
            guard(signed(input("caller", Ty.KEY)));
            var start = input("validFrom", Ty.INT).scalar();
            var end = input("validTo", Ty.INT).scalar();
            var limit = validityLimit();
            guard("(< " + start + " " + end + ")");
            guard("(<= (- " + end + " " + start + ") " + limit + ")");
        }
        for (Ir.Mod mod : method.mods()) {
            switch (mod.name()) {
                case "open" -> {}
                case "payable" -> guard("(>= " + input("received",Ty.INT).scalar() + " 0)");
                case "after", "before" -> guard(window(mod.name().equals("after"), old.field(mod.field())).scalar());
                case "only" -> guard(signed(old.field(mod.field())));
                default -> throw new Unsupported("modifier " + mod.name());
            }
        }
        next = block(method.body());
        if (next == null || !next.type.equals(Ty.STATE)) throw new Unsupported("non-state result");
    }

    // Mirror Interpreter.outputs. List contents cannot be observed by this fragment. For any
    // admissible length there exists a strictly ascending list of distinct 28-byte keys.
    // Replay constructs exactly such a representative. Never assume this filter for violations.
    List<String> outputFilters() {
        var filters = new ArrayList<String>();
        var pairs = new LinkedHashSet<String>();
        for (var m : program.methods()) for (var mod : m.mods()) {
            if (!mod.name().equals("quorum")) continue;
            if (mod.field().startsWith("params.") ? method.kind().createsInstance() : m.on() == null)
                pairs.add(mod.field());
        }
        for (String pair : pairs) {
            String[] fields = pair.split(" ");
            String length = modField(fields[0]).field("length").scalar();
            String threshold = modField(fields[1]).scalar();
            filters.add("(and (<= 1 " + threshold + ") (<= " + threshold + " " + length + ") (<= "
                    + length + " " + BigInteger.ONE.shiftLeft(224) + "))");
        }
        for (var inv : program.invariants()) if (inv.on() == null) filters.add(invariant(inv, next));
        return filters;
    }

    private Value modField(String name) {
        return name.startsWith("params.") ? params.field(name.substring(7)) : next.field(name);
    }

    private Value window(boolean after, Value threshold) {
        return binary(after ? ">=" : "<=", context(after ? "validFrom" : "validTo"), threshold);
    }

    private Value context(String name) {
        if (name.equals("received") && !inputs.containsKey(name)) return integer(BigInteger.ZERO);
        if (!method.usesCtx()) throw new Unsupported("no context for " + name);
        if (name.equals("balance") && !inputs.containsKey(name)) {
            // The source can observe balance. No relationship to ledger outputs is inferred.
            input(name, Ty.INT);
        }
        if (!inputs.containsKey(name)) throw new Unsupported(name);
        return inputs.get(name);
    }

    private Value paidTo(Value recipient) {
        var total = integer(BigInteger.ZERO);
        for (var pay : payouts) {
            String included = under(pay.active(),equal(pay.to(),recipient));
            total = binary("+",total,choose(included,pay.amount(),integer(BigInteger.ZERO)));
        }
        return total;
    }

    private String symbol() {
        if (++seq > 10000 || declarations.length() > 1_000_000) throw new Unsupported("formula size limit");
        return "v" + seq;
    }

    private static String sort(Ty type) {
        if (type.equals(Ty.BOOL)) return "Bool";
        if (Ty.isBytes(type) || type.equals(Ty.INT)) return "Int";
        throw new Unsupported("type " + Ty.show(type));
    }

    // No observable components. These types may be carried or replaced but never inspected
    // or compared. Replay picks a well-typed representative for each.
    private static boolean passive(Ty type) {
        return type instanceof Ty.Instance || type instanceof Ty.MapT || type instanceof Ty.BigMapT
                || type.equals(Ty.VALUE) || type.equals(Ty.ADDRESS)
                || type.equals(Ty.CREDENTIAL) || type instanceof Ty.ListT l && !(l.elem() instanceof Ty.Prim);
    }

    private static Value option(Ty type, Value present, Value payload) {
        return new Value(type, null, payload == null ? Map.of("present", present)
                : Map.of("present", present, "payload", payload));
    }

    private Value input(String name, Ty type) {
        if (++inputNodes > 10000) throw new Unsupported("input size limit");
        if (passive(type)) return new Value(type, null, Map.of());
        if (type instanceof Ty.ListT) {
            Value length = input(name + ".length", Ty.INT);
            guard("(<= 0 " + length.scalar() + ")");
            return new Value(type, null, Map.of("length", length));
        }
        if (type instanceof Ty.OptT opt)
            return option(type, input(name + ".present", Ty.BOOL), input(name + ".payload", opt.elem()));
        if (type instanceof Ty.EnumT sum) {
            var variants = program.enumType(sum.name()).variantNames();
            var fields = new LinkedHashMap<String, Value>();
            Value tag = input(name + ".#tag", Ty.INT);
            guard("(and (<= 0 " + tag.scalar() + ") (< " + tag.scalar() + " " + variants.size() + "))");
            fields.put("tag", tag);
            for (int i = 0; i < variants.size(); i++)
                fields.put(Integer.toString(i), input(name + "." + variants.get(i), new Ty.Rec(variants.get(i))));
            return new Value(type, null, fields);
        }
        if (type instanceof Ty.Rec record) {
            var fields = new LinkedHashMap<String, Value>();
            program.record(record.name()).fields().forEach((k,t) -> fields.put(k, input(name + "." + k, t)));
            return new Value(type, null, fields);
        }
        String id = symbol();
        declarations.append("(declare-const ").append(id).append(" ").append(sort(type)).append(")\n");
        if (type.equals(Ty.BYTES)) {
            guard("(<= 0 " + id + ")");
        } else if (type.equals(Ty.KEY) || type.equals(Ty.HASH)) {
            guard("(and (<= 0 " + id + ") (< " + id + " " + BigInteger.ONE.shiftLeft(224) + "))");
        }
        Value value = atom(type, id);
        inputs.put(name, value);
        return value;
    }

    static Value atom(Ty type, String term) { return new Value(type, term, Map.of()); }

    private String define(Ty type, String body) {
        String id = symbol();
        declarations.append("(define-fun ").append(id).append(" () ").append(sort(type)).append(" ")
                .append(body).append(")\n");
        return id;
    }

    String signed(Value key) {
        if (!key.type.equals(Ty.KEY)) throw new Unsupported("signer needs a Key");
        String k = key.scalar();
        if (signatures.containsKey(k)) return signatures.get(k);
        if (signatures.size() > 128) throw new Unsupported("signer limit");
        String s = symbol();
        declarations.append("(declare-const ").append(s).append(" Bool)\n");
        signatures.forEach((other, flag) -> guards.add("(=> (= " + k + " " + other + ") (= " + s + " " + flag + "))"));
        signatures.put(k, s);
        return s;
    }

    static String and(List<String> terms) {
        return terms.isEmpty() ? "true" : terms.size() == 1 ? terms.getFirst() : "(and " + String.join(" ", terms) + ")";
    }

    private void guard(String term) {
        guards.add(path.equals("true") ? term : "(=> " + path + " " + term + ")");
    }

    String prelude() {
        return declarations + "(assert " + and(guards) + ")\n";
    }

    String invariant(Ir.Invariant inv, Value subject) {
        state = subject;
        int start = guards.size();
        Value value = block(inv.body());
        if (guards.size() != start) throw new Unsupported("partial invariant " + inv.name());
        return value.scalar();
    }

    String proof(Ir.Proof proof, Value subject) {
        state = subject;
        return expr(proof.predicate()).scalar();
    }

    private Value block(Ir.Block block) {
        for (Ir.Stmt stmt : block.stmts()) {
            switch (stmt) {
                case Ir.Require r -> guard(expr(r.cond()).scalar());
                case Ir.Pay p -> {
                    Value to = expr(p.to()), amount = expr(p.amount());
                    if (!to.type.equals(Ty.KEY) || !amount.type.equals(Ty.INT)) throw new Unsupported("non-key payment");
                    guard("(>= " + amount.scalar() + " 0)");
                    payouts.add(new Payment(path,to,amount));
                }
                case Ir.Let l -> locals.put(l.local(), expr(l.value()));
                case Ir.If branch -> branches(branch.branches(), branch.otherwise());
                default -> throw new Unsupported(stmt.getClass().getSimpleName() + " at line " + stmt.pos().line());
            }
        }
        return block.result() == null ? null : expr(block.result());
    }

    private String under(String parent, String condition) {
        return define(Ty.BOOL, "(and " + parent + " " + condition + ")");
    }

    private Value branches(List<Ir.Branch> branches, Ir.Block otherwise) {
        String saved = path;
        List<String> tests = new ArrayList<>();
        List<Value> arms = new ArrayList<>();
        for (var branch : branches) {
            String test = expr(branch.cond()).scalar();
            String parent = path;
            path = under(parent, test);
            tests.add(test);
            arms.add(block(branch.then()));
            path = under(parent, "(not " + test + ")");
        }
        Value result = otherwise == null ? null : block(otherwise);
        path = saved;
        if (result != null) for (int i = tests.size() - 1; i >= 0; i--)
            result = choose(tests.get(i), arms.get(i), result);
        return result;
    }

    // Widening is implicit in the checked IR, including inside records and conditionals.
    private Value widen(Value value) {
        if (value.type.equals(Ty.BYTES)) return value;
        if (!Ty.isBytes(value.type)) throw new Unsupported("expected bytes");
        return atom(Ty.BYTES, define(Ty.BYTES, "(+ " + ByteRank.FIRST_28 + " " + value.scalar() + ")"));
    }

    private Value asFixed(Ty type, Value source) {
        if (!source.type.equals(Ty.BYTES)) return atom(type, source.scalar());
        String x = source.scalar();
        guard("(and (<= " + ByteRank.FIRST_28 + " " + x + ") (< " + x + " " + ByteRank.AFTER_28 + "))");
        return atom(type, define(type, "(- " + x + " " + ByteRank.FIRST_28 + ")"));
    }

    Value choose(String test, Value yes, Value no) {
        if (Ty.isBytes(yes.type) && !yes.type.equals(no.type)) return choose(test, widen(yes), widen(no));
        if (yes.type instanceof Ty.EnumT) {
            // A constructor literal carries only its own arm. Unselected payloads
            // are unobservable, so no default values are needed for missing arms.
            var fields = new LinkedHashMap<>(yes.fields);
            no.fields.forEach((k,v) -> fields.merge(k, v, (a,b) -> choose(test, a, b)));
            return new Value(yes.type, null, fields);
        }
        if (yes.type instanceof Ty.OptT) {
            Value a = yes.fields.get("payload"), b = no.fields.get("payload");
            return option(yes.type, choose(test, yes.field("present"), no.field("present")),
                    a == null ? b : b == null ? a : choose(test, a, b));
        }
        if (yes.atom != null)
            return atom(yes.type, define(yes.type, "(ite " + test + " " + yes.scalar() + " " + no.scalar() + ")"));
        var fields = new LinkedHashMap<String, Value>();
        yes.fields.forEach((k,v) -> fields.put(k, choose(test, v, no.field(k))));
        return new Value(yes.type, null, fields);
    }

    private String equal(Value left, Value right) {
        if (Ty.isBytes(left.type) && !left.type.equals(right.type)) return equal(widen(left), widen(right));
        if (passive(left.type) || left.type instanceof Ty.ListT)
            throw new Unsupported("content equality of " + Ty.show(left.type));
        if (left.type instanceof Ty.EnumT) {
            var parts = new ArrayList<String>();
            Value tag = left.field("tag");
            parts.add(equal(tag, right.field("tag")));
            left.fields.forEach((k,v) -> {
                if (!k.equals("tag") && right.fields.containsKey(k))
                    parts.add("(=> (= " + tag.scalar() + " " + k + ") " + equal(v, right.field(k)) + ")");
            });
            return and(parts);
        }
        if (left.type instanceof Ty.OptT) {
            String present = equal(left.field("present"), right.field("present"));
            Value a = left.fields.get("payload"), b = right.fields.get("payload");
            if (a == null || b == null) return present;
            return "(and " + present + " (=> " + left.field("present").scalar() + " " + equal(a, b) + "))";
        }
        if (left.atom != null) return "(= " + left.scalar() + " " + right.scalar() + ")";
        var parts = new ArrayList<String>();
        left.fields.forEach((k,v) -> parts.add(equal(v, right.field(k))));
        return and(parts);
    }

    static Value integer(BigInteger i) {
        return atom(Ty.INT, i.signum() < 0 ? "(- " + i.abs() + ")" : i.toString());
    }

    Value unary(String op, Value x) {
        if (op.equals("-") && x.type.equals(Ty.INT) && x.scalar().matches("[0-9]+"))
            return integer(new BigInteger(x.scalar()).negate());
        String operator = switch (op) {
            case "-" -> "-";
            case "!" -> "not";
            default -> throw new Unsupported("operator " + op);
        };
        return atom(x.type, define(x.type, "(" + operator + " " + x.scalar() + ")"));
    }

    Value binary(String op, Value left, Value right) {
        if (op.equals("==") || op.equals("!=")) {
            String eq = equal(left, right);
            return atom(Ty.BOOL, define(Ty.BOOL, op.equals("==") ? eq : "(not " + eq + ")"));
        }
        if (op.equals("*") && left.scalar().startsWith("v") && right.scalar().startsWith("v"))
            throw new Unsupported("nonlinear multiplication");
        String operator = switch (op) {
            case "&&" -> "and";
            case "||" -> "or";
            case "+", "-", "*", "<", "<=", ">", ">=" -> {
                if (!left.type.equals(Ty.INT) || !right.type.equals(Ty.INT)) throw new Unsupported("non-integer " + op);
                yield op;
            }
            default -> throw new Unsupported("operator " + op);
        };
        Ty t = Set.of("+","-","*").contains(op) ? Ty.INT : Ty.BOOL;
        return atom(t, define(t, "(" + operator + " " + left.scalar() + " " + right.scalar() + ")"));
    }

    private Value construct(String name, List<Ir.Expr> values) {
        var fields = new LinkedHashMap<String, Value>();
        int i = 0;
        for (String field : program.record(name).fieldNames()) fields.put(field, expr(values.get(i++)));
        return new Value(new Ty.Rec(name), null, fields);
    }

    private Value expr(Ir.Expr expression) {
        return switch (expression) {
            case Ir.Lit l -> {
                if (l.value() instanceof BigInteger n) yield integer(n);
                if (l.value() instanceof Boolean b) yield atom(Ty.BOOL, b.toString());
                if (Ty.isBytes(l.type()) && l.value() instanceof byte[] bytes) {
                    if (bytes.length > 4096) throw new Unsupported("byte literal size limit");
                    if (l.type().equals(Ty.BYTES)) yield atom(Ty.BYTES, ByteRank.encode(bytes).toString());
                    if (bytes.length == 28) yield atom(l.type(), new BigInteger(1, bytes).toString());
                }
                throw new Unsupported("literal " + Ty.show(l.type()));
            }
            case Ir.BigEmpty b -> new Value(b.type(), null, Map.of());
            case Ir.MapEmpty m -> new Value(m.type(), null, Map.of());
            case Ir.ListLit l -> {
                if (!l.items().isEmpty() || l.rest() != null) throw new Unsupported("nonempty list literal");
                yield new Value(l.type(), null, passive(l.type()) ? Map.of() : Map.of("length", integer(BigInteger.ZERO)));
            }
            case Ir.ListProp l -> {
                Value list = expr(l.list());
                if (passive(list.type)) throw new Unsupported("list of composite elements");
                Value length = list.field("length");
                yield switch (l.op()) {
                    case "length" -> length;
                    case "isEmpty" -> binary("==", length, integer(BigInteger.ZERO));
                    default -> throw new Unsupported("list " + l.op());
                };
            }
            case Ir.NoneLit n -> option(n.type(), atom(Ty.BOOL, "false"), null);
            case Ir.SomeOf c -> option(c.type(), atom(Ty.BOOL, "true"), expr(c.value()));
            case Ir.Coalesce c -> {
                Value opt = expr(c.option());
                String present = opt.field("present").scalar(), saved = path;
                path = under(saved, "(not " + present + ")");
                Value fallback = expr(c.dflt());
                path = saved;
                Value payload = opt.fields.get("payload");
                yield payload == null ? fallback : choose(present, payload, fallback);
            }
            case Ir.StateRef r -> state;
            case Ir.StateField f -> state.field(f.field());
            case Ir.GetField f -> expr(f.target()).field(f.field());
            case Ir.LocalRef l -> Objects.requireNonNull(locals.get(l.local()));
            case Ir.CallFn c -> {
                Ir.Fn fn = program.fn(c.fn());
                var args = c.args().stream().map(this::expr).toList();
                if (!activeFns.add(c.fn())) throw new Unsupported("recursive helper " + c.fn());
                if (++calls > 1000 || activeFns.size() > 64) throw new Unsupported("helper expansion limit");
                // Locals have declaration identity. A nonrecursive call cannot overwrite a live frame.
                for (int i = 0; i < args.size(); i++) locals.put(fn.params().get(i), args.get(i));
                Value result = block(fn.body());
                activeFns.remove(c.fn());
                yield result;
            }
            case Ir.Prelude p -> switch (p.op()) {
                case "asKey", "asHash" -> asFixed(p.type(), expr(p.args().getFirst()));
                case "min", "max" -> {
                    Value a = expr(p.args().getFirst()), b = expr(p.args().getLast());
                    yield choose(binary(p.op().equals("min") ? "<" : ">", a, b).scalar(), a, b);
                }
                case "abs" -> {
                    Value a = expr(p.args().getFirst());
                    yield choose(binary("<", a, integer(BigInteger.ZERO)).scalar(), unary("-", a), a);
                }
                case "old" -> old;
                case "next" -> next;
                case "paidTo" -> paidTo(expr(p.args().getFirst()));
                case "signedBy" -> atom(Ty.BOOL, signed(expr(p.args().getFirst())));
                default -> throw new Unsupported(p.op());
            };
            case Ir.CtxRef c -> context(c.name());
            case Ir.TimePred t -> window(t.after(),expr(t.threshold()));
            case Ir.ParamsRef r -> params.field(r.field());
            case Ir.New n -> construct(n.record(), n.values());
            case Ir.Variant v -> {
                int tag = program.enumType(v.enumName()).tag(v.variant());
                yield new Value(v.type(), null, Map.of("tag", integer(BigInteger.valueOf(tag)),
                        Integer.toString(tag), construct(v.variant(), v.values())));
            }
            case Ir.Neg n -> unary("-", expr(n.operand()));
            case Ir.Not n -> unary("!", expr(n.operand()));
            case Ir.Arith a -> binary(a.op(), expr(a.left()), expr(a.right()));
            case Ir.Compare c -> binary(c.op(), expr(c.left()), expr(c.right()));
            case Ir.Equals e -> binary(e.negate() ? "!=" : "==", expr(e.left()), expr(e.right()));
            case Ir.Logic l -> {
                Value left = expr(l.left());
                String saved = path;
                path = under(saved, l.op().equals("&&") ? left.scalar() : "(not " + left.scalar() + ")");
                Value right = expr(l.right());
                path = saved;
                yield binary(l.op(), left, right);
            }
            case Ir.Cond c -> {
                String saved = path;
                String test = expr(c.cond()).scalar();
                path = under(saved, test);
                Value a = expr(c.then());
                path = under(saved, "(not " + test + ")");
                Value b = expr(c.otherwise());
                path = saved;
                yield choose(test, a, b);
            }
            case Ir.IfValue c -> branches(c.branches(), c.otherwise());
            case Ir.BlockValue b -> block(b.block());
            default -> throw new Unsupported(expression.getClass().getSimpleName() + " at line " + expression.pos().line());
        };
    }
}
