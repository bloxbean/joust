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
 *   <li><b>Evaluation order (A-normal form).</b> The Java lowering (and the interpreter) evaluate every {@code const},
 *       argument and operand where it is written, left to right, and only {@code && || ?: ??}, arms and lambda bodies
 *       lazily. Aiken's optimizer inlines a binding read once into the place it is read (a lazy branch, a point after a
 *       later check), drops one never read (also after inlining a fn whose parameter is unused), and evaluates
 *       {@code a > b} as {@code b < a}. So every sub-expression that can fail ({@link #mayFail}: a fn call, a division,
 *       a std row with a domain, a control-flow value or loop with a check or payout inside) is bound by a {@code let}
 *       and forced at its statement position, in source order, by {@code expect j__seq(t)}: a builtin
 *       {@code chooseData} over the value, which UPLC evaluates as an argument and Aiken cannot fold, at a constant cost
 *       ({@code t == t} walked the whole value, so a recursion over a list became quadratic; review r2, E9). Probed on
 *       v1.1.23 for Int, Bool, ByteArray, a record, Option, List&lt;Int&gt; and a list of records, with reads only in a
 *       lazy arm, only as an unused fn argument, several, or none, under silent and compact traces. What is left of an
 *       expression cannot fail, so Aiken may order it as it likes. A lazy part's checks are written inside the
 *       construct that makes it lazy. Review r1 on #229 (C1, C4, C5).</li>
 *   <li><b>Ranges</b> are never built: {@code range(a, b)} with {@code any/all/filter/map/fold} or {@code for} calls the
 *       support library's walkers ({@code jlist.range_any … range_fold}, the accumulator first).</li>
 *   <li><b>Constant slices.</b> Aiken v1.1.23 panics (a compiler crash, TryFromBigIntError) when its optimizer folds a
 *       {@code sliceByteString} whose arguments are all constants and an integer one exceeds 64 bits, even on the branch
 *       the support library's domain check never takes. Every integer argument of a slice, take or drop goes through
 *       {@code j__opaque} (the identity, recursive, so never folded) unless it is a literal below 2^63 in magnitude: the
 *       program compiles and refuses at run time with the Java lowering's message.</li>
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
            int from = body.length();
            functions.add(method(m, body));
            bounded(body.substring(from), m.pos());
            if (m.kind() == Ir.Kind.ACTION && "Outcome".equals(Effects.actionRecord(p, m))) outcome = true;
        }
        for (Ir.Fn f : p.fns()) {
            int from = body.length();
            fn(f, body);
            bounded(body.substring(from), f.pos());
        }
        // The force helper, when a force is left ({@link Seq#tail} removes some): an unused private fn is a warning.
        if (body.indexOf("expect j__seq(") >= 0) body.append(SEQ.formatted(q("builtin.choose_data")));
        for (String h : helpers.values()) body.append(h);
        String types = types(outcome);
        String transitions = header("transitions", "one function per init, action, destroy and view of the .jsc, in source order,"
                + " each with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The"
                + " validator re-runs them; authorisation and every transaction check live in the validator, as in the Java"
                + " lowering.") + imports(module) + "\n" + body;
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

    /**
     * The deepest nesting of blocks and brackets a generated function may have (C19, review r3 on #229). Aiken v1.1.23
     * parses and compiles nesting by recursion: a chain of 400 failing {@code else if} conditions (depth 403) compiles
     * and runs under {@code aiken check -D}, 600 (depth 603) overflows a compiler thread's stack. Most nesting is the source's own,
     * but a chain of {@code else if}s whose conditions can fail, or of {@code &&}/{@code ||} whose right sides can, nests
     * one level per element in Aiken; 128 leaves a wide margin.
     */
    static final int MAX_DEPTH = 128;

    /**
     * The most Aiken statements ({@code let} and {@code expect}) one generated function may have (C26, review r4 on
     * #229). Aiken compiles a block's statements by recursion, each nested in the one before, so a long run of checks or
     * payouts overflows a compiler thread's stack as nesting does. Counted over the whole function, which bounds every
     * path through its nested blocks. Measured on v1.1.23 with a full {@code aiken check -D} (a test worker thread, the
     * smallest stack; {@code aiken build} never crashed): 1,000 checks in a row compile and 1,100 crash; 700 payouts (1,400
     * statements) compile and 750 crash. 250 is a quarter of the lowest.
     */
    static final int MAX_STATEMENTS = 250;

    /**
     * The most {@code if}/{@code else if} branches one generated function may have, its chains summed, nested or not
     * (C25; E13, review r5 on #229: five nested chains of 199 crashed). Aiken folds a chain into nested conditionals. Measured as above: a flat chain compiles at 1,000 branches and crashes at 1,250; a mixed one (every
     * twentieth condition dividing) compiles at 900 and crashes at 1,000. 200 is under a quarter of the lowest. An
     * arithmetic or boolean chain of 3,000 operators compiles: expressions need no gate.
     */
    static final int MAX_BRANCHES = 200;

    /** The branches of the function being emitted so far ({@link #MAX_BRANCHES}). */
    private int branchesSoFar;

    /**
     * The deepest nesting of grouping parentheses ({@code (a - (b - c))}, not a call's) one generated function may have
     * (review r4 on #229). Aiken v1.1.23's parser takes time exponential in it, doubling per level: {@code aiken fmt}
     * alone takes 0.1 s at 12 levels, 1.6 s at 16 and 28.6 s at 20 (the jsc parser allows 64). 12 keeps parsing under
     * a tenth of a second; chains of one operator stay flat ({@link #sameLevel}), so only the source's own nesting counts.
     */
    static final int MAX_GROUPING = 12;

    /**
     * Refused ({@link AikenGate#tooDeep}, {@link AikenGate#tooLong}) when {@code code} (one generated function) nests
     * deeper than {@link #MAX_DEPTH} or has more than {@link #MAX_STATEMENTS} statements: at the statement mark
     * ({@code // File.jsc:L:C}) where the limit is first crossed (C27), else at {@code pos}. Comments and strings are
     * skipped; a statement is a line that starts with {@code let} or {@code expect}.
     */
    private void bounded(String code, Syntax.Pos pos) {
        int depth = 0, max = 0, statements = 0, grouping = 0, maxGrouping = 0;
        Syntax.Pos at = pos, deepAt = null, longAt = null, groupAt = null;
        var groups = new ArrayDeque<Boolean>();
        String mark = "// " + file + ":";
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '\n') {
                int k = i + 1;
                while (k < code.length() && code.charAt(k) == ' ') k++;
                if ((code.startsWith("let ", k) || code.startsWith("expect ", k)) && ++statements == MAX_STATEMENTS + 1) longAt = at;
            } else if (c == '/' && code.startsWith("//", i)) {
                int end = code.indexOf('\n', i);
                if (end < 0) end = code.length();
                if (code.startsWith(mark, i)) {
                    String[] lc = code.substring(i + mark.length(), end).strip().split(":");
                    if (lc.length == 2 && lc[0].matches("\\d+") && lc[1].matches("\\d+"))
                        at = new Syntax.Pos(Integer.parseInt(lc[0]), Integer.parseInt(lc[1]));
                }
                i = end - 1;
            } else if (c == '"') {
                for (i++; i < code.length() && code.charAt(i) != '"'; i++) if (code.charAt(i) == '\\') i++;
            } else if (c == '{' || c == '(' || c == '[') {
                if (++depth == MAX_DEPTH + 1 && deepAt == null) deepAt = at;
                max = Math.max(max, depth);
                if (c == '(') {
                    // A grouping parenthesis: not right after a name or a closing bracket (a call, an application).
                    char before = i > 0 ? code.charAt(i - 1) : ' ';
                    boolean group = !(Character.isLetterOrDigit(before) || before == '_' || before == ')' || before == ']');
                    groups.push(group);
                    if (group && ++grouping == MAX_GROUPING + 1 && groupAt == null) groupAt = at;
                    maxGrouping = Math.max(maxGrouping, grouping);
                }
            } else if (c == '}' || c == ')' || c == ']') {
                depth--;
                if (c == ')' && !groups.isEmpty() && groups.pop()) grouping--;
            }
        }
        if (max > MAX_DEPTH) throw AikenGate.tooDeep(where(deepAt), max, MAX_DEPTH);
        if (maxGrouping > MAX_GROUPING) throw AikenGate.tooLong(where(groupAt), maxGrouping + " levels of parentheses in one expression", MAX_GROUPING,
                "Aiken v1.1.23 parses nested parentheses in time exponential in their depth");
        if (statements > MAX_STATEMENTS) throw AikenGate.tooLong(where(longAt), statements + " statements in one function", MAX_STATEMENTS,
                "Aiken v1.1.23 overflows its stack on long runs of statements");
    }

    private static Syntax.Pos where(Syntax.Pos at) {
        return at != null ? at : new Syntax.Pos(1, 1);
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

    /** The module aliases the transitions call through, as they are written (C6: recorded, never read back from the text). */
    private final Set<String> aliases = new TreeSet<>();
    /** The contract's own types and constructors the transitions name. */
    private final Set<String> owns = new TreeSet<>();
    private boolean ctxUsed, payoutUsed;

    /** {@code alias.function}, its alias recorded for the imports. */
    private String q(String qualified) {
        aliases.add(qualified.substring(0, qualified.indexOf('.')));
        return qualified;
    }

    /** One of the contract's types or constructors, recorded for the imports. */
    private String own(String name) {
        owns.add(name);
        return name;
    }

    private String ctxType() {
        ctxUsed = true;
        return "Ctx";
    }

    private String payoutType() {
        payoutUsed = true;
        return "Payout";
    }

    /** {@link #type}, each of the contract's types in it recorded for the imports. */
    private String ty(Ty t) {
        switch (t) {
            case Ty.ListT l -> ty(l.elem());
            case Ty.OptT o -> ty(o.elem());
            case Ty.Rec r -> own(r.name());
            case Ty.EnumT e -> own(e.name());
            default -> { }
        }
        return type(t);
    }

    /** The imports the transitions need: each module alias they call through, each type they name (Aiken warns on an unused one). */
    private String imports(String module) {
        var lines = new TreeSet<String>();
        for (String alias : aliases) {
            if (alias.equals("payout")) continue;
            String path = AikenStd.MODULES.get(alias);
            if (path == null) throw new IllegalStateException("no module for the alias " + alias);
            lines.add("use " + path);
        }
        if (ctxUsed) lines.add("use joust/context.{Ctx}");
        if (aliases.contains("payout") || payoutUsed) lines.add("use joust/payout" + (payoutUsed ? ".{Payout}" : ""));
        if (!owns.isEmpty()) lines.add("use " + module + "/types.{" + String.join(", ", owns) + "}");
        return String.join("\n", lines) + "\n";
    }

    // ------------------------------------------------------------------ uses and strictness

    /** Counts each local's reads in every body (a checked parameter is read once more, by its check). */
    private void countUses() {
        for (Ir.Method m : p.methods()) {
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
                case Ir.Let l -> expr(l.value());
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
                    expr(f.list());
                    block(f.body());
                }
                case Ir.MatchStmt m -> {
                    expr(m.scrutinee());
                    m.arms().forEach(a -> block(a.body()));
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
                    expr(h.list());
                    block(h.body());
                }
                case Ir.Fold f -> {
                    expr(f.list());
                    expr(f.init());
                    block(f.body());
                }
                case Ir.Match m -> {
                    expr(m.scrutinee());
                    m.arms().forEach(a -> block(a.body()));
                }
                // Exhaustive (E6): a new node does not compile here until it is classified.
                case Ir.Lit x -> { }
                case Ir.StateRef x -> { }
                case Ir.StateField x -> { }
                case Ir.CtxRef x -> { }
                case Ir.NoneLit x -> { }
                case Ir.SomeOf x -> children(e).forEach(this::expr);
                case Ir.GetField x -> children(e).forEach(this::expr);
                case Ir.New x -> children(e).forEach(this::expr);
                case Ir.Variant x -> children(e).forEach(this::expr);
                case Ir.CallFn x -> children(e).forEach(this::expr);
                case Ir.CallStd x -> children(e).forEach(this::expr);
                case Ir.Prelude x -> children(e).forEach(this::expr);
                case Ir.TimePred x -> children(e).forEach(this::expr);
                case Ir.ListLit x -> children(e).forEach(this::expr);
                case Ir.Neg x -> children(e).forEach(this::expr);
                case Ir.Not x -> children(e).forEach(this::expr);
                case Ir.Arith x -> children(e).forEach(this::expr);
                case Ir.Compare x -> children(e).forEach(this::expr);
                case Ir.Equals x -> children(e).forEach(this::expr);
                case Ir.Logic x -> children(e).forEach(this::expr);
                case Ir.Cond x -> children(e).forEach(this::expr);
                case Ir.Coalesce x -> children(e).forEach(this::expr);
                case Ir.ListProp x -> children(e).forEach(this::expr);
                case Ir.Concat x -> children(e).forEach(this::expr);
                case Ir.Contains x -> children(e).forEach(this::expr);
                case Ir.Range x -> children(e).forEach(this::expr);
                case Ir.ListArg x -> children(e).forEach(this::expr);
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
        // Exhaustive (E6): a node added to the IR does not compile here until it is classified, so it can never count as
        // "cannot fail" (and lose its strict evaluation) by default.
        return switch (e) {
            case Ir.Lit l -> false;
            case Ir.LocalRef r -> false;
            case Ir.StateRef x -> false;
            case Ir.StateField x -> false;
            case Ir.CtxRef c -> false;
            case Ir.NoneLit n -> false;
            case Ir.CallFn c -> true;
            case Ir.ListArg l -> AikenStd.LISTS.get(l.op()).mayFail() || anyFails(children(e));
            case Ir.CallStd c -> AikenStd.row(c.binding()).mayFail() || anyFails(c.args());
            case Ir.Prelude c -> AikenStd.PRELUDE.get(c.op()).mayFail() || anyFails(c.args());
            case Ir.TimePred t -> AikenStd.PRELUDE.get(t.after() ? "after" : "before").mayFail() || mayFail(t.threshold());
            // A division fails on a zero divisor only: a non-zero literal one cannot.
            case Ir.Arith a -> (a.op().equals("/") || a.op().equals("%")) && !(a.right() instanceof Ir.Lit l && l.value() instanceof BigInteger v
                    && v.signum() != 0) || mayFail(a.left()) || mayFail(a.right());
            case Ir.SomeOf x -> anyFails(children(e));
            case Ir.GetField x -> anyFails(children(e));
            case Ir.New x -> anyFails(children(e));
            case Ir.Variant x -> anyFails(children(e));
            case Ir.ListLit x -> anyFails(children(e));
            case Ir.Neg x -> anyFails(children(e));
            case Ir.Not x -> anyFails(children(e));
            case Ir.Compare x -> anyFails(children(e));
            case Ir.Equals x -> anyFails(children(e));
            case Ir.Logic x -> anyFails(children(e));
            case Ir.Cond x -> anyFails(children(e));
            case Ir.Coalesce x -> anyFails(children(e));
            case Ir.ListProp x -> anyFails(children(e));
            case Ir.Concat x -> anyFails(children(e));
            case Ir.Contains x -> anyFails(children(e));
            case Ir.Range x -> anyFails(children(e));
            case Ir.BlockValue b -> mayFail(b.block());
            case Ir.IfValue i -> {
                boolean f = mayFail(i.otherwise());
                for (Ir.Branch b : i.branches()) f |= mayFail(b.cond()) || mayFail(b.then());
                yield f;
            }
            case Ir.Hof h -> mayFail(h.list()) || mayFail(h.body());
            case Ir.Fold f -> mayFail(f.list()) || mayFail(f.init()) || mayFail(f.body());
            case Ir.Match m -> mayFail(m.scrutinee()) || m.arms().stream().anyMatch(a -> mayFail(a.body()));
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

    private String local(Ir.Local l) {
        return names.local(l.name, uses.getOrDefault(l, 0) > 0);
    }

    private String fresh(String base) {
        return "j__" + base + (++counter);
    }

    // ------------------------------------------------------------------ the evaluation model (A-normal form)

    /**
     * Where an expression's checks run: the statements written so far at one indentation. {@link #ex} writes every
     * sub-expression that can fail here, in Java's evaluation order, as {@code let t = value} forced by {@code expect t ==
     * t} (see the class comment), and returns what is left, which cannot fail. A lazy part (the right of {@code &&} or
     * {@code ||}, an arm, a default, a lambda's body) gets its own {@code Seq}, inside the construct that makes it lazy.
     */
    private static final class Seq {
        final StringBuilder out = new StringBuilder();
        final String ind;

        Seq(String ind) {
            this.ind = ind;
        }

        Seq child() {
            // Past the nesting limit the function is refused ({@link #bounded}); indentation stops growing there, so a
            // chain of thousands of levels does not cost quadratic memory before that refusal.
            return new Seq(ind.length() > 2 * MAX_DEPTH + 8 ? ind : ind + "  ");
        }

        void line(String s) {
            out.append(ind).append(s).append("\n");
        }

        boolean empty() {
            return out.isEmpty();
        }

        // The last force written ({@link #force}): its name and value, and where its two lines start and end.
        private String forced, forcedValue;
        private int forcedStart = -1, forcedEnd = -1;

        /**
         * The block's value: {@code result}, or, when {@code result} is the binding the block forced last and nothing
         * came after it, that binding's value itself, with the binding and its force removed. Parity (review r4 on
         * #229): a block evaluates its last expression as its value, at its end and only then, so the value is computed
         * at the same point and in the same order as the force did; the force only matters for a binding read
         * elsewhere (a lazy place, an unused argument, nowhere), and this one is read nowhere else. Applied to fn and
         * transition bodies, the arms of if, match and ?: values and lambda bodies; the lazy right side of {@code &&} and
         * {@code ||} keeps its force (written without a block), which is conservative.
         */
        String tail(String result) {
            if (forced == null || !result.equals(forced) || out.length() != forcedEnd) return result;
            out.setLength(forcedStart);
            forced = null;
            return forcedValue;
        }
    }

    /** {@code { statements  result }} closed at {@code close}, or the result alone when the block wrote nothing. */
    private static String block(Seq b, String result, String close) {
        result = b.tail(result);
        if (b.empty()) return result;
        return "{\n" + b.out + b.ind + result + "\n" + close + "}";
    }

    /**
     * {@code let name = value}, then {@code expect j__seq(name)}: the value is computed here, whatever reads it later (a
     * lazy branch, an unused parameter of an inlined fn, nothing). Aiken v1.1.23's optimizer inlines a binding read once
     * and drops one never read, so a failing value bound without the {@code expect} could fail later or not at all; an
     * argument of a builtin in a strict position keeps it where it is (probed for every M1 type, silent and compact
     * traces). The cost is constant: the value is only wrapped as Data and its tag inspected (E9).
     */
    private String force(Seq s, String value, String want) {
        String t = want != null ? want : fresh("v");
        int start = s.out.length();
        s.line("let " + t + " = " + value);
        s.line("expect j__seq(" + t + ")");
        s.forced = t;
        s.forcedValue = value;
        s.forcedStart = start;
        s.forcedEnd = s.out.length();
        return t;
    }

    /** {@code j__seq(x)}: True, once {@code x} is evaluated (E9). */
    private static final String SEQ = """
            /// (generated) True, after `x` is evaluated: binding a value and expecting this keeps it computed where it is
            /// written, at a constant cost (the value is wrapped as Data, not walked), whatever reads it later.
            fn j__seq(x: Data) -> Bool {
              %s(x, True, True, True, True, True)
            }

            """;

    /** {@code value} itself, or forced (bound and evaluated here) when computing it can fail. */
    private String strict(Seq s, String value, boolean fails, String want) {
        return fails ? force(s, value, want) : value;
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
        branchesSoFar = 0;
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
            sig.add(s + ": " + own("State"));
        }
        for (Ir.Local l : m.params()) {
            String n = local(l);
            params.add(new Param(l.name, l.type, n));
            sig.add(n + ": " + ty(l.type));
        }
        if (m.usesCtx()) {
            String c = free.ctx ? "ctx" : "_ctx";
            params.add(new Param("ctx", null, c));
            sig.add(c + ": " + ctxType());
        }
        var s = new Seq("  ");
        for (Ir.Local l : m.checked()) {
            String k = MessageKeys.key("input", redeemer, MessageKeys.inputField(m, l));
            messages.add(k);
            require(s, check(l.type, local(l)), k);
        }
        boolean pays = m.kind() == Ir.Kind.ACTION && Effects.kinds(m).contains("pay") || m.kind() == Ir.Kind.DESTROY;
        Acc acc = pays ? new Acc(NONE) : null;
        stmts(m.body().stmts(), s, acc);
        String ret, returns;
        Ty result = null;
        switch (m.kind()) {
            case INIT -> {
                ret = own("State");
                returns = "state";
                result = Ty.STATE;
                s.line(s.tail(ex(m.body().result(), s)));
            }
            case ACTION -> {
                result = Ty.STATE;
                if (Effects.actionRecord(p, m) == null) {
                    ret = own("State");
                    returns = "state";
                    s.line(s.tail(ex(m.body().result(), s)));
                } else {
                    ret = own("Outcome");
                    returns = "outcome";
                    String st = ex(m.body().result(), s);
                    s.line("Outcome { state: " + st + ", payouts: " + finalPayouts(acc) + " }");
                }
            }
            case DESTROY -> {
                ret = "List<" + payoutType() + ">";
                returns = "payouts";
                s.line(finalPayouts(acc));
            }
            case VIEW -> {
                ret = ty(m.resultType());
                returns = "value";
                result = m.resultType();
                s.line(s.tail(ex(m.body().result(), s)));
            }
            default -> throw new IllegalStateException("not ported: " + m.kind());
        }
        String fname = names.fn(m.name());
        out.append("/// ").append(mark(m.pos())).append(" ").append(describe(m)).append("\n");
        out.append("pub fn ").append(fname).append("(").append(String.join(", ", sig)).append(") -> ").append(ret).append(" {\n")
                .append(s.out).append("}\n\n");
        return new Function(m.name(), m.kind(), fname, List.copyOf(params), m.usesCtx(), returns, result);
    }

    /** The payouts a method returns: in source order (reversed, as Java reverses them), unless it pays at most once. */
    private String finalPayouts(Acc acc) {
        if (acc.cur.equals(NONE) || once.contains("pay")) return acc.cur;
        return q("list.reverse") + "(" + acc.cur + ")";
    }

    private static String describe(Ir.Method m) {
        var ps = new ArrayList<String>();
        for (Ir.Local l : m.params()) ps.add(l.name + ": " + Ty.show(l.type));
        String k = switch (m.kind()) {
            case INIT -> "init";
            case ACTION -> "action";
            case DESTROY -> "destroy";
            case VIEW -> "view";
            default -> m.kind().name().toLowerCase(Locale.ROOT);
        };
        String head = "`" + (m.kind() == Ir.Kind.INIT ? "init" : k + " " + m.name()) + "(" + String.join(", ", ps) + ")";
        if (m.kind() == Ir.Kind.VIEW) head += ": " + Ty.show(m.resultType());
        var mods = new ArrayList<String>();
        for (Ir.Mod mod : m.mods()) mods.add(mod.field() == null ? mod.name() : mod.name() + " " + mod.field());
        return head + (mods.isEmpty() ? "" : " " + String.join(" ", mods)) + "`";
    }

    private void fn(Ir.Fn f, StringBuilder out) {
        branchesSoFar = 0;
        redeemer = null;
        ordinals = Map.of();
        once = Set.of();
        var sig = new ArrayList<String>();
        for (Ir.Local l : f.params()) sig.add(local(l) + ": " + ty(l.type));
        var s = new Seq("  ");
        stmts(f.body().stmts(), s, null);
        s.line(s.tail(ex(f.body().result(), s)));
        out.append("/// ").append(mark(f.pos())).append(" `fn ").append(f.name()).append("`\n");
        out.append("pub fn ").append(names.fn(f.name())).append("(").append(String.join(", ", sig)).append(") -> ").append(ty(f.ret()))
                .append(" {\n").append(s.out).append("}\n\n");
    }

    // ------------------------------------------------------------------ statements

    /** The payouts threaded so far (a variable, or {@code []}). */
    private static final class Acc {
        String cur;

        Acc(String cur) {
            this.cur = cur;
        }
    }

    private void require(Seq s, String cond, String message) {
        s.line("expect or {");
        s.line("    " + cond + ",");
        s.line("    fail @" + str(message) + ",");
        s.line("  }");
    }

    private void stmts(List<Ir.Stmt> ss, Seq s, Acc acc) {
        for (Ir.Stmt st : ss) {
            s.line("// " + mark(st.pos()));
            switch (st) {
                case Ir.Let l -> {
                    String n = local(l.local());
                    boolean read = !n.startsWith("_");
                    String v = ex(l.value(), s, read ? n : null);
                    // Never read (the checker refuses an unused const, so only defensively): its checks already ran.
                    if (read && !v.equals(n)) s.line("let " + n + " = " + v);
                }
                case Ir.Require r -> {
                    messages.add(r.message());
                    require(s, ex(r.cond(), s), r.message());
                }
                case Ir.Pay y -> pay(y, s, acc);
                case Ir.If i -> ifStmt(i, s, acc);
                case Ir.For f -> forStmt(f, s, acc);
                case Ir.MatchStmt m -> matchStmt(m, s, acc);
                case Ir.Send x -> throw new IllegalStateException("not ported");
                case Ir.Mint x -> throw new IllegalStateException("not ported");
                case Ir.Accept x -> throw new IllegalStateException("not ported");
                case Ir.Emit x -> throw new IllegalStateException("not ported");
                case Ir.Deposit x -> throw new IllegalStateException("not ported");
            }
        }
    }

    private static boolean isName(String s) {
        return s.matches("[A-Za-z_][A-Za-z0-9_]*");
    }

    /**
     * {@code pay(to, amount)}: both arguments left to right, then a negative amount refused ({@code #pay:}), zero
     * skipped, else prepended.
     */
    private void pay(Ir.Pay y, Seq s, Acc acc) {
        String to = ex(y.to(), s);
        String a = ex(y.amount(), s);
        if (!isName(a)) {
            String t = fresh("amount");
            s.line("let " + t + " = " + a);
            a = t;
        }
        String k = MessageKeys.key("pay", redeemer, ordinals.get("pay").get(y.pos()));
        messages.add(k);
        require(s, a + " >= 0", k);
        String np = fresh("payouts");
        s.line("let " + np + " = if " + a + " == 0 {");
        s.line("    " + acc.cur);
        s.line("  } else {");
        s.line("    " + q("payout.add") + "(" + acc.cur + ", " + to + ", " + a + ")");
        s.line("  }");
        acc.cur = np;
    }

    /** What an arm of a statement leaves: its payouts ({@code fx}) or {@code True}. */
    private interface Arm {
        String emit(Ir.Block b, Seq s);
    }

    /**
     * {@code if c1 { … } else if c2 { … } else { … }}: the first condition's checks run in {@code s}; a later one that can
     * fail is lazy (Java evaluates it only when the earlier ones are false), so it is written inside the else arm.
     */
    private String chain(List<Ir.Branch> branches, int from, Ir.Block otherwise, Seq s0, Arm arm) {
        // C25, E13 (reviews r4, r5 on #229): one budget of branches per function, over all its chains (counted as they
        // are emitted, an outer chain before the chains in its arms); refused at the first branch past it.
        int before = branchesSoFar;
        branchesSoFar += branches.size() - from;
        if (branchesSoFar > MAX_BRANCHES)
            throw AikenGate.tooLong(branches.get(from + MAX_BRANCHES - before).pos(), branchesSoFar
                    + " if/else-if branches in one function", MAX_BRANCHES, "Aiken v1.1.23 overflows its stack on long or nested chains");
        // Iterative (C14): a flat chain of thousands of else-ifs, each condition able to fail, nests as deep in Aiken,
        // but not on the Java stack. Each lazy condition opens a level: its frame keeps the code before it, the Seq it
        // sits in and the else arm's Seq that receives the condition's checks; the levels are closed in reverse.
        record Frame(StringBuilder code, Seq s, Seq o) {}
        var frames = new ArrayList<Frame>();
        Seq s = s0;
        var code = new StringBuilder();
        int first = from;
        for (int k = from; k < branches.size(); k++) {
            Ir.Branch b = branches.get(k);
            if (k > first && mayFail(b.cond())) {
                Seq o = s.child();
                frames.add(new Frame(code, s, o));
                s = o;
                code = new StringBuilder();
                first = k;
            }
            String c = ex(b.cond(), s);
            Seq t = s.child();
            String v = t.tail(arm.emit(b.then(), t));
            code.append(k == first ? "if " : " else if ").append(c).append(" {\n").append(t.out).append(t.ind).append(v).append("\n")
                    .append(s.ind).append("}");
        }
        Seq o = s.child();
        String v = o.tail(arm.emit(otherwise, o));
        code.append(" else {\n").append(o.out).append(o.ind).append(v).append("\n").append(s.ind).append("}");
        var out = new StringBuilder();
        for (Frame f : frames) out.append(f.code()).append(" else {\n").append(f.o().out).append(f.o().ind);
        out.append(code);
        for (int i = frames.size() - 1; i >= 0; i--) out.append("\n").append(frames.get(i).s().ind).append("}");
        return out.toString();
    }

    /** A statement arm: its statements with the payouts threaded ({@code fx}), then those payouts or {@code True}. */
    private Arm statementArm(boolean fx, Acc acc) {
        return (b, t) -> {
            Acc in = fx ? new Acc(acc.cur) : null;
            if (b != null) stmts(b.stmts(), t, in);
            return fx ? in.cur : "True";
        };
    }

    /**
     * An if statement: with payouts in an arm, a value (each arm's payouts) bound to the next payouts and forced there;
     * without, its arms run for their checks and end in {@code True} (an {@code expect} of the chain), so only the taken
     * arm runs (D6).
     */
    private void ifStmt(Ir.If i, Seq s, Acc acc) {
        var blocks = new ArrayList<Ir.Block>();
        for (Ir.Branch b : i.branches()) blocks.add(b.then());
        if (i.otherwise() != null) blocks.add(i.otherwise());
        boolean fx = acc != null && blocks.stream().anyMatch(b -> reachesPay(b.stmts()));
        String code = chain(i.branches(), 0, i.otherwise(), s, statementArm(fx, acc));
        if (fx) acc.cur = force(s, code, fresh("payouts"));
        else s.line("expect " + code);
    }

    private void forStmt(Ir.For f, Seq s, Acc acc) {
        boolean fx = acc != null && reachesPay(f.body().stmts());
        String var = local(f.var());
        String walk;
        if (f.list() instanceof Ir.Range r) {
            // A range is walked, never built (§3.6): the fold walker takes the accumulator first.
            String from = ex(r.from(), s), to = ex(r.to(), s);
            String ok = fresh(fx ? "payouts" : "ok");
            Seq b = s.child();
            Acc a = fx ? new Acc(ok) : null;
            stmts(f.body().stmts(), b, a);
            String lam = "fn(" + ok + ", " + var + ") {\n" + b.out + b.ind + (fx ? a.cur : ok) + "\n" + s.ind + "}";
            walk = q("jlist.range_fold") + "(" + from + ", " + to + ", " + (fx ? acc.cur : "True") + ", " + lam + ")";
        } else {
            String recv = ex(f.list(), s);
            String in = fresh(fx ? "payouts" : "ok");
            Seq b = s.child();
            Acc a = fx ? new Acc(in) : null;
            stmts(f.body().stmts(), b, a);
            walk = q("list.foldl") + "(" + recv + ", " + (fx ? acc.cur : "True") + ", fn(" + var + ", " + in + ") {\n" + b.out + b.ind
                    + (fx ? a.cur : in) + "\n" + s.ind + "})";
        }
        if (fx) acc.cur = force(s, walk, fresh("payouts"));
        else s.line("expect " + walk);
    }

    private void matchStmt(Ir.MatchStmt m, Seq s, Acc acc) {
        String scrutinee = ex(m.scrutinee(), s);
        if (m.arms().size() == 1) {
            // One arm always runs: its bindings destructure the scrutinee (Aiken warns on a one-clause when, C7), and its
            // statements run here.
            Ir.Arm a = m.arms().get(0);
            destructure(s, a, m.scrutinee().type(), scrutinee);
            stmts(a.body().stmts(), s, acc);
            return;
        }
        boolean fx = acc != null && m.arms().stream().anyMatch(a -> reachesPay(a.body().stmts()));
        Arm arm = statementArm(fx, acc);
        var code = new StringBuilder("when ").append(scrutinee).append(" is {\n");
        for (Ir.Arm a : m.arms()) {
            Seq b = new Seq(s.ind + "    ");
            String v = arm.emit(a.body(), b);
            code.append(s.ind).append("  ").append(pattern(a, m.scrutinee().type())).append(" -> {\n").append(b.out).append(b.ind).append(v)
                    .append("\n").append(s.ind).append("  }\n");
        }
        code.append(s.ind).append("}");
        if (fx) acc.cur = force(s, code.toString(), fresh("payouts"));
        else s.line("expect " + code);
    }

    /** A one-arm match's bindings: {@code let <pattern> = scrutinee}, or {@code expect _ = scrutinee} when it binds nothing. */
    private void destructure(Seq s, Ir.Arm a, Ty scrutinee, String value) {
        // An arm that binds nothing still consumes the scrutinee (C12): its locals and constructors stay used, as the
        // use counts and imports have them.
        if (a.binds().isEmpty()) s.line("expect _ = " + value);
        else s.line("let " + pattern(a, scrutinee) + " = " + value);
    }

    // ------------------------------------------------------------------ expressions

    /** Whether an expression needs parentheses as an operand. */
    private static boolean compound(Ir.Expr e) {
        // Exhaustive (E6), as mayFail.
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
            case Ir.LocalRef x -> false;
            case Ir.StateRef x -> false;
            case Ir.StateField x -> false;
            case Ir.CtxRef x -> false;
            case Ir.NoneLit x -> false;
            case Ir.SomeOf x -> false;
            case Ir.GetField x -> false;
            case Ir.New x -> false;
            case Ir.Variant x -> false;
            case Ir.CallFn x -> false;
            case Ir.CallStd x -> false;
            case Ir.Prelude x -> false;
            case Ir.TimePred x -> false;
            // [...xs] alone is xs itself (E3), which may be any operand.
            case Ir.ListLit x -> x.items().isEmpty() && x.rest() != null && compound(x.rest());
            case Ir.ListProp x -> false;
            case Ir.Concat x -> false;
            case Ir.Contains x -> false;
            case Ir.Range x -> false;
            case Ir.ListArg x -> false;
            case Ir.Hof x -> false;
            case Ir.Fold x -> false;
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

    private String operand(Ir.Expr e, Seq s) {
        String r = ex(e, s);
        return compound(e) && !isName(r) ? "(" + r + ")" : r;
    }

    /** The support functions over {@code sliceByteString}, by their integer arguments' positions. */
    private static final Map<String, Set<Integer>> SLICES = Map.of("bytes.slice", Set.of(1, 2), "bytes.take", Set.of(1), "bytes.drop", Set.of(1));

    private static final BigInteger TWO_63 = BigInteger.TWO.pow(63);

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

    /** Each argument's checks in order, then what is left of each. */
    private List<String> args(List<Ir.Expr> args, Seq s) {
        var out = new ArrayList<String>();
        for (Ir.Expr a : args) out.add(ex(a, s));
        return out;
    }

    private String twin(AikenStd.Twin t, List<Ir.Expr> args, Seq s, String want) {
        messages.addAll(t.messages());
        var parts = new ArrayList<String>();
        if (t.ctx()) parts.add("ctx");
        Set<Integer> opaque = SLICES.getOrDefault(t.function(), Set.of());
        for (int i = 0; i < args.size(); i++) {
            String a = ex(args.get(i), s);
            // A slice's integers, unless a literal that fits 64 bits, are hidden from folding (see OPAQUE, C3): whatever
            // the analysis, the optimizer never sees a constant beyond 64 bits reach sliceByteString.
            if (opaque.contains(i) && !(args.get(i) instanceof Ir.Lit l && l.value() instanceof BigInteger v && v.abs().compareTo(TWO_63) < 0)) {
                helpers.putIfAbsent("j__opaque", OPAQUE);
                a = "j__opaque(" + a + ")";
            }
            parts.add(a);
        }
        return strict(s, q(t.function()) + "(" + String.join(", ", parts) + ")", t.mayFail(), want);
    }

    String ex(Ir.Expr e, Seq s) {
        return ex(e, s, null);
    }

    /**
     * {@code e}'s checks written to {@code s} in Java's order (each failing sub-expression bound and forced), and what is
     * left, which cannot fail. A node that can fail itself is bound too, as {@code want} when given.
     */
    private String ex(Ir.Expr e, Seq s, String want) {
        return switch (e) {
            case Ir.Lit l -> lit(l);
            case Ir.LocalRef r -> local(r.local());
            case Ir.StateRef x -> "state";
            case Ir.StateField x -> "state." + AikenNames.field(x.field());
            case Ir.CtxRef c -> "ctx." + switch (c.name()) {
                case "validFrom" -> "valid_from";
                case "validTo" -> "valid_to";
                default -> c.name();
            };
            case Ir.NoneLit n -> "None";
            case Ir.SomeOf x -> "Some(" + ex(x.value(), s) + ")";
            case Ir.GetField g -> operand(g.target(), s) + "." + AikenNames.field(g.field());
            case Ir.New n -> construct(n.record(), p.record(n.record()), n.values(), s);
            case Ir.Variant v -> construct(v.variant(), p.record(v.variant()), v.values(), s);
            case Ir.CallFn c -> force(s, names.fn(c.fn()) + "(" + String.join(", ", args(c.args(), s)) + ")", want);
            case Ir.CallStd c -> twin(AikenStd.row(c.binding()), c.args(), s, want);
            case Ir.Prelude c -> twin(AikenStd.PRELUDE.get(c.op()), c.args(), s, want);
            case Ir.TimePred t -> twin(AikenStd.PRELUDE.get(t.after() ? "after" : "before"), List.of(t.threshold()), s, want);
            // [...xs] with no other item is xs (E3): Aiken needs an element before a spread.
            case Ir.ListLit l when l.items().isEmpty() && l.rest() != null -> ex(l.rest(), s);
            case Ir.ListLit l -> {
                var items = new ArrayList<String>();
                for (Ir.Expr x : l.items()) items.add(ex(x, s));
                if (l.rest() != null) items.add(".." + ex(l.rest(), s));
                yield "[" + String.join(", ", items) + "]";
            }
            case Ir.Neg n -> "-" + operand(n.operand(), s);
            case Ir.Not n -> "!" + operand(n.operand(), s);
            case Ir.Arith a -> {
                String l = ex(a.left(), s), r = ex(a.right(), s);
                yield switch (a.op()) {
                    // A division fails on a zero divisor only: a non-zero literal one cannot.
                    case "/", "%" -> strict(s, q(a.op().equals("/") ? AikenStd.QUOTIENT : AikenStd.REMAINDER) + "(" + l + ", " + r + ")",
                            !(a.right() instanceof Ir.Lit lit && lit.value() instanceof BigInteger v && v.signum() != 0), want);
                    // A left operand of the same precedence needs no parentheses (Aiken's arithmetic is left-associative): a
                    // long chain stays flat, where nested parentheses cost Aiken's parser exponential time (C26, r4).
                    default -> (sameLevel(a.left(), a.op()) ? l : paren(a.left(), l)) + " " + a.op() + " " + paren(a.right(), r);
                };
            }
            case Ir.Compare c -> {
                // Both operands' checks first (C5), in the order JuLC runs them: what is left cannot fail. Java's order for
                // Int (compareTo, left then right) and bytes < and <=; bytes > and >= are JavaEmitter's lessThan(b, a), so
                // the right operand runs first there (review r11 C34).
                boolean swapped = !c.left().type().equals(Ty.INT) && (c.op().equals(">") || c.op().equals(">="));
                String r = swapped ? ex(c.right(), s) : null;
                String l = ex(c.left(), s);
                if (!swapped) r = ex(c.right(), s);
                if (c.left().type().equals(Ty.INT)) yield paren(c.left(), l) + " " + c.op() + " " + paren(c.right(), r);
                yield switch (c.op()) {
                    case "<" -> q(AikenStd.BYTES_LESS) + "(" + l + ", " + r + ")";
                    case "<=" -> q(AikenStd.BYTES_LESS_EQ) + "(" + l + ", " + r + ")";
                    case ">" -> q(AikenStd.BYTES_LESS) + "(" + r + ", " + l + ")";
                    default -> q(AikenStd.BYTES_LESS_EQ) + "(" + r + ", " + l + ")";
                };
            }
            case Ir.Equals x -> {
                String l = ex(x.left(), s), r = ex(x.right(), s);
                yield paren(x.left(), l) + (x.negate() ? " != " : " == ") + paren(x.right(), r);
            }
            case Ir.Logic l -> {
                String left = ex(l.left(), s);
                Seq rs = s.child();
                String right = ex(l.right(), rs);
                if (rs.empty()) yield (l.left() instanceof Ir.Logic ll && ll.op().equals(l.op()) && !left.contains("\n") ? left : paren(l.left(), left))
                        + " " + l.op() + " " + paren(l.right(), right);
                // The right operand's checks are lazy: they run only when Java evaluates it.
                String value = l.op().equals("&&")
                        ? "if " + left + " {\n" + rs.out + rs.ind + right + "\n" + s.ind + "} else {\n" + s.ind + "  False\n" + s.ind + "}"
                        : "if " + left + " {\n" + s.ind + "  True\n" + s.ind + "} else {\n" + rs.out + rs.ind + right + "\n" + s.ind + "}";
                yield force(s, value, want);
            }
            case Ir.Cond c -> ifValue(List.of(new Ir.Branch(c.cond(), new Ir.Block(List.of(), c.then(), c.pos()), c.pos())),
                    new Ir.Block(List.of(), c.otherwise(), c.pos()), s, want);
            case Ir.IfValue i -> ifValue(i.branches(), i.otherwise(), s, want);
            case Ir.Coalesce c -> {
                String o = ex(c.option(), s);
                String v = fresh("some");
                Seq d = new Seq(s.ind + "    ");
                String dv = ex(c.dflt(), d);
                String value = "when " + o + " is {\n" + s.ind + "  Some(" + v + ") -> " + v + "\n" + s.ind + "  None -> "
                        + block(d, dv, s.ind + "  ") + "\n" + s.ind + "}";
                yield strict(s, value, mayFail(c.dflt()), want);
            }
            case Ir.BlockValue b -> {
                Seq bs = s.child();
                stmts(b.block().stmts(), bs, null);
                String r = ex(b.block().result(), bs);
                yield strict(s, block(bs, r, s.ind), mayFail(b.block()), want);
            }
            case Ir.ListProp l -> {
                String xs = ex(l.list(), s);
                yield switch (l.op()) {
                    case "length" -> q("list.length") + "(" + xs + ")";
                    case "isEmpty" -> q("list.is_empty") + "(" + xs + ")";
                    case "head" -> q("list.head") + "(" + xs + ")";
                    case "reverse" -> q("list.reverse") + "(" + xs + ")";
                    case "sum" -> {
                        String x = fresh("x"), acc = fresh("acc");
                        yield q("list.foldl") + "(" + xs + ", 0, fn(" + x + ", " + acc + ") { " + acc + " + " + x + " })";
                    }
                    default -> throw new IllegalStateException("list property " + l.op());
                };
            }
            case Ir.Concat c -> {
                String l = ex(c.left(), s), r = ex(c.right(), s);
                yield q("list.concat") + "(" + l + ", " + r + ")";
            }
            case Ir.Contains c -> {
                String l = ex(c.list(), s), v = ex(c.value(), s);
                yield q("list.has") + "(" + l + ", " + v + ")";
            }
            case Ir.Hof h -> {
                String value;
                if (h.list() instanceof Ir.Range r) {
                    String from = ex(r.from(), s), to = ex(r.to(), s);
                    value = range(h.kind(), List.of(from, to, lambda(List.of(h.x()), h.body(), s)));
                } else {
                    String xs = ex(h.list(), s);
                    value = q("list." + h.kind()) + "(" + xs + ", " + lambda(List.of(h.x()), h.body(), s) + ")";
                }
                yield strict(s, value, mayFail(h.body()), want);
            }
            case Ir.Fold f -> {
                String value;
                if (f.list() instanceof Ir.Range r) {
                    String from = ex(r.from(), s), to = ex(r.to(), s), init = ex(f.init(), s);
                    value = range("fold", List.of(from, to, init, lambda(List.of(f.acc(), f.x()), f.body(), s)));
                } else {
                    String xs = ex(f.list(), s), init = ex(f.init(), s);
                    value = q("list.foldl") + "(" + xs + ", " + init + ", " + lambda(List.of(f.x(), f.acc()), f.body(), s) + ")";
                }
                yield strict(s, value, mayFail(f.body()), want);
            }
            case Ir.Match m -> {
                String scrutinee = ex(m.scrutinee(), s);
                boolean fails = m.arms().stream().anyMatch(a -> mayFail(a.body()));
                if (m.arms().size() == 1) {
                    // One clause: a destructuring let (Aiken warns on a one-clause when, C7).
                    Ir.Arm a = m.arms().get(0);
                    Seq b = s.child();
                    destructure(b, a, m.scrutinee().type(), scrutinee);
                    stmts(a.body().stmts(), b, null);
                    String r = ex(a.body().result(), b);
                    yield strict(s, block(b, r, s.ind), fails, want);
                }
                var code = new StringBuilder("when ").append(scrutinee).append(" is {\n");
                for (Ir.Arm a : m.arms()) {
                    Seq b = new Seq(s.ind + "    ");
                    stmts(a.body().stmts(), b, null);
                    String r = ex(a.body().result(), b);
                    code.append(s.ind).append("  ").append(pattern(a, m.scrutinee().type())).append(" -> ").append(block(b, r, s.ind + "  "))
                            .append("\n");
                }
                yield strict(s, code.append(s.ind).append("}").toString(), fails, want);
            }
            case Ir.Range r -> throw new IllegalStateException("range is only a receiver (the checker refuses it elsewhere)");
            case Ir.ListArg l -> twin(AikenStd.LISTS.get(l.op()), List.of(l.list(), l.arg()), s, want);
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

    /** {@code e} is an arithmetic {@code + -} (or {@code *}) under an operator of the same precedence. */
    private static boolean sameLevel(Ir.Expr e, String op) {
        if (!(e instanceof Ir.Arith x)) return false;
        boolean add = op.equals("+") || op.equals("-");
        return add ? x.op().equals("+") || x.op().equals("-") : op.equals("*") && x.op().equals("*");
    }

    private static String paren(Ir.Expr e, String r) {
        return compound(e) && !isName(r) ? "(" + r + ")" : r;
    }

    /** A value if-chain: each arm a value block; bound and forced when an arm (or a lazy condition) can fail. */
    private String ifValue(List<Ir.Branch> branches, Ir.Block otherwise, Seq s, String want) {
        String code = chain(branches, 0, otherwise, s, (b, t) -> {
            stmts(b.stmts(), t, null);
            return ex(b.result(), t);
        });
        boolean lazyFails = mayFail(otherwise);
        for (int k = 0; k < branches.size(); k++) lazyFails |= (k > 0 && mayFail(branches.get(k).cond())) || mayFail(branches.get(k).then());
        return strict(s, code, lazyFails, want);
    }

    private static String lit(Ir.Lit l) {
        return switch (l.value()) {
            case BigInteger v -> v.toString();
            case Boolean b -> b ? "True" : "False";
            case byte[] b -> {
                var out = new StringBuilder("#\"");
                for (byte x : b) out.append(String.format(Locale.ROOT, "%02x", x & 0xff));
                yield out.append("\"").toString();
            }
            default -> throw new IllegalStateException("literal " + l.value());
        };
    }

    /** A record or variant value: its fields by name, in declaration order (a field-less one is its constructor). */
    private String construct(String name, Ir.RecordType r, List<Ir.Expr> values, Seq s) {
        own(name);
        if (values.isEmpty()) return name;
        var parts = new ArrayList<String>();
        var fields = r.fieldNames();
        for (int i = 0; i < values.size(); i++) parts.add(AikenNames.field(fields.get(i)) + ": " + ex(values.get(i), s));
        return name + " { " + String.join(", ", parts) + " }";
    }

    /** {@code fn(x) { body }}: a lambda's body, its checks then its value. */
    private String lambda(List<Ir.Local> params, Ir.Block body, Seq s) {
        var ps = new ArrayList<String>();
        for (Ir.Local l : params) ps.add(local(l));
        String head = "fn(" + String.join(", ", ps) + ") ";
        Seq b = s.child();
        stmts(body.stmts(), b, null);
        String r = b.tail(ex(body.result(), b));
        if (b.empty() && !r.contains("\n")) return head + "{ " + r + " }";
        return head + "{\n" + b.out + b.ind + r + "\n" + s.ind + "}";
    }

    /**
     * {@code range(a, b).<kind>(…)}: the support library's walker {@code jlist.range_<kind>(a, b, rest…)} (any, all,
     * fold with the accumulator first, filter, map), which visits a, a + 1, …, b - 1 in order without building the range
     * (§3.6).
     */
    private String range(String kind, List<String> args) {
        if (!Set.of("any", "all", "fold", "filter", "map").contains(kind)) throw new IllegalStateException("range ." + kind);
        return q("jlist.range_" + kind) + "(" + String.join(", ", args) + ")";
    }

    /** A match arm's pattern: a variant with its bound fields, {@code Some(x)}/{@code None}, or {@code _} for several. */
    private String pattern(Ir.Arm a, Ty scrutinee) {
        if (a.ctors().size() > 1) return "_";
        String c = a.ctors().get(0);
        if (scrutinee instanceof Ty.OptT) {
            if (c.equals("None")) return "None";
            return "Some(" + (a.binds().isEmpty() ? "_" : local(a.binds().get(0))) + ")";
        }
        own(c);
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
            case Ty.Prim pr -> pr.equals(Ty.KEY) || pr.equals(Ty.HASH) ? "key" : pr.name().toLowerCase(Locale.ROOT);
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
                case Ty.Prim pr -> q("builtin.length_of_bytearray") + "(v) == 28";
                case Ty.ListT l -> q("list.all") + "(v, fn(x) { " + check(l.elem(), "x") + " })";
                case Ty.OptT o -> "when v is {\n    Some(x) -> " + check(o.elem(), "x") + "\n    None -> True\n  }";
                case Ty.Rec r -> {
                    var parts = new ArrayList<String>();
                    p.record(r.name()).fields().forEach((n, ft) -> {
                        if (Ty.needsCheck(ft, this::components)) parts.add(check(ft, "v." + AikenNames.field(n)));
                    });
                    yield parts.isEmpty() ? "True" : String.join(" && ", parts);
                }
                case Ty.EnumT e -> {
                    var variants = p.enumType(e.name()).variants().values();
                    var cases = new StringBuilder("when v is {\n");
                    for (Ir.RecordType vr : variants) {
                        var binds = new ArrayList<String>();
                        var parts = new ArrayList<String>();
                        int i = 0;
                        for (var f : vr.fields().entrySet()) {
                            if (!Ty.needsCheck(f.getValue(), this::components)) continue;
                            String x = "x" + (++i);
                            binds.add(AikenNames.field(f.getKey()) + ": " + x);
                            parts.add(check(f.getValue(), x));
                        }
                        String pat = own(vr.name()) + (vr.fields().isEmpty() ? "" : " { " + String.join(", ", binds)
                                + (binds.size() < vr.fields().size() ? (binds.isEmpty() ? ".." : ", ..") : "") + " }");
                        // One variant: a destructuring let (Aiken warns on a one-clause when, C7); it has a checked field.
                        if (variants.size() == 1) {
                            cases = new StringBuilder("let " + pat + " = v\n  " + String.join(" && ", parts));
                            break;
                        }
                        cases.append("    ").append(pat).append(" -> ").append(parts.isEmpty() ? "True" : String.join(" && ", parts)).append("\n");
                    }
                    yield variants.size() == 1 ? cases.toString() : cases.append("  }").toString();
                }
                default -> throw new IllegalStateException("not ported: " + Ty.show(t));
            };
            helpers.put(h, "/// (generated) A " + Ty.show(t) + " input is well formed: every Key and Hash in it has 28 bytes (ADR-0018 D5).\nfn "
                    + h + "(v: " + ty(t) + ") -> Bool {\n  " + body + "\n}\n\n");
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
                    if (c < 0x20 || c == 0x7f) out.append(String.format(Locale.ROOT, "\\u{%x}", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }
}
