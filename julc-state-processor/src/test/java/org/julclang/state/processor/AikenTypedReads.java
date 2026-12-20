package org.julclang.state.processor;

import org.julclang.state.processor.gen.AikenBindingReader;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Review R6 on #243 r2, the structural half: since #243 r1 the transitions decode no state at entry, so I2 for an own state
 * rests on the composed validator reading every datum it hands to a transition with a typed {@code expect}. This check reads
 * a generated validator's source with its binding and fails when a transition receives a state, a purpose argument or an
 * intent that was not bound by the typed read the generator is meant to emit:
 * <ul>
 *   <li>each argument of role {@code state}, {@code shared}, {@code into}, {@code arriving} or {@code prior} is one of the
 *   generator's state names ({@code current}, {@code shared}, {@code destination__}, {@code arriving__}, {@code prior__}, or
 *   a batch step's {@code s}); each of {@code cert}, {@code voter}, {@code action}, {@code vote}, {@code proposal} is its
 *   decoded name;</li>
 *   <li>every binding of those names in the source is a typed {@code expect} (or, for {@code current}, the destructuring of a
 *   {@code held} that is itself bound by {@code expect held: T}); the decoded purpose names come from {@code j__ledger}'s
 *   decoders or a typed {@code expect};</li>
 *   <li>a batch's step is seeded by {@code expect current: State} and reads each intent with {@code expect it: Intent}.</li>
 * </ul>
 */
final class AikenTypedReads {
    private AikenTypedReads() {}

    static final Map<String, Set<String>> NAMES = Map.of(
            "state", Set.of("current", "s"),
            "shared", Set.of("shared"),
            "into", Set.of("destination__"),
            "arriving", Set.of("arriving__"),
            "prior", Set.of("prior__"),
            "cert", Set.of("cert"),
            "voter", Set.of("voter__"),
            "action", Set.of("action__"),
            "vote", Set.of("vote__"),
            "proposal", Set.of("proposal__"));

    /**
     * How each name may be bound (a line of the source, stripped): the typed read and its source, exactly (review r3 C22: a
     * typed read of unrelated data is no typed read of the state).
     */
    static final Map<String, Pattern> BINDINGS = Map.of(
            "shared", Pattern.compile("expect shared: State = objects\\.shared_state\\(self, policy, (r__instance|held_instance), (True|False)\\)"),
            "destination__", Pattern.compile("expect destination__: State = objects\\.admitted_by\\(self, policy, r__into, id, \\[[0-9, ]*\\], (True|False)\\)"),
            "arriving__", Pattern.compile("expect arriving__: ([\\w.]+) = objects\\.arriving_value\\(self, policy, (r__\\w+), (True|False)\\)"),
            "prior__", Pattern.compile("expect prior__: ([\\w.]+) = prior_data__"),
            "cert", Pattern.compile("let cert: TxCert = j__ledger\\.tx_cert\\(raw__cert\\)"),
            "voter__", Pattern.compile("expect voter__: Voter = raw__voter"),
            "action__", Pattern.compile("expect action__: GovernanceActionId = raw__action"),
            "vote__", Pattern.compile("expect vote__: Vote = raw__vote"),
            "proposal__", Pattern.compile("let proposal__: ProposalProcedure = j__ledger\\.proposal\\(proposal\\)"));

    /** The sources the names above are read from, each bound once, exactly so. */
    static final Map<String, Pattern> SOURCES = Map.of(
            "prior_data__", Pattern.compile("let prior_data__: Data = instance\\.inline_datum\\(prior_out__\\)"),
            // Review r4 C44: the whole chain, the prior output looked up among the spent inputs by the redeemer's seed.
            "prior_out__", Pattern.compile("let prior_out__: Output = purposes\\.spent_output\\(self\\.inputs, seed\\)"),
            "raw__cert", Pattern.compile("let raw__cert: Data = certificate"),
            "raw__voter", Pattern.compile("let raw__voter: Data = voter"),
            "raw__action", Pattern.compile("let raw__action: Data = p\\.1st"),
            "raw__vote", Pattern.compile("let raw__vote: Data = first__"));

    /** A transition's results, which an invariant may take as its state. */
    static final Set<String> RESULTS = Set.of("initial", "made", "next");

    static final Pattern CALL = Pattern.compile("transitions\\.(\\w+)\\(");

