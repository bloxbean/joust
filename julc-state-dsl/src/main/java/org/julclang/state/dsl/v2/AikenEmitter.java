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
 *       the support library's domain check never takes (likewise a shift, rotation or bit read: review r1 on #236, C3).
 *       Every integer argument of a slice, take, drop, shift, rotate or readBit goes through
 *       {@code j__opaque} (the identity, recursive, so never folded) unless it is a literal below 2^63 in magnitude: the
 *       program compiles and refuses at run time with the Java lowering's message.</li>
 *   <li><b>Effects (M2).</b> Each kind a method reaches (Effects.ORDER: pay, send, mint, accept, deposit, emit) is threaded
 *       as the Java lowering threads it: an arm, loop or match that makes effects returns the kinds it reaches (one as
 *       itself, several as a tuple), forced where the statement is; each effect's check has the Java key and order
 *       ({@code #send:}, {@code #mint:}, {@code #accept:}, {@code #deposit:}, then {@code #funds:} after the next state);
 *       lists are prepended and reversed at the end unless made at most once. The result is the Java method's record
 *       ({@code Outcome}, {@code Received}, {@code Settled}, {@code Created}), components in its order.</li>
 *   <li><b>Values (M2).</b> {@code joust/value} reproduces JuLC's PV11 Value builtins over data (Aiken v1.1.23 has none):
 *       a record holds a Value in its wire form ({@code jvalue.to_wire} where one is built, {@code jvalue.from_wire},
 *       forced, where one is read), as the Java lowering's {@code toWire}/{@code fromWire}; a record holding a Value
 *       compares its values made canonical (D6). Inline maps are association lists in canonical key order
 *       ({@code joust/map}); checked inputs, memos and read states are checked or decoded as the Java helpers do.</li>
 *   <li><b>Inputs nothing decodes (review r3 on #236).</b> Each params field a method reads, and each read state, is
 *       decoded in full at the method's (or invariant's) entry, forced, as a check (the body reads the original data),
 *       so no access path meets unchecked data. Stricter than JuLC, whose accessors check only the leaves they reach
 *       (I2's safe direction; the entry decode's key is their trace, an I8 exception for malformed deployment inputs
 *       only). On params, the Aiken code refuses where JuLC accepts: a malformed field read only on a branch not taken;
 *       a malformed part of a field copied whole (JuLC copies the data unchecked); a Key (or Hash) params field of
 *       another length read in an action (JuLC checks params Keys only in an init). On read states: a list copied whole
 *       with a leaf of another kind; a field the method never reads; an extra field; a wrong constructor tag. A params
 *       field never read is not decoded (as JuLC).</li>
 *   <li><b>Refuse-more classes (D12; review R1 on #243), each pinned by a direction test
 *       (JscV2AikenM3RawDataTest.theRefuseMoreClasses_areRefusedByAikenAndAcceptedByTheReference).</b> Class 1 (params
 *       and read states, the entry check): a purpose handler's params are decoded at entry like an action's
 *       ({@code #params:}), so a Key params field of another length (27 bytes) is refused where JuLC answers; it arises
 *       only from a mis-deployment (the params are the deployer's). Class 2 (the typed decode of the states a JOUST
 *       validator writes: own and object states, destinations, arriving values, migrate priors): they are not decoded
 *       here; the composed validator's typed {@code expect} reads each datum first and walks all of it, so a part of the
 *       wrong kind that the method never reads (a destination's owner an Int) is refused, where JuLC's accessors check
 *       only the leaves they reach.</li>
 * </ul>
 */
final class AikenEmitter {

    /** The words that start every generated Aiken module's header. */
    static final String HEADER = "GENERATED from %s by julc-state-dsl (ADR-0026, the Aiken backend). Do not edit: change the .jsc file.";

    /**
     * A parameter of a generated function: the Java method's parameter it stands for ({@code java}, by position), its
     * {@code .jsc} type (null for {@code Ctx} and {@code Funds}), the Aiken name, and its role (M2): {@code state},
     * {@code params}, {@code reads} (then {@code reads}: the params field naming the instance), {@code arg}, {@code ctx},
     * {@code funds}.
     */
    record Param(String java, Ty type, String aiken, String role, String reads) {
        Param(String java, Ty type, String aiken) {
            this(java, type, aiken, type == null ? "ctx" : "arg", null);
        }
    }

    /**
     * A generated transition: the {@code .jsc} method, its kind, the Aiken function, its parameters in order (the Java
     * method's: the state, the params, the read states, the method's own, {@code ctx}, {@code funds}), whether it takes
     * {@code Ctx}, and its result: {@code state}, {@code record} (a result record, {@code record} names it: the next
     * state and the effects, or a destroy's effects), {@code payouts} or {@code value} (a view's).
     */
    record Function(String method, Ir.Kind kind, String function, List<Param> params, boolean hasCtx, String returns, Ty result,
                    String record) {}

    /** A result record (M2): its name and its components in order ({@code state} first unless a destroy's), each typed. */
    record ResultRecord(String name, List<Map.Entry<String, String>> components) {}

    /** An invariant's function (M2b): the {@code .jsc} name, the Aiken function, and its parameters (the state, the params). */
    record InvariantFn(String name, String function, List<Param> params, String owned) {}

    /** The emitted modules, the transitions, and every message the Aiken code can trace (directly or in an adapter). */
    record Emitted(String modulePath, String typesAk, String transitionsAk, List<Function> functions, Set<String> messages,
                   boolean outcome, List<ResultRecord> records, List<InvariantFn> invariants) {}

    private final Ir.Program p;
    private final AikenNames names;
    /** The .jsc file the code being emitted comes from (its marks): the contract's, or a library's (M4). */
    private String file;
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
        this.ledgerReads = p.methods().stream().anyMatch(m -> m.kind() == Ir.Kind.CERTIFY || m.kind() == Ir.Kind.VOTE || m.kind() == Ir.Kind.PROPOSE);
        this.names = new AikenNames(p);
        this.file = p.fileName();
        this.redeemers = MessageKeys.redeemers(p);
    }

    /** Emits {@code p}, which {@link AikenGate#check} accepted. */
    static Emitted emit(Ir.Program p) {
        return AikenNames.forProgram(p, () -> new AikenEmitter(p).run());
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
        var invariants = new ArrayList<InvariantFn>();
        for (Ir.Invariant inv : p.invariants()) {
            int from = body.length();
            invariants.add(invariant(inv, body));
            bounded(body.substring(from), inv.pos());
        }
        for (Ir.Fn f : p.fns()) {
            int from = body.length();
            fn(f, body);
            bounded(body.substring(from), f.pos());
        }
        // M4: the fns of the .jsc libraries the contract imports (dependency-first), each marked with its library's file. The
        // libraries' Java (their @OnchainLibrary classes) is what the transition programs run; this is its Aiken twin.
        // F47 on ADR r26: each library is one block, between a header naming its class, file and SHA-256 and an end line,
        // so an auditor can cut it out and compare it across importers; its temporaries are numbered from the block's start,
        // so the block does not depend on the importer's code before it.
        for (Ir.Library l : p.libraries()) {
            file = l.fileName();
            int saved = counter;
            counter = 0;
            body.append(libraryHeader(l, "fns"));
            for (Ir.Fn f : l.fns()) {
                int from = body.length();
                try {
                    inLibrary = true;
                    names.inLibraryFn(() -> fn(f, body));
                    bounded(body.substring(from), f.pos());
                } catch (org.julclang.state.dsl.JscException e) {
                    throw new AikenGate.InLibrary(l, e);
                } finally {
                    inLibrary = false;
                }
            }
            body.append(libraryEnd(l));
            counter = Math.max(saved, counter);
            file = p.fileName();
        }
        // The force helper, when a force is left ({@link Seq#tail} removes some): an unused private fn is a warning.
        if (body.indexOf("expect j__seq(") >= 0 || helpers.values().stream().anyMatch(h -> h.contains("expect j__seq(")))
            body.append(SEQ.formatted(q("builtin.choose_data")));
        // Helpers in the order they were first needed; one may need another while it is built (placeholders first).
        for (String h : helpers.values()) body.append(h);
        String types = types();
        String transitions = header("transitions", "one function per init, action, destroy and view of the .jsc, in source order,"
                + " each with the same arguments and result as the Java method the .jsc lowering writes, and the contract's fns. The"
                + " validator re-runs them; authorisation and every transaction check live in the validator, as in the Java"
                + " lowering.") + imports(module) + "\n" + body;
        return new Emitted(module, types, transitions.stripTrailing() + "\n", List.copyOf(functions), Collections.unmodifiableSet(messages),
                outcome, resultRecords(), List.copyOf(invariants));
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
     * The program's peaks so far, over its functions: nesting depth, grouping parentheses, statements in one function,
     * branches in one function ({@link #MAX_DEPTH}, {@link #MAX_GROUPING}, {@link #MAX_STATEMENTS}, {@link #MAX_BRANCHES}).
     */
    private final int[] peaks = new int[4];

    /** {@code p}'s peaks ({@link #peaks}), from its emission: how near it comes to each shape limit (tests, the PR's table). */
    static int[] shape(Ir.Program p) {
        return AikenNames.forProgram(p, () -> {
            var e = new AikenEmitter(p);
            e.run();
            return e.peaks.clone();
        });
    }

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
        peaks[0] = Math.max(peaks[0], max);
        peaks[1] = Math.max(peaks[1], maxGrouping);
        peaks[2] = Math.max(peaks[2], statements);
        if (max > MAX_DEPTH) throw AikenGate.tooDeep(where(deepAt), max, MAX_DEPTH);
        if (maxGrouping > MAX_GROUPING) throw AikenGate.tooLong(where(groupAt), maxGrouping + " levels of parentheses in one expression", MAX_GROUPING,
                "Aiken v1.1.23 parses nested parentheses in time exponential in their depth");
        if (statements > MAX_STATEMENTS) throw AikenGate.tooLong(where(longAt), statements + " statements in one function", MAX_STATEMENTS,
                "Aiken v1.1.23 overflows its stack on long runs of statements");
    }

    /**
     * The first line of a library's block (F47 on ADR r26): its class, its file and the SHA-256 of the file as written (the
     * binding's {@code libraries} entry), and what the block holds. A plain comment, which Aiken attaches to nothing.
     */
    static String libraryHeader(Ir.Library l, String what) {
        return "// ---- begin .jsc library " + l.qualified() + " (" + l.fileName() + ", sha256 " + l.sourceSha256() + "): its " + what
                + " ----\n\n";
    }

    /** The last line of a library's block. */
    static String libraryEnd(Ir.Library l) {
        return "// ---- end .jsc library " + l.qualified() + " ----\n\n";
    }

    private static Syntax.Pos where(Syntax.Pos at) {
        return at != null ? at : new Syntax.Pos(1, 1);
    }

    // ------------------------------------------------------------------ types.ak

    /** The imports of {@code types.ak}: module path to the types it names (Aiken warns on an unused one). */
    private final TreeMap<String, TreeSet<String>> typesUses = new TreeMap<>();

    private String types() {
        var out = new StringBuilder();
        out.append("/// ").append(mark(p.state().pos())).append(" The state.\n");
        out.append(record("State", p.state()));
        for (Ir.RecordType r : p.records().values()) {
            out.append("/// ").append(mark(r.pos())).append("\n").append(record(r.name(), r));
        }
        for (Ir.EnumType e : p.enums().values()) {
            out.append("/// ").append(mark(e.pos())).append(e.events() ? " The events (ADR-0009 D5): constructors in declaration order (their"
                    + " tags).\n" : " Constructors in declaration order (their tags).\n");
            out.append(sum(e.name(), e));
        }
        // M2b: the params (Config), as the Java lowering's @Params record.
        if (p.params() != null) out.append("/// ").append(mark(p.params().pos())).append(" The params (ADR-0009 D1).\n").append(record(Ir.PARAMS, p.params()));
        // M4: each imported .jsc library's records and enums (dependency-first), under their own names, with the encodings of
        // their Java types (the library's @OnchainLibrary class), marked with the library's file.
        for (Ir.Library l : p.libraries()) {
            file = l.fileName();
            out.append(libraryHeader(l, "records and enums"));
            for (Ir.RecordType r : l.records().values()) {
                out.append("/// ").append(mark(r.pos())).append(" (the .jsc library ").append(l.fileName()).append(")\n").append(record(r.name(), r));
            }
            for (Ir.EnumType e : l.enums().values()) {
                out.append("/// ").append(mark(e.pos())).append(" (the .jsc library ").append(l.fileName())
                        .append(") Constructors in declaration order (their tags).\n");
                out.append(sum(e.name(), e));
            }
            out.append(libraryEnd(l));
            file = p.fileName();
        }
        // M2c: each imported contract's state and declared types, under C_T, with their own encodings: a read state is the
        // other contract's datum, whichever backend built it.
        for (Ir.Foreign f : AikenEmitter.foreign(p)) {
            out.append("/// (generated) ").append(f.name()).append("'s state, as its datum holds it (import contract, ADR-0011 D2).\n");
            out.append(record(AikenNames.typeName(f.state().name()), f.state()));
            for (Ir.RecordType r : f.records().values()) {
                out.append("/// (generated) ").append(f.name()).append("'s type ").append(r.name()).append(".\n").append(record(AikenNames.typeName(r.name()), r));
            }
            for (Ir.EnumType e : f.enums().values()) {
                out.append("/// (generated) ").append(f.name()).append("'s type ").append(e.name()).append(": constructors in declaration order.\n");
                out.append(sum(AikenNames.typeName(e.name()), e));
            }
        }
        // M2c: a receiving action's deposits, decoded (the Java lowering's Deposit__T).
        var deposits = new TreeMap<String, Ty>();
        for (Ir.Method m : p.methods()) {
            Ir.Mod rv = m.receives();
            if (rv != null && rv.type() != null) deposits.put(type(new Ty.DepositT(rv.type())), rv.type());
        }
        deposits.forEach((name, memo) -> {
            out.append("/// (generated) A deposit a receiving action reads: its value and its memo, decoded (ADR-0011 D3).\n");
            out.append("pub type ").append(name).append(" {\n  value: ").append(tyIn(Ty.VALUE, typesUses)).append(",\n  memo: ")
                    .append(tyIn(memo, typesUses)).append(",\n}\n\n");
        });
        for (ResultRecord r : resultRecords()) {
            if (r.name().equals("Outcome") && r.components().size() == 2 && r.components().get(1).getKey().equals("payouts")) {
                // M1's text, unchanged.
                typesUses.computeIfAbsent("joust/payout", k -> new TreeSet<>()).add("Payout");
                out.append("/// (generated) What an action that pays returns: the next state and its payouts in source order (the Java"
                        + " lowering's Outcome).\npub type Outcome {\n  state: State,\n  payouts: List<Payout>,\n}\n\n");
                continue;
            }
            out.append("/// (generated) ").append(describeRecord(r.name())).append(" (the Java lowering's ").append(r.name()).append(").\n");
            out.append("pub type ").append(r.name()).append(" {\n");
            for (var c : r.components()) out.append("  ").append(c.getKey()).append(": ").append(c.getValue()).append(",\n");
            out.append("}\n\n");
            for (var c : r.components()) recordUses(c.getValue(), typesUses);
        }
        var head = new StringBuilder(header("types", "the state, records and enums, each with the encoding of the Java type the"
                + " .jsc lowering generates (ADR-0018 D5), so the off-chain code generated from the same .jsc talks to this script"
                + " unchanged."));
        var lines = new ArrayList<String>();
        typesUses.forEach((path, names) -> lines.add("use " + path + ".{" + String.join(", ", names) + "}"));
        if (!lines.isEmpty()) head.append(String.join("\n", lines)).append("\n\n");
        return (head + out.toString()).stripTrailing() + "\n";
    }

    private static String describeRecord(String name) {
        return switch (name) {
            case "Outcome" -> "What an action with effects returns: the next state, then each kind of effect in source order";
            case "Received" -> "What an action that takes native assets returns: the next state, what it accepted, its other effects";
            case "Settled" -> "What a destroy returns when a destroy of the contract sends, mints, emits or deposits: its effects";
            case "Created" -> "What an init that accepts returns: the first state and what it accepted";
            case "Stepped" -> "What a batched action with effects returns when the direct actions' Outcome holds events: the next state and its payouts";
            case "Exchanged" -> "What an owned destroy that takes native assets returns: its effects and what it accepted";
            default -> name.endsWith("Outcome") ? "What an owned action with effects returns: the next object, then each kind of effect in source order"
                    : name.endsWith("Received") ? "What an owned action that takes native assets returns: the next object, what it accepted, its other effects"
                    : name.endsWith("Created") ? "What an owned init that accepts returns: the new object and what it accepted" : "A result record";
        };
    }

    /** Records the support-library or stdlib types named in an Aiken type text (a result record's component). */
    private static void recordUses(String aikenType, Map<String, TreeSet<String>> into) {
        for (String t : List.of("Payout", "Value", "Send", "Deposit")) {
            if (java.util.regex.Pattern.compile("\\b" + t + "\\b").matcher(aikenType).find()) {
                into.computeIfAbsent(LIB_TYPES.get(t), k -> new TreeSet<>()).add(t);
            }
        }
    }

    /** The module of each support-library or stdlib type the generated modules name. */
    static final Map<String, String> LIB_TYPES = Map.ofEntries(Map.entry("Value", "joust/value"), Map.entry("Address", "cardano/address"),
            Map.entry("Credential", "cardano/address"), Map.entry("Funds", "joust/funds"), Map.entry("Send", "joust/funds"),
            Map.entry("Deposit", "joust/funds"), Map.entry("DepositClaim", "joust/funds"), Map.entry("ForeignInstance", "joust/funds"),
            Map.entry("Ctx", "joust/context"), Map.entry("Payout", "joust/payout"),
            // M4: a BigMap is julc-state-api's MerkleMap (the support library's joust/bigmap).
            Map.entry("MerkleMap", "joust/bigmap"));

    /**
     * The result records the contract's methods return (M2; Effects.record): {@code Outcome}, {@code Received},
     * {@code Settled}, {@code Created}, in that order, each with its components ({@code state}, then each kind of
     * {@link Effects#recordKinds}).
     */
    private List<ResultRecord> resultRecords() {
        var names = new TreeSet<String>();
        for (Ir.Method m : p.methods()) {
            String r = Effects.record(p, m);
            if (r != null) names.add(r);
        }
        // The Java lowering's order: M2's records first (Outcome, Stepped, Received, Settled), then the others by name
        // (M3a: Created, Exchanged, the owned types' <T>Outcome, <T>Received, <T>Created).
        var order = new ArrayList<String>(List.of("Outcome", "Stepped", "Received", "Settled"));
        for (String r : names) if (!order.contains(r)) order.add(r);
        var out = new ArrayList<ResultRecord>();
        for (String r : order) {
            if (!names.contains(r)) continue;
            var comps = new ArrayList<Map.Entry<String, String>>();
            String state = Effects.stateOf(p, r);
            if (state != null) comps.add(Map.entry("state", AikenNames.typeName(state)));
            for (String k : Effects.recordKinds(p, r)) comps.add(Map.entry(Effects.component(k), kindType(k)));
            out.add(new ResultRecord(r, List.copyOf(comps)));
        }
        return out;
    }

    /** The Aiken type of a kind of effect's accumulation. */
    private static String kindType(String kind) {
        return switch (kind) {
            case "pay" -> "List<Payout>";
            case "send" -> "List<Send>";
            case "emit" -> "List<" + Ir.EVENT + ">";
            case "deposit" -> "List<Deposit>";
            default -> "Value";
        };
    }

    private List<String> fields(Ir.RecordType r) {
        var out = new ArrayList<String>();
        r.fields().forEach((n, t) -> out.add(AikenNames.field(n) + ": " + tyIn(t, typesUses)));
        return out;
    }

    private String record(String declared, Ir.RecordType r) {
        String name = AikenNames.typeName(declared);   // r27: a reserved name with "__" (idempotent: State, C_T, X__ stay)
        if (r.fields().isEmpty()) return "pub type " + name + " {\n  " + name + "\n}\n\n";
        var out = new StringBuilder("pub type ").append(name).append(" {\n");
        for (String f : fields(r)) out.append("  ").append(f).append(",\n");
        return out.append("}\n\n").toString();
    }

    private String sum(String declared, Ir.EnumType e) {
        String name = AikenNames.typeName(declared);   // r27, as record's
        var out = new StringBuilder("pub type ").append(name).append(" {\n");
        for (Ir.RecordType v : e.variants().values()) {
            out.append("  ").append(AikenNames.typeName(v.name()));
            if (!v.fields().isEmpty()) out.append(" { ").append(String.join(", ", fields(v))).append(" }");
            out.append("\n");
        }
        return out.append("}\n\n").toString();
    }

    /**
     * The imported contracts, by name: the IR holds them in an unordered map ({@code Map.copyOf}, whose iteration order
     * varies from one JVM to the next), and the generated modules and the binding must be the same bytes on every build.
     */
    static List<Ir.Foreign> foreign(Ir.Program p) {
        return new TreeMap<>(p.contracts()).values().stream().toList();
    }

    /** The Aiken type of a {@code .jsc} type, as the binding names it (the purposes' ledger types unqualified). */
    static String type(Ty t) {
        return type(t, false);
    }

    /**
     * The Aiken type of a {@code .jsc} type (the gate refused the others); {@code qualified}: a purposes' ledger type by
     * its module's alias ({@code j__ledger.TxCert}, {@code governance.Voter}), as the transitions write it (M3, {@link AikenGov}).
     */
    static String type(Ty t, boolean qualified) {
        return switch (t) {
            case Ty.Prim pr -> switch (pr.name()) {
                case "Int" -> "Int";
                case "Bool" -> "Bool";
                default -> "ByteArray";
            };
            case Ty.ListT l -> "List<" + type(l.elem(), qualified) + ">";
            case Ty.OptT o -> "Option<" + type(o.elem(), qualified) + ">";
            case Ty.Rec r -> AikenNames.typeName(r.name());
            case Ty.EnumT e -> AikenNames.typeName(e.name());
            // M2: an inline map is a canonical association list (keys are byte strings); the ledger types the support
            // library's and the stdlib's; an instance is julc-state-api's ForeignInstance; a deposit the claim, or decoded.
            case Ty.MapT m -> "Pairs<ByteArray, " + type(m.val(), qualified) + ">";
            case Ty.Ledger l -> l.name();
            case Ty.Instance i -> "ForeignInstance";
            case Ty.DepositT d -> d.memo() == null ? "DepositClaim" : "Deposit_" + Ty.mangle(d.memo());
            // M4: a BigMap is a MerkleMap (its root in the datum; ADR-0002, the support library's joust/bigmap).
            case Ty.BigMapT m -> "MerkleMap";
            // M3: the stdlib's governance and certificate types; a LedgerMap is the ledger's association list.
            case Ty.Gov g -> qualified && !g.equals(Gov.DATA) ? AikenGov.alias(g.name()) + "." + AikenGov.name(g.name()) : AikenGov.name(g.name());
            case Ty.LedgerMapT m -> "Pairs<" + type(m.key(), qualified) + ", " + type(m.val(), qualified) + ">";
        };
    }

    /** {@link #type}, the support-library and stdlib types in it recorded in {@code into} (module to names). */
    private static String tyIn(Ty t, Map<String, TreeSet<String>> into) {
        switch (t) {
            case Ty.ListT l -> tyIn(l.elem(), into);
            case Ty.OptT o -> tyIn(o.elem(), into);
            case Ty.MapT m -> tyIn(m.val(), into);
            case Ty.Ledger l -> into.computeIfAbsent(LIB_TYPES.get(l.name()), k -> new TreeSet<>()).add(l.name());
            case Ty.Instance i -> into.computeIfAbsent("joust/funds", k -> new TreeSet<>()).add("ForeignInstance");
            case Ty.DepositT d -> {
                if (d.memo() == null) into.computeIfAbsent("joust/funds", k -> new TreeSet<>()).add("DepositClaim");
            }
            case Ty.BigMapT m -> into.computeIfAbsent("joust/bigmap", k -> new TreeSet<>()).add("MerkleMap");
            default -> { }
        }
        return type(t);
    }

    // ------------------------------------------------------------------ imports

    /** The module aliases the transitions call through, as they are written (C6: recorded, never read back from the text). */
    private final Set<String> aliases = new TreeSet<>();
    /** The contract's own types and constructors the transitions name. */
    private final Set<String> owns = new TreeSet<>();
    /** The support-library and stdlib types and constructors the transitions name, by module path. */
    private final TreeMap<String, TreeSet<String>> libUses = new TreeMap<>();
    private boolean ctxUsed, payoutUsed;

    /** A support-library or stdlib type or constructor, recorded for the imports. */
    private String lib(String module, String name) {
        libUses.computeIfAbsent(module, k -> new TreeSet<>()).add(name);
        return name;
    }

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

    /** {@link #type}, each of the contract's types (and the library's) in it recorded for the imports. */
    private String ty(Ty t) {
        switch (t) {
            // Containers from their elements as ty renders them (review C2 on #243: a ledger type inside, such as an
            // Option<GovernanceActionId>, keeps its module's qualification; every other element renders as type does).
            case Ty.ListT l -> {
                return "List<" + ty(l.elem()) + ">";
            }
            case Ty.OptT o -> {
                return "Option<" + ty(o.elem()) + ">";
            }
            case Ty.MapT m -> {
                return "Pairs<ByteArray, " + ty(m.val()) + ">";
            }
            case Ty.Rec r -> own(AikenNames.typeName(r.name()));
            case Ty.EnumT e -> own(AikenNames.typeName(e.name()));
            case Ty.DepositT d -> {
                if (d.memo() != null) own(type(t));
            }
            // M3: a ledger type by its module's alias (recorded for the imports); a LedgerMap's key and value.
            case Ty.Gov g -> {
                if (!g.equals(Gov.DATA)) aliases.add(AikenGov.alias(g.name()));
                return type(t, true);
            }
            case Ty.LedgerMapT m -> {
                return "Pairs<" + ty(m.key()) + ", " + ty(m.val()) + ">";
            }
            default -> { }
        }
        return tyIn(t, libUses);
    }

    /**
     * The imports the transitions need: each module alias they call through, each type they name (Aiken warns on an
     * unused one), one {@code use} per module ({@code use joust/value.{Value} as jvalue}).
     */
    private String imports(String module) {
        var names = new TreeMap<String, TreeSet<String>>();
        var as = new TreeMap<String, String>();
        for (String alias : aliases) {
            String entry = AikenStd.MODULES.get(alias);
            if (entry == null) throw new IllegalStateException("no module for the alias " + alias);
            int k = entry.indexOf(" as ");
            String path = k < 0 ? entry : entry.substring(0, k);
            names.computeIfAbsent(path, x -> new TreeSet<>());
            if (k >= 0) as.put(path, entry.substring(k + 4));
        }
        if (ctxUsed) names.computeIfAbsent("joust/context", x -> new TreeSet<>()).add("Ctx");
        if (payoutUsed) names.computeIfAbsent("joust/payout", x -> new TreeSet<>()).add("Payout");
        libUses.forEach((path, ns) -> names.computeIfAbsent(path, x -> new TreeSet<>()).addAll(ns));
        if (!owns.isEmpty()) names.put(module + "/types", new TreeSet<>(owns));
        var lines = new TreeSet<String>();
        names.forEach((path, ns) -> lines.add("use " + path + (ns.isEmpty() ? "" : ".{" + String.join(", ", ns) + "}")
                + (as.containsKey(path) ? " as " + as.get(path) : "")));
        return String.join("\n", lines) + "\n";
    }

    // ------------------------------------------------------------------ uses and strictness

    /** Counts each local's reads in every body (a checked parameter is read once more, by its check). */
    private void countUses() {
        for (Ir.Method m : p.methods()) {
            new Counter().block(m.body());
            for (Ir.Local l : m.checked()) uses.merge(l, 1, Integer::sum);
            // M2c: a read state is checked too when its type needs it (#read:).
            for (Ir.Read r : m.reads()) if (Ty.needsCheck(r.local().type, this::components)) uses.merge(r.local(), 1, Integer::sum);
            // M3c: so is the prior state of a migrate (#old:).
            if (m.migration() != null && Ty.needsCheck(m.migration().old().type, this::components)) uses.merge(m.migration().old(), 1, Integer::sum);
        }
        for (Ir.Invariant inv : p.invariants()) new Counter().block(inv.body());
        for (Ir.Fn f : p.fns()) new Counter().block(f.body());
        for (Ir.Library l : p.libraries()) for (Ir.Fn f : l.fns()) new Counter().block(f.body());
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
                case Ir.Send x -> {
                    expr(x.to());
                    expr(x.value());
                    if (x.datum() != null) expr(x.datum());
                }
                case Ir.Mint x -> {
                    expr(x.name());
                    expr(x.qty());
                }
                case Ir.Accept x -> expr(x.value());
                case Ir.Emit x -> expr(x.event());
                case Ir.Deposit x -> {
                    expr(x.target());
                    expr(x.value());
                    expr(x.memo());
                }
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
                case Ir.MapHof h -> {
                    expr(h.map());
                    block(h.body());
                }
                case Ir.MapFold f -> {
                    expr(f.map());
                    expr(f.init());
                    block(f.body());
                }
                case Ir.MapEmpty x -> { }
                case Ir.FundsRef x -> { }
                case Ir.ParamsRef x -> { }
                case Ir.MapOp x -> children(e).forEach(this::expr);
                case Ir.LedgerOp x -> children(e).forEach(this::expr);
                case Ir.DepositField x -> children(e).forEach(this::expr);
                case Ir.CallJava c -> throw new IllegalStateException("not ported");
                case Ir.BigEmpty x -> { }
                case Ir.BigOp x -> children(e).forEach(this::expr);
            }
        }
    }

    /** The sub-expressions of a node without blocks (the gate's M1 and M2 nodes). */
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
            case Ir.MapEmpty m -> List.of();
            case Ir.MapOp m -> {
                var out = new ArrayList<Ir.Expr>();
                out.add(m.map());
                out.addAll(m.args());
                yield out;
            }
            case Ir.FundsRef f -> List.of();
            case Ir.LedgerOp o -> o.args();
            case Ir.ParamsRef r -> List.of();
            case Ir.DepositField d -> List.of(d.target());
            case Ir.MapHof m -> throw new IllegalStateException("a block node");
            case Ir.MapFold m -> throw new IllegalStateException("a block node");
            case Ir.CallJava c -> throw new IllegalStateException("not ported");
            case Ir.BigEmpty m -> List.of();
            case Ir.BigOp m -> {
                var out = new ArrayList<Ir.Expr>();
                out.add(m.map());
                out.addAll(m.args());
                yield out;
            }
        };
    }

    /** Whether evaluating {@code e} can fail on well-typed values (a check, a division, a call). Conservative. */
    boolean mayFail(Ir.Expr e) {
        // Exhaustive (E6): a node added to the IR does not compile here until it is classified, so it can never count as
        // "cannot fail" (and lose its strict evaluation) by default.
        return switch (e) {
            case Ir.Lit l -> false;
            case Ir.LocalRef r -> false;
            case Ir.StateRef x -> false;
            // M2c: a Value read out of a record is its wire form, made canonical (jvalue.from_wire, which fails on a malformed
            // one, as JuLC's fold does).
            case Ir.StateField x -> x.type().equals(Ty.VALUE);
            case Ir.CtxRef c -> false;
            case Ir.NoneLit n -> false;
            case Ir.CallFn c -> true;
            case Ir.ListArg l -> AikenStd.LISTS.get(l.op()).mayFail() || anyFails(children(e));
            case Ir.CallStd c -> AikenStd.row(c.binding()).mayFail() || (byEquality(c) && eqFails(listElem(c))) || anyFails(c.args());
            case Ir.Prelude c -> AikenStd.PRELUDE.get(c.op()).mayFail() || anyFails(c.args());
            case Ir.TimePred t -> AikenStd.PRELUDE.get(t.after() ? "after" : "before").mayFail() || mayFail(t.threshold());
            // A division fails on a zero divisor only: a non-zero literal one cannot.
            case Ir.Arith a -> (a.op().equals("/") || a.op().equals("%")) && !(a.right() instanceof Ir.Lit l && l.value() instanceof BigInteger v
                    && v.signum() != 0) || mayFail(a.left()) || mayFail(a.right());
            case Ir.SomeOf x -> anyFails(children(e));
            case Ir.GetField x -> x.type().equals(Ty.VALUE) || anyFails(children(e));
            case Ir.New x -> anyFails(children(e));
            case Ir.Variant x -> anyFails(children(e));
            case Ir.ListLit x -> anyFails(children(e));
            case Ir.Neg x -> anyFails(children(e));
            case Ir.Not x -> anyFails(children(e));
            case Ir.Compare x -> anyFails(children(e));
            // M2c: records holding a Value compare their values made canonical (from_wire can fail); C9: ledger values.
            case Ir.Equals x -> eqFails(x.operand()) || anyFails(children(e));
            case Ir.Logic x -> anyFails(children(e));
            case Ir.Cond x -> anyFails(children(e));
            case Ir.Coalesce x -> anyFails(children(e));
            case Ir.ListProp x -> anyFails(children(e));
            case Ir.Concat x -> anyFails(children(e));
            case Ir.Contains x -> eqFails(x.elem()) || anyFails(children(e));
            case Ir.Range x -> anyFails(children(e));
            case Ir.BlockValue b -> mayFail(b.block());
            case Ir.IfValue i -> {
                boolean f = mayFail(i.otherwise());
                for (Ir.Branch b : i.branches()) f |= mayFail(b.cond()) || mayFail(b.then());
                yield f;
            }
            case Ir.Hof h -> mayFail(h.list()) || mayFail(h.body());
            case Ir.Fold f -> mayFail(f.list()) || mayFail(f.init()) || mayFail(f.body());
            case Ir.Match m -> mayFail(m.scrutinee()) || m.arms().stream().anyMatch(a -> armFails(a, m.scrutinee().type()));
            // M2: Map.set refuses a key over 64 bytes; the other map operations read.
            case Ir.MapEmpty m -> false;
            case Ir.MapOp m -> m.op().equals("set") || anyFails(children(e));
            case Ir.MapHof h -> mayFail(h.map()) || mayFail(h.body());
            case Ir.MapFold f -> mayFail(f.map()) || mayFail(f.init()) || mayFail(f.body());
            case Ir.FundsRef f -> false;
            case Ir.LedgerOp o -> AikenStd.LEDGER.get(o.op()).mayFail() || anyFails(o.args());
            case Ir.ParamsRef r -> r.type().equals(Ty.VALUE);
            case Ir.DepositField d -> anyFails(children(e));
            case Ir.CallJava c -> throw new IllegalStateException("not ported");
            // M4: a read fails on a key outside the proven read set (MerkleMaps.missing); a write checks its key's length
            // (unless a Key or Hash) and an Int value's sign and size; isEmpty reads the root and the writes only.
            case Ir.BigEmpty m -> false;
            case Ir.BigOp m -> bigFails(m) || anyFails(children(e));
        };
    }

    /**
     * Whether running match arm {@code a} can fail: its body, or its pattern. A variant pattern binding a Value field makes
     * it canonical ({@code jvalue.from_wire}, which fails on a malformed one, as the Java lowering's {@code fromWire} in
     * its arm helper's arguments does; {@link #pattern}). Review r10 on #238 (C30): a match counted only its bodies, so a
     * match binding a Value was left unforced and, as structural {@code contains}'s argument, moved into {@code list.any}'s
     * predicate, never run on an empty list.
     */
    boolean armFails(Ir.Arm a, Ty scrutinee) {
        return patternFails(a, scrutinee) || mayFail(a.body());
    }

    /** Whether {@code a}'s pattern runs a conversion that can fail ({@link #pattern}: a bound Value field, read via from_wire). */
    static boolean patternFails(Ir.Arm a, Ty scrutinee) {
        if (a.ctors().size() > 1 || scrutinee instanceof Ty.OptT || scrutinee.equals(Ty.CREDENTIAL)) return false;
        for (Ir.Local l : a.binds()) if (l.type.equals(Ty.VALUE)) return true;
        return false;
    }

    /** Whether a value of {@code t} holds a Value in a record or variant field (its equality then compares values, D6). */
    boolean holdsValue(Ty t) {
        return holdsValue(t, new HashSet<>());
    }

    /**
     * Review C9 on #243: a program with a certify, vote or propose handler may read ledger values the validator binds
     * with {@code let}. Credentials and addresses compare as AddressAdapter compares them in every program ({@link
     * #structural}, #236); such a program also compares an Option, and anything holding one, by its index only
     * ({@code j__ledger.is_present}/{@code is_empty}: Optional.isPresent/isEmpty), a record or a variant field by field,
     * never as whole data. Its credential and option comparisons can fail (an unknown index), so they are forced. Every
     * other program compares decoded options, where both readings agree, and keeps its output.
     */
    private final boolean ledgerReads;

    boolean mirrors(Ty t) {
        return (ledgerReads || inLibrary) && mirrors(t, new HashSet<>());
    }

    /**
     * #262 C303: whether a library's fns are being emitted. Their comparisons are then always C9's (an option by its index,
     * records field by field), with helpers of their own names ({@code eqm__}, {@code j__index_of_m__}), so a library's
     * block is the same text in every importer, with or without ledger reads. On decoded values the two readings agree, so
     * a library fn's verdict is unchanged in an importer without ledger reads; in one with them it is the reading it needs.
     */
    private boolean inLibrary;

    private boolean mirrors(Ty t, Set<String> seen) {
        return switch (t) {
            case Ty.Ledger l -> l.equals(Ty.CREDENTIAL) || l.equals(Ty.ADDRESS);
            case Ty.OptT o -> true;
            case Ty.ListT l -> mirrors(l.elem(), seen);
            case Ty.MapT m -> mirrors(m.val(), seen);
            case Ty.Rec r -> seen.add(r.name()) && components(r.name()).stream().anyMatch(x -> mirrors(x, seen));
            case Ty.EnumT e -> seen.add(e.name()) && components(e.name()).stream().anyMatch(x -> mirrors(x, seen));
            default -> false;
        };
    }

    /**
     * Whether equality of {@code t} needs the generated structural comparison instead of {@code ==} on the data: it holds a
     * Value (compared as values, D6) or a credential or an address (compared as JuLC's {@code AddressAdapter} compares them,
     * with tag dispatch: {@code jaddr.same_credential}, {@code jaddr.same_address}; #236, the author's address helpers).
     */
    boolean structural(Ty t) {
        return structural(t, new HashSet<>());
    }

    private boolean structural(Ty t, Set<String> seen) {
        return switch (t) {
            case Ty.Ledger l -> l.equals(Ty.VALUE) || l.equals(Ty.ADDRESS) || l.equals(Ty.CREDENTIAL);
            case Ty.ListT l -> structural(l.elem(), seen);
            case Ty.OptT o -> structural(o.elem(), seen);
            case Ty.MapT m -> structural(m.val(), seen);
            case Ty.Rec r -> seen.add(r.name()) && components(r.name()).stream().anyMatch(x -> structural(x, seen));
            case Ty.EnumT e -> seen.add(e.name()) && components(e.name()).stream().anyMatch(x -> structural(x, seen));
            default -> false;
        };
    }

    /**
     * Whether {@code t}'s equality is a helper, not {@code ==}: a Value inside, a credential or an address ({@link
     * #structural}), or, in a program with ledger reads, an option ({@link #mirrors}).
     */
    private boolean helperEq(Ty t) {
        return !t.equals(Ty.VALUE) && (structural(t) || mirrors(t));
    }

    /** Whether {@code t}'s equality can fail: a Value made canonical, or a ledger value nothing decoded (C9). */
    private boolean eqFails(Ty t) {
        return holdsValue(t) || mirrors(t);
    }

    private boolean holdsValue(Ty t, Set<String> seen) {
        return switch (t) {
            case Ty.Ledger l -> l.equals(Ty.VALUE);
            case Ty.ListT l -> holdsValue(l.elem(), seen);
            case Ty.OptT o -> holdsValue(o.elem(), seen);
            case Ty.MapT m -> holdsValue(m.val(), seen);
            case Ty.Rec r -> seen.add(r.name()) && components(r.name()).stream().anyMatch(x -> holdsValue(x, seen));
            case Ty.EnumT e -> seen.add(e.name()) && components(e.name()).stream().anyMatch(x -> holdsValue(x, seen));
            default -> false;
        };
    }

    private boolean anyFails(List<Ir.Expr> es) {
        for (Ir.Expr x : es) if (mayFail(x)) return true;
        return false;
    }

    private boolean mayFail(Ir.Block b) {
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

    /** The effect kinds a list of statements reaches (JavaEmitter.Free's walk). */
    private static Set<String> reaches(List<Ir.Stmt> ss) {
        var f = new JavaEmitter.Free();
        for (Ir.Stmt s : ss) f.stmt(s);
        return f.kinds;
    }

    // Exhaustive over Ir.Stmt, as JavaEmitter.countEffects: a kind made once and in no loop needs no reverse.
    private static void countEffects(List<Ir.Stmt> ss, Map<String, Integer> n, boolean loop) {
        for (Ir.Stmt s : ss) {
            String k = switch (s) {
                case Ir.Pay x -> "pay";
                case Ir.Send x -> "send";
                case Ir.Emit x -> "emit";
                case Ir.Deposit x -> "deposit";
                case Ir.Let x -> null;
                case Ir.Require x -> null;
                case Ir.Mint x -> null;
                case Ir.Accept x -> null;
                case Ir.If x -> null;
                case Ir.For x -> null;
                case Ir.MatchStmt x -> null;
            };
            if (k != null) n.merge(k, loop ? 2 : 1, Integer::sum);
            switch (s) {
                case Ir.If i -> {
                    for (Ir.Branch b : i.branches()) countEffects(b.then().stmts(), n, loop);
                    if (i.otherwise() != null) countEffects(i.otherwise().stmts(), n, loop);
                }
                case Ir.MatchStmt ms -> ms.arms().forEach(a -> countEffects(a.body().stmts(), n, loop));
                case Ir.For f -> countEffects(f.body().stmts(), n, true);
                case Ir.Let x -> { }
                case Ir.Require x -> { }
                case Ir.Pay x -> { }
                case Ir.Send x -> { }
                case Ir.Mint x -> { }
                case Ir.Accept x -> { }
                case Ir.Emit x -> { }
                case Ir.Deposit x -> { }
            }
        }
    }

    /** The empty accumulation of every kind: an empty list (payouts, sends, events, deposits) and the empty value. */
    private static final String NONE = "[]";

    /** Whether the method being emitted reads {@code funds} or {@code params} (its parameter is then named without {@code _}). */
    private boolean fundsRead, paramsRead;

    private String funds() {
        fundsRead = true;
        return "funds";
    }

    private String params() {
        paramsRead = true;
        return "params";
    }

    /**
     * Each params field {@code body} reads, decoded in full here and forced, as a check (r3 on #236; r4: the result is
     * discarded and the original data read). An Int or Bytes field fails bare, as the Java lowering's accessor; any
     * other with {@code k}.
     */
    private void checkParams(Ir.Block body, Seq s, String k) {
        var read = new HashSet<String>();
        paramsFields(body, read);
        for (var f : p.record(Ir.PARAMS).fields().entrySet()) {
            if (!read.contains(f.getKey())) continue;
            if (!(f.getValue() instanceof Ty.Prim pr && (pr.equals(Ty.INT) || pr.equals(Ty.BYTES)))) messages.add(k);
            force(s, decodeAt(f.getValue(), params() + "." + AikenNames.field(f.getKey()), k), "params__" + AikenNames.field(f.getKey()));
        }
    }

    /**
     * #253 r7 C-params (from #262 seed-04; ADR-0026 D12 class 1, "the entry check ({@code #params:}): a params field read
     * only on a branch not taken"): each method that reads at least one params field, by its redeemer word
     * ({@link MessageKeys#redeemer}), with the key its entry decode of those fields fails with ({@link #checkParams}:
     * {@code #params:<redeemer>.0}; an Int or Bytes field fails bare, untraced). The same condition {@link #method} emits
     * the decode under; a method that reads no params field is absent.
     */
    static Map<String, Set<String>> paramsEntryKeys(Ir.Program p) {
        var out = new TreeMap<String, Set<String>>();
        if (p.params() == null) return out;
        var redeemers = MessageKeys.redeemers(p);
        for (Ir.Method m : p.methods()) {
            String word = MessageKeys.redeemer(p, redeemers, m);
            if (word == null || !Effects.usage(m).params || !Effects.takesParams(p, m)) continue;
            var read = new HashSet<String>();
            paramsFields(m.body(), read);
            read.retainAll(p.record(Ir.PARAMS).fields().keySet());
            if (!read.isEmpty()) out.put(word, Set.of(MessageKeys.key("params", word, 0)));
        }
        return out;
    }

    /**
     * #253 r8 C345 (the coordinator's ruling, option 2): the steps of each arm's params entry check, as {@link #method}
     * emits them, by its redeemer word, for the differential to compute the form a refusal there takes (never inferred
     * from a trace). In order: a creating method's well-formedness check of the whole params ({@link #check} on the params
     * record: each checked field read by position, {@code check <i> <kind>}), then each params field the method reads, in
     * record order, decoded in full ({@link #checkParams}, {@link #decodeAt}: {@code decode <i> <kind>}). A kind is
     * {@code int}, {@code bytes} (a leaf: a value of another kind fails bare), {@code key} (a Key or Hash: un_b_data, bare on
     * another kind, then 28 bytes or the key), {@code bool} (un_constr_data, bare on another kind, then tag 0 or 1 with no
     * field or the key), or {@code other} (any other type: not modelled, so no position). Every step reads its field by
     * position from the params data (Aiken validates no validator parameter: un_constr_data and the list walk fail bare);
     * every keyed failure names {@code #params:<word>.0} ({@link #paramsEntryKeys}), the plan's first entry
     * ({@code key <k>}). A method with no step is absent.
     */
    static Map<String, List<String>> paramsEntryPlan(Ir.Program p) {
        var out = new TreeMap<String, List<String>>();
        if (p.params() == null) return out;
        var redeemers = MessageKeys.redeemers(p);
        java.util.function.Function<String, List<Ty>> components = name -> {
            if (p.enumType(name) != null) {
                var c = new ArrayList<Ty>();
                p.enumType(name).variants().values().forEach(v -> c.addAll(v.fields().values()));
                return c;
            }
            return List.copyOf(p.record(name).fields().values());
        };
        var fields = List.copyOf(p.record(Ir.PARAMS).fields().entrySet());
        for (Ir.Method m : p.methods()) {
            String word = MessageKeys.redeemer(p, redeemers, m);
            if (word == null) continue;
            var steps = new ArrayList<String>();
            // method(): the creating method's check of the params it is made under (#params:), before the decode.
            if (m.kind().createsInstance() && Ty.needsCheck(new Ty.Rec(Ir.PARAMS), components)) {
                for (int i = 0; i < fields.size(); i++) {
                    Ty t = fields.get(i).getValue();
                    if (Ty.needsCheck(t, components)) steps.add("check " + i + " " + (t.equals(Ty.KEY) || t.equals(Ty.HASH) ? "key" : "other"));
                }
            }
            // method(): checkParams under the same condition paramsEntryKeys states.
            if (Effects.usage(m).params && Effects.takesParams(p, m)) {
                var read = new HashSet<String>();
                paramsFields(m.body(), read);
                for (int i = 0; i < fields.size(); i++) {
                    if (!read.contains(fields.get(i).getKey())) continue;
                    Ty t = fields.get(i).getValue();
                    String kind = t.equals(Ty.INT) ? "int" : t.equals(Ty.BYTES) ? "bytes" : t.equals(Ty.KEY) || t.equals(Ty.HASH) ? "key"
                            : t.equals(Ty.BOOL) ? "bool" : "other";
                    steps.add("decode " + i + " " + kind);
                }
            }
            if (!steps.isEmpty()) {
                steps.add(0, "key " + MessageKeys.key("params", word, 0));
                out.put(word, List.copyOf(steps));
            }
        }
        return out;
    }

    /**
     * The params fields {@code b} (a method's body, or a block in it; null for none) reads: every {@link Ir.ParamsRef}
     * in it, through every statement, sub-expression and nested block. An explicit walk over the IR's sealed types, never
     * reflection: the Node-only Aiken engine (a GraalVM Web Image) has no record metadata for the IR, so a reflective walk
     * fails there on every contract with params (JSC0005, #286). A new node kind does not compile here until it is walked
     * (the switches are exhaustive, E6); a new expression-, block- or list-bearing component of an existing node compiles,
     * and {@code AikenParamsFieldsTest} fails until it is walked (a params field read only there would lose its entry decode).
     */
    static void paramsFields(Ir.Block b, Set<String> into) {
        if (b == null) return;
        for (Ir.Stmt s : b.stmts()) paramsFields(s, into);
        paramsFields(b.result(), into);
    }

    private static void paramsFields(Ir.Stmt s, Set<String> into) {
        switch (s) {
            case Ir.Let l -> paramsFields(l.value(), into);
            case Ir.Require r -> paramsFields(r.cond(), into);
            case Ir.Pay p -> {
                paramsFields(p.to(), into);
                paramsFields(p.amount(), into);
            }
            case Ir.Send x -> {
                paramsFields(x.to(), into);
                paramsFields(x.value(), into);
                paramsFields(x.datum(), into);
            }
            case Ir.Deposit d -> {
                paramsFields(d.target(), into);
                paramsFields(d.value(), into);
                paramsFields(d.memo(), into);
            }
            case Ir.Mint m -> {
                paramsFields(m.name(), into);
                paramsFields(m.qty(), into);
            }
            case Ir.Accept a -> paramsFields(a.value(), into);
            case Ir.Emit e -> paramsFields(e.event(), into);
            case Ir.If i -> {
                paramsBranches(i.branches(), into);
                paramsFields(i.otherwise(), into);
            }
            case Ir.For f -> {
                paramsFields(f.list(), into);
                paramsFields(f.body(), into);
            }
            case Ir.MatchStmt m -> {
                paramsFields(m.scrutinee(), into);
                for (Ir.Arm a : m.arms()) paramsFields(a.body(), into);
            }
        }
    }

    private static void paramsBranches(List<Ir.Branch> branches, Set<String> into) {
        for (Ir.Branch br : branches) {
            paramsFields(br.cond(), into);
            paramsFields(br.then(), into);
        }
    }

    private static void paramsFields(List<Ir.Expr> es, Set<String> into) {
        for (Ir.Expr e : es) paramsFields(e, into);
    }

    private static void paramsFields(Ir.Expr e, Set<String> into) {
        if (e == null) return;
        switch (e) {
            case Ir.ParamsRef r -> into.add(r.field());
            case Ir.Lit x -> { }
            case Ir.LocalRef x -> { }
            case Ir.StateRef x -> { }
            case Ir.StateField x -> { }
            case Ir.CtxRef x -> { }
            case Ir.NoneLit x -> { }
            case Ir.MapEmpty x -> { }
            case Ir.BigEmpty x -> { }
            case Ir.FundsRef x -> { }
            case Ir.SomeOf x -> paramsFields(x.value(), into);
            case Ir.GetField x -> paramsFields(x.target(), into);
            case Ir.New x -> paramsFields(x.values(), into);
            case Ir.Variant x -> paramsFields(x.values(), into);
            case Ir.CallFn x -> paramsFields(x.args(), into);
            case Ir.CallStd x -> paramsFields(x.args(), into);
            case Ir.CallJava x -> paramsFields(x.args(), into);
            case Ir.Prelude x -> paramsFields(x.args(), into);
            case Ir.LedgerOp x -> paramsFields(x.args(), into);
            case Ir.TimePred x -> paramsFields(x.threshold(), into);
            case Ir.ListLit x -> {
                paramsFields(x.items(), into);
                paramsFields(x.rest(), into);
            }
            case Ir.Neg x -> paramsFields(x.operand(), into);
            case Ir.Not x -> paramsFields(x.operand(), into);
            case Ir.Arith x -> {
                paramsFields(x.left(), into);
                paramsFields(x.right(), into);
            }
            case Ir.Compare x -> {
                paramsFields(x.left(), into);
                paramsFields(x.right(), into);
            }
            case Ir.Equals x -> {
                paramsFields(x.left(), into);
                paramsFields(x.right(), into);
            }
            case Ir.Logic x -> {
                paramsFields(x.left(), into);
                paramsFields(x.right(), into);
            }
            case Ir.Concat x -> {
                paramsFields(x.left(), into);
                paramsFields(x.right(), into);
            }
            case Ir.Cond x -> {
                paramsFields(x.cond(), into);
                paramsFields(x.then(), into);
                paramsFields(x.otherwise(), into);
            }
            case Ir.Coalesce x -> {
                paramsFields(x.option(), into);
                paramsFields(x.dflt(), into);
            }
            case Ir.BlockValue x -> paramsFields(x.block(), into);
            case Ir.IfValue x -> {
                paramsBranches(x.branches(), into);
                paramsFields(x.otherwise(), into);
            }
            case Ir.ListProp x -> paramsFields(x.list(), into);
            case Ir.Contains x -> {
                paramsFields(x.list(), into);
                paramsFields(x.value(), into);
            }
            case Ir.Hof x -> {
                paramsFields(x.list(), into);
                paramsFields(x.body(), into);
            }
            case Ir.Fold x -> {
                paramsFields(x.list(), into);
                paramsFields(x.init(), into);
                paramsFields(x.body(), into);
            }
            case Ir.Match x -> {
                paramsFields(x.scrutinee(), into);
                for (Ir.Arm a : x.arms()) paramsFields(a.body(), into);
            }
            case Ir.MapOp x -> {
                paramsFields(x.map(), into);
                paramsFields(x.args(), into);
            }
            case Ir.BigOp x -> {
                paramsFields(x.map(), into);
                paramsFields(x.args(), into);
            }
            case Ir.MapHof x -> {
                paramsFields(x.map(), into);
                paramsFields(x.body(), into);
            }
            case Ir.MapFold x -> {
                paramsFields(x.map(), into);
                paramsFields(x.init(), into);
                paramsFields(x.body(), into);
            }
            case Ir.Range x -> {
                paramsFields(x.from(), into);
                paramsFields(x.to(), into);
            }
            case Ir.ListArg x -> {
                paramsFields(x.list(), into);
                paramsFields(x.arg(), into);
            }
            case Ir.DepositField x -> paramsFields(x.target(), into);
        }
    }

    /**
     * {@code data} (a typed value, which Aiken passes as its data: a leaf's {@code un_i_data} round trip cancels to the
     * field's own data) decoded in full as {@code t}, failing with {@code k} on another shape; a Value is kept in its
     * wire form, as a record field holds it (the read makes it canonical).
     */
    private String decodeAt(Ty t, String data, String k) {
        if (t instanceof Ty.Prim pr && (pr.equals(Ty.INT) || pr.equals(Ty.BYTES))) return decode(t, data);
        if (t.equals(Ty.VALUE)) return q("jvalue.to_wire") + "(" + decode(t, data) + ")";
        String call = decode(t, data);
        return call.substring(0, call.length() - ", k)".length()) + ", @" + str(k) + ")";
    }

    /*
     * No entry decode of the contract's own states (review R2 on #243, measured): the composed validator reads each one
     * with a typed expect before the transition runs (expect current: State, held: Holding, shared, destination__,
     * arriving__, the batch's current), and Aiken's typed expect walks the whole datum (kinds, tags, field counts). Over
     * the ill-typed vectors of JscV2AikenM3RawDataTest and the plain state's, against both composed validators, Aiken's
     * never accepted what JuLC's refused (0 of 618: m3b's processor for owned, admitting and batched arms, m2b's for the
     * plain state), so a second walk here was redundant; it cost 1.5 KB of script (Keys 14.9 KB) and doubled a
     * transition's CPU. The validator's expect is the first line, and a precondition (AikenBinding.SCHEMA3): passing an own
     * state the caller did not decode with a typed expect breaks I2 (review R6 on #243). JscV2AikenM3RawDataTest runs each
     * transition behind such an expect, written in its probes; the processor pins that its arms read every state so.
     */

    private Function method(Ir.Method m, StringBuilder out) {
        branchesSoFar = 0;
        fundsRead = false;
        paramsRead = false;
        kind = m.kind();
        var counts = new HashMap<String, Integer>();
        countEffects(m.body().stmts(), counts, false);
        var single = new HashSet<String>();
        counts.forEach((k, c) -> {
            if (c == 1) single.add(k);
        });
        once = single;
        redeemer = MessageKeys.redeemer(p, redeemers, m);
        ordinals = MessageKeys.ordinals(m.body());
        var free = Effects.usage(m);
        var s = new Seq("  ");
        for (Ir.Local l : m.checked()) {
            String k = MessageKeys.key("input", redeemer, MessageKeys.inputField(m, l));
            messages.add(k);
            require(s, check(l.type, local(l)), k);
        }
        // M2c (review r3, C7): an init checks the params it is made under, as the Java lowering does (#params:).
        if (m.kind().createsInstance() && p.params() != null && Ty.needsCheck(new Ty.Rec(Ir.PARAMS), this::components)) {
            String k = MessageKeys.key("params", redeemer, 0);
            messages.add(k);
            require(s, check(new Ty.Rec(Ir.PARAMS), params()), k);
        }
        // M3 (ADR-0011 D4, review A44): the adopted (prior) state is a checked input too (#old:), after the params and
        // before the read states, in the interpreter's order (I8: a malformed prior state and a malformed read state
        // refuse with the prior's key on both sides). It is another contract's datum (the previous version's, whichever
        // backend built it), handed over as the processor's typed decode leaves it, so it is also decoded in full here, as
        // a read state is, and forced (the body then reads the original data).
        Ir.Local old = m.migration() == null ? null : m.migration().old();
        String oldKey = old == null ? null : MessageKeys.key("old", redeemer, 1);
        if (old != null && Ty.needsCheck(old.type, this::components)) {
            messages.add(oldKey);
            require(s, check(old.type, local(old)), oldKey);
        }
        if (old != null && !local(old).startsWith("_")) {
            messages.add(oldKey);
            force(s, decoder(old.type) + "(" + local(old) + ", @" + str(oldKey) + ")", local(old) + "__checked");
        }
        // M2c: each read state is a checked input too, after the arguments; its key counts the reads from 1.
        int readNo = 0;
        for (Ir.Read r : m.reads()) {
            readNo++;
            if (!Ty.needsCheck(r.local().type, this::components)) continue;
            String k = MessageKeys.key("read", redeemer, readNo);
            messages.add(k);
            require(s, check(r.local().type, local(r.local())), k);
        }
        // Review r3 on #236 (C8-C10, Fable's seven shapes; after M5): the params and the read states are data nothing
        // decoded (Aiken validates no validator parameter; the transition gets a read state as its datum holds it). Each
        // params field the method reads (an invariant's too, r4 C11), and each read state, is decoded in full here with
        // the checked decoders memos use and forced, as a check: the body then reads the original data (r4 C12: copied as
        // JuLC copies it), which every access path (a field, a match pattern, a ?? or if, a helper or lambda argument, a
        // fold, a const read in one branch) now meets well formed, so no Int or Bytes leaf of another kind reaches the
        // state through Aiken's cancellation of un_i_data/un_b_data against the data the transition builds (I7).
        // The params are read only field by field (params.f, Ir.ParamsRef), so every route from a field starts at its
        // read, and a field never read is not decoded. Deliberately stricter than JuLC, whose accessors check only the
        // leaves read: a malformed part of a field read (or of a read state) that the method never reaches is refused
        // (safe by I2; the inputs are the deployer's params and foreign states their own validator writes), and fails
        // with this key, not the accessor's bare failure (an I8 exception for malformed deployment inputs only; an Int
        // or Bytes field still fails bare). Measured (review r4, against r2): Treasury.pay 7.34M -> 8.48M CPU; reading a
        // two-field record field 6.0M -> 12.7M; Council's withinCap invariant 2.49M -> 3.87M.
        // Review r4 on #236 (C12): the decode is a check only. Its result is discarded; the body reads (and copies) the
        // original data, which the check proved well formed, so a Value in a record keeps its order as JuLC copies it.
        if (p.params() != null && free.params && Effects.takesParams(p, m)) checkParams(m.body(), s, MessageKeys.key("params", redeemer, 0));
        readNo = 0;
        for (Ir.Read r : m.reads()) {
            readNo++;
            String k = MessageKeys.key("read", redeemer, readNo);
            String n = local(r.local());
            if (n.startsWith("_")) continue;   // never read: nothing reaches the state from it
            messages.add(k);
            force(s, decoder(r.local().type) + "(" + n + ", @" + str(k) + ")", n + "__checked");
        }
        // M2c (ADR-0011 D3): receives T: every deposit's memo decoded as T, before the body runs (#memo:).
        Ir.Mod rv = m.receives();
        if (rv != null && rv.type() != null) {
            String k = MessageKeys.key("memo", redeemer, 1);
            messages.add(k);
            force(s, depositsIn(rv.type()) + "(" + funds() + ".deposits, @" + str(k) + ")", DEPOSITS);
        }
        // The effects the method threads (D4): each kind it reaches, plus payouts for a destroy; a creation only what it
        // accepts; a view none (the Java lowering's).
        var kinds = new ArrayList<String>();
        var reached = Effects.kinds(m);
        for (String k : Effects.ORDER) if (reached.contains(k) || (k.equals("pay") && m.kind().ends())) kinds.add(k);
        if (m.kind() == Ir.Kind.VIEW) kinds.clear();
        if (m.kind().creates()) kinds.retainAll(List.of("accept"));
        Acc acc = new Acc(kinds);
        stmts(m.body().stmts(), s, acc);
        String ret, returns, record = null;
        Ty result = null;
        // M3a: an owned method's object (its subject and its result) is of its owned type.
        Ty made = m.on() != null ? new Ty.Rec(m.on()) : Ty.STATE;
        switch (m.kind()) {
            case INIT, OWNED_INIT -> {
                result = made;
                record = Effects.record(p, m);
                if (record == null) {
                    ret = ty(made);
                    returns = "state";
                    s.line(s.tail(ex(m.body().result(), s)));
                } else {
                    ret = own(record);
                    returns = "record";
                    String st = ex(m.body().result(), s);
                    fundsCheck(s, acc, m);
                    s.line(record + " { state: " + st + ", " + result(record, acc) + " }");
                }
            }
            case ACTION, OWNED_ACTION -> {
                result = made;
                record = m.kind() == Ir.Kind.ACTION ? Effects.actionRecord(p, m) : Effects.record(p, m);
                if (record == null) {
                    ret = ty(made);
                    returns = "state";
                    s.line(s.tail(ex(m.body().result(), s)));
                } else {
                    ret = own(record);
                    returns = "record";
                    String st = ex(m.body().result(), s);
                    if (acc.kinds.contains("accept")) fundsCheck(s, acc, m);
                    s.line(record + " { state: " + st + ", " + result(record, acc) + " }");
                }
            }
            case DESTROY, OWNED_DESTROY -> {
                if (Effects.exchanges(m)) {
                    // M3a: an owned destroy that takes native assets (examples/market's buy): its effects, then what it
                    // accepted, checked last against what the caller offers (the Java lowering's Exchanged).
                    record = "Exchanged";
                    ret = own(record);
                    returns = "record";
                    fundsCheck(s, acc, m);
                    s.line("Exchanged { " + result(record, acc) + " }");
                } else if (Effects.settled(p)) {
                    record = "Settled";
                    ret = own(record);
                    returns = "record";
                    s.line("Settled { " + result(record, acc) + " }");
                } else {
                    ret = "List<" + payoutType() + ">";
                    returns = "payouts";
                    s.line(finalList("pay", acc));
                }
            }
            case MIGRATE -> {
                // M3c (ADR-0011 D4): the first state of the adopting instance.
                result = Ty.STATE;
                ret = own("State");
                returns = "state";
                s.line(s.tail(ex(m.body().result(), s)));
            }
            case WITHDRAW -> {
                // M3c (ADR-0010 D1): the reward sends, in source order (the validator checks them against the amount).
                ret = "List<" + lib("joust/funds", "Send") + ">";
                returns = "sends";
                s.line(acc.kinds.contains("send") ? finalList("send", acc) : NONE);
            }
            case CERTIFY, VOTE, PROPOSE -> {
                // M3c: whether the handler allows the certificate, the vote, the proposal.
                ret = "Bool";
                returns = "bool";
                result = Ty.BOOL;
                s.line(s.tail(ex(m.body().result(), s)));
            }
            case VIEW -> {
                ret = ty(m.resultType());
                returns = "value";
                result = m.resultType();
                s.line(s.tail(ex(m.body().result(), s)));
            }
            default -> throw new IllegalStateException("not ported: " + m.kind());
        }
        // The parameters, in the Java method's order: the state (an owned method's object), the shared state and a move's
        // destination (M3a), the params, the read states, the prior state (M3c), the arguments (an admits action's arriving
        // object after its first; a handler's ledger arguments first), ctx, funds.
        var params = new ArrayList<Param>();
        var sig = new ArrayList<String>();
        if (m.kind() == Ir.Kind.OWNED_ACTION || m.kind() == Ir.Kind.OWNED_DESTROY || !m.kind().creates() && !m.kind().purpose()) {
            String n = free.state ? "state" : "_state";
            params.add(new Param("s__", made, n, "state", null));
            sig.add(n + ": " + ty(made));
        }
        if (m.owned() != null && m.owned().shared() != null) {
            Ir.Local l = m.owned().shared();
            params.add(new Param(l.name, l.type, local(l), "shared", null));
            sig.add(local(l) + ": " + ty(l.type));
        }
        if (m.owned() != null && m.owned().into() != null) {
            Ir.Local l = m.owned().into();
            params.add(new Param(l.name, l.type, local(l), "into", null));
            sig.add(local(l) + ": " + ty(l.type));
        }
        if (Effects.takesParams(p, m)) {
            String n = paramsRead ? "params" : "_params";
            params.add(new Param("params__", new Ty.Rec(Ir.PARAMS), n, "params", null));
            sig.add(n + ": " + own(Ir.PARAMS));
        }
        for (Ir.Read r : m.reads()) {
            String n = local(r.local());
            params.add(new Param(r.local().name, r.local().type, n, "reads", r.field()));
            sig.add(n + ": " + ty(r.local().type));
        }
        if (old != null) {
            params.add(new Param(old.name, old.type, local(old), "prior", m.migration().from()));
            sig.add(local(old) + ": " + ty(old.type));
        }
        for (int i = 0; i < m.params().size(); i++) {
            Ir.Local l = m.params().get(i);
            String n = local(l);
            params.add(new Param(l.name, l.type, n, ledgerRole(m.kind(), i), null));
            sig.add(n + ": " + ty(l.type));
            if (i == 0 && m.owned() != null && m.owned().arriving() != null) {
                Ir.Local a = m.owned().arriving();
                params.add(new Param(a.name, a.type, local(a), "arriving", null));
                sig.add(local(a) + ": " + ty(a.type));
            }
        }
        if (m.usesCtx()) {
            String c = free.ctx ? "ctx" : "_ctx";
            params.add(new Param("ctx", null, c, "ctx", null));
            sig.add(c + ": " + ctxType());
        }
        if (Effects.takesFunds(m)) {
            String f = fundsRead ? "funds" : "_funds";
            params.add(new Param("funds", null, f, "funds", null));
            sig.add(f + ": " + lib("joust/funds", "Funds"));
        }
        String fname = names.method(m.name());
        out.append("/// ").append(mark(m.pos())).append(" ").append(describe(m)).append("\n");
        out.append("pub fn ").append(fname).append("(").append(String.join(", ", sig)).append(") -> ").append(ret).append(" {\n")
                .append(s.out).append("}\n\n");
        kind = null;
        return new Function(m.name(), m.kind(), fname, List.copyOf(params), m.usesCtx(), returns, result, record);
    }

    /** The kind of the method being emitted (null in a fn or an invariant): a withdraw handler's sends take no Funds (M3c). */
    private Ir.Kind kind;

    /**
     * The role of a method's {@code i}-th parameter in the binding (/3): a purpose handler's ledger arguments
     * ({@code amount}, {@code cert}, {@code voter}, {@code action}, {@code vote}, {@code proposal}: the M3 interface note),
     * else {@code arg}.
     */
    static String ledgerRole(Ir.Kind kind, int i) {
        return switch (kind) {
            case WITHDRAW -> i == 0 ? "amount" : "arg";
            case CERTIFY -> i == 0 ? "cert" : "arg";
            case VOTE -> i < 3 ? List.of("voter", "action", "vote").get(i) : "arg";
            case PROPOSE -> i == 0 ? "proposal" : "arg";
            default -> "arg";
        };
    }

    /** The decoded deposits of a receiving action (the Java lowering's {@code deposits__}). */
    private static final String DEPOSITS = "j__deposits";

    /**
     * The end-of-call check that what a method accepted is exactly what the caller offers (ADR-0007 r2, semantics §5.4),
     * after the next state is computed, as the Java lowering writes it ({@code #funds:}).
     */
    private void fundsCheck(Seq s, Acc acc, Ir.Method m) {
        String k = MessageKeys.key("funds", redeemer, 1);
        messages.add(k);
        require(s, q("jvalue.same") + "(" + acc.cur.get("accept") + ", " + funds() + ".received)", k);
    }

    /** A result record's components after the state: each kind of the record, from this method or empty; lists in order. */
    private String result(String record, Acc acc) {
        var parts = new ArrayList<String>();
        for (String k : Effects.recordKinds(p, record)) parts.add(Effects.component(k) + ": " + finalList(k, acc));
        return String.join(", ", parts);
    }

    /** A kind's accumulation at the end: a list in source order (reversed, as Java reverses it) unless made at most once. */
    private String finalList(String kind, Acc acc) {
        String v = acc.cur.getOrDefault(kind, NONE);
        if (kind.equals("mint") || kind.equals("accept")) return v;
        if (v.equals(NONE) || once.contains(kind)) return v;
        return q("list.reverse") + "(" + v + ")";
    }

    private static String describe(Ir.Method m) {
        var ps = new ArrayList<String>();
        // M3a: an owned method's shared state and a move's destination, as the source declares them.
        if (m.owned() != null && m.owned().shared() != null) ps.add(m.owned().shared().name + ": shared");
        if (m.owned() != null && m.owned().into() != null) ps.add(m.owned().into().name + ": into");
        if (m.migration() != null) ps.add(m.migration().old().name + ": " + Ty.show(m.migration().old().type));
        for (Ir.Local l : m.params()) ps.add(l.name + ": " + Ty.show(l.type));
        String k = switch (m.kind()) {
            case INIT -> "init";
            case ACTION -> "action";
            case DESTROY -> "destroy";
            case VIEW -> "view";
            case OWNED_INIT -> "owned init";
            case OWNED_ACTION -> "owned action";
            case OWNED_DESTROY -> "owned destroy";
            case WITHDRAW -> "withdraw";
            case CERTIFY -> "certify";
            case VOTE -> "vote";
            case PROPOSE -> "propose";
            case MIGRATE -> "init migrate from params." + m.migration().from();
        };
        String head = "`" + (m.kind() == Ir.Kind.INIT ? "init" : m.kind() == Ir.Kind.MIGRATE ? k
                : k + " " + (m.on() != null ? m.on() + "." : "") + m.name()) + "(" + String.join(", ", ps) + ")";
        if (m.kind() == Ir.Kind.VIEW) head += ": " + Ty.show(m.resultType());
        var mods = new ArrayList<String>();
        for (Ir.Mod mod : m.mods()) mods.add(mod.field() == null ? mod.name() : mod.name() + " " + mod.field());
        return head + (mods.isEmpty() ? "" : " " + String.join(" ", mods)) + "`";
    }

    /**
     * An invariant (M2b, ADR-0009 D4): {@code invariant__<name>(state[, params]) -> Bool}, the Java lowering's
     * {@code @Invariant} method, which the validator checks on every state it accepts as an output.
     */
    private InvariantFn invariant(Ir.Invariant inv, StringBuilder out) {
        branchesSoFar = 0;
        redeemer = null;
        ordinals = Map.of();
        once = Set.of();
        var u = new JavaEmitter.Free().block(inv.body());
        var params = new ArrayList<Param>();
        var sig = new ArrayList<String>();
        String st = u.state ? "state" : "_state";
        // M3a: an owned type's invariant takes an object of that type (the validator checks every new or continuing one).
        Ty on = inv.on() != null ? new Ty.Rec(inv.on()) : Ty.STATE;
        params.add(new Param("s__", on, st, "state", null));
        sig.add(st + ": " + ty(on));
        if (u.params) {
            params.add(new Param("params__", new Ty.Rec(Ir.PARAMS), "params", "params", null));
            sig.add("params: " + own(Ir.PARAMS));
        }
        var s = new Seq("  ");
        String fname = "invariant__" + AikenNames.value(inv.name());
        // Review r4 on #236 (C11): an invariant reads the params as a method does: each field it reads is checked first.
        if (u.params && p.params() != null) checkParams(inv.body(), s, MessageKeys.key("params", fname, 0));
        stmts(inv.body().stmts(), s, null);
        s.line(s.tail(ex(inv.body().result(), s)));
        out.append("/// ").append(mark(inv.pos())).append(" `invariant ").append(inv.on() != null ? inv.on() + "." : "").append(inv.name()).append("`\n");
        out.append("pub fn ").append(fname).append("(").append(String.join(", ", sig)).append(") -> Bool {\n").append(s.out).append("}\n\n");
        return new InvariantFn(inv.name(), fname, List.copyOf(params), inv.on() == null ? null : AikenNames.typeName(inv.on()));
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

    /**
     * The effects threaded so far (D4): the kinds, in {@link Effects#ORDER}, each with the Aiken name (or {@code []})
     * holding its accumulation. An arm that makes effects returns the kinds it reaches: one as itself (M1's payouts), several
     * as a tuple.
     */
    private static final class Acc {
        final List<String> kinds;
        final LinkedHashMap<String, String> cur = new LinkedHashMap<>();
        /** An arm's (or a body's) accumulation: Java's helper takes it as a parameter, so its every accept adds (M2). */
        boolean nested;

        Acc(List<String> kinds) {
            this.kinds = List.copyOf(kinds);
            for (String k : kinds) cur.put(k, NONE);
        }

        /** The kinds of this accumulation that {@code blocks} reach, in order (null blocks reach none). */
        List<String> reached(List<Ir.Block> blocks) {
            var r = new TreeSet<String>();
            for (Ir.Block b : blocks) if (b != null) r.addAll(reaches(b.stmts()));
            var out = new ArrayList<String>();
            for (String k : kinds) if (r.contains(k)) out.add(k);
            return out;
        }

        /** An accumulation of {@code ks} starting from this one's current values. */
        Acc sub(List<String> ks) {
            Acc a = new Acc(ks);
            a.nested = true;
            for (String k : ks) a.cur.put(k, cur.get(k));
            return a;
        }

        /** The kinds {@code ks} now: one as itself, several as a tuple. */
        String pack(List<String> ks) {
            if (ks.size() == 1) return cur.get(ks.get(0));
            var vs = new ArrayList<String>();
            for (String k : ks) vs.add(cur.get(k));
            return "(" + String.join(", ", vs) + ")";
        }
    }

    private static String var(String kind) {
        return switch (kind) {
            case "pay" -> "payouts";
            case "send" -> "sends";
            case "mint" -> "mint";
            case "emit" -> "events";
            case "deposit" -> "deposits";
            default -> "accepted";
        };
    }

    /**
     * Binds what a statement that makes effects of kinds {@code ks} leaves ({@code code}: one kind's value, or a tuple),
     * forced here, and reads the kinds from it.
     */
    private void unpack(Seq s, String code, List<String> ks, Acc acc) {
        if (ks.size() == 1) {
            acc.cur.put(ks.get(0), force(s, code, fresh(var(ks.get(0)))));
            return;
        }
        String fx = force(s, code, fresh("fx"));
        var names = new ArrayList<String>();
        for (String k : ks) {
            String n = fresh(var(k));
            names.add(n);
            acc.cur.put(k, n);
        }
        s.line("let (" + String.join(", ", names) + ") = " + fx);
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
                case Ir.Send y -> send(y, s, acc);
                case Ir.Mint y -> mint(y, s, acc);
                case Ir.Accept y -> accept(y, s, acc);
                case Ir.Emit y -> {
                    // emit(e) (M2b): the event joins the call's events, in source order (prepended, reversed at the end).
                    String e = ex(y.event(), s);
                    String ne = fresh("events");
                    String prior = acc.cur.get("emit");
                    s.line("let " + ne + " = [" + e + (prior.equals(NONE) ? "" : ", .." + prior) + "]");
                    acc.cur.put("emit", ne);
                }
                case Ir.Deposit y -> deposit(y, s, acc);
            }
        }
    }

    private static boolean isName(String s) {
        return s.matches("[A-Za-z_][A-Za-z0-9_]*");
    }

    /** {@code v} as a name: itself, or bound to a fresh one (it cannot fail: its checks already ran). */
    private String named(Seq s, String v, String base) {
        if (isName(v)) return v;
        String t = fresh(base);
        s.line("let " + t + " = " + v);
        return t;
    }

    private String key(String kind, Syntax.Pos pos) {
        String k = MessageKeys.key(kind, redeemer, ordinals.get(kind).get(pos));
        messages.add(k);
        return k;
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
        String k = key("pay", y.pos());
        require(s, a + " >= 0", k);
        String cur = acc.cur.get("pay");
        String np = fresh("payouts");
        s.line("let " + np + " = if " + a + " == 0 {");
        s.line("    " + cur);
        s.line("  } else {");
        s.line("    " + q("payout.add") + "(" + cur + ", " + to + ", " + a + ")");
        s.line("  }");
        acc.cur.put("pay", np);
    }

    /**
     * {@code send(to, value[, datum])} (M2): both arguments left to right; the value sendable and the address not the
     * contract's own script ({@code #send:}; each part skipped where the Java lowering skips it: {@code funds.held} is
     * always sendable, a key's address never a script's); then the datum (encoded, D5) and the send, prepended.
     */
    private void send(Ir.Send y, Seq s, Acc acc) {
        String to = named(s, ex(y.to(), s), "to");
        String v = named(s, ex(y.value(), s), "value");
        var conds = new ArrayList<String>();
        // M3c (ADR-0010 D1): a withdraw handler has no Funds (its purpose spends nothing of the contract): its sends are
        // checked by its validator (lovelace only, totalling the amount, each claimed by RewardRef), as the Java lowering's.
        if (kind != Ir.Kind.WITHDRAW && !(y.value() instanceof Ir.FundsRef held && held.field().equals("held"))) {
            conds.add(q("jvalue.sendable") + "(" + v + ", " + funds() + ".policy)");
        }
        if (kind != Ir.Kind.WITHDRAW && !(y.to() instanceof Ir.LedgerOp w && (w.op().equals("wallet") || w.op().equals("walletStaked")))) {
            conds.add(q("jaddr.not_own_script") + "(" + to + ", " + funds() + ".policy)");
        }
        if (!conds.isEmpty()) require(s, String.join(" && ", conds), key("send", y.pos()));
        String datum;
        if (y.datum() != null) {
            String d = ex(y.datum(), s);
            datum = q("jfunds.inline") + "(" + encode(y.datum().type(), d) + ")";
        } else {
            datum = q("jfunds.no_datum") + "()";
        }
        String ns = fresh("sends");
        s.line("let " + ns + " = " + q("jfunds.add_send") + "(" + acc.cur.get("send") + ", " + to + ", " + v + ", " + datum + ")");
        acc.cur.put("send", ns);
    }

    /**
     * {@code deposit(target, value, memo)} (M2c): the three left to right; the value depositable ({@code #deposit:}); the
     * memo encoded (D5); the deposit prepended.
     */
    private void deposit(Ir.Deposit y, Seq s, Acc acc) {
        String t = named(s, ex(y.target(), s), "target");
        String v = named(s, ex(y.value(), s), "value");
        String mo = ex(y.memo(), s);
        String enc = named(s, encode(y.memo().type(), mo), "memo");
        require(s, q("jvalue.depositable") + "(" + v + ")", key("deposit", y.pos()));
        String nd = fresh("deposits");
        s.line("let " + nd + " = " + q("jfunds.add_deposit") + "(" + acc.cur.get("deposit") + ", " + t + ", " + v + ", " + enc + ")");
        acc.cur.put("deposit", nd);
    }

    /**
     * {@code mint(name, qty)} / {@code burn(name, qty)} (M2): a positive quantity of a user token name ({@code #mint:}),
     * into the net mint ({@code jvalue.mint_add}, which fails as the ledger's builtins do on a quantity out of range).
     */
    private void mint(Ir.Mint y, Seq s, Acc acc) {
        String n = named(s, ex(y.name(), s), "name");
        String qty = named(s, ex(y.qty(), s), "qty");
        require(s, qty + " > 0 && " + q("jvalue.mintable") + "(" + n + ")", key("mint", y.pos()));
        String call = q("jvalue.mint_add") + "(" + acc.cur.get("mint") + ", " + funds() + ".policy, " + n + ", " + (y.burn() ? "-" : "") + qty + ")";
        acc.cur.put("mint", force(s, call, fresh("mint")));
    }

    /**
     * {@code accept(value)} (M2): native assets only, every quantity positive ({@code #accept:}; one token's value checked
     * by its parts, {@code Value.none()} not at all, as the Java lowering does), summed.
     */
    private void accept(Ir.Accept y, Seq s, Acc acc) {
        String v, check;
        if (y.value() instanceof Ir.LedgerOp lo && lo.op().equals("asset")) {
            var parts = new ArrayList<String>();
            for (int i = 0; i < 3; i++) parts.add(named(s, ex(lo.args().get(i), s), "part"));
            v = force(s, q("jvalue.asset") + "(" + String.join(", ", parts) + ")", fresh("value"));
            check = q("jvalue.acceptable_asset") + "(" + String.join(", ", parts) + ", " + funds() + ".policy)";
        } else {
            v = named(s, ex(y.value(), s), "value");
            check = y.value() instanceof Ir.LedgerOp lo && lo.op().equals("none") ? null : q("jvalue.acceptable") + "(" + v + ", " + funds() + ".policy)";
        }
        if (check != null) require(s, check, key("accept", y.pos()));
        String prior = acc.cur.get("accept");
        // The first accept at the top is the value itself, as Java's; inside an arm it is added to the arm's accumulator
        // even when that is still none, as Java's helper adds to its parameter, so the value is decoded (review r1 on
        // #236, M2).
        acc.cur.put("accept", prior.equals(NONE) && !acc.nested ? v : force(s, q("jvalue.add") + "(" + prior + ", " + v + ")", fresh("accepted")));
    }

    /** What an arm of a statement leaves: its effects ({@link Acc#pack}) or {@code True}. */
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
        peaks[3] = Math.max(peaks[3], branchesSoFar);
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

    /** A statement arm: its statements with the kinds {@code ks} threaded, then those kinds or {@code True}. */
    private Arm statementArm(List<String> ks, Acc acc) {
        return (b, t) -> {
            Acc in = ks.isEmpty() ? null : acc.sub(ks);
            if (b != null) stmts(b.stmts(), t, in);
            return ks.isEmpty() ? "True" : in.pack(ks);
        };
    }

    /**
     * An if statement: with effects in an arm, a value (each arm's effects) bound to the next effects and forced there;
     * without, its arms run for their checks and end in {@code True} (an {@code expect} of the chain), so only the taken
     * arm runs (D6).
     */
    private void ifStmt(Ir.If i, Seq s, Acc acc) {
        var blocks = new ArrayList<Ir.Block>();
        for (Ir.Branch b : i.branches()) blocks.add(b.then());
        blocks.add(i.otherwise());
        List<String> ks = acc == null ? List.of() : acc.reached(blocks);
        String code = chain(i.branches(), 0, i.otherwise(), s, statementArm(ks, acc));
        if (!ks.isEmpty()) unpack(s, code, ks, acc);
        else s.line("expect " + code);
    }

    private void forStmt(Ir.For f, Seq s, Acc acc) {
        List<String> ks = acc == null ? List.of() : acc.reached(List.of(f.body()));
        boolean fx = !ks.isEmpty();
        boolean multi = ks.size() > 1;
        String var = local(f.var());
        String walk;
        if (f.list() instanceof Ir.Range r) {
            // A range is walked, never built (§3.6): the fold walker takes the accumulator first.
            String from = ex(r.from(), s), to = ex(r.to(), s);
            String ok = fresh(!fx ? "ok" : multi ? "fx" : var(ks.get(0)));
            Seq b = s.child();
            Acc a = fx ? threaded(b, ok, ks) : null;
            stmts(f.body().stmts(), b, a);
            String lam = "fn(" + ok + ", " + var + ") {\n" + b.out + b.ind + (fx ? a.pack(ks) : ok) + "\n" + s.ind + "}";
            walk = q("jlist.range_fold") + "(" + from + ", " + to + ", " + (fx ? acc.pack(ks) : "True") + ", " + lam + ")";
        } else {
            String recv = ex(f.list(), s);
            String in = fresh(!fx ? "ok" : multi ? "fx" : var(ks.get(0)));
            Seq b = s.child();
            Acc a = fx ? threaded(b, in, ks) : null;
            stmts(f.body().stmts(), b, a);
            walk = q("list.foldl") + "(" + recv + ", " + (fx ? acc.pack(ks) : "True") + ", fn(" + var + ", " + in + ") {\n" + b.out + b.ind
                    + (fx ? a.pack(ks) : in) + "\n" + s.ind + "})";
        }
        if (fx) unpack(s, walk, ks, acc);
        else s.line("expect " + walk);
    }

    /** A loop body's accumulation of {@code ks}, read from its parameter {@code in} (a tuple, destructured, for several). */
    private Acc threaded(Seq b, String in, List<String> ks) {
        Acc a = new Acc(ks);
        if (ks.size() == 1) {
            a.cur.put(ks.get(0), in);
            return a;
        }
        var names = new ArrayList<String>();
        for (String k : ks) {
            String n = fresh(var(k));
            names.add(n);
            a.cur.put(k, n);
        }
        b.line("let (" + String.join(", ", names) + ") = " + in);
        return a;
    }

    /**
     * A match's scrutinee: a credential goes through {@code jaddr.credential_cases} (tag 0 or 1 with its hash decoded, any
     * other constructor failing, as the Java lowering's switch over it), so a two-way {@code when} reads as JuLC reads (#236).
     */
    private String scrutinee(Ir.Expr e, Seq s) {
        String v = ex(e, s);
        return e.type().equals(Ty.CREDENTIAL) ? q("jaddr.credential_cases") + "(" + v + ")" : v;
    }

    private void matchStmt(Ir.MatchStmt m, Seq s, Acc acc) {
        String scrutinee = scrutinee(m.scrutinee(), s);
        if (m.arms().size() == 1) {
            // One arm always runs: its bindings destructure the scrutinee (Aiken warns on a one-clause when, C7), and its
            // statements run here.
            Ir.Arm a = m.arms().get(0);
            destructure(s, a, m.scrutinee().type(), scrutinee);
            // Java runs the arm in its match helper, which takes the accumulation as a parameter: its first accept adds
            // (range-checked), as any arm's (review r2 on #236, C7).
            boolean was = acc != null && acc.nested;
            if (acc != null) acc.nested = true;
            stmts(a.body().stmts(), s, acc);
            if (acc != null) acc.nested = was;
            return;
        }
        var blocks = new ArrayList<Ir.Block>();
        for (Ir.Arm a : m.arms()) blocks.add(a.body());
        List<String> ks = acc == null ? List.of() : acc.reached(blocks);
        Arm arm = statementArm(ks, acc);
        var code = new StringBuilder("when ").append(scrutinee).append(" is {\n");
        for (Ir.Arm a : m.arms()) {
            Seq b = new Seq(s.ind + "    ");
            String pat = pattern(a, m.scrutinee().type(), b);
            String v = arm.emit(a.body(), b);
            code.append(s.ind).append("  ").append(pat).append(" -> {\n").append(b.out).append(b.ind).append(v)
                    .append("\n").append(s.ind).append("  }\n");
        }
        code.append(s.ind).append("}");
        if (!ks.isEmpty()) unpack(s, code.toString(), ks, acc);
        else s.line("expect " + code);
    }

    /** A one-arm match's bindings: {@code let <pattern> = scrutinee}, or {@code expect _ = scrutinee} when it binds nothing. */
    private void destructure(Seq s, Ir.Arm a, Ty scrutinee, String value) {
        // An arm that binds nothing still consumes the scrutinee (C12): its locals and constructors stay used, as the
        // use counts and imports have them.
        if (a.binds().isEmpty()) {
            s.line("expect _ = " + value);
            return;
        }
        var wire = new Seq(s.ind);
        s.line("let " + pattern(a, scrutinee, wire) + " = " + value);
        s.out.append(wire.out);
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
            case Ir.MapEmpty x -> false;
            case Ir.MapOp x -> false;
            case Ir.MapHof x -> false;
            case Ir.MapFold x -> false;
            case Ir.FundsRef x -> false;
            case Ir.LedgerOp x -> false;
            case Ir.ParamsRef x -> false;
            case Ir.DepositField x -> false;
            case Ir.CallJava c -> throw new IllegalStateException("not ported");
            case Ir.BigEmpty m -> false;
            case Ir.BigOp m -> false;
        };
    }

    private String operand(Ir.Expr e, Seq s) {
        String r = ex(e, s);
        return compound(e) && !isName(r) ? "(" + r + ")" : r;
    }

    /** The support functions over {@code sliceByteString}, by their integer arguments' positions. */
    /**
     * The integer arguments Aiken v1.1.23 must never see as constants beyond 64 bits: a slice's, take's and drop's, and
     * (review r1 on #236, C3) a shift's, rotation's and bit read's amount or index, whose builtins' cost models convert
     * the integer during folding and panic the same way (TryFromBigIntError).
     */
    private static final Map<String, Set<Integer>> SLICES = Map.of("bytes.slice", Set.of(1, 2), "bytes.take", Set.of(1), "bytes.drop", Set.of(1),
            "jbits.shift", Set.of(1), "jbits.rotate", Set.of(1), "jbits.read_bit", Set.of(1));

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
            case Ir.StateField x -> wire(x.type(), "state." + AikenNames.field(x.field()), s, want);
            case Ir.CtxRef c -> "ctx." + switch (c.name()) {
                case "validFrom" -> "valid_from";
                case "validTo" -> "valid_to";
                default -> c.name();
            };
            case Ir.NoneLit n -> "None";
            case Ir.SomeOf x -> "Some(" + ex(x.value(), s) + ")";
            // M3: a ledger record's field (AikenGov): the stdlib's field, or the opaque Rational's accessor.
            case Ir.GetField g when g.target().type() instanceof Ty.Gov gt -> gt.name().equals("Rational")
                    ? q("j__rat." + AikenGov.RECORD_FIELDS.get("Rational").get(g.field())) + "(" + ex(g.target(), s) + ")"
                    : operand(g.target(), s) + "." + AikenGov.RECORD_FIELDS.get(gt.name()).get(g.field());
            case Ir.GetField g -> wire(g.type(), operand(g.target(), s) + "." + AikenNames.field(g.field()), s, want);
            case Ir.New n -> construct(AikenNames.typeName(n.record()), p.record(n.record()), n.values(), s);
            case Ir.Variant v -> construct(AikenNames.typeName(v.variant()), p.record(v.variant()), v.values(), s);
            case Ir.CallFn c -> force(s, names.fn(c.fn()) + "(" + String.join(", ", args(c.args(), s)) + ")", want);
            // std/list's indexOf over a type compared by a helper: the Java lowering's indexOf__ helper (byEquality).
            case Ir.CallStd c when byEquality(c) -> {
                String l = ex(c.args().get(0), s), v = ex(c.args().get(1), s);
                yield strict(s, indexOf(listElem(c)) + "(" + l + ", " + v + ", 0)", eqFails(listElem(c)), want);
            }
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
                // M2c: a record holding a Value compares its values made canonical (D6; JavaEmitter's elemEq), which can fail.
                // #236: a credential or an address (or a type holding one) compares as AddressAdapter compares it; C9: in a
                // program with ledger reads, an option by its index (both can fail there).
                if (helperEq(x.operand())) {
                    String eq = elemEq(x.operand(), l, r);
                    yield strict(s, x.negate() ? "!" + eq : eq, eqFails(x.operand()), want);
                }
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
                if (structural(c.elem()) || mirrors(c.elem())) {
                    String x = fresh("x");
                    yield strict(s, q("list.any") + "(" + l + ", fn(" + x + ") { " + elemEq(c.elem(), x, v) + " })", eqFails(c.elem()), want);
                }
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
                String scrutinee = scrutinee(m.scrutinee(), s);
                // A pattern's from_wire counts (C30): the whole match is then computed here, as Java computes it.
                boolean fails = m.arms().stream().anyMatch(a -> armFails(a, m.scrutinee().type()));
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
                    String pat = pattern(a, m.scrutinee().type(), b);
                    stmts(a.body().stmts(), b, null);
                    String r = ex(a.body().result(), b);
                    code.append(s.ind).append("  ").append(pat).append(" -> ").append(block(b, r, s.ind + "  "))
                            .append("\n");
                }
                yield strict(s, code.append(s.ind).append("}").toString(), fails, want);
            }
            case Ir.Range r -> throw new IllegalStateException("range is only a receiver (the checker refuses it elsewhere)");
            case Ir.ListArg l -> twin(AikenStd.LISTS.get(l.op()), List.of(l.list(), l.arg()), s, want);
            // ---- M2
            case Ir.FundsRef f -> f.field().equals("deposits") && ((Ty.DepositT) ((Ty.ListT) f.type()).elem()).memo() != null ? DEPOSITS
                    : funds() + "." + f.field();   // the support library's Funds fields (policy, self, received, held, deposits)
            case Ir.ParamsRef r -> wire(r.type(), params() + "." + AikenNames.field(r.field()), s, want);
            case Ir.DepositField d -> operand(d.target(), s) + "." + d.field();
            case Ir.LedgerOp o -> twin(AikenStd.LEDGER.get(o.op()), o.args(), s, want);
            case Ir.MapEmpty m -> emptyMap(m.type());
            // M3: a LedgerMap's reads (its entries in the ledger's order, duplicates kept, keys compared as data: JuLC's
            // JulcMap on-chain, the first match).
            case Ir.MapOp o when o.map().type() instanceof Ty.LedgerMapT -> {
                String m = ex(o.map(), s);
                var a = args(o.args(), s);
                yield switch (o.op()) {
                    case "get" -> q("pairs.get_first") + "(" + m + ", " + a.get(0) + ")";
                    case "has" -> q("pairs.has_key") + "(" + m + ", " + a.get(0) + ")";
                    case "size" -> q("list.length") + "(" + m + ")";
                    case "isEmpty" -> q("list.is_empty") + "(" + m + ")";
                    case "keys" -> q("pairs.keys") + "(" + m + ")";
                    case "values" -> q("pairs.values") + "(" + m + ")";
                    default -> throw new IllegalStateException("LedgerMap ." + o.op());
                };
            }
            case Ir.MapOp o -> {
                String m = ex(o.map(), s);
                var a = args(o.args(), s);
                yield switch (o.op()) {
                    case "get" -> q("jmap.get") + "(" + m + ", " + a.get(0) + ")";
                    case "has" -> q("jmap.has") + "(" + m + ", " + a.get(0) + ")";
                    case "delete" -> q("jmap.delete") + "(" + m + ", " + a.get(0) + ")";
                    case "set" -> {
                        messages.add(AikenStd.MAP_SET);
                        yield force(s, q("jmap.set") + "(" + m + ", " + a.get(0) + ", " + a.get(1) + ")", want);
                    }
                    case "size" -> q("jmap.size") + "(" + m + ")";
                    case "isEmpty" -> q("jmap.is_empty") + "(" + m + ")";
                    case "keys" -> q("jmap.keys") + "(" + m + ")";
                    case "values" -> q("jmap.values") + "(" + m + ")";
                    default -> throw new IllegalStateException("map ." + o.op());
                };
            }
            case Ir.MapHof h -> {
                // m.any/all((k, v) => …): in key order, stopping where Java's || / && does (list.any, list.all).
                String m = ex(h.map(), s);
                String value = q("list." + h.kind()) + "(" + m + ", " + mapLambda(List.of(), h.k(), h.v(), h.body(), s) + ")";
                yield strict(s, value, mayFail(h.body()), want);
            }
            case Ir.MapFold f -> {
                String m = ex(f.map(), s), init = ex(f.init(), s);
                String value = q("list.foldl") + "(" + m + ", " + init + ", " + mapLambda(List.of(f.acc()), f.k(), f.v(), f.body(), s) + ")";
                yield strict(s, value, mayFail(f.body()), want);
            }
            case Ir.CallJava c -> throw new IllegalStateException("not ported");
            case Ir.BigEmpty m -> q("j__bigmap.empty") + "()";
            case Ir.BigOp o -> bigOp(o, s, want);
        };
    }

    /** A Key or Hash key: 28 bytes (ADR-0018 D5, checked where it enters), so its length is never checked (JavaEmitter.sized). */
    private static boolean sized(Ty key) {
        return key.equals(Ty.KEY) || key.equals(Ty.HASH);
    }

    /** Whether a BigMap operation itself can fail (its operands aside): JavaEmitter.bigOp's lowering, call for call. */
    private static boolean bigFails(Ir.BigOp o) {
        Ty.BigMapT bt = (Ty.BigMapT) o.map().type();
        return switch (o.op()) {
            case "at", "has", "get" -> true;
            case "isEmpty" -> false;
            case "set" -> bt.val().equals(Ty.INT) || !sized(bt.key());
            case "delete" -> !sized(bt.key());
            default -> throw new IllegalStateException("BigMap ." + o.op());
        };
    }

    /**
     * M4: a BigMap operation, as JavaEmitter.bigOp lowers it (ADR-0018 D7): {@code m[k]} is {@code getInt(m, k, 0)};
     * {@code get} an Option ({@code bigGet__Int}/{@code bigGet__Bytes}); {@code set} on Int values {@code setInt} (0
     * removes, a negative value refused), on Bytes {@code put}; {@code delete} {@code remove}; a key that is not a Key or
     * Hash checked first to be at most 64 bytes, with the Java helpers' messages ({@code bigSet__*}, {@code bigDelete__}).
     * Each the support library's {@code joust/bigmap} twin; a call that can fail is forced where it is written.
     */
    private String bigOp(Ir.BigOp o, Seq s, String want) {
        Ty.BigMapT bt = (Ty.BigMapT) o.map().type();
        boolean ints = bt.val().equals(Ty.INT), sized = sized(bt.key());
        String m = ex(o.map(), s);
        var a = args(o.args(), s);
        String call = switch (o.op()) {
            case "at" -> q("j__bigmap.get_int") + "(" + m + ", " + a.get(0) + ", 0)";
            case "has" -> q("j__bigmap.contains") + "(" + m + ", " + a.get(0) + ")";
            case "isEmpty" -> q("j__bigmap.is_empty") + "(" + m + ")";
            case "get" -> q(ints ? "j__bigmap.get_option_int" : "j__bigmap.get_option") + "(" + m + ", " + a.get(0) + ")";
            case "delete" -> {
                if (!sized) messages.add(AikenStd.BIG_DELETE_KEY);
                yield q(sized ? "j__bigmap.remove" : "j__bigmap.remove_key") + "(" + m + ", " + a.get(0) + ")";
            }
            case "set" -> {
                if (ints) messages.add(AikenStd.BIG_SET_NEGATIVE);
                if (!sized) messages.add(AikenStd.BIG_SET_KEY);
                String f = ints ? (sized ? "j__bigmap.set_int" : "j__bigmap.set_int_key") : (sized ? "j__bigmap.put" : "j__bigmap.put_key");
                yield q(f) + "(" + m + ", " + a.get(0) + ", " + a.get(1) + ")";
            }
            default -> throw new IllegalStateException("BigMap ." + o.op());
        };
        return strict(s, call, bigFails(o), want);
    }

    /**
     * {@code v}, a field read out of a record (the state, the params, a type): a Value is its wire form there (M2c, D5),
     * made canonical where it is read ({@code jvalue.from_wire}, forced: it fails on a malformed one), as the Java
     * lowering's {@code fromWire} does.
     */
    private String wire(Ty t, String v, Seq s, String want) {
        return t.equals(Ty.VALUE) ? force(s, q("jvalue.from_wire") + "(" + v + ")", want) : v;
    }

    /**
     * {@code fn(p[, acc]) { let Pair(k, v) = p … }}: a map walk's lambda (list.any/all take the entry, list.foldl the entry
     * then the accumulator).
     */
    private String mapLambda(List<Ir.Local> after, Ir.Local k, Ir.Local v, Ir.Block body, Seq s) {
        String pn = fresh("entry");
        var ps = new ArrayList<String>();
        ps.add(pn);
        for (Ir.Local l : after) ps.add(local(l));
        Seq b = s.child();
        b.line("let Pair(" + local(k) + ", " + local(v) + ") = " + pn);
        stmts(body.stmts(), b, null);
        String r = b.tail(ex(body.result(), b));
        return "fn(" + String.join(", ", ps) + ") {\n" + b.out + b.ind + r + "\n" + s.ind + "}";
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
        var types = List.copyOf(r.fields().values());
        for (int i = 0; i < values.size(); i++) {
            String v = ex(values.get(i), s);
            // M2c: a record holds a Value in its wire form (the datum's), as the Java lowering's stored() builds it.
            if (types.get(i).equals(Ty.VALUE)) v = q("jvalue.to_wire") + "(" + v + ")";
            parts.add(AikenNames.field(fields.get(i)) + ": " + v);
        }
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

    /**
     * A match arm's pattern: a variant with its bound fields, {@code Some(x)}/{@code None}, a credential's constructor
     * ({@code KeyCred { key }} is {@code VerificationKey(key)}, M2), or {@code _} for several. A bound Value field (its wire
     * form, M2c) is bound to a temporary and made canonical in {@code arm} ({@code jvalue.from_wire}, forced), in field
     * order, as the Java lowering binds it.
     */
    private String pattern(Ir.Arm a, Ty scrutinee, Seq arm) {
        if (a.ctors().size() > 1) return "_";
        String c = a.ctors().get(0);
        if (scrutinee instanceof Ty.OptT) {
            if (c.equals("None")) return "None";
            return "Some(" + (a.binds().isEmpty() ? "_" : local(a.binds().get(0))) + ")";
        }
        if (scrutinee.equals(Ty.CREDENTIAL)) {
            String ctor = lib("cardano/address", c.equals("KeyCred") ? "VerificationKey" : "Script");
            return ctor + "(" + (a.binds().isEmpty() ? "_" : local(a.binds().get(0))) + ")";
        }
        if (scrutinee instanceof Ty.Gov g) return govPattern(a, g.name(), c);
        String an = own(AikenNames.typeName(c));
        Ir.RecordType v = p.record(c);
        if (v.fields().isEmpty()) return an;
        var parts = new ArrayList<String>();
        var wires = new ArrayList<String[]>();
        for (int i = 0; i < a.fields().size(); i++) {
            String f = AikenNames.field(a.fields().get(i)), l = local(a.binds().get(i));
            // Read even when unused (Java reads every field the pattern names, through fromWire).
            if (a.binds().get(i).type.equals(Ty.VALUE)) {
                String t = fresh("wire");
                wires.add(new String[]{l.startsWith("_") ? null : l, t});
                l = t;
            }
            parts.add(f.equals(l) ? f : f + ": " + l);
        }
        if (a.fields().size() < v.fields().size()) parts.add("..");
        for (String[] w : wires) force(arm, q("jvalue.from_wire") + "(" + w[1] + ")", w[0]);
        return an + " { " + String.join(", ", parts) + " }";
    }

    /**
     * M3: a ledger constructor's pattern ({@link AikenGov}), qualified by its module: {@code governance.DelegateRepresentative(c)}
     * (a positional field), {@code j__ledger.DelegStaking { delegatee: d, .. }}. A certificate is {@code joust/ledger}'s
     * TxCert, whose deposit and refund are {@code Option<Int>}, as JuLC's (review F19 on #226).
     */
    private String govPattern(Ir.Arm a, String type, String c) {
        AikenGov.Ctor ctor = AikenGov.CTORS.get(type).get(c);
        String name = q(AikenGov.alias(type) + "." + ctor.aiken());
        if (ctor.positional()) return name + "(" + (a.binds().isEmpty() ? "_" : local(a.binds().get(0))) + ")";
        if (ctor.fields().isEmpty()) return name;
        var parts = new ArrayList<String>();
        for (int i = 0; i < a.fields().size(); i++) {
            String f = ctor.fields().get(a.fields().get(i)), l = local(a.binds().get(i));
            parts.add(f.equals(l) ? f : f + ": " + l);
        }
        if (a.fields().size() < ctor.fields().size()) parts.add("..");
        return name + " { " + String.join(", ", parts) + " }";
    }

    // ------------------------------------------------------------------ checked inputs (D5, J15)

    /**
     * A name fragment for check helpers: Key and Hash (28 bytes) are {@code key}; containers joined by {@code __}; an
     * imported contract's type {@code tips__state} (a declared name has no {@code __}).
     */
    private static String checkMangle(Ty t) {
        return switch (t) {
            case Ty.Prim pr -> pr.equals(Ty.KEY) || pr.equals(Ty.HASH) ? "key" : pr.name().toLowerCase(Locale.ROOT);
            case Ty.ListT l -> "list__" + checkMangle(l.elem());
            case Ty.OptT o -> "opt__" + checkMangle(o.elem());
            case Ty.Rec r -> typeMangle(r.name());
            case Ty.EnumT e -> typeMangle(e.name());
            case Ty.MapT m -> "map__" + checkMangle(m.key()) + "__" + checkMangle(m.val());
            case Ty.Ledger l -> l.name().toLowerCase(Locale.ROOT);
            case Ty.Instance i -> "instance";
            default -> throw new IllegalStateException("not ported: " + Ty.show(t));
        };
    }

    private static String typeMangle(String name) {
        int d = name.indexOf('.');
        // r27: a declared type with a reserved name (Address, Int) is not the ledger's or the prelude's type of that name.
        if (d < 0) return AikenNames.modulePath(null, name) + (AikenNames.own(name).equals(name) ? "" : "__");
        return AikenNames.modulePath(null, name.substring(0, d)) + "__" + AikenNames.modulePath(null, name.substring(d + 1));
    }

    private List<Ty> components(String name) {
        if (p.enumType(name) != null) {
            var out = new ArrayList<Ty>();
            p.enumType(name).variants().values().forEach(v -> out.addAll(v.fields().values()));
            return out;
        }
        return List.copyOf(p.record(name).fields().values());
    }

    /**
     * The well-formedness check of a value of type {@code t} (the Java lowering's check helpers'), read on the data as the
     * JuLC twin reads it (review r7 on #238, C19): every helper takes the value as {@code Data}, so a params value or a read
     * state (data nothing decoded: Aiken validates no validator parameter) is never matched as a typed value, whose
     * {@code when} takes a clause for a tag JuLC refuses and binds only the fields it names.
     * <ul>
     *   <li>An enum: the constructor tag dispatched (another tag fails); the taken variant's fields all present (a missing
     *   one fails, a trailing one is never read) and each decoded as JuLC's switch binds it whether the arm reads it or not
     *   (an Int, the bytes, a Bool's constructor, a list, a map; a record, an enum, an optional or a ledger type is
     *   kept as data); then the checked fields' own checks.</li>
     *   <li>A record: the checked fields only, each read by position (JuLC's accessors; the record's tag never read).</li>
     *   <li>An optional: tag 0 is present (its first field checked), any other tag absent (JuLC's {@code isPresent}).</li>
     *   <li>A list: every element, in order, up to the first that fails its check.</li>
     *   <li>A map: its keys, decoded one by one, then its values (JuLC's {@code mapKeys__K} and {@code check__List_V}).</li>
     *   <li>A Key or Hash: decoded as bytes, 28 of them.</li>
     * </ul>
     * A decode is written as a condition ({@code choose_data} on the field, the kind the decode needs), so the optimiser
     * neither drops it nor moves it (review r1 on #236, I7). Callers hand typed values too (an argument the redeemer's
     * decode typed): Aiken upcasts them to data, and the check reads them alike.
     */
    private String check(Ty t, String v) {
        // M2 (D5): an address's or credential's hashes are 28 bytes (the support library's, AddressAdapter's rule).
        if (t.equals(Ty.ADDRESS)) return q("jaddr.address_ok") + "(" + v + ")";
        if (t.equals(Ty.CREDENTIAL)) return q("jaddr.credential_ok") + "(" + v + ")";
        String h = "check__" + checkMangle(t);
        if (!helpers.containsKey(h)) {
            helpers.put(h, "");
            String body = switch (t) {
                case Ty.Prim pr -> q("builtin.length_of_bytearray") + "(" + q("builtin.un_b_data") + "(v)) == 28";
                // M2c (review r1, C4; r2, C6): a stored Value is well formed in its wire form: fromData's rules; fromData
                // fails on any other, and the disjunction is then always true.
                case Ty.Ledger l -> "!" + q("jvalue.is_empty") + "(" + q("jvalue.from_data") + "(v)) || " + q("builtin.null_list") + "("
                        + q("builtin.un_map_data") + "(v))";
                // Canonical (D5, J14): every key at most 64 bytes (28 for a Key or Hash), strictly ascending in
                // SortedMaps.before order; then every value's own check.
                case Ty.MapT m -> {
                    String keyOk = Ty.isBytes(m.key()) && !m.key().equals(Ty.BYTES) ? "== 28" : "<= 64";
                    String keys = q("jmap.keys_ok_data") + "(v, fn(k) { " + q("builtin.length_of_bytearray") + "(k) " + keyOk + " })";
                    yield Ty.needsCheck(m.val(), this::components)
                            ? keys + " && " + q("list.all") + "(" + q("builtin.un_map_data") + "(v), fn(p) { " + check(m.val(), q("builtin.snd_pair") + "(p)")
                            + " })" : keys;
                }
                case Ty.ListT l -> q("list.all") + "(" + q("builtin.un_list_data") + "(v), fn(x) { " + check(l.elem(), "x") + " })";
                case Ty.OptT o -> "let Pair(tag, fs) = " + q("builtin.un_constr_data") + "(v)\n  if tag == 0 {\n    "
                        + check(o.elem(), q("builtin.head_list") + "(fs)") + "\n  } else {\n    True\n  }";
                case Ty.Rec r -> {
                    var parts = new ArrayList<String>();
                    int i = 0;
                    for (var f : p.record(r.name()).fields().entrySet()) {
                        if (Ty.needsCheck(f.getValue(), this::components)) parts.add(check(f.getValue(), field("v", i)));
                        i++;
                    }
                    yield parts.isEmpty() ? "True" : String.join(" && ", parts);
                }
                case Ty.EnumT e -> {
                    var variants = new ArrayList<>(p.enumType(e.name()).variants().values());
                    boolean anyFields = variants.stream().anyMatch(vr -> !vr.fields().isEmpty());
                    var sb = new StringBuilder("let Pair(tag, " + (anyFields ? "fs" : "_") + ") = " + q("builtin.un_constr_data") + "(v)\n  ");
                    for (int tag = 0; tag < variants.size(); tag++) {
                        Ir.RecordType vr = variants.get(tag);
                        sb.append(tag == 0 ? "if" : " else if").append(" tag == ").append(tag).append(" {\n");
                        var names = new ArrayList<String>();
                        var kinds = new ArrayList<String>();
                        var parts = new ArrayList<String>();
                        int i = 0;
                        for (var f : vr.fields().entrySet()) {
                            String x = "f" + (++i);
                            names.add(x);
                            kinds.add(q("builtin.choose_data") + "(" + x + ", " + bound(f.getValue()) + ")");
                            if (Ty.needsCheck(f.getValue(), this::components)) parts.add(check(f.getValue(), x));
                        }
                        if (!names.isEmpty()) {
                            sb.append("    expect [").append(String.join(", ", names)).append(", ..] = fs\n");
                            sb.append("    expect ").append(kinds.size() == 1 ? kinds.get(0) : "and {\n        " + String.join(",\n        ", kinds)
                                    + ",\n      }").append("\n");
                        }
                        sb.append("    ").append(parts.isEmpty() ? "True" : String.join(" && ", parts)).append("\n  }");
                    }
                    yield sb.append(" else {\n    fail\n  }").toString();
                }
                default -> throw new IllegalStateException("not ported: " + Ty.show(t));
            };
            helpers.put(h, "/// (generated) A " + Ty.show(t) + " input is well formed, read on the data as the JuLC twin reads it: every Key\n"
                    + "/// and Hash in it has 28 bytes (ADR-0018 D5).\nfn " + h + "(v: Data) -> Bool {\n  " + body + "\n}\n\n");
        }
        return h + "(" + v + ")";
    }

    /** Field {@code i} of the constructor data {@code v}, by position: its tag and the fields after it unread. */
    private String field(String v, int i) {
        String fs = q("builtin.snd_pair") + "(" + q("builtin.un_constr_data") + "(" + v + "))";
        for (int k = 0; k < i; k++) fs = q("builtin.tail_list") + "(" + fs + ")";
        return q("builtin.head_list") + "(" + fs + ")";
    }

    /**
     * The kinds of data JuLC's switch accepts in a variant field of type {@code t} when it binds it ({@code choose_data}'s
     * constructor, map, list, integer and bytes cases): an Int is decoded as an integer, the bytes as bytes, a Bool as a
     * constructor (its tag unread), a list and a map as theirs; any other field is kept as data, so it need only exist.
     */
    private static String bound(Ty t) {
        if (t.equals(Ty.INT)) return "False, False, False, True, False";
        if (Ty.isBytes(t)) return "False, False, False, False, True";
        if (t.equals(Ty.BOOL)) return "True, False, False, False, False";
        if (t instanceof Ty.ListT) return "False, False, True, False, False";
        if (t instanceof Ty.MapT || t instanceof Ty.LedgerMapT) return "False, True, False, False, False";
        return "True, True, True, True, True";
    }

    /**
     * An empty map of type {@code t}: {@code j__empty__<t>()}, whose declared result type ({@code Pairs<ByteArray, V>})
     * fixes the encoding, so that as data, wherever it ends (a send's datum, a deposit's memo, a list's element), it is map
     * data as the Java lowering's {@code MapData}; a bare {@code []} has no type Aiken can tell from a list's and is
     * written as list data, and its values' fields cannot be read (review r1 on #236, C1).
     */
    private String emptyMap(Ty t) {
        String h = "j__empty__" + checkMangle(t);
        helpers.putIfAbsent(h, "/// (generated) An empty " + Ty.show(t) + ", typed as a map (as data: map data, ADR-0018 D5).\nfn " + h + "() -> "
                + ty(t) + " {\n  []\n}\n\n");
        return h + "()";
    }

    // ------------------------------------------------------------------ equality of values holding a Value (M2c, D6)

    /**
     * The equality helper of {@code t}, a type holding a Value (or a credential or an address, #236) in a record or variant
     * field: {@code eq__<t>(a, b)}, the Java
     * lowering's {@code eq__} helpers' order and laziness, a Value field compared as values made canonical
     * ({@code jvalue.same(jvalue.from_wire(a), jvalue.from_wire(b))}, JavaEmitter's elemEq), every other field by
     * structural equality (D6).
     */
    private String equality(Ty t) {
        if (t.equals(Ty.CREDENTIAL)) return q("jaddr.same_credential");
        String h = (inLibrary ? "eqm__" : "eq__") + checkMangle(t);
        if (helpers.containsKey(h)) return h;
        helpers.put(h, "");
        String body = switch (t) {
            case Ty.Rec r -> {
                var parts = new ArrayList<String>();
                p.record(r.name()).fields().forEach((n, ft) -> parts.add(elemEq(ft, "a." + AikenNames.field(n), "b." + AikenNames.field(n))));
                yield parts.isEmpty() ? "True" : String.join(" && ", parts);
            }
            case Ty.EnumT e -> {
                var vs = p.enumType(e.name()).variants().values();
                var cases = new StringBuilder("when a is {\n");
                for (Ir.RecordType v : vs) {
                    String c = own(AikenNames.typeName(v.name()));
                    var xa = new ArrayList<String>();
                    var xb = new ArrayList<String>();
                    var parts = new ArrayList<String>();
                    int i = 0;
                    for (var f : v.fields().entrySet()) {
                        i++;
                        xa.add(AikenNames.field(f.getKey()) + ": x" + i);
                        xb.add(AikenNames.field(f.getKey()) + ": y" + i);
                        parts.add(elemEq(f.getValue(), "x" + i, "y" + i));
                    }
                    String pa = v.fields().isEmpty() ? c : c + " { " + String.join(", ", xa) + " }";
                    String pb = v.fields().isEmpty() ? c : c + " { " + String.join(", ", xb) + " }";
                    String same = parts.isEmpty() ? "True" : String.join(" && ", parts);
                    // One variant: destructuring lets (Aiken warns on a one-clause when; review r1 on #236, C5). It holds a Value,
                    // so it has a field.
                    if (vs.size() == 1) {
                        cases = new StringBuilder("let " + pa + " = a\n  let " + pb + " = b\n  " + same);
                        break;
                    }
                    cases.append("    ").append(pa).append(" ->\n      when b is {\n        ").append(pb).append(" -> ").append(same).append("\n");
                    if (vs.size() > 1) cases.append("        _ -> False\n");
                    cases.append("      }\n");
                }
                yield vs.size() == 1 ? cases.toString() : cases.append("  }").toString();
            }
            case Ty.ListT l -> "when a is {\n    [] -> b == []\n    [x, ..xs] ->\n      when b is {\n        [] -> False\n        [y, ..ys] -> "
                    + elemEq(l.elem(), "x", "y") + " && " + h + "(xs, ys)\n      }\n  }";
            // C9: JuLC's eq__ for an option, by index only: a present (0) -> b present and the values equal; else b empty (1).
            case Ty.OptT o when mirrors(t) -> "if " + q("j__ledger.is_present") + "(a) {\n    if " + q("j__ledger.is_present")
                    + "(b) {\n      expect Some(x) = a\n      expect Some(y) = b\n      " + elemEq(o.elem(), "x", "y") + "\n    } else {\n      False\n    }\n  } else {\n    "
                    + q("j__ledger.is_empty") + "(b)\n  }";
            case Ty.OptT o -> "when a is {\n    Some(x) ->\n      when b is {\n        Some(y) -> " + elemEq(o.elem(), "x", "y")
                    + "\n        None -> False\n      }\n    None -> b == None\n  }";
            case Ty.MapT m -> q("jmap.keys") + "(a) == " + q("jmap.keys") + "(b) && " + equality(new Ty.ListT(m.val())) + "(" + q("jmap.values")
                    + "(a), " + q("jmap.values") + "(b))";
            default -> throw new IllegalStateException("no equality helper for " + Ty.show(t));
        };
        String how = holdsValue(t) ? "a Value field compared as values made canonical"
                : structural(t) ? "a credential or an address compared as AddressAdapter compares it"
                : "an option read by its index, as JuLC reads it (review C9 on #243)";
        helpers.put(h, "/// (generated) Equality of " + Ty.show(t) + " values (ADR-0018 D6): " + how + ".\nfn "
                + h + "(a: " + ty(t) + ", b: " + ty(t) + ") -> Bool {\n  " + body + "\n}\n\n");
        return h;
    }

    /**
     * Whether {@code c} is std/list's indexOf over elements whose equality is not {@code ==} on the data: a Value, or a type
     * {@link #helperEq} compares (one holding a Value, a credential or an address; an option in a program with ledger
     * reads). The support library's {@code index_of} compares by {@code ==}; JuLC's indexOf__ compares by the Java
     * lowering's elemEq, so these get {@link #indexOf}, which compares as JuLC does.
     */
    private boolean byEquality(Ir.CallStd c) {
        if (!c.binding().module().equals("std/list") || !c.binding().name().equals("indexOf")) return false;
        Ty e = listElem(c);
        return e.equals(Ty.VALUE) || helperEq(e);
    }

    private static Ty listElem(Ir.CallStd c) {
        return ((Ty.ListT) c.args().get(0).type()).elem();
    }

    /**
     * The indexOf helper of {@code t} (M4): the Java lowering's {@code indexOf__<t>} (JavaEmitter), element by element from
     * index 0, each compared with the value by {@link #elemEq} ({@code eq__<t>(x, v)}: a Value field made canonical, as
     * JuLC's {@code ValueAdapter.same(fromWire(..), fromWire(..))}), the first equal one's index, else None. The same order
     * and laziness: no element after the first equal one is compared, so a malformed one there fails neither.
     */
    private String indexOf(Ty t) {
        String h = (inLibrary ? "j__index_of_m__" : "j__index_of__") + checkMangle(t);
        if (helpers.containsKey(h)) return h;
        helpers.put(h, "");
        String eq = elemEq(t, "x", "v");
        helpers.put(h, "/// (generated) std/list's indexOf over " + Ty.show(t) + " (ADR-0018 D6): the Java lowering's indexOf__ helper,\n/// each"
                + " element compared with the value as its == compares them (eq__); the first index, or None.\nfn " + h + "(xs: " + ty(new Ty.ListT(t))
                + ", v: " + ty(t) + ", i: Int) -> Option<Int> {\n  when xs is {\n    [] -> None\n    [x, ..rest] ->\n      if " + eq
                + " {\n        Some(i)\n      } else {\n        " + h + "(rest, v, i + 1)\n      }\n  }\n}\n\n");
        return h;
    }

    private String elemEq(Ty t, String a, String b) {
        if (t.equals(Ty.VALUE)) {
            return q("jvalue.same") + "(" + q("jvalue.from_wire") + "(" + a + "), " + q("jvalue.from_wire") + "(" + b + "))";
        }
        if (t.equals(Ty.ADDRESS)) return q("jaddr.same_address") + "(" + a + ", " + b + ")";
        if (t.equals(Ty.CREDENTIAL)) return q("jaddr.same_credential") + "(" + a + ", " + b + ")";
        if (helperEq(t)) return equality(t) + "(" + a + ", " + b + ")";
        return a + " == " + b;
    }

    // ------------------------------------------------------------------ encoders and decoders (M2c, D5)

    /**
     * {@code v} (of type {@code t}) as data, by D5's rules: an Aiken value's own encoding is the Java lowering's (records
     * Constr 0, variants by declaration index, Option, Bool, lists, canonical maps as pairs, the ledger's address), and a
     * record already holds its Values in their wire form; a Value on its own is written in its wire form.
     */
    private String encode(Ty t, String v) {
        if (t.equals(Ty.VALUE)) return q("jvalue.data") + "(" + q("jvalue.to_wire") + "(" + v + "))";
        return v;
    }

    /**
     * The decoder of a {@code receives T} action's deposits (M2c): each claim's memo decoded as T, a checked input (D5),
     * failing with the method's {@code #memo:} key ({@code k}); the claims after the first decoded first, as the Java
     * lowering's recursion does.
     */
    private String depositsIn(Ty memo) {
        String h = "deposits_in__" + checkMangle(memo);
        if (helpers.containsKey(h)) return h;
        helpers.put(h, "");
        String rec = own(type(new Ty.DepositT(memo)));
        String claim = lib("joust/funds", "DepositClaim");
        String body = "when ds is {\n    [] -> []\n    [d, ..rest] -> {\n      let tail = " + h + "(rest, k)\n      expect j__seq(tail)\n"
                // Forced (review r1 on #236, M4): a memo the action never reads is still decoded; else Aiken folds
                // b_data(un_b_data(m)) in the record it builds back to m, and a Bytes or Int memo of another kind passes.
                + "      let memo = " + decode(memo, "d.memo") + "\n      [" + rec + " { value: d.value, memo }, ..tail]\n    }\n  }";
        helpers.put(h, "/// (generated) A receiving action's deposits, each memo decoded as " + Ty.show(memo) + " (ADR-0011 D3).\nfn " + h
                + "(ds: List<" + claim + ">, k: String) -> List<" + rec + "> {\n  " + body + "\n}\n\n");
        return h;
    }

    /**
     * An Int or Bytes leaf of a decoder: {@code d}'s kind checked on the data itself ({@code choose_data}), then unpacked.
     * Review r1 on #236 (I7, P1): a bare {@code un_i_data(d)}/{@code un_b_data(d)} whose result flows back into data (a
     * record field, a Some, a list element, a map value, a deposit's memo) is cancelled by Aiken's optimiser
     * ({@code b_data(un_b_data(d))} becomes {@code d}), so a leaf of another kind, never read, would pass where the Java
     * lowering's {@code Builtins.unBData} fails. The kind check is not a round trip and stays. It fails as the Java
     * lowering does, without a key.
     */
    private String leaf(String h, String kinds, String unpack, String type) {
        helpers.putIfAbsent(h, "/// (generated) An " + type + " leaf decoded from data: its kind checked on the data, so that the check survives\n"
                + "/// the optimiser (ADR-0018 D5; review r1 on #236, I7).\nfn " + h + "(d: Data) -> " + type + " {\n  if " + q("builtin.choose_data")
                + "(d, " + kinds + ") {\n    " + q(unpack) + "(d)\n  } else {\n    fail\n  }\n}\n\n");
        return h;
    }

    /** {@code data} decoded as {@code t}, failing with {@code k} on a shape that is not t's (the Java lowering's decode). */
    private String decode(Ty t, String data) {
        return switch (t) {
            case Ty.Prim pr when pr.equals(Ty.INT) -> leaf("j__int", "False, False, False, True, False", "builtin.un_i_data", "Int") + "(" + data + ")";
            case Ty.Prim pr when pr.equals(Ty.BYTES) -> leaf("j__bytes", "False, False, False, False, True", "builtin.un_b_data", "ByteArray") + "(" + data + ")";
            case Ty.Ledger l when l.equals(Ty.VALUE) -> q("jvalue.from_data") + "(" + data + ")";
            case Ty.Ledger l -> q(l.equals(Ty.ADDRESS) ? "jaddr.address_from_data" : "jaddr.credential_from_data") + "(" + data + ", k)";
            default -> decoder(t) + "(" + data + ", k)";
        };
    }

    /** The generated decoder of a type other than Int, Bytes and the ledger's, {@code dec__<t>(d, k)}. */
    private String decoder(Ty t) {
        String h = "dec__" + checkMangle(t);
        if (helpers.containsKey(h)) return h;
        helpers.put(h, "");
        String body = switch (t) {
            case Ty.Prim pr when pr.equals(Ty.BOOL) -> "let Pair(t, fs) = " + q("builtin.un_constr_data") + "(d)\n  expect or {\n    t <= 1 && "
                    + q("builtin.null_list") + "(fs),\n    fail k,\n  }\n  t == 1";
            case Ty.Prim pr -> "let b = " + q("builtin.un_b_data") + "(d)\n  expect or {\n    " + q("builtin.length_of_bytearray")
                    + "(b) == 28,\n    fail k,\n  }\n  b";
            case Ty.ListT l -> {
                String items = "dec_items__" + checkMangle(l.elem());
                if (!helpers.containsKey(items)) {
                    helpers.put(items, "");
                    helpers.put(items, "/// (generated) Decodes list items as " + Ty.show(l.elem()) + ", in order.\nfn " + items + "(xs: List<Data>, k: String) -> List<"
                            + ty(l.elem()) + "> {\n  when xs is {\n    [] -> []\n    [x, ..rest] -> {\n      let v = " + decode(l.elem(), "x")
                            + "\n      expect j__seq(v)\n      [v, .." + items + "(rest, k)]\n    }\n  }\n}\n\n");
                }
                yield items + "(" + q("builtin.un_list_data") + "(d), k)";
            }
            case Ty.OptT o -> "let Pair(t, fs) = " + q("builtin.un_constr_data") + "(d)\n  if t == 0 {\n    expect or {\n      !" + q("builtin.null_list")
                    + "(fs) && " + q("builtin.null_list") + "(" + q("builtin.tail_list") + "(fs)),\n      fail k,\n    }\n    let x = "
                    + decode(o.elem(), q("builtin.head_list") + "(fs)") + "\n    Some(x)\n  } else {\n    expect or {\n      t == 1 && " + q("builtin.null_list")
                    + "(fs),\n      fail k,\n    }\n    None\n  }";
            case Ty.MapT m -> {
                String pairs = "dec_pairs__" + checkMangle(m.key()) + "__" + checkMangle(m.val());
                String keyOk = Ty.isBytes(m.key()) && !m.key().equals(Ty.BYTES) ? "== 28" : "<= 64";
                if (!helpers.containsKey(pairs)) {
                    helpers.put(pairs, "");
                    helpers.put(pairs, "/// (generated) Decodes a canonical map's pairs (keys strictly ascending, D5).\nfn " + pairs
                            + "(ps: Pairs<Data, Data>, first: Bool, prev: ByteArray, k: String) -> Pairs<ByteArray, " + ty(m.val()) + "> {\n"
                            + "  when ps is {\n    [] -> []\n    [Pair(kd, vd), ..rest] -> {\n      let key = " + q("builtin.un_b_data") + "(kd)\n"
                            + "      expect or {\n        " + q("builtin.length_of_bytearray") + "(key) " + keyOk + " && (first || " + q("jmap.before")
                            + "(prev, key)),\n        fail k,\n      }\n      let val = " + decode(m.val(), "vd") + "\n      expect j__seq(val)\n      let tail = "
                            + pairs + "(rest, False, key, k)\n      [Pair(key, val), ..tail]\n    }\n  }\n}\n\n");
                }
                yield pairs + "(" + q("builtin.un_map_data") + "(d), True, #\"\", k)";
            }
            case Ty.Rec r -> "let Pair(t, fs) = " + q("builtin.un_constr_data") + "(d)\n  expect or {\n    t == 0,\n    fail k,\n  }\n  "
                    + fieldsFrom(AikenNames.typeName(r.name()), p.record(r.name()), "fs", "  ");
            case Ty.EnumT e -> {
                // The last variant's branch checks its own tag: any other tag fails there (the Java lowering's).
                var vs = List.copyOf(p.enumType(e.name()).variants().values());
                var sb = new StringBuilder("let Pair(t, fs) = " + q("builtin.un_constr_data") + "(d)\n  ");
                int last = vs.size() - 1;
                for (int tag = 0; tag < last; tag++) {
                    sb.append(tag == 0 ? "if t == " : " else if t == ").append(tag).append(" {\n    ")
                            .append(fieldsFrom(own(AikenNames.typeName(vs.get(tag).name())), vs.get(tag), "fs", "    ")).append("\n  }");
                }
                String ind = last == 0 ? "  " : "    ";
                String tail = "expect or {\n" + ind + "  t == " + last + ",\n" + ind + "  fail k,\n" + ind + "}\n" + ind
                        + fieldsFrom(own(AikenNames.typeName(vs.get(last).name())), vs.get(last), "fs", ind);
                if (last == 0) sb.append(tail);
                else sb.append(" else {\n    ").append(tail).append("\n  }");
                yield sb.toString();
            }
            // An Instance<C> (params; review r3 on #236): julc-state-api's ForeignInstance, a policy and an instance id,
            // each a Bytes leaf (the Java lowering's record decoder: two fields, no length rule).
            case Ty.Instance i -> {
                String leaf = decode(Ty.BYTES, q("builtin.head_list") + "(fs)"), leaf2 = decode(Ty.BYTES, q("builtin.head_list") + "(f1)");
                yield "let Pair(t, fs) = " + q("builtin.un_constr_data") + "(d)\n  expect or {\n    t == 0 && !" + q("builtin.null_list")
                        + "(fs),\n    fail k,\n  }\n  let v0 = " + leaf + "\n  expect j__seq(v0)\n  let f1 = " + q("builtin.tail_list")
                        + "(fs)\n  expect or {\n    !" + q("builtin.null_list") + "(f1),\n    fail k,\n  }\n  let v1 = " + leaf2
                        + "\n  expect j__seq(v1)\n  expect or {\n    " + q("builtin.null_list") + "(" + q("builtin.tail_list")
                        + "(f1)),\n    fail k,\n  }\n  ForeignInstance { policy: v0, instance: v1 }";
            }
            default -> throw new IllegalStateException("no decoder for " + Ty.show(t));
        };
        helpers.put(h, "/// (generated) Decodes a " + Ty.show(t) + " checked input, failing with k on another shape (ADR-0018 D5).\nfn " + h
                + "(d: Data, k: String) -> " + ty(t) + " {\n  " + body + "\n}\n\n");
        return h;
    }

    /**
     * A record's fields read from the data list {@code fs}, each decoded (exactly as many as it has: the Java lowering's
     * fieldsFrom), then the record; {@code ind} is the indentation of the lines after the first.
     */
    private String fieldsFrom(String name, Ir.RecordType r, String fs, String ind) {
        var sb = new StringBuilder();
        String cur = fs;
        var parts = new ArrayList<String>();
        int i = 0;
        for (var e : r.fields().entrySet()) {
            String v = "v" + i, next = "f" + (i + 1);
            sb.append("expect or {\n").append(ind).append("  !").append(q("builtin.null_list")).append("(").append(cur).append("),\n").append(ind)
                    .append("  fail k,\n").append(ind).append("}\n").append(ind);
            String dec = decode(e.getValue(), q("builtin.head_list") + "(" + cur + ")");
            if (e.getValue().equals(Ty.VALUE)) dec = q("jvalue.to_wire") + "(" + dec + ")";
            sb.append("let ").append(v).append(" = ").append(dec).append("\n").append(ind).append("expect j__seq(").append(v).append(")\n").append(ind);
            sb.append("let ").append(next).append(" = ").append(q("builtin.tail_list")).append("(").append(cur).append(")\n").append(ind);
            parts.add(AikenNames.field(e.getKey()) + ": " + v);
            cur = next;
            i++;
        }
        sb.append("expect or {\n").append(ind).append("  ").append(q("builtin.null_list")).append("(").append(cur).append("),\n").append(ind)
                .append("  fail k,\n").append(ind).append("}\n").append(ind);
        sb.append(r.fields().isEmpty() ? name : name + " { " + String.join(", ", parts) + " }");
        return sb.toString();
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
