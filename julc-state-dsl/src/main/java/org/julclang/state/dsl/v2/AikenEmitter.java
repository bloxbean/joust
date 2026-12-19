package org.julclang.state.dsl.v2;

import java.math.BigInteger;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Lowers a checked {@link Ir.Program} to Aiken (ADR-0026 D3): the contract's own types ({@code types.ak}) and one function
 * per init, action, destroy and view, with the same arguments and result as the Java method the {@link JavaEmitter}
 * writes, plus the contract's fns ({@code transitions.ak}). The validator ({@code AikenValidatorGenerator}, in the
 * processor) re-runs these functions, as JuLC's validator re-runs the Java ones. A function of the IR only, run after
 * {@link AikenGate#check}: nothing here fails on user input.
 * <p>
 * Semantics follow the Java lowering (and the reference {@link Interpreter}), not Aiken's habits:
 * <ul>
 *   <li>Wire identity (ADR-0018 D5, ADR-0026 I1): records are Aiken records (one constructor, tag 0, fields in
 *       declaration order), enums Aiken sum types (constructors in declaration order), Option and Bool Aiken's own
 *       (Some = Constr 0, None = Constr 1; False = Constr 0, True = Constr 1), as the Java lowering encodes them.</li>
 *   <li>Requires are {@code expect or { c, fail @"key" }} with the same messages as the Java lowering, and every generated
 *       check has the same key ({@link MessageKeys}), so a refusal names the same key on both backends (I8).</li>
 *   <li>Payouts accumulate as the Java does: {@code payout.add} prepends, a zero amount is skipped and a negative one
 *       refused ({@code #pay:}), and the list is reversed at the end unless the method pays at most once.</li>
 *   <li><b>Strictness.</b> Aiken's optimizer inlines a binding (or an inlined function's parameter) that is used once
 *       into the place it is used, which may be a lazy branch or a point after a later {@code expect}: a failing value
 *       would then fail later, or not at all. The Java lowering (and the interpreter) evaluate every {@code const} and
 *       every argument where it is written. So a binding whose value can fail and that is read once is forced where it is
 *       bound ({@code expect x == x}), and a call's arguments that can fail are bound and forced first.</li>
 *   <li><b>Ranges</b> are never built: {@code range(a, b)} with {@code any/all/filter/map/fold} or {@code for} calls the
 *       support library's walkers ({@code jlist.range_any … range_fold}, the accumulator first).</li>
 *   <li><b>Constant slices.</b> Aiken v1.1.23 panics (a compiler crash, TryFromBigIntError) when its optimizer folds a
 *       {@code sliceByteString} whose arguments are all constants and an integer one exceeds 64 bits, even on the branch
 *       the support library's domain check never takes. When the bytes of a slice, take or drop may be known at compile
 *       time ({@link #runtime}), its integer arguments go through {@code j__opaque} (the identity, recursive, so never
 *       folded): the program compiles and refuses at run time with the Java lowering's message.</li>
 * </ul>
 */
final class AikenEmitter {

    /** The words that start every generated Aiken module's header. */
    static final String HEADER = "GENERATED from %s by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.";

    /** A parameter of a generated function: the Java method's parameter it stands for, by position. */
    record Param(String java, Ty type, String aiken) {}

    /**
     * A generated transition: the {@code .jsc} method, its kind, the Aiken function, its parameters in order (the state
     * first, then the method's, then {@code ctx}), whether it takes {@code Ctx}, and its result: {@code state},
     * {@code outcome} (the next state and the payouts), {@code payouts} or {@code value} (a view's).
     */
    record Function(String method, Ir.Kind kind, String function, List<Param> params, boolean hasCtx, String returns, Ty result) {}

    /** The emitted modules, the transitions, and every message the Aiken code can trace (directly or in an adapter). */
    record Emitted(String modulePath, String typesAk, String transitionsAk, List<Function> functions, Set<String> messages,
                   boolean outcome) {}

    private final Ir.Program p;
    private final AikenNames names;
    private final String file;
    private final Map<String, String> redeemers;
    /** How often each local is read (identity), as written in the emitted Aiken. */
    private final IdentityHashMap<Ir.Local, Integer> uses = new IdentityHashMap<>();
    /**
     * For {@link #runtime}: the locals whose values come from the transaction (a method's parameters) or from a loop the
     * optimizer does not unroll (for, lambda parameters), and each const's and match binding's defining expression. A
     * fn's parameters are neither: a call with constants may be inlined.
     */
    private final Set<Ir.Local> opened = Collections.newSetFromMap(new IdentityHashMap<>());
    private final IdentityHashMap<Ir.Local, Ir.Expr> defs = new IdentityHashMap<>();
    private final LinkedHashMap<String, String> helpers = new LinkedHashMap<>();
    private final Set<String> messages = new TreeSet<>();
    private int counter;
    // The method being emitted.
    private String redeemer;
    private Map<String, Map<Syntax.Pos, Integer>> ordinals = Map.of();
    private Set<String> once = Set.of();

    private AikenEmitter(Ir.Program p) {
        this.p = p;
        this.names = new AikenNames(p);
        this.file = p.fileName();
        this.redeemers = MessageKeys.redeemers(p);
    }

    /** Emits {@code p}, which {@link AikenGate#check} accepted. */
    static Emitted emit(Ir.Program p) {
        return new AikenEmitter(p).run();
    }

    private Emitted run() {
        countUses();
        String module = AikenNames.modulePath(p.pkg(), p.name());
        var body = new StringBuilder();
        var functions = new ArrayList<Function>();
        boolean outcome = false;
        for (Ir.Method m : p.methods()) {
            functions.add(method(m, body));
            if (m.kind() == Ir.Kind.ACTION && "Outcome".equals(Effects.actionRecord(p, m))) outcome = true;
        }
        for (Ir.Fn f : p.fns()) fn(f, body);
        for (String h : helpers.values()) body.append(h);
        String types = types(outcome);
        String transitions = header("transitions", "one function per init, action, destroy and view of the .jsc, in source order,"
                + " each with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The"
                + " validator re-runs them; authorisation and every transaction check live in the validator, as in the Java"
                + " lowering.") + imports(body.toString(), module) + "\n" + body;
        return new Emitted(module, types, transitions.stripTrailing() + "\n", List.copyOf(functions), Collections.unmodifiableSet(messages),
                outcome);
    }

    private String header(String what, String text) {
        var out = new StringBuilder("//// ").append(String.format(HEADER, file)).append("\n////\n");
        for (String line : wrap(p.name() + "'s " + what + ": " + text, 112)) out.append("//// ").append(line).append("\n");
        return out.append("\n").toString();
    }

    private static List<String> wrap(String text, int width) {
        var out = new ArrayList<String>();
        var line = new StringBuilder();
        for (String w : text.split(" ")) {
            if (line.length() > 0 && line.length() + 1 + w.length() > width) {
                out.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) line.append(' ');
            line.append(w);
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    private String mark(Syntax.Pos pos) {
        return file + ":" + pos.line() + ":" + pos.col();
    }

    // ------------------------------------------------------------------ types.ak

    private String types(boolean outcome) {
        var out = new StringBuilder(header("types", "the state, records and enums, each with the encoding of the Java type the"
                + " .jsc lowering generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script"
                + " unchanged."));
        if (outcome) out.append("use joust/payout.{Payout}\n\n");
        out.append("/// ").append(mark(p.state().pos())).append(" The state.\n");
        out.append(record("State", p.state()));
        for (Ir.RecordType r : p.records().values()) {
            out.append("/// ").append(mark(r.pos())).append("\n").append(record(r.name(), r));
        }
        for (Ir.EnumType e : p.enums().values()) {
            out.append("/// ").append(mark(e.pos())).append(" Constructors in declaration order (their tags).\n");
            out.append("pub type ").append(e.name()).append(" {\n");
            for (Ir.RecordType v : e.variants().values()) {
                out.append("  ").append(v.name());
                if (!v.fields().isEmpty()) out.append(" { ").append(String.join(", ", fields(v))).append(" }");
                out.append("\n");
            }
            out.append("}\n\n");
        }
        if (outcome) {
            out.append("/// (generated) What an action that pays returns: the next state and its payouts in source order (the Java"
                    + " lowering's Outcome).\npub type Outcome {\n  state: State,\n  payouts: List<Payout>,\n}\n\n");
        }
        return out.toString().stripTrailing() + "\n";
    }

    private List<String> fields(Ir.RecordType r) {
        var out = new ArrayList<String>();
        r.fields().forEach((n, t) -> out.add(AikenNames.field(n) + ": " + type(t)));
        return out;
    }

    private String record(String name, Ir.RecordType r) {
        if (r.fields().isEmpty()) return "pub type " + name + " {\n  " + name + "\n}\n\n";
        var out = new StringBuilder("pub type ").append(name).append(" {\n");
        for (String f : fields(r)) out.append("  ").append(f).append(",\n");
        return out.append("}\n\n").toString();
    }

    /** The Aiken type of a {@code .jsc} type (M1's: the gate refused the others). */
    static String type(Ty t) {
        return switch (t) {
            case Ty.Prim pr -> switch (pr.name()) {
                case "Int" -> "Int";
                case "Bool" -> "Bool";
                default -> "ByteArray";
            };
            case Ty.ListT l -> "List<" + type(l.elem()) + ">";
            case Ty.OptT o -> "Option<" + type(o.elem()) + ">";
            case Ty.Rec r -> r.name();
            case Ty.EnumT e -> e.name();
            case Ty.MapT m -> throw new IllegalStateException("not ported: " + Ty.show(t));
            case Ty.BigMapT m -> throw new IllegalStateException("not ported: " + Ty.show(t));
            case Ty.Ledger l -> throw new IllegalStateException("not ported: " + Ty.show(t));
            case Ty.Instance i -> throw new IllegalStateException("not ported: " + Ty.show(t));
            case Ty.DepositT d -> throw new IllegalStateException("not ported: " + Ty.show(t));
            case Ty.Gov g -> throw new IllegalStateException("not ported: " + Ty.show(t));
            case Ty.LedgerMapT m -> throw new IllegalStateException("not ported: " + Ty.show(t));
        };
    }

    // ------------------------------------------------------------------ imports

    private static final Pattern STRING = Pattern.compile("@\"(?:[^\"\\\\]|\\\\.)*\"");

    /** The imports the body needs: each module alias it calls through, each type it names (Aiken warns on an unused one). */
    private String imports(String body, String module) {
        var code = new StringBuilder();
        for (String line : body.split("\n")) {
            int c = line.indexOf("//");
            code.append(c >= 0 ? line.substring(0, c) : line).append("\n");
        }
        String text = STRING.matcher(code).replaceAll("@\"\"");
        var lines = new TreeSet<String>();
        for (var e : AikenStd.MODULES.entrySet()) {
            if (e.getKey().equals("payout")) continue;
            if (Pattern.compile("\\b" + e.getKey() + "\\.").matcher(text).find()) lines.add("use " + e.getValue());
        }
        if (Pattern.compile("\\bCtx\\b").matcher(text).find()) lines.add("use joust/context.{Ctx}");
        boolean payoutAlias = Pattern.compile("\\bpayout\\.").matcher(text).find(), payoutType = Pattern.compile("\\bPayout\\b").matcher(text).find();
        if (payoutAlias || payoutType) lines.add("use joust/payout" + (payoutType ? ".{Payout}" : ""));
        var own = new TreeSet<String>();
        var candidates = new ArrayList<String>(List.of("State", "Outcome"));
        candidates.addAll(p.records().keySet());
        for (Ir.EnumType e : p.enums().values()) {
            candidates.add(e.name());
            candidates.addAll(e.variants().keySet());
        }
        for (String n : candidates) if (Pattern.compile("\\b" + n + "\\b").matcher(text).find()) own.add(n);
        if (!own.isEmpty()) lines.add("use " + module + "/types.{" + String.join(", ", own) + "}");
        return String.join("\n", lines) + "\n";
    }

    // ------------------------------------------------------------------ uses and strictness

    /** Counts each local's reads in every body (a checked parameter is read once more, by its check). */
    private void countUses() {
        for (Ir.Method m : p.methods()) {
            opened.addAll(m.params());
            new Counter().block(m.body());
            for (Ir.Local l : m.checked()) uses.merge(l, 1, Integer::sum);
        }
        for (Ir.Fn f : p.fns()) new Counter().block(f.body());
    }

    private final class Counter {
        void block(Ir.Block b) {
            if (b == null) return;
            for (Ir.Stmt s : b.stmts()) stmt(s);
            if (b.result() != null) expr(b.result());
        }

        void stmt(Ir.Stmt s) {
            switch (s) {
                case Ir.Let l -> {
                    defs.put(l.local(), l.value());
                    expr(l.value());
                }
                case Ir.Require r -> expr(r.cond());
                case Ir.Pay y -> {
                    expr(y.to());
                    expr(y.amount());
                }
                case Ir.If i -> {
                    for (Ir.Branch b : i.branches()) {
                        expr(b.cond());
                        block(b.then());
                    }
                    block(i.otherwise());
                }
                case Ir.For f -> {
                    opened.add(f.var());
                    expr(f.list());
                    block(f.body());
                }
                case Ir.MatchStmt m -> {
                    expr(m.scrutinee());
                    m.arms().forEach(a -> {
                        a.binds().forEach(b -> defs.put(b, m.scrutinee()));
                        block(a.body());
                    });
                }
                case Ir.Send x -> throw new IllegalStateException("not ported");
                case Ir.Mint x -> throw new IllegalStateException("not ported");
                case Ir.Accept x -> throw new IllegalStateException("not ported");
                case Ir.Emit x -> throw new IllegalStateException("not ported");
                case Ir.Deposit x -> throw new IllegalStateException("not ported");
            }
        }

        void expr(Ir.Expr e) {
            // Every node the gate allows, read through JavaEmitter.Free's walk would also name refused ones; this walk
            // counts LocalRef occurrences only, so it reuses the generic children.
            switch (e) {
                case Ir.LocalRef r -> uses.merge(r.local(), 1, Integer::sum);
                case Ir.BlockValue b -> block(b.block());
                case Ir.IfValue i -> {
                    for (Ir.Branch b : i.branches()) {
                        expr(b.cond());
                        block(b.then());
                    }
                    block(i.otherwise());
                }
                case Ir.Hof h -> {
                    opened.add(h.x());
                    expr(h.list());
                    block(h.body());
                }
                case Ir.Fold f -> {
                    opened.add(f.x());
                    opened.add(f.acc());
                    expr(f.list());
                    expr(f.init());
                    block(f.body());
                }
                case Ir.Match m -> {
                    expr(m.scrutinee());
                    m.arms().forEach(a -> {
                        a.binds().forEach(b -> defs.put(b, m.scrutinee()));
                        block(a.body());
                    });
                }
                default -> children(e).forEach(this::expr);
            }
        }
    }

    /** The sub-expressions of a node without blocks (the gate's M1 nodes). */
    private static List<Ir.Expr> children(Ir.Expr e) {
        return switch (e) {
            case Ir.Lit l -> List.of();
            case Ir.LocalRef r -> List.of();
            case Ir.StateRef s -> List.of();
            case Ir.StateField s -> List.of();
            case Ir.CtxRef c -> List.of();
            case Ir.NoneLit n -> List.of();
            case Ir.SomeOf s -> List.of(s.value());
            case Ir.GetField g -> List.of(g.target());
            case Ir.New n -> n.values();
            case Ir.CallFn c -> c.args();
            case Ir.CallStd c -> c.args();
            case Ir.Prelude c -> c.args();
            case Ir.TimePred t -> List.of(t.threshold());
            case Ir.ListLit l -> {
                var out = new ArrayList<>(l.items());
                if (l.rest() != null) out.add(l.rest());
                yield out;
            }
            case Ir.Neg n -> List.of(n.operand());
            case Ir.Not n -> List.of(n.operand());
            case Ir.Arith a -> List.of(a.left(), a.right());
            case Ir.Compare c -> List.of(c.left(), c.right());
            case Ir.Equals q -> List.of(q.left(), q.right());
            case Ir.Logic l -> List.of(l.left(), l.right());
            case Ir.Cond c -> List.of(c.cond(), c.then(), c.otherwise());
            case Ir.Coalesce c -> List.of(c.option(), c.dflt());
            case Ir.ListProp l -> List.of(l.list());
            case Ir.Concat c -> List.of(c.left(), c.right());
            case Ir.Contains c -> List.of(c.list(), c.value());
            case Ir.Variant v -> v.values();
            case Ir.Range r -> List.of(r.from(), r.to());
            case Ir.ListArg l -> List.of(l.list(), l.arg());
            case Ir.BlockValue b -> throw new IllegalStateException("a block node");
            case Ir.IfValue i -> throw new IllegalStateException("a block node");
            case Ir.Hof h -> throw new IllegalStateException("a block node");
            case Ir.Fold f -> throw new IllegalStateException("a block node");
            case Ir.Match m -> throw new IllegalStateException("a block node");
            case Ir.CallJava c -> throw new IllegalStateException("not ported");
            case Ir.MapEmpty m -> throw new IllegalStateException("not ported");
            case Ir.MapOp m -> throw new IllegalStateException("not ported");
            case Ir.MapHof m -> throw new IllegalStateException("not ported");
            case Ir.MapFold m -> throw new IllegalStateException("not ported");
            case Ir.BigEmpty m -> throw new IllegalStateException("not ported");
            case Ir.BigOp m -> throw new IllegalStateException("not ported");
            case Ir.FundsRef f -> throw new IllegalStateException("not ported");
            case Ir.LedgerOp o -> throw new IllegalStateException("not ported");
            case Ir.ParamsRef r -> throw new IllegalStateException("not ported");
            case Ir.DepositField d -> throw new IllegalStateException("not ported");
        };
    }

    /** Whether evaluating {@code e} can fail on well-typed values (a check, a division, a call). Conservative. */
    static boolean mayFail(Ir.Expr e) {
        return switch (e) {
            case Ir.CallFn c -> true;
            case Ir.ListArg l -> true;
            case Ir.CallStd c -> AikenStd.row(c.binding()).mayFail() || anyFails(c.args());
            case Ir.Prelude c -> AikenStd.PRELUDE.get(c.op()).mayFail() || anyFails(c.args());
            // A division fails on a zero divisor only: a non-zero literal one cannot.
            case Ir.Arith a -> (a.op().equals("/") || a.op().equals("%")) && !(a.right() instanceof Ir.Lit l && l.value() instanceof BigInteger v
                    && v.signum() != 0) || mayFail(a.left()) || mayFail(a.right());
            case Ir.BlockValue b -> mayFail(b.block());
            case Ir.IfValue i -> {
                boolean f = mayFail(i.otherwise());
                for (Ir.Branch b : i.branches()) f |= mayFail(b.cond()) || mayFail(b.then());
                yield f;
            }
            case Ir.Hof h -> mayFail(h.list()) || mayFail(h.body());
            case Ir.Fold f -> mayFail(f.list()) || mayFail(f.init()) || mayFail(f.body());
            case Ir.Match m -> mayFail(m.scrutinee()) || m.arms().stream().anyMatch(a -> mayFail(a.body()));
            default -> anyFails(children(e));
        };
    }

    private static boolean anyFails(List<Ir.Expr> es) {
        for (Ir.Expr x : es) if (mayFail(x)) return true;
        return false;
    }

    private static boolean mayFail(Ir.Block b) {
        if (b == null) return false;
        for (Ir.Stmt s : b.stmts()) {
            boolean f = switch (s) {
                case Ir.Let l -> mayFail(l.value());
                case Ir.Require r -> true;
                case Ir.Pay y -> true;
                case Ir.If i -> true;
                case Ir.For x -> true;
                case Ir.MatchStmt x -> true;
                case Ir.Send x -> true;
                case Ir.Mint x -> true;
                case Ir.Accept x -> true;
                case Ir.Emit x -> true;
                case Ir.Deposit x -> true;
            };
            if (f) return true;
        }
        return b.result() != null && mayFail(b.result());
    }

    /** Whether evaluating an expression cannot fail and costs nothing to repeat: a name, a field read, a literal (Java's total()). */
    private static boolean total(Ir.Expr e) {
        return switch (e) {
            case Ir.Lit l -> true;
            case Ir.LocalRef r -> true;
            case Ir.StateField f -> true;
            case Ir.CtxRef c -> true;
            case Ir.GetField g -> total(g.target());
            default -> false;
        };
    }

    private String local(Ir.Local l) {
        return names.local(l.name, uses.getOrDefault(l, 0) > 0);
    }

    private String fresh(String base) {
        return "j__" + base + (++counter);
    }

    /** {@code let name = value}, forced when the value can fail and the name is read once (see the class comment). */
    private void let(StringBuilder out, String ind, String name, String value, boolean mayFail, int reads) {
        if (name.startsWith("_")) {
            // Never read (the checker refuses an unused const, so only defensively): Aiken drops an unused let, not an expect.
            out.append(ind).append(mayFail ? "expect _ = " : "let " + name + " = ").append(value).append("\n");
            return;
        }
        out.append(ind).append("let ").append(name).append(" = ").append(value).append("\n");
        if (mayFail && reads == 1) out.append(ind).append("expect ").append(name).append(" == ").append(name).append("\n");
    }

    // ------------------------------------------------------------------ methods and fns

    private static boolean reachesPay(List<Ir.Stmt> ss) {
        var f = new JavaEmitter.Free();
        for (Ir.Stmt s : ss) f.stmt(s);
        return f.kinds.contains("pay");
    }

    // Exhaustive over Ir.Stmt, as JavaEmitter.countEffects: a pay counted once and in no loop needs no reverse.
    private static void countPays(List<Ir.Stmt> ss, Map<String, Integer> n, boolean loop) {
        for (Ir.Stmt s : ss) {
            switch (s) {
                case Ir.Pay x -> n.merge("pay", loop ? 2 : 1, Integer::sum);
                case Ir.If i -> {
                    for (Ir.Branch b : i.branches()) countPays(b.then().stmts(), n, loop);
                    if (i.otherwise() != null) countPays(i.otherwise().stmts(), n, loop);
                }
                case Ir.MatchStmt ms -> ms.arms().forEach(a -> countPays(a.body().stmts(), n, loop));
                case Ir.For f -> countPays(f.body().stmts(), n, true);
                case Ir.Let x -> { }
                case Ir.Require x -> { }
                case Ir.Send x -> { }
                case Ir.Mint x -> { }
                case Ir.Accept x -> { }
                case Ir.Emit x -> { }
                case Ir.Deposit x -> { }
            }
        }
    }

    private static final String NONE = "[]";

    private Function method(Ir.Method m, StringBuilder out) {
        var counts = new HashMap<String, Integer>();
        countPays(m.body().stmts(), counts, false);
        once = counts.getOrDefault("pay", 0) == 1 ? Set.of("pay") : Set.of();
        redeemer = MessageKeys.redeemer(p, redeemers, m);
        ordinals = MessageKeys.ordinals(m.body());
        var free = Effects.usage(m);
        var params = new ArrayList<Param>();
        var sig = new ArrayList<String>();
        if (!m.kind().creates()) {
            String s = free.state ? "state" : "_state";
            params.add(new Param("s__", Ty.STATE, s));
            sig.add(s + ": State");
        }
        for (Ir.Local l : m.params()) {
            String n = local(l);
            params.add(new Param(l.name, l.type, n));
            sig.add(n + ": " + type(l.type));
        }
        if (m.usesCtx()) {
            String c = free.ctx ? "ctx" : "_ctx";
            params.add(new Param("ctx", null, c));
            sig.add(c + ": Ctx");
        }
        var stmts = new StringBuilder();
        String ind = "  ";
        for (Ir.Local l : m.checked()) {
            String k = MessageKeys.key("input", redeemer, MessageKeys.inputField(m, l));
            messages.add(k);
            require(stmts, ind, check(l.type, local(l)), k);
        }
        boolean pays = m.kind() == Ir.Kind.ACTION && Effects.kinds(m).contains("pay") || m.kind() == Ir.Kind.DESTROY;
        Acc acc = pays ? new Acc(NONE) : null;
        stmts(m.body().stmts(), stmts, ind, acc);
        String ret, returns;
        Ty result = null;
        switch (m.kind()) {
            case INIT -> {
                ret = "State";
                returns = "state";
                result = Ty.STATE;
                stmts.append(ind).append(ex(m.body().result(), ind)).append("\n");
            }
            case ACTION -> {
                result = Ty.STATE;
                if (Effects.actionRecord(p, m) == null) {
                    ret = "State";
                    returns = "state";
                    stmts.append(ind).append(ex(m.body().result(), ind)).append("\n");
                } else {
                    ret = "Outcome";
                    returns = "outcome";
                    stmts.append(ind).append("Outcome { state: ").append(ex(m.body().result(), ind)).append(", payouts: ")
                            .append(finalPayouts(acc)).append(" }\n");
                }
            }
            case DESTROY -> {
                ret = "List<Payout>";
                returns = "payouts";
                stmts.append(ind).append(finalPayouts(acc)).append("\n");
            }
            case VIEW -> {
                ret = type(m.resultType());
                returns = "value";
                result = m.resultType();
                stmts.append(ind).append(ex(m.body().result(), ind)).append("\n");
            }
            default -> throw new IllegalStateException("not ported: " + m.kind());
        }
        String fname = names.fn(m.name());
        out.append("/// ").append(mark(m.pos())).append(" ").append(describe(m)).append("\n");
        out.append("pub fn ").append(fname).append("(").append(String.join(", ", sig)).append(") -> ").append(ret).append(" {\n")
                .append(stmts).append("}\n\n");
        return new Function(m.name(), m.kind(), fname, List.copyOf(params), m.usesCtx(), returns, result);
    }

    /** The payouts a method returns: in source order (reversed, as Java reverses them), unless it pays at most once. */
    private String finalPayouts(Acc acc) {
        if (acc.cur.equals(NONE) || once.contains("pay")) return acc.cur;
        return "list.reverse(" + acc.cur + ")";
    }

    private static String describe(Ir.Method m) {
        var ps = new ArrayList<String>();
        for (Ir.Local l : m.params()) ps.add(l.name + ": " + Ty.show(l.type));
        String k = switch (m.kind()) {
            case INIT -> "init";
            case ACTION -> "action";
            case DESTROY -> "destroy";
            case VIEW -> "view";
            default -> m.kind().name().toLowerCase();
        };
        String head = "`" + (m.kind() == Ir.Kind.INIT ? "init" : k + " " + m.name()) + "(" + String.join(", ", ps) + ")";
        if (m.kind() == Ir.Kind.VIEW) head += ": " + Ty.show(m.resultType());
        var mods = new ArrayList<String>();
        for (Ir.Mod mod : m.mods()) mods.add(mod.field() == null ? mod.name() : mod.name() + " " + mod.field());
        return head + (mods.isEmpty() ? "" : " " + String.join(" ", mods)) + "`";
    }

    private void fn(Ir.Fn f, StringBuilder out) {
        redeemer = null;
        ordinals = Map.of();
        once = Set.of();
        var sig = new ArrayList<String>();
        for (Ir.Local l : f.params()) sig.add(local(l) + ": " + type(l.type));
        var stmts = new StringBuilder();
        stmts(f.body().stmts(), stmts, "  ", null);
        stmts.append("  ").append(ex(f.body().result(), "  ")).append("\n");
        out.append("/// ").append(mark(f.pos())).append(" `fn ").append(f.name()).append("`\n");
        out.append("pub fn ").append(names.fn(f.name())).append("(").append(String.join(", ", sig)).append(") -> ").append(type(f.ret()))
                .append(" {\n").append(stmts).append("}\n\n");
    }

    // ------------------------------------------------------------------ statements

    /** The payouts threaded so far (a variable, or {@code []}). */
    private static final class Acc {
        String cur;

        Acc(String cur) {
            this.cur = cur;
        }
    }

    private void require(StringBuilder out, String ind, String cond, String message) {
        out.append(ind).append("expect or {\n").append(ind).append("    ").append(cond).append(",\n").append(ind).append("    fail @")
                .append(str(message)).append(",\n").append(ind).append("  }\n");
    }

    private void stmts(List<Ir.Stmt> ss, StringBuilder out, String ind, Acc acc) {
        for (Ir.Stmt s : ss) {
            out.append(ind).append("// ").append(mark(s.pos())).append("\n");
            switch (s) {
                case Ir.Let l -> let(out, ind, local(l.local()), ex(l.value(), ind), mayFail(l.value()), uses.getOrDefault(l.local(), 0));
                case Ir.Require r -> {
                    messages.add(r.message());
                    require(out, ind, ex(r.cond(), ind + "    "), r.message());
                }
                case Ir.Pay y -> pay(y, out, ind, acc);
                case Ir.If i -> ifStmt(i, out, ind, acc);
                case Ir.For f -> forStmt(f, out, ind, acc);
                case Ir.MatchStmt m -> matchStmt(m, out, ind, acc);
                case Ir.Send x -> throw new IllegalStateException("not ported");
                case Ir.Mint x -> throw new IllegalStateException("not ported");
                case Ir.Accept x -> throw new IllegalStateException("not ported");
                case Ir.Emit x -> throw new IllegalStateException("not ported");
                case Ir.Deposit x -> throw new IllegalStateException("not ported");
            }
        }
    }

    /**
     * {@code pay(to, amount)}: both arguments left to right (a recipient that cannot fail is read where it is used, as the
     * Java lowering does); a negative amount refused ({@code #pay:}), zero skipped, else prepended.
     */
    private void pay(Ir.Pay y, StringBuilder out, String ind, Acc acc) {
        String to = ex(y.to(), ind);
        if (!total(y.to())) {
            String t = fresh("to");
            let(out, ind, t, to, mayFail(y.to()), 1);
            to = t;
        }
        String a = fresh("amount"), np = fresh("payouts");
        out.append(ind).append("let ").append(a).append(" = ").append(ex(y.amount(), ind)).append("\n");
        String k = MessageKeys.key("pay", redeemer, ordinals.get("pay").get(y.pos()));
        messages.add(k);
        require(out, ind, a + " >= 0", k);
        out.append(ind).append("let ").append(np).append(" = if ").append(a).append(" == 0 {\n").append(ind).append("    ").append(acc.cur)
                .append("\n").append(ind).append("  } else {\n").append(ind).append("    payout.add(").append(acc.cur).append(", ").append(to)
                .append(", ").append(a).append(")\n").append(ind).append("  }\n");
        acc.cur = np;
    }

    /**
     * An if statement: with payouts in an arm, a value (each arm's payouts) bound to the next payouts; without, its arms
     * run for their checks and end in {@code True} (an {@code expect} of the chain), so only the taken arm runs (D6).
     */
    private void ifStmt(Ir.If i, StringBuilder out, String ind, Acc acc) {
        var blocks = new ArrayList<Ir.Block>();
        for (Ir.Branch b : i.branches()) blocks.add(b.then());
        if (i.otherwise() != null) blocks.add(i.otherwise());
        boolean fx = acc != null && blocks.stream().anyMatch(b -> reachesPay(b.stmts()));
        String inner = ind + "  ";
        var code = new StringBuilder();
        for (int k = 0; k < i.branches().size(); k++) {
            Ir.Branch b = i.branches().get(k);
            code.append(k == 0 ? "if " : " else if ").append(ex(b.cond(), ind)).append(" {\n");
            armBlock(b.then(), code, inner, fx, acc);
            code.append(ind).append("}");
        }
        code.append(" else {\n");
        if (i.otherwise() != null) armBlock(i.otherwise(), code, inner, fx, acc);
        else code.append(inner).append(fx ? acc.cur : "True").append("\n");
        code.append(ind).append("}");
        if (fx) {
            String np = fresh("payouts");
            out.append(ind).append("let ").append(np).append(" = ").append(code).append("\n");
            acc.cur = np;
        } else {
            out.append(ind).append("expect ").append(code).append("\n");
        }
    }

    /** An arm of a statement: its statements, then the payouts it leaves ({@code fx}) or {@code True}. */
    private void armBlock(Ir.Block b, StringBuilder out, String ind, boolean fx, Acc acc) {
        Acc in = fx ? new Acc(acc.cur) : null;
        stmts(b.stmts(), out, ind, in);
        out.append(ind).append(fx ? in.cur : "True").append("\n");
    }

    private void forStmt(Ir.For f, StringBuilder out, String ind, Acc acc) {
        boolean fx = acc != null && reachesPay(f.body().stmts());
        String var = local(f.var());
        String inner = ind + "  ";
        var body = new StringBuilder();
        if (f.list() instanceof Ir.Range r) {
            // A range is walked, never built (§3.6): the fold helper takes the accumulator first.
            String ok = fx ? fresh("payouts") : fresh("ok");
            Acc a = fx ? new Acc(ok) : null;
            stmts(f.body().stmts(), body, inner, a);
            String lam = "fn(" + ok + ", " + var + ") {\n" + body + inner + (fx ? a.cur : ok) + "\n" + ind + "}";
            String whole = range("fold", r, List.of(fx ? acc.cur : "True", lam), ind);
            if (fx) {
                String np = fresh("payouts");
                out.append(ind).append("let ").append(np).append(" = ").append(whole).append("\n");
                acc.cur = np;
            } else {
                out.append(ind).append("expect ").append(whole).append("\n");
            }
            return;
        }
        String recv = ex(f.list(), ind);
        if (fx) {
            String in = fresh("payouts"), np = fresh("payouts");
            Acc a = new Acc(in);
            stmts(f.body().stmts(), body, inner, a);
            out.append(ind).append("let ").append(np).append(" = list.foldl(").append(recv).append(", ").append(acc.cur).append(", fn(").append(var)
                    .append(", ").append(in).append(") {\n").append(body).append(inner).append(a.cur).append("\n").append(ind).append("})\n");
            acc.cur = np;
        } else {
            String ok = fresh("ok");
            stmts(f.body().stmts(), body, inner, null);
            out.append(ind).append("expect list.foldl(").append(recv).append(", True, fn(").append(var).append(", ").append(ok).append(") {\n")
                    .append(body).append(inner).append(ok).append("\n").append(ind).append("})\n");
        }
    }

    private void matchStmt(Ir.MatchStmt m, StringBuilder out, String ind, Acc acc) {
        boolean fx = acc != null && m.arms().stream().anyMatch(a -> reachesPay(a.body().stmts()));
        String inner = ind + "  ", arm = ind + "    ";
        var code = new StringBuilder("when ").append(ex(m.scrutinee(), ind)).append(" is {\n");
        for (Ir.Arm a : m.arms()) {
            code.append(inner).append(pattern(a, m.scrutinee().type())).append(" -> {\n");
            armBlock(a.body(), code, arm, fx, acc);
            code.append(inner).append("}\n");
        }
        code.append(ind).append("}");
        if (fx) {
            String np = fresh("payouts");
            out.append(ind).append("let ").append(np).append(" = ").append(code).append("\n");
            acc.cur = np;
        } else {
            out.append(ind).append("expect ").append(code).append("\n");
        }
    }

    // ------------------------------------------------------------------ expressions

    /** Whether an expression needs parentheses as an operand. */
    private static boolean compound(Ir.Expr e) {
        return switch (e) {
            case Ir.Arith a -> !(a.op().equals("/") || a.op().equals("%"));
            case Ir.Compare c -> !c.left().type().equals(Ty.BYTES) && !Ty.isBytes(c.left().type());
            case Ir.Equals q -> true;
            case Ir.Logic l -> true;
            case Ir.Neg n -> true;
            case Ir.Not n -> true;
            case Ir.Cond c -> true;
            case Ir.Coalesce c -> true;
            case Ir.IfValue i -> true;
            case Ir.Match m -> true;
            case Ir.BlockValue b -> true;
            case Ir.Lit l -> l.value() instanceof BigInteger v && v.signum() < 0;
            default -> false;
        };
    }

    private String operand(Ir.Expr e, String ind) {
        String s = ex(e, ind);
        return compound(e) ? "(" + s + ")" : s;
    }

    /**
     * Whether {@code e}'s value depends on the transaction (the state, the context, a method's arguments) or on a loop:
     * if not, Aiken's optimizer may fold it to a constant. Conservative towards "no" (a const's value is followed, a
     * fn's parameters count as constants).
     */
    private boolean runtime(Ir.Expr e) {
        return runtime(e, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private boolean runtime(Ir.Expr e, Set<Ir.Local> seen) {
        return switch (e) {
            case Ir.StateRef s -> true;
            case Ir.StateField s -> true;
            case Ir.CtxRef c -> true;
            case Ir.LocalRef r -> opened.contains(r.local())
                    || defs.containsKey(r.local()) && seen.add(r.local()) && runtime(defs.get(r.local()), seen);
            case Ir.BlockValue b -> result(b.block(), seen);
            // A choice is unknown only when every outcome is (the optimizer may resolve or distribute it otherwise).
            case Ir.IfValue i -> i.branches().stream().allMatch(b -> result(b.then(), seen)) && result(i.otherwise(), seen);
            case Ir.Match m -> m.arms().stream().allMatch(a -> result(a.body(), seen));
            // The walkers are recursive: never evaluated at compile time.
            case Ir.Hof h -> runtime(h.list(), seen);
            case Ir.Fold f -> runtime(f.list(), seen) || runtime(f.init(), seen);
            default -> {
                for (Ir.Expr c : children(e)) if (runtime(c, seen)) yield true;
                yield false;
            }
        };
    }

    private boolean result(Ir.Block b, Set<Ir.Local> seen) {
        return b != null && b.result() != null && runtime(b.result(), seen);
    }

    /** The support functions over {@code sliceByteString}, by their integer arguments' positions. */
    private static final Map<String, Set<Integer>> SLICES = Map.of("bytes.slice", Set.of(1, 2), "bytes.take", Set.of(1), "bytes.drop", Set.of(1));

    /** {@code j__opaque(n)}: n, out of reach of Aiken's constant folding (a recursive fn is never evaluated at compile time). */
    private static final String OPAQUE = """
            /// (generated) `n` itself, hidden from Aiken's constant folding: Aiken v1.1.23 panics when it folds a sliceByteString
            /// whose arguments are all constants and an integer one exceeds 64 bits, even on a branch its domain check never takes.
            fn j__opaque(n: Int) -> Int {
              if n == n {
                n
              } else {
                j__opaque(n)
              }
            }

            """;

    /** A call {@code f(args)}: arguments that can fail are bound and forced first, in order (see the class comment). */
    private String call(String f, List<String> lead, List<Ir.Expr> args, String ind) {
        return call(f, lead, args, ind, Set.of());
    }

    /** As above, each argument at a position of {@code opaque} through {@code j__opaque}. */
    private String call(String f, List<String> lead, List<Ir.Expr> args, String ind, Set<Integer> opaque) {
        var parts = new ArrayList<>(lead);
        if (!opaque.isEmpty()) helpers.putIfAbsent("j__opaque", OPAQUE);
        boolean bind = args.stream().anyMatch(AikenEmitter::mayFail);
        if (!bind) {
            for (int i = 0; i < args.size(); i++) parts.add(wrap(ex(args.get(i), ind), opaque.contains(i)));
            return f + "(" + String.join(", ", parts) + ")";
        }
        String inner = ind + "  ";
        var out = new StringBuilder("{\n");
        for (int i = 0; i < args.size(); i++) {
            Ir.Expr a = args.get(i);
            if (mayFail(a)) {
                String t = fresh("arg");
                let(out, inner, t, ex(a, inner), true, 1);
                parts.add(wrap(t, opaque.contains(i)));
            } else {
                parts.add(wrap(ex(a, inner), opaque.contains(i)));
            }
        }
        out.append(inner).append(f).append("(").append(String.join(", ", parts)).append(")\n").append(ind).append("}");
        return out.toString();
    }

    private static String wrap(String arg, boolean opaque) {
        return opaque ? "j__opaque(" + arg + ")" : arg;
    }

    private String twin(AikenStd.Twin t, List<Ir.Expr> args, String ind) {
        messages.addAll(t.messages());
        // A slice of a byte string the optimizer may know: its integer arguments are hidden from folding (see OPAQUE).
        Set<Integer> opaque = SLICES.containsKey(t.function()) && !runtime(args.get(0)) ? SLICES.get(t.function()) : Set.of();
        return call(t.function(), t.ctx() ? List.of("ctx") : List.of(), args, ind, opaque);
    }

    String ex(Ir.Expr e, String ind) {
        return switch (e) {
            case Ir.Lit l -> lit(l);
            case Ir.LocalRef r -> local(r.local());
            case Ir.StateRef s -> "state";
            case Ir.StateField s -> "state." + AikenNames.field(s.field());
            case Ir.CtxRef c -> "ctx." + switch (c.name()) {
                case "validFrom" -> "valid_from";
                case "validTo" -> "valid_to";
                default -> c.name();
            };
            case Ir.NoneLit n -> "None";
            case Ir.SomeOf s -> "Some(" + ex(s.value(), ind) + ")";
            case Ir.GetField g -> operand(g.target(), ind) + "." + AikenNames.field(g.field());
            case Ir.New n -> construct(n.record(), p.record(n.record()), n.values(), ind);
            case Ir.Variant v -> construct(v.variant(), p.record(v.variant()), v.values(), ind);
            case Ir.CallFn c -> call(names.fn(c.fn()), List.of(), c.args(), ind);
            case Ir.CallStd c -> twin(AikenStd.row(c.binding()), c.args(), ind);
            case Ir.Prelude c -> twin(AikenStd.PRELUDE.get(c.op()), c.args(), ind);
            case Ir.TimePred t -> twin(AikenStd.PRELUDE.get(t.after() ? "after" : "before"), List.of(t.threshold()), ind);
            case Ir.ListLit l -> {
                var items = new ArrayList<String>();
                for (Ir.Expr x : l.items()) items.add(ex(x, ind));
                if (l.rest() != null) items.add(".." + ex(l.rest(), ind));
                yield "[" + String.join(", ", items) + "]";
            }
            case Ir.Neg n -> "-" + operand(n.operand(), ind);
            case Ir.Not n -> "!" + operand(n.operand(), ind);
            case Ir.Arith a -> switch (a.op()) {
                case "/" -> call(AikenStd.QUOTIENT, List.of(), List.of(a.left(), a.right()), ind);
                case "%" -> call(AikenStd.REMAINDER, List.of(), List.of(a.left(), a.right()), ind);
                default -> operand(a.left(), ind) + " " + a.op() + " " + operand(a.right(), ind);
            };
            case Ir.Compare c -> compare(c, ind);
            case Ir.Equals q -> operand(q.left(), ind) + (q.negate() ? " != " : " == ") + operand(q.right(), ind);
            case Ir.Logic l -> operand(l.left(), ind) + " " + l.op() + " " + operand(l.right(), ind);
            case Ir.Cond c -> ifElse(List.of(new Ir.Branch(c.cond(), new Ir.Block(List.of(), c.then(), c.pos()), c.pos())),
                    new Ir.Block(List.of(), c.otherwise(), c.pos()), ind);
            case Ir.Coalesce c -> {
                String v = fresh("some");
                String inner = ind + "  ";
                yield "when " + ex(c.option(), ind) + " is {\n" + inner + "Some(" + v + ") -> " + v + "\n" + inner + "None -> "
                        + ex(c.dflt(), inner) + "\n" + ind + "}";
            }
            case Ir.BlockValue b -> valueBlock(b.block(), ind);
            case Ir.IfValue i -> ifElse(i.branches(), i.otherwise(), ind);
            case Ir.ListProp l -> switch (l.op()) {
                case "length" -> "list.length(" + ex(l.list(), ind) + ")";
                case "isEmpty" -> "list.is_empty(" + ex(l.list(), ind) + ")";
                case "head" -> "list.head(" + ex(l.list(), ind) + ")";
                case "reverse" -> "list.reverse(" + ex(l.list(), ind) + ")";
                case "sum" -> {
                    String x = fresh("x"), acc = fresh("acc");
                    yield "list.foldl(" + ex(l.list(), ind) + ", 0, fn(" + x + ", " + acc + ") { " + acc + " + " + x + " })";
                }
                default -> throw new IllegalStateException("list property " + l.op());
            };
            case Ir.Concat c -> call("list.concat", List.of(), List.of(c.left(), c.right()), ind);
            case Ir.Contains c -> call("list.has", List.of(), List.of(c.list(), c.value()), ind);
            case Ir.Hof h -> h.list() instanceof Ir.Range r ? range(h.kind(), r, List.of(lambda(List.of(h.x()), h.body(), ind)), ind)
                    : "list." + h.kind() + "(" + ex(h.list(), ind) + ", " + lambda(List.of(h.x()), h.body(), ind) + ")";
            case Ir.Fold f -> f.list() instanceof Ir.Range r
                    ? range("fold", r, List.of(ex(f.init(), ind), lambda(List.of(f.acc(), f.x()), f.body(), ind)), ind)
                    : "list.foldl(" + ex(f.list(), ind) + ", " + ex(f.init(), ind) + ", " + lambda(List.of(f.x(), f.acc()), f.body(), ind) + ")";
            case Ir.Match m -> {
                String inner = ind + "  ", arm = ind + "    ";
                var code = new StringBuilder("when ").append(ex(m.scrutinee(), ind)).append(" is {\n");
                for (Ir.Arm a : m.arms()) {
                    code.append(inner).append(pattern(a, m.scrutinee().type())).append(" -> ");
                    if (a.body().stmts().isEmpty()) code.append(ex(a.body().result(), inner)).append("\n");
                    else code.append(valueBlock(a.body(), inner)).append("\n");
                }
                yield code.append(ind).append("}").toString();
            }
            case Ir.Range r -> throw new IllegalStateException("range is only a receiver (the checker refuses it elsewhere)");
            case Ir.ListArg l -> twin(AikenStd.LISTS.get(l.op()), List.of(l.list(), l.arg()), ind);
            case Ir.CallJava c -> throw new IllegalStateException("not ported");
            case Ir.MapEmpty m -> throw new IllegalStateException("not ported");
            case Ir.MapOp m -> throw new IllegalStateException("not ported");
            case Ir.MapHof m -> throw new IllegalStateException("not ported");
            case Ir.MapFold m -> throw new IllegalStateException("not ported");
            case Ir.BigEmpty m -> throw new IllegalStateException("not ported");
            case Ir.BigOp m -> throw new IllegalStateException("not ported");
            case Ir.FundsRef f -> throw new IllegalStateException("not ported");
            case Ir.LedgerOp o -> throw new IllegalStateException("not ported");
            case Ir.ParamsRef r -> throw new IllegalStateException("not ported");
            case Ir.DepositField d -> throw new IllegalStateException("not ported");
        };
    }

    private static String lit(Ir.Lit l) {
        return switch (l.value()) {
            case BigInteger v -> v.toString();
            case Boolean b -> b ? "True" : "False";
            case byte[] b -> {
                var out = new StringBuilder("#\"");
                for (byte x : b) out.append(String.format("%02x", x & 0xff));
                yield out.append("\"").toString();
            }
            default -> throw new IllegalStateException("literal " + l.value());
        };
    }

    /** A record or variant value: its fields by name, in declaration order (a field-less one is its constructor). */
    private String construct(String name, Ir.RecordType r, List<Ir.Expr> values, String ind) {
        if (values.isEmpty()) return name;
        var parts = new ArrayList<String>();
        var fields = r.fieldNames();
        for (int i = 0; i < values.size(); i++) parts.add(AikenNames.field(fields.get(i)) + ": " + ex(values.get(i), ind));
        return name + " { " + String.join(", ", parts) + " }";
    }

    private String compare(Ir.Compare c, String ind) {
        if (c.left().type().equals(Ty.INT)) return operand(c.left(), ind) + " " + c.op() + " " + operand(c.right(), ind);
        // Byte strings (unsigned, lexicographic), each argument in the Java lowering's order.
        return switch (c.op()) {
            case "<" -> call(AikenStd.BYTES_LESS, List.of(), List.of(c.left(), c.right()), ind);
            case "<=" -> call(AikenStd.BYTES_LESS_EQ, List.of(), List.of(c.left(), c.right()), ind);
            case ">" -> call(AikenStd.BYTES_LESS, List.of(), List.of(c.right(), c.left()), ind);
            default -> call(AikenStd.BYTES_LESS_EQ, List.of(), List.of(c.right(), c.left()), ind);
        };
    }

    /** {@code if c1 { … } else if c2 { … } else { … }}, each arm a value block. */
    private String ifElse(List<Ir.Branch> branches, Ir.Block otherwise, String ind) {
        String inner = ind + "  ";
        var code = new StringBuilder();
        for (int k = 0; k < branches.size(); k++) {
            Ir.Branch b = branches.get(k);
            code.append(k == 0 ? "if " : " else if ").append(ex(b.cond(), ind)).append(" {\n");
            blockBody(b.then(), code, inner);
            code.append(ind).append("}");
        }
        code.append(" else {\n");
        blockBody(otherwise, code, inner);
        return code.append(ind).append("}").toString();
    }

    private void blockBody(Ir.Block b, StringBuilder out, String ind) {
        stmts(b.stmts(), out, ind, null);
        out.append(ind).append(ex(b.result(), ind)).append("\n");
    }

    /** A block used as a value: {@code { stmts  result }}. */
    private String valueBlock(Ir.Block b, String ind) {
        var code = new StringBuilder("{\n");
        blockBody(b, code, ind + "  ");
        return code.append(ind).append("}").toString();
    }

    /** {@code fn(x) { body }}: a lambda's body, its statements then its value. */
    private String lambda(List<Ir.Local> params, Ir.Block body, String ind) {
        var ps = new ArrayList<String>();
        for (Ir.Local l : params) ps.add(local(l));
        String head = "fn(" + String.join(", ", ps) + ") ";
        if (body.stmts().isEmpty()) {
            String r = ex(body.result(), ind);
            if (!r.contains("\n")) return head + "{ " + r + " }";
        }
        var code = new StringBuilder(head).append("{\n");
        blockBody(body, code, ind + "  ");
        return code.append(ind).append("}").toString();
    }

    /**
     * {@code range(a, b).<kind>(…)}: the support library's walker {@code jlist.range_<kind>(a, b, rest…)} (any, all,
     * fold with the accumulator first, filter, map), which visits a, a + 1, …, b - 1 in order without building the range
     * (§3.6).
     */
    private String range(String kind, Ir.Range r, List<String> rest, String ind) {
        if (!Set.of("any", "all", "fold", "filter", "map").contains(kind)) throw new IllegalStateException("range ." + kind);
        var args = new ArrayList<String>(List.of(ex(r.from(), ind), ex(r.to(), ind)));
        args.addAll(rest);
        return "jlist.range_" + kind + "(" + String.join(", ", args) + ")";
    }

    /** A match arm's pattern: a variant with its bound fields, {@code Some(x)}/{@code None}, or {@code _} for several. */
    private String pattern(Ir.Arm a, Ty scrutinee) {
        if (a.ctors().size() > 1) return "_";
        String c = a.ctors().get(0);
        if (scrutinee instanceof Ty.OptT) {
            if (c.equals("None")) return "None";
            return "Some(" + (a.binds().isEmpty() ? "_" : local(a.binds().get(0))) + ")";
        }
        Ir.RecordType v = p.record(c);
        if (v.fields().isEmpty()) return c;
        var parts = new ArrayList<String>();
        for (int i = 0; i < a.fields().size(); i++) {
            String f = AikenNames.field(a.fields().get(i)), l = local(a.binds().get(i));
            parts.add(f.equals(l) ? f : f + ": " + l);
        }
        if (a.fields().size() < v.fields().size()) parts.add("..");
        return c + " { " + String.join(", ", parts) + " }";
    }

    // ------------------------------------------------------------------ checked inputs (D5, J15)

    /** A name fragment for check helpers: Key and Hash (28 bytes) are {@code key}; containers joined by {@code __}. */
    private static String checkMangle(Ty t) {
        return switch (t) {
            case Ty.Prim pr -> pr.equals(Ty.KEY) || pr.equals(Ty.HASH) ? "key" : pr.name().toLowerCase();
            case Ty.ListT l -> "list__" + checkMangle(l.elem());
            case Ty.OptT o -> "opt__" + checkMangle(o.elem());
            case Ty.Rec r -> AikenNames.modulePath(null, r.name());
            case Ty.EnumT e -> AikenNames.modulePath(null, e.name());
            default -> throw new IllegalStateException("not ported: " + Ty.show(t));
        };
    }

    private List<Ty> components(String name) {
        if (p.enumType(name) != null) {
            var out = new ArrayList<Ty>();
            p.enumType(name).variants().values().forEach(v -> out.addAll(v.fields().values()));
            return out;
        }
        return List.copyOf(p.record(name).fields().values());
    }

    /** The well-formedness check of a value of type {@code t} (the Java lowering's check helpers'). */
    private String check(Ty t, String v) {
        String h = "check__" + checkMangle(t);
        if (!helpers.containsKey(h)) {
            helpers.put(h, "");
            String body = switch (t) {
                case Ty.Prim pr -> "builtin.length_of_bytearray(v) == 28";
                case Ty.ListT l -> "list.all(v, fn(x) { " + check(l.elem(), "x") + " })";
                case Ty.OptT o -> "when v is {\n    Some(x) -> " + check(o.elem(), "x") + "\n    None -> True\n  }";
                case Ty.Rec r -> {
                    var parts = new ArrayList<String>();
                    p.record(r.name()).fields().forEach((n, ft) -> {
                        if (Ty.needsCheck(ft, this::components)) parts.add(check(ft, "v." + AikenNames.field(n)));
                    });
                    yield parts.isEmpty() ? "True" : String.join(" && ", parts);
                }
                case Ty.EnumT e -> {
                    var cases = new StringBuilder("when v is {\n");
                    for (Ir.RecordType vr : p.enumType(e.name()).variants().values()) {
                        var binds = new ArrayList<String>();
                        var parts = new ArrayList<String>();
                        int i = 0;
                        for (var f : vr.fields().entrySet()) {
                            if (!Ty.needsCheck(f.getValue(), this::components)) continue;
                            String x = "x" + (++i);
                            binds.add(AikenNames.field(f.getKey()) + ": " + x);
                            parts.add(check(f.getValue(), x));
                        }
                        String pat = vr.fields().isEmpty() ? vr.name() : vr.name() + " { " + String.join(", ", binds)
                                + (binds.size() < vr.fields().size() ? (binds.isEmpty() ? ".." : ", ..") : "") + " }";
                        cases.append("    ").append(pat).append(" -> ").append(parts.isEmpty() ? "True" : String.join(" && ", parts)).append("\n");
                    }
                    yield cases.append("  }").toString();
                }
                default -> throw new IllegalStateException("not ported: " + Ty.show(t));
            };
            helpers.put(h, "/// (generated) A " + Ty.show(t) + " input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).\nfn "
                    + h + "(v: " + type(t) + ") -> Bool {\n  " + body + "\n}\n\n");
        }
        return h + "(" + v + ")";
    }

    // ------------------------------------------------------------------ strings

    /** An Aiken string literal's body for any text: quotes, backslashes and control characters escaped. */
    static String str(String s) {
        var out = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || c == 0x7f) out.append(String.format("\\u{%x}", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }
}
