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

    /** How each name may be bound (a line of the source, stripped). */
    static final Map<String, Pattern> BINDINGS = Map.of(
            "shared", Pattern.compile("expect shared: \\w+ = .*"),
            "destination__", Pattern.compile("expect destination__: \\w+ = .*"),
            "arriving__", Pattern.compile("expect arriving__: \\w+ = .*"),
            "prior__", Pattern.compile("expect prior__: \\w+ = .*"),
            "cert", Pattern.compile("let cert: TxCert = j__ledger\\.tx_cert\\(raw__cert\\)"),
            "voter__", Pattern.compile("expect voter__: Voter = raw__voter"),
            "action__", Pattern.compile("expect action__: GovernanceActionId = raw__action"),
            "vote__", Pattern.compile("expect vote__: Vote = raw__vote"),
            "proposal__", Pattern.compile("let proposal__: ProposalProcedure = j__ledger\\.proposal\\(proposal\\)"));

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
            if (binds(l, "current") && !l.matches("expect current: \\w+ = .*")
                    && !l.matches("(let|expect) \\w+ \\{.*value: current \\} = held")) {
                out.add("binds current otherwise: " + l);
            }
            if (l.matches("(let|expect) \\w+ \\{.*\\} = held") && !source.matches("(?s).*\\bexpect held: \\w+ = .*")) {
                out.add("destructures a held never read with a typed expect: " + l);
            }
            if (binds(l, "held") && !l.matches("expect held: \\w+ = .*") && !l.matches("let held: Data = \\w+ \\{.*\\}")) {
                out.add("binds held otherwise: " + l);
            }
        }
        if (source.contains("j__step(") && !(source.contains("expect current: State = ") && source.contains("expect it: Intent = "))) {
            out.add("a batch step without expect current: State and expect it: Intent");
        }
        // Each transition argument of a checked role is a checked name.
        Matcher m = CALL.matcher(source);
        while (m.find()) {
            var method = binding.method(m.group(1));
            if (method == null) continue;
            List<String> args = args(source, m.end());
            if (args.size() != method.params().size()) continue;   // a call of another arity (a helper of the same name)
            for (int k = 0; k < args.size(); k++) {
                String role = method.params().get(k).role();
                Set<String> names = NAMES.get(role);
                if (names == null) continue;
                String a = args.get(k);
                if (!names.contains(a)) out.add("transitions." + m.group(1) + " takes " + a + " as its " + role);
                else if (a.equals("s") && !inStep(source, m.start())) out.add("transitions." + m.group(1) + " takes s outside a batch step");
                else reads[0]++;
            }
        }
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
