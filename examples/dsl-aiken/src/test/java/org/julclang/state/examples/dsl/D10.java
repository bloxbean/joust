package org.julclang.state.examples.dsl;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ADR-0026 D10, as tightened by #226 F21 and F22: how the mutation run's survivors are explained.
 *
 * <ul>
 *   <li><b>Kinds (F21.1).</b> Every check kind is killed at least once in the run: a recorded check id without its
 *   name ({@code invariant:X} is {@code invariant}), a generated require by its {@code #kind}, a user require as
 *   {@code require}, and each support-library conjunct on its own. A kind with no kill fails the run, unless it is
 *   {@link #EXEMPT}: a ledger rule, an identical builtin failure, or a defence-in-depth conjunct dead by construction,
 *   each naming the boundary vector that decides it (checked to exist).</li>
 *   <li><b>Equivalents (F22).</b> {@link #EQUIVALENT} names exact mutant ids, each with its scope (the milestone whose
 *   contracts it was confirmed on), its reason, and what the reason relies on. An entry in scope that matches no surviving
 *   mutant fails the run (stale).</li>
 *   <li><b>Citations (F21.2).</b> A reason may rely on another check only if that check's own mutant is killed by a
 *   verdict, alone, in the same run; never on a listed equivalent. A citation is an exact mutant id, or a
 *   {@code ledger:}, {@code builtin:} or {@code bound:} note (a ledger rule, a builtin's own refusal, a bounded input), or
 *   {@code group:<name>}, a group killed by a verdict. A check killed only by its trace or by a support-library unit test
 *   (a boundary kill) may be cited when a group holding it is killed by a verdict.</li>
 *   <li><b>Groups.</b> Checks that mask one another (each one's mutant is killed only by its trace, I8) are also
 *   removed together, as one {@link #GROUPS group mutant}, which must be killed by a verdict: a trace kill proves a check
 *   runs first, not that the protection is still there once the whole group is gone. A dead-by-construction exemption's
 *   group is the dead conjunct with the check that makes it dead.</li>
 * </ul>
 *
 * Trace kills (a refusal both validators make, naming different checks; traced builds) are reported apart from verdict
 * kills, and count as kills of their kind.
 */
final class D10 {
    private D10() {}

    enum Exempt { LEDGER, BUILTIN, DEAD }

    /** An exact mutant id that survives without changing a verdict on any ledger transaction. */
    record Equivalent(String id, String scope, String reason, List<String> cites) {}

    /** A kind exempt from F21.1, the boundary vector deciding it ({@code ak:<file>#<test>} or {@code java:<class>#<method>}). */
    record Exemption(String kind, String scope, Exempt why, String reason, String boundary) {}

    /** Mutants removed together (exact ids), killed by a verdict. */
    record Group(String name, String scope, List<String> members, String why) {}

    static final List<Equivalent> EQUIVALENT = D10Lists.EQUIVALENT;
    static final List<Exemption> EXEMPT = D10Lists.EXEMPT;
    static final List<Group> GROUPS = D10Lists.GROUPS;

    private static final Pattern NAMED = Pattern.compile("(invariant|quorumShape):.*");
    private static final Pattern REQUIRE = Pattern.compile("\\w+ require \"(#\\w+):.*");
    private static final Pattern USER_REQUIRE = Pattern.compile("\\w+ require \".*");
    private static final Pattern CONJUNCT = Pattern.compile("\\w+ (mint|spend|withdraw|publish|vote|propose)(:\\w+)? (.+)");

    /** The kind of a mutant id (F21.1). */
    static String kind(String id) {
        Matcher r = REQUIRE.matcher(id);
        if (r.matches()) return r.group(1);
        if (USER_REQUIRE.matcher(id).matches()) return "require";
        Matcher c = CONJUNCT.matcher(id);
        if (c.matches()) {
            String check = c.group(3);
            Matcher n = NAMED.matcher(check);
            return n.matches() ? n.group(1) : check;
        }
        return id;   // a support-library conjunct: its own kind
    }

    static boolean inScope(String scope, boolean m2) {
        return scope.equals("M1") || m2 && scope.equals("M2");
    }

    static Equivalent equivalent(String id, boolean m2) {
        for (var e : EQUIVALENT) if (e.id().equals(id) && inScope(e.scope(), m2)) return e;
        return null;
    }

    /**
     * The D10 problems of a run: {@code all} every mutant id run (groups excluded), {@code verdict} and {@code trace} the
     * ids killed by each, {@code groups} each group's verdict (true: killed by a verdict), {@code root} the repository.
     */
    static List<String> problems(List<String> all, Set<String> verdict, Set<String> trace, Set<String> boundary,
                                 Map<String, Boolean> groups, boolean m2, Path root, List<String> report) {
        var problems = new ArrayList<String>();
        var kinds = new TreeMap<String, int[]>();   // kind -> {mutants, verdict kills, trace kills, boundary kills}
        for (String id : all) {
            int[] k = kinds.computeIfAbsent(kind(id), x -> new int[4]);
            k[0]++;
            if (verdict.contains(id)) k[1]++;
            else if (trace.contains(id)) k[2]++;
            else if (boundary.contains(id)) k[3]++;
        }
        var exempt = new LinkedHashMap<String, Exemption>();
        for (var x : EXEMPT) if (inScope(x.scope(), m2)) exempt.put(x.kind(), x);
        kinds.forEach((k, n) -> report.add(k + ": " + n[0] + " mutants, " + n[1] + " killed by a verdict, " + n[2] + " by a trace, " + n[3] + " by a unit test"
                + (exempt.containsKey(k) ? " (exempt: " + exempt.get(k).why() + ")" : "")));
        for (var e : kinds.entrySet()) {
            int[] n = e.getValue();
            Exemption x = exempt.get(e.getKey());
            if (n[1] + n[2] + n[3] == 0 && x == null) problems.add("F21: the kind " + e.getKey() + " has no kill (" + n[0] + " mutants)");
            if (x != null && n[1] + n[2] + n[3] > 0) problems.add("F22: the exemption of " + e.getKey() + " is stale: the kind is killed");
        }
        for (var x : exempt.values()) {
            if (!kinds.containsKey(x.kind())) {
                problems.add("F22: stale exemption (no mutant of the kind): " + x.kind());
                continue;
            }
            String b = boundary(x.boundary(), root);
            if (b != null) problems.add("F21: " + x.kind() + "'s boundary vector " + x.boundary() + ": " + b);
        }
        var survivors = new java.util.HashSet<String>();
        for (String id : all) if (!verdict.contains(id) && !trace.contains(id) && !boundary.contains(id)) survivors.add(id);
        // A check killed only by its trace or a unit test may be relied on when a group holding it is killed by a verdict
        // (the protection is shown on a ledger transaction once its masks are gone too).
        var grouped = new java.util.HashSet<String>();
        for (var g : GROUPS) if (inScope(g.scope(), m2) && Boolean.TRUE.equals(groups.get(g.name()))) grouped.addAll(g.members());
        for (String id : survivors) {
            Equivalent e = equivalent(id, m2);
            if (e == null) continue;   // unexplained: the caller lists those
            for (String cite : e.cites()) {
                if (cite.startsWith("ledger:") || cite.startsWith("builtin:") || cite.startsWith("bound:")) continue;
                if (cite.startsWith("group:")) {
                    if (!Boolean.TRUE.equals(groups.get(cite.substring(6)))) problems.add("F21: " + id + " relies on " + cite + ", not killed by a verdict");
                    continue;
                }
                if (equivalent(cite, m2) != null) problems.add("F21: " + id + " relies on a listed equivalent, " + cite);
                else if (!verdict.contains(cite) && !((trace.contains(cite) || boundary.contains(cite)) && grouped.contains(cite))) {
                    problems.add("F21: " + id + " relies on " + cite + ", whose mutant is not killed by a verdict in this run"
                            + (trace.contains(cite) || boundary.contains(cite) ? " (only by a trace or a unit test, in no group killed by a verdict)"
                            : all.contains(cite) ? " (it survives)" : " (no such mutant)"));
                }
            }
        }
        for (var e : EQUIVALENT) {
            if (inScope(e.scope(), m2) && !survivors.contains(e.id())) {
                problems.add("F22: stale equivalent (matches no surviving mutant): " + e.id());
            }
        }
        for (var g : GROUPS) {
            if (!inScope(g.scope(), m2)) continue;
            Boolean killed = groups.get(g.name());
            if (killed == null) problems.add("group " + g.name() + ": not run (a member is not generated)");
            else if (!killed) problems.add("group " + g.name() + ": not killed by a verdict (" + g.members() + ")");
        }
        return problems;
    }

    /** Null if the boundary vector exists, else why not. */
    static String boundary(String ref, Path root) {
        int hash = ref.indexOf('#');
        if (hash < 0) return "no #";
        String where = ref.substring(0, hash), name = ref.substring(hash + 1);
        try {
            if (where.startsWith("ak:")) {
                Path f = root.resolve(where.substring(3));
                if (!Files.exists(f)) return "no file " + f;
                return Pattern.compile("(?m)^test " + Pattern.quote(name) + "\\(").matcher(Files.readString(f)).find() ? null
                        : "no test " + name + " in " + f;
            }
            if (where.startsWith("java:")) {
                // A test class of this module (by reflection), or of another module of the repository (by its source).
                String fqcn = where.substring(5);
                try {
                    Class<?> c = Class.forName(fqcn);
                    for (var m : c.getDeclaredMethods()) if (m.getName().equals(name)) return null;
                    return "no method " + name + " in " + c.getName();
                } catch (ClassNotFoundException e) {
                    String rel = "src/test/java/" + fqcn.replace('.', '/') + ".java";
                    try (var s = Files.walk(root, 3)) {
                        for (Path module : s.filter(Files::isDirectory).toList()) {
                            Path f = module.resolve(rel);
                            if (Files.exists(f)) {
                                return Pattern.compile("void " + Pattern.quote(name) + "\\(").matcher(Files.readString(f)).find() ? null
                                        : "no method " + name + " in " + f;
                            }
                        }
                    }
                    return "no class " + fqcn;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return "neither ak: nor java:";
    }
}