    /** The problems found in {@code source} (empty: every typed read is in place); {@code reads} counts what was checked. */
    static List<String> check(String source, AikenBindingReader.Binding binding, int[] reads) {
        var out = new ArrayList<String>();
        String[] lines = source.split("\n");
        // Every binding of a checked name is the typed read.
        for (String raw : lines) {
            String l = raw.strip();
            for (var e : BINDINGS.entrySet()) {
                String n = e.getKey();
                if (binds(l, n) && !e.getValue().matcher(l).matches()) out.add("binds " + n + " otherwise: " + l);
            }
            for (var e : SOURCES.entrySet()) {
                String n = e.getKey();
                if (binds(l, n) && !e.getValue().matcher(l).matches()) out.add("binds " + n + " otherwise: " + l);
            }
            if (binds(l, "current") && !l.equals("expect current: State = instance.inline_datum(own.output)")
                    && !l.matches("(let|expect) \\w+ \\{.*value: current \\} = held")) {
                out.add("binds current otherwise: " + l);
            }
            if (l.matches("(let|expect) \\w+ \\{.*\\} = held") && !source.contains("expect held: Holding = instance.inline_datum(own.output)")) {
                out.add("destructures a held never read with a typed expect: " + l);
            }
            if (binds(l, "held") && !l.equals("expect held: Holding = instance.inline_datum(own.output)") && !l.matches("let held: Data = \\w+ \\{.*\\}")) {
                out.add("binds held otherwise: " + l);
            }
            if (binds(l, "it") && !l.equals("expect it: Intent = d")) out.add("binds it otherwise: " + l);
        }
        // Review r4 C44: the declared types are the binding's for the role, and the arriving object is the one the call names
        // (the admitted call's redeemer field, the same as arrives_here's).
        for (String raw : lines) {
            String l = raw.strip();
            for (String n : List.of("prior__", "arriving__")) {
                Matcher bm = BINDINGS.get(n).matcher(l);
                if (!binds(l, n) || !bm.matches()) continue;
                String role = n.replace("__", "");
                var types = new java.util.TreeSet<String>();
                for (var mm : binding.methods()) for (var p : mm.params()) if (p.role().equals(role)) types.add(p.type());
                if (!types.contains(bm.group(1))) out.add("reads " + n + " as " + bm.group(1) + ", its binding's types " + types + ": " + l);
                if (n.equals("arriving__")) {
                    String object = bm.group(2);
                    if (!source.contains("let arrives__ = objects.arrives_here(self, policy, " + object + ", id, ")) {
                        out.add("reads arriving__ for " + object + ", not the object arrives_here checks: " + l);
                    }
                    if (!Pattern.compile("\\{[^}\\n]*\\b\\w+: " + Pattern.quote(object) + "\\b").matcher(source).find()) {
                        out.add("reads arriving__ for " + object + ", which no redeemer pattern binds: " + l);
                    }
                }
            }
        }
        if (source.contains("j__step(") && !(source.contains("expect current: State = instance.inline_datum(own.output)")
                && source.contains("expect it: Intent = d"))) {
            out.add("a batch step without expect current: State and expect it: Intent");
        }
        // Each transition argument of a checked role is a checked name. The callee is found by its emitted name (a method's or
        // an invariant's function), never by the Java method's name (review r3 C22: issueAt is emitted as issue_at).
        var byFunction = new java.util.LinkedHashMap<String, List<AikenBindingReader.Param>>();
        var expected = new java.util.TreeSet<String>();
        var invariants = new java.util.HashSet<String>();
        for (var m : binding.methods()) {
            byFunction.put(m.function(), m.params());
            if (!m.kind().equals("view")) expected.add(m.function());
        }
        for (var inv : binding.invariants()) {
            byFunction.put(inv.function(), inv.params());
            invariants.add(inv.function());
        }
        // An invariant checks a transition's result: its state argument may also be a name bound only to a transition's
        // result (initial, made, next), never to data (review r3 C22: invariants were not looked up before).
        for (String raw : lines) {
            String l = raw.strip();
            for (String n : RESULTS) {
                if (binds(l, n) && !l.matches("let " + n + "(: [\\w.]+)? = (transitions\\.\\w+\\(.*|result\\.state)")
                        && !l.matches("let " + n + "_data: Data = " + n)) {
                    out.add("binds " + n + " otherwise: " + l);
                }
            }
        }
        var called = new java.util.TreeSet<String>();
        Matcher m = CALL.matcher(source);
        while (m.find()) {
            String fn = m.group(1);
            var params = byFunction.get(fn);
            if (params == null) {
                out.add("calls transitions." + fn + ", which the binding does not name");
                continue;
            }
            called.add(fn);
            List<String> args = args(source, m.end());
            if (args.size() != params.size()) {
                out.add("transitions." + fn + " takes " + args.size() + " arguments, its binding " + params.size());
                continue;
            }
            for (int k = 0; k < args.size(); k++) {
                String role = params.get(k).role();
                Set<String> names = NAMES.get(role);
                if (names == null) continue;
                String a = args.get(k);
                if (invariants.contains(fn) && role.equals("state") && RESULTS.contains(a)) {
                    reads[0]++;
                    continue;
                }
                if (!names.contains(a)) out.add("transitions." + fn + " takes " + a + " as its " + role);
                else if (a.equals("s") && !inStep(source, m.start())) out.add("transitions." + fn + " takes s outside a batch step");
                else reads[0]++;
            }
        }
        // Complete coverage: every method the validator runs is called (a view is run off-chain only).
        for (String fn : expected) if (!called.contains(fn)) out.add("never calls transitions." + fn);
        return out;
    }

    private static boolean binds(String line, String name) {
        return line.matches("(let|expect) " + Pattern.quote(name) + "\\b.*=.*");
    }

    /** Whether the call at {@code at} is inside a {@code fn j__step}. */
    private static boolean inStep(String source, int at) {
        int fn = source.lastIndexOf("\nfn ", at);
        return fn >= 0 && source.startsWith("\nfn j__step(", fn);
    }

    /** The top-level arguments of the call whose argument list starts at {@code from}, stripped. */
    private static List<String> args(String s, int from) {
        var out = new ArrayList<String>();
        int depth = 0;
        var cur = new StringBuilder();
        for (int i = from; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '(' || ch == '[' || ch == '{') depth++;
            if (ch == ')' || ch == ']' || ch == '}') {
                if (depth == 0) {
                    if (!cur.toString().isBlank()) out.add(cur.toString().strip());
                    return out;
                }
                depth--;
            }
            if (ch == ',' && depth == 0) {
                out.add(cur.toString().strip());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        return out;
    }
}
