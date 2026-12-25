package org.julclang.state.testkit;

import com.fasterxml.jackson.databind.JsonNode;
import org.julclang.core.PlutusData;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * #245 r3 C108: the I8 gate of a raw edit both validators refuse (ADR-0026 D10 rule 8, D12), shared by the two Aiken legs
 * (julc-state-toolchain's AikenLeg and examples:dsl-aiken's AikenLegs). Two refusals agree when they name the same checks
 * in the same order (the complete ordered lists of trace classes, never only the last); otherwise the difference is
 * allowed only as one of D12's crossed cases, decided by the edit's refuse-more position and both lists:
 * <ul>
 *   <li>class 2 (the own state's datum, edited in the own input): the Aiken validator's typed decode of its own state fails
 *       at entry, untraced (an empty list: a {@code #params:} or any other trace is another check), and JuLC refuses later,
 *       naming a check (a non-empty list);</li>
 *   <li>class 1/2 (a read state's datum, edited in a reference input): the Aiken validator refuses at the read's entry,
 *       untraced or with that read's one {@code #read:} trace alone, and JuLC refuses later, naming another check;</li>
 *   <li>class 3 (a deposit claim's {@code by}, edited in the output registry): the claim's typed decode fails first,
 *       untraced, and JuLC refuses later, naming a check.</li>
 * </ul>
 * Anything else (an unrelated prefix, a trace among others, JuLC untraced, an edit at no refuse-more position) is no
 * exception: an I8 problem. #245 r4 C118: the position is established on the evaluated arm ({@link Position}, from
 * {@link RawArm}), and JuLC's later refusal must be attributable to that arm. #245 r5 C123: by the arm's actual check and
 * message inventory ({@link Inventory}): every trace of JuLC's complete list is one of the arm's checks (its validator
 * conjuncts, its code's requires, its message keys, a read's only up to the arm's read count), and the last is later than
 * the position's entry.
 */
public final class RawI8 {
    private RawI8() {
    }

    /**
     * A trace's class: its first line, stripped (the check it names), for attribution and mutation classification only
     * (a key, a site). Parity never compares classes: it compares the complete trace strings ({@link #same}).
     */
    public static String traceClass(String trace) {
        String t = trace.strip();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl);
    }

    /** A trace list as the checks it names, in order; null is empty. */
    public static List<String> classes(List<String> traces) {
        return traces == null ? List.of() : traces.stream().map(RawI8::traceClass).toList();
    }

    /**
     * The refuse-more decision (Aiken refuses, JuLC accepts), shared by every leg (#262 r3 V1010/V1011, C324): admitted
     * only at a D12 position ({@code p}, null: none) and only when the Aiken refusal is at the position's entry: untraced
     * (Aiken's typed decode refuses there, D12), or for a read state (class 1/2) with the read's own entry key alone, and
     * for the params' entry check (class 1, #253 r7 C-params) with the arm's own {@code #params:} key alone. A
     * traced Aiken refusal names a later check, downstream of the entry: never refuse-more, whatever the position.
     */
    public static Position refuseMore(Position p, List<String> aikenTraces) {
        if (p == null) return null;
        List<String> a = complete(aikenTraces);
        // #253 r8 C345 (the coordinator's ruling, option 2): class 1 (the params' entry check) has the one form its emitted
        // decode computes for the edit: untraced at a builtin (no entry key), or its arm's entry key alone at a guard.
        if ("1".equals(p.klass())) return a.equals(p.entryKey() == null ? List.of() : List.of(p.entryKey())) ? p : null;
        boolean entry = a.isEmpty() || "1/2".equals(p.klass()) && p.entryKey() != null && a.equals(List.of(p.entryKey()));
        return entry ? p : null;
    }

    /** A trace list exactly as the evaluation left it; null is empty. */
    public static List<String> complete(List<String> traces) {
        return traces == null ? List.of() : List.copyOf(traces);
    }

    /**
     * Whether two evaluations left the same traces: the complete ordered lists of complete trace strings (ADR-0026 I8, D10
     * "equal complete trace lists"; #262 r3 C324, #253 r6 C217: never a trace's first line alone).
     */
    public static boolean same(List<String> aikenTraces, List<String> julcTraces) {
        return complete(aikenTraces).equals(complete(julcTraces));
    }

    /**
     * #245 r4 C118: an edit's refuse-more position, established on the evaluated arm ({@link RawArm}): {@code klass}
     * ({@code "2"}: the own state's datum in the own input; {@code "1/2"}: the datum of the reference input read n of the arm
     * resolves to; {@code "3"}: a deposit claim's {@code by} in the output registry the arm reads), its {@code description}
     * (as reported), the arm's key {@code word} ({@code spend0}), and for a read its {@code readNo} (n) and the one key its
     * entry failure may name, {@code entryKey} ({@code #read:spend0.n}).
     */
    public record Position(String klass, String description, String word, String entryKey, int readNo) {
        public Position {
            if (word == null) throw new IllegalArgumentException("a refuse-more position needs the evaluated arm");
        }

        @Override
        public String toString() {
            return description;
        }
    }

    private static final java.util.regex.Pattern KEY = java.util.regex.Pattern.compile("^#(\\w+):(\\w+)\\.(\\d+)$");

    /**
     * The crossed case of D12 the difference between the two refusals is, or null (#245 r3 C108, r4 C118). The Aiken
     * validator fails at the position's entry: untraced (classes 2 and 3), or untraced or with the read's own entry key
     * alone (class 1/2); and JuLC refuses later, by a check attributable to that arm: its last trace is a check's message
     * (no {@code #} key), or a key of the same arm ({@code #<kind>:<word>.<n>}; for a read, only a later read's,
     * {@code n > readNo}). Class 4 (D12's crossed case for a malformed ledger-built purpose value, r12/r29): Aiken untraced and
     * every JuLC trace a conjunct of the arm's purpose ({@link #purposeConjuncts}). A key of another arm (a
     * {@code #params:mint0.0} on a spend), an unrelated prefix, JuLC untraced, or no position is no exception.
     */
    public static String exception(Position p, Inventory arm, List<String> aikenTraces, List<String> julcTraces) {
        if (p == null || arm == null) return null;
        // The complete trace strings (C217): the inventory holds exact strings, and a trace with more after its check is not it.
        List<String> a = complete(aikenTraces), j = complete(julcTraces);
        if (a.equals(j) || j.isEmpty()) return null;   // no difference; or JuLC names no later check
        // #245 r5 C123: the complete sequence is the arm's: each trace one of its checks (another arm's message, a read the
        // arm does not make, a check no build of the arm has: no exception). #253 r7 (2a; confirmed by ADR r36 review F65): class 4's
        // crossed case also admits the handler's own require keys ({@link Inventory#handlerKeys}), and only class 4.
        var allowed = new java.util.HashSet<>(arm.checks());
        if ("4".equals(p.klass())) allowed.addAll(arm.handlerKeys());
        if (!allowed.containsAll(j)) return null;
        // A Unit-redeemer purpose arm's inventory serves class 4's crossed case alone (the coordinator's ruling, #253 r5).
        if (arm.unitPurpose() && !"4".equals(p.klass())) return null;
        boolean entry = switch (p.klass()) {
            case "2", "3" -> a.isEmpty();
            // ADR-0026 D12's class-4 crossed case (r12, r29): "a malformed ledger-built purpose value on a transaction JuLC
            // refuses later with a key (e.g. certify: allowed); Aiken's typed decode refuses first, untraced". Aiken untraced,
            // and every JuLC trace a conjunct of the arm's own purpose (its inventory holds them, from the generated code).
            // #253 r7 (2a, mirroring class 3's r19 rule; confirmed by ADR r36 review F65): or one of that handler's own require keys
            // (the refuse-more decode runs before the handler's body, so a later key is not reached on Aiken).
            case "4" -> a.isEmpty() && purposeConjunctsOrRequires(p, j, arm.handlerKeys());
            case "1/2" -> (a.isEmpty() || a.equals(List.of(p.entryKey()))) && !j.contains(p.entryKey());   // JuLC passed that read
            default -> false;
        };
        if (!entry || !laterOnArm(p, j.get(j.size() - 1))) return null;
        boolean require = "4".equals(p.klass()) && j.stream().anyMatch(arm.handlerKeys()::contains);
        return "a crossed case of " + p.description() + (require ? ", " + HANDLER_REQUIRE : "");
    }

    /** #253 r7 (2a): how a class-4 crossed case through a handler's own require key is described (and pinned by the gate). */
    public static final String HANDLER_REQUIRE = "JuLC refusing later at a require of the handler";

    /**
     * #253 r7 (2a): class 4's crossed case's JuLC traces: each a conjunct of the arm's purpose ({@link #purposeConjuncts}),
     * or one of the handler's own require keys ({@code requires}, exact strings).
     */
    static boolean purposeConjunctsOrRequires(Position p, List<String> j, Set<String> requires) {
        String pw = p.word().replaceAll("\\d+$", "");
        if (pw.isEmpty() || pw.equals("spend") || pw.equals("mint")) return false;
        for (String k : j) if (k == null || !(k.startsWith(pw + ": ") || requires.contains(k))) return false;
        return true;
    }

    /**
     * #245 r5 C123: the checks an arm's refusal can name, from the contract's description (the arm: its purpose and
     * redeemer constructor, the call's method), its message map ({@code messages}: the lowering's {@code .jscmap.json}
     * {@code messages}, each with the methods it is in) and the strings the JuLC program holds ({@code programStrings},
     * {@link #strings}: what it can trace). A check is one of the program's strings and: a message of the call's method
     * (a require's, or a message key {@code #<kind>:<word>.<n>} of this arm's word: a read's only for a read the arm makes,
     * n up to its read count), or a validator conjunct of the arm ({@code <where>: <conjunct>}, {@code where} the arm's
     * redeemer constructor, {@code create} for an instance's creation, {@code create<Variant>}, a purpose's word, the
     * migration's {@code adopt}), or a conjunct of a validator helper one of those calls ({@code <helper>: <conjunct>}, as
 * {@code settle: valueOk} for {@code Tip: settle(...)}; transitively). {@link #NONE}: no check (no exception on the arm).
     */
    public record Inventory(Set<String> checks, boolean unitPurpose, Set<String> handlerKeys) {
        public static final Inventory NONE = new Inventory(Set.of());

        public Inventory {
            checks = Set.copyOf(checks);
            handlerKeys = Set.copyOf(handlerKeys);
        }

        /** An arm's checks (a decoded redeemer's arm). */
        public Inventory(Set<String> checks) {
            this(checks, false);
        }

        /** An arm's checks, with no handler require keys. */
        public Inventory(Set<String> checks, boolean unitPurpose) {
            this(checks, unitPurpose, Set.of());
        }

        /**
         * #253 r7 (2a; confirmed by ADR r36 review F65): this inventory with {@code keys}, the purpose handler's own require keys (from
         * the generated program, as the caller reads them), kept only where the program can trace them ({@code programStrings}).
         * Class 4's crossed case alone reads them ({@link #exception}).
         */
        public Inventory withHandlerKeys(Set<String> keys, Set<String> programStrings) {
            var kept = new java.util.LinkedHashSet<String>();
            for (String k : keys) if (programStrings != null && programStrings.contains(k) && !KEY.matcher(k).matches()) kept.add(k);
            return new Inventory(checks, unitPurpose, kept);
        }

        public static Inventory of(JsonNode description, PlutusData context, JsonNode messages, Set<String> programStrings) {
            return of(description, context, messages, programStrings, java.util.Map.of());
        }

        /**
         * #253 r6 C216: {@code purposeConjuncts} the traced names of each purpose handler's generated conjuncts, by purpose
         * word ({@link #purposeConjuncts(String)}, read from the generated JuLC validator); a purpose arm's conjuncts are
         * those, intersected with the program's strings (never every program string under the purpose's prefix: a message
         * that starts the same is not a conjunct). Without them a purpose arm has none.
         */
        public static Inventory of(JsonNode description, PlutusData context, JsonNode messages, Set<String> programStrings,
                                   java.util.Map<String, Set<String>> purposeConjuncts) {
            if (description == null || programStrings == null) return NONE;
            var sc = (PlutusData.ConstrData) context;
            var si = (PlutusData.ConstrData) sc.fields().get(2);
            int purpose = si.constructorTag().intValueExact();
            String pw = purpose < RawArm.WORDS.size() ? RawArm.WORDS.get(purpose) : "purpose" + purpose;
            Set<String> generated = purposeConjuncts == null ? Set.of() : purposeConjuncts.getOrDefault(pw, Set.of());
            if (!(sc.fields().get(1) instanceof PlutusData.ConstrData r)) {
                // #253 r5 (D12 class 4's crossed case): a Unit-redeemer purpose arm, the description's one handler for the
                // purpose (as RawArm resolves it): its checks are its purpose's conjuncts only (the program's strings
                // "<purpose>: ..."), no method message and no helper's. Anything else: no check.
                if (purpose < 2) return NONE;
                String dp = purpose == 3 ? "publish" : pw;
                JsonNode only = null;
                int handlers = 0;
                for (JsonNode h : description.path("x-joust").path("purposes")) {
                    if (!h.path("redeemer").path("purpose").asText().equals(dp)) continue;
                    handlers++;
                    only = h;
                }
                if (handlers != 1 || !"Unit".equals(only.path("redeemer").path("constructor").asText())) return NONE;
                var own = new LinkedHashSet<String>();
                for (String s0 : generated) if (programStrings.contains(s0)) own.add(s0);   // C216: the generated conjuncts only
                return new Inventory(own, true);   // for class 4's crossed case only (exception)
            }
            String index = r.constructorTag().toString(), word = pw + index;
            JsonNode x = description.path("x-joust");
            JsonNode call = null;
            for (String group : List.of("creations", "actions", "views", "purposes")) {
                for (JsonNode a : x.path(group)) {
                    JsonNode rd = a.path("redeemer");
                    if (rd.path("purpose").asText().equals(pw) && rd.path("index").asText().equals(index)) call = a;
                }
            }
            String method = call == null ? null : call.path("name").asText(null);
            String constructor = call != null ? call.path("redeemer").path("constructor").asText(null) : null;
            // An arm no call names: the intents' lifecycle arms (batch, inBatch, cancel: spends; create, burn: mints) and a
            // keyed contract's link and removals, by their purpose and index.
            if (call == null) {
                for (String e : List.of("batch", "inBatch", "cancel", "create", "burn")) {
                    JsonNode n = x.path("intents").path(e);
                    String p = e.equals("create") || e.equals("burn") ? "mint" : "spend";
                    if (n.isObject() && p.equals(pw) && n.path("index").asText().equals(index)) constructor = n.path("constructor").asText(null);
                }
                for (JsonNode t : x.path("keyed")) {
                    for (String e : List.of("link", "remove")) {
                        JsonNode n = t.path(e);
                        if (n.isObject() && n.path("purpose").asText().equals(pw) && n.path("index").asText().equals(index)) constructor = n.path("constructor").asText(null);
                    }
                }
            }
            var where = new LinkedHashSet<String>();
            if (constructor != null) {
                where.add(constructor);
                where.add("create" + constructor);
                where.add(Character.toLowerCase(constructor.charAt(0)) + constructor.substring(1));   // Adopt: adopt
                if (constructor.equals("CreateInstance")) where.add("create");
            }
            var out = new LinkedHashSet<String>();
            for (String s : programStrings) {
                for (String w : where) if (s.startsWith(w + ": ")) out.add(s);
            }
            // withdraw, certify, vote, propose: the handler's generated conjuncts (C216), never a prefix.
            if (!pw.equals("spend") && !pw.equals("mint")) for (String s : generated) if (programStrings.contains(s)) out.add(s);
            // A conjunct of the arm that calls a validator helper (`Tip: settle(tx, ...)`) reaches the helper's own conjuncts
            // (`settle: valueOk`, traced before the caller's): the helper's, and transitively its helpers', are the arm's too.
            var helper = java.util.regex.Pattern.compile("^[A-Za-z_]\\w*: ([A-Za-z_]\\w*)\\(");
            for (boolean grew = true; grew; ) {
                grew = false;
                var callees = new LinkedHashSet<String>();
                for (String c : out) {
                    var m = helper.matcher(c);
                    if (m.find()) callees.add(m.group(1));
                }
                for (String s : programStrings) {
                    for (String h : callees) if (s.startsWith(h + ": ") && out.add(s)) grew = true;
                }
            }
            if (method != null && messages != null) {
                var keys = messages.fieldNames();
                while (keys.hasNext()) {
                    String k = keys.next();
                    if (!programStrings.contains(k)) continue;
                    boolean in = false;
                    for (JsonNode site : messages.path(k)) in |= method.equals(site.path("in").asText());
                    if (!in) continue;
                    var m = KEY.matcher(k);
                    if (m.matches() && !m.group(2).equals(word)) continue;   // another arm's key
                    if (m.matches() && m.group(1).equals("read") && Integer.parseInt(m.group(3)) > call.path("recipe").path("reads").size()) continue;
                    out.add(k);
                }
            }
            return new Inventory(out);
        }
    }

    /**
     * #253 r6 C216: per purpose word, the traced names of the conjuncts the generated JuLC validator's handler returns
     * ({@code public static boolean withdraw|certify|vote|propose(...)}'s last {@code return}: {@code a && b} untraced,
     * {@code check(a, "certify: a") && ...} traced), as {@code "<word>: <conjunct>"}. A handler whose return is no such
     * conjunction fails (never an inventory guessed).
     */
    public static java.util.Map<String, Set<String>> purposeConjuncts(String validatorSource) {
        var out = new java.util.TreeMap<String, Set<String>>();
        for (String pw : List.of("withdraw", "certify", "vote", "propose")) {
            int at = validatorSource.indexOf("public static boolean " + pw + "(");
            if (at < 0) continue;
            int open = validatorSource.indexOf('{', at), depth = 0, end = -1;
            for (int i = open; i < validatorSource.length(); i++) {
                char ch = validatorSource.charAt(i);
                if (ch == '{') depth++;
                else if (ch == '}' && --depth == 0) {
                    end = i;
                    break;
                }
            }
            if (open < 0 || end < 0) throw new IllegalStateException(pw + ": the handler's body does not close");
            String body = validatorSource.substring(open, end);
            int ret = body.lastIndexOf("return ");
            int semi = ret < 0 ? -1 : body.indexOf(';', ret);
            if (semi < 0) throw new IllegalStateException(pw + ": the handler returns no conjunction");
            var names = new LinkedHashSet<String>();
            var traced = java.util.regex.Pattern.compile("check\\((\\w+), \"([^\"]*)\"\\)");
            String expr = body.substring(ret + "return ".length(), semi).strip();
            // #253 r6: a handler that returns its method's call alone (an unauthorized propose: `return X.m(params, pi.procedure())`)
            // has no generated conjunct: its set is empty (no trace of the handler is a conjunct), never guessed.
            if (!expr.contains("&&") && !expr.contains("||") && expr.matches("[A-Z]\\w*\\.\\w+\\(.*\\)")) {
                out.put(pw, Set.of());
                continue;
            }
            for (String c : expr.split("&&")) {
                String t = c.strip();
                var m = traced.matcher(t);
                if (m.matches()) {
                    if (!m.group(2).equals(pw + ": " + m.group(1))) throw new IllegalStateException(pw + ": a conjunct traced as another: " + t);
                    names.add(m.group(2));
                } else if (t.matches("[A-Za-z_]\\w*")) {
                    names.add(pw + ": " + t);
                } else {
                    throw new IllegalStateException(pw + ": a conjunct that is not a local: " + t);
                }
            }
            out.put(pw, Set.copyOf(names));
        }
        return out;
    }

    /** Every string constant {@code program} holds: what it can trace (an iterative walk over its term). */
    public static Set<String> strings(org.julclang.core.Program program) {
        var out = new java.util.TreeSet<String>();
        var work = new ArrayDeque<org.julclang.core.Term>();
        work.push(program.term());
        while (!work.isEmpty()) {
            switch (work.pop()) {
                case org.julclang.core.Term.Apply a -> {
                    work.push(a.function());
                    work.push(a.argument());
                }
                case org.julclang.core.Term.Lam l -> work.push(l.body());
                case org.julclang.core.Term.Delay d -> work.push(d.term());
                case org.julclang.core.Term.Force f -> work.push(f.term());
                case org.julclang.core.Term.Case c -> {
                    work.push(c.scrutinee());
                    c.branches().forEach(work::push);
                }
                case org.julclang.core.Term.Constr c -> c.fields().forEach(work::push);
                case org.julclang.core.Term.Const k -> {
                    if (k.value() instanceof org.julclang.core.Constant.StringConst sc) out.add(sc.value());
                }
                default -> {
                }
            }
        }
        return out;
    }

    /** Whether JuLC's last refusal {@code key} is a check of {@code p}'s arm after the position's entry. */
    /** Whether every trace of {@code j} is a conjunct of {@code p}'s purpose ({@code <purpose word>: ...}; never spend or mint). */
    static boolean purposeConjuncts(Position p, List<String> j) {
        String pw = p.word().replaceAll("\\d+$", "");
        if (pw.isEmpty() || pw.equals("spend") || pw.equals("mint")) return false;
        for (String k : j) if (k == null || !k.startsWith(pw + ": ")) return false;
        return true;
    }

    static boolean laterOnArm(Position p, String key) {
        var m = KEY.matcher(key);
        if (!m.matches()) return !key.startsWith("#");   // a check's message (a require of the arm's code)
        if (!m.group(2).equals(p.word())) return false;   // another arm's key
        if (p.klass().equals("1/2")) return m.group(1).equals("read") && Integer.parseInt(m.group(3)) > p.readNo();
        return true;
    }
}
